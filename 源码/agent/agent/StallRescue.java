package com.terminalbane.agent;

/**
 * 【修484 · 车21】停摆抢救：由 **mod 侧观察位**（跑在 MC 的 tick 线程上，对手的结构判据不会碰它）
 * 反射调用，用来在我方关键后台线程"被冻住"时接管。
 *
 * <p><b>为什么用"重启"而不是"唤醒"</b>：JDK17 的 {@code Thread.resume()} 已永久不可用
 * （直接调用抛 {@code UnsupportedOperationException}），所以"唤醒一条被挂起的线程"这条路走不通；
 * 但**新起一条线程**完全不受旧线程被挂起的影响 ⇒ 用"重启"代替"唤醒"，让心跳与取证重新落盘。
 *
 * <p><b>本局实证</b>（2026-09-27 22:52 局）：{@code hb.txt} 只写到 uptime=5s，之后 169 秒一行不落；
 * {@code tb-stall-dump-alive.txt} 只留下 RUN 一行；而两条线程在转储里都"活着、状态正常"
 * ⇒ 外部完全看不出异常，mod 侧因此误判成"第三方扫栈"且**没有动手**（resume 0 次）。
 *
 * <p>诚实边界：① 只重启"我方"关键线程（心跳落盘 / 停滞取证），不动游戏线程；
 * ② 若对手是"杀线程"（不是挂线程），本类照样能重新起线；③ 全部 try/catch，绝不因为抢救本身影响游戏。
 */
public final class StallRescue {

    /** 被 mod 侧点名抢救的次数。 */
    public static final java.util.concurrent.atomic.AtomicLong RESTARTS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修1050】审查 P2-9：抢救线程只保留一条（旧实现每次调用都新建 `tb-hb-rescue`，多次抢救 = 线程泄漏）。 */
    private static volatile Thread rescueThread = null;

    private StallRescue() {
    }

    /** mod 侧调用（反射）。返回一句话摘要（进台账）。 */
    public static String restartAll() {
        StringBuilder sb = new StringBuilder();
        // ① 心跳续命线程：独立线程，即使原来那条被挂住，这条照样落盘
        try {
            Thread alive = rescueThread;
            if (alive != null && alive.isAlive()) {
                sb.append("hb=already(").append(alive.getName()).append(") ");
                throw new IllegalStateException("rescue alive");
            }
            Thread t = new Thread(new Runnable() {
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(5000L);
                            LastGasp.rescueBeat();
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "tb-hb-rescue");
            t.setDaemon(true);
            t.start();
            rescueThread = t;
            sb.append("hb+");
        } catch (IllegalStateException alive) {
            // 已有存活线程 ⇒ 不重复创建
        } catch (Throwable ignored) {
        }
        // ② 停滞取证再起一份（老的那条若被冻住，这条接管）
        try {
            BootStallDump.start();
            sb.append("dump+");
        } catch (Throwable ignored) {
        }
        RESTARTS.incrementAndGet();
        try {
            LastGasp.note("RESCUE mod 侧判我方停摆 ⇒ 重启关键线程（第 " + RESTARTS.get() + " 次｜" + sb + "）");
                            ActionLedger.record("stall", "停摆处置：" + sb + "｜" + ThreadGuard.hiddenSummary());
        } catch (Throwable ignored) {
        }
        try {
            AgentLog.warn("[修484 停摆抢救] mod 侧判我方停摆 ⇒ 已重启关键线程（" + sb + "）");
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    /** 抢救次数（供自证行）。 */
    public static long restarts() {
        return RESTARTS.get();
    }
}