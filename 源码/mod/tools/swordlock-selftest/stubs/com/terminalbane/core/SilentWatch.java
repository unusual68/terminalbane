package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;

/** 自测桩：只记录留痕点位。 */
public final class SilentWatch {

    private SilentWatch() {
    }

    public static final List<String> notes = new ArrayList<String>();

    public static void note(String where, Throwable t) {
        notes.add(where + ":" + (t == null ? "null" : t.getClass().getSimpleName()));
    }

    public static void count(String where) {
        notes.add("count:" + where);
    }

    public static void reset() {
        notes.clear();
    }

    public static boolean hasNote(String fragment) {
        for (String n : notes) {
            if (n.contains(fragment)) {
                return true;
            }
        }
        return false;
    }
}
