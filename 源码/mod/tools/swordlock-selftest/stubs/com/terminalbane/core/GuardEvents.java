package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;

/** 自测桩：记录限流上报的 key 与文本，并支持注入异常。 */
public final class GuardEvents {

    private GuardEvents() {
    }

    public static final List<String> reports = new ArrayList<String>();
    public static boolean throwOnReport = false;

    public static void reportThrottled(String key, String msg) {
        if (throwOnReport) {
            throw new IllegalStateException("stub-report-boom");
        }
        reports.add(key + "|" + msg);
    }

    public static void reset() {
        reports.clear();
        throwOnReport = false;
    }

    public static boolean hasReport(String prefix) {
        for (String r : reports) {
            if (r.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
