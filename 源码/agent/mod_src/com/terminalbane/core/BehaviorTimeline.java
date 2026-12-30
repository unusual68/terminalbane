package com.terminalbane.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * 【修717】对手行为时间线：把“谁在什么时候做了什么”合成一份可读文本。
 *
 * <p>数据源（都是既有的只读台账）：
 * <ul>
 *   <li>{@link AttackerLedger#summary(int)}：攻击者账本</li>
 *   <li>{@link CombatNamespaces#line()}：正在交战的命名空间</li>
 *   <li>{@link ItemQuarantine#line()}：清包/证据</li>
 *   <li>{@link AllReturn#statusLine()}：全返回状态</li>
 *   <li>{@link ActionLedger#tail(int)}：跨侧动作台账（时间顺序）</li>
 * </ul>
 *
 * <p>输出到 {@code /storage/emulated/0/FCL/terminalbane-timeline.txt}，并可由 {@code /tbk case} 打包。
 * 只读，不改任何状态。
 */
public final class BehaviorTimeline {

    /** 时间线文件（FCL 根目录；CasePack 会打包它）。 */
    public static final String OUT = "/storage/emulated/0/FCL/terminalbane-timeline.txt";

    private BehaviorTimeline() {
    }

    /** 生成文本（不写盘）。 */
    public static String build(int limit) {
        StringBuilder b = new StringBuilder(8192);
        try {
            b.append("===== TerminalBane 行为时间线 =====\n");
            b.append("时间=").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())).append('\n');
            b.append("攻击者账本=").append(safe(() -> AttackerLedger.summary(10))).append('\n');
            b.append("交战命名空间=").append(safe(() -> CombatNamespaces.line())).append('\n');
            b.append("清包=").append(safe(() -> ItemQuarantine.line())).append('\n');
            b.append("最近证据=").append(recentEvidenceLine()).append('\n');
            b.append("全返回=").append(safe(() -> AllReturn.statusLine())).append('\n');
            b.append("结构全返回=").append(structuralTargets()).append('\n');
            b.append("--- 最近 actions（时间顺序）---\n");
            List<String> tail = ActionLedger.tail(Math.max(1, limit));
            if (tail == null || tail.isEmpty()) {
                b.append("（无）\n");
            } else {
                for (String l : tail) {
                    b.append(l).append('\n');
                }
            }
        } catch (Throwable t) {
            b.append("时间线异常：").append(t).append('\n');
        }
        return b.toString();
    }

    /** 生成并写盘，返回路径。 */
    public static String write(int limit) throws Exception {
        String text = build(limit);
        Files.write(Paths.get(OUT), text.getBytes(StandardCharsets.UTF_8));
        return OUT;
    }

    /** 【修719】最近 5 条清包证据（物品注册名 + 多少秒前）。 */
    private static String recentEvidenceLine() {
        try {
            java.util.List<String> ev = ItemQuarantine.recentEvidence(5);
            if (ev.isEmpty()) {
                return "（无）";
            }
            StringBuilder b = new StringBuilder();
            for (String e : ev) {
                if (b.length() > 0) {
                    b.append("；");
                }
                b.append(e);
            }
            return b.toString();
        } catch (Throwable t) {
            return "（读取失败）";
        }
    }

    private interface Sup {
        String get() throws Throwable;
    }

    private static String safe(Sup s) {
        try {
            String v = s.get();
            return v == null ? "-" : v;
        } catch (Throwable t) {
            return "（读取失败：" + t + "）";
        }
    }

    /** 反射读 AgentBridge 的结构全返回目标（不把 client 包类硬加载进服务端专用服）。 */
    private static String structuralTargets() {
        try {
            Class<?> ab = Class.forName("com.terminalbane.client.AgentBridge", false,
                    BehaviorTimeline.class.getClassLoader());
            Object v = ab.getMethod("structuralTargets").invoke(null);
            String s = v == null ? "" : String.valueOf(v);
            return s.isEmpty() ? "（空）" : s;
        } catch (Throwable t) {
            return "（读不到）";
        }
    }
}
