package com.terminalbane.console;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * FCL 版本 json 的 {@code -javaagent} 注入管理。
 *
 * <p>现状（实测 2026-11-23）：{@code arguments.jvm} 里同时有
 * {@code -javaagent:…/terminalbane-agent.jar} 与 {@code -javaagent:…/artemis-agent.jar}。
 * 本类只增删**自己那一条**，绝不碰别人的注入项。
 */
public final class FclInjector {

    /** 状态快照。 */
    public static final class Status {
        public boolean jsonExists;
        public boolean parsed;
        public boolean agentInjected;
        public boolean artemisPresent;
        public int jvmArgCount;
        public String error = "";
        public String backup = "";
    }

    private FclInjector() {
    }

    public static Status status() {
        Status s = new Status();
        File f = TbPaths.versionJson();
        s.jsonExists = f.isFile();
        if (!s.jsonExists) {
            s.error = "找不到版本 json：" + f.getAbsolutePath();
            return s;
        }
        try {
            JSONObject root = new JSONObject(readText(f));
            JSONArray jvm = jvmArray(root);
            if (jvm == null) {
                s.error = "json 里没有 arguments.jvm";
                return s;
            }
            s.parsed = true;
            s.jvmArgCount = jvm.length();
            String want = TbPaths.agentArg();
            for (int i = 0; i < jvm.length(); i++) {
                Object o = jvm.opt(i);
                if (!(o instanceof String)) {
                    continue;
                }
                String a = (String) o;
                if (a.equals(want)) {
                    s.agentInjected = true;
                }
                if (a.startsWith("-javaagent:") && a.contains("artemis-agent.jar")) {
                    s.artemisPresent = true;
                }
            }
        } catch (Throwable t) {
            s.error = "解析失败：" + t;
        }
        return s;
    }

    /**
     * 开/关注入。
     *
     * @return 结果说明（成功时形如 "已注入（备份 xxx）"，失败以 "失败：" 开头）
     */
    public static String setInjected(boolean enable) {
        File f = TbPaths.versionJson();
        if (!f.isFile()) {
            return "失败：版本 json 不存在";
        }
        try {
            JSONObject root = new JSONObject(readText(f));
            JSONArray jvm = jvmArray(root);
            if (jvm == null) {
                return "失败：json 里没有 arguments.jvm";
            }
            String want = TbPaths.agentArg();
            List<String> next = new ArrayList<String>();
            boolean had = false;
            for (int i = 0; i < jvm.length(); i++) {
                Object o = jvm.opt(i);
                if (!(o instanceof String)) {
                    continue;
                }
                String a = (String) o;
                if (a.equals(want)) {
                    had = true;
                    if (!enable) {
                        continue; // 关：丢掉这一条
                    }
                }
                next.add(a);
            }
            if (enable && !had) {
                next.add(want);
            }
            if (enable == had) {
                return enable ? "已经是注入状态，未改动" : "本来就没有注入，未改动";
            }
            String backup = backup(f);
            JSONArray arr = new JSONArray();
            for (String s : next) {
                arr.put(s);
            }
            JSONObject args = root.getJSONObject("arguments");
            args.put("jvm", arr);
            root.put("arguments", args);
            writeText(f, root.toString(2));
            return (enable ? "已注入" : "已取消注入") + "（备份 " + backup + "）";
        } catch (Throwable t) {
            return "失败：" + t;
        }
    }

    /**
     * JFR 飞行记录参数（duration=0 = 录到 JVM 退出，开销约 1~2%）。
     *
     * <p>【修1025-APK】P2-16：加上 maxsize/maxage 上限，旧版不设限会无限增长到几百 MB。
     */
    public static String jfrArg() {
        return "-XX:StartFlightRecording=duration=0,maxsize=64m,maxage=2h,filename="
                + new java.io.File(TbPaths.fclRoot(), "tb.jfr").getAbsolutePath()
                + ",settings=profile";
    }

    // 【修1025-APK】K7：JDWP 调试端口（无认证、写入版本 json 后永久生效）已从 APK 移除。
    //   需要调试时请由操作者手工在版本 json 的 arguments.jvm 里临时添加，用完即删；
    //   APK 不再提供"一键开启且永不失效"的入口。

    /** 是否已有以 {@code prefix} 开头的 jvm 参数。 */
    public static boolean hasArg(String prefix) {
        try {
            File f = TbPaths.versionJson();
            if (!f.isFile()) {
                return false;
            }
            JSONObject root = new JSONObject(readText(f));
            JSONArray jvm = jvmArray(root);
            for (int i = 0; i < jvm.length(); i++) {
                Object o = jvm.opt(i);
                if (o instanceof String && ((String) o).startsWith(prefix)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就当没有 */
        }
        return false;
    }

    /**
     * 加/删一条 jvm 参数（按前缀匹配，避免同一参数被重复追加）。
     *
     * @return 结果说明（含备份路径）
     */
    public static String setArg(String prefix, String arg, boolean on) {
        File f = TbPaths.versionJson();
        if (!f.isFile()) {
            return "版本 json 不存在：" + f.getAbsolutePath();
        }
        try {
            JSONObject root = new JSONObject(readText(f));
            JSONArray jvm = jvmArray(root);
            JSONArray next = new JSONArray();
            boolean had = false;
            for (int i = 0; i < jvm.length(); i++) {
                Object o = jvm.opt(i);
                if (!(o instanceof String)) {
                    next.put(o);
                    continue;
                }
                String a = (String) o;
                if (a.startsWith(prefix)) {
                    had = true;
                    if (!on) {
                        continue;
                    }
                }
                next.put(a);
            }
            if (on && !had) {
                next.put(arg);
            }
            if (on == had) {
                return on ? "已经是开启状态，未改动" : "本来就是关闭，未改动";
            }
            String bk = backup(f);
            JSONObject args = root.getJSONObject("arguments");
            args.put("jvm", next);
            root.put("arguments", args);
            writeText(f, root.toString(2));
            return (on ? "已开启" : "已关闭") + "（重启游戏生效；备份 " + bk + "）";
        } catch (Throwable t) {
            return "失败：" + t;
        }
    }

    /**
     * 只读预览：开/关注入后 jvm 参数会怎么变（不改文件）。
     *
     * @return 逐行 diff 文本
     */
    public static String preview(boolean enable) {
        File f = TbPaths.versionJson();
        if (!f.isFile()) {
            return "版本 json 不存在：" + f.getAbsolutePath();
        }
        try {
            JSONObject root = new JSONObject(readText(f));
            JSONArray jvm = jvmArray(root);
            if (jvm == null) {
                return "json 里没有 arguments.jvm";
            }
            String want = TbPaths.agentArg();
            StringBuilder sb = new StringBuilder();
            sb.append("当前 jvm 参数 ").append(jvm.length()).append(" 条：\n");
            boolean had = false;
            for (int i = 0; i < jvm.length(); i++) {
                Object o = jvm.opt(i);
                if (!(o instanceof String)) {
                    continue;
                }
                String a = (String) o;
                boolean mine = a.equals(want);
                if (mine) {
                    had = true;
                }
                sb.append(mine ? "  * " : "    ").append(a).append('\n');
            }
            sb.append('\n');
            if (enable) {
                sb.append(had ? "结果：已经是注入状态，不会改动。"
                        : "结果：将新增 1 行 →\n  + " + want);
            } else {
                sb.append(had ? "结果：将删除 1 行 →\n  - " + want : "结果：本来就没有，不会改动。");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "解析失败：" + t;
        }
    }

    private static JSONArray jvmArray(JSONObject root) {
        JSONObject args = root.optJSONObject("arguments");
        if (args == null) {
            return null;
        }
        return args.optJSONArray("jvm");
    }

    private static String readText(File f) throws Exception {
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        try {
            StringBuilder sb = new StringBuilder((int) Math.min(1 << 20, f.length() + 16));
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } finally {
            Store.close(r);
        }
    }

    /** 【修1025-APK】P2-14：先写 tmp + fsync 再 rename，避免写一半把版本 json 截断。 */
    private static void writeText(File f, String text) throws Exception {
        File tmp = new File(f.getAbsolutePath() + ".tmp-tbconsole");
        FileOutputStream os = new FileOutputStream(tmp);
        try {
            OutputStreamWriter w = new OutputStreamWriter(os, "UTF-8");
            w.write(text);
            w.flush();
            os.getFD().sync();
        } finally {
            try {
                os.close();
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
        if (!tmp.renameTo(f)) {
            throw new java.io.IOException("rename 失败：" + tmp);
        }
    }

    private static String backup(File f) {
        try {
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            File b = new File(f.getParentFile(), f.getName() + ".bak_tbconsole-" + ts);
            FileInputStream in = new FileInputStream(f);
            FileOutputStream os = new FileOutputStream(b);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
            in.close();
            os.close();
            return b.getName();
        } catch (Throwable t) {
            return "（备份失败：" + t + "）";
        }
    }
}
