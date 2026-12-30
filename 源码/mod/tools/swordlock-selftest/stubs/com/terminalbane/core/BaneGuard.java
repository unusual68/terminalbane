package com.terminalbane.core;

import net.minecraft.world.entity.player.Player;

/** 自测桩：可控的受保护判据 + 异常注入。 */
public final class BaneGuard {

    private BaneGuard() {
    }

    public static boolean protectedValue = true;
    public static boolean throwOnProtected = false;
    public static int protectedCalls = 0;

    public static boolean protectedNow(Player player) {
        protectedCalls++;
        if (throwOnProtected) {
            throw new IllegalStateException("stub-protected-boom");
        }
        return protectedValue;
    }

    public static void reset() {
        protectedValue = true;
        throwOnProtected = false;
        protectedCalls = 0;
    }
}
