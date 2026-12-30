package com.terminalbane.core;

import java.util.List;

/**
 * 【修1032】战斗诊断的**纯格式化**（不引用任何 Minecraft 类，可离线 javac 真值表）。
 *
 * <p>用户要求（21:29 局反馈）：我方每次攻击把"进行到哪一步/卡在哪"打到聊天/指令栏，
 * 我方每次受到攻击/死亡压力把"来源/类型/防御/结果"打出来。真实发送在
 * {@link CombatDiag}（服务端主线程 + displayClientMessage）；本类只负责拼行与节流算术，
 * 这样格式/顺序/去重/长度可以在不启动游戏的情况下用真值表钉死。
 *
 * <p>行格式（与用户示例一致）：
 * <pre>
 * [攻] 目标=篡改型生物 步骤=入口→闸门→适配→计划→真伤→写血→直杀→移除→复核 结果=卡在移除（原因…）
 * [防] 来源=xxx 类型=直写血 防御=写血闸 结果=拦下
 * </pre>
 */
public final class CombatDiagFmt {

    /** 最多展示步骤数（超出用 … 收尾，避免聊天栏被单行刷爆）。 */
    public static final int MAX_STEPS = 12;
    /** 单行最大字符数（聊天栏一行约 60 汉字；这里留足但防止极端名/原因把行撑爆）。 */
    public static final int MAX_LINE = 240;
    /** 单个字段（目标名/来源/原因）最大字符数。 */
    public static final int MAX_FIELD = 64;

    private CombatDiagFmt() {
    }

    /** 步骤列表 → "入口→闸门→…"（相邻重复去重；超过 MAX_STEPS 截断并加 …）。 */
    public static String stepsJoin(List<String> steps) {
        if (steps == null || steps.isEmpty()) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        String last = null;
        int shown = 0;
        for (String s : steps) {
            if (s == null || s.isEmpty()) {
                continue;
            }
            String t = shortOf(s, MAX_FIELD);
            if (t.equals(last)) {
                continue;   // 相邻重复（同一段被多路调用）只留一条
            }
            if (shown >= MAX_STEPS) {
                sb.append("→…");
                break;
            }
            if (shown > 0) {
                sb.append('→');
            }
            sb.append(t);
            last = t;
            shown++;
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    /** [攻] 行：目标 + 步骤链 + 结果。 */
    public static String attackLine(String target, List<String> steps, String result) {
        String line = "[攻] 目标=" + shortOf(target, MAX_FIELD)
                + " 步骤=" + stepsJoin(steps)
                + " 结果=" + shortOf(result, MAX_LINE / 2);
        return clamp(line, MAX_LINE);
    }

    /** [防] 行：来源 + 类型 + 防御 + 结果（拦下/放行）。 */
    public static String defenseLine(String source, String type, String defense, boolean blocked, String detail) {
        String line = "[防] 来源=" + shortOf(source, MAX_FIELD)
                + " 类型=" + shortOf(type, MAX_FIELD)
                + " 防御=" + shortOf(defense, MAX_FIELD)
                + " 结果=" + (blocked ? "拦下" : "放行")
                + (detail == null || detail.isEmpty() ? "" : "（" + shortOf(detail, MAX_FIELD) + "）");
        return clamp(line, MAX_LINE);
    }

    /**
     * 节流判定（纯算术）：距上次发送不足 {@code windowMs} 就不发。
     * {@code lastMs<=0} 表示从未发过。
     */
    public static boolean canSend(long nowMs, long lastMs, long windowMs) {
        if (windowMs <= 0L) {
            return true;
        }
        return lastMs <= 0L || nowMs - lastMs >= windowMs || nowMs < lastMs;   // now<last=时钟回退，放行一次
    }

    /** 截断到 n 字符（null→"-"；不换行：聊天行里换行会被拆成多条）。 */
    public static String shortOf(String s, int max) {
        if (s == null) {
            return "-";
        }
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        if (t.isEmpty()) {
            return "-";
        }
        int cap = Math.max(1, max);
        return t.length() <= cap ? t : (t.substring(0, cap) + "…");
    }

    private static String clamp(String s, int max) {
        return shortOf(s, max);
    }
}
