package com.terminalbane.core;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR88f · B6】**方法入口探针（Java 层等价物）**：在关键入口第一行记录“谁在调我”。
 *
 * <p>为什么不用字节码插桩：B6 的经典做法是在方法入口插 `LDC; INVOKESTATIC probe`，
 * 会改变 Code 长度并牵动 StackMapTable；本工程已经多次被 VerifyError 咬过（修272/修483）。
 * 这里改成**显式调用**：在少量关键入口（处决、接管、清场、对账登记）第一行调用
 * {@link #enter(String)}，用 `StackWalker` 取第一个 `com.terminalbane.*` 之外的调用者。
 *
 * <p>开销控制：每个入口前 20 次 + 之后每 100 次才真正走栈；其余只自增计数。
 * 这不是“全量方法入口插桩”，而是“关键入口的调用者画像”；边界写在 docs/57 B6。
 *
 * <p>开关：{@code entryProbe}（默认开）。
 */
public final class EntryProbe {

    private static final AtomicLong TOTAL = new AtomicLong();
    private static final Map<String, AtomicLong> BY_ID = new ConcurrentHashMap<String, AtomicLong>();
    private static final Map<String, Long> LAST = new ConcurrentHashMap<String, Long>();
    private static final StackWalker WALKER = StackWalker.getInstance(
            Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE), 16);

    private EntryProbe() {
    }

    /** 在关键入口第一行调用；id 用稳定的“类#方法”字符串。 */
    public static void enter(String id) {
        try {
            if (!BaneConfig.entryProbe || id == null) {
                return;
            }
            AtomicLong n = BY_ID.get(id);
            if (n == null) {
                BY_ID.putIfAbsent(id, new AtomicLong());
                n = BY_ID.get(id);
            }
            long count = n == null ? 0L : n.incrementAndGet();
            TOTAL.incrementAndGet();
            if (count > 20L && count % 100L != 0L) {
                return; // 采样：前 20 次全采，之后每 100 次一次
            }
            String caller = callerOutside();
            String key = id + "|" + caller;
            long now = TrustedClock.monoMillis();
            Long last = LAST.get(key);
            if (last != null && now - last.longValue() < 30_000L) {
                return;
            }
            LAST.put(key, Long.valueOf(now));
            String msg = "[CR88f 入口探针] " + id + " ← " + caller + "（第 " + count + " 次）";
            GuardEvents.reportThrottled("entry:" + key, msg);
            ActionLedger.record("entryProbe", msg);
        } catch (Throwable t) {
            SilentWatch.note("EntryProbe.enter", t);
        }
    }

    /** 取第一个不在我方命名空间的栈帧（调用者）。 */
    private static String callerOutside() {
        try {
            return WALKER.walk(frames -> frames
                    .filter(f -> f != null && !f.getClassName().startsWith("com.terminalbane."))
                    .findFirst()
                    .map(f -> f.getClassName() + "#" + f.getMethodName())
                    .orElse("?"));
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 自证行片段：总次数 / 入口数 / 最忙入口。 */
    public static String line() {
        String top = "无";
        long best = 0L;
        try {
            for (Map.Entry<String, AtomicLong> en : BY_ID.entrySet()) {
                long v = en.getValue() == null ? 0L : en.getValue().get();
                if (v > best) {
                    best = v;
                    top = en.getKey() + "×" + v;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：自证行统计失败不影响主功能 */
        }
        return "入口探针=" + TOTAL.get() + "/入口" + BY_ID.size() + "/top" + top;
    }

    /** 清空统计（测试隔离用）。 */
    public static void reset() {
        TOTAL.set(0L);
        BY_ID.clear();
        LAST.clear();
    }
}
