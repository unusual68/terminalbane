package com.terminalbane.agent;

import java.nio.charset.StandardCharsets;

/**
 * 【第32轮修217】**反探测记账**（L5 反侦察层的补法·上）。
 * <p>
 * 攻方手法（隐忍前的第一步）：先**探测我们在不在** —— 读 javaagent 参数、扫 {@code /proc/self/maps}
 * 找 terminalbane、枚举 transformer 数量、试调 {@code canRemoveEntity} 是否被恒真、看
 * {@code tb_game_ready} / {@code terminalbane-*.dat} 这些文件是否存在。确认之后才决定"要不要隐身"。
 * <p>
 * 旧行为（修173 counterIntel）：只看第三方类是否引用 {@code com/terminalbane}。
 * <p>
 * 本类把检测面**扩到"我方所有标识串"**（命名空间、jar 名、标记文件、档案文件、显示名）：
 * 第三方类的常量池里一旦出现这些串，就记一条（带来源类）——**探测这件事本身会留下痕迹**。
 */
public final class ProbeAudit {

    private ProbeAudit() {
    }

    /** 我方标识串（第三方类出现这些 = 在探测我们）。 */
    private static final String[] TOKENS = {
            "com/terminalbane",
            "com.terminalbane",
            "terminalbane-agent",
            "terminalbane-lifesources",
            "terminalbane-quarantine",
            "terminalbane-agent-stats",
            "tb_game_ready",
            "TerminalBane"
    };

    /** 命中返回报告串（含命中的标识），否则 null。 */
    public static String scan(byte[] classfileBuffer) {
        try {
            if (classfileBuffer == null || classfileBuffer.length < 16) {
                return null;
            }
            for (int i = 0; i < TOKENS.length; i++) {
                byte[] needle = TOKENS[i].getBytes(StandardCharsets.UTF_8);
                if (contains(classfileBuffer, needle)) {
                    return "常量池含我方标识 \"" + TOKENS[i] + "\"（疑在探测我方是否存在 / 读取我方文件）";
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean contains(byte[] hay, byte[] needle) {
        if (hay == null || needle == null || needle.length == 0 || hay.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}