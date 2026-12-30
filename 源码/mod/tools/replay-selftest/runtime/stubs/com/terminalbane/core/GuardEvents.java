package com.terminalbane.core;
import java.util.ArrayList;
import java.util.List;
public final class GuardEvents {
    public static final List<String> logs = new ArrayList<String>();
    public static void reportThrottled(String key, String msg) { logs.add(key + ":" + msg); }
}
