package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/** 直接编译生产 SwordEntry，世界、玩家、时钟和后续观察用小桩代替。 */
public final class SwordSelfTest {
    public static void main(String[] args) throws Exception {
        Level world = new Level();
        world.tick = 60;
        Player p = new Player(world), other = new Player(world);
        Entity a = new Entity(), b = new Entity();
        assert SwordEntry.reserve(p, a);
        assert !SwordEntry.claim(p, a, "hurtEnemy");
        assert !SwordEntry.claim(p, a, "sweep");
        assert SwordHealthGate.watched.get() == 0;
        assert SwordEntry.claim(p, b, "sweep");
        assert SwordEntry.claim(other, a, "sweep");
        assert !SwordEntry.reserve(other, a);
        assert SwordHealthGate.watched.get() == 2;
        TrustedClock.millis += 800;
        assert !SwordEntry.reserve(p, a) : "slow tick";
        world.tick++;
        assert SwordEntry.claim(p, a, "reenter");
        assert SwordHealthGate.watched.get() == 3;
        world.tick = 1;
        assert SwordEntry.reserve(p, a) : "world time rollback";
        p.world = new Level();
        p.world.tick = 1;
        assert SwordEntry.reserve(p, a) : "new world, same tick";
        p.world.unavailable = true;
        assert SwordEntry.reserve(p, a);
        assert !SwordEntry.reserve(p, a);
        TrustedClock.millis += 50;
        assert SwordEntry.reserve(p, a) : "clock fallback";
        p.world = world;
        System.out.println("PASS cross-entry, player, target, reentry, clock, world");

        SwordEntry.clearAll();
        assert SwordEntry.sweepReady(p, 0);
        SwordEntry.noteSweep(p, 0);
        assert !SwordEntry.sweepReady(p, 149);
        assert SwordEntry.sweepReady(other, 0);
        SwordEntry.noteSweep(other, 75);
        assert SwordEntry.sweepReady(p, 150);
        assert !SwordEntry.sweepReady(other, 150);
        assert SwordEntry.sweepReady(other, 225);
        SwordEntry.clearAll();
        assert SwordEntry.sweepReady(other, 80) : "server stop";
        System.out.println("PASS 150 ms cooldown isolation and reset");

        assert SwordEntry.reserve(p, a) && SwordEntry.reserve(p, b);
        assert SwordEntry.purgeGone(Map.of(UUID.randomUUID(), a)) == 1;
        assert !SwordEntry.reserve(p, a) && SwordEntry.reserve(p, b);
        assert SwordEntry.purgeGone(null) == 2;
        // 1024 扇形 + 单体 + 单机广播 64，确保中途不会整表清空。
        List<Entity> wave = new ArrayList<>();
        for (int i = 0; i < 1089; i++) {
            Entity e = new Entity();
            wave.add(e);
            assert SwordEntry.reserve(p, e);
        }
        for (Entity e : wave) assert !SwordEntry.reserve(p, e);
        world.tick++;
        for (Entity e : wave) assert SwordEntry.reserve(p, e);
        assert SwordEntry.reserve(other, a);
        for (int i = 0; i < 2400; i++) {
            Entity e = new Entity();
            wave.add(e);
            assert SwordEntry.reserve(p, e);
        }
        assert !SwordEntry.reserve(other, a) : "overflow cannot reset other players";
        assert !SwordEntry.reserve(p, wave.get(wave.size() - 1)) : "newest hit retained";
        assert SwordEntry.purgeGone(null) == 2049 : "2048 targets and 1 other player";
        java.lang.ref.Reference.reachabilityFence(wave);
        System.out.println("PASS identity purge, 1089-target wave, capacity isolation");

        SwordEntry.clearAll();
        int before = SwordHealthGate.watched.get();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return SwordEntry.claim(p, a, "concurrent");
                }));
            }
            start.countDown();
            int winners = 0;
            for (Future<Boolean> result : results) if (result.get()) winners++;
            assert winners == 1 : winners;
            assert SwordHealthGate.watched.get() == before + 1;
        } finally {
            pool.shutdownNow();
        }
        System.out.println("PASS 64 concurrent claims, one winner and one watch");
    }
}
