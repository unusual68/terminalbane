package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修338-W6 · 哨兵之哨兵】（红队推演第二轮 W6）
 *
 * <p>推演结论：我方所有「可观测能力」都跑在**守护线程**上（心跳、tick 哨兵、资源哨兵…）。
 * 对手只要把这些线程**杀掉或永久挂起**（反射拿线程引用后 interrupt／按线程名遍历定位／Unsafe 手段／让它卡死），
 * 哨兵就**静默死亡**，而且**没有任何东西会重启它们** —— 防线"看起来还在"，实际全哑。
 * （铁证：全工程 {@code grep isAlive()} 零命中 ⇒ 原来完全没有存活看门狗。）
 *
 * <p>刀法：
 * <ol>
 *   <li>{@link #register(String, Runnable)}：任何守护线程都**通过本类启动**（它负责起线程并记住）；</li>
 *   <li>每 5 秒检查每个注册名的线程是否 {@code isAlive()}，不存活 ⇒ **立刻重建**（计数＋留证）；</li>
 *   <li>看门狗自身用**双守护互监**（A 盯 B、B 盯 A）—— 死一个，另一个把它拉回来（最小可行的自愈闭环）；</li>
 *   <li>线程名**不带**可识别前缀（{@code wp-xxxx}），降低「按名遍历定位我方线程」的成功率。</li>
 * </ol>
 *
 * <p>纪律：只重建自己的线程，绝不碰第三方线程。
 */
public final class SentinelGuard {

    private static final Map<String, Runnable> BODIES = new ConcurrentHashMap<String, Runnable>();
    private static final Map<String, Thread> LIVE = new ConcurrentHashMap<String, Thread>();
    private static final AtomicLong RESTARTS = new AtomicLong();
    private static final AtomicLong CHECKS = new AtomicLong();
    private static volatile boolean armed = false;

    // ---------------- 【修439 · 收敛线程】 ----------------
    /** 监督周期（默认 10 秒；可用 -Dterminalbane.guardIntervalMs 覆盖）。 */
    private static final long GUARD_INTERVAL_MS =
            Long.getLong("terminalbane.guardIntervalMs", 10_000L);
    /** 协同任务：名字 → 一轮的工作（**不再各起一条线程**，由同一条 wp-* 轮转执行）。 */
    private static final Map<String, Runnable> COOP_ROUND = new ConcurrentHashMap<String, Runnable>();
    private static final Map<String, Long> COOP_INTERVAL = new ConcurrentHashMap<String, Long>();
    private static final Map<String, Long> COOP_NEXT = new ConcurrentHashMap<String, Long>();
    private static final AtomicLong COOP_RUNS = new AtomicLong();

    private SentinelGuard() {
    }

    /** 注册并启动一个守护线程（同一个 name 重复注册 = 更新线程体）。 */
    public static void register(String name, Runnable body) {
        try {
            if (name == null || body == null) {
                return;
            }
            BODIES.put(name, body);
            Thread old = LIVE.get(name);
            if (old != null && old.isAlive()) {
                return; // 已活着，不重复起
            }
            spawn(name, false);
            arm();
        } catch (Throwable t) {
            SilentWatch.note("SentinelGuard.register", t);
        }
    }

    /**
     * 【修439 · 收敛线程】登记一个**协同任务**：{@code round} 只做"一轮"的事（不要写死循环！），
     * 由哨兵监督线程（同一条 wp-*）按 {@code intervalMs} 轮转调用 ⇒ **不再新增线程**。
     *
     * <p>用途：把原来"自己起一条线程 + {@code while(true){…sleep} }"的轻量轮询（TickSentry /
     * ResourceSentry / ClientSentry）改写成"一轮一次"的 {@code round}，线程数从 N 降到 0 增量。
     */
    public static void registerCoop(String name, long intervalMs, Runnable round) {
        try {
            if (name == null || round == null) {
                return;
            }
            COOP_ROUND.put(name, round);
            COOP_INTERVAL.put(name, Long.valueOf(Math.max(1000L, intervalMs)));
            COOP_NEXT.put(name, Long.valueOf(0L)); // 下一轮立刻跑一次
            arm();
        } catch (Throwable t) {
            SilentWatch.note("SentinelGuard.registerCoop", t);
        }
    }

    /** 协同任务执行次数（可视面用）。 */
    public static long coopRuns() {
        return COOP_RUNS.get();
    }

    /** 询问某注册哨兵是否存活。 */
    public static boolean alive(String name) {
        try {
            Thread t = LIVE.get(name);
            return t != null && t.isAlive();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 累计重建次数（可视面用）。 */
    public static long restarts() {
        return RESTARTS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            int live = 0;
            for (Map.Entry<String, Thread> e : LIVE.entrySet()) {
                Thread t = e.getValue();
                if (t != null && t.isAlive()) {
                    live++;
                }
            }
            return "哨兵存活=" + live + "/" + BODIES.size() + " · 重建=" + RESTARTS.get()
                    + " · 协同=" + COOP_ROUND.size() + "(" + COOP_RUNS.get() + ")";
        } catch (Throwable t) {
            return "哨兵=?";
        }
    }

    private static void spawn(String name, boolean restart) {
        try {
            final Runnable body = BODIES.get(name);
            if (body == null) {
                return;
            }
            Thread t = new Thread(body, obfName());
            t.setDaemon(true);
            LIVE.put(name, t);
            t.start();
            if (restart) {
                long n = RESTARTS.incrementAndGet();
                log("【修338-W6 哨兵之哨兵】哨兵「" + name + "」不存活 ⇒ 已重建（第 " + n + " 次）");
            }
        } catch (Throwable t) {
            SilentWatch.note("SentinelGuard.spawn", t);
        }
    }

    /** 不可识别的线程名（不写 terminalbane / tb- 之类前缀，降低被按名定位的概率）。 */
    private static String obfName() {
        try {
            int r = java.util.concurrent.ThreadLocalRandom.current().nextInt(0x10000);
            return "wp-" + Integer.toHexString(r + 0x10000).substring(1);
        } catch (Throwable t) {
            return "wp";
        }
    }

    /** 起双守护（互相监督）。 */
    private static void arm() {
        try {
            if (armed) {
                return;
            }
            armed = true;
            // 【修439】双守护互监 → **单守护**（省一条 wp-* 线程）：
            //   监督"全部注册哨兵"的这一段本来就是自足的（见 newGuard 里的 ②），
            //   双守护只在"看门狗自己被弄死"时多一层保险；代价是常态多一条线程。
            //   现在的取舍：常态只留 1 条；看门狗若被判死，由 mod 自证行 `哨兵存活=N/M` 暴露（人工/下一车兜底）。
            newGuard("guardA", null);
            log("【修439 线程收敛】哨兵监督已接线（**单守护**；每 10 秒检查注册哨兵存活，缺则重建；协同任务同线程轮转）");
        } catch (Throwable t) {
            SilentWatch.note("SentinelGuard.arm", t);
        }
    }

    /** 起一个守护线程：它盯着 {@code peer} 这个守护是否活着（死了就重启对方）。 */
    private static void newGuard(final String self, final String peer) {
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(GUARD_INTERVAL_MS);
                            CHECKS.incrementAndGet();
                            // ①互相监督：对方线程体还活着吗？（单守护模式下 peer=null ⇒ 跳过）
                            Thread p = peer == null ? null : LIVE.get(peer);
                            if (peer != null && (p == null || !p.isAlive())) {
                                if (BODIES.containsKey(peer) || LIVE.containsKey(peer)) {
                                    log("【修338-W6 哨兵之哨兵】看门狗「" + peer + "」不存活 ⇒ 正在拉回");
                                    spawn(peer, true);
                                }
                            }
                            // ②监督全部注册哨兵
                            for (Map.Entry<String, Runnable> e : BODIES.entrySet()) {
                                String name = e.getKey();
                                Thread cur = LIVE.get(name);
                                if (cur == null || !cur.isAlive()) {
                                    spawn(name, true);
                                }
                            }
                            // ③【修439】协同任务：轻量轮询在这里**同线程**轮转执行（不再各占一条线程）
                            try {
                                long now = TrustedClock.monoMillis();
                                for (Map.Entry<String, Runnable> e : COOP_ROUND.entrySet()) {
                                    String name = e.getKey();
                                    Long iv = COOP_INTERVAL.get(name);
                                    Long nx = COOP_NEXT.get(name);
                                    long interval = iv == null ? 5000L : iv.longValue();
                                    long next = nx == null ? 0L : nx.longValue();
                                    if (now < next) {
                                        continue;
                                    }
                                    COOP_NEXT.put(name, Long.valueOf(now + Math.max(1000L, interval)));
                                    try {
                                        Runnable r = e.getValue();
                                        if (r != null) {
                                            r.run();
                                            COOP_RUNS.incrementAndGet();
                                        }
                                    } catch (Throwable t3) {
                                        SilentWatch.note("SentinelGuard.coop:" + name, t3);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable t2) {
                            SilentWatch.note("SentinelGuard.loop", t2);
                        }
                    }
                }
            }, obfName());
            t.setDaemon(true);
            LIVE.put(self, t);
            BODIES.put(self, new Runnable() {
                @Override
                public void run() {
                    // 线程体本身由 newGuard 里的匿名 Runnable 承担；这里只是占位（保证 BODIES 有键）
                }
            });
            t.start();
        } catch (Throwable t) {
            SilentWatch.note("SentinelGuard.newGuard", t);
        }
    }

    private static void log(String msg) {
        try {
            org.apache.logging.log4j.LogManager.getLogger("TerminalBane").warn(msg);
        } catch (Throwable t) {
            SilentWatch.note("SentinelGuard.log", t);
        }
    }
}