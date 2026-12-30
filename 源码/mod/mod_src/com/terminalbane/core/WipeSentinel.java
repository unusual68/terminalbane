package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修461 · 取长补短之二A（mod 侧）：总清哨兵（学它的 {@code TotalSelection.killAll}）】。
 *
 * <p>对手实证（解析结论）：「外部模组」的 {@code TotalSelection.killAll} / {@code TotalSelection.killAllIn}
 * 会**一次性把实体全清**。对我们来说这等于"战场被抹平"：我们的在案目标、守卫光球、掉落物、锚点统统消失，
 * 而日志里**什么都不显示**（清空是合规操作，没人会报错）。
 *
 * <p>本类给出**可举证的判据**（不看是谁做的，只看数字变化）：
 * <ol>
 *   <li>每 3s 统计「服务端各维度实体总数」与「客户端可见实体数」；</li>
 *   <li>维护一个**缓慢衰减的高水位**（{@code hi = max(hi*0.98, count)}）⇒ 代表"正常规模"；</li>
 *   <li>若 {@code count &lt; hi*0.3} 且绝对落差 &gt;20 ⇒ 台账点名
 *       「实体总数从 A 骤降到 B（疑 killAll/总清）」+ 计数，并把高水位重置（避免连报）；</li>
 *   <li>档位 ≥3（锁死）时额外用 `GuardEvents.report` 大声告警一次。</li>
 * </ol>
 * 自证行出 {@code 总清哨兵=骤降N/服务端K}。
 */
public final class WipeSentinel {

    /** 检测到"骤降"的次数（服务端 + 客户端）。 */
    public static final AtomicLong DROPS = new AtomicLong();
    /** 最近一次服务端实体数。 */
    public static final AtomicLong LAST_SERVER = new AtomicLong();
    /** 最近一次客户端可见实体数。 */
    public static final AtomicLong LAST_CLIENT = new AtomicLong();
    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();
    /** 【修1065】因预算放弃的轮数（>0 说明实体多到计数都吃紧——检查 LoadShed 周期）。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    private static final long INTERVAL_MS = 3000L;
    /** 【修1065】单轮计数预算（毫秒）：超预算立即停手，本轮放弃检测。全维度 getAllEntities()
     *  是 O(全实体) 纯遍历，实体几十万时是稳定 TPS 税；宁可延迟一轮骤降检测，不拖 TPS。 */
    private static final long BUDGET_MS = 10L;
    private static volatile long lastMs = 0L;
    private static volatile double hiServer = 0.0D;
    private static volatile double hiClient = 0.0D;

    private WipeSentinel() {
    }

    /** 由 GuardTicker 每 tick 调用（内部 3s 节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            // 【修1078】全清哨兵分段开关：关=不再监测实体骤降/不点名反击（排障用）。
            if (!BaneConfig.wipeSentinelEnabled) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < com.terminalbane.core.LoadShed.period(INTERVAL_MS)) { // 【修468】降载 3s→15s
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            // 服务端
            int s = 0;
            try {
                if (server != null) {
                    long deadline = System.nanoTime() + BUDGET_MS * 1_000_000L;
                    boolean complete = true;
                    outer:
                    for (ServerLevel lv : server.getAllLevels()) {
                        if (lv == null) {
                            continue;
                        }
                        // 【修461b】`getEntities().getAll()` 在 1.20.1 上不存在 ⇒ 用 ServerLevel#getAllEntities()
                        for (Entity e : lv.getAllEntities()) {
                            if (e != null) {
                                s++;
                            }
                            // 【修1065】预算检查：每 4096 个实体看一次钟（nanoTime 每 tick 看也贵）
                            if ((s & 0xFFF) == 0 && System.nanoTime() > deadline) {
                                complete = false;
                                break outer;
                            }
                        }
                    }
                    if (!complete) {
                        SKIPPED.incrementAndGet();
                        return; // 本轮放弃：不用半截计数做骤降判定（会误报"骤降"）
                    }
                }
            } catch (Throwable ignored) {
            }
            // 客户端（反射；专用服不加载 client 类）
            int c = countClientEntities();
            if (s > 0) {
                LAST_SERVER.set(s);
            }
            if (c > 0) {
                LAST_CLIENT.set(c);
            }
            hiServer = check("服务端", s, hiServer);
            hiClient = check("客户端", c, hiClient);
        } catch (Throwable ignored) {
        }
    }

    private static double check(String side, int count, double hi) {
        if (count <= 0) {
            return hi;
        }
        double nextHi = Math.max(hi * 0.98D, count);
        if (hi >= 20.0D && count < hi * 0.3D && (hi - count) > 20.0D) {
            DROPS.incrementAndGet();
            String msg = "[修461 总清哨兵] " + side + "实体总数从 " + (int) hi + " 骤降到 " + count
                    + "（疑被一次性总清 killAll/ChunkReset 类手法；累计 " + DROPS.get() + " 次）";
            if (CounterLevel.level() >= CounterLevel.LOCK) {
                GuardEvents.report(msg);
            } else {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn("[TerminalBane] {}", msg);
            }
            return count; // 重置高水位，避免连续报警
        }
        return nextHi;
    }

    /** 客户端可见实体数；专用服直接 0（反射，避免 core 类符号引用 Minecraft）。 */
    private static int countClientEntities() {
        try {
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist
                    != net.minecraftforge.api.distmarker.Dist.CLIENT) {
                return 0;
            }
            // 【修784】原来三处单名反射（getInstance/level/entitiesForRendering）在 SRG 下全部失败
            //   ⇒ 客户端实体数恒 0，清场告警永远不触发。改用 ClientReflect 的双名兼容实现。
            return countIterable(ClientReflect.clientEntities());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int countIterable(Iterable<Entity> it) {
        int n = 0;
        try {
            for (Entity e : it) {
                if (e != null) {
                    n++;
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 自证行片段。 */
    public static String line() {
        return "总清哨兵=骤降" + DROPS.get() + "/服" + LAST_SERVER.get() + "/客" + LAST_CLIENT.get()
                + "/巡" + ROUNDS.get() + (SKIPPED.get() > 0 ? "/预算跳" + SKIPPED.get() : "");
    }
}