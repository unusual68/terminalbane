package com.terminalbane.core;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修453 · 客户端半边统一入口】。
 *
 * <p><b>为什么单开一类</b>：体检发现几条链**只有服务端**——服务端清掉了，客户端那份还画着/还占着判定箱：
 * <ul>
 *   <li>{@link OrbSweep}（经验球自动清）只 `for (ServerLevel …)` ⇒ 球在客户端还在画（正是用户早先报的“球的渲染与碰撞箱还在”）；</li>
 *   <li>{@link NanFix}（NaN 朝向修正）只扫服务端；</li>
 *   <li>{@link TypePurge} 的类型清场客户端半边（修452）我把调用放在了**服务端 tick** 里 —— 那是**跨线程碰客户端对象**，属于隐患。</li>
 * </ul>
 *
 * <p><b>做法</b>：本类只在**客户端 tick 线程**执行（挂在 {@code EntityPurge.onClientTick}），按同一批判据做客户端半边：
 * ① 类型清场（复用 {@link TypePurge#sweepTypesClient}）② NaN 朝向归零 ③ 经验球按掉（同一开关 {@code clearOrbs}）。
 * 每 500ms 一轮，全部 try/catch，计数器进自证行。
 */
public final class ClientHalf {

    /** 客户端按掉的实体数（按原因分列）。 */
    public static final AtomicLong TYPE_HALF = new AtomicLong();
    public static final AtomicLong NAN_HALF = new AtomicLong();
    public static final AtomicLong ORB_HALF = new AtomicLong();
    public static final AtomicLong ROUNDS = new AtomicLong();

    private static volatile long lastMs = 0L;
    private static final long INTERVAL_MS = 500L;

    private ClientHalf() {
    }

    /** 由客户端 tick 调用（客户端线程）。 */
    public static void tickClient() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            ROUNDS.incrementAndGet();
            Minecraft mc = null;
            try {
                mc = Minecraft.getInstance();
            } catch (Throwable ignored) {
            }
            if (mc == null) {
                return;
            }
            ClientLevel cl = null;
            try {
                cl = mc.level;
            } catch (Throwable ignored) {
            }
            if (cl == null) {
                return;
            }
            // ① 类型清场（客户端半边）—— 放在客户端线程里调，避免跨线程碰客户端对象
            try {
                TypePurge.sweepTypesClient(now);
            } catch (Throwable ignored) {
            }
            // ①b 【修454】客户端实体表守护：ClientLevel 的实体管理器引用被换 ⇒ 写回
            try {
                EntityListGuard.tickClient();
            } catch (Throwable ignored) {
            }
            int nans = 0;
            int orbs = 0;
            for (Entity e : StoragePurger.copyAll(cl.entitiesForRendering())) {
                if (e == null || e instanceof Player) {
                    continue;
                }
                // ② NaN 朝向：客户端那份没人修 ⇒ 渲染/判定会发疯
                try {
                    if (!Float.isFinite(e.getYRot()) || !Float.isFinite(e.getXRot())) {
                        e.setYRot(0.0F);
                        e.setXRot(0.0F);
                        nans++;
                        NAN_HALF.incrementAndGet();
                    }
                } catch (Throwable ignored) {
                }
                // ③ 经验球：服务端已清（clearOrbs）⇒ 客户端也按掉，否则“球还在画、还有碰撞箱”
                try {
                    if (BaneConfig.clearOrbs && e instanceof net.minecraft.world.entity.ExperienceOrb) {
                        e.discard();
                        orbs++;
                        ORB_HALF.incrementAndGet();
                    }
                } catch (Throwable ignored) {
                }
            }
            if (nans > 0 || orbs > 0) {
                GuardEvents.reportThrottled("clienthalf453",
                        "[修453 客户端半边] NaN 朝向修正 " + nans + " 个 · 经验球按掉 " + orbs
                                + " 个（服务端清了客户端还留着的那种）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "客户端半边=NaN" + NAN_HALF.get() + "/球" + ORB_HALF.get() + "/轮" + ROUNDS.get()
                + "｜" + EntityListGuard.clientLine();
    }
}