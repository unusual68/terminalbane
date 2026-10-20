package com.terminalbane.agent;

/**
 * [626-CM] Reseal throttle tests: normal, boundary, exception and hostile input.
 *
 * Background: the peer mods repeatedly redefine their own classes. Because a class we
 * already sealed is always let through the transformer, every redefinition used to cost
 * a full ASM pass + rewrite + PreSealVerify (which really calls defineClass) and forced
 * the JVM to deoptimize the whole class. Real log evidence (2026-10-12):
 *   "Can't keep up! Running 3686ms or 73 ticks behind" with the in-game FPS at 2,
 *   and ledger lines like "47x YukariList => delete [9 methods]".
 * The throttle below bounds that tug of war. These tests pin the bounds.
 */
public class TestResealThrottle {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String what, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  OK   " + what);
        } else {
            fail++;
            System.out.println("  FAIL " + what + " :: " + detail);
        }
    }

    public static void main(String[] args) {
        // ---------- normal: first call allowed, immediate second call rejected ----------
        String c1 = "demo/NormalOne";
        check("normal: first reseal allowed", SealGate.allowReseal(c1), "first call was rejected");
        check("normal: immediate second reseal rejected", !SealGate.allowReseal(c1), "second call was allowed");

        // ---------- boundary: interval 0 ms, global budget is still 2 per second ----------
        System.setProperty("tb.resealThrottleMs", "0");
        check("boundary: interval override accepted", SealGate.minIntervalMs() == 0L,
                "minIntervalMs=" + SealGate.minIntervalMs());
        try {
            Thread.sleep(1100L);   // start in a fresh second so the budget is clean
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        int allowed = 0;
        for (int i = 0; i < 10; i++) {
            if (SealGate.allowReseal("demo/Boundary" + i)) {
                allowed++;
            }
        }
        check("boundary: exactly 2 reseals allowed per clean second",
                allowed == 2, "allowed=" + allowed);
        System.clearProperty("tb.resealThrottleMs");
        check("boundary: invalid override falls back", SealGate.minIntervalMs() == 5000L,
                "minIntervalMs=" + SealGate.minIntervalMs());

        // ---------- exception: null and empty inputs must not throw ----------
        boolean nullOk;
        try {
            nullOk = SealGate.allowReseal(null) && !SealGate.sameAsSealed(null, new byte[]{1})
                    && !SealGate.sameAsSealed("demo/X", null);
            SealGate.rememberSealed(null, new byte[]{1});
            SealGate.rememberSealed("demo/X", null);
            SealGate.noteThrottledSkip(null, "test");
        } catch (Throwable t) {
            nullOk = false;
            System.out.println("       threw: " + t);
        }
        check("exception: null inputs handled without throwing", nullOk, "null handling failed");

        // ---------- hostile: unbounded distinct names must not grow memory without limit ----
        for (int i = 0; i < 10000; i++) {
            SealGate.allowReseal("hostile/Class" + i);
        }
        check("hostile: reseal table capped", SealGate.resealStateSize() <= 4096,
                "size=" + SealGate.resealStateSize());
        for (int i = 0; i < 5000; i++) {
            SealGate.rememberSealed("hostile/Class" + i, new byte[]{(byte) i, 2, 3});
        }
        check("hostile: digest table capped", SealGate.digestStateSize() <= 2048,
                "size=" + SealGate.digestStateSize());

        System.out.println("== reseal throttle: " + pass + " passed / " + fail + " failed ==");
        if (fail > 0) {
            System.exit(2);
        }
    }
}
