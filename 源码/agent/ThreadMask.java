package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修486 · 车23】**线程名免疫**：给它（回响物语的 ArtemisAgent）的“名字判据”里送一个 {@code Worker}。
 *
 * <p><b>实证背景</b>（2026-09-27 23:25 局，现场在 FCL 抓的游戏 stdout：
 * {@code /storage/emulated/0/FCL/log/latest_game.log}）：
 * <pre>
 * [Artemis] 已清理第三方线程：tb-hb-file（daemon=true，栈顶 java.lang.Thread.sleep，判定帧=深度1 com.terminalbane.agent.LastGasp$2.run）
 * [Artemis] 已清理第三方线程：tb-heartbeat / tb-neutralizer / tb-bootquiet-watch / tb-reflectsentry / tb-sealreassert …
 * </pre>
 * 反编译凶手类 {@code net.mcreator.echoesoflegend.agent.ArtemisAgent}：
 * <ul>
 *   <li>{@code logEnemyThreads()/killEnemyThreads()}先用**线程名**跳过一批
 *       （{@code Render/Server/main/Worker/worker/modloading/Netty/ForkJoinPool/CommonPool/…}）；</li>
 *   <li>再用 {@code isEnemyThreadStack(stack)} 判“敌线程”：栈里**没有**任何原版/Forge 帧、且存在**不在白名单**
 *       的类帧（白名单＝{@code java./jdk./lwjgl./net.minecraft./cpw.mods./…}）⇒ 判敌；</li>
 *   <li>对命中的线程三连：{@code interrupt()} → {@code stop()} → {@code suspend()}。</li>
 * </ul>
 * ⇒ 我方 {@code tb-*}/{@code terminalbane-*}/{@code wp-*} 线程每次都判敌被“清理”：
 * {@code stop()} 杀掉正持锁的线程会**让锁永不释放**（主线程于是永久卡在 IWP 初始化＝我们查了半天的
 * “早期静默停滞”），{@code suspend()} 则造成“线程活着、状态正常、却一行不写”（取证线程只有 RUN 之谜）。
 *
 * <p><b>本刀只改名、不碰它的 jar</b>：把我方线程名补上 {@code -Worker}（保留 {@code tb-}/{@code terminalbane}
 * 前缀 ⇒ 我方按名识别线程的工具不受影响），于是它**在第一道名字判据就把我们跳过**。
 * 与“车23 的 A 刀（哑火它的 killEnemyThreads/logEnemyThreads）”互为双保险。
 */
public final class ThreadMask {

    /** 已改名线程累计数。 */
    public static final AtomicLong RENAMED = new AtomicLong();
    private static volatile boolean started = false;

    private ThreadMask() {
    }

    public static void start() {
        if (started) {
            return;
        }
        started = true;
        try {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(2000L);
                            int n = sweep();
                            if (n > 0) {
                                AgentLog.throttled("mask486",
                                        "[修486 线程名免疫] 本段给 " + n + " 条我方线程名补了 Worker"
                                                + "（累计 " + RENAMED.get() + "）⇒ 它的名字判据会跳过我们");
                            }
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "tb-Worker-mask");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修486 线程名免疫] 已接线：每 2 秒把我方线程名补上 Worker（给它第一条名字判据送跳过）");
        } catch (Throwable ignored) {
        }
    }

    /** 扫一遍并改名（返回本次改名条数）。 */
    private static int sweep() {
        int n = 0;
        for (Thread th : liveThreads()) {
            try {
                if (th == null) {
                    continue;
                }
                String nm = th.getName();
                if (nm == null || !isOurs(nm)) {
                    continue;
                }
                if (nm.contains("Worker") || nm.contains("worker")) {
                    continue;
                }
                th.setName(nm + "-Worker");
                n++;
            } catch (Throwable ignored) {
            }
        }
        if (n > 0) {
            RENAMED.addAndGet(n);
        }
        return n;
    }

    /** 是不是我方线程（按名，前缀判据与其它工具一致；额外含 mod 侧 {@code wp-*} 线程）。 */
    private static boolean isOurs(String nm) {
        return nm.contains("tb-") || nm.contains("TerminalBane") || nm.contains("terminalbane")
                || nm.startsWith("wp-");
    }

    /** 线程组枚举（**不用 getAllStackTraces**：那是全局安全点，我们自己也不该制造）。 */
    private static List<Thread> liveThreads() {
        List<Thread> out = new ArrayList<Thread>();
        try {
            ThreadGroup g = Thread.currentThread().getThreadGroup();
            ThreadGroup root = g;
            while (root != null && root.getParent() != null) {
                root = root.getParent();
            }
            int n = root.activeCount() + 16;
            Thread[] arr = new Thread[n];
            int got = root.enumerate(arr, true);
            for (int i = 0; i < got; i++) {
                if (arr[i] != null) {
                    out.add(arr[i]);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 改名计数（供自证行/台账）。 */
    public static long renamed() {
        return RENAMED.get();
    }
}