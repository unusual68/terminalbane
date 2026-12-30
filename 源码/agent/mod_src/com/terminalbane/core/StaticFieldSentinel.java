package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修466 · 对等反制之一（mod 侧）：静态字段哨兵（对 {@code StaticFieldRollback}）】。
 *
 * <p>对手 coremod 层的 {@code StaticFieldRollback} 打的是**静态字段**：把第三方的静态状态"回滚"成旧值/默认值
 * —— 我们的开关被悄悄拨回、阈值被改、名单被清零，**没有异常、没有日志**。
 * （它自己则用同一招保护它的静态字段不被我们改。）
 *
 * <p>做法：对**我们自己的一批关键静态字段**拍基线并周期核对（结构判据，不看是谁）：
 * <ol>
 *   <li>反射读值 → 记基线（第一次）；</li>
 *   <li>每 30s 复查：值与本进程内**我们最后认定**的值不一致 ⇒ 台账「字段 X: a→b ⇒ 疑被 StaticFieldRollback / 反射改写」+ 计数；</li>
 *   <li>档位 ≥3（锁死）时**回写**我们的值（默认只记账，避免误伤正常的功能开关操作）；回写后调
 *       {@link FieldIsolation#reBaseline()}，免得字段隔离把我们的回写又当"外部改写"改回去；</li>
 *   <li>{@link #noteSelfWrite()}：我方代码**自己改了这些字段**（如控制台开关）时调用，重拍基线，避免自伤。</li>
 * </ol>
 */
public final class StaticFieldSentinel {

    /** 值被外部改动次数。 */
    public static final AtomicLong CHANGED = new AtomicLong();
    /** 已回写次数（档≥3）。 */
    public static final AtomicLong RESTORED = new AtomicLong();
    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long INTERVAL_MS = 30000L;

    /** 被守护的字段名（boolean / int 两类，取"长期应当稳定"的关键防线开关）。 */
    private static final String[] FIELDS = {
            "codeDefense", "bytecodeGuardEnabled", "nativeDeny", "fieldIsolation", "attrGuard",
            "restoreClasses", "entityListGuard", "typeConsecrate", "semanticKill", "stubbornScrub",
            "kickGuard", "invGuard", "fixWorldTables", "blockBusSwap", "gameruleGuard",
            "teleportGuard", "klassGuardRestore", "storeSentinel", "refSweep", "resourceSentry",
            // 【修693】死亡/护体关键开关也纳入字段哨兵（与 DefenseSeal 双保险）：
            "defenseEnabled", "safeMode", "labMode", "wardDeathGuard",
            "holderWard", "holderWardRead", "holderWardNoRemove", "holderWardInvuln",
            "healthAlwaysFull", "immuneDamage", "immuneDeath",
            "swordPact", "swordPactSticky", "swordGuard",
            "swordParry", "swordRefill", // 【修696】格挡/补剑也纳入字段哨兵
            "dataWriteGuard", "eventUncancelGuard", "attrBaselineFix"
    };
    private static final String[] INT_FIELDS = {"counterLevel", "damageMode"};
    /**
     * 【修1083】攻击关键 int 字段（**被改立即回写**，不等锁死档）：
     * 12-02 局实锤——交战中 damageMode 1 → 0 被对手拉回（修466 只记账，整局降伤）。
     * damageMode 是纯攻击参数（伤害档位模式），用户经控制台改它会走 noteSelfWrite 重拍基线，
     * 立即回写不会跟用户操作打架。counterLevel 是用户可控总闸档位（用户改它不触发哨兵口径，
     * 但同样经 noteSelfWrite 重拍）——保持"档≥3 才回写"，避免跟用户降档操作对顶。
     */
    private static final String[] INT_CRITICAL = {"damageMode"};

    /**
     * 【修1090】击杀链关键开关：被改成 false **立即回写**（不等锁死档）。
     *
     * <p>12-03 实测：这 10 个开关是最近四轮新增的全部击杀手段，但都不在旧哨兵名单里——
     * 对手只要把 {@code executionQueue} 反射写成 false，处决分级就静默失效，日志里连一条告警都没有。
     * 它们全是"纯战术参数"，用户从控制台改会走 {@link ConfigWriteMark#note}，
     * 因此立即回写不会跟正常操作打架。
     */
    private static final String[] CRITICAL_BOOL = {
            "settlementTakeover", "executionQueue", "slotPinpoint", "itemIdentityMark",
            "swordIdentityFix", "distanceSpoof", "attributeSuppress", "aiDisarm",
            "sealOpponentHeal", "sealOpponentRespawn", "semanticKill", "terminalReplay",
            "fieldBacktrack", "fieldIsolation"
    };

    /** 【修1090】逐字段被改次数（桥 top5 用）。 */
    private static final Map<String, AtomicLong> BY_FIELD = new ConcurrentHashMap<String, AtomicLong>();
    /** 【修1090】回写后读回不一致（说明回写没生效/被 JIT 遮挡）。 */
    private static final AtomicLong VERIFY_FAIL = new AtomicLong();

    private static volatile long lastMs = 0L;
    private static final Map<String, Object> BASE = new LinkedHashMap<String, Object>();

    private StaticFieldSentinel() {
    }

    /** 我方自己改了这些字段 ⇒ 重拍基线（避免自伤）。 */
    public static void noteSelfWrite() {
        // 【修693】重拍基线等于“洗掉外部改写证据”，也必须只允许我方内部调用。
        if (!CallerGuard.isInternalCaller("com.terminalbane.core.StaticFieldSentinel")) {
            CallerGuard.report("StaticFieldSentinel.noteSelfWrite", "外部重拍字段哨兵基线");
            return;
        }
        synchronized (BASE) {
            BASE.clear();
            snapshot();
        }
    }

    private static void snapshot() {
        for (int i = 0; i < FIELDS.length; i++) {
            Object v = read(FIELDS[i]);
            if (v != null) {
                BASE.put(FIELDS[i], v);
            }
        }
        for (int i = 0; i < INT_FIELDS.length; i++) {
            Object v = read(INT_FIELDS[i]);
            if (v != null) {
                BASE.put(INT_FIELDS[i], v);
            }
        }
        // 【修1090】自动枚举：覆盖全部非 UI/非阈值的 boolean 开关（检测用，回写仍只走 critical 名单）。
        String[] auto = FieldGuardRegistry.booleans();
        for (int i = 0; i < auto.length; i++) {
            if (BASE.containsKey(auto[i])) {
                continue;
            }
            Object v = read(auto[i]);
            if (v != null) {
                BASE.put(auto[i], v);
            }
        }
    }

    private static Object read(String name) {
        try {
            Field f = BaneConfig.class.getField(name);
            Class<?> t = f.getType();
            if (t == boolean.class) {
                return Boolean.valueOf(f.getBoolean(null));
            }
            if (t == int.class) {
                return Integer.valueOf(f.getInt(null));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【修1090】回写：优先 Unsafe volatile 写（保证跨线程可见），失败再退回反射；写完读回校验。 */
    private static boolean write(String name, Object v) {
        boolean ok = false;
        try {
            if (v instanceof Boolean) {
                ok = DarkWrite.setStaticVolatile(BaneConfig.class, name, v);
            } else if (v instanceof Integer) {
                ok = DarkWrite.setStaticVolatile(BaneConfig.class, name, v);
            }
        } catch (Throwable ignored) {
            /* 允许：退回反射 */
        }
        if (!ok) {
            try {
                Field f = BaneConfig.class.getField(name);
                if (f.getType() == boolean.class && v instanceof Boolean) {
                    f.setBoolean(null, ((Boolean) v).booleanValue());
                    ok = true;
                } else if (f.getType() == int.class && v instanceof Integer) {
                    f.setInt(null, ((Integer) v).intValue());
                    ok = true;
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        // 读回校验：写"成功"但读回不一致 ⇒ 记 VERIFY_FAIL（否则日志会长期骗人）
        Object back = read(name);
        if (!ok || back == null || !back.equals(v)) {
            VERIFY_FAIL.incrementAndGet();
            return false;
        }
        return true;
    }

    /** 由 GuardTicker 每 tick 调用（内部 30s 节流）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            synchronized (BASE) {
                if (BASE.isEmpty()) {
                    snapshot();
                    return;
                }
                boolean lock = CounterLevel.level() >= CounterLevel.LOCK;
                for (Map.Entry<String, Object> e : BASE.entrySet()) {
                    String name = e.getKey();
                    // 【修1090】自写宽限：用户经控制台/桥/菜单刚改过 ⇒ 把这当成新基线，
                    //   不再报"疑被反射改写"，也不会把用户的操作回写掉。
                    if (ConfigWriteMark.recent(name)) {
                        Object mine = ConfigWriteMark.recentValue(name);
                        Object nv = mine != null ? mine : read(name);
                        if (nv != null) {
                            e.setValue(nv);
                        }
                        continue;
                    }
                    Object cur = read(name);
                    if (cur == null || e.getValue() == null || cur.equals(e.getValue())) {
                        continue;
                    }
                    // 【修1094】攻击方向收敛：对手能做的只有「把我们的防线关掉」（true→false）；
                    //   false→true 是用户经菜单/桥把开关打开——BanePages 的 355 个 BooleanOption
                    //   是裸 lambda 赋值，没走 ConfigWriteMark.note（修1090 只补了桥/控制台），
                    //   旧实现会把它当外部改写：12-03 13:34/13:36/13:37 三局连续报
                    //   "swordBlockAnim: false → true 疑被反射改写"，累计到 3 档后还会把用户打开的开关回写成 false。
                    //   这里直接重拍基线，不再计数、不回写。
                    if (e.getValue() instanceof Boolean && cur instanceof Boolean
                            && !((Boolean) e.getValue()).booleanValue()
                            && ((Boolean) cur).booleanValue()) {
                        e.setValue(cur);
                        continue;
                    }
                    CHANGED.incrementAndGet();
                    AtomicLong c = BY_FIELD.get(name);
                    if (c == null) {
                        c = new AtomicLong();
                        BY_FIELD.put(name, c);
                    }
                    c.incrementAndGet();
                    boolean critical = isCritical(name);
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                            "[TerminalBane] [修466 静态字段哨兵] 我方字段 {}: {} → {} ⇒ 疑被 StaticFieldRollback / 反射改写"
                                    + "（累计 {} 次；{}）",
                            name, e.getValue(), cur, CHANGED.get(),
                            critical ? "攻击关键字段：立即回写" : lock ? "锁死档：已回写" : "只记账（档≥3 才回写）");
                    if (lock || critical) {
                        if (write(name, e.getValue())) {
                            RESTORED.incrementAndGet();
                        }
                    }
                }
                if (lock && RESTORED.get() > 0L) {
                    try {
                        FieldIsolation.reBaseline();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修1083】是否攻击关键字段（被改立即回写）。 */
    private static boolean isCritical(String name) {
        for (int i = 0; i < INT_CRITICAL.length; i++) {
            if (INT_CRITICAL[i].equals(name)) {
                return true;
            }
        }
        // 【修1090】击杀链开关：被拨成 false 立即回写
        for (int i = 0; i < CRITICAL_BOOL.length; i++) {
            if (CRITICAL_BOOL[i].equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** 【修1090】被改最多的前 N 个字段（桥「守护健康」用）。 */
    public static String top(int n) {
        try {
            java.util.List<Map.Entry<String, AtomicLong>> list =
                    new java.util.ArrayList<Map.Entry<String, AtomicLong>>(BY_FIELD.entrySet());
            list.sort(new java.util.Comparator<Map.Entry<String, AtomicLong>>() {
                @Override
                public int compare(Map.Entry<String, AtomicLong> a, Map.Entry<String, AtomicLong> b) {
                    return Long.compare(b.getValue().get(), a.getValue().get());
                }
            });
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.size() && i < n; i++) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(list.get(i).getKey()).append('=').append(list.get(i).getValue().get());
            }
            return sb.length() == 0 ? "-" : sb.toString();
        } catch (Throwable t) {
            return "-";
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "静态字段哨兵=改" + CHANGED.get() + "/回写" + RESTORED.get() + "/守" + BASE.size()
                + "/巡" + ROUNDS.get()
                + (VERIFY_FAIL.get() > 0L ? "/回写未生效" + VERIFY_FAIL.get() : "")
                + "｜字段枚举=" + FieldGuardRegistry.booleans().length
                + "｜被打:" + top(3);
    }
}