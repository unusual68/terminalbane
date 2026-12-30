package com.terminalbane.agent;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DK · 修582（P1）】<b>嫌疑聚合板</b>——把各探针的“结构性命中”汇成一页，供 mod 侧「嫌疑」页读取。
 *
 * <p>动机（手段加强 v2 · P1）：FFM 命中 / 渲染链注入 / 写入者高频根包 / JVMTI 异常 等证据原本散在各台账，
 * 人要在日志里翻。本类把它们落成统一格式文件：
 * <pre>/storage/emulated/0/FCL/terminalbane-suspects.txt
 * ts|source|root|detail        （root=两段根包，斜杠式；"/"=无根包，仅供查看）</pre>
 *
 * <p>纪律：**只记账、不自动下刀**；同 source+root 60s 去重；文件 256KB 轮转（.old）；全部 try/catch。
 * mod 侧「一键点名」由**人**按按钮，把 root（点号式）追加进 <b>drillTargets</b>（其余点名范围自动从它推导）。
 */
public final class Suspects {

    /** 嫌疑板文件（mod 侧读取同一路径）。 */
    /** 【接手轮 2026-10-16】legacy 公共镜像路径（**外部可写 ⇒ 不可信**，仅供人眼看）。 */
    public static final String FILE = "/storage/emulated/0/FCL/terminalbane-suspects.txt";

    /**
     * 【接手轮 · 复核 P1〈外部文件信任〉】**权威写入路径 = agent 私有状态目录**。
     *
     * <p>要治的病：嫌疑板原来是读 {@code /storage/emulated/0/FCL/terminalbane-suspects.txt}
     * —— 那是**任何有存储权限的 App 都能写**的公共路径；而板上的「加入点名 / 一键采纳 / 一键除根」
     * 会直接写 `drillTargets`（决定点名范围与攻击面）⇒ 伪造几条记录 + 人一点 = 误封无辜模组。
     *
     * <p>现在：agent（也就是我方的唯一合法写入者）把权威副本写进
     * {@link StateDir} 的私有目录（外部 App 无 root 写不进去）；公共路径那份**降级为镜像**，
     * mod 侧读到它时会标记为**不可信**并禁用批量动作（见 {@code SuspectsBoard.isTrusted()}）。
     */
    public static java.io.File primaryFile() {
        try {
            return StateDir.file("terminalbane-suspects.txt");
        } catch (Throwable t) {
            /* 允许：私有目录不可用时退回 legacy（此时 mod 侧会按"不可信"处理） */
            return new java.io.File(FILE);
        }
    }

    private static final ConcurrentHashMap<String, Long> LAST = new ConcurrentHashMap<String, Long>();
    private static final AtomicLong NOTES = new AtomicLong();

    private Suspects() {
    }

    /** 统计一行（进 agent 成绩单）。 */
    public static String line() {
        return "嫌疑板=" + NOTES.get();
    }

    /** 已记录条数。 */
    public static long count() {
        return NOTES.get();
    }

    /**
     * 从斜杠名/点号名推「两段根包」（斜杠式）；不合法返回 ""（允许空 root=仅供查看条目）。
     * 校验：≥2 段、长度≥8；排除原版/JDK/常见库/我方。
     */
    public static String rootOf(String name) {
        try {
            if (name == null) {
                return "";
            }
            String s = name.replace('.', '/');
            String[] seg = s.split("/");
            if (seg.length < 2) {
                return "";
            }
            String root = seg[0] + "/" + seg[1] + "/";
            if (root.length() < 8) {
                return "";
            }
            String low = root.toLowerCase(java.util.Locale.ROOT);
            if (low.startsWith("net/minecraft") || low.startsWith("java/") || low.startsWith("javax/")
                    || low.startsWith("jdk/") || low.startsWith("sun/") || low.startsWith("com/mojang")
                    || low.startsWith("org/spongepowered") || low.startsWith("cpw/mods")
                    || low.startsWith("com/terminalbane") || low.startsWith("org/lwjgl")
                    || low.startsWith("it/unimi") || low.startsWith("io/netty")) {
                return "";
            }
            return root;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 记录一条嫌疑（同 source+root 60s 去重）。 */
    public static void note(String source, String detail, String root) {
        try {
            String src = source == null ? "?" : source;
            String rt = root == null ? "" : root;
            long now = TrustedClock.monoMillis();
            String key = src + "|" + rt;
            Long last = LAST.get(key);
            if (last != null && now - last.longValue() < 60000L) {
                return;
            }
            if (LAST.size() > 256) {
                LAST.clear();
            }
            LAST.put(key, Long.valueOf(now));
            NOTES.incrementAndGet();
            append(now + "|" + src + "|" + rt + "|"
                    + (detail == null ? "" : detail.replace('\n', ' ').replace('|', '/').replace('\r', ' ')));
        } catch (Throwable ignored) {
        }
    }

    private static void append(String line) {
        // 【接手轮】先写**权威**（私有目录），再补 legacy 镜像（镜像写失败不影响权威）
        try {
            java.io.File pf = primaryFile();
            if (pf.getParentFile() != null) {
                pf.getParentFile().mkdirs();
            }
            java.io.FileWriter pw = new java.io.FileWriter(pf, true);
            try {
                pw.write(line + "\n");
            } finally {
                pw.close();
            }
        } catch (Throwable t) {
            /* 允许：私有目录写失败时，下面仍会尝试 legacy 镜像 */
        }
        try {
            java.io.File f = new java.io.File(FILE);
            if (f.length() > 262144L) {
                java.io.File old = new java.io.File(FILE + ".old");
                old.delete();
                f.renameTo(old);
            }
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            try {
                w.write(line + "\n");
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }
}