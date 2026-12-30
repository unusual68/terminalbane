package com.terminalbane.console;

import android.content.Context;
import android.os.Build;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 一键体检：把"桥断在哪一步"拆成可读清单。
 *
 * <p>设计取向：**每个结论都必须带证据**（文件存在性 / 大小 / md5 / 端口返回），
 * 不做"应该是好的"这种判断。
 */
public final class Diag {

    private Diag() {
    }

    /** 一条体检结果。 */
    public static final class Item {
        public final boolean ok;
        public final String name;
        public final String detail;

        Item(boolean ok, String name, String detail) {
            this.ok = ok;
            this.name = name;
            this.detail = detail;
        }
    }

    public static List<Item> run(Context ctx) {
        List<Item> out = new ArrayList<Item>();

        // 【修1025-APK】K4：装机版本自证（PackageManager 元数据，不靠日志硬编码）。
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            java.text.SimpleDateFormat fm = new java.text.SimpleDateFormat("MM-dd HH:mm",
                    java.util.Locale.US);
            out.add(new Item(true, "APK 版本", "v" + pi.versionName + "(" + pi.versionCode
                    + ") 安装于 " + fm.format(new java.util.Date(pi.lastUpdateTime))));
        } catch (Throwable t) {
            out.add(new Item(false, "APK 版本", "读不到：" + t));
        }

        File fcl = TbPaths.fclRoot();
        out.add(new Item(fcl.isDirectory(), "FCL 目录", fcl.getAbsolutePath()
                + (fcl.isDirectory() ? "" : " ⇒ 不存在（存储权限没给？）")));

        File vj = TbPaths.versionJson();
        out.add(new Item(vj.isFile(), "版本 json", vj.getAbsolutePath()
                + (vj.isFile() ? "  " + vj.length() + " B" : " ⇒ 缺失（实例名写错？）")));

        FclInjector.Status st = FclInjector.status();
        out.add(new Item(st.parsed, "json 解析", st.parsed ? "OK（jvm 参数 " + st.jvmArgCount + " 条）"
                : "失败：" + st.error));
        out.add(new Item(st.agentInjected, "agent 注入",
                st.agentInjected ? TbPaths.agentArg() : "未注入 ⇒ APK「注入」页点一下"));

        File agent = TbPaths.agentJar();
        out.add(new Item(agent.isFile(), "agent jar", agent.isFile()
                ? agent.length() + " B  md5 " + shortMd5(agent) : "缺失 " + agent.getAbsolutePath()));

        File mod = TbPaths.modJar();
        out.add(new Item(mod.isFile(), "mod jar", mod.isFile()
                ? mod.length() + " B  md5 " + shortMd5(mod) : "缺失 " + mod.getAbsolutePath()));

        Map<String, String> props = AgentProps.read();
        String enabled = props.get("enabled");
        out.add(new Item(enabled == null || "true".equalsIgnoreCase(enabled) || "1".equals(enabled),
                "agent enabled", "值=" + enabled + "（false ⇒ agent 直接早退，不装 transformer）"));
        String safe = props.get("safeMode");
        out.add(new Item(true, "agent safeMode", "值=" + safe + "（true ⇒ 只观测不动手）"));

        File bp = TbPaths.bridgeProps();
        out.add(new Item(bp.isFile(), "桥配置", bp.isFile()
                ? bp.getAbsolutePath() + "  " + bp.length() + " B"
                : "还没生成 ⇒ mod 从未启动过桥（看下面「桥连通」与游戏日志）"));
        File tk = TbPaths.bridgeToken();
        String tok = BridgeClient.token();
        out.add(new Item(tok.length() > 0, "桥 token", tok.length() > 0
                ? "已就绪（" + tok.length() + " 字符）"
                : "缺失 ⇒ 桥会全拒（" + tk.getAbsolutePath() + "）"));

        BridgeClient.State s = BridgeClient.state();
        out.add(new Item(s.ok, "桥连通", s.ok
                ? s.toString()
                : (s.raw == null
                ? "连不上 " + BridgeClient.baseUrl() + " ⇒ 游戏没开 / mod 未加载 / 改了端口"
                : "桥拒绝/异常：" + BridgeClient.failText(s.raw))));
        out.add(new Item(s.trusted(), "桥身份", s.trust.length() == 0
                ? "未校验（老 mod 无指纹）" : s.trust));
        if (s.ok) {
            out.add(new Item(s.server, "游戏内服务端", s.server ? "已就绪（命令可执行）"
                    : "未就绪 ⇒ 还没进世界，命令只会排队"));
            out.add(new Item(s.err.length() == 0, "桥错误字段",
                    s.err.length() == 0 ? "（空）" : s.err));
        }

        File log = TbPaths.agentLog();
        List<String> tail = LogReader.tail(log, 400);
        out.add(new Item(log.isFile(), "agent 日志", log.isFile()
                ? log.length() + " B ｜ 尾 400 行里 WARN " + LogReader.count(tail, "[WARN]")
                + " / 崩溃 " + LogReader.count(tail, "崩溃") : "缺失"));
        String bridgeLine = LogReader.last(tail, "[桥]");
        out.add(new Item(bridgeLine.length() > 0, "日志里的桥记录",
                bridgeLine.length() > 0 ? bridgeLine : "尾 400 行里没有 [桥] ⇒ 桥没启动过（或日志已滚动）"));

        out.add(new Item(true, "悬浮权限", canOverlay(ctx) ? "已授权" : "未授权 ⇒「悬浮窗」页去开"));
        out.add(new Item(Build.VERSION.SDK_INT >= 21, "系统版本", "Android " + Build.VERSION.SDK_INT
                + "（targetSdk 28，走 legacy 存储）"));
        return out;
    }

    /** 把体检结果拼成可复制的文本。 */
    /** JFR 录制文件状态（大小/时间）；不存在返回说明文本。 */
    public static String jfrState() {
        try {
            java.io.File f = new java.io.File(TbPaths.fclRoot(), "tb.jfr");
            if (!f.isFile()) {
                return "未生成（开了 JFR 并跑过一局才会有）";
            }
            long kb = f.length() / 1024L;
            java.text.SimpleDateFormat fm = new java.text.SimpleDateFormat("MM-dd HH:mm",
                    java.util.Locale.US);
            return kb + " KB ｜ " + fm.format(new java.util.Date(f.lastModified()));
        } catch (Throwable t) {
            return "读取失败：" + t;
        }
    }


    public static String render(List<Item> items) {
        StringBuilder sb = new StringBuilder();
        int bad = 0;
        for (Item i : items) {
            if (!i.ok) {
                bad++;
            }
        }
        sb.append("TerminalBane 体检：").append(items.size() - bad).append(" 项正常 / ")
                .append(bad).append(" 项异常\n");
        for (Item i : items) {
            sb.append(i.ok ? "[OK]   " : "[FAIL] ").append(i.name).append("：").append(i.detail).append('\n');
        }
        sb.append("\n路径锚点：").append(TbPaths.fclRoot().getAbsolutePath())
                .append(" ｜ 实例 ").append(TbPaths.instanceName()).append('\n');
        return sb.toString();
    }

    static String shortMd5(File f) {
        String m = MainActivity.md5(f);
        return m.length() >= 12 ? m.substring(0, 12) : m;
    }

    static boolean canOverlay(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) {
            return true;
        }
        try {
            Class<?> settings = Class.forName("android.provider.Settings");
            Object r = settings.getMethod("canDrawOverlays", Context.class).invoke(null, ctx);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 从 /tb/state 取一个字段（解析不出来的返回空串）。 */
    public static String field(String json, String key) {
        if (json == null) {
            return "";
        }
        try {
            JSONObject o = new JSONObject(json);
            return String.valueOf(o.opt(key));
        } catch (Throwable t) {
            return "";
        }
    }
}
