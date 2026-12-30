package com.terminalbane.core;

/**
 * 【CR74】单机暂停检测：开菜单/暂停时服务端 tick 会停，tick 哨兵/链矩阵不该误报"被对手冻住"。
 *
 * <p>core 类，不直接符号引用 Minecraft；专用服直接返回 false。
 */
public final class ClientPause {

    private static volatile long lastCheck = 0L;
    private static volatile boolean last = false;
    private static volatile long lastLoadCheck = 0L;
    private static volatile boolean lastLoading = false;

    private ClientPause() {
    }

    /**
     * 【CR85r · 2026-10-23】世界加载期（"准备生成区域中…"）：客户端/服务端 tick 会大段停顿，
     * 哨兵不该把它算成"被对手冻住"。判据用 Forge 的 {@code Minecraft.getOverlay()}（加载遮罩非空）
     * —— 它比 {@code level == null} 更准（后者在换维度时也短暂为 null）。
     */
    public static boolean loading() {
        try {
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist
                    != net.minecraftforge.api.distmarker.Dist.CLIENT) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastLoadCheck < 500L) {
                return lastLoading;
            }
            lastLoadCheck = now;
            // 【修784】原来按 Mojang 名反射 getInstance/getOverlay —— SRG 下必然失败，
            //   结果 loading 恒为 false。改走 ClientReflect（双名兼容）。
            Object overlay = ClientReflect.overlay();
            lastLoading = overlay != null;
            if (lastLoading) {
                lastHitMs = now;   // 【修1101】加载点同样留痕
            }
            return lastLoading;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1101】最近一次"确实处于暂停/加载"的时刻（可信钟）。 */
    private static volatile long lastHitMs = 0L;

    /**
     * 【修1101】暂停/加载的"事后可查"标记。
     *
     * <p>为什么要它：服务端暂停期间**没有任何 tick**，等它恢复时 {@link #paused()} 已经是 false，
     * 于是"暂停造成的空档"会被 {@code 修809}/{@code 修334} 当成"被对手冻住"。
     * 12-03 22:19:47 局就是 `Saving and pausing game...` 停了 25 秒，回来记成一次 24979ms 停摆。
     * 判定方拿这个时刻和"上一 tick 时刻"比：暂停点在两者之间 ⇒ 这段空档不算停摆。
     */
    public static long lastPauseHitMs() {
        return lastHitMs;
    }

    public static boolean paused() {
        try {
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist
                    != net.minecraftforge.api.distmarker.Dist.CLIENT) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < 500L) {
                return last;
            }
            lastCheck = now;
            // 【修784】同上：改走 ClientReflect.paused()（内部 getInstance/isPaused 都做了双名）。
            last = ClientReflect.paused();
            if (!last) {
                // 【20261227 热修】单人 PauseScreen 已经打开、但 isPaused() 尚未/不再为 true 的窗口
                //   （例如界面由脚本/其它模组打开，或暂停位被改写）：
                //   只要当前屏幕是 PauseScreen，就按「暂停中」处理，宁可少报一次停摆，也不要把暂停
                //   当成死锁去刷告警/打断线程/触发 RepeatActionBrake 采样。
                String sn = ClientReflect.screenName();
                if (sn != null && sn.endsWith("PauseScreen")) {
                    last = true;
                }
            }
            if (last) {
                lastHitMs = now;   // 【修1101】暂停点留痕（恢复后仍可回查）
            }
            return last;
        } catch (Throwable t) {
            return false;
        }
    }
}
