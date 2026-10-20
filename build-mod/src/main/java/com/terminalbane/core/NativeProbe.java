package com.terminalbane.core;

import java.io.File;
import java.io.FileWriter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修459 · 取长补短之三：原生库（.so）加载探针】。
 *
 * <p>对手实证（解析结论）：「回响物语2.0.0」随身带**四组 native DLL**（{@code artemis_rust} /
 * {@code artemis_boot_agent} / {@code guard} / {@code jvmti_lockdown}），并用它们做 JVMTI / boot-agent 级动作。
 * 换句话说：**真正的杀招可能在 .so 里**，而 Java 层如果"看不见它进来"，后面全是盲打。
 *
 * <p>本类把"看不见"变成"看得见"：所有走我方桥的 native 加载（{@code System.load} /
 * {@code System.loadLibrary}）都会：
 * <ol>
 *   <li>**计数**（分别记 load / loadLibrary）；</li>
 *   <li>按结构判据打个**可疑标记**：绝对路径、位于可写目录（sdcard / Download / FCL / data）、
 *       或文件名含 {@code agent}（JVMTI/boot-agent 的命名特征）——不看是谁，只看形态；</li>
 *   <li>把「调用栈前 6 帧 + 目标路径 + 标记」**落盘**到 {@code FCL/terminalbane-native-probe.log}
 *       （只追加、带上限防膨胀）。</li>
 * </ol>
 * 注：桥只能覆盖"走 Java 调用"的加载；已经由别的 native 直接 {@code dlopen} 进来的，靠 agent 侧
 * {@code NativeAudit}（读 {@code /proc/self/maps}）兜底 —— 两者合起来 = 进出两头都有探针。
 */
public final class NativeProbe {

    /** System.load 次数。 */
    public static final AtomicLong LOADS = new AtomicLong();
    /** System.loadLibrary 次数。 */
    public static final AtomicLong LOADLIBS = new AtomicLong();
    /** 命中"可疑形态"的次数。 */
    public static final AtomicLong SUSPECT = new AtomicLong();

    private static final String LOG = "/storage/emulated/0/FCL/terminalbane-native-probe.log";
    private static final long MAX_BYTES = 512L * 1024L;

    private NativeProbe() {
    }

    /** 记一次 System.load（绝对路径）。 */
    public static void noteLoad(String path) {
        LOADS.incrementAndGet();
        note("load", path);
    }

    /** 记一次 System.loadLibrary（库名）。 */
    public static void noteLib(String lib) {
        LOADLIBS.incrementAndGet();
        note("loadLibrary", lib);
    }

    private static void note(String how, String target) {
        try {
            boolean suspicious = looksSuspicious(target);
            if (suspicious) {
                SUSPECT.incrementAndGet();
            }
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(System.currentTimeMillis()).append("] ").append(how).append(" → ")
                    .append(target).append(suspicious ? "  ※可疑形态" : "").append('\n');
            StackTraceElement[] st = new Throwable().getStackTrace();
            int n = Math.min(st.length, 6);
            for (int i = 1; i < n; i++) {
                sb.append("    at ").append(st[i]).append('\n');
            }
            File f = new File(LOG);
            if (f.isFile() && f.length() > MAX_BYTES) {
                // 超限则轮转一次（保留 .old）
                File old = new File(LOG + ".old");
                if (old.isFile()) {
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                }
                //noinspection ResultOfMethodCallIgnored
                f.renameTo(old);
            }
            FileWriter w = new FileWriter(LOG, true);
            try {
                w.write(sb.toString());
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 结构判据（不看是谁，只看形态）：绝对路径 / 可写目录 / 名字像 agent。 */
    private static boolean looksSuspicious(String t) {
        if (t == null) {
            return false;
        }
        String s = t.toLowerCase(java.util.Locale.ROOT);
        if (s.startsWith("/")) {
            return true;
        }
        if (s.contains("sdcard") || s.contains("/download") || s.contains("/fcl")
                || s.contains("/data/") || s.contains(".minecraft")) {
            return true;
        }
        return s.contains("agent") || s.contains("jvmti") || s.contains("inject");
    }

    /** 自证行片段。 */
    public static String line() {
        return "native探针=" + LOADS.get() + "/" + LOADLIBS.get() + "/疑" + SUSPECT.get();
    }
}