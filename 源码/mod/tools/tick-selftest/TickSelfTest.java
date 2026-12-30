package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.Util;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.entity.EntityTickList;

import static com.terminalbane.core.TickSegments.*;

public class TickSelfTest {
    static final Thread main = Thread.currentThread();
    private static final int N = 30;

    public static void main(String[] args) throws Exception {
        testSegments();
        testLists();
        testBackgroundRead();
    }

    private static void testSegments() throws Exception {
        Field deadline = TickSegments.class.getDeclaredField("deadline");
        deadline.setAccessible(true);
        for (int cut = 0; cut < N; cut++) {
            reset();
            long runs0 = runs(), stops0 = truncations();
            begin(60_000);
            for (int i = 0; i < cut; i++) assert gate(i, N) == RUN;
            // 模拟预算用完，继续访问剩余所有 gate，不能覆盖第一个断点。
            deadline.setLong(null, System.nanoTime() - 1L);
            for (int i = cut; i < N; i++) assert gate(i, N) == STOP;
            assert lastTruncatedSeg() == cut && cursor() == cut : line();
            assert truncations() - stops0 == 1;
            begin(60_000);
            for (int i = 0; i < N; i++) assert gate(i, N) == (i < cut ? SKIP : RUN);
            assert !truncated() && cursor() == 0 && runs() - runs0 == N;

            // 慢段已经执行过，停在它的下一段（末段之后绕回零）。
            begin(60_000);
            for (int i = 0; i <= cut; i++) assert gate(i, N) == RUN;
            noteSegmentCost(cut, N, System.nanoTime() - 20_000_000L);
            for (int i = cut + 1; i < N; i++) assert gate(i, N) == STOP;
            assert cursor() == (cut + 1) % N && truncations() - stops0 == 2;
            begin(60_000);
            assert gate(cursor(), N) == RUN;
        }
        System.out.println("PASS 30 budget stops + 30 slow segments, including wrap-around");
    }

    private static final class Wrapper {
        final Map<Integer, Object> map = new HashMap<>();
        final Set<Object> set = new HashSet<>();
        final Object cycle = this;
    }

    private static final class ProxyList extends EntityTickList {
        final Wrapper wrapper = new Wrapper();
        final Map<Integer, Object> foreign = new HashMap<>() {
            @Override public int hashCode() { throw new AssertionError("proxy hashCode"); }
            @Override public Set<Map.Entry<Integer, Object>> entrySet() { throw new AssertionError("proxy traversal"); }
        };
    }

    private static void testLists() {
        var level = new ServerLevel();
        var other = new ServerLevel();
        var server = new MinecraftServer(level, other);
        var list = new ProxyList();
        var list2 = new EntityTickList();
        level.replace(list);
        other.replace(list2);
        Object entity = new Object() {
            @Override public int hashCode() { throw new AssertionError("entity hashCode"); }
        };
        list.active.put(0, null);
        list.active.put(1, entity);
        list.active.put(2, null);
        list.iterated = list.active;
        list.passive.put(1, entity);
        list.passive.put(3, null);
        list.wrapper.map.put(1, null);
        list.wrapper.set.add(null);
        list.foreign.put(11, null);
        list2.active.put(0, null);
        server.sameThread = false;
        TickListNullGuard.tick(server);
        server.sameThread = true;
        server.stopped = true;
        TickListNullGuard.tick(server);
        assert TickListNullGuard.TICKS.get() == 0 && list.active.size() == 3;
        server.stopped = false;
        TickListNullGuard.tick(server);
        assert TickListNullGuard.CLEANED.get() == 6 : TickListNullGuard.line();
        assert list.active.size() == 1 && list.active.get(1) == entity;
        assert list.passive.size() == 1 && list.passive.get(1) == entity;
        assert list2.active.isEmpty() && list.wrapper.map.isEmpty() && list.wrapper.set.isEmpty();
        assert list.foreign.containsKey(11);
        TickListNullGuard.tick(server);
        assert TickListNullGuard.CLEANED.get() == 6;
        var replacement = new ProxyList();
        replacement.active.put(9, null);
        level.replace(replacement);
        list.active.put(42, null);
        TickListNullGuard.tick(server);
        assert replacement.active.isEmpty() && list.active.containsKey(42);
        assert TickListNullGuard.CLEANED.get() == 7;
        System.out.println("PASS fastutil, JDK map/set, aliases, proxy, table replacement, thread guards");
    }

    private static void testBackgroundRead() throws Exception {
        NativeWatcher.tick(29_999, false);
        assert Util.jobs.isEmpty();
        NativeWatcher.tick(30_000, false);
        NativeWatcher.tick(300_000, false);
        assert Util.jobs.size() == 1 && NativeWatcher.ROUNDS.get() == 0;
        Thread worker = new Thread(Util.jobs.remove());
        worker.start();
        worker.join(5000L);
        assert !worker.isAlive() && NativeWatcher.ROUNDS.get() == 0;
        NativeWatcher.tick(300_001, false);
        assert NativeWatcher.ROUNDS.get() == 1 && Util.jobs.isEmpty();
        assert Prof.countFor("GT:native提交") == 1 && Prof.countFor("GT:native发布") == 1;

        Field pending = NativeWatcher.class.getDeclaredField("pending");
        pending.setAccessible(true);
        pending.set(null, CompletableFuture.failedFuture(new IllegalStateException("simulated read failure")));
        try {
            NativeWatcher.tick(300_002, false);
            throw new AssertionError("missing failure");
        } catch (CompletionException expected) {
            assert pending.get(null) == null;
        }
        NativeWatcher.tick(300_003, true);
        assert Util.jobs.size() == 1;
        System.out.println("PASS asynchronous read, one job in flight, main-thread publish, recovery");
    }
}
