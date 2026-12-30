package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-V · C1】记忆与世界对账（治"打幽灵"这一族）。
 *
 * <p><b>要治的病</b>（2026-10-11 实机）：篡改型生物渲染没了、{@code /say @e} 与
 * {@code /forge entity list} 都搜不到它，**但剑还能攻击它** —— 因为它的世界记录已经消失，
 * 而**我们的各种"记忆"还抱着它的引用**（压制名单 / 封印记录 / 隔离名单…），于是清场链一遍遍
 * 重打一个不存在的目标（闪电、抹消文案、类型按住反复触发）。`KillFinish` 那条已经用
 * {@link GhostGate} 修掉了；本类把其余记忆**统一对账**。
 *
 * <p><b>做法</b>：每 3 秒把所有维度里**真实存在**的实体 UUID 收成一个集合，与我们的记忆比对；
 * 缺席的记一次"缺"，**连续两次缺席（≈6 秒）才摘除**（避免误伤"刚生成还没入册"的实体，
 * 或跨维度/待加载的实体）。摘除时同时解除隔离名单（{@link StoreSentinel#releaseUuid}）。
 *
 * <p>开关 {@code memoryReconcile}（默认开）；自证 {@code 记忆对账=摘N}；台账 tag {@code memoryReconcile}。
 */
public final class MemoryReconcile {

    /** 累计摘除数（自证）。 */
    public static final AtomicLong DROPPED = new AtomicLong();
    /** 缺席计数：UUID → 已经缺席过几轮。 */
    private static final ConcurrentHashMap<UUID, Integer> MISSING = new ConcurrentHashMap<UUID, Integer>();
    private static final long PERIOD_MS = 3000L;
    /** 连续缺席多少轮才摘（2 轮 ≈ 6 秒）。 */
    private static final int STRIKES = 2;
    private static volatile long last = 0L;
    private static volatile String lastNote = "无";

    private MemoryReconcile() {
    }

    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.memoryReconcile || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - last < PERIOD_MS) {
                return;
            }
            last = now;
            // 【perf653】先在案再扫描：Suppressor 记忆表为空时（绝大多数正常游玩），
            //   根本没有任何 UUID 需要对账 ⇒ 不必每 3 秒全量遍历所有实体建 live 集合。
            //   语义不变：没有在案记忆就没有东西可摘；MISSING 只可能装着在案 UUID，一并清掉。
            Set<UUID> tracked = Suppressor.trackedUuids();
            if (tracked.isEmpty()) {
                MISSING.clear();
                return;
            }
            Set<UUID> live = new HashSet<UUID>();
            for (ServerLevel lv : server.getAllLevels()) {
                try {
                    for (Entity e : lv.getAllEntities()) {
                        if (e != null) {
                            live.add(e.getUUID());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            int dropped = 0;
            // 【CR85r】把被摘的 UUID 前 8 位带上：上一版只报条数，台账里三条一模一样的「摘掉 1 条」
            //   根本看不出是不是同一条记录（评审就是据此判"不幂等"）。现在能对号。
            StringBuilder ids = new StringBuilder();
            for (UUID id : tracked) {
                if (live.contains(id)) {
                    MISSING.remove(id);
                    continue;
                }
                Integer c = MISSING.get(id);
                int n = (c == null ? 0 : c.intValue()) + 1;
                if (n >= STRIKES) {
                    MISSING.remove(id);
                    try {
                        Suppressor.dropUuid(id);
                    } catch (Throwable ignored) {
                    }
                    try {
                        StoreSentinel.releaseUuid(id);
                    } catch (Throwable ignored) {
                    }
                    dropped++;
                    if (ids.length() < 60) {
                        if (ids.length() > 0) {
                            ids.append(',');
                        }
                        ids.append(String.valueOf(id).substring(0, 8));
                    }
                } else {
                    MISSING.put(id, Integer.valueOf(n));
                }
            }
            if (dropped > 0) {
                DROPPED.addAndGet(dropped);
                lastNote = "摘 " + dropped + " 条（连续 " + STRIKES + " 轮缺席）";
                ActionLedger.record("memoryReconcile",
                        "记忆对账：摘掉 " + dropped + " 条已不在世界实体清单的记录（id=" + ids
                                + "）+ 解除隔离名单");
                GuardEvents.reportThrottled("memReconcile",
                        "[修626-V C1 记忆对账] 我们的记忆里有 " + dropped + " 条目标的实体已经不在世界清单里"
                                + "（id=" + ids + "；命令搜不到）⇒ 已摘除 + 解除隔离名单（停止对幽灵输出）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（core 侧反射读取）。 */
    public static String line() {
        return "记忆对账=摘" + DROPPED.get() + "（最近：" + lastNote + "）";
    }
}
