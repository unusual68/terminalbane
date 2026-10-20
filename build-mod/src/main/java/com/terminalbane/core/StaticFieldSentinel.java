package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;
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
            "teleportGuard", "klassGuardRestore", "storeSentinel", "refSweep", "resourceSentry"
    };
    private static final String[] INT_FIELDS = {"counterLevel"};

    private static volatile long lastMs = 0L;
    private static final Map<String, Object> BASE = new LinkedHashMap<String, Object>();

    private StaticFieldSentinel() {
    }

    /** 我方自己改了这些字段 ⇒ 重拍基线（避免自伤）。 */
    public static void noteSelfWrite() {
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

    private static void write(String name, Object v) {
        try {
            Field f = BaneConfig.class.getField(name);
            if (f.getType() == boolean.class && v instanceof Boolean) {
                f.setBoolean(null, ((Boolean) v).booleanValue());
            } else if (f.getType() == int.class && v instanceof Integer) {
                f.setInt(null, ((Integer) v).intValue());
            }
        } catch (Throwable ignored) {
        }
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
                    Object cur = read(e.getKey());
                    if (cur == null || e.getValue() == null || cur.equals(e.getValue())) {
                        continue;
                    }
                    CHANGED.incrementAndGet();
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                            "[TerminalBane] [修466 静态字段哨兵] 我方字段 {}: {} → {} ⇒ 疑被 StaticFieldRollback / 反射改写"
                                    + "（累计 {} 次；{}）",
                            e.getKey(), e.getValue(), cur, CHANGED.get(),
                            lock ? "锁死档：已回写" : "只记账（档≥3 才回写）");
                    if (lock) {
                        write(e.getKey(), e.getValue());
                        RESTORED.incrementAndGet();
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

    /** 自证行片段。 */
    public static String line() {
        return "静态字段哨兵=改" + CHANGED.get() + "/回写" + RESTORED.get() + "/守" + BASE.size()
                + "/巡" + ROUNDS.get();
    }
}