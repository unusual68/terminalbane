package com.terminalbane.agent;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 【修355-W22 · JVM / 启动器层参数审计】（红队第七轮 W22）
 *
 * <p>推演结论：我方 agent 靠启动参数 `-javaagent:` 生效 ⇒ **启动器层（FCL）改参数**是最"外部"的一招：
 * 去掉 javaagent 是"离场"（已知窗口），但更隐蔽的是**把关键资源参数削弱**，例如
 * `-XX:MaxMetaspaceSize` 设得很小（配合 W19 打爆元空间）、`-Xmx` 过小、关掉压缩类指针、
 * 或 `-XX:+DisableAttachMechanism`（让诊断/附加失效）。这些在**进程内只能发现、不能阻止**。
 *
 * <p>刀法：读 {@code ManagementFactory.getRuntimeMXBean().getInputArguments()}，
 * 检查 4 类可疑参数（客观阈值，不点名任何 mod / 启动器）：
 * <ul>
 *   <li>`-XX:MaxMetaspaceSize=` &lt; 64MB ⇒ 元空间被压；</li>
 *   <li>`-Xmx` &lt; 512MB ⇒ 堆被压；</li>
 *   <li>`-XX:-UseCompressedClassPointers` ⇒ 压缩类指针被关；</li>
 *   <li>`-XX:+DisableAttachMechanism` ⇒ 附加机制被禁。</li>
 * </ul>
 * 结果写日志 ＋ 静态字段 {@link #summary()}（mod 侧经反射读进自检行）。
 */
public final class JvmArgAudit {

    private static final AtomicInteger RISKS = new AtomicInteger();
    private static volatile String lastNote = "";
    private static volatile boolean done = false;

    private JvmArgAudit() {
    }

    /** 启动时调用一次（premain 内）。 */
    public static void run() {
        try {
            if (done) {
                return;
            }
            done = true;
            List<String> args = java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments();
            StringBuilder sb = new StringBuilder();
            int n = 0;
            int size = args == null ? 0 : args.size();
            for (int i = 0; i < size; i++) {
                String a = args.get(i);
                if (a == null || a.isEmpty()) {
                    continue;
                }
                String low = a.toLowerCase(Locale.ROOT);
                if (low.startsWith("-xx:maxmetaspacesize=")) {
                    long mb = parseMb(a);
                    if (mb > 0L && mb < 64L) {
                        n++;
                        sb.append("MaxMetaspaceSize=").append(mb).append("MB（过小）;");
                    }
                } else if (low.startsWith("-xmx")) {
                    long mb = parseMb(a);
                    if (mb > 0L && mb < 512L) {
                        n++;
                        sb.append("Xmx=").append(mb).append("MB（过小）;");
                    }
                } else if (low.contains("-xx:-usecompressedclasspointers")) {
                    n++;
                    sb.append("UseCompressedClassPointers（被关）;");
                } else if (low.contains("-xx:+disableattachmechanism")) {
                    n++;
                    sb.append("DisableAttachMechanism;");
                }
            }
            RISKS.set(n);
            lastNote = sb.toString();
            if (n > 0) {
                AgentLog.warn("[修355-W22 JVM 参数审计] 发现 " + n + " 项可疑 JVM 参数：" + lastNote
                        + " ⇒ 疑启动器 / 参数层被改（进程内只能发现、不能阻止）");
            } else {
                AgentLog.info("[修355-W22 JVM 参数审计] 未发现可疑参数（共 " + size + " 项启动参数）");
            }
        } catch (Throwable t) {
            ErrWatch.report("jvmArgAudit", t);
        }
    }

    /** 一行摘要（mod 侧反射读进自检行）。 */
    public static String summary() {
        try {
            int n = RISKS.get();
            if (n == 0) {
                return "JVM 参数=正常";
            }
            return "JVM 参数风险=" + n + "（" + lastNote + "）";
        } catch (Throwable t) {
            return "JVM 参数=?";
        }
    }

    /** 把 `-Xxx=1024m` / `-Xmx2g` 这类值解析成 MB（解析失败 = -1）。 */
    private static long parseMb(String a) {
        try {
            int eq = a.indexOf('=');
            String v = (eq < 0 ? a : a.substring(eq + 1)).trim().toLowerCase(Locale.ROOT);
            if (v.isEmpty()) {
                return -1L;
            }
            char unit = v.charAt(v.length() - 1);
            long num;
            if (unit == 'k' || unit == 'm' || unit == 'g') {
                num = Long.parseLong(v.substring(0, v.length() - 1));
            } else {
                num = Long.parseLong(v);
                unit = 'b';
            }
            if (unit == 'k') {
                return num / 1024L;
            }
            if (unit == 'm') {
                return num;
            }
            if (unit == 'g') {
                return num * 1024L;
            }
            return num / (1024L * 1024L);
        } catch (Throwable t) {
            return -1L;
        }
    }
}