package com.terminalbane.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DO · 修585】<b>BootHeal —— 重启后自愈</b>（P3 反制链第二段）。
 *
 * <p>{@link BootLedger} 从「只记账」升级为「重启后动作」：本次启动若检出
 * <b>快速重启（FAST）/ 重启风暴（STORM）</b>，则在**游戏就绪后**（{@link LifeSourceTargets#gameReady()}）执行一次：
 * <ol>
 *   <li>重挂我方 transformer 并排到末位（{@link TransformerEvictor#ensureLast}）；</li>
 *   <li>写一份「点名范围（terminalbane-agent.properties 的 drillTargets 行）」快照到
 *       {@code FCL/terminalbane-bootheal.log}，并与上次快照对比（变化一目了然）；</li>
 * </ol>
 * 台账 {@code [车45DO BootHeal]}；开关 {@code bootHeal}（默认 true）。
 *
 * <p>诚实边界：v1 只做「重挂＋快照」（P3 原案的「重放隔离/禁生成档案校验」在 StoreSentinel 未建前不做）；
 * 全部 run-once、就绪门后、try/catch。
 */
public final class BootHeal {

    /** 实际执行次数。 */
    public static final AtomicLong HEALS = new AtomicLong();

    private static final String SNAP = "/storage/emulated/0/FCL/terminalbane-bootheal.log";
    private static final String CFG = "/storage/emulated/0/FCL/terminalbane-agent.properties";

    private static volatile boolean done;

    private BootHeal() {
    }

    /** 由 TBAgent 的 coremod-watch 循环调用（就绪门后 run-once）。 */
    public static void tick(java.lang.instrument.Instrumentation inst, AgentConfig cfg) {
        try {
            if (done || cfg == null || !cfg.bootHeal) {
                return;
            }
            if (!LifeSourceTargets.gameReady()) {
                return;
            }
            done = true;
            long fast = BootLedger.FAST.get();
            long storm = BootLedger.STORM.get();
            if (fast <= 0L && storm <= 0L) {
                return; // 本次启动无「快速重启/风暴」⇒ 不动作（静默）
            }
            int ok = 0;
            try {
                TransformerEvictor.ensureLast(inst, TBAgent.proxyTransformer());
                ok = 1;
            } catch (Throwable ignored) {
            }
            String drill = readDrillLine();
            String prev = readPrevDrill();
            String changed = drill.equals(prev) ? "" : "（与上次不同）";
            append(System.currentTimeMillis() + "|fast=" + fast + "|storm=" + storm
                    + "|transformer=" + ok + "|" + drill + changed);
            HEALS.incrementAndGet();
            AgentLog.warn("[车45DO BootHeal] 检出快速重启 " + fast + "/风暴 " + storm
                    + " ⇒ 已重挂 transformer（ok=" + ok + "）｜点名范围：" + drill + changed);
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（备用）。 */
    public static String line() {
        return "bootHeal=" + HEALS.get();
    }

    /** 读 agent 配置里 drillTargets 行（原文；没有 ⇒ "drillTargets=（未设）"）。 */
    private static String readDrillLine() {
        BufferedReader r = null;
        try {
            File f = new File(CFG);
            if (!f.isFile()) {
                return "drillTargets=（配置文件缺失）";
            }
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String ln;
            while ((ln = r.readLine()) != null) {
                String t = ln.trim();
                if (t.startsWith("drillTargets")) {
                    return t;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
            }
        }
        return "drillTargets=（未设）";
    }

    /** 读快照文件最后一行的 drillTargets 段（无 ⇒ ""）。 */
    private static String readPrevDrill() {
        try {
            File f = new File(SNAP);
            if (!f.isFile() || f.length() <= 0L) {
                return "";
            }
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
            try {
                long len = raf.length();
                int cap = (int) Math.min(1024L, len);
                byte[] buf = new byte[cap];
                raf.seek(len - cap);
                raf.readFully(buf);
                String s = new String(buf, java.nio.charset.StandardCharsets.UTF_8);
                int nl = s.lastIndexOf('\n');
                if (nl >= 0 && nl + 1 < s.length()) {
                    s = s.substring(nl + 1);
                }
                String[] p = s.split("\\|", 5);
                String v = p.length >= 5 ? p[4] : "";
                return v.replace("（与上次不同）", "");
            } finally {
                raf.close();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void append(String line) {
        try {
            FileWriter w = new FileWriter(SNAP, true);
            try {
                w.write(line + "\n");
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }
}