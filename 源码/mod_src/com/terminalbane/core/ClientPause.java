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
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft", false,
                    ClientPause.class.getClassLoader());
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            if (mc == null) {
                lastLoading = false;
                return false;
            }
            Object overlay = mcClass.getMethod("getOverlay").invoke(mc);
            lastLoading = overlay != null;
            return lastLoading;
        } catch (Throwable t) {
            return false;
        }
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
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft", false,
                    ClientPause.class.getClassLoader());
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            if (mc == null) {
                last = false;
                return false;
            }
            Object v = mcClass.getMethod("isPaused").invoke(mc);
            last = v instanceof Boolean && (Boolean) v;
            return last;
        } catch (Throwable t) {
            return false;
        }
    }
}
