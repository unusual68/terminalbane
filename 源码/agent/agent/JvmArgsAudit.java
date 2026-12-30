package com.terminalbane.agent;

/**
 * 【修1120】**JVM 参数落地审计**：一局只打一次，回答"我让你加的参数到底生效了吗"。
 *
 * <p><b>为什么需要它</b>：12-12 局日志里有两行决定性证据，但都要人去翻：
 * <pre>
 * Completely ignored arguments: [-XX:+UseG1GC, -XX:MaxGCPauseMillis=80, ...]
 * -Xlog:gc*:file=... -Dglfwstub.windowWidth=1280 ...   ← 后两个粘成了一行
 * </pre>
 * 后果是**这一局根本没有 gc.log**，而卡顿正好需要 GC 证据；{@code -Xmx} 也没落地，
 * 堆上限退回默认值。这类问题在代码里无法修（属启动器配置），但**必须自己喊出来**，
 * 否则每次复盘都要重新怀疑一遍"是不是 GC 的锅"。
 *
 * <p><b>判据只认硬证据</b>：不拿"参数表为空"直接告警——某些启动器（含 FCL 的某些版本）
 * 本来就不回填 {@code getInputArguments()}，那样会每次误报。
 * 只有"参数表为空 **且** {@code sun.java.command} 里确实躺着 {@code -XX:/-Xmx/-Xlog}"
 * 才算铁证（那说明它们被当成**程序参数**传给了 main，JVM 一个都没收到）。
 */
final class JvmArgsAudit {

    private JvmArgsAudit() {
    }

    /** 启动完成后调用一次。全程自吞异常：审计失败绝不能影响 agent。 */
    static void report() {
        try {
            java.util.List<String> in = null;
            try {
                in = java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments();
            } catch (Throwable ignored) {
                return; // 问不到就什么都不说（不猜）
            }
            String cmd = "";
            try {
                cmd = String.valueOf(System.getProperty("sun.java.command", ""));
            } catch (Throwable ignored) {
                /* 允许 */
            }
            boolean leaked = containsJvmFlag(cmd);
            int n = in == null ? 0 : in.size();

            if (n == 0 && leaked) {
                AgentLog.warn("[修1120 JVM 参数未生效] 运行时 JVM 参数表为空，但程序参数里出现了 "
                        + excerpt(cmd) + " ⇒ 这些参数被当成**程序参数**传给了 main，JVM 一个都没收到。"
                        + "后果：-Xmx 不生效（堆退回默认上限）、-Xlog:gc* 不生效（**这一局没有 gc.log**，"
                        + "卡顿将无 GC 证据）。修法：把它们填到启动器的「JVM 参数 / Java 参数」栏，"
                        + "不要填「程序参数 / 游戏参数」栏；多个参数用空格分隔、不要粘成一行。");
                return;
            }
            if (n == 0) {
                AgentLog.info("[修1120 JVM 参数] 参数表为空（本启动器不回填，无法核对；"
                        + "若卡顿排查需要 GC 证据，请确认启动器已加 -Xlog:gc*:file=...）");
                return;
            }
            String xmx = firstMatch(in, "-Xmx");
            String xms = firstMatch(in, "-Xms");
            boolean gcLog = hasGcLog(in);
            AgentLog.info("[修1120 JVM 参数] 已生效 " + n + " 项"
                    + (xmx == null ? "｜**无 -Xmx**（堆上限=默认）" : "｜" + xmx)
                    + (xms == null ? "" : " " + xms)
                    + (gcLog ? "｜GC 日志已开" : "｜**未开 GC 日志**（-Xlog:gc* 缺失 ⇒ 卡顿无 GC 证据）"));
        } catch (Throwable ignored) {
            /* 允许：审计本身绝不影响启动 */
        }
    }

    /** 程序参数里是否混进了 JVM 选项（铁证）。 */
    private static boolean containsJvmFlag(String cmd) {
        return cmd != null
                && (cmd.contains(" -XX:") || cmd.contains(" -Xmx") || cmd.contains(" -Xms")
                || cmd.contains(" -Xlog") || cmd.contains(" -Dfile.encoding"));
    }

    /** 把混进来的部分截出来（只取前 160 字符，避免日志被长命令行冲爆）。 */
    private static String excerpt(String cmd) {
        String s = cmd == null ? "" : cmd;
        int at = s.indexOf(" -XX:");
        if (at < 0) {
            at = s.indexOf(" -Xmx");
        }
        if (at < 0) {
            at = s.indexOf(" -Xlog");
        }
        if (at < 0) {
            at = 0;
        }
        String cut = s.substring(at).trim();
        return cut.length() <= 160 ? cut : cut.substring(0, 160) + "…";
    }

    private static String firstMatch(java.util.List<String> args, String prefix) {
        for (int i = 0; args != null && i < args.size(); i++) {
            String a = args.get(i);
            if (a != null && a.startsWith(prefix)) {
                return a;
            }
        }
        return null;
    }

    private static boolean hasGcLog(java.util.List<String> args) {
        for (int i = 0; args != null && i < args.size(); i++) {
            String a = args.get(i);
            if (a == null) {
                continue;
            }
            if (a.startsWith("-Xlog") || a.equals("-verbose:gc") || a.startsWith("-verbose:gc")) {
                return true;
            }
        }
        return false;
    }
}
