package com.terminalbane.core;

import java.util.Locale;

/** Path policy shared by the native-load bridge and offline regression tests. */
public final class NativeLoadPathPolicy {
    private static final String[] WRITABLE = {
            "/sdcard/", "/storage/", "/mnt/", "/data/local/tmp", "/tmp/", "/var/tmp/"
    };
    private static final String[] HOST_PRIVATE = {
            "/data/user/0/com.tungsten.fcl", "/data/data/com.tungsten.fcl",
            "/data/user_de/0/com.tungsten.fcl",
            "/data/user/0/com.ai.assistance.operit", "/data/data/com.ai.assistance.operit",
            "/data/user_de/0/com.ai.assistance.operit"
    };

    private NativeLoadPathPolicy() {}

    public static boolean isWritableLibPath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String lower = path.toLowerCase(Locale.ROOT);
        for (String root : WRITABLE) {
            if (lower.startsWith(root)) {
                return true;
            }
        }
        for (String root : HOST_PRIVATE) {
            if (lower.startsWith(root)) {
                return false;
            }
        }
        return false;
    }
}
