package com.terminalbane.client;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.HolderWard;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.TransientEntitySectionManager;

/**
 * 【修676】<b>客户端把本地玩家放回实体表</b>——治 say @e / forge entity list 搜不到我。
 *
 * <h2>现象与实证（2026-11-09 01:04 局）</h2>
 * <pre>
 *   持剑神躯：已拦下一次结构性移除（DISCARDED）
 *   Entity LocalPlayer['3itfrc'/1, l='ClientLevel', x=-999.00, y=-999.00, z=-999.00]
 *       wasn't found in section SectionPos{x=-63, y=-63, z=-63} (destroying due to DISCARDED)
 * </pre>
 * 坐标 -999 是原版"这个实体已不在世界里"的哨兵值。我们拦住了服务端的 setRemoved，
 * 但<b>客户端这一份已经被从区块实体表摘掉了</b>，而且没有任何东西把它放回去 ——
 * 于是所有按实体表遍历的查询（@e、forge entity list）都看不到你，但游戏本身照跑。
 *
 * <h2>刀法</h2>
 * 每 tick 检查本地玩家在不在 ClientLevel 的实体表里；不在就把<b>同一实例</b>放回去：
 * 两张映射（byId / byUuid，缺哪张补哪张）+ 段容器（sections → section.storage，选择器走这条）。
 * <b>不 new、不换 UUID、不重新加世界</b>。
 *
 * <p><b>为什么客户端也要一份</b>：FakeHolderAnchor 是服务端实现（要 ServerLevel），
 * 客户端 ClientLevel 用的是 TransientEntitySectionManager，字段同形但类型不同。
 *
 * <p><b>诚实边界</b>：只处理本地玩家自己；反射取不到字段就计 MISS（改名时静默失效必须可数）。
 */
public final class LocalPlayerReinsert {

    private static final AtomicLong ROUNDS = new AtomicLong();
    private static final AtomicLong PUTS = new AtomicLong();
    private static final AtomicLong SECTION_PUTS = new AtomicLong();
    private static final AtomicLong MISS = new AtomicLong();
    /** 【修678】被"该不该回插"判据挡住的次数（自证：区分"没接线"与"接线了但不成立"）。 */
    private static final AtomicLong BLOCKED = new AtomicLong();
    private static volatile String last = "-";

    /**
     * 【修695】反射句柄缓存（客户端 tick 每 tick 调这里）。
     *
     * <p>原来 {@link #getByType}/{@link #get} 每次都 {@code getDeclaredFields()} / {@code getDeclaredField}，
     * 每 tick 数次全字段扫描；这是账本 L-108（渲染/tick 热路径上的重活）同型问题，只是量级小。
     * 缓存键带**当前类**（沿父类查找时同一个名字在不同父类上是不同字段），类对象在运行期不会变。
     */
    private static final java.util.Map<String, Field> FIELD_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Field>();
    private static final java.util.Set<String> FIELD_MISS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private LocalPlayerReinsert() {
    }

    /** 客户端 tick 调用（由 ClientEvents 挂）。 */
    public static void tick() {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            ClientLevel lv = mc.level;
            if (lv == null) {
                return;
            }
            LocalPlayer p = mc.player;
            ROUNDS.incrementAndGet();
            Object mgr = manager(lv);
            if (mgr == null) {
                MISS.incrementAndGet();
                last = "取不到实体管理器（ClientLevel.entityStorage）";
                return;
            }
            EntityLookup<Entity> table = lookup(mgr);
            if (table == null) {
                MISS.incrementAndGet();
                last = "取不到 EntityLookup";
                return;
            }
            // 【修1236】先判"是否该回插"（真尸体不动）；再统一补三表 + tick 表。
            if (!vulnerable(p)) {
                return;
            }
            boolean inById = hasInById(table, p);
            boolean inByUuid = hasInByUuid(table, p);
            boolean inSec = inSection(mgr, p);
            // tick 表也必须补：三表齐全但 tickList 缺失时以前会早退 ⇒ tickCount 冻结、动不了（21:19 局实证）
            boolean tickAdded = ensureInTickList(p, lv);
            if (inById && inByUuid && inSec && !tickAdded) {
                return; // 三表齐 + tick 表也在（或取不到）⇒ 无需动
            }
            int n = 0;
            if (!inById && putById(table, p)) {
                n++;
            }
            if (!inByUuid && putByUuid(table, p)) {
                n++;
            }
            boolean secOk = inSec || putSection(mgr, p);
            PUTS.addAndGet(n);
            if (!inSec && secOk) {
                SECTION_PUTS.incrementAndGet();
            }
            last = "放回 表" + n + "/段" + (secOk ? 1 : 0) + "/tick" + (tickAdded ? 1 : 0);
            GuardEvents.reportThrottled("reinsert676:" + p.getId(),
                    "【修676/1236 客户端回插】本地玩家被从实体表摘掉了（byId=" + inById
                            + "/byUuid=" + inByUuid + "/段=" + inSec + "）"
                            + "⇒ 已把同一实例放回（不 new、不换 UUID）｜表" + n + " 段" + secOk
                            + " tick表" + tickAdded);
        } catch (Throwable t) {
            SilentWatch.note("LocalPlayerReinsert.tick", t);
        }
    }

    /**
     * 【修699】把**同一个实例**放回客户端三表；给假玩家 anchor 复用。
     *
     * <p>不 new、不换 UUID；已经三表齐全时返回 false（没动手）。返回 true = 至少补了一张表。
     */
    public static boolean reinsertEntity(Entity e, ClientLevel lv) {
        try {
            if (e == null || lv == null) {
                return false;
            }
            Object mgr = manager(lv);
            if (mgr == null) {
                return false;
            }
            EntityLookup<Entity> table = lookup(mgr);
            if (table == null) {
                return false;
            }
            boolean inById = hasInById(table, e);
            boolean inByUuid = hasInByUuid(table, e);
            boolean inSec = inSection(mgr, e);
            boolean tickAdded = ensureInTickList(e, lv); // 【修1236】连同 tick 表一起补
            if (inById && inByUuid && inSec && !tickAdded) {
                return false;
            }
            boolean any = tickAdded;
            if (!inById && putById(table, e)) {
                any = true;
            }
            if (!inByUuid && putByUuid(table, e)) {
                any = true;
            }
            if (!inSec && putSection(mgr, e)) {
                any = true;
            }
            return any;
        } catch (Throwable t) {
            SilentWatch.note("LocalPlayerReinsert.reinsertEntity", t);
            return false;
        }
    }

    /**
     * 只有"我方在保的人"才回插。
     *
     * <p>【修678】判据放宽 + **自证可观测**：上一版（修676）在实机里**一条日志都没有**，
     * 分不清是"没接线"还是"接线了但判据不成立"——这正是本工程反复踩的"静默失效"。
     * 现在：
     * <ul>
     *   <li>护体成立 <b>或</b> 血量 >0 <b>或</b> 客户端仍认为这个玩家在世上（{@code !isRemoved()}）都算；</li>
     *   <li>{@link #REASONS} 记一次"看过"，{@link #BLOCKED} 记一次"被这个判据挡住"，两者都进自证行。</li>
     * </ul>
     */
    private static boolean vulnerable(LocalPlayer p) {
        try {
            // 【修1146 · v62】真死重生让路：没持剑 + 已移除 = 原版正常死亡/重生流程。
            //   旧判据 `p.getHealth() > 0.0F` 在血被钉 20 时恒为 true，于是把**已移除的旧尸体
            //   实例**塞回 byId/byUuid/段表 ⇒ Force-added duplicate UUID + 新实例接不了管 +
            //   mc.player 停在 removed 实例上 ⇒ 玩家 tick+=0 / move+=0 / 动不了（实机 23:06 局）。
            //   对手"摘除本地玩家"攻击不会设 isRemoved=true（只清表）⇒ 那条防护不受本判据影响。
            boolean holdingSword = com.terminalbane.core.BaneGuard.holding(p);
            // 【修1234】早退只认"真尸体"：血≤0 或 deathTime>0 才让路给原版死亡流程。
            //   旧判据 `!holdingSword && isRemoved()` 会把"已重生（血20/deathTime=0）但
            //   removalReason 没清、仍 isRemoved=true 的没剑玩家"也永久挡住 ⇒ 回插不进
            // byId/byUuid/段表 ⇒ tick+=0/move+=0/动不了（21:xx 局实测）。
            //   拿剑玩家靠下面 wardedNow 绕开所以没事；现在没剑重生也按"活着"回插。
            boolean reallyDead = p.getHealth() <= 0.0F || p.deathTime > 0;
            if (!holdingSword && p.isRemoved() && reallyDead) {
                BLOCKED.incrementAndGet();
                return false;
            }
            // 血量>0（含已重生但残留 removalReason 的没剑玩家）或护体或未被移除 ⇒ 允许回插
            if (HolderWard.wardedNow(p) || p.getHealth() > 0.0F || !p.isRemoved()) {
                return true;
            }
            BLOCKED.incrementAndGet();
            return false;
        } catch (Throwable t) {
            SilentWatch.note("LocalPlayerReinsert.vulnerable", t);
            BLOCKED.incrementAndGet();
            return false;
        }
    }

    // ================= 反射访问 =================

    /**
     * 【修694 · 静默失效修复】按**字段类型**取，不再猜字段名。
     *
     * <p>历史坑：这里原来写的是 {@code f_104603_}（1.20.1 SRG 里**根本不存在**）与
     * {@code f_157494_}（那是服务端 {@code PersistentEntitySectionManager} 的字段）。
     * 后果：{@link #tick()} 每 tick 都走 MISS 分支，客户端回插**从未真正跑过**，
     * 但测试只锁了"逻辑"没锁"接线"，所以一直是绿的。1.20.1 实证：
     * <ul>
     *   <li>{@code ClientLevel.f_171631_}（TransientEntitySectionManager）；</li>
     *   <li>{@code TransientEntitySectionManager.f_157637_}（EntityLookup）；</li>
     *   <li>{@code TransientEntitySectionManager.f_157638_}（EntitySectionStorage）。</li>
     * </ul>
     * 字段名随映射/版本会变，**类型不会**（本工程铁律：不点名）。
     */
    /**
     * 【修1236】把本地玩家放回真正驱动 tick 的 {@code EntityTickList}。
     *
     * <p>修676 只补 byId/byUuid/段三张索引表（选择器能查到），但**实体 tick 循环走的是
     * ClientLevel.entityTickList**；重生时被摘掉后三表补齐了、tick 表却仍缺 ⇒ tickCount 不涨、
     * move 不跑 ⇒ "动不了"。这里反射取 tickList（SRG 名，避免 reobf 改写字符串）：
     * contains(m_156914_)=false 就 add(m_156908_) 同一实例。
     *
     * @return true=确实补进了 tick 表
     */
    private static boolean ensureInTickList(Entity e, ClientLevel lv) {
        try {
            Object tickList = get(lv, "f_171630_"); // ClientLevel.entityTickList
            if (tickList == null) {
                return false;
            }
            Class<?> tc = tickList.getClass();
            java.lang.reflect.Method contains = null;
            java.lang.reflect.Method add = null;
            for (Class<?> c = tc; c != null && (contains == null || add == null); c = c.getSuperclass()) {
                try {
                    if (contains == null) contains = c.getDeclaredMethod("m_156914_", Entity.class);
                } catch (Throwable ignored) { }
                try {
                    if (add == null) add = c.getDeclaredMethod("m_156908_", Entity.class);
                } catch (Throwable ignored) { }
            }
            if (contains == null || add == null) {
                return false;
            }
            contains.setAccessible(true);
            add.setAccessible(true);
            boolean in = Boolean.TRUE.equals(contains.invoke(tickList, e));
            if (!in) {
                add.invoke(tickList, e);
                return true;
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("LocalPlayerReinsert.ensureInTickList", t);
            return false;
        }
    }

    private static Object manager(ClientLevel lv) {
        Object byType = getByType(lv, TransientEntitySectionManager.class);
        return byType != null ? byType : get(lv, "entityStorage", "f_171631_");
    }

    @SuppressWarnings("unchecked")
    private static EntityLookup<Entity> lookup(Object mgr) {
        Object v = getByType(mgr, EntityLookup.class);
        if (v == null) {
            v = get(mgr, "entityLookup", "f_157637_");
        }
        return v instanceof EntityLookup ? (EntityLookup<Entity>) v : null;
    }

    /** 按字段类型找实例字段（SRG 无关）。【修695】句柄按类缓存。 */
    private static Object getByType(Object node, Class<?> type) {
        if (node == null || type == null) {
            return null;
        }
        try {
            for (Class<?> c = node.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                Field f = fieldByType(c, type);
                if (f != null) {
                    return f.get(node);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("LocalPlayerReinsert.getByType", t);
        }
        return null;
    }

    private static Field fieldByType(Class<?> c, Class<?> type) {
        String key = "t:" + c.getName() + "#" + type.getName();
        if (FIELD_MISS.contains(key)) {
            return null;
        }
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        for (Field f : c.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            if (!type.isAssignableFrom(f.getType())) {
                continue;
            }
            f.setAccessible(true);
            FIELD_CACHE.put(key, f);
            return f;
        }
        FIELD_MISS.add(key);
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<Integer, Entity> byId(EntityLookup<Entity> t) {
        Object v = get(t, "byId", "f_156807_");
        return v instanceof Map ? (Map<Integer, Entity>) v : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Entity> byUuid(EntityLookup<Entity> t) {
        Object v = get(t, "byUuid", "f_156808_");
        return v instanceof Map ? (Map<UUID, Entity>) v : null;
    }

    private static boolean hasInById(EntityLookup<Entity> t, Entity e) {
        Map<Integer, Entity> m = byId(t);
        return m != null && m.get(Integer.valueOf(e.getId())) == e;
    }

    private static boolean hasInByUuid(EntityLookup<Entity> t, Entity e) {
        Map<UUID, Entity> m = byUuid(t);
        return m != null && m.get(e.getUUID()) == e;
    }

    private static boolean putById(EntityLookup<Entity> t, Entity e) {
        Map<Integer, Entity> m = byId(t);
        if (m == null) {
            return false;
        }
        m.put(Integer.valueOf(e.getId()), e);
        return m.get(Integer.valueOf(e.getId())) == e;
    }

    private static boolean putByUuid(EntityLookup<Entity> t, Entity e) {
        Map<UUID, Entity> m = byUuid(t);
        if (m == null) {
            return false;
        }
        m.put(e.getUUID(), e);
        return m.get(e.getUUID()) == e;
    }

    private static EntitySection<Entity> sectionOf(Object mgr, Entity e) {
        Object st = getByType(mgr, EntitySectionStorage.class);
        if (st == null) {
            st = get(mgr, "sectionStorage", "f_157638_");
        }
        if (!(st instanceof EntitySectionStorage)) {
            return null;
        }
        @SuppressWarnings("unchecked")
        EntitySectionStorage<Entity> storage = (EntitySectionStorage<Entity>) st;
        long key = net.minecraft.core.SectionPos.asLong(
                net.minecraft.core.SectionPos.blockToSectionCoord(e.getBlockX()),
                net.minecraft.core.SectionPos.blockToSectionCoord(e.getBlockY()),
                net.minecraft.core.SectionPos.blockToSectionCoord(e.getBlockZ()));
        return storage.getOrCreateSection(key);
    }

    /**
     * 段容器里有没有它。
     *
     * <p>★不能用 {@code getEntities().contains(e)}★：{@code EntitySection#getEntities()} 返回的是
     * <b>{@code Stream<T>}</b>，不是集合（javap 实证：{@code public java.util.stream.Stream<T> getEntities()}）。
     * 用 {@code anyMatch} 逐项比对**实例身份**（同一个对象，不是 equals）。
     */
    private static boolean inSection(Object mgr, Entity e) {
        try {
            EntitySection<Entity> sec = sectionOf(mgr, e);
            if (sec == null || sec.isEmpty()) {
                return false;
            }
            return sec.getEntities().anyMatch(x -> x == e);
        } catch (Throwable t) {
            SilentWatch.note("LocalPlayerReinsert.inSection", t);
            return false;
        }
    }

    private static boolean putSection(Object mgr, Entity e) {
        try {
            EntitySection<Entity> sec = sectionOf(mgr, e);
            if (sec == null) {
                return false;
            }
            sec.add(e);                 // 官方入口（内部是 ClassInstanceMultiMap）
            return inSection(mgr, e);   // 写完再读一遍核对，不靠"调用了就算成功"
        } catch (Throwable t) {
            SilentWatch.note("LocalPlayerReinsert.putSection", t);
            return false;
        }
    }

    private static Object get(Object node, String... names) {
        if (node == null) {
            return null;
        }
        try {
            for (Class<?> c = node.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (String n : names) {
                    Field f = fieldNamed(c, n);
                    if (f == null) {
                        continue;
                    }
                    return f.get(node);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("LocalPlayerReinsert.get", t);
        }
        return null;
    }

    /** 【修695】按名字取句柄（只在首次解析，之后走缓存；MISS 也缓存，避免每 tick 重复 NoSuchField）。 */
    private static Field fieldNamed(Class<?> c, String n) {
        String key = "f:" + c.getName() + "#" + n;
        if (FIELD_MISS.contains(key)) {
            return null;
        }
        Field cached = FIELD_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        try {
            Field f = c.getDeclaredField(n);
            f.setAccessible(true);
            FIELD_CACHE.put(key, f);
            return f;
        } catch (NoSuchFieldException e) {
            FIELD_MISS.add(key);
            return null;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "客户端回插=巡" + ROUNDS.get() + "/放" + PUTS.get() + "/段" + SECTION_PUTS.get()
                + (MISS.get() > 0L ? "/缺" + MISS.get() : "")
                + (BLOCKED.get() > 0L ? "/挡" + BLOCKED.get() : "")
                + "（" + last + "）";
    }
}
