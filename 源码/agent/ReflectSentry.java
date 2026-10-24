package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修460 · 取长补短之刀B（agent 侧）：反射哨兵（对 reflectstrip / mixinstrip 的对等反制）】。
 *
 * <p>对手实证：「回响物语2.0.0」的 {@code GuardTransformer} 有 {@code reflectstrip}（剥反射）
 * 与 {@code mixinstrip}（剥 mixin）两个开关。它们打我们的方式不是"正面对轰"，而是**抽掉我们赖以工作的机制**：
 * 反射调用点被改哑、mixin 被剥掉 ⇒ 我们的链静默停摆。
 *
 * <p>本类是"哨兵"——每 20s 做**三件我们已经确认可用的反射动作**，任何一件失败就是铁证级的信号：
 * <ol>
 *   <li>{@code Class.forName("com.terminalbane.core.BaneCore")}（我方 mod 类 + 类加载反射可用）；</li>
 *   <li>{@code BaneConfig.class.getField("safeMode").getBoolean(null)}（字段反射可用；接手轮从
 *       {@code codeDefense} 改正 —— 那个字段根本不存在，原来必然误报）；</li>
 *   <li>读 mod 侧 {@code GuardTicker.lastTickMs}（跨类加载器反射 + 我方双驱动入口还在）。</li>
 * </ol>
 * 失败 ⇒ 台账点名（分 kind 计数）+ **立即补课找回**（{@code ServiceWatch.repair}：把原版类上的桥/改写重铺）。
 */
public final class ReflectSentry {

    /** 类加载反射失败次数。 */
    public static final AtomicLong CNF_FAIL = new AtomicLong();
    /** 字段反射失败次数。 */
    public static final AtomicLong FIELD_FAIL = new AtomicLong();
    /** 跨类加载器反射失败次数。 */
    public static final AtomicLong CROSS_FAIL = new AtomicLong();
    /** 检查轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long TICK_MS = 60000L;
    /** 【车45S】补课找回的限频：反射哨兵失败时不再每轮都 `ServiceWatch.repair`（一局 19 次纯白干）。 */
    private static volatile long LAST_REPAIR_MS = 0L;
    private static final long REPAIR_MIN_GAP_MS = 300000L;
    private static volatile boolean started = false;
    private static volatile long lastMs = 0L;
    /** 【CR87a】"曾经见过"标记：只有见过之后消失才算被摘；开局没加载 ≠ 被 detach（懒加载误报）。 */
    private static volatile boolean SEEN_CORE = false;
    private static volatile boolean SEEN_CFG = false;
    private static volatile boolean SEEN_GUARD = false;

    private ReflectSentry() {
    }

    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (started) {
            return;
        }
        started = true;
        ThreadGuard.runLoop("reflectsentry", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        check(inst);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        AgentLog.info("[修460 反射哨兵] 已接线（每 60s 三连自证；失败 ⇒ 降噪点名，补课 ≥5 分钟一次）");
    }

    private static void check(Instrumentation inst) {
        ROUNDS.incrementAndGet();
        long now = TrustedClock.monoMillis();
        if (now - lastMs < TICK_MS - 1000L) {
            return;
        }
        lastMs = now;
        boolean bad = false;
        // ① 定位我方核心类（【车45EE ·修595】改走 Instrumentation 已加载名单——agent 与 mod 跨模块，
        //   原先用自身 CL 的 Class.forName 永远 CNFE ⇒ 慢性误报）
        Class<?> core = findLoaded(inst, "com.terminalbane.core.BaneCore");
        if (core == null) {
            if (SEEN_CORE) {
                CNF_FAIL.incrementAndGet();
                bad = true;
                AgentLog.throttled("rs-1", "[修460 反射哨兵] ①已加载类中找不到我方核心类 BaneCore"
                        + "⇒ 疑被 detach/exclude（累计 " + CNF_FAIL.get() + "）");
            } else {
                // 【CR87a】BaneCore 是懒加载的：开局几轮没加载 ≠ 被摘。见过一次之后消失才是铁证。
                AgentLog.infoOnce("rs-1-lazy", "[修460 反射哨兵] ①核心类尚未加载（懒加载，暂不告警）");
            }
        } else {
            SEEN_CORE = true;
        }
        // ② 字段反射（【车45EE ·修595】同样走已加载名单）
        try {
            Class<?> cfgCls = findLoaded(inst, "com.terminalbane.core.BaneConfig");
            if (cfgCls == null) {
                if (SEEN_CFG) {
                    throw new ClassNotFoundException("BaneConfig 未在已加载名单");
                }
                // 【CR87a】同①：未加载时只记一次，不当作 reflectstrip。
                AgentLog.infoOnce("rs-2-lazy", "[修460 反射哨兵] ②配置类尚未加载（懒加载，暂不告警）");
            } else {
                SEEN_CFG = true;
                // 【接手轮 · 复核 P2】原来读的是 `codeDefense` —— BaneConfig 里**没有这个字段**
                //   ⇒ 每次必然 NoSuchFieldException ⇒ FIELD_FAIL 一路涨、日志常驻「疑被 reflectstrip」
                //   （**永久误报**，会掩盖真的 reflectstrip）。这里改读一个**真实存在**的字段：
                //   `safeMode`（public static boolean，BaneConfig:724）。
                Field f = cfgCls.getField("safeMode");
                f.setAccessible(true);
                f.getBoolean(null);
            }
        } catch (Throwable t) {
            FIELD_FAIL.incrementAndGet();
            bad = true;
            AgentLog.throttled("rs-2", "[修460 反射哨兵] ②字段反射失败（读 BaneConfig.safeMode）⇒ 疑被 reflectstrip："
                    + t + "；累计 " + FIELD_FAIL.get());
        }
        // ③ 跨类加载器反射（读 mod 侧 GuardTicker.lastTickMs）
        try {
            Class<?> tk = findLoaded(inst, "com.terminalbane.core.GuardTicker");
            if (tk == null) {
                if (SEEN_GUARD) {
                    CROSS_FAIL.incrementAndGet();
                    bad = true;
                    AgentLog.throttled("rs-3", "[修460 反射哨兵] ③跨类加载器反射：找不到 mod 侧 GuardTicker "
                            + "⇒ 疑被 detach/exclude 或 reflectstrip（累计 " + CROSS_FAIL.get() + "）");
                } else {
                    // 【CR87a】未加载时只记一次；见过之后消失才算被摘。
                    AgentLog.infoOnce("rs-3-lazy", "[修460 反射哨兵] ③GuardTicker 尚未加载（懒加载，暂不告警）");
                }
            } else {
                SEEN_GUARD = true;
                Method m = tk.getDeclaredMethod("tickFromAgent");
                m.setAccessible(true);
            }
        } catch (Throwable t) {
            CROSS_FAIL.incrementAndGet();
            bad = true;
            AgentLog.throttled("rs-3b", "[修460 反射哨兵] ③跨类加载器反射失败（GuardTicker.tickFromAgent）⇒ 累计 "
                    + CROSS_FAIL.get() + "：" + t);
        }
        if (bad) {
            // 【车45S · 限频】不再每轮都补课（一局 19 次纯白干）：≥5 分钟才真跑一次 repair，其余只计数。
            long nowMs = TrustedClock.monoMillis();
            if (nowMs - LAST_REPAIR_MS >= REPAIR_MIN_GAP_MS) {
                LAST_REPAIR_MS = nowMs;
                ServiceWatch.repair("反射哨兵失败");
            } else {
                AgentLog.throttled("rs-repair", "[修460 反射哨兵] 补课已限频（≥5 分钟一次），本轮只计数："
                        + "①=" + CNF_FAIL.get() + " ②=" + FIELD_FAIL.get() + " ③=" + CROSS_FAIL.get());
            }
        }
    }

    private static Class<?> findLoaded(Instrumentation inst, String dotName) {
        try {
            Class<?>[] all = inst == null ? null : inst.getAllLoadedClasses();
            if (all == null) {
                return null;
            }
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                // 【CR85z】副本是"只定义未初始化"的空壳：对它做反射监视只会得到默认值
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                if (c != null && dotName.equals(c.getName())) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 自证行片段。 */
    public static String line() {
        return "反射哨兵=失" + CNF_FAIL.get() + "/" + FIELD_FAIL.get() + "/" + CROSS_FAIL.get()
                + "/巡" + ROUNDS.get();
    }
}