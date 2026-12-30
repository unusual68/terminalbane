package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修458 · 取长补短之一：事件静音看门狗（通用做法的"自建总线 + 不看你的事件"）】。
 *
 * <p>对手实证（解析结论）：它的 {@code GuardTransformer} 有 {@code mixinstrip / reflectstrip / wrapall / allreturn}
 * 等开关 —— 一旦作用到**我们依赖的 Forge 事件**上，我们的 {@code GuardTicker}（tick 事件驱动）就会**静默停摆**，
 * 表现是"功能突然全没了"，而日志里什么都看不到。
 *
 * <p>补短：给我方主链加**第二条腿**（双驱动）：
 * <ol>
 *   <li>mod 侧 {@code GuardTicker} 每 tick 记 {@code lastTickMs}（并缓存当前 server）；</li>
 *   <li>agent 侧本类每 20s **反射读**该字段（通过 {@code getAllLoadedClasses()} 拿到 mod 的 Class，
 *       不需要任何文件/桥依赖）：<b>值连续 2 轮不变</b>（≈40s）而此前明明在动 ⇒
 *       判定"tick 事件链被剥/被改"，台账点名；</li>
 *   <li>恢复动作：反射调用 mod 侧 {@code GuardTicker.tickFromAgent()} —— 它内部
 *       {@code server.execute(...)}（=**在服务端线程上**）跑一次 tick ⇒ **不依赖 Forge 事件**也能驱动主链。</li>
 * </ol>
 * 安全性：只在服务端线程上执行（mod 侧用 {@code execute} 调度）；读不到字段/类就静默跳过。
 */
public final class TickWatchdog {

    /** 判定"停摆"的连续未变轮数（每轮 20s）。 */
    public static final AtomicLong STALLS = new AtomicLong();
    /** 实际发起的兜底驱动次数（agent 侧视角）。 */
    public static final AtomicLong DRIVES = new AtomicLong();
    /** 巡检轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long TICK_MS = 20000L;
    private static volatile boolean started = false;

    private static Class<?> tickerCls;
    private static Field fLast;
    private static Method mFromAgent;
    private static Method mPausedByMode;
    /** 最近一次巡检是否看到 mod 主动暂停（不是故障计数）。 */
    public static volatile boolean PAUSED_BY_MODE;

    private static long prevValue = -1L;
    private static int unchanged = 0;
    private static boolean worldSeen = false;

    private TickWatchdog() {
    }

    public static void start(final Instrumentation inst) {
        if (started) {
            return;
        }
        started = true;
        ThreadGuard.runLoop("tickwatchdog", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(TICK_MS);
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        tick(inst);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        AgentLog.info("[修458 事件看门狗] 已接线（每 20s 复核 mod 侧 tick 心跳；停摆 ⇒ 服务端线程兜底驱动）");
    }

    private static void tick(Instrumentation inst) {
        ROUNDS.incrementAndGet();
        if (tickerCls == null) {
            tickerCls = findTicker(inst);
            if (tickerCls == null) {
                return;
            }
            try {
                fLast = tickerCls.getDeclaredField("lastTickMs");
                fLast.setAccessible(true);
            } catch (Throwable t) {
                fLast = null;
            }
            try {
                mFromAgent = tickerCls.getDeclaredMethod("tickFromAgent");
                mFromAgent.setAccessible(true);
            } catch (Throwable t) {
                mFromAgent = null;
            }
            try {
                mPausedByMode = tickerCls.getDeclaredMethod("isPausedByMode");
                mPausedByMode.setAccessible(true);
            } catch (Throwable t) {
                mPausedByMode = null;
            }
            AgentLog.info("[修458 事件看门狗] 已挂上 mod 侧 GuardTicker（lastTickMs="
                    + (fLast != null) + "｜tickFromAgent=" + (mFromAgent != null)
                    + "｜主动暂停判据=" + (mPausedByMode != null) + "）");
        }
        // 未取得模式判据（含新 agent + 旧 mod）时不猜测为运行；避免主动停用被当成故障。
        // 恢复后重新建立心跳基线，暂停前积累的一轮停摆不能跨过暂停窗口。
        if (mPausedByMode == null) {
            resetWindow();
            return;
        }
        try {
            PAUSED_BY_MODE = Boolean.TRUE.equals(mPausedByMode.invoke(null));
            if (PAUSED_BY_MODE) {
                resetWindow();
                return;
            }
        } catch (Throwable t) {
            resetWindow();
            return;
        }
        if (fLast == null) {
            return;
        }
        long v;
        try {
            v = fLast.getLong(null);
        } catch (Throwable t) {
            fLast = null;
            return;
        }
        if (v <= 0L) {
            return; // 还没进世界
        }
        if (v != prevValue) {
            prevValue = v;
            unchanged = 0;
            worldSeen = true;
            return;
        }
        if (!worldSeen) {
            return;
        }
        unchanged++;
        if (unchanged >= 2) {
            unchanged = 0;
            STALLS.incrementAndGet();
            AgentLog.warn("[修458 事件看门狗] mod 侧 tick 心跳已停摆 ≥40s（lastTickMs 不再推进）"
                    + " ⇒ 疑被 mixinstrip/reflectstrip/allreturn 剥掉了事件链；"
                    + "已在服务端线程上兜底驱动一次（累计停摆 " + STALLS.get() + " 次）");
            if (mFromAgent != null) {
                try {
                    mFromAgent.invoke(null);
                    DRIVES.incrementAndGet();
                } catch (Throwable t) {
                    AgentLog.warn("[修458 事件看门狗] 兜底驱动失败：" + t);
                }
            }
        }
    }

    private static void resetWindow() {
        prevValue = -1L;
        unchanged = 0;
        worldSeen = false;
    }

    /** 在已加载类里找 mod 侧的 GuardTicker（跨类加载器，只按类名找）。 */
    private static Class<?> findTicker(Instrumentation inst) {
        try {
            Class<?>[] all = inst == null ? null : inst.getAllLoadedClasses();
            if (all == null) {
                return null;
            }
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c != null && "com.terminalbane.core.GuardTicker".equals(c.getName())) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 自证行片段。 */
    public static String line() {
        return "事件看门狗=停" + STALLS.get() + "/驱" + DRIVES.get() + "/巡" + ROUNDS.get()
                + "/主动暂停=" + PAUSED_BY_MODE;
    }
}