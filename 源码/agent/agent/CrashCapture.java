package com.terminalbane.agent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 【接手轮 · 2026-10-15】**崩溃现场保全**——治"定不了因，因为证据被下一次启动冲掉了"。
 *
 * <p><b>为什么需要它（真实事故）</b>：10-13 晚上 18:05–19:01 连续多局都在**启动早期**（Forge 日志停在
 * "Launching target 'forgeclient'" 之后、`BuiltInRegistries` 初始化那一段）无声结束。事后想定因却
 * <b>无证可取</b>：
 * <ul>
 *   <li>{@code FCL/log/latest_game.log} —— 下一次启动就被覆盖（FCL 每次启动重写）；</li>
 *   <li>Forge 自己的 {@code <版本目录>/logs/latest.log} —— 只滚动保留 6 份，当晚就被挤掉；</li>
 *   <li>{@code crash-reports/} —— 启动早期失败<b>根本走不到</b> FML 的崩溃处理器，所以没有报告；</li>
 *   <li>{@code hs_err_pid*.log} —— 那几次没有（说明不是 native 崩），但也没人确认过。</li>
 * </ul>
 * 结果是：{@code 事故-2218 §3} 只能拿"崩前 1 秒的日志行"当证据 —— 而那行后来被证明是**容器自检的
 * 测试噪声**（见 {@code 交接材料/事故-证据污染-容器自检写进设备取证文件.md}）。本类就是补上这一环。
 *
 * <p><b>两个保全点</b>：
 * <ol>
 *   <li><b>premain（保上一局）</b>：这一局的 Forge 还没开始写日志 ⇒ 此刻
 *       {@code <版本目录>/logs/latest.log} 还是<b>上一局</b>的全文。上一局若是硬终止（突死）或自退，
 *       这就是唯一能留下的完整现场。</li>
 *   <li><b>shutdown hook（保本局）</b>：JVM 走到关闭时把本局的 FCL 日志 / Forge 日志 / hs_err 一起留档。</li>
 * </ol>
 *
 * <p><b>落盘</b>：{@code /storage/emulated/0/FCL/crash-capture/<MMdd-HHmmss>-<原因>-<文件名>}，
 * 只保留最近 {@link #KEEP} 组（按文件修改时间淘汰最旧，超出即删）。
 *
 * <p><b>纪律</b>：全部 best-effort，任何异常都不得外泄（agent 绝不能因为"存证"把游戏搞崩）；
 * 开关是系统属性 {@code -Dtb.crashCapture=0}（默认开；本工程惯例：**不进配置文件**，避免再增一个键）。
 */
final class CrashCapture {

    private CrashCapture() {
    }

    /** FCL 根目录（设备固定值；{@code -Dtb.fclRoot=…} 可覆盖 —— **供离线自测用**，不动游戏行为）。 */
    private static String root() {
        try {
            String r = System.getProperty("tb.fclRoot", "/storage/emulated/0/FCL");
            return (r == null || r.length() == 0) ? "/storage/emulated/0/FCL" : r;
        } catch (Throwable ignored) {
            /* 允许：属性读失败用设备默认值 */
            return "/storage/emulated/0/FCL";
        }
    }

    /**
     * 【接手轮 · 2026-10-16】**上一局是不是"未捕获错误"退出的**：读 FCL 实时日志尾部找错误签名。
     *
     * <p>为什么要它：{@code LastGasp} 的判据只有"末行是不是 SHUTDOWN"，而**未捕获异常同样会跑 shutdown
     * hook** ⇒ 两者都被记成"自退"。实机踩过：进不去游戏（{@code LinkageError: attempted duplicate abstract
     * class definition}）却被记成"自退"，白误导一轮定因。
     *
     * <p>兜底：文件行数 <50（说明刚被 FCL 重写成本局新文件）时返回 null，避免把本局错误算到上一局头上。
     *
     * @return 最早一处错误行（截断 160 字）；null = 没找到（判为干净退出）
     */
    public static String lastSessionErrorLine() {
        try {
            java.io.File f = new java.io.File(fclLiveLog());
            if (!f.isFile() || f.length() <= 0L) {
                return null;
            }
            java.util.ArrayDeque<String> tail = new java.util.ArrayDeque<String>();
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    tail.addLast(line);
                    if (tail.size() > 400) {
                        tail.removeFirst();
                    }
                }
            } finally {
                r.close();
            }
            if (tail.size() < 50) {
                return null;
            }
            String[] marks = {"LinkageError", "VerifyError", "Exception in thread",
                    "Caused by:", "java.lang.Error", "Uncaught", "NoClassDefFoundError",
                    "ClassNotFoundException", "FATAL"};
            String best = null;
            for (String line : tail) {
                if (line == null || line.length() == 0 || line.startsWith("\tat ")) {
                    continue;
                }
                for (int i = 0; i < marks.length; i++) {
                    if (line.contains(marks[i])) {
                        best = line.trim();
                        break;
                    }
                }
                if (best != null) {
                    break;
                }
            }
            if (best == null) {
                return null;
            }
            return best.length() > 160 ? best.substring(0, 160) : best;
        } catch (Throwable t) {
            /* 允许：读不到就不细化（退回"自退"），不影响主流程 */
            return null;
        }
    }

    /** 现场归档目录。 */
    static String dir() {
        return root() + "/crash-capture";
    }

    /** FCL 的实时日志（每次启动被重写 ⇒ 只有 shutdown 那一瞬能留）。 */
    private static String fclLiveLog() {
        return root() + "/log/latest_game.log";
    }
    /** 单文件上限：超过就只留头 4MB（防把存储写爆）。 */
    private static final long MAX_BYTES = 4L * 1024 * 1024;
    /** 保留最近多少组现场。 */
    private static final int KEEP = 20;
    /** 同一进程只保一次（premain 与 shutdown 各一次是有意的，这里防重复调用）。 */
    private static final AtomicBoolean PREV_DONE = new AtomicBoolean();

    /** 是否开启（{@code -Dtb.crashCapture=0/false} 关闭）。 */
    static boolean enabled() {
        try {
            String v = System.getProperty("tb.crashCapture", "1");
            return !("0".equals(v) || "false".equalsIgnoreCase(v) || "no".equalsIgnoreCase(v));
        } catch (Throwable ignored) {
            /* 允许：属性读失败按"开"（存证是只读行为，失败也只是不存） */
            return true;
        }
    }

    /** 【保上一局】premain 早期调用；{@code reason} 用 LastGasp 的死法定性（突死/自退/首局）。 */
    static void snapshotPrevious(String modsDir, String reason) {
        if (!enabled() || !PREV_DONE.compareAndSet(false, true)) {
            return;
        }
        try {
            File verDir = versionDirOf(modsDir);
            String stamp = stamp();
            // 【修896】★"突死"要分开两种情况★
            //   19:18 那局实测：crash-capture 里 7 个 prev-sudden-death-* 全是**用户正常退出**
            //   （FCL 直接杀进程 ⇒ shutdown hook 不跑 ⇒ 心跳末行不是 SHUTDOWN ⇒ 被判突死）。
            //   这样每局都复制 3~5 个文件（27~70KB），既污染归档又误导"上一局崩了"。
            //   现在：突死且**没有崩溃证据**（最近 15 分钟内没有 crash-reports 新文件、没有 hs_err）
            //   ⇒ 只写一条 1 行说明，不做整包复制。
            boolean noCrashEvidence = reason != null && reason.indexOf("突死") >= 0
                    && !hasCrashEvidence(verDir);
            String tag = "prev-" + (noCrashEvidence ? "proc-killed" : shortReason(reason));
            int n = 0;
            if (noCrashEvidence) {
                n += copy(new File(root() + "/terminalbane-session.txt"), stamp, tag, "tb-session.txt");
            } else {
                n += copy(new File(verDir, "logs/latest.log"), stamp, tag, "forge-latest.log");
                n += copy(new File(fclLiveLog()), stamp, tag, "fcl-latest_game.log");
                n += copy(new File(root() + "/terminalbane-hb.txt"), stamp, tag, "tb-hb.txt");
                n += copy(new File(root() + "/terminalbane-session.txt"), stamp, tag, "tb-session.txt");
                n += copyNewestHsErr(verDir, stamp, tag);
            }
            if (n > 0) {
                // 记一笔到台账（与其余取证同一条链；标签固定便于 grep）
                try {
                    ActionLedger.record("crashCapture", "上一局现场已保全 " + n + " 件｜原因="
                            + shortReason(reason) + "｜目录=" + dir() + "/" + stamp + "-" + tag + "-*");
                } catch (Throwable ignored) {
                    /* 允许：台账写失败不影响存证本身 */
                }
                AgentLog.info("[接手轮 现场保全] 上一局（" + shortReason(reason) + "）的日志已留档 "
                        + n + " 件 ⇒ " + dir() + "/" + stamp + "-" + tag + "-*");
                prune();
            }
        } catch (Throwable ignored) {
            /* 允许：存证失败绝不影响启动 */
        }
    }

    /** 【保本局】shutdown hook 调用（JVM 已经在关：只做最必要的复制）。 */
    static void snapshotCurrent(String modsDir) {
        if (!enabled()) {
            return;
        }
        try {
            File verDir = versionDirOf(modsDir);
            String stamp = stamp();
            String tag = "cur";
            int n = 0;
            n += copy(new File(fclLiveLog()), stamp, tag, "fcl-latest_game.log");
            n += copy(new File(verDir, "logs/latest.log"), stamp, tag, "forge-latest.log");
            n += copyNewestHsErr(verDir, stamp, tag);
            if (n > 0) {
                AgentLog.info("[接手轮 现场保全] 本局日志已留档 " + n + " 件 ⇒ " + dir() + "/" + stamp + "-" + tag + "-*");
                prune();
            }
        } catch (Throwable ignored) {
            /* 允许：同上，关闭阶段绝不抛 */
        }
    }

    // ------------------------------------------------------------------ 内部

    /** 版本目录 = modsDir 的上一级（与 AgentConfig.modsDir 同一口径，不新增配置键）。 */
    private static File versionDirOf(String modsDir) {
        try {
            File md = new File(modsDir == null || modsDir.length() == 0
                    ? "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods" : modsDir);
            File parent = md.getParentFile();
            return parent == null ? md : parent;
        } catch (Throwable ignored) {
            /* 允许：算不出就用默认版本目录（下面的复制各自还会判存在） */
            return new File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580");
        }
    }

    private static String stamp() {
        try {
            return java.time.format.DateTimeFormatter.ofPattern("MMdd-HHmmss")
                    .format(java.time.LocalDateTime.now());
        } catch (Throwable ignored) {
            /* 允许：时间格式化失败退回 epoch（文件名唯一即可） */
            return String.valueOf(System.currentTimeMillis());
        }
    }

    /** 【修896】最近 15 分钟内是否有崩溃证据（crash-reports 新文件 / hs_err_pid*）。 */
    private static boolean hasCrashEvidence(File verDir) {
        try {
            long now = System.currentTimeMillis();
            File cr = new File(verDir, "crash-reports");
            File[] fs = cr.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (f != null && f.isFile() && (now - f.lastModified()) < 15L * 60L * 1000L) {
                        return true;
                    }
                }
            }
            File[] hits = verDir.listFiles();
            if (hits != null) {
                for (File f : hits) {
                    String nm = f == null ? null : f.getName();
                    // 【修896b】★必须看 mtime★：版本目录里躺着 21 个历史 hs_err_pid*.log（最新的 11-22），
                    //   只要"存在"就算证据 ⇒ 这条判据永远为真，proc-killed 永远不生效。
                    //   现在只认 15 分钟内的新崩溃文件。
                    if (nm != null && nm.startsWith("hs_err_pid")
                            && (now - f.lastModified()) < 15L * 60L * 1000L) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：判断失败按"有证据"处理（宁可多存一份，也不丢掉真现场） */
            return true;
        }
        return false;
    }

    private static String shortReason(String reason) {
        try {
            if (reason == null || reason.length() == 0) {
                return "unknown";
            }
            // 用 ASCII 代号：本工程吃过"非 ASCII 路径"的亏（JVM 的 ZipFile / javac @argfile 都会崩），
            // 文件名保持纯 ASCII ⇒ 设备上 ls / grep / 搬运工具都不会出岔子。
            if (reason.indexOf("突死") >= 0) {
                return "sudden-death";
            }
            if (reason.indexOf("自退") >= 0) {
                return "self-exit";
            }
            if (reason.indexOf("首局") >= 0) {
                return "first-run";
            }
            return "unknown";
        } catch (Throwable ignored) {
            /* 允许：命名用，失败给个固定值 */
            return "unknown";
        }
    }

    /** 复制一个文件（>MAX_BYTES 只留头部）。@return 1=成功 0=跳过。 */
    private static int copy(File src, String stamp, String tag, String name) {
        InputStream in = null;
        OutputStream out = null;
        try {
            if (src == null || !src.isFile() || src.length() <= 0L) {
                return 0;
            }
            File dir = new File(dir());
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return 0;
            }
            File dst = new File(dir, stamp + "-" + tag + "-" + name);
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[16384];
            long written = 0L;
            int r;
            while ((r = in.read(buf)) > 0) {
                if (written + r > MAX_BYTES) {
                    out.write(buf, 0, (int) Math.max(0L, MAX_BYTES - written));
                    break;
                }
                out.write(buf, 0, r);
                written += r;
            }
            out.flush();
            return 1;
        } catch (Throwable ignored) {
            /* 允许：单个文件复制失败只损失这一件，不影响其余存证 */
            return 0;
        } finally {
            close(in);
            close(out);
        }
    }

    private static void close(java.io.Closeable c) {
        try {
            if (c != null) {
                c.close();
            }
        } catch (Throwable ignored) {
            /* 允许：关闭失败无补救动作 */
        }
    }

    /** 最近 10 分钟内产生的 hs_err_pid*.log（本局/上局的 JVM 致命错误现场）。 */
    private static int copyNewestHsErr(File verDir, String stamp, String tag) {
        try {
            File[] fs = verDir.listFiles();
            if (fs == null || fs.length == 0) {
                return 0;
            }
            File best = null;
            long now = System.currentTimeMillis();
            for (int i = 0; i < fs.length; i++) {
                File f = fs[i];
                if (f == null || !f.isFile()) {
                    continue;
                }
                String n = f.getName();
                if (!n.startsWith("hs_err_pid") || !n.endsWith(".log")) {
                    continue;
                }
                if (now - f.lastModified() > 10L * 60L * 1000L) {
                    continue;
                }
                if (best == null || f.lastModified() > best.lastModified()) {
                    best = f;
                }
            }
            return best == null ? 0 : copy(best, stamp, tag, "hs_err.log");
        } catch (Throwable ignored) {
            /* 允许：找不到 hs_err 是常态（没有 native 崩就没有这个文件） */
            return 0;
        }
    }

    /** 只保留最近 {@link #KEEP} 个归档文件（按修改时间淘汰最旧）。 */
    private static void prune() {
        try {
            File dir = new File(dir());
            File[] fs = dir.listFiles();
            if (fs == null || fs.length <= KEEP) {
                return;
            }
            Arrays.sort(fs, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(a.lastModified(), b.lastModified());
                }
            });
            for (int i = 0; i < fs.length - KEEP; i++) {
                try {
                    fs[i].delete();
                } catch (Throwable ignored) {
                    /* 允许：删不掉就留着（下轮再试），不影响存证 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响存证 */
        }
    }
}
