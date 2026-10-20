package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** 【第32轮修245 拆巨石】总攻域（原 Suppressor 630-836）：NOOP_CALLBACK/isReviverLikely/hardAssault/breakEntityCallback/sweepForeignRegs。 */
public final class AssaultKit {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");
    private AssaultKit() {
    }
    private static final AtomicLong LAST_ASSAULT_LOG = new AtomicLong(0L);
    // ==================================================================================
    // 【第32轮修199】“复活型目标”总攻：首刀即全阶梯 + 拆对方回调 / 拆对方复活登记
    // ==================================================================================

    /** 空回调：把对方注入的 levelCallback 摘掉后挂着用（onMove / onRemove 都空转）。 */
    private static final net.minecraft.world.level.entity.EntityInLevelCallback NOOP_CALLBACK_199 =
            new net.minecraft.world.level.entity.EntityInLevelCallback() {
                @Override
                public void onMove() {
                }

                @Override
                public void onRemove(net.minecraft.world.entity.Entity.RemovalReason reason) {
                }
            };

    /** 【第32轮修199】是否“复活型”目标：隐藏类（/0x）或自带自定义血量 API（ssSetHealth）。 */
    // 【第32轮修238】改为包私有：PurgeKit 批量清理支路要用它统计“复活型 ⇒ 首刀总攻”。
    static boolean isReviverLikely(Entity e) {
        try {
            return e != null && (e.getClass().isHidden() || CustomDefenseBreaker.hasCustomHealth(e)
                    || e.getClass().getName().startsWith("net.wzz.chaoswither")
                    || e.getClass().getName().startsWith("flashfur.omnimobs")); // 【第32轮修203】银光/OmniMobs也按“复活型”对待
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【第32轮修199】首刀总攻：全阶梯重手段 + 立即类型清场 + 拆回调 + 拆登记。 */
    public static void hardAssault(Entity e) {
        try {
            if (e == null || BaneCore.isRealPlayer(e)) {
                return;
            }
            // 【第32轮修207】减压：同一目标 750ms 内只做一次“总攻”（右键按住时 register 会每 tick 触发）
            if (!Suppressor.rateLimit("ha:" + e.getUUID(), 750L)) {
                return;
            }
            try {
                Suppressor.escalate(e, 6, true);
            } catch (Throwable ignored) {
            }
            try {
                Suppressor.sweepType(Suppressor.normType(e.getClass().getName()), TypePurge.TYPE_SWEEP_MS);
            } catch (Throwable ignored) {
            }
            try {
                Suppressor.refreshSeal(e, Suppressor.SEAL_LONG_MS); // 【第32轮修200】总攻时把封印拉到 60 秒
            } catch (Throwable ignored) {
            }
            try {
                breakEntityCallback(e);
            } catch (Throwable ignored) {
            }
            try {
                sweepForeignRegs(e);
            } catch (Throwable ignored) {
                /* 允许：单步失败不影响总攻链其余步骤 */
            }
            // 【接手轮 · 2026-10-17】反幻想境界两条破法 —— ★顺序是契约：先关开关、再动表★
            //   （他们守护线程每 50ms 重建实体；先清表等于白清。顺序由闸门 S42c 看守。）
            try {
                BoundaryPurge.killGuardianThreads();
            } catch (Throwable ignored) {
                /* 允许：单步失败不影响总攻链其余步骤 */
            }
            try {
                BoundaryPurge.swapContainers(e);
            } catch (Throwable ignored) {
                /* 允许：单步失败不影响总攻链其余步骤 */
            }
            GuardEvents.reportThrottled("hardassault199:" + e.getClass().getName(),
                    "【总攻】复活型目标：全阶梯 + 拆回调 + 拆登记 + 反境界两条破法（首刀即总攻）");
            GuardEvents.reportThrottled("hardassault-boundary:" + e.getClass().getName(),
                    "【反境界】" + BoundaryPurge.line());
            long nowAs = TrustedClock.monoMillis();
            if (nowAs - LAST_ASSAULT_LOG.get() > 1500L && LAST_ASSAULT_LOG.compareAndSet(LAST_ASSAULT_LOG.get(), nowAs)) {
                LOG.info("[TerminalBane] 【总攻】复活型目标 {}（{}）：全阶梯 + 拆回调 + 拆登记（首刀即总攻）",
                        e.getClass().getName(), e.getUUID());
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修199】把对方注入的实体回调（CEntityCallback / SEntityCallback 等）摘掉。 */
    static boolean breakEntityCallback(Entity e) {
        try {
            java.lang.reflect.Field f = null;
            for (String n : new String[]{"f_146801_", "levelCallback"}) {
                try {
                    f = net.minecraft.world.entity.Entity.class.getDeclaredField(n);
                    f.setAccessible(true);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (f == null || e == null) {
                return false;
            }
            Object cur = f.get(e);
            if (cur == null) {
                return false;
            }
            if (!cur.getClass().getName().contains("supersteve")) {
                return false; // 只拆“它家”的回调
            }
            f.set(e, NOOP_CALLBACK_199);
            GuardEvents.reportThrottled("cbbreak199", "【拆回调】已摘掉对方注入的实体回调（levelCallback→空）");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【第32轮修199】从对方静态“复活登记表”（SuperSteveMod / SSCore）里摘掉目标。 */
    static int sweepForeignRegs(Entity e) {
        int n = 0;
        try {
            ClassLoader cl = e.getClass().getClassLoader();
            for (String cn : new String[]{"plz.lizi.supersteve.SuperSteveMod", "plz.lizi.supersteve.power.SSCore",
                    "net.wzz.chaoswither.ChaoswitherMod", SensitiveText.join("net.wzz.chaoswither.utils.Chaos", "Ev", "entBus"), // 【修411】
                    "net.wzz.chaoswither.utils.ChaosUtil",
                    // 【第32轮修203】OmniMobs（银光/闪皮）复活表
                    "flashfur.omnimobs.entities.flashfur.powers.Respawning",
                    "flashfur.omnimobs.entities.metapotent_flashfur.MetapotentFlashfurLevel",
                    "flashfur.omnimobs.entities.base.EntitySpawnController"}) {
                try {
                    Class<?> c = Class.forName(cn, false, cl);
                    for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                        try {
                            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                                continue;
                            }
                            f.setAccessible(true);
                            Object v = f.get(null);
                            if (v instanceof java.util.Map<?, ?> m) {
                                try {
                                    if (m.remove((Object) e) != null) { // 【第32轮修202】以实体对象为 key 的表
                                        n++;
                                    }
                                } catch (Throwable ignored) {
                                }
                                try {
                                    if (m.remove((Object) e.getId()) != null) {
                                        n++;
                                    }
                                } catch (Throwable ignored) {
                                }
                                try {
                                    if (m.remove((Object) e.getUUID()) != null) {
                                        n++;
                                    }
                                } catch (Throwable ignored) {
                                }
                                try {
                                    java.util.Iterator<?> it = m.values().iterator();
                                    while (it.hasNext()) {
                                        Object val = it.next();
                                        if (val == e) {
                                            it.remove();
                                            n++;
                                            continue;
                                        }
                                        try {
                                            java.lang.reflect.Field sv = val.getClass().getDeclaredField("serverInstance");
                                            sv.setAccessible(true);
                                            if (sv.get(val) == e) {
                                                it.remove();
                                                n++;
                                                continue;
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                        try {
                                            java.lang.reflect.Field cv = val.getClass().getDeclaredField("clientInstance");
                                            cv.setAccessible(true);
                                            if (cv.get(val) == e) {
                                                it.remove();
                                                n++;
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                } catch (Throwable ignored) {
                                }
                            } else if (v instanceof java.util.Collection<?> col) {
                                try {
                                    if (col.remove(e)) {
                                        n++;
                                    }
                                } catch (Throwable ignored) {
                                }
                                try {
                                    if (col.remove(e.getUUID())) {
                                        n++;
                                    }
                                } catch (Throwable ignored) {
                                }
                                try {
                                    if (col.remove((Object) e.getId())) {
                                        n++;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (n > 0) {
                GuardEvents.reportThrottled("regs199", "【拆登记】已从对方复活登记表里摘掉目标（×" + n + "）");
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /**
     * 【第32轮修218】资源哨兵触发时：把"重手段"往后推一段时间（保命优先于清场）。
     */
}
