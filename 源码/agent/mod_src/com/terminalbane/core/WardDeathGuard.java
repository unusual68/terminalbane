package com.terminalbane.core;

import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EJ · 修600】防御端②：**神躯级免死反制**（服务端计数与判据）。
 *
 * <p>判据：{@code wardDeathGuard} 开 ＋ {@link HolderWard#active}（带剑 + 神躯总开关 + 防御总开关）。
 * 命中后由 {@code BaneGuard.onDeath} 拦下死亡并原地复活；由 {@code client/DeathRescue} 在客户端
 * 强关被接管的死亡界面 / 发逃生重生请求。
 */
public final class WardDeathGuard {

    /** 拦下的死亡次数。 */
    public static final AtomicLong DEATHS = new AtomicLong();
    /** 已发出的逃生复活请求次数。 */
    public static final AtomicLong REVIVES = new AtomicLong();

    private WardDeathGuard() {
    }

    /** 神躯级免死是否生效。 */
    public static boolean gate(Player p) {
        try {
            return DefenseSeal.wardDeathGuard() && HolderWard.active(p);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void noteDeath() {
        try {
            DEATHS.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    public static void noteRevive() {
        try {
            REVIVES.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "死界反制=拦" + DEATHS.get() + "/复" + REVIVES.get();
    }
}
