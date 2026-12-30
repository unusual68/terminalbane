package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【2026-10-20 · 世界健康 canary】登录后检查“世界还能不能用”，而不是等玩家自己发现。
 *
 * <p>检查三项（都是服务端客观事实，不做任何修复）：
 * <ol>
 *   <li>玩家所在区块真的在服务端加载（{@code getChunkNow(cx,cz) != null}）；</li>
 *   <li>玩家对象真的在维度实体表里（{@code getEntities().get(uuid) == player}）；</li>
 *   <li>{@code player.connection != null}（登录已完成）。</li>
 * </ol>
 *
 * <p>连续 3 次（约 15 秒）失败 ⇒ 记一条 [世界健康] 告警，并写
 * {@code /storage/emulated/0/FCL/terminalbane-world-health.txt} 报告。
 * <b>默认只报告、不自动降级</b>：避免把“登录前 1 秒的瞬态”误判成永久故障。
 * 需要自动写安全模式 marker 时，显式加 JVM 参数
 * {@code -Dterminalbane.worldHealthAutoSafeMode=1}；marker 仍由 {@link SafeMode} 统一读取。
 *
 * <p>为什么有用：这次“看不见方块/走不动”的事故里，服务端/客户端已经坏了，但没有任何一处
 * 主动说“世界健康异常”；只能靠人翻日志。canary 把这条变成一进世界就能看见的断言。
 */
public final class WorldHealthCanary {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");
    private static final int FAIL_THRESHOLD = 3;
    private static final int CHECK_EVERY_TICKS = 100;
    private static final String MARKER = SafeMode.MARKER;
    /** 默认只报告；只有显式系统属性才自动写 marker。 */
    private static final String REPORT = "/storage/emulated/0/FCL/terminalbane-world-health.txt";
    private static final String AUTO_SAFE_PROP = "terminalbane.worldHealthAutoSafeMode";

    /** 维度:UUID → [连续失败次数, 最近检查ms, 已告警(1/0)]。 */
    private static final Map<String, long[]> STATE = new ConcurrentHashMap<>();
    /** 已经判定异常的 维度:UUID。 */
    private static final Set<String> BAD = ConcurrentHashMap.newKeySet();

    private WorldHealthCanary() {
    }

    public static void tick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        try {
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    if (level == null) {
                        continue;
                    }
                    for (ServerPlayer sp : level.players()) {
                        try {
                            if (sp == null || sp.tickCount < 100 || sp.tickCount % CHECK_EVERY_TICKS != 0) {
                                continue;
                            }
                            check(level, sp);
                        } catch (Throwable ignored) {
                            /* 允许：单个玩家检查失败不影响其他人 */
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个维度检查失败不影响其他维度 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许：canary 自身失败不拖累世界 tick */
        }
    }

    private static void check(ServerLevel level, ServerPlayer sp) {
        String key = level.dimension().location() + ":" + sp.getUUID();
        boolean ok;
        String why;
        try {
            int cx = sp.getBlockX() >> 4;
            int cz = sp.getBlockZ() >> 4;
            boolean chunk = level.getChunkSource().getChunkNow(cx, cz) != null;
            boolean inTable = level.getEntities().get(sp.getUUID()) == sp;
            boolean connected = sp.connection != null;
            ok = chunk && inTable && connected;
            why = "chunk=" + chunk + " entityTable=" + inTable + " connection=" + connected;
        } catch (Throwable t) {
            ok = false;
            why = "检查异常：" + t;
        }
        long now = TrustedClock.monoMillis();
        long[] st = STATE.computeIfAbsent(key, k -> new long[]{0L, now, 0L});
        if (ok) {
            st[0] = 0L;
            st[1] = now;
            // 恢复后重新武装：再次异常时应该能再写一份报告（旧版 st[2] 永久为 1）。
            st[2] = 0L;
            BAD.remove(key);
            return;
        }
        st[0]++;
        st[1] = now;
        if (st[0] >= FAIL_THRESHOLD && st[2] == 0L) {
            st[2] = 1L;
            BAD.add(key);
            boolean auto = autoSafeMode();
            LOG.warn("[世界健康] 连续 {} 次异常：{} @ {}（{}）⇒ 已写 {}；自动安全模式={}",
                    st[0], sp.getName().getString(), sp.blockPosition(), why, REPORT, auto ? "开" : "关（默认）");
            GuardEvents.reportThrottled("worldHealth:" + key,
                    "[世界健康] 世界追踪异常（" + why + "）⇒ 已写报告 terminalbane-world-health.txt；"
                            + (auto ? "下次启动会进安全模式。" : "默认只报告，不自动降级。")
                            + "如仍异常，请把 [诊断]/agent 日志发我。");
            writeReport(why);
            if (auto) {
                writeMarker(why);
            }
        }
        if (STATE.size() > 256) {
            STATE.entrySet().removeIf(e -> now - e.getValue()[1] > 120_000L);
        }
    }

    /** 是否显式允许“异常时自动写安全模式 marker”（默认关）。 */
    private static boolean autoSafeMode() {
        try {
            return "1".equals(System.getProperty(AUTO_SAFE_PROP, "0"));
        } catch (Throwable ignored) {
            /* 允许：受限环境读不到属性时按“只报告”处理 */
            return false;
        }
    }

    /** 写“世界健康报告”（默认行为，覆盖上一次报告；不改任何开关）。 */
    private static void writeReport(String why) {
        try {
            Path p = Paths.get(REPORT);
            String ts = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                    .format(new java.util.Date());
            String body = "时间=" + ts + "\n"
                    + "原因=" + why + "\n"
                    + "自动安全模式=" + (autoSafeMode() ? "开" : "关") + "\n"
                    + "说明=默认只报告；需要自动写 marker 时加 -Dterminalbane.worldHealthAutoSafeMode=1。\n"
                    + "删除本文件即清除报告。\n";
            Files.write(p, body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            LOG.warn("[世界健康] 已写报告：{}", REPORT);
        } catch (Throwable t) {
            LOG.warn("[世界健康] 写报告失败（不影响当前局）：{}", t.toString());
        }
    }

    private static void writeMarker(String why) {
        try {
            Path p = Paths.get(MARKER);
            if (!Files.exists(p)) {
                String ts = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                        .format(new java.util.Date());
                Files.write(p, ("由 WorldHealthCanary 生成（仅当 -Dterminalbane.worldHealthAutoSafeMode=1），时间=" + ts
                        + "；原因=" + why + "\n删除本文件即退出安全模式。\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                LOG.warn("[世界健康] 已写安全模式标记：{}", MARKER);
            }
        } catch (Throwable t) {
            LOG.warn("[世界健康] 写安全模式标记失败（不影响当前局）：{}", t.toString());
        }
    }

    /** 当前是否有玩家被判定为世界健康异常（自检/告警用）。 */
    public static boolean degraded() {
        return !BAD.isEmpty();
    }

    public static String line() {
        return degraded() ? "世界健康=异常(" + BAD.size() + ")" : "世界健康=正常";
    }

    /** 【2026-10-21】登出/重生/换维度：清掉该玩家的判定状态，让下一段生命周期重新检查。 */
    public static void forget(java.util.UUID id) {
        if (id == null) {
            return;
        }
        try {
            String suffix = ":" + id;
            STATE.keySet().removeIf(k -> k != null && k.endsWith(suffix));
            BAD.removeIf(k -> k != null && k.endsWith(suffix));
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响后续检查 */
        }
    }

    /** 【2026-10-21】维度卸载：清掉该维度的判定状态（同名新世界不能继承旧结论）。 */
    public static void forgetDimension(String dim) {
        if (dim == null || dim.isEmpty()) {
            return;
        }
        try {
            String prefix = dim + ":";
            STATE.keySet().removeIf(k -> k != null && k.startsWith(prefix));
            BAD.removeIf(k -> k != null && k.startsWith(prefix));
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响后续检查 */
        }
    }

    /** 服务端停止时清空状态（换世界/重登重新判）。 */
    public static void reset() {
        try {
            STATE.clear();
            BAD.clear();
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响退出 */
        }
    }
}
