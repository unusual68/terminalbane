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
 * {@code /storage/emulated/0/FCL/terminalbane-safemode.txt}（**下一次启动**两侧都进安全模式）。
 * 当前局不强制改档：避免把“登录前 1 秒的瞬态”误判成永久故障；玩家可以从告警/HUD 看到异常。
 *
 * <p>为什么有用：这次“看不见方块/走不动”的事故里，服务端/客户端已经坏了，但没有任何一处
 * 主动说“世界健康异常”；只能靠人翻日志。canary 把这条变成一进世界就能看见的断言。
 */
public final class WorldHealthCanary {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");
    private static final int FAIL_THRESHOLD = 3;
    private static final int CHECK_EVERY_TICKS = 100;
    private static final String MARKER = SafeMode.MARKER;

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
            BAD.remove(key);
            return;
        }
        st[0]++;
        st[1] = now;
        if (st[0] >= FAIL_THRESHOLD && st[2] == 0L) {
            st[2] = 1L;
            BAD.add(key);
            LOG.warn("[世界健康] 连续 {} 次异常：{} @ {}（{}）⇒ 已写安全模式标记，下次启动两侧进安全模式",
                    st[0], sp.getName().getString(), sp.blockPosition(), why);
            GuardEvents.reportThrottled("worldHealth:" + key,
                    "[世界健康] 世界追踪异常（" + why + "）⇒ 已写安全模式标记；"
                            + "本局可继续，但下次启动会进安全模式。请把 [诊断]/agent 日志发我。");
            writeMarker(why);
        }
        if (STATE.size() > 256) {
            STATE.entrySet().removeIf(e -> now - e.getValue()[1] > 120_000L);
        }
    }

    private static void writeMarker(String why) {
        try {
            Path p = Paths.get(MARKER);
            if (!Files.exists(p)) {
                Files.write(p, ("由 WorldHealthCanary 自动生成，时间=" + TrustedClock.monoMillis()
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
