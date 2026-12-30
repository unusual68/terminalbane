package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** Tracks active intervention leases and cancels work when its mode closes. */
public final class ModeSession {
    public enum Scope { ATTACK, DEFENSE }

    @FunctionalInterface
    public interface Cancellation {
        void cancel(String reason);
    }

    private static final int ATTACK = 1;
    private static final int DEFENSE = 2;
    private static final AtomicLong IDS = new AtomicLong();
    private static final AtomicLong EPOCH = new AtomicLong(1L);
    private static final Map<Long, Job> JOBS = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<Cleanup> CLEANUPS = new CopyOnWriteArrayList<>();
    private static volatile int lastMask = -1;
    private static volatile String lastReason = "initial";

    private ModeSession() { }

    public static boolean allowed(Scope scope) {
        reconcile();
        return (currentMask() & bit(scope)) != 0;
    }

    public static Lease begin(Scope scope, String owner, Cancellation cancellation) {
        if (scope == null || !allowed(scope)) return Lease.inactive();
        long id = IDS.incrementAndGet();
        Job job = new Job(id, scope, owner == null ? "?" : owner, cancellation);
        JOBS.put(id, job);
        if (!allowed(scope) && JOBS.remove(id, job)) {
            cancel(job, "mode changed during registration");
            return Lease.inactive();
        }
        return new Lease(id, true);
    }

    public static void onDisabled(Scope scope, Runnable cleanup) {
        if (scope != null && cleanup != null) CLEANUPS.addIfAbsent(new Cleanup(scope, cleanup));
    }

    public static void reconcile() {
        int mask = currentMask();
        int previous = lastMask;
        if (previous == mask) return;
        int lost;
        String why;
        synchronized (ModeSession.class) {
            previous = lastMask;
            mask = currentMask();
            if (previous == mask) return;
            lastMask = mask;
            EPOCH.incrementAndGet();
            lost = previous < 0 ? 0 : previous & ~mask;
            why = reason(mask);
            lastReason = why;
        }
        if (lost == 0) return;
        for (Job job : JOBS.values()) {
            if ((lost & bit(job.scope)) != 0 && JOBS.remove(job.id, job)) cancel(job, why);
        }
        for (Cleanup cleanup : CLEANUPS) {
            if ((lost & bit(cleanup.scope)) != 0) {
                try { cleanup.action.run(); } catch (Throwable t) {
                    SilentWatch.count("ModeSession.cleanup", t);
                }
            }
        }
    }

    public static long epoch() {
        reconcile();
        return EPOCH.get();
    }

    public static int activeCount() {
        reconcile();
        return JOBS.size();
    }

    public static String line() {
        reconcile();
        int mask = currentMask();
        String mode = mask == 0 ? "观察/研究" : mask == (ATTACK | DEFENSE) ? "标准" :
                mask == DEFENSE ? "仅防御" : "自定义";
        return "模式会话=" + mode + "｜epoch=" + EPOCH.get() + "｜活动任务=" + JOBS.size();
    }

    private static int currentMask() {
        try {
            if (DefenseSeal.safeMode() || DefenseSeal.labMode()) return 0;
            int mask = 0;
            if (BaneConfig.combatMaster) mask |= ATTACK;
            boolean defenseWrites = DefenseSeal.damageMode() == 1
                    || (DefenseSeal.damageMode() == 0 && DefenseSeal.immuneDamage());
            if (DefenseSeal.defenseEnabled() && defenseWrites) mask |= DEFENSE;
            return mask;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int bit(Scope scope) {
        return scope == Scope.ATTACK ? ATTACK : DEFENSE;
    }

    private static String reason(int mask) {
        if ((mask & ATTACK) == 0) return "攻击模式关闭";
        if ((mask & DEFENSE) == 0) return "防御模式关闭";
        return "模式切换";
    }

    private static void cancel(Job job, String reason) {
        if (job.cancellation == null) return;
        try { job.cancellation.cancel(reason); } catch (Throwable t) {
            SilentWatch.count("ModeSession.cancel", t);
        }
    }

    private static final class Job {
        final long id;
        final Scope scope;
        final String owner;
        final Cancellation cancellation;
        Job(long id, Scope scope, String owner, Cancellation cancellation) {
            this.id = id; this.scope = scope; this.owner = owner; this.cancellation = cancellation;
        }
    }

    private static final class Cleanup {
        final Scope scope;
        final Runnable action;
        Cleanup(Scope scope, Runnable action) { this.scope = scope; this.action = action; }
        @Override public boolean equals(Object other) {
            return other instanceof Cleanup c && scope == c.scope && action == c.action;
        }
        @Override public int hashCode() { return 31 * scope.hashCode() + System.identityHashCode(action); }
    }

    public static final class Lease implements AutoCloseable {
        private final long id;
        private final boolean active;
        private volatile boolean closed;
        private Lease(long id, boolean active) { this.id = id; this.active = active; }
        static Lease inactive() { return new Lease(0L, false); }
        public boolean active() { return active && !closed && JOBS.containsKey(id); }
        @Override public void close() {
            if (closed) return;
            closed = true;
            if (active) JOBS.remove(id);
        }
    }
}
