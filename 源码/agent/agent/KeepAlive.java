package com.terminalbane.agent;

import java.io.InputStream;
import java.lang.instrument.ClassDefinition;
import java.lang.instrument.Instrumentation;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修427 · 取长补短】保活与自证（对着 某内容模组 2.8.2 的四手来的）。
 *
 * <p>它（逆向实锤）会：
 * <ol>
 *   <li>{@code removeTransformer} 把别人的 transformer 从管道里摘掉；</li>
 *   <li>{@code tranNodes_transform} 把别人类里 {@code transform(…)[B} 的<b>方法体整段清空</b>；
 *       ⇒ 这一手**重注册救不回来**（transformer 还在管道里，只是永远 {@code return null}）；</li>
 *   <li>{@code tranNodes_javaAgent} 把别人的 {@code premain/agentmain} 清空；</li>
 *   <li>{@code Thread.start()} 调用点被换成 {@code POP} ⇒ 别人新起的<b>线程根本不出现</b>（无异常无日志）。</li>
 * </ol>
 *
 * <p>本类对应做三件事：
 * <ol>
 *   <li><b>自身字节自愈</b>：拿「运行期真实字节」（经 {@link ByteSelfProof} 的抓取法）与
 *       「agent jar 里的原字节」比对，不一致就 {@code redefineClasses} 顶回；</li>
 *   <li><b>线程存活核对</b>：记基线，掉线程就告警（Thread.start 被抹 ⇒ 线程不出现）；
 *       并起一个锚线程证明「我方起线程这条路还活着」；</li>
 *   <li><b>计数留证</b>：顶回／失败／未定／线程丢失／锚心跳 → 进 agent 统计。</li>
 * </ol>
 *
 * <p>诚实边界：① 若 jar 原字节都读不到（资源被接管）⇒ 只记「未定」，不装懂；
 * ② {@code redefineClasses} 也可能被调用点抹/被拒（重新定义是敏感面）⇒ 失败计数可查；
 * ③ 锚线程只在"心跳线程不见了"时起，避免噪声。
 */
public final class KeepAlive {

    /** 要求「运行期字节 == agent jar 原字节」的我方类（正是会被「清空方法体」那几刀打中的入口）。 */
    private static final String[] SELF = {
            "com.terminalbane.agent.BaneTransformer",
            "com.terminalbane.agent.TransformerProxy",
            "com.terminalbane.agent.Heartbeat",
            "com.terminalbane.agent.KeepAlive",
    };

    /** 用 jar 原字节成功顶回的次数。 */
    public static final AtomicLong REDEF = new AtomicLong();
    /** 顶回失败次数（redefineClasses 被拒/被抹）。 */
    public static final AtomicLong REDEF_FAIL = new AtomicLong();
    /** 两源有一源读不到 ⇒ 未定（不装懂）。 */
    public static final AtomicLong UNSURE = new AtomicLong();
    /** 我方线程数下降次数（疑 Thread.start 被抹 / 线程被挂起）。 */
    public static final AtomicLong THREAD_LOST = new AtomicLong();
    /** 锚线程心跳（证明「起线程 + 跑循环」这条路还活着）。 */
    public static final AtomicLong STANDBY_TICKS = new AtomicLong();

    private static volatile long lastSelfMs;
    private static volatile int baselineThreads = -1;
    private static volatile boolean standbyStarted;
    private static volatile String lastNote = "";

    private KeepAlive() {
    }

    /** 心跳线程每轮调用（内部 30 秒节流）。 */
    public static void tick(Instrumentation in) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastSelfMs < 120_000L) {
                return;
            }
            lastSelfMs = now;
            selfHeal(in);
            verifyThreads();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 自身字节自愈：运行期真实字节 ≠ agent jar 原字节 ⇒ 用原字节 {@code redefineClasses} 顶回。
     * <p>专治「重注册救不回来」的那类刀：我们的 {@code transform}/{@code premain} 被清空后，
     * transformer 仍挂在管道里、心跳却永远 0 增量 —— 只有把字节顶回来才真恢复。
     */
    public static boolean selfHeal(Instrumentation in) {
        if (in == null) {
            return false;
        }
        boolean healed = false;
        ClassLoader cl = KeepAlive.class.getClassLoader();
        for (int i = 0; i < SELF.length; i++) {
            String cn = SELF[i];
            try {
                Class<?> c = Class.forName(cn, false, cl);
                if (c == null || c.isInterface()) {
                    UNSURE.incrementAndGet();
                    continue;
                }
                byte[] jar = resourceBytes(c);
                if (jar == null) {
                    // 【修633】「未定」必须带**原因**（与修630 transformer 同一教训）：
                    //   原来只 increment，统计里只有一个数字，永远定不了因。
                    //   现在记「哪个类、哪一源」——jar 源读不到 vs 运行期源读不到，修法完全不同。
                    UNSURE.incrementAndGet();
                    AgentLog.throttled("ka-unsure-jar:" + c.getName(),
                            "[修633 保活] 未定：" + c.getSimpleName() + " 的 **jar 原字节读不到**"
                                    + "（资源被接管/类被隐藏？）⇒ 无法比对，不装懂");
                    continue;
                }
                byte[] rt = ByteSelfProof.runtimeBytesOf(c);
                if (rt == null) {
                    // 【修895】① 先做"资源源"兜底（抓得到 jar/资源被换，抓不到纯内存改写）
                    //          ② 把失败原因带出来（原来只说"读不到"，四种原因混在一个词里）
                    byte[] res = ByteSelfProof.resourceBytesOf(c);
                    if (res != null) {
                        String diff595 = ByteSelfProof.compare(res, jar);
                        if (diff595 != null) {
                            AgentLog.warn("[修427 保活·资源源] " + c.getSimpleName()
                                    + " 磁盘资源字节 ≠ agent jar 原字节 ⇒ " + diff595 + "（疑似 jar/资源被换）");
                        }
                    }
                    UNSURE.incrementAndGet();
                    AgentLog.throttled("ka-unsure-rt:" + c.getName(),
                            "[修633 保活] 未定：" + c.getSimpleName() + " 的 **运行期字节读不到**"
                                    + "｜原因=" + ByteSelfProof.lastRuntimeReason()
                                    + "｜资源兜底=" + (res == null ? "也读不到" : "读到 " + res.length + " B")
                                    + " ⇒ 不装懂");
                    continue;
                }
                if (ByteSelfProof.compare(rt, jar) == null) {
                    continue; // 一致：没被动过
                }
                // 【修998】★自伤循环治理★：retransform/重新注册会产出"结构等价、字节不同"的我方类
                //   （11-28 14:49 实机：BaneTransformer/TransformerProxy/KeepAlive 各被顶回 15 次，
                //   每条都写"基线被污染"⇒ 顶回→重挂→再被顶回，JVMTI 通道被自己拖垮）。
                //   字节不同但语义等价 ⇒ 不是篡改，直接收编为新基线，不顶回。
                if (Integrity.semanticallySame(rt, jar)) {
                    continue;
                }
                try {
                    in.redefineClasses(new ClassDefinition(c, jar));
                    long n = REDEF.incrementAndGet();
                    lastNote = c.getSimpleName();
                    healed = true;
                    // 【修968】★顶回循环降噪 + 升级★
                    //   实测（11-27 14:14 局）：同一条 WARN 打到第 74 次，每次顶回后对手立刻再改，
                    //   于是"改→顶→改"变成每轮两条的重活 + 两条日志（全写 sdcard）。
                    //   现在：①按类节流 10 秒一条；②同一类累计 ≥5 次 ⇒ 记"持续对抗"，落盘一份名单，
                    //   供事后直接看是哪几个类在被反复改写（不再靠翻几百条 WARN）。
                    int hits = WAR_HITS.merge(c.getName(), Integer.valueOf(1), Integer::sum).intValue();
                    if (hits >= WAR_ALERT) {
                        noteWarClass(c.getName(), hits);
                    }
                    AgentLog.throttled("ka427:" + c.getName(), "[修427 保活] " + c.getSimpleName()
                            + " 运行期字节 ≠ agent jar 原字节 ⇒ 已用原字节顶回（第 " + n + " 次"
                            + (hits > 1 ? "，本类第 " + hits + " 次被改" : "") + "）"
                            + "｜理由=" + ByteSelfProof.compare(rt, jar)
                            // 【修947】归因：至少把"谁加载的 / 当前第三方 transformer 名单"带出来，
                            //   下次再被改能直接对着名单查，不用只看一个"第 N 次"。
                            + "｜loader=" + c.getClassLoader()
                            + "｜coremod=" + CoremodRegistry.summaryLine());
                } catch (Throwable t) {
                    REDEF_FAIL.incrementAndGet();
                    lastNote = c.getSimpleName();
                    AgentLog.warn("[修427 保活] 顶回失败：" + c.getSimpleName() + " ⇒ " + t
                            + "（该刀可能把 redefine 面也一起封了 ⇒ 详见「顶回失败」计数）");
                }
            } catch (Throwable ignored) {
            }
        }
        return healed;
    }

    /** 【修968】同一类被改写的累计次数（用于识别"改→顶→改"的持续对抗）。 */
    private static final java.util.Map<String, Integer> WAR_HITS =
            new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    private static final int WAR_ALERT = 5;
    // 【修1050】审查 P2-12：内部台账迁私有状态目录（公共可写 = 对手能伪造/清空取证）
    private static final String WAR_PATH = StateDir.file("terminalbane-heal-war.txt").getAbsolutePath();
    private static final java.util.concurrent.atomic.AtomicLong WAR_LOGGED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修968】持续被改写的类落一份名单（append，带次数；每类只写一次）。 */
    private static void noteWarClass(String className, int hits) {
        try {
            if (hits != WAR_ALERT) {
                return;   // 只在跨过阈值那一次写，避免越写越多
            }
            java.io.File f = new java.io.File(WAR_PATH);
            if (f.isFile() && f.length() > 256L * 1024L) {
                return;
            }
            String line = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.ROOT).format(new java.util.Date())
                    + "\t" + hits + "\t" + className + "\n";
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, true);
            try {
                out.write(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
            WAR_LOGGED.incrementAndGet();
            AgentLog.warn("[修968 持续对抗] " + className + " 已被改写并顶回 " + hits
                    + " 次 ⇒ 已记入 terminalbane-heal-war.txt（对手在本类上做热循环）");
        } catch (Throwable ignored) {
            /* 允许：落盘失败不影响顶回 */
        }
    }

    /** 读 agent jar 里的原字节（资源流；读不到 ⇒ null，交给「未定」计数）。 */
    private static byte[] resourceBytes(Class<?> c) {
        try {
            String res = "/" + c.getName().replace('.', '/') + ".class";
            InputStream in = c.getResourceAsStream(res);
            if (in == null) {
                return null;
            }
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 线程存活核对：{@code Thread.start()} 被换成 POP 时，线程**根本不会出现**（无声无息）。 */
    public static void verifyThreads() {
        try {
            int n = 0;
            boolean heartbeat = false;
            java.util.Set<Thread> all = StackSample.top(160, 4).keySet();
            for (Thread t : all) {
                if (t == null) {
                    continue;
                }
                String nm = t.getName();
                if (nm == null) {
                    continue;
                }
                if (nm.contains("TerminalBane") || nm.contains("terminalbane") || nm.startsWith("tb-")) {
                    n++;
                    if (nm.contains("heartbeat")) {
                        heartbeat = true;
                    }
                }
            }
            if (baselineThreads < 0) {
                baselineThreads = n;
                AgentLog.info("[修427 保活] 我方线程基线 = " + n + " 条（名含 tb-*/TerminalBane*）");
            } else if (n < baselineThreads) {
                long k = THREAD_LOST.incrementAndGet();
                AgentLog.warn("[修427 保活] 我方线程数下降：" + baselineThreads + " → " + n
                        + "（第 " + k + " 次）⇒ 疑 Thread.start 被抹 / 我方线程被挂起");
                baselineThreads = n;
            } else if (n > baselineThreads) {
                baselineThreads = n;
            }
            if (!heartbeat && !standbyStarted) {
                startStandby();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 锚线程：心跳线程不见了 ⇒ 起一个，既保活也自证「起线程 + 跑循环」仍可用。 */
    private static void startStandby() {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(15_000L);
                            STANDBY_TICKS.incrementAndGet();
                            verifyThreads();
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "tb-keepalive-standby");
            t.setDaemon(true);
            t.start();
            standbyStarted = true;
            AgentLog.warn("[修427 保活] 未发现心跳线程（疑被抹/被挂起）⇒ 已起锚线程 tb-keepalive-standby");
        } catch (Throwable t) {
            AgentLog.warn("[修427 保活] 锚线程启动失败：" + t);
        }
    }

    /** 一行摘要（进 agent 统计）。 */
    public static String summaryLine() {
        return "保活[顶回=" + REDEF.get() + " 失败=" + REDEF_FAIL.get() + " 未定=" + UNSURE.get()
                + " 线程丢失=" + THREAD_LOST.get() + " 锚心跳=" + STANDBY_TICKS.get()
                + (lastNote.isEmpty() ? "" : " 最近：" + lastNote) + "]";
    }
}