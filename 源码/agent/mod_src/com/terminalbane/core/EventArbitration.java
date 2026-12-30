package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * V10 default-priority event delivery accounting.
 *
 * <p>This class is deliberately pure Java: event adapters provide a surface and
 * an eligibility bit, while this class only counts and judges. It never cancels,
 * reposts, or otherwise changes an event.
 */
public final class EventArbitration {

    /** Fixed audit window; there is intentionally no user-configurable window key. */
    public static final long WINDOW_MS = 10_000L;
    /** A shorter sample is not evidence of event starvation. */
    public static final long MIN_WINDOW_MS = 1000L;

    public enum Surface {
        ATTACK_ENTITY("AttackEntityEvent"),
        LIVING_HURT("LivingHurtEvent");

        public final String label;

        Surface(String label) {
            this.label = label;
        }
    }

    /** NORMAL means no delivery gap; LOST/PARTIAL are audit-only observations. */
    public enum Verdict {
        NORMAL,
        LOST,
        PARTIAL,
        HOLD,
        OUT_OF_SCOPE
    }

    private static final class Counts {
        final AtomicLong observed = new AtomicLong();
        final AtomicLong seen = new AtomicLong();
        final AtomicLong entry = new AtomicLong();
        final AtomicLong ours = new AtomicLong();
        final AtomicLong actions = new AtomicLong();
    }

    private static final Counts[] COUNTS = new Counts[Surface.values().length];
    private static final AtomicLong TOTAL_SEEN = new AtomicLong();
    private static final AtomicLong TOTAL_OURS = new AtomicLong();
    private static final AtomicLong TOTAL_STARVED = new AtomicLong();
    private static final AtomicLong TOTAL_WINDOWS = new AtomicLong();
    private static final AtomicLong TOTAL_LOST = new AtomicLong();
    private static final AtomicLong TOTAL_PARTIAL = new AtomicLong();
    private static long windowStartMs = Long.MIN_VALUE;

    static {
        for (Surface surface : Surface.values()) {
            COUNTS[surface.ordinal()] = new Counts();
        }
    }

    private EventArbitration() {
    }

    /**
     * Pure decision function used by the offline truth table and the runtime.
     * An ineligible event is retained as accounting data but never becomes an
     * alertable LOST/PARTIAL result.
     */
    public static Verdict judge(long seen, long ours, boolean eligible, long windowMs) {
        if (windowMs < MIN_WINDOW_MS) {
            return Verdict.HOLD;
        }
        if (!eligible) {
            return Verdict.OUT_OF_SCOPE;
        }
        if (seen <= 0L || ours >= seen) {
            return Verdict.NORMAL;
        }
        if (ours <= 0L) {
            return Verdict.LOST;
        }
        return Verdict.PARTIAL;
    }

    /** Shared primitive eligibility rule used by both event adapters and mirrors. */
    public static boolean eligible(boolean serverSide, boolean targetPresent, boolean baneSword) {
        return serverSide && targetPresent && baneSword;
    }

    /** Compatibility entry point for pure harnesses; runtime handlers pass the shared eligibility bit. */
    public static void markOursEntry(Surface surface) {
        markOursEntry(surface, true);
    }

    /** Count every invocation of our handler, including mode/config early returns. */
    public static void markOursEntry(Surface surface, boolean eligible) {
        Counts counts = counts(surface);
        counts.entry.incrementAndGet();
        if (eligible) {
            counts.ours.incrementAndGet();
        }
    }

    /** Count the actual feature action separately from handler entry. */
    public static void markAction(Surface surface) {
        counts(surface).actions.incrementAndGet();
    }

    /** Count an event observed by the LOWEST receiveCanceled mirror. */
    public static void markSeen(Surface surface, boolean eligible) {
        Counts counts = counts(surface);
        counts.observed.incrementAndGet();
        if (eligible) {
            counts.seen.incrementAndGet();
        }
    }

    /** Compatibility spelling for pure harnesses; runtime adapters use markSeen. */
    public static void observe(Surface surface, boolean eligible) {
        markSeen(surface, eligible);
    }

    /** Runtime poll using a monotonic JVM clock; no game classes are required here. */
    public static List<Window> poll() {
        return poll(System.nanoTime() / 1_000_000L);
    }

    /** Testable/runtime poll overload. One close represents one fixed 10s window. */
    public static synchronized List<Window> poll(long nowMs) {
        List<Window> out = new ArrayList<Window>();
        if (windowStartMs == Long.MIN_VALUE) {
            windowStartMs = nowMs;
            return out;
        }
        long elapsed = nowMs - windowStartMs;
        if (elapsed < WINDOW_MS) {
            return out;
        }
        windowStartMs = nowMs;
        for (Surface surface : Surface.values()) {
            Counts counts = counts(surface);
            long observed = counts.observed.getAndSet(0L);
            long seen = counts.seen.getAndSet(0L);
            long entry = counts.entry.getAndSet(0L);
            long ours = counts.ours.getAndSet(0L);
            long actions = counts.actions.getAndSet(0L);
            boolean eligible = seen > 0L;
            Verdict verdict = judge(seen, ours, eligible, WINDOW_MS);
            Window window = new Window(surface, observed, seen, entry, ours, actions, eligible, verdict);
            out.add(window);
            TOTAL_WINDOWS.incrementAndGet();
            TOTAL_SEEN.addAndGet(seen);
            TOTAL_OURS.addAndGet(ours);
            if (eligible && seen > ours) {
                TOTAL_STARVED.addAndGet(seen - ours);
                if (verdict == Verdict.LOST) {
                    TOTAL_LOST.incrementAndGet();
                } else if (verdict == Verdict.PARTIAL) {
                    TOTAL_PARTIAL.incrementAndGet();
                }
            }
        }
        return out;
    }

    /** Fixed-source window result. Values are snapshots, safe for UI/ledger use. */
    public static final class Window {
        public final Surface surface;
        public final long observed;
        public final long seen;
        public final long entry;
        public final long ours;
        public final long actions;
        public final boolean eligible;
        public final Verdict verdict;

        Window(Surface surface, long observed, long seen, long entry, long ours,
               long actions, boolean eligible, Verdict verdict) {
            this.surface = surface;
            this.observed = observed;
            this.seen = seen;
            this.entry = entry;
            this.ours = ours;
            this.actions = actions;
            this.eligible = eligible;
            this.verdict = verdict;
        }

        public boolean starved() {
            return eligible && seen > ours
                    && (verdict == Verdict.LOST || verdict == Verdict.PARTIAL);
        }

        public String detail() {
            return "来源=" + surface.label + "｜投" + seen + "｜跑" + ours
                    + "｜入口" + entry + "｜动作" + actions + "｜结论=" + verdict;
        }
    }

    /** Self-evidence: 投=eligible mirror events, 跑=eligible handler entries, 饿=missing events. */
    public static String line() {
        return "事件对账=投" + TOTAL_SEEN.get() + "/跑" + TOTAL_OURS.get()
                + "/饿" + TOTAL_STARVED.get();
    }

    public static long windows() {
        return TOTAL_WINDOWS.get();
    }

    public static long lostWindows() {
        return TOTAL_LOST.get();
    }

    public static long partialWindows() {
        return TOTAL_PARTIAL.get();
    }

    /** Test/process isolation; does not touch files or game state. */
    public static synchronized void reset() {
        windowStartMs = Long.MIN_VALUE;
        for (Counts counts : COUNTS) {
            counts.observed.set(0L);
            counts.seen.set(0L);
            counts.entry.set(0L);
            counts.ours.set(0L);
            counts.actions.set(0L);
        }
        TOTAL_SEEN.set(0L);
        TOTAL_OURS.set(0L);
        TOTAL_STARVED.set(0L);
        TOTAL_WINDOWS.set(0L);
        TOTAL_LOST.set(0L);
        TOTAL_PARTIAL.set(0L);
    }

    private static Counts counts(Surface surface) {
        if (surface == null) {
            throw new IllegalArgumentException("surface");
        }
        return COUNTS[surface.ordinal()];
    }
}
