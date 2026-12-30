package com.terminalbane.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 【修397 · 红队第十四轮 W52】jar **文件级指纹驻留**。
 *
 * <p><b>要治的对手手法</b>：W45 的自证以「jar 内同名 .class 字节」为基准，但那份基准**是现场读的**
 * ⇒ 对手只要在运行期把 jar 换掉/往 jar 里补条目（或用 UFS 覆盖同名 entry），
 * 我们读到的“基准”就已经是它的版本 ⇒ 自证变成“自己证明自己”。
 *
 * <p><b>本类刀法</b>：**世界就绪前**对 mods 目录每个 jar 做一次**只读指纹**并驻留内存＋落盘台账：
 * <ul>
 *   <li>指纹 = 逐 entry 的 {@code (name, crc32, size)} 累加 hash（{@link ZipEntry#getCrc()} 由中央目录提供，
 *       **无需解压**，成本极低）；</li>
 *   <li>运行期只把这个**内存基准**与“重新从中央目录读到的同一份东西”比对 ⇒
 *       检出「jar 被替换 / 补入条目 / entry 内容被改」；</li>
 *   <li>台账文件：{@code /storage/emulated/0/FCL/terminalbane-jar-fingerprint.txt}（审计与离线复核用）。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：①它防的是「运行期动 jar/中央目录」，防不了「游戏启动前就已经被换过的 jar」
 * （那种情况需要签名/外部校验）；②指纹只覆盖**中央目录可见**的条目，对手用自研 ZipFile 解析器
 * 绕过中央目录（而加载器仍能读到）时看不见 —— 这条留给后续窗口。
 */
public final class JarFingerprint {

    private static final Map<String, String> BASELINE = new HashMap<String, String>();
    private static final AtomicLong CHANGED = new AtomicLong();
    private static final AtomicLong ROUNDS = new AtomicLong();
    private static volatile String lastNote = "";
    private static volatile boolean snapshotted;

    private JarFingerprint() {
    }

    /** 单个 jar 的指纹（逐 entry name+crc+size 累加 hash）。 */
    private static String fingerprintOf(File jar) {
        try {
            ZipFile zf = new ZipFile(jar);
            try {
                long h = 1125899906842597L;
                int n = 0;
                java.util.Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    String nm = e.getName();
                    long c = e.getCrc();
                    long s = e.getSize();
                    long eh = nm.hashCode();
                    eh = eh * 31 + c;
                    eh = eh * 31 + s;
                    h = h * 31 + eh;
                    n++;
                }
                return n + ":" + Long.toHexString(h);
            } finally {
                zf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 建基线（幂等；由启动链在世界就绪前调用）。 */
    public static synchronized void snapshot(File modsDir) {
        try {
            if (snapshotted || modsDir == null) {
                return;
            }
            File[] fs = modsDir.listFiles();
            if (fs == null) {
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("# TerminalBane jar 指纹基线（W52）\n");
            for (File f : fs) {
                try {
                    String n = f.getName();
                    if (!n.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                        continue;
                    }
                    String fp = fingerprintOf(f);
                    if (fp == null) {
                        continue;
                    }
                    BASELINE.put(n, fp);
                    sb.append(n).append(' ').append(f.length()).append(' ').append(fp).append('\n');
                } catch (Throwable ignored) {
                }
            }
            snapshotted = true;
            write(sb.toString());
            AgentLog.info("[修397-W52 jar指纹] 基线已驻留：" + BASELINE.size() + " 个 jar"
                    + "（逐 entry name+crc+size 累加 hash，无需解压）");
        } catch (Throwable ignored) {
        }
    }

    private static void write(String text) {
        Writer w = null;
        try {
            w = new OutputStreamWriter(new FileOutputStream(
                    "/storage/emulated/0/FCL/terminalbane-jar-fingerprint.txt", false), "UTF-8");
            w.write(text);
        } catch (Throwable ignored) {
        } finally {
            try {
                if (w != null) {
                    w.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 运行期复核（只读中央目录，不解压）。 */
    public static void verify(File modsDir) {
        try {
            if (!snapshotted || modsDir == null) {
                return;
            }
            long r = ROUNDS.incrementAndGet();
            // 【修404】性能：jar 指纹复核（要打开每个 jar 读中央目录）改为**每 5 轮**一次
            if (r % 5L != 0L) {
                return;
            }
            File[] fs = modsDir.listFiles();
            if (fs == null) {
                return;
            }
            for (File f : fs) {
                try {
                    String n = f.getName();
                    if (!n.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                        continue;
                    }
                    String base = BASELINE.get(n);
                    String now = fingerprintOf(f);
                    if (base == null) {
                        CHANGED.incrementAndGet();
                        lastNote = n + "（新增）";
                        AgentLog.warn("[修397-W52 jar指纹] ⚠ 基线里没有的 jar 出现了：" + n
                                + " ⇒ 运行期被放入新 jar（或基线建立过晚）");
                        continue;
                    }
                    if (now != null && !base.equals(now)) {
                        CHANGED.incrementAndGet();
                        lastNote = n + "（条目/内容变）";
                        AgentLog.warn("[修397-W52 jar指纹] ⚠ " + n + " 的中央目录指纹与基线不符"
                                + "（基线 " + base + " → 现在 " + now + "）⇒ jar 在运行期被替换/补条目");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 摘要行。 */
    public static String summaryLine() {
        try {
            if (!snapshotted) {
                return "jar指纹=未建基线";
            }
            if (CHANGED.get() == 0L) {
                return "jar指纹=一致" + BASELINE.size() + "个jar（核" + ROUNDS.get() + "轮）";
            }
            return "jar指纹=⚠变动" + CHANGED.get() + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "jar指纹=?";
        }
    }
}