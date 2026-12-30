package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;

/** 自测桩：记录台账标签与文本，并支持注入异常。 */
public final class ActionLedger {

    private ActionLedger() {
    }

    public static final List<String> records = new ArrayList<String>();
    public static boolean throwOnRecord = false;

    public static void record(String tag, String msg) {
        if (throwOnRecord) {
            throw new IllegalStateException("stub-ledger-boom");
        }
        records.add(tag + "|" + msg);
    }

    public static void reset() {
        records.clear();
        throwOnRecord = false;
    }

    public static boolean hasRecord(String prefix) {
        for (String r : records) {
            if (r.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
