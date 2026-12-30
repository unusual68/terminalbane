package com.terminalbane.core;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DW · 修590】<b>跨局对账</b>（V3-2 补全：隔离档案的**可见面 ＋ 校验面**）。
 *
 * <p>背景：修214 的 {@link StoreSentinel} 已做「隔离档案落盘/回灌」；本类补「人可读的跨局快照 ＋ 启动对账」：
 * <ol>
 *   <li>每 300s 写 {@code FCL/terminalbane-store-last.txt}：在案类型（TypePurge 类型清场 keys）／活跃隔离数／drillTargets 行；</li>
 *   <li>启动后一次（60s 起）：读上份 → 台账 {@code [车45DW 跨局档]} ＋ 把「上次在案（仍能加载的、≤20）」写进嫌疑板（source=「历史在案」）；</li>
 *   <li>drillTargets 较上次变化 ⇒ 点名提示。</li>
 * </ol>
 * 只读只记（**不做任何自动干涉**——恢复动作仍按点名纪律）。开关 {@code crossSession}（默认 true）。
 */
public final class CrossSession {

    public static final AtomicLong SNAPS = new AtomicLong();
    public static final AtomicLong RECALL = new AtomicLong();
    /** 【车45ED ·修594】「历史在案」仍加载命中数（多 loader 判定）。 */
    public static final AtomicLong NOTED = new AtomicLong();

    private static final String LAST = "/storage/emulated/0/FCL/terminalbane-store-last.txt";
    private static final String AGENT_CFG = "/storage/emulated/0/FCL/terminalbane-agent.properties";
    private static final long PERIOD_MS = 300_000L;
    private static final long START_DELAY_MS = 60_000L;

    private static volatile long lastCheck;
    private static volatile long startMs = -1L;
    private static volatile boolean recallDone;

    private CrossSession() {
    }

    public static String line() {
        return "跨局档=存" + SNAPS.get() + "/对" + RECALL.get() + "/载" + NOTED.get();
    }

    /** 由 mod 侧 tick 调用（内部节流）。 */
    public static void tick() {
        try {
            if (!BaneConfig.crossSession) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (startMs < 0L) {
                startMs = now;
            }
            if (!recallDone) {
                if (now - startMs >= START_DELAY_MS) {
                    recallDone = true;
                    recallOnce();
                }
                return; // 启动头 60s 不写档
            }
            if (now - lastCheck < PERIOD_MS) {
                return;
            }
            lastCheck = now;
            writeSnap();
        } catch (Throwable ignored) {
        }
    }

    /** 启动对账：读上份 → 台账 + 嫌疑板（历史在案）。 */
    private static void recallOnce() {
        try {
            String prev = read(LAST);
            if (prev == null || prev.isEmpty()) {
                return;
            }
            String prevTs = extract(prev, "ts=");
            String prevCases = extract(prev, "在案=");
            String prevQuar = extract(prev, "隔离=");
            String prevDrill = extract(prev, "drill=");
            String curDrill = readDrillLine();
            boolean drillChanged = prevDrill != null && !prevDrill.isEmpty() && !prevDrill.equals(curDrill);
            RECALL.incrementAndGet();
            // 【车45ED ·修594】先做「仍加载」判定（多 loader），把 检/中 计数带进台账
            int checked = 0;
            int loaded = 0;
            for (String t : split(prevCases)) {
                if (checked >= 20) {
                    break;
                }
                if (t.isEmpty()) {
                    continue;
                }
                checked++;
                if (classLoadable(t)) {
                    loaded++;
                    NOTED.incrementAndGet();
                    SuspectsFile.note("历史在案", "上局在案类型（仍加载）：" + t, SuspectsFile.rootOf(t));
                }
            }
            GuardEvents.reportThrottled("xsess590",
                    "[车45DW 跨局档] 上次档案（" + prevTs + "）：在案 " + countItems(prevCases) + " 类｜隔离 "
                            + prevQuar + "｜drill=" + prevDrill + "｜仍加载 " + loaded + "/" + checked
                            + (drillChanged ? "（⚠ 较本次有变化：" + curDrill + "）" : ""));
        } catch (Throwable ignored) {
        }
    }

    /** 周期快照（覆盖写）。 */
    private static void writeSnap() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("ts=").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                    .format(new java.util.Date())).append('\n');
            sb.append("在案=");
            try {
                Set<String> keys = TypePurge.TYPE_SWEEP.keySet();
                int n = 0;
                for (String k : keys) {
                    if (k == null) {
                        continue;
                    }
                    if (n > 0) {
                        sb.append(',');
                    }
                    sb.append(k);
                    n++;
                    if (n >= 120) {
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            sb.append('\n');
            sb.append("隔离=").append(Suppressor.quarantineCount()).append('\n');
            sb.append("drill=").append(readDrillLine()).append('\n');
            FileWriter w = new FileWriter(LAST);
            try {
                w.write(sb.toString());
            } finally {
                w.close();
            }
            SNAPS.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** 读 agent 配置里 drillTargets 行（原文；没有 ⇒ "（未设）"）。 */
    private static String readDrillLine() {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(AGENT_CFG), "UTF-8"));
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
        return "（未设）";
    }

    private static String read(String path) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(path), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String ln;
            while ((ln = r.readLine()) != null && sb.length() < 65536) {
                sb.append(ln).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 取「key=」行的值（找不到 ⇒ ""）。 */
    private static String extract(String text, String key) {
        try {
            for (String ln : text.split("\n")) {
                if (ln.startsWith(key)) {
                    return ln.substring(key.length()).trim();
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String[] split(String csv) {
        try {
            if (csv == null || csv.isEmpty()) {
                return new String[0];
            }
            return csv.split(",");
        } catch (Throwable t) {
            return new String[0];
        }
    }

    private static int countItems(String csv) {
        try {
            int n = 0;
            for (String s : split(csv)) {
                if (s != null && !s.isEmpty()) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 【车45ED ·修594】「仍加载」判定改**多 loader**（system → 当前线程 context → 自身 CL，逐级父链）：
     *  原实现只试 system loader —— FCL/ModLauncher 下看不到游戏内类 ⇒ 恒 false ⇒ 本面静默空转
     *  （同修265 TbMac 踩过的坑：「只试 getSystemClassLoader() 必 CNFE ⇒ 恒空串」）。 */
    private static boolean classLoadable(String dotName) {
        if (dotName == null || dotName.isEmpty()) {
            return false;
        }
        java.util.List<ClassLoader> loaders = new java.util.ArrayList<ClassLoader>();
        try {
            loaders.add(ClassLoader.getSystemClassLoader());
        } catch (Throwable ignored) {
        }
        try {
            loaders.add(Thread.currentThread().getContextClassLoader());
        } catch (Throwable ignored) {
        }
        try {
            loaders.add(CrossSession.class.getClassLoader());
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < loaders.size(); i++) {
            ClassLoader cl = loaders.get(i);
            for (ClassLoader cur = cl; cur != null; cur = cur.getParent()) {
                try {
                    Class.forName(dotName, false, cur);
                    return true;
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }
}