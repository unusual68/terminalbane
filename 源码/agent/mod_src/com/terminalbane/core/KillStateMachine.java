package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【v56 · 修1134 · 参考通用 DeathTakeover / CallRewriteRuntime 状态机纪律】击杀收尾状态机。
 *
 * <p><b>对手原理</b>：对手不靠"一次性 setHealth(0)"收工，而是把目标纳入独立状态机
 * （{@code LogicalState(logicalHealth, deathClock, stage)}），由独立计时器推进 N tick 后统一
 * 完成 KILLED 清理。好处：诈尸/回填/延迟复活都能在状态机下一拍继续按住，而不是一次做完就撒手。
 *
 * <p><b>我方实现</b>：击杀链确认命中后 {@link #arm(Entity)} 登记目标，状态机每 tick 推进：
 * <ol>
 *   <li>ARMED → HOLDING：每 tick 复核目标仍在压制/封杀名单，回填血量或重新移除（幂等）；</li>
 *   <li>HOLDING 满 {@link BaneConfig#killStateMachineTicks} tick（或目标确认离场）⇒ FINALIZE：
 *       统一 setRemoved(DISCARDED) + StoragePurger 清容器 + KillFinish；</li>
 *   <li>FINALIZE 后 FORGET，全程 ThreadLocal 防递归。</li>
 * </ol>
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>只对非真玩家、且已被压制/封杀登记的目标生效（不误伤）；</li>
 *   <li>默认开（{@link BaneConfig#killStateMachine}），但只处理本状态机 arm 过的目标；</li>
 *   <li>由 GuardTicker.tick 驱动，单次处理有上限（防大量目标卡 tick）；</li>
 *   <li>整段 try/catch，任何异常不影响主链；计数进自证行。</li>
 * </ul>
 */
public final class KillStateMachine {

    private static final class State {
        final UUID id;
        final String cls;
        final long startTick;
        int ticks;
        int stage; // 0=ARMED 1=HOLDING 2=FINALIZE

        State(UUID id, String cls, long startTick) {
            this.id = id;
            this.cls = cls;
            this.startTick = startTick;
            this.ticks = 0;
            this.stage = 0;
        }
    }

    private static final Map<UUID, State> STATES = new ConcurrentHashMap<>();
    private static final AtomicLong ARMED = new AtomicLong();
    private static final AtomicLong FINALIZED = new AtomicLong();
    private static volatile long tickCounter = 0L;
    private static final int MAX_PER_TICK = 8;
    private static final ThreadLocal<Boolean> INSIDE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private KillStateMachine() {
    }

    /** 击杀链确认命中后登记目标。 */
    public static void arm(Entity e) {
        if (e == null || !BaneConfig.killStateMachine) {
            return;
        }
        try {
            if (BaneCore.isRealPlayer(e)) {
                return;
            }
            UUID id = Identity.canonical(e.getUUID());
            if (STATES.containsKey(id)) {
                return; // 已在本状态机
            }
            STATES.put(id, new State(id, e.getClass().getName(), tickCounter));
            ARMED.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.count("KillStateMachine#arm", t);
        }
    }

    /** 由 GuardTicker.tick(server) 调用：推进状态机。 */
    public static void tick(net.minecraft.server.MinecraftServer server) {
        if (!BaneConfig.killStateMachine || STATES.isEmpty() || INSIDE.get()) {
            return;
        }
        tickCounter++;
        INSIDE.set(Boolean.TRUE);
        try {
            int budget = MAX_PER_TICK;
            for (Map.Entry<UUID, State> en : STATES.entrySet()) {
                if (budget-- <= 0) {
                    break;
                }
                State s = en.getValue();
                try {
                    step(s, server);
                } catch (Throwable t) {
                    SilentWatch.count("KillStateMachine#step", t);
                }
                if (s.stage >= 3) {
                    STATES.remove(en.getKey());
                }
            }
        } finally {
            INSIDE.set(Boolean.FALSE);
        }
    }

    private static void step(State s, net.minecraft.server.MinecraftServer server) {
        s.ticks++;
        // 从世界找当前实体（可能已换实例：按 UUID 找）
        Entity e = current(s.id, server);
        boolean gone = e == null;
        if (s.stage == 0) {
            s.stage = 1; // ARMED → HOLDING
        }
        if (s.stage == 1) {
            if (gone) {
                s.stage = 3; // 已离场，直接收工
                return;
            }
            // 仍活着 ⇒ 每 tick 复核：继续压制 + 写血回填（幂等，靠 KillFinish/HealthFieldProbe）
            try {
                if (e instanceof net.minecraft.world.entity.LivingEntity le
                        && TrueHealth.health(le) > 0.0F) {
                    le.setHealth(0.0F);
                    HealthFieldProbe.writeHealth(le, 0.0F);
                }
                // 【修1120】只在"还没登记"时登记。这里原来**每 tick** 都调 register()，
                //   而 register 内部要做盟友判定/幽灵判定/复活型判定并重写整行状态；
                //   配合 register 旧版无条件把等级打回 2，等于每 tick 把阶梯清零一次。
                //   现在 register 自己也不会降级了，这里再省掉每 tick 的重复判定。
                if (!Suppressor.tracked(e.getUUID())) {
                    Suppressor.register(e);
                }
            } catch (Throwable ignored) {
            }
            int need = Math.max(1, Math.min(BaneConfig.killStateMachineTicks, 200));
            if (s.ticks >= need) {
                s.stage = 2; // HOLDING → FINALIZE
            }
            return;
        }
        if (s.stage == 2) {
            if (e != null) {
                try {
                    e.setRemoved(Entity.RemovalReason.DISCARDED);
                    if (e.level() instanceof ServerLevel sl) {
                        StoragePurger.purge(sl, e);
                    }
                    KillFinish.finish(e);
                    // 【20261218 · P0-2】状态机收尾后自动验收（服务端三读 + 客户端复核排程）
                    KillVerifier.check(e, "stateMachine");
                    FINALIZED.incrementAndGet();
                } catch (Throwable ignored) {
                }
            }
            s.stage = 3; // FINALIZE → FORGET
        }
    }

    /** 按 UUID 在所有已加载维度找实体；真玩家永不在状态机里，跳过。 */
    private static Entity current(UUID id, net.minecraft.server.MinecraftServer server) {
        try {
            if (server == null) {
                return null;
            }
            for (ServerLevel lv : server.getAllLevels()) {
                for (Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                    if (e != null && id.equals(Identity.canonical(e.getUUID()))) {
                        return e;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String line() {
        return "击杀状态机=在位" + STATES.size() + "/arm" + ARMED.get() + "/终" + FINALIZED.get()
                + (BaneConfig.killStateMachine ? "" : "(关)");
    }

    /** 清空状态机（换局/重载兜底）。 */
    public static void reset() {
        STATES.clear();
    }
}
