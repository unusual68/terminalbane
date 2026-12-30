package com.terminalbane.core;

class SilentWatch {
    static void note(String key, Throwable t) { throw new AssertionError(key, t); }
}
class GuardEvents {
    static void reportThrottled(String key, String message) { assert Thread.currentThread() == TickSelfTest.main; }
}
class ActionLedger {
    static void record(String key, String message) { assert Thread.currentThread() == TickSelfTest.main; }
}
class TrustedClock {
    static long monoMillis() { return 60_000L; }
}
class GuardProfiler {
    static void record(String name, long cost) { assert cost >= 0L; }
}
