package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

// 攻击链仅记录选中的对象与顺序；不模拟伤害、掉落内容和实际 tick 耗时。
final class BaneConfig {
    enum LeftClickMode { EXECUTE, HEALTH_CHANGE }
    static LeftClickMode leftClickMode = LeftClickMode.EXECUTE;
    static boolean combatMaster = true, swordSweep = true, leftClickKill = true, swordSectorSweep;
    static double sweepRange = 6, swordSectorRange = 128, swordSectorAngle = 10;
    static int swordSectorMax = 128;
    static double superStyleAreaRadius, superStyleAreaExecuteRadius;
}
final class ModeGate {
    static boolean disabled;
    static boolean noIntervention() { return disabled; }
}
final class BaneCore {
    static final List<Entity> hits = new ArrayList<>();
    static boolean stillInLevel(Entity e) { return e.present; }
    static boolean execute(Entity e, Player p) { return hits.add(e); }
}
final class HealthOnlyAttack {
    static int calls;
    static boolean success;
    static boolean changeHealth(Entity e, Player p, String source) {
        calls++;
        return success && BaneCore.hits.add(e);
    }
}
final class SwordHealthGate {
    static int watches;
    static void watch(Player p, Entity e, String source) { watches++; }
}
final class TrustedClock {
    static long millis = 100;
    static long monoMillis() { return millis; }
}
final class TimeBudget {
    static boolean expired;
    static long deadline(int ms) { assert ms == 8; return 1; }
    static boolean expired(long end) { return expired; }
}
final class SilentWatch {
    static int ignored;
    static void note(String source, Throwable t) { throw new AssertionError(source, t); }
    static void count(String source, Throwable t) {
        if (t instanceof IllegalStateException && "bad candidate".equals(t.getMessage())) { ignored++; return; }
        throw new AssertionError(source, t);
    }
}
final class ClassOrigin {
    static boolean isSelfClass(Class<?> c) { return c == SweepTest.Own.class; }
}
final class StoragePurger {
    static List<Entity> copyAll(Iterable<Entity> entities) {
        List<Entity> all = new ArrayList<>();
        entities.forEach(all::add);
        return all;
    }
}
final class ShellBossCustody { static int trySwingKill(ServerPlayer p, double range, double angle) { return 0; } }
final class GuardEvents { static void reportThrottled(String key, String msg) {} }
final class AdaptiveCombat {
    static void areaDecay(Object... args) {}
    static void areaExecute(Object... args) {}
}
final class KillContext { static void nextTrigger(String trigger) {} }
final class HitLedger {
    enum Path { SWEEP }
    static void hit(Path path, int count) {}
}
