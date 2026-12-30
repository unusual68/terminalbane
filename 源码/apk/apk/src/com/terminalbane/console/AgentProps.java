package com.terminalbane.console;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * agent 配置（terminalbane-agent.properties）的**行级**编辑器。
 *
 * <p>为什么不是"整体重写"：这个文件里有 1000+ 行历史注释与取值说明，整体重写会把解释全丢掉，
 * 而解释是这个仓库唯一的"为什么这么设"的记录（经验与教训.md 的配套）。
 *
 * <p>每次写之前都落一份 {@code .bak_tbconsole-<时间戳>}。
 */
public final class AgentProps {

    /**
     * 界面里提供的布尔键（true/false）。
     *
     * <p>【修1025-APK】K9：`counterLevel` 是 **int 档位**（agent CounterLevel.parseInt，
     * 0 观测 / 1 防御 / 2 标准 / 3 锁定），旧版把它当 bool 翻 ⇒ 写 `true/false`，
     * agent 解析失败回退默认 HARD=2，档位被悄悄重置。现已移到 {@link #INT_KEYS}。
     */
    public static final String[] BOOL_KEYS = {
            "safeMode", "antiPurge", "onlyDrillScope",
            "neutralizerWatch", "neutralizeEnemyTransformers", "pipelineReorder",
            "preReadyDefense", "vanillaHostSeal", "callFixOff", "reflectGuard", "defineGuard",
            "guardUnsafe", "nativeGuard", "guardJavassist", "guardMixin", "guardAsm"
    };

    /**
     * 界面里提供的数字键（【修1025-APK】K9；写入前校验 0..上限）。
     *
     * <p>【修1054-APK】加 {@code interceptionTier}（agent 的拦截档位，0 观测/1 防御/2 全面）：
     * 2026-12-01 夜局实证 agent.properties=1 而 mod config=2 ⇒ 生效=min=1，火力不足
     * （血 20→3.6 锁住打不死）。这个键与 mod 的 counterLevel 是**两套**档位，都要拉满才有效。
     * 走本界面改会自动重签（{@link CfgSig}），不需要手删 #tb-sig2= 行。
     */
    public static final String[] INT_KEYS = {"counterLevel", "interceptionTier"};

    /** 数字键的合法区间（含端点）；未知键返回 {0, 0}。 */
    public static int[] intRange(String key) {
        if ("counterLevel".equals(key)) {
            return new int[]{0, 3};
        }
        if ("interceptionTier".equals(key)) {
            return new int[]{0, 2};
        }
        return new int[]{0, 0};
    }

    private AgentProps() {
    }

    public static File file() {
        return TbPaths.agentProps();
    }

    /** 【修1073】读任意 properties 行集（panic 需要同款行级编辑 mod 配置文件）。 */
    public static List<String> linesOf(File f) {
        List<String> out = new ArrayList<String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                out.add(line);
            }
        } catch (Throwable ignored) {
            /* 允许：文件不存在 = 空列表 */
        } finally {
            Store.close(r);
        }
        return out;
    }

    public static List<String> lines() {
        return linesOf(file());
    }

    /** 只取有效键值（跳过注释与空行；行内 # 之后的内容被剥掉）。 */
    public static LinkedHashMap<String, String> read() {
        LinkedHashMap<String, String> m = new LinkedHashMap<String, String>();
        for (String line : lines()) {
            String t = line.trim();
            if (t.length() == 0 || t.startsWith("#") || t.startsWith("!")) {
                continue;
            }
            int i = t.indexOf('=');
            if (i <= 0) {
                continue;
            }
            String k = t.substring(0, i).trim();
            String v = stripComment(t.substring(i + 1)).trim();
            m.put(k, v);
        }
        return m;
    }

    private static String stripComment(String v) {
        int i = v.indexOf("  #");
        if (i < 0) {
            i = v.indexOf("\t#");
        }
        if (i < 0) {
            i = v.indexOf(" #");
        }
        return i < 0 ? v : v.substring(0, i);
    }

    /**
     * 改一个键：找到第一处 {@code key=} 行替换（保留它后面的注释），没有则追加到末尾。
     *
     * @return 备份文件名；失败返回 null
     */
    public static String setKey(String key, String value) {
        return setKeyIn(file(), key, value, true);
    }

    /**
     * 【修1073】对任意 properties 文件做同款行级编辑（panic 用它写 **mod 配置文件**的
     * {@code interceptionTier=0}，让 agent 的 TierAlign 5 秒热对账立即全停字节层）。
     *
     * @param sign true = 写后重签（agent 配置必须；mod 配置无签名机制传 false）
     * @return 备份文件名；失败返回 null
     */
    public static String setKeyIn(File f, String key, String value, boolean sign) {
        if (f == null || !f.isFile()) {
            return null;
        }
        String backup = backup(f);
        List<String> src = linesOf(f);
        boolean hit = false;
        List<String> out = new ArrayList<String>(src.size() + 1);
        for (String line : src) {
            String t = line.trim();
            if (!hit && !t.startsWith("#") && t.startsWith(key + "=")) {
                String rest = line.substring(line.indexOf('=') + 1);
                String tail = "";
                int c = rest.indexOf('#');
                if (c > 0 && (rest.charAt(c - 1) == ' ' || rest.charAt(c - 1) == '\t')) {
                    tail = "  " + rest.substring(c);
                }
                out.add(key + "=" + value + tail);
                hit = true;
            } else {
                out.add(line);
            }
        }
        if (!hit) {
            out.add("");
            out.add("# [TB Console] 新增键");
            out.add(key + "=" + value);
        }
        if (!writeAll(f, out)) {
            restore(f, backup);
            return null;
        }
        // 【修1053-APK】写后重签：agent 修1050 起校验末行 #tb-sig2=。
        //   旧版只改正文不重签 ⇒ agent 下次启动判"第三方篡改"：安全键回滚 + 整份配置被重写成
        //   裸 k=v（千行注释全丢），而 APK 已经提示"已写入"。重签失败则还原备份，绝不留错签名。
        if (sign && !CfgSig.signFile(f)) {
            restore(f, backup);
            return null;
        }
        return backup;
    }

    /** 【修1053-APK】把 {@code .bak_tbconsole-<ts>} 原样复制回去（字节级，不经文本解码）。 */
    private static void restore(File f, String backupName) {
        if (backupName == null || backupName.length() == 0) {
            return;
        }
        File b = new File(f.getParentFile(), backupName);
        if (!b.isFile()) {
            return;
        }
        FileInputStream in = null;
        FileOutputStream os = null;
        try {
            in = new FileInputStream(b);
            os = new FileOutputStream(f);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
            }
            os.flush();
        } catch (Throwable ignored) {
            /* 允许：还原失败由界面提示"未写入"，用户可用备份手恢复 */
        } finally {
            Store.close(in);
            try {
                if (os != null) {
                    os.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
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
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 【修1053-APK】写 tmp → fsync → rename：中途被杀不会把配置截成半截（agent 读半截会回默认值）。 */
    private static boolean writeAll(File f, List<String> out) {
        File tmp = new File(f.getAbsolutePath() + ".tmp-tbconsole");
        FileOutputStream os = null;
        try {
            os = new FileOutputStream(tmp);
            OutputStreamWriter w = new OutputStreamWriter(os, "UTF-8");
            for (String line : out) {
                w.write(line);
                w.write("\n");
            }
            w.flush();
            os.getFD().sync();
        } catch (Throwable ignored) {
            /* 允许：写失败由调用方还原备份并提示"未写入" */
            try {
                if (os != null) {
                    os.close();
                }
            } catch (Throwable ignored2) {
                /* 允许：关闭失败无副作用 */
            }
            return false;
        } finally {
            try {
                if (os != null) {
                    os.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
        try {
            if (!tmp.renameTo(f)) {
                // 极少数文件系统不支持 rename 覆盖：退回直接写（至少不丢新值），由重签兜底。
                FileOutputStream fb = new FileOutputStream(f);
                try {
                    OutputStreamWriter w = new OutputStreamWriter(fb, "UTF-8");
                    for (String line : out) {
                        w.write(line);
                        w.write("\n");
                    }
                    w.flush();
                    fb.getFD().sync();
                } finally {
                    Store.close(fb);
                }
            }
            return true;
        } catch (Throwable ignored) {
            /* 允许：落盘失败由调用方还原 */
            return false;
        }
    }
}
