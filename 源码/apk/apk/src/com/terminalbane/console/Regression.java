package com.terminalbane.console;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 实机回归自检（修780）。
 *
 * <p>把"每次发版靠人截图"变成"点一下出清单"：能自动验的全自动，验不了的给明确的手动步骤。
 * 每一行都带证据（文件/md5/端点返回/日志行），失败时直接说出来该看哪里。
 */
public final class Regression {

    private Regression() {
    }

    /** 一条检查结果。 */
    public static final class Item {
        public final String name;
        public final boolean ok;
        public final String detail;
        /** 失败时是否阻塞主要功能（用于汇总判定）。 */
        public final boolean fatal;

        Item(String name, boolean ok, String detail, boolean fatal) {
            this.name = name;
            this.ok = ok;
            this.detail = detail;
            this.fatal = fatal;
        }
    }

    /** 跑全套检查（会在调用线程做 IO，界面请放后台线程）。 */
    public static List<Item> run(Context ctx) {
        List<Item> out = new ArrayList<Item>();

        // 1. 文件层
        File fcl = TbPaths.fclRoot();
        out.add(new Item("FCL 目录", fcl.isDirectory(), fcl.getAbsolutePath(), true));
        File vj = TbPaths.versionJson();
        out.add(new Item("版本 json", vj.isFile(), vj.getName() + " " + vj.length() + " B", true));
        out.add(new Item("mod jar", TbPaths.modJar().isFile(),
                MainActivity.md5(TbPaths.modJar()), true));
        out.add(new Item("agent jar", TbPaths.agentJar().isFile(),
                MainActivity.md5(TbPaths.agentJar()), true));
        FclInjector.Status inj = FclInjector.status();
        out.add(new Item("agent 注入", inj.agentInjected,
                inj.agentInjected ? TbPaths.agentArg() : "版本 json 里没有 -javaagent ⇒「注入」页", true));

        // 2. 桥
        boolean ping = BridgeClient.ping();
        out.add(new Item("桥 ping", ping, ping ? "pong" : "连不上 " + BridgeClient.baseUrl(), true));
        if (ping) {
            Proto.State st = Proto.parseState(BridgeClient.get("/tb/state"));
            out.add(new Item("协议版本", st.protoMatch(),
                    "mod 报 v" + st.proto + " / APK 期望 v" + Proto.EXPECT, false));
            out.add(new Item("服务端就绪", st.server, st.server ? "已进世界" : "还没进世界（命令只排队）", false));
            try {
                List<Api.Field> fs = Api.schema();
                out.add(new Item("schema", !fs.isEmpty(), fs.size() + " 个可读字段", true));
            } catch (Throwable t) {
                out.add(new Item("schema", false, String.valueOf(t.getMessage()), true));
            }
            try {
                Api.Metrics m = Api.metrics();
                boolean ok = m.fps >= 0 && m.entities >= 0;
                out.add(new Item("指标", ok, m.fps + "fps / 实体 " + m.entities
                        + (ok ? "" : " ⇒ fps/实体取不到（SRG 反射问题）"), false));
                // 【修793】反射命中自检：tick/players 走 getTickCount/getPlayerList（强类型），
                //   它们为 -1 说明服务端侧反射/取数又断了。
                boolean srvOk = st.tick >= 0 && st.players >= 0;
                out.add(new Item("反射命中", srvOk,
                        "tick=" + st.tick + " players=" + st.players
                                + (srvOk ? "" : " ⇒ 服务端取数失效（看 BaneBridge.runCommand 是否走了强类型）"), false));
            } catch (Throwable t) {
                out.add(new Item("指标", false, String.valueOf(t.getMessage()), false));
            }
            try {
                List<Api.Page> pages = Api.uiPages();
                out.add(new Item("剑界面页清单", !pages.isEmpty(), pages.size() + " 页", false));
            } catch (Throwable t) {
                out.add(new Item("剑界面页清单", false, String.valueOf(t.getMessage()), false));
            }
        }

        // 3. agent
        AgentHub.State as = AgentHub.state();
        boolean fresh = as.ok && as.ageSec >= 0 && as.ageSec < 30;
        out.add(new Item("agent 快照", fresh,
                as.ok ? String.format(java.util.Locale.US, "%.0f 秒前", as.ageSec) : as.err, false));
        if (as.ok) {
            out.add(new Item("transformer", as.trafo > 0, as.trafo + " 个在册", false));
            out.add(new Item("selfMiss", as.selfMiss < 5, String.valueOf(as.selfMiss), false));
            out.add(new Item("CFLH", as.cflhDead == 0, as.cflhDead + " 次无响应", false));
            out.add(new Item("disarm", !as.disarmed,
                    as.disarmed ? "已 disarm：命令只记账不动手 ⇒「agent」页 rearm" : "正常", false));
        }

        // 4. 日志冒烟：最近一局里有没有"命令丢弃"（SRG 类问题的冒泡点）
        List<String> game = LogReader.tail(TbPaths.gameLog(), 400);
        int dropped = 0;
        for (String line : game) {
            if (line.indexOf("命令丢弃") >= 0) {
                dropped++;
            }
        }
        out.add(new Item("命令丢弃", dropped == 0,
                dropped == 0 ? "尾 400 行没有" : dropped + " 次 ⇒ 看 [桥] 行（SRG/服务端未就绪）", false));
        String bridgeLine = LogReader.last(game, "[桥] 已启动");
        out.add(new Item("桥启动日志", bridgeLine.length() > 0,
                bridgeLine.length() > 0 ? bridgeLine : "尾 400 行没有 [桥] 已启动", false));

        // 5. APK 自身
        out.add(new Item("悬浮权限", Diag.canOverlay(ctx), Diag.canOverlay(ctx) ? "已授权" : "未授权", false));
        out.add(new Item("APK 版本", true, "v" + version(ctx), false));
        return out;
    }

    static String version(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 汇总：致命失败数 + 总失败数。 */
    public static int[] summary(List<Item> items) {
        int fatal = 0;
        int fail = 0;
        for (Item i : items) {
            if (!i.ok) {
                fail++;
                if (i.fatal) {
                    fatal++;
                }
            }
        }
        return new int[]{fail, fatal};
    }

    /** 渲染成可复制的文本。 */
    public static String render(List<Item> items) {
        int[] s = summary(items);
        StringBuilder sb = new StringBuilder();
        sb.append("TerminalBane 实机回归：").append(items.size() - s[0]).append(" 通过 / ")
                .append(s[0]).append(" 失败（其中致命 ").append(s[1]).append("）\n");
        for (Item i : items) {
            sb.append(i.ok ? "[OK]   " : (i.fatal ? "[FAIL*] " : "[FAIL]  "))
                    .append(i.name).append("：").append(i.detail).append('\n');
        }
        return sb.toString();
    }
}
