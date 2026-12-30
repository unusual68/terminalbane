package com.terminalbane.agent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1097】**运行期改写通道健康态**（retransform / redefine 是否真的在生效）。
 *
 * <p>12-03 局定因：类加载期封印有效（4 类 / 61 方法），但**运行期 retransform/redefine 全程空转**——
 * 6 个类"回封后字节相同"、{@code [修928] 返回=0}、{@code [修461] CFLH 无响应 ×4}，
 * 而日志同时还在打"已重挂/已回封"（修1095 只修了"重挂回执"，没修"回封是否真生效"这一层）。
 *
 * <p>这类空转的代价是双份的：① 假绿——以为在修，实际整局没改到一个字节；
 * ② 真伤——每次空转都是一次 STW/去优化，手机端叠加起来就是整局每 tick 透支。
 *
 * <p>本类只做一件事：把"连续空转"沉淀成一个**通道判死**状态。
 * 判死后 {@link SealVerify#reseal} 直接不再动作、不再扣额度、不再烧 CPU；
 * {@code TBAgent.quickHeal} 停止补课风暴；JvmtiProbe 降到 1 分钟一次探测——
 * **只保留恢复探测**，不做无效重试。恢复一次成功即自动复活（{@link #noteOk()}）。
 *
 * <h2>【修1103 / 修1119】判据分级 + 状态机加锁</h2>
 * <p>修1103 把"软证据（心跳没回调/抓不到字节）"和"硬证据（回封后字节确实相同）"分开计，
 * 避免"请求根本没执行"被当成"改写无效"而 4 次就判死。
 *
 * <p>修1119（本轮）修掉三处状态机缺陷：
 * <ul>
 *   <li><b>CFLH 佐证用的是历史累计</b>：旧 {@code CFLH_DEAD.get() > 0} 一旦为真就永久为真
 *       ⇒ 整局里出现过一次 CFLH 无响应之后，任何"连续 2 次硬空转"都直接判死，阈值从 8 悄悄退回 2。
 *       现在改为**当前连续**计数（{@code cflhConsec}），成功一次即清零。</li>
 *   <li><b>判死与复活无同步</b>：{@code noteNoop} 先自增再判、{@code noteOk} 只清计数，
 *       两线程交错时"8 次空转后紧接一次成功"仍会判死（成功救不回已判定的死）。
 *       现在全部状态收进 {@link #LOCK}，判死与清零在同一临界区内完成。</li>
 *   <li><b>{@code probeAllowed} 检查即写且复活不重置</b>：复活后 {@code lastProbeMs} 仍停在上一轮，
 *       新一轮的首探可能被压到 60 秒后。现在复活时清零，放行令牌在锁内发放（不再双放行）。</li>
 * </ul>
 *
 * <p>判据（保守，避免误杀）：
 * <ul>
 *   <li>硬证据连续 ≥ {@link #NOOP_LIMIT}（8）；或</li>
 *   <li>软证据连续 ≥ {@link #SOFT_ONLY_LIMIT}（16）；或</li>
 *   <li>硬证据连续 ≥ 2 且 CFLH **当前连续**无响应 ≥ 2（两条独立证据在时间上互证）。</li>
 * </ul>
 * 成功一次即清零全部连续计数（累计量只用于报告）。
 */
final class RtHealth {

    /**
     * 【修1103】硬证据连续空转达到该值 ⇒ 判死（原 4）。
     * 12-12 局定因：Heartbeat 未回调（selfMiss）这类**软证据**被当成硬空转，4 次就判死，
     * 而当时 retransform 其实只是"返回=0/回调未到"，并非"执行了但字节不变"。提高阈值 + 分级证据。
     */
    static final int NOOP_LIMIT = 8;
    /** 软证据单独判死需要更高阈值（Heartbeat 未回调 / 抓不到字节）。 */
    static final int SOFT_ONLY_LIMIT = 16;
    /** 【修1119】"硬空转 + CFLH 无响应"互证时，两条链各自的**当前连续**门槛。 */
    static final int CFLH_CORROBORATE_LIMIT = 2;
    /** 【修1103】判死后的恢复探测间隔（原 5 分钟 → 1 分钟，误判后更快自愈）。 */
    static final long DEAD_PROBE_MS = 60_000L;

    /** 【修1119】判死/复活/探测令牌的唯一临界区。低频调用，锁开销可忽略。 */
    private static final Object LOCK = new Object();

    // ---- 以下字段只在 LOCK 内读写 ----
    private static int consecNoop;
    private static int consecSoft;
    private static int cflhConsec;
    private static long lastProbeMs;

    /** 判死标志的**无锁镜像**（供 {@link #dead()} 在热路径直接读，避免抢锁）。 */
    private static volatile boolean dead;
    private static volatile long deadSinceMs;

    // ---- 累计量：只用于报告，不做判据 ----
    private static final AtomicLong NOOPS = new AtomicLong();
    private static final AtomicLong OKS = new AtomicLong();
    private static final AtomicLong CFLH_TOTAL = new AtomicLong();
    private static final AtomicLong REVIVALS = new AtomicLong();

    private static volatile String lastReason = "-";

    private RtHealth() {
    }

    /** 【兼容旧调用】一次空转，默认按软证据处理（不再轻易判死）。 */
    static void noteNoop(String what) {
        noteNoop(what, false);
    }

    /**
     * 【修1103】分级证据的空转记录。
     *
     * @param hard true=硬证据（确实执行了改写但字节没变：回封字节相同）；
     *             false=软证据（Heartbeat 未回调 / 抓不到字节 —— 可能只是回调没到/请求没执行）
     */
    static void noteNoop(String what, boolean hard) {
        long total = NOOPS.incrementAndGet();
        String reason = (what == null ? "未知" : what) + (hard ? "[硬]" : "[软]");
        lastReason = reason;

        final int c;
        final int soft;
        final int cflh;
        final boolean died;
        synchronized (LOCK) {
            consecNoop++;
            if (hard) {
                consecSoft = 0; // 硬证据出现，软证据链断（它是更强的信号）
                soft = 0;
            } else {
                soft = ++consecSoft;
            }
            c = consecNoop;
            cflh = cflhConsec;
            died = !dead && shouldDieLocked(hard, c, soft, cflh);
            if (died) {
                dead = true;
                deadSinceMs = TrustedClock.monoMillis();
            }
        }
        if (died) {
            AgentLog.warn("[修1103 通道判死] 运行期改写连续空转 " + c + " 次（软 " + soft
                    + "，CFLH 连续无响应 " + cflh + " 次，末次=" + reason
                    + "，累计 " + total + "）⇒ 判定 **JVM 运行期改写不可用**。"
                    + "类加载期封印仍有效；只保留 1 分钟一次恢复探测（原 5 分钟，误判可更快自愈）。"
                    + "运行期改写这一层交给 mod 行为层承担（终态移除/物理摘除）。");
        }
    }

    /** 判据本体（必须在 LOCK 内调用）。 */
    private static boolean shouldDieLocked(boolean hard, int c, int soft, int cflh) {
        if (hard && c >= NOOP_LIMIT) {
            return true;
        }
        if (!hard && soft >= SOFT_ONLY_LIMIT) {
            return true;
        }
        // 【修1119】用**当前连续**的 CFLH 计数，不再用历史累计（旧写法会让阈值永久退回 2）
        return hard && c >= CFLH_CORROBORATE_LIMIT && cflh >= CFLH_CORROBORATE_LIMIT;
    }

    /** 一次改写自证生效（字节变化 / 回调 +1 / 心跳恢复）。 */
    static void noteOk() {
        OKS.incrementAndGet();
        final boolean revived;
        synchronized (LOCK) {
            consecNoop = 0;
            consecSoft = 0;
            cflhConsec = 0;   // 【修1119】成功一次，CFLH 佐证链也断
            lastProbeMs = 0L; // 【修1119】复活后首探立刻可放行，不再被上一轮时间戳压住
            revived = dead;
            if (dead) {
                dead = false;
                deadSinceMs = 0L;
                REVIVALS.incrementAndGet();
            }
        }
        if (revived) {
            AgentLog.warn("[修1097 通道恢复] 运行期改写已重新自证生效（累计空转 " + NOOPS.get()
                    + "）⇒ 解除判死，回封/补课恢复常态");
        }
    }

    /** CFLH 通道无响应（【修1119】只与**当前连续**的硬空转互证，且自己也是连续计数）。 */
    static void noteCflhDead() {
        long n = CFLH_TOTAL.incrementAndGet();
        final int consec;
        final int noopConsec;
        final boolean died;
        synchronized (LOCK) {
            consec = ++cflhConsec;
            noopConsec = consecNoop;
            died = !dead && consec >= CFLH_CORROBORATE_LIMIT && noopConsec >= CFLH_CORROBORATE_LIMIT;
            if (died) {
                dead = true;
                deadSinceMs = TrustedClock.monoMillis();
            }
        }
        if (died) {
            // 【修1294】★和 native 桥交叉判定★：原生 CFLH 回调还在涨 ⇒ 被摘的是**Java 层 transformer**，
            //   不是 JVMTI 通道本身。这一行把两种完全不同的故障分开，省得下次又在"通道死了没"上猜。
            String nativeLine;
            try {
                nativeLine = NativeBridge.loaded()
                        ? ("｜native 桥仍活：回调=" + NativeBridge.hookCalls()
                        + " ⇒ 被摘的是 **Java 层 transformer**（JVMTI 通道正常）")
                        : "｜native 桥未挂（无交叉证据）";
            } catch (Throwable t) {
                nativeLine = "｜native 桥状态读取失败";
            }
            AgentLog.warn("[修1103 通道判死] CFLH 连续无响应 " + consec + " 次（累计 " + n
                    + "）+ 改写连续空转 " + noopConsec + " 次 ⇒ 判定运行期改写不可用（类加载期封印仍有效）"
                    + nativeLine);
        }
    }

    /** 是否已判死（判死后 reseal / 补课一律短路）。 */
    static boolean dead() {
        return dead;
    }

    /**
     * 判死态下的恢复探测闸：每 {@link #DEAD_PROBE_MS} 放行一次。
     * 未判死恒 true。
     */
    static boolean probeAllowed() {
        return probeAllowed(DEAD_PROBE_MS);
    }

    /**
     * 【修1101】可指定探测间隔：有漂移交接时用 60s（见 {@code SealVerify}），
     * 其余场景仍用默认 {@link #DEAD_PROBE_MS}。判死恢复探测仍是"每 gap 只放行一次"。
     *
     * <p>【修1119】放行令牌在锁内发放，两个线程同时调用只会有一个拿到 true（旧写法会双双放行，
     * 等于把一次探测变成两次 STW）。
     */
    static boolean probeAllowed(long gapMs) {
        long gap = gapMs > 0L ? gapMs : DEAD_PROBE_MS;
        synchronized (LOCK) {
            if (!dead) {
                return true;
            }
            long now = TrustedClock.monoMillis();
            if (lastProbeMs != 0L && now - lastProbeMs < gap) {
                return false;
            }
            lastProbeMs = now;
            return true;
        }
    }

    static long noops() {
        return NOOPS.get();
    }

    static long revivals() {
        return REVIVALS.get();
    }

    static String line() {
        final int c;
        final int soft;
        final int cflh;
        final boolean isDead;
        final long since;
        synchronized (LOCK) {
            c = consecNoop;
            soft = consecSoft;
            cflh = cflhConsec;
            isDead = dead;
            since = deadSinceMs;
        }
        // 【修1119】补上判死时长：排障时最想知道"死了多久"，旧版记了 deadSinceMs 却从不显示
        String deadFor = "";
        if (isDead && since > 0L) {
            long sec = Math.max(0L, (TrustedClock.monoMillis() - since) / 1000L);
            deadFor = "／已判死 " + sec + "s";
        }
        return "运行期通道=" + (isDead ? "判死" : "可用")
                + "（空转 " + NOOPS.get() + "/连续 " + c + "/软 " + soft + "/CFLH连 " + cflh
                + "｜成功 " + OKS.get() + "｜CFLH累计 " + CFLH_TOTAL.get()
                + "｜复活 " + REVIVALS.get() + deadFor + "｜末因 " + lastReason + "）";
    }
}
