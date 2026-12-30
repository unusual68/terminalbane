package com.terminalbane.agent;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Per-loaded-Class retransformation de-duplication shared by the initial retrofit and active restore.
 * A class is revisited automatically only after it is unloaded and loaded as a new Class object;
 * externally requested retransforms still pass through BaneTransformer normally.
 */
final class RetrofitTracker {
    private static final Map<Class<?>, Boolean> STATES =
            Collections.synchronizedMap(new WeakHashMap<Class<?>, Boolean>());

    private RetrofitTracker() { }

    /** Reserve one Class identity; false means already in flight or completed. */
    static boolean begin(Class<?> type) {
        if (type == null) return false;
        synchronized (STATES) {
            // Any entry is either in flight (false) or successfully refreshed (true).
            // Don't allow concurrent periodic loops to reserve the same Class identity.
            if (STATES.containsKey(type)) return false;
            STATES.put(type, Boolean.FALSE);
            return true;
        }
    }

    /** Keep successful work cached; release failures for a later retry. */
    static void finish(Class<?> type, boolean success) {
        if (type == null) return;
        synchronized (STATES) {
            if (success) STATES.put(type, Boolean.TRUE);
            else STATES.remove(type);
        }
    }

    static boolean completed(Class<?> type) {
        synchronized (STATES) {
            return Boolean.TRUE.equals(STATES.get(type));
        }
    }

    static void resetForTests() {
        synchronized (STATES) { STATES.clear(); }
    }
}
