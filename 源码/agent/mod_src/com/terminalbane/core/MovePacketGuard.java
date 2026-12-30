package com.terminalbane.core;

import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1299】服务端移动包非法值闸：原版 {@code ServerGamePacketListenerImpl.handleMovePlayer}
 * 开头会检查 x/y/z/yRot/xRot 是否 NaN/Inf，命中就 {@code disconnect("multiplayer.disconnect.invalid_player_movement")}。
 * 第三方模组死亡物品 {@code VanillaEvent#onLivingTick:198} 把客户端坐标写成 NaN 后，玩家会被直接踢出世界。
 * 这里在进入原版处理前拦掉非法移动包：服务端保留上一 tick 的合法位置，不再断开连接。
 */
public final class MovePacketGuard {

    private static final AtomicLong BLOCKED = new AtomicLong();
    private static volatile long lastLogMs;

    private MovePacketGuard() {
    }

    /** @return true = 这个移动包含非法值，调用方应取消它（不要交给原版 disconnect）。 */
    public static boolean shouldCancel(ServerboundMovePlayerPacket packet, String where) {
        try {
            if (packet == null) {
                return false;
            }
            double x = packet.getX(0.0D);
            double y = packet.getY(0.0D);
            double z = packet.getZ(0.0D);
            float yRot = packet.getYRot(0.0F);
            float xRot = packet.getXRot(0.0F);
            boolean bad = !(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                    && Float.isFinite(yRot) && Float.isFinite(xRot));
            if (!bad) {
                return false;
            }
            long n = BLOCKED.incrementAndGet();
            long now = TrustedClock.monoMillis();
            if (now - lastLogMs >= 5000L) {
                lastLogMs = now;
                GuardEvents.reportThrottled("movePacketInvalid",
                        "【修1299 移动包护栏】已拦下非法移动包（where=" + where + "，坐标=("
                                + x + "," + y + "," + z + ")，朝向=(" + yRot + "," + xRot
                                + ")）⇒ 不再交给原版踢人；累计 " + n + " 次");
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("MovePacketGuard.shouldCancel", t);
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "移动包护栏=拦" + BLOCKED.get();
    }
}
