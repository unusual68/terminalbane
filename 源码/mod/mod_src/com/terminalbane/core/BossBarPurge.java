package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.BossEvent;
import net.minecraft.world.entity.Entity;

/**
 * 【修1039】**通用 Boss 血条清理**（不点名任何 mod）：处决/收容成功后清屏幕上方残留血条。
 *
 * <p>背景（13:51 局）：用户"用剑打篡改型Boss屏幕上方还会有血条"。实测该局篡改型Boss jar 已 .disabled，
 * 血条可能是上一局残留 / 其它 boss（外部生物模组 某实体模组 ThirdParty）被第三方重加。修法刻意做成**通用**：
 * <ul>
 *   <li><b>登记</b>：{@link #noteDead(Entity)} 记录目标名/UUID/强引用（60 秒窗），并让 {@link GhostRegistry}
 *       记住它（客户端清道夫 {@code EntityPurgeClient#janitorBossBars} 就是按幽灵名单清的）；</li>
 *   <li><b>立即清</b>：{@link IdTableAdapter#purgeGlobalRenderTables(Entity)}（修972 跨 jar render 表/accelerator
 *       {@code BAR_DATA} 同一入口）；服务端再尽力遍历实体上的 {@link BossEvent} 字段，把标题命中名字的 bar
 *       对所有在线玩家 {@code removePlayer/removeAllPlayers}（拿不到就跳过，不阻断）；</li>
 *   <li><b>周期补清</b>：{@link #tickServer(MinecraftServer)} 每 5 秒对名单重做一次（防第三方重加），
 *       并重新投递 render 表清理；名单 60 秒过期。</li>
 * </ul>
 *
 * <p>客户端清道夫日志统一打 {@code [血条] 已清理：X}（{@link #noteClientCleared(int)}），可 grep 验收。
 * 计数：{@code [血条] 清单=N/清=M/补=K}。
 */
public final class BossBarPurge {

    /** 名单保留时长（ms）：杀/收容后 60 秒内持续补清。 */
    private static final long TTL_MS = 60_000L;
    /** 名单上限（防对手刷不同名字）。 */
    private static final int MAX_TARGETS = 64;
    /** 服务端补清节流（5 秒）。 */
    private static final long SERVER_TICK_MS = 5000L;

    /** 名字 → 过期时刻。 */
    private static final Map<String, Long> NAMES = new ConcurrentHashMap<String, Long>();
    /** 目标（强引用 60 秒；用于周期补投 render 表清理）。 */
    private static final Map<Integer, Object[]> TARGETS = new ConcurrentHashMap<Integer, Object[]>();

    /**
     * 【20261224 性能】按实体类缓存"可能装 BossEvent 的实例字段"（含父类）。
     * <p>旧实现每次清扫（5 秒一次）都对每个实体的整条父类链 getDeclaredFields + setAccessible +
     * 对所有非静态字段反射 get（包括 int/String/集合），是 BossBarPurge 在 GuardTicker 未计时区里
     * 的主要成本之一。现在每类只解析一次字段表，之后只 get 候选类型的字段。
     */
    private static final ClassValue<Field[]> BOSS_FIELDS = new ClassValue<Field[]>() {
        @Override
        protected Field[] computeValue(Class<?> type) {
            java.util.ArrayList<Field> out = new java.util.ArrayList<Field>();
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    // 只保留"可装 BossEvent"的字段：BossEvent 子类、Object、BossEvent 实现的接口/父类型；
                    // 数值/字符串/集合等不可能装 BossEvent 的字段不再每次反射读取。
                    if (!(BossEvent.class.isAssignableFrom(ft) || ft.isAssignableFrom(BossEvent.class))) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        out.add(f);
                    } catch (Throwable ignored) {
                        /* 允许：不可读字段跳过 */
                    }
                }
            }
            return out.toArray(new Field[0]);
        }
    };

    private static Field[] bossFieldsOf(Class<?> c) {
        try {
            return c == null ? new Field[0] : BOSS_FIELDS.get(c);
        } catch (Throwable t) {
            return new Field[0];
        }
    }

    public static final AtomicLong NOTED = new AtomicLong();
    public static final AtomicLong SERVER_REPURGES = new AtomicLong();
    public static final AtomicLong CLIENT_CLEARED = new AtomicLong();
    public static final AtomicLong BAR_REMOVED = new AtomicLong();
    private static volatile long lastServerTickMs;
    private static volatile String last = "-";

    private BossBarPurge() {
    }

    /**
     * 登记一个"已处决/已收容"目标：立即清 render 表 + 服务端 bar，并纳入 60 秒补清名单。
     * 失败也调用（用户要求"失败也尝试"）。
     */
    public static void noteDead(Entity target) {
        try {
            if (target == null) {
                return;
            }
            String name = null;
            try {
                name = target.getName().getString();
            } catch (Throwable t) {
                SilentWatch.note("BossBarPurge.noteName", t);
            }
            long now0 = TrustedClock.monoMillis();
            // 【修1297】按别名登记：显示名 / 类简名 / 类型注册名 / 通用 :<id> 尾号，
            // 因为 Boss 条标题未必等于实体显示名（部分模组用 "<名称>:"+id）。
            try {
                for (String a : aliasesOf(target)) {
                    if (a != null && !a.isEmpty()) {
                        NAMES.put(a, Long.valueOf(now0 + TTL_MS));
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("BossBarPurge.aliases", t);
            }
            if (name != null && !name.isEmpty()) {
                NAMES.put(name, Long.valueOf(now0 + TTL_MS));
            }
            TARGETS.put(Integer.valueOf(System.identityHashCode(target)),
                    new Object[]{name, Long.valueOf(now0 + TTL_MS), target});
            if (NAMES.size() > MAX_TARGETS) {
                // 【修1081-M12】淘汰最旧而不是 clear()：原来一超限把刚登记的目标一起丢，
                //   批量处决时越靠后的目标越"刚登记越没保护"。
                evictOldest();
            }
            NOTED.incrementAndGet();
            // ① 修972 同款：跨 jar render 表（含 accelerator BAR_DATA）按 id/uuid/对象身份清
            try {
                com.terminalbane.core.ledger.IdTableAdapter.purgeGlobalRenderTables(target);
            } catch (Throwable t) {
                SilentWatch.note("BossBarPurge.renderTables", t);
            }
            // ② 让客户端幽灵清道夫优先扫它（她/它的模型与血条都按这个名单清）
            try {
                GhostRegistry.rememberGhost(target);
            } catch (Throwable t) {
                SilentWatch.note("BossBarPurge.rememberGhost", t);
            }
            // ③ 服务端：遍历实体上的 BossEvent 字段（不认 mod），标题命中名字就移除
            // 【修1081-M12】全维度扫描加 1 秒全局限频：批量处决几百目标时每目标一次全扫是 O(N²) 卡顿源；
            //   批内未扫到的目标由 5 秒周期补清（tickServer）与客户端 overlay 兜底。
            try {
                if (target.level() instanceof ServerLevel && Suppressor.rateLimit("bossBarImmediateScan", 1000L)) {
                    MinecraftServer srv = target.getServer();
                    if (srv != null) {
                        int n = removeServerBarsNearby(srv, name, target);
                        if (n > 0) {
                            BAR_REMOVED.addAndGet(n);
                            last = "立即清 bar=" + n;
                        }
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("BossBarPurge.serverBars", t);
            }
            GuardEvents.reportThrottled("bossBarPurge1039:" + (name == null ? "-" : name),
                    "[血条] 已登记待清理：" + (name == null ? "?" : name)
                            + "（render 表+客户端 overlay+服务端 bar，60 秒内补清）");
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.noteDead", t);
        }
    }

    /** 【修1081-M12】超限时淘汰最旧一条（按过期时刻最早），不再整体 clear。 */
    private static void evictOldest() {
        try {
            String oldestName = null;
            long oldestUntil = Long.MAX_VALUE;
            for (Map.Entry<String, Long> en : NAMES.entrySet()) {
                Long until = en.getValue();
                if (until != null && until.longValue() < oldestUntil) {
                    oldestUntil = until.longValue();
                    oldestName = en.getKey();
                }
            }
            if (oldestName != null) {
                NAMES.remove(oldestName);
            }
            // TARGETS 同步淘汰对应（按 name 匹配其强引用）
            Integer oldestTid = null;
            long oldestTt = Long.MAX_VALUE;
            for (Map.Entry<Integer, Object[]> en : TARGETS.entrySet()) {
                Object[] v = en.getValue();
                if (v == null || v.length < 2 || !(v[1] instanceof Long until)) {
                    continue;
                }
                if (until.longValue() < oldestTt) {
                    oldestTt = until.longValue();
                    oldestTid = en.getKey();
                }
            }
            if (oldestTid != null) {
                TARGETS.remove(oldestTid);
            }
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.evictOldest", t);
        }
    }

    /** 【修1081-M12】去色等值匹配：忽略 § 颜色码与首尾空白后比较。 */
    private static boolean equalLoose(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        return stripColor(a).equalsIgnoreCase(stripColor(b));
    }

    private static String stripColor(String s) {
        if (s == null) {
            return "";
        }
        return s.replaceAll("§[0-9a-fk-orA-FK-OR]", "").trim();
    }

    /** 客户端清道夫用：当前有效名单（已过期自动剔除）。 */
    public static List<String> deadNames() {        try {
            long now = TrustedClock.monoMillis();
            List<String> out = new ArrayList<String>();
            java.util.Iterator<Map.Entry<String, Long>> it = NAMES.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Long> en = it.next();
                Long until = en.getValue();
                if (until == null || now > until.longValue()) {
                    it.remove();
                    continue;
                }
                out.add(en.getKey());
            }
            return out;
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.deadNames", t);
            return Collections.emptyList();
        }
    }

    /** 客户端清道夫清完后回报（打一行 `[血条] 已清理：X`）。 */
    public static void noteClientCleared(int n) {
        try {
            if (n <= 0) {
                return;
            }
            CLIENT_CLEARED.addAndGet(n);
            last = "客户端清=" + n + "/累计=" + CLIENT_CLEARED.get();
            GuardEvents.report("[血条] 已清理：" + n + "（客户端 Boss 条残留）");
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.noteClientCleared", t);
        }
    }

    /** 服务端周期补清（每 5 秒；防第三方重加）。由 GuardTicker 驱动。 */
    public static void tickServer(MinecraftServer server) {
        try {
            if (server == null || !server.isRunning() || server.isStopped() || !server.isSameThread()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastServerTickMs < SERVER_TICK_MS) {
                return;
            }
            lastServerTickMs = now;
            if (TARGETS.isEmpty()) {
                return;
            }
            int repurged = 0;
            java.util.Iterator<Map.Entry<Integer, Object[]>> it = TARGETS.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Integer, Object[]> en = it.next();
                Object[] v = en.getValue();
                if (v == null || v.length < 3 || !(v[2] instanceof Entity target)) {
                    it.remove();
                    continue;
                }
                Long until = v[1] instanceof Long l ? l : null;
                if (until == null || now > until.longValue()) {
                    it.remove();
                    continue;
                }
                try {
                    com.terminalbane.core.ledger.IdTableAdapter.purgeGlobalRenderTables(target);
                    repurged++;
                } catch (Throwable t) {
                    SilentWatch.note("BossBarPurge.repurge", t);
                }
            }
            if (repurged > 0) {
                SERVER_REPURGES.addAndGet(repurged);
                last = "服务端补投 render 清=" + repurged + "/累计=" + SERVER_REPURGES.get();
            }
            // 【修1297】服务端周期补扫：按别名/id 尾号匹配所有实体上的 BossEvent，确保重加的条也清掉
            try {
                int swept = sweepDeadBars(server);
                if (swept > 0) {
                    BAR_REMOVED.addAndGet(swept);
                    last = "周期清 bar=" + swept + "/累计=" + BAR_REMOVED.get();
                }
            } catch (Throwable t) {
                SilentWatch.note("BossBarPurge.sweepDeadBars", t);
            }
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.tickServer", t);
        }
    }

    // ------------------------------------------------------------------ 服务端 BossEvent 反射
    /**
     * 遍历**目标所在维度全部实体**的字段，找标题命中 name 的 {@link BossEvent}，对所有在线玩家移除。
     * 不认 mod 名、不打开任何新类加载（只用运行期已加载对象）；拿不到就跳过（client overlay 清道夫兜底）。
     */
    private static int removeServerBarsNearby(MinecraftServer server, String name, Entity near) {
        try {
            if (server == null || near == null) {
                return 0;
            }
            int n = 0;
            for (ServerLevel lv : server.getAllLevels()) {
                for (Entity e : StoragePurger.copyAll(EntityTablePurge.allEntities(lv))) {
                    if (e == null) {
                        continue;
                    }
                    for (Field f : bossFieldsOf(e.getClass())) {
                        try {
                            Object v = f.get(e);
                            if (v instanceof BossEvent bar) {
                                n += removeBarFromPlayers(server, bar, near);
                            }
                        } catch (Throwable t) {
                            /* 允许：不可读字段跳过 */
                        }
                    }
                }
            }
            return n;
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.removeServerBarsNearby", t);
            return 0;
        }
    }

    /** 【修1297】单趟扫所有实体上的 BossEvent：标题命中任一在册目标（别名/尾号 id）就清掉。 */
    private static int sweepDeadBars(MinecraftServer server) {
        int n = 0;
        try {
            if (server == null || TARGETS.isEmpty()) {
                return 0;
            }
            long now = TrustedClock.monoMillis();
            List<Entity> live = new ArrayList<Entity>();
            for (Object[] v : TARGETS.values()) {
                if (v == null || v.length < 3 || !(v[2] instanceof Entity t)) {
                    continue;
                }
                Long until = v[1] instanceof Long l ? l : null;
                if (until != null && now <= until.longValue()) {
                    live.add(t);
                }
            }
            if (live.isEmpty()) {
                return 0;
            }
            for (ServerLevel lv : server.getAllLevels()) {
                for (Entity e : StoragePurger.copyAll(EntityTablePurge.allEntities(lv))) {
                    if (e == null) {
                        continue;
                    }
                    for (Field f : bossFieldsOf(e.getClass())) {
                        try {
                            Object v = f.get(e);
                            if (!(v instanceof BossEvent bar)) {
                                continue;
                            }
                            String title = titleOf(bar);
                            if (title == null) {
                                continue;
                            }
                            for (Entity t : live) {
                                if (matchesTarget(t, title)) {
                                    n += removeBarFromPlayers(server, bar, t);
                                    break;
                                }
                            }
                        } catch (Throwable t) {
                            /* 允许：不可读字段跳过 */
                        }
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.sweepDeadBars", t);
        }
        return n;
    }

    /** 按候选名找无参 public 方法（运行时 SRG 名优先，官方名兜底；都没有返回 null）。 */
    private static Method findMethodByName(Class<?> c, String... names) {
        if (c == null || names == null) {
            return null;
        }
        for (String n : names) {
            try {
                Method m = c.getMethod(n);
                if (m.getParameterCount() == 0) {
                    return m;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 按候选名 + 任一候选参数类型找 1 参 public 方法（如 removePlayer 的 ServerPlayer/Player）。 */
    private static Method findMethodByParam(Class<?> c, String[] names, Class<?>[] paramTypes) {
        if (c == null || names == null || paramTypes == null) {
            return null;
        }
        for (String n : names) {
            for (Class<?> pt : paramTypes) {
                try {
                    Method m = c.getMethod(n, pt);
                    return m;
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** 若 bar 标题命中目标（别名/尾号 id）⇒ 对所有在线玩家 removePlayer/removeAllPlayers 并补发移除包。 */
    private static int removeBarFromPlayers(MinecraftServer server, Object bar, Object match) {
        try {
            if (bar == null || match == null) {
                return 0;
            }
            String title = titleOf(bar);
            if (title == null) {
                return 0;
            }
            boolean hit;
            if (match instanceof Entity target) {
                hit = matchesTarget(target, title);
            } else {
                String name = String.valueOf(match);
                hit = !name.isEmpty() && equalLoose(title, name);
            }
            if (!hit) {
                return 0;
            }
            int n = 0;
            // 【20261223-4】运行时是 SRG 名（removeAllPlayers=m_7706_、removePlayer=m_6539_，且参数是 ServerPlayer）：
            //   旧代码只按官方名/Player.class 反射 ⇒ 实机恒 NoSuchMethodException（只剩发移除包兜底）。
            Method all = findMethodByName(bar.getClass(), "m_7706_", "removeAllPlayers");
            if (all != null) {
                try {
                    all.setAccessible(true);
                    all.invoke(bar);
                    n++;
                } catch (Throwable t) {
                    SilentWatch.note("BossBarPurge.removeAll", t);
                }
            }
            Method rm = findMethodByParam(bar.getClass(), new String[]{"m_6539_", "removePlayer"},
                    new Class<?>[]{net.minecraft.server.level.ServerPlayer.class,
                            net.minecraft.world.entity.player.Player.class});
            if (rm != null) {
                for (net.minecraft.server.level.ServerPlayer sp : server.getPlayerList().getPlayers()) {
                    try {
                        rm.setAccessible(true);
                        rm.invoke(bar, sp);
                        n++;
                    } catch (Throwable t) {
                        SilentWatch.note("BossBarPurge.removePlayer", t);
                    }
                }
            }
            // 【修1297】硬保证：即使 removeAllPlayers 反射失败，也点名给所有玩家发 REMOVE 包
            try {
                if (sendRemovePacket(server, bar)) {
                    n++;
                }
            } catch (Throwable t) {
                SilentWatch.note("BossBarPurge.sendRemove", t);
            }
            if (n > 0) {
                GuardEvents.reportThrottled("bossBarRemoved1039:" + title,
                        "[血条] 已清理：" + title + "（服务端 BossEvent 移除 " + n + " 次）");
            }
            return n;
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.removeBarFromPlayers", t);
            return 0;
        }
    }

    /** 按 bar 的 UUID 给所有玩家补发移除包。 */
    private static boolean sendRemovePacket(MinecraftServer server, Object bar) {
        try {
            java.util.UUID id = null;
            for (Method m : bar.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == java.util.UUID.class) {
                    m.setAccessible(true);
                    Object r = m.invoke(bar);
                    if (r instanceof java.util.UUID u) {
                        id = u;
                        break;
                    }
                }
            }
            if (id == null) {
                return false;
            }
            net.minecraft.network.protocol.game.ClientboundBossEventPacket pkt =
                    net.minecraft.network.protocol.game.ClientboundBossEventPacket.createRemovePacket(id);
            for (net.minecraft.server.level.ServerPlayer sp : server.getPlayerList().getPlayers()) {
                try {
                    sp.connection.send(pkt);
                } catch (Throwable t) {
                    SilentWatch.note("BossBarPurge.sendRemove.player", t);
                }
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.sendRemovePacket", t);
            return false;
        }
    }

    /** 【修1297】别名：显示名 / 类简名 / 类型注册名（含命名空间）/ 标题 id 形式。 */
    private static List<String> aliasesOf(Entity target) {
        List<String> out = new ArrayList<String>();
        if (target == null) {
            return out;
        }
        try {
            String n = target.getName().getString();
            if (n != null && !n.isEmpty()) {
                out.add(n);
            }
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.alias.name", t);
        }
        try {
            out.add(target.getClass().getSimpleName());
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.alias.class", t);
        }
        try {
            net.minecraft.resources.ResourceLocation rl =
                    net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(target.getType());
            if (rl != null) {
                out.add(rl.toString());
                out.add(rl.getPath());
            }
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.alias.type", t);
        }
        return out;
    }

    /** 标题是否属于该目标（去色后）：别名包含 / 以 ":<id>"、"#<id>"、" <id>" 结尾。 */
    private static boolean matchesTarget(Entity target, String title) {
        if (target == null || title == null) {
            return false;
        }
        String t = stripColor(title);
        if (t.isEmpty()) {
            return false;
        }
        for (String a : aliasesOf(target)) {
            String s = stripColor(a);
            if (s.length() >= 4 && (t.equalsIgnoreCase(s) || t.contains(s))) {
                return true;
            }
        }
        try {
            int id = target.getId();
            if (id <= 0) {
                return false;
            }
            String idStr = String.valueOf(id);
            return t.endsWith(":" + idStr) || t.endsWith("#" + idStr)
                    || t.endsWith(" " + idStr) || t.endsWith("[" + idStr + "]");
        } catch (Throwable t2) {
            return false;
        }
    }

    /** 【修1297】服务端闸门用：标题是否命中任一在册目标的别名/尾号 id。 */
    public static boolean isDeadTitle(String title) {
        try {
            if (title == null || TARGETS.isEmpty()) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            for (Object[] v : TARGETS.values()) {
                if (v == null || v.length < 3 || !(v[2] instanceof Entity t)) {
                    continue;
                }
                Long until = v[1] instanceof Long l ? l : null;
                if (until != null && now > until.longValue()) {
                    continue;
                }
                if (matchesTarget(t, title)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.isDeadTitle", t);
        }
        return false;
    }

    /** 反射取 bar 标题（0 参 + 返回 Component；运行期 SRG 名不敏感）。 */
    private static String titleOf(Object bar) {
        try {
            for (Method m : bar.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == Component.class) {
                    Object r = m.invoke(bar);
                    if (r instanceof Component c) {
                        return c.getString();
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BossBarPurge.titleOf", t);
        }
        return null;
    }

    public static String line() {
        return "[血条] 清单=" + NAMES.size() + "/登记" + NOTED.get() + "/补" + SERVER_REPURGES.get()
                + "/客户端清" + CLIENT_CLEARED.get() + "（" + last + "）";
    }
}
