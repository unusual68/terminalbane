package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

final class SwordHealthGate {
    static final AtomicInteger watched = new AtomicInteger();
    static void watch(Player actor, Entity target, String source) {
        watched.incrementAndGet();
        if ("reenter".equals(source) && SwordEntry.claim(actor, target, "nested")) {
            throw new AssertionError("reentrant hit");
        }
    }
}

final class TrustedClock {
    static long millis;
    static long monoMillis() { return millis; }
}

final class SilentWatch {
    static void note(String source, Throwable t) {
        if (!source.equals("SwordEntry.claim.time") || !(t instanceof IllegalStateException)) {
            throw new AssertionError(source, t);
        }
    }
}
