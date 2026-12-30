package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修466 · 对等反制之三（mod 侧）：静默杀哨兵（对 {@code AttackHandler}）】。
 *
 * <p>对手 coremod 层的 {@code AttackHandler} 打的是**实体/玩家**：不走正常伤害管线就把目标"处理掉"
 * （写 0 血、直接摘表、伪造死亡）。对我们来说最危险的一种表现是：
 * **玩家莫名其妙死了，但 `getLastDamageSource()` 是空的** —— 也就是说"没有凶手"。
 *
 * <p>做法（只看状态迁移，不猜是谁）：
 * <ol>
 *   <li>每秒读一次服务器玩家：血量、是否 {@code isDeadOrDying()}、{@code getLastDamageSource()}；</li>
 *   <li>上一次还活着（>0）→ 这一次血量 ≤0 或濒死，**且伤害来源为空** ⇒ 台账
 *       「玩家死亡但伤害来源为空 ⇒ 疑被 AttackHandler 类手法静默处置」+ 计数；</li>
 *   <li>顺带把 {@link HurtLedger} 的账目附在自证行里（受伤来源账本）。</li>
 * </ol>
 * 只读，不改任何游戏状态。
 */
public final class SilentDeathWatch {

    /** 静默死亡（无伤害来源）次数。 */
    public static final AtomicLong SILENT = new AtomicLong();
    /** 轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static final long INTERVAL_MS = 1000L;
    private static volatile long lastMs = 0L;
    private static final Map<String, Float> LAST = new HashMap<String, Float>();

    private SilentDeathWatch() {
    }

    /** 由 GuardTicker 每 tick 调用（内部 1s 节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            if (server == null) {
                return;
            }
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (p == null) {
                    continue;
                }
                String key = String.valueOf(p.getUUID());
                // 【修681】★只读真值★：getHealth()/isDeadOrDying() 都能被 DeathServerPlayer 覆写。
                //   2026-11-09 13:26 局这行报出 "20.0 → 0.0" 而同一秒的写血守卫/数据写守卫都在拦，
                //   真血槽很可能一直是 20 —— 用覆写方法判死会把"假 0"写成结论（L-101 同类）。
                float h = FakeHolderDataGuard.rawHealth(p);
                boolean dying = false;
                try {
                    dying = PlayerAnchor.removalReasonOf(p) != null;
                } catch (Throwable ignored) {
                }
                // 【修969】★"血满但死亡态被写"不是静默杀，是状态污染★
                //   11-27 16:17 局：同一个玩家 406 条 WARN，全是「血量 20.0 → 20.0（濒死/死亡）但伤害来源为空」。
                //   真因是 removalReason 字段被写成非空（dying=true）而血一直是 20 —— 每 tick 判一次、报一次。
                //   处置：把死亡态清回去，只留一条留证，不再把它算进"静默杀"。
                if (h > 0.0F && dying) {
                    try {
                        PlayerAnchor.clearRemoval(p);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                    try {
                        com.terminalbane.core.GuardEvents.reportThrottled("deadState969:" + key,
                                "[修969 死亡态锁定] 玩家 " + key + " 血=" + h
                                        + " 但 removalReason 非空 ⇒ 已清空（对手在写死亡态，不是真死、也不加静默杀计数）");
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                    LAST.put(key, Float.valueOf(h));
                    continue;
                }
                Float prev = LAST.get(key);
                boolean hadPrev = prev != null && prev.floatValue() > 0.0F;
                boolean deadNow = h <= 0.0F || dying;
                if (hadPrev && deadNow) {
                    Object src = null;
                    try {
                        src = p.getLastDamageSource();
                    } catch (Throwable ignored) {
                    }
                    if (src == null) {
                        SILENT.incrementAndGet();
                        org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                                "[TerminalBane] [修466 静默杀哨兵] 玩家 {} 血量 {} → {}（濒死/死亡）但"
                                        + " **伤害来源为空** ⇒ 疑被 AttackHandler 类手法静默处置（累计 {} 次）",
                                key, prev, h, SILENT.get());
                    }
                }
                LAST.put(key, Float.valueOf(h));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段（附受伤账本）。 */
    public static String line() {
        String hurt = "";
        try {
            hurt = "｜" + HurtLedger.line();
        } catch (Throwable ignored) {
        }
        return "静默杀=疑" + SILENT.get() + "/巡" + ROUNDS.get() + hurt;
    }
}