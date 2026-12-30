package com.terminalbane.core;

/**
 * 【修759】指标快照：FPS / TPS / 实体数 / 内存 / tick / 玩家数。
 *
 * <p>全部**反射 + dist 门控**取数：本类在 common 侧，专用服上不该去碰客户端类
 * （仓库既有规矩：client 半边要拆开或走 {@link ClientReflect}）。
 */
public final class BaneMetrics {

    private static volatile long lastTickNanos;
    private static volatile int lastTickCount = -1;
    private static volatile double tps = -1.0D;
    private static volatile int fpsCache = -1;
    private static volatile long fpsAt;

    private BaneMetrics() {
    }

    /** 每 tick 由 {@code GuardTicker.tick} 调用；用 2 秒窗口算 TPS。 */
    public static void noteTick(int tickCount) {
        try {
            long now = System.nanoTime();
            int last = lastTickCount;
            long lastNs = lastTickNanos;
            if (last < 0 || lastNs == 0L) {
                lastTickCount = tickCount;
                lastTickNanos = now;
                return;
            }
            long dt = now - lastNs;
            if (dt >= 2000L * 1000L * 1000L) {
                int dn = tickCount - last;
                double sec = dt / 1.0E9D;
                tps = sec > 0 ? (dn / sec) : -1.0D;
                lastTickCount = tickCount;
                lastTickNanos = now;
            }
        } catch (Throwable ignored) {
            /* 允许：指标采集失败不能影响 tick */
        }
    }

    /** FPS：反射 {@code Minecraft.getFps()}（1.20.1 公开方法，SRG m_260875_）；非客户端返回 -1。 */
    /**
     * 当前帧率。
     *
     * <p>【修779】原来反射 `Minecraft.getFps()` —— 运行期是 SRG 名，反射必然失败（一直 -1）。
     * 现在反射**我方**的 client 侧类（类名不受 reobf 影响），那边是强类型调用。
     */
    static int fps() {
        long now = System.currentTimeMillis();
        if (now - fpsAt < 900L && fpsCache >= 0) {
            return fpsCache;
        }
        fpsAt = now;
        try {
            Class<?> c = Class.forName("com.terminalbane.client.BaneClientMetrics");
            Object v = c.getMethod("fps").invoke(null);
            fpsCache = (v instanceof Integer) ? ((Integer) v).intValue() : -1;
        } catch (Throwable t) {
            fpsCache = -1;
        }
        return fpsCache;
    }

    /** 实体数：优先客户端渲染列表（反射 Iterable 计数），否则 -1。 */
    /** 客户端实体数（同样改走 client 侧强类型，2026-11-24 实测原来恒为 0）。 */
    static int entities() {
        try {
            Class<?> c = Class.forName("com.terminalbane.client.BaneClientMetrics");
            Object v = c.getMethod("entities").invoke(null);
            return (v instanceof Integer) ? ((Integer) v).intValue() : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    static long memUsedMb() {
        try {
            Runtime r = Runtime.getRuntime();
            return (r.totalMemory() - r.freeMemory()) / (1024 * 1024);
        } catch (Throwable t) {
            return -1;
        }
    }

    static long memMaxMb() {
        try {
            return Runtime.getRuntime().maxMemory() / (1024 * 1024);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** JSON 快照（手拼，避免引入序列化依赖）。 */
    public static String json(int tick, int players, boolean serverReady) {
        int f = fps();
        int e = entities();
        double t = tps;
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"ok\":true");
        sb.append(",\"fps\":").append(f);
        sb.append(",\"tps\":").append(t < 0 ? "null" : String.format(java.util.Locale.US, "%.2f", t));
        sb.append(",\"entities\":").append(e);
        sb.append(",\"players\":").append(players);
        sb.append(",\"tick\":").append(tick);
        sb.append(",\"server\":").append(serverReady);
        sb.append(",\"memUsedMb\":").append(memUsedMb());
        sb.append(",\"memMaxMb\":").append(memMaxMb());
        sb.append('}');
        return sb.toString();
    }

    /** 给诊断行用的一行。 */
    public static String line() {
        return "fps=" + fps() + " tps=" + (tps < 0 ? "?" : String.format(java.util.Locale.US, "%.1f", tps))
                + " 实体=" + entities() + " 内存=" + memUsedMb() + "/" + memMaxMb() + "MB";
    }
}
