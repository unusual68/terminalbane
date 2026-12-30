package com.terminalbane.client;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 【修 · 2026-10-20】**客户端世界诊断**（每 60 秒一行）：把“看不见方块/走得很慢”变成可判读的数字。
 *
 * <p>记录：玩家所在区块在客户端是否存在、MOVEMENT_SPEED 的 base、TimeStall 是否激活、
 * 区块哨兵计数。下一局只要看这一行就能区分“区块没收到”还是“移速被改成 0”。
 */
public final class WorldDiagClient {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");
    private static volatile long lastMs = 0L;

    private WorldDiagClient() {
    }

    public static void tick() {
        try {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastMs < 60_000L) {
                return;
            }
            lastMs = now;
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) {
                return;
            }
            int cx = mc.player.getBlockX() >> 4;
            int cz = mc.player.getBlockZ() >> 4;
            boolean chunk = false;
            try {
                chunk = mc.level.getChunkSource().getChunkNow(cx, cz) != null;
            } catch (Throwable ignored) {
                /* 允许：读不到就按 false */
            }
            double speed = -1.0D;
            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance ai =
                        mc.player.getAttribute(Attributes.MOVEMENT_SPEED);
                if (ai != null) {
                    speed = ai.getBaseValue();
                }
            } catch (Throwable ignored) {
                /* 允许：读不到就 -1 */
            }
            LOG.info("[诊断] 客户端区块({},{})={}｜移速base={}｜时序删去={}｜区块哨兵={}｜位置=({},{},{})",
                    cx, cz, chunk ? "有" : "空", speed,
                    com.terminalbane.core.TimeStall.isActive() ? "ON" : "off",
                    com.terminalbane.core.ChunkIdentityGuard.line(),
                    String.format("%.1f", mc.player.getX()), String.format("%.1f", mc.player.getY()),
                    String.format("%.1f", mc.player.getZ()));
        } catch (Throwable ignored) {
            /* 允许：诊断失败不影响客户端 tick */
        }
    }
}
