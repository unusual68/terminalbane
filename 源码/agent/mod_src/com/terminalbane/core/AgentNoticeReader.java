package com.terminalbane.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 【修816】把 agent 的话转进 mod 的事件流（补上 mod ↔ agent 的最后一段单向）。
 *
 * <p>现状：`AgentBridge` 11 处调用**全是 mod → agent**；agent 想说话只能写
 * `terminalbane-agent-state.json`，而 mod 从来不读它。结果 agent 的告警只有 APK 看得见，
 * mod 自己（以及 mod 的台账/事件流）完全不知道。
 *
 * <p>做法：每 5 秒读一次 agent 的状态文件，取 `alert` 与 `disarmed` 两个字段，
 * **只有变化时**才记一条台账 —— 台账会镜像进 {@link EventStream}，
 * 于是"agent 告警 → mod 台账 → 事件流 → APK 1 秒可见"这条链就通了。
 *
 * <p>只读、低成本（一个 1 KB 级文件，正则取两个字段），不新增通道。
 */
public final class AgentNoticeReader {

    /** agent 状态文件（与 AgentSidecar 约定的路径一致）。 */
    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-agent-state.json";

    private static final Pattern P_ALERT = Pattern.compile("\"alert\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern P_DISARM = Pattern.compile("\"disarmed\"\\s*:\\s*(true|false)");

    private static volatile String lastAlert = "";
    private static volatile String lastDisarm = "";
    private static volatile long scans;

    private AgentNoticeReader() {
    }

    /** 读一次；有变化就把变化记进台账（→ 事件流）。 */
    public static void scan() {
        try {
            File f = new File(PATH);
            if (!f.isFile()) {
                return;
            }
            StringBuilder sb = new StringBuilder(4096);
            BufferedReader r = null;
            try {
                r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                char[] buf = new char[2048];
                int n;
                while ((n = r.read(buf)) > 0 && sb.length() < 65536) {
                    sb.append(buf, 0, n);
                }
            } finally {
                if (r != null) {
                    try {
                        r.close();
                    } catch (Throwable ignored) {
                        /* 允许：关闭失败无副作用 */
                    }
                }
            }
            String text = sb.toString();
            scans++;

            Matcher ma = P_ALERT.matcher(text);
            String alert = ma.find() ? ma.group(1) : "";
            if (!alert.equals(lastAlert)) {
                lastAlert = alert;
                if (alert.length() > 0) {
                    ActionLedger.record("agent 告警", alert);
                } else {
                    ActionLedger.record("agent 告警", "已清除（agent 恢复正常）");
                }
            }

            Matcher md = P_DISARM.matcher(text);
            String disarm = md.find() ? md.group(1) : "";
            if (!disarm.equals(lastDisarm)) {
                boolean changed = lastDisarm.length() > 0;
                lastDisarm = disarm;
                if (changed) {
                    ActionLedger.record("agent 状态", "disarm=" + disarm
                            + ("true".equals(disarm) ? "（打断类动作只记账不动手）" : "（已恢复正常）"));
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("AgentNoticeReader.scan", t);
        }
    }

    /** 一行状态。 */
    public static String line() {
        return "agent 桥：" + (lastAlert.length() > 0 ? ("告警「" + clip(lastAlert) + "」") : "无告警")
                + " ｜ disarm=" + ("".equals(lastDisarm) ? "?" : lastDisarm)
                + " ｜ 扫描 " + scans;
    }

    private static String clip(String s) {
        return s == null ? "" : (s.length() > 40 ? s.substring(0, 40) + "…" : s);
    }
}
