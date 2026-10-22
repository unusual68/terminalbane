package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BoundaryNames;
import com.terminalbane.core.ClassOrigin;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;
import com.terminalbane.core.StoragePurger;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【接手轮 · 2026-10-17 · 反幻想境界 · **客户端半边**】
 *
 * <p><b>要治的病（实机用户反馈）</b>："跑了一局，八云紫的**渲染和碰撞箱还在**"。
 * 那时服务端侧已经成功：`【反境界】开关关2/掐线程2/清备份1/换容器5/剔条目4`（世界表里目标被剔掉了），
 * 但玩家**看得见**的仍然是**客户端自己那份副本** —— 单人存档里客户端有一份独立的实体表，
 * 服务端再怎么换容器都不会动它。
 *
 * <p><b>做法</b>：客户端每 0.5 秒扫一遍本地可见实体，凡类名属于他们（{@link BoundaryNames#isTheirClass}）
 * 且不是玩家/我方类的，就地 `setRemoved(KILLED)` + `discard()` 除名（与 {@code TypePurge} 的客户端
 * 副本移除**同一口径**：客户端副本**不走** {@code KillService}，那条链的第一道判据就是"客户端直接返回"）。
 *
 * <p><b>三件套</b>：开关 {@code boundaryPurge}（与反境界总开关共用，关掉即整层停手）；
 * 台账 + 自证 {@link #line()}（累计除名数）；逃生闸＝总开关写 false。
 */
public final class BoundaryClient {

    private BoundaryClient() {
    }

    /** 客户端累计除名数（自证）。 */
    private static final java.util.concurrent.atomic.AtomicLong PURGED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 节流：0.5 秒一轮（他们的心跳包在原版是每 50ms，但守护线程已被我们关掉，0.5s 足够）。 */
    private static final long PERIOD_MS = 500L;
    private static long lastMs;

    /** 客户端每 tick 调用（由 {@code ClientEvents} 挂）。 */
    public static void tick() {
        try {
            // 【审查 P0-2】默认关：对手 EntityMixin 无条件 cancel setRemoved/discard ⇒ 走 API 是**空操作**，
            //   而且会让我们"计数成功"自证造假。重写为"直删客户端 lookup/section 并验证"前不要打开。
            if (!BaneConfig.boundaryPurge || !BaneConfig.boundaryClientPurge) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastMs < PERIOD_MS) {
                return;
            }
            lastMs = now;   // ★先推进节流★：即使下面抛异常也不会变成每 tick 扫
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            int n = 0;
            for (Entity e : StoragePurger.copyAll(mc.level.entitiesForRendering())) {
                if (e == null || e instanceof Player) {
                    continue;
                }
                if (ClassOrigin.isSelfClass(e.getClass())) {
                    continue;   // 自家实体（傀儡等）不在此列
                }
                if (!BoundaryNames.isTheirClass(e.getClass().getName())) {
                    continue;
                }
                try {
                    // 【审查 P2-5】客户端副本用 DISCARDED（KILLED 会触发死亡表现/统计）
                    e.setRemoved(Entity.RemovalReason.DISCARDED);
                } catch (Throwable t) {
                    SilentWatch.count("BoundaryClient", t);
                }
                try {
                    e.discard();
                } catch (Throwable t) {
                    SilentWatch.count("BoundaryClient", t);
                }
                n++;
            }
            if (n > 0) {
                PURGED.addAndGet(n);
                GuardEvents.reportThrottled("boundary-client",
                        "【反境界·客】已从客户端除名 " + n + " 个（累计 " + PURGED.get() + "）");
            }
        } catch (Throwable t) {
            SilentWatch.count("BoundaryClient", t);
        }
    }

    /** 一行自证。 */
    public static String line() {
        return "客户端已除名" + PURGED.get();
    }
}
