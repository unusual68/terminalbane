package com.terminalbane.core;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.entity.EntityTickList;

/** 对照旧版和当前版的空值护栏；合成输入，只测该方法，不代表游戏 TPS/FPS。 */
public final class TickListBench {
    private static final int SAMPLES = 7, REPEATS = 100;
    private static final com.sun.management.ThreadMXBean THREADS =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static long hashes;
    private static final class Value {
        @Override public int hashCode() { hashes++; return System.identityHashCode(this); }
    }

    private static ServerLevel level(int size) {
        EntityTickList list = new EntityTickList();
        for (int i = 0; i < size; ++i) list.active.put(i, new Value());
        ServerLevel level = new ServerLevel();
        level.replace(list);
        return level;
    }

    private static long allocated() {
        return THREADS.getThreadAllocatedBytes(Thread.currentThread().getId());
    }

    public static void main(String[] args) {
        MinecraftServer server = new MinecraftServer(level(600), level(32), level(0));
        Runnable[] variants = { () -> OldTickListNullGuard.tick(server), () -> TickListNullGuard.tick(server) };
        for (int i = 0; i < 300; i++) for (Runnable r : variants) r.run();
        long[][] ns = new long[2][SAMPLES], bytes = new long[2][SAMPLES];
        long[] calls = new long[2];
        for (int i = 0; i < SAMPLES; ++i) {
            for (int j = 0; j < 2; ++j) {
                int index = (i + j) % 2;
                Runnable r = variants[index];
                hashes = 0;
                long alloc = allocated(), start = System.nanoTime();
                for (int k = 0; k < REPEATS; ++k) r.run();
                ns[index][i] = (System.nanoTime() - start) / REPEATS;
                bytes[index][i] = (allocated() - alloc) / REPEATS;
                calls[index] = hashes / REPEATS;
            }
        }
        for (int i = 0; i < 2; ++i) {
            Arrays.sort(ns[i]);
            Arrays.sort(bytes[i]);
            System.out.printf("%s median/tick: %,d ns, %,d bytes, %,d entity hashCode calls%n",
                    i == 0 ? "baseline" : "current", ns[i][SAMPLES / 2], bytes[i][SAMPLES / 2], calls[i]);
        }
        assert calls[1] == 0;
        assert OldTickListNullGuard.TICKS.get() == TickListNullGuard.TICKS.get();
    }
}
