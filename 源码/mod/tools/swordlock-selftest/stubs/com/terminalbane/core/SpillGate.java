package com.terminalbane.core;

/** 自测桩：可控的第三方调用栈判定 + 异常注入。 */
public final class SpillGate {

    private SpillGate() {
    }

    public static String caller = null;
    public static boolean throwOnLookup = false;
    public static int lookups = 0;

    public static String thirdPartyCaller() {
        lookups++;
        if (throwOnLookup) {
            throw new IllegalStateException("stub-caller-boom");
        }
        return caller;
    }

    public static void reset() {
        caller = null;
        throwOnLookup = false;
        lookups = 0;
    }
}
