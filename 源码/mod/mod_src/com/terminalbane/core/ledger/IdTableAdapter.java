package com.terminalbane.core.ledger;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修941】**静态 id 血量表适配器**（反编译实证：绿虫子就是这么存血的）。
 *
 * <p>实证（`accelerator_mod-0.0.6f` 的 `GreenSilverfish`）：
 * <pre>
 * getHealth()      → CURRENT.apply(this)                // 读表
 * getMaxHealth()   → MAX.apply(this)                    // 读表
 * setHealth(float) → if (AMConfig.HEALTH_LOCK) return;   // ← 血量锁，直接拒绝
 *                    if (client) return;
 *                    if (ICU.isStorageLocked()) return;
 *                    ICU.obtaining(entityId, Form.CURRENT, 200.0f)   // 写静态表
 * </pre>
 * 也就是说：血量在 `com.pillow.accelerator.common.main.map.ICU` 的**静态表**里，
 * 键是**实体 id**（int），而且 `setHealth` 被配置开关直接锁死 —— 改实体字段 / 调 setHealth 全无效。
 *
 * <p>本适配器只认**形状**：静态 `Map`，键类型是 `int/Integer/UUID/String`，值是
 * `Number` / 数值数组 / 带血量字段的对象。命中就把"该实体那一项"改成目标值（不是删表 ——
 * 删了对方会按默认值重建，等于没改）。
 */
public final class IdTableAdapter implements LedgerAdapter {

    private static final java.util.concurrent.atomic.AtomicLong HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    @Override
    public String name() {
        return "id-table";
    }

    @Override
    public int priority() {
        return 26;
    }

    @Override
    public boolean applies(Entity target) {
        return LedgerRegistry.mayTouch(target) && hasTable(target);
    }

    @Override
    public boolean writeHealth(Entity target, float value, Player actor) {
        return write(target, Math.max(0.0F, value), false);
    }

    @Override
    public boolean kill(Entity target, Player actor) {
        boolean ok = write(target, 0.0F, true);
        if (ok) {
            try {
                target.setRemoved(Entity.RemovalReason.DISCARDED);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        return ok;
    }

    private static boolean hasTable(Entity target) {
        ModuleIndex.JarModel m = ModuleIndex.of(target);
        if (m == null) {
            return false;
        }
        for (ModuleIndex.ClassModel cm : m.classes) {
            for (ModuleIndex.Hook h : cm.hooks) {
                if ((h.kind == 0 || h.kind == 1) && h.rawType != null
                        && Map.class.isAssignableFrom(h.rawType) && idKey(h.elemType)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 【修972】★全局渲染/BossBar 静态表缓存★
     *
     * <p>为什么必须跨 jar：{@code ModuleIndex.of(target)} 只返回**实体自己所在的 jar**。
     * 而"屏幕上那条血条"往往是别的 mod 画的 —— 本机实证：实体来自 外部生物模组/ds，
     * 血条却由 {@code com.pillow.accelerator.client.renderer.CustomBossBarRenderer#BAR_DATA} 画
     * （静态 {@code Map<Integer, BossBarData>}，只有 updateBar，**没有任何 removeBar**）。
     * 于是杀了怪、实体没了，那条血条永远留在原位 —— 因为我们的清理压根没扫到那个 jar。
     *
     * <p>做法：把所有 jar 里"类名含 bossbar / client+render 且名下有静态 Map"的类缓存下来（只建一次），
     * kill 时按 实体 id / UUID / 对象引用 三种 key 直接摘条目。
     */
    private static volatile java.util.List<Object[]> GLOBAL_RENDER;

    private static java.util.List<Object[]> globalRenderTables() {
        java.util.List<Object[]> out = GLOBAL_RENDER;
        if (out != null) {
            return out;
        }
        synchronized (IdTableAdapter.class) {
            if (GLOBAL_RENDER != null) {
                return GLOBAL_RENDER;
            }
            java.util.List<Object[]> acc = new java.util.ArrayList<Object[]>(8);
            try {
                for (String jar : ModuleIndex.jars()) {
                    ModuleIndex.JarModel m = ModuleIndex.modelOf(jar);
                    if (m == null) {
                        continue;
                    }
                    for (ModuleIndex.ClassModel cm : m.classes) {
                        if (cm.ref == null) {
                            continue;
                        }
                        String cn = cm.name == null ? "" : cm.name.toLowerCase(java.util.Locale.ROOT);
                        // 【修972b】收窄命中面：旧规则「client + render」会把贴图/图层/配置表一起收进来，
                        //   然后按 Integer/UUID 无差别 remove ⇒ 误删无关条目。只认名字里带 bossbar 的类，
                        //   或者同时含 render + bar 的类（本机实测那条 BAR_DATA 属于后者）。
                        boolean render = cn.contains("bossbar")
                                || (cn.contains("render") && cn.contains("bar"));
                        if (!render) {
                            continue;
                        }
                        for (ModuleIndex.Hook h : cm.hooks) {
                            if (h.kind != 0 || h.rawType == null || h.member == null) {
                                continue;
                            }
                            if (!Map.class.isAssignableFrom(h.rawType)) {
                                continue;
                            }
                            acc.add(new Object[]{cm.ref, h.member});
                        }
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：索引不可用就退回原路径 */
            }
            GLOBAL_RENDER = acc;
            return acc;
        }
    }

    /** 【修972b】待摘条目（实体 id / uuid / 实体引用 三键快照）。 */
    private static final java.util.Queue<Object[]> PENDING =
            new java.util.concurrent.ConcurrentLinkedQueue<Object[]>();

    /**
     * 【修972】跨 jar 摘血条条目（实体已死但血条还在的场景）。
     *
     * <p>【修972b】三条硬约束（都是 22:08 渲染线程 NPE 引出的）：
     * ① 只在**客户端主线程**改第三方 Map —— 对方那份 {@code BAR_DATA} 是普通 HashMap，
     *    只有 {@code updateBar}、没有 {@code removeBar}，跨线程 remove 等于自己造并发崩；
     * ② 删除前先看**值的类型**：值是数字/字符串/布尔这类"不是血条数据"的直接跳过（防误删整数键表）；
     * ③ 队列有上限，客户端不在时投递不无限涨。
     *
     * <p>非主线程调用 ⇒ 入队，由 {@code LevelRenderGuardMixin}（渲染线程）每帧调用 {@link #drainPending()} 执行。
     */
    public static void purgeGlobalRenderTables(Entity target) {
        try {
            if (target == null) {
                return;
            }
            Object[] snap = new Object[]{Integer.valueOf(target.getId()), target.getUUID(), target};
            if (!clientMainThread()) {
                if (PENDING.size() < 64) {
                    PENDING.offer(snap);
                }
                return;
            }
            purgeNow(snap);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("IdTableAdapter.purgeGlobalRenderTables", t);
        }
    }

    /** 【修972b】客户端主线程执行入口（由渲染闸每帧调用；服务端进程里是空操作）。 */
    public static void drainPending() {
        try {
            if (PENDING.isEmpty() || !clientMainThread()) {
                return;
            }
            Object[] snap;
            int guard = 0;
            while ((snap = PENDING.poll()) != null && guard++ < 16) {
                purgeNow(snap);
            }
        } catch (Throwable ignored) {
            /* 允许：摘表失败不影响渲染 */
        }
    }

    /**
     * 当前线程是不是客户端主线程（渲染线程）。
     *
     * <p>【修1002】原实现按 **Mojmap 名**反射 {@code Minecraft.getInstance()/isSameThread()}：
     * 运行期是 SRG（{@code m_91087_}/{@code m_} 系），{@code getMethod("getInstance")} 必抛
     * {@code NoSuchMethodException} ⇒ 这里**永久返回 false**（不是崩溃，但"已在渲染线程"的快路径
     * 从来没走过，每次都被当成外部线程去投递）。现在改成直接认线程名（原版客户端主线程名固定
     * {@code "Render thread"}），零反射、零映射名依赖；判不出仍返回 false（最坏只晚一帧）。
     */
    private static boolean clientMainThread() {
        try {
            Thread t = Thread.currentThread();
            String name = t == null ? null : t.getName();
            return name != null && name.startsWith("Render thread");
        } catch (Throwable ignored) {
            /* 允许：名字读不到 ⇒ 当外部线程走投递（宁可晚一帧，也不跨线程改别人的表） */
        }
        return false;
    }

    // 【修1002】原来缓存的两个反射 Method（MC_INSTANCE/MC_SAME_THREAD）随 Mojmap 名一起删掉：
    //   它们在这套 SRG 运行期永远是 null，留着只会让人以为"有缓存所以很快"。

    /** 【修972b】值的形态像不像"血条数据"：数字/字符串/布尔/集合 ⇒ 不是，别动。 */
    private static boolean looksLikeBarValue(Object v) {
        if (v == null) {
            return false;
        }
        Class<?> c = v.getClass();
        if (c == String.class || c == Boolean.class || c == Character.class) {
            return false;
        }
        if (Number.class.isAssignableFrom(c)) {
            return false;
        }
        String n = c.getName();
        return !n.startsWith("java.") && !n.startsWith("javax.") && !n.startsWith("it.unimi.");
    }

    private static void purgeNow(Object[] snap) {
        try {
            Integer id = (Integer) snap[0];
            java.util.UUID uid = (java.util.UUID) snap[1];
            Entity target = (Entity) snap[2];
            java.util.List<Object[]> tables = globalRenderTables();
            if (tables.isEmpty()) {
                return;
            }
            for (Object[] pair : tables) {
                try {
                    Object raw = Reflect.staticField((Class<?>) pair[0], (String) pair[1]);
                    if (!(raw instanceof Map<?, ?>)) {
                        continue;
                    }
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> map = (Map<Object, Object>) raw;
                    boolean hit = false;
                    // 【修993】删除一律走复核（对手可能覆写 remove 假成功）
                    if (looksLikeBarValue(map.get(id))) {
                        hit = com.terminalbane.core.ProxyMapAudit.removeVerified(map, id) || hit;
                    }
                    if (uid != null && looksLikeBarValue(map.get(uid))) {
                        hit = com.terminalbane.core.ProxyMapAudit.removeVerified(map, uid) || hit;
                    }
                    if (target != null && looksLikeBarValue(map.get(target))) {
                        hit = com.terminalbane.core.ProxyMapAudit.removeVerified(map, target) || hit;
                    }
                    if (hit) {
                        com.terminalbane.core.GuardEvents.reportThrottled(
                                "barPurge972:" + ((Class<?>) pair[0]).getName(),
                                "[修972 跨jar血条清理] 已摘下残留血条条目｜表="
                                        + ((Class<?>) pair[0]).getSimpleName() + "#" + pair[1]
                                        + "｜实体 id=" + id);
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个表失败继续 */
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("IdTableAdapter.purgeNow", t);
        }
    }

    private static boolean idKey(Class<?> t) {
        return t == int.class || t == Integer.class || t == java.util.UUID.class || t == String.class;
    }

    private static boolean write(Entity target, float value, boolean kill) {
        try {
            // 【修972】血条可能在**别的 jar** 里（本机：accelerator 的 CustomBossBarRenderer#BAR_DATA）
            //   ⇒ 每刀先按 id/UUID/对象三种 key 跨 jar 摘一次，再走"实体自己那个 jar"的常规路径。
            if (kill) {
                purgeGlobalRenderTables(target);
            }
            ModuleIndex.JarModel m = ModuleIndex.of(target);
            if (m == null) {
                return false;
            }
            boolean any = false;
            for (ModuleIndex.ClassModel cm : m.classes) {
                if (cm.ref == null || !Reflect.allowed(cm.ref)) {
                    continue;
                }
                for (ModuleIndex.Hook h : cm.hooks) {
                    if (h.kind != 0 && h.kind != 1) {
                        continue;
                    }
                    if (h.rawType == null || !Map.class.isAssignableFrom(h.rawType) || !idKey(h.elemType)) {
                        continue;
                    }
                    Object container = h.kind == 0
                            ? Reflect.staticField(cm.ref, h.member)
                            : Reflect.callStatic(cm.ref, h.member, null);
                    if (!(container instanceof Map<?, ?> raw)) {
                        continue;
                    }
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> map = (Map<Object, Object>) raw;
                    Object key = keyFor(map, h.elemType, target);
                    if (key == null) {
                        continue;
                    }
                    try {
                        Object old = map.get(key);
                        if (old == null && !map.containsKey(key)) {
                            continue;
                        }
                        // 【修964】渲染/boss 条静态表：kill 时直接摘条目，不能只把 displayedHealth 写 0
                        //   （GreenSilverfish 的 CustomBossBarRenderer#BAR_DATA 会继续在原位置画血条）。
                        String cn = cm.name == null ? "" : cm.name.toLowerCase(java.util.Locale.ROOT);
                        boolean renderTable = cn.contains("bossbar")
                                || (cn.contains("client") && cn.contains("render"));
                        if (kill && renderTable) {
                            map.remove(key);
                            any = true;
                            if (HITS.get() < 3) {
                                last = cm.name + "#" + h.member + "[" + key + "]=removed";
                            }
                            continue;
                        }
                        Object fresh = rewrite(old, value, kill);
                        if (fresh != null) {
                            map.put(key, fresh);
                            any = true;
                            if (HITS.get() < 3) {
                                last = cm.name + "#" + h.member + "[" + key + "]=" + value;
                            }
                        }
                    } catch (Throwable ignored) {
                        /* 单个键失败继续 */
                    }
                }
            }
            if (any && !kill) {
                // 【修947】★写表必须读回★：accelerator 的 BAR_DATA 是 Map<Integer,BossBarData>，
                //   `displayedHealth` 命中 isHealthField ⇒ 旧实现写了个"显示字段"就 return true，
                //   而真正读血的 ICU 表没动 ⇒ 假成功，把 id-form 挡在 27 后面永远轮不到。
                float now = readHealth(target);
                if (now >= 0.0F && Math.abs(now - value) > 0.01F) {
                    com.terminalbane.core.GuardEvents.reportThrottled(
                            "idTableNoEffect:" + target.getClass().getName(),
                            "[修947 静态血表] 未生效（只改了无关字段）｜" + target.getClass().getSimpleName()
                                    + "→" + value + "｜读回=" + now);
                    return false;
                }
            }
            if (any && kill) {
                // 【修1027 · P2-6】kill 也要读回（11-27 P1-5 未闭环）：旧实现只要"某个静态表里 put 过"
                //   就算处决成功 ⇒ 可能改的是无关显示字段。读回仍>0 ⇒ 交给后面的适配器（id-form 等）。
                float nowKill = readHealth(target);
                if (nowKill >= 0.0F && nowKill > 0.01F) {
                    com.terminalbane.core.GuardEvents.reportThrottled(
                            "idTableKillNoEffect:" + target.getClass().getName(),
                            "[修1027 静态血表] kill 未生效（读回仍>0）｜"
                                    + target.getClass().getSimpleName() + "｜读回=" + nowKill);
                    return false;
                }
            }
            if (any) {
                HITS.incrementAndGet();
                last = target.getClass().getSimpleName() + "→" + value + "（" + last + "）";
                com.terminalbane.core.GuardEvents.reportThrottled("idTable:" + target.getUUID(),
                        "[修941 静态血表] 已写入｜" + last);
                try {
                    com.terminalbane.core.ActionLedger.cause("修941 静态血表", "写入", last);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            return any;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("IdTableAdapter.write", t);
            return false;
        }
    }

    /** 按 map 现有键类型取"本实体"的键（兼容 int 固定宽度表：ICU 用 entityId 做键）。 */
    private static Object keyFor(Map<Object, Object> map, Class<?> elemType, Entity target) {
        try {
            if (elemType == int.class || elemType == Integer.class) {
                return Integer.valueOf(target.getId());
            }
            if (elemType == java.util.UUID.class) {
                return target.getUUID();
            }
            if (elemType == String.class) {
                // 两种常见写法：id 字符串 / uuid 字符串
                if (map.containsKey(String.valueOf(target.getId()))) {
                    return String.valueOf(target.getId());
                }
                return target.getUUID().toString();
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return null;
    }

    /** 把旧值换成新值：Number → 数值；数组 → 清零；对象 → 写血量/无敌字段。 */
    private static Object rewrite(Object old, float value, boolean kill) {
        // 【修952】★按原类型回写★：旧实现把 Float 写成 Double、任意 Number 写成 Integer，
        //   对方 `(Float) map.get(id)` / `longValue()` 直接 ClassCastException（历史 14:52 崩服同型）。
        if (old instanceof Float) {
            return Float.valueOf(value);
        }
        if (old instanceof Double) {
            return Double.valueOf(value);
        }
        if (old instanceof Long) {
            return Long.valueOf((long) value);
        }
        if (old instanceof Integer) {
            return Integer.valueOf((int) value);
        }
        if (old instanceof Short) {
            return Short.valueOf((short) value);
        }
        if (old instanceof Byte) {
            return Byte.valueOf((byte) value);
        }
        if (old instanceof float[] fa) {
            java.util.Arrays.fill(fa, value);
            return fa;
        }
        if (old instanceof double[] da) {
            java.util.Arrays.fill(da, value);
            return da;
        }
        if (old instanceof int[] ia) {
            java.util.Arrays.fill(ia, (int) value);
            return ia;
        }
        if (old != null) {
            boolean touched = writeFields(old, value);
            if (touched) {
                return old;   // 原地改
            }
        }
        return null;
    }

    /** 在"值对象"上写血量字段 + 清自定义无敌帧（`customInvulnerableTime` 这类）。 */
    private static boolean writeFields(Object o, float value) {
        boolean any = false;
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String cn = c.getName();
            if (cn.startsWith("java.") || cn.startsWith("net.minecraft.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                try {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> t = f.getType();
                    boolean numeric = t == float.class || t == Float.class
                            || t == double.class || t == Double.class
                            || t == int.class || t == Integer.class;
                    if (!numeric) {
                        continue;
                    }
                    String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                    boolean hp = FieldMirrorAdapter.isHealthField(n);
                    boolean iFrame = n.contains("invulnerable") || n.contains("iframe")
                            || n.contains("iframes") || n.contains("hurtresistant");
                    if (!hp && !iFrame) {
                        continue;
                    }
                    f.setAccessible(true);
                    float v = hp ? value : 0.0F;
                    if (t == double.class || t == Double.class) {
                        f.setDouble(o, v);
                    } else if (t == int.class || t == Integer.class) {
                        f.setInt(o, (int) v);
                    } else {
                        f.setFloat(o, v);
                    }
                    any = true;
                } catch (Throwable ignored) {
                    /* 单个字段失败继续 */
                }
            }
        }
        return any;
    }

    /** 【修947】读回实体可见血量（非生物返回 -1）。 */
    private static float readHealth(Entity target) {
        try {
            return target instanceof LivingEntity le ? le.getHealth() : -1.0F;
        } catch (Throwable t) {
            return -1.0F;
        }
    }

    public static String line() {
        return "静态血表=" + HITS.get() + "（末次 " + last + "）";
    }
}