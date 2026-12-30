package com.terminalbane.core;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.entity.Entity;

/**
 * 【新增 · 2026-12-13】**自伤测试放行通道**。
 *
 * <p>本作对真玩家有一整套免死闸（{@link PlayerLifecycleCoordinator#shouldBlockDeath} /
 * {@link PlayerLifecycleCoordinator#allowDeathProgress}），持剑或金身档时死亡会被否决。
 * “背包死亡物品”是明确的**自伤/测试**入口：在开始自伤前调用 {@link #enter(Player)}，
 * 让本域的死亡裁决放行；结束后 {@link #leave(Player)} 立刻收回。
 *
 * <p>判据只认 UUID + 单调时钟窗口，不认名字/类伪装；窗口过期自动失效，避免残留放行。
 */
public final class SelfKillPass {

    private static final ConcurrentHashMap<UUID, Long> ACTIVE = new ConcurrentHashMap<>();
    /** 【2026-12-13】持久会话：记录最后一次 inventoryTick 续期时刻；2 秒没续期自动失效。 */
    private static final ConcurrentHashMap<UUID, Long> SESSION = new ConcurrentHashMap<>();
    /** 【2026-12-16】会话/窗口绑定的实体实例（弱引用）：防止 UUID 被其它实体复制/冒用后继承自伤放行。 */
    private static final ConcurrentHashMap<UUID, java.lang.ref.WeakReference<Entity>> BOUND = new ConcurrentHashMap<>();
    /** 放行窗口（毫秒）；自伤一轮远短于此，留余量给异步死亡裁决。 */
    private static final long WINDOW_MS = 2000L;
    /**
     * 【2026-12-15】持久会话的过期时间：与 {@link #enterSession} 心跳配套。
     * 旧实现复用 WINDOW_MS(2s)：死亡界面停留 >2s、慢 tick(200–300ms) 或 period>2s 时
     * 会话会先过期，重生/写血闸重新接管。心跳现在由物品每 tick 续期（即使玩家已濒死），
     * 这里单独给 5 秒余量；物品离开背包 ⇒ 心跳停 ⇒ 5 秒内自动失效。
     */
    private static final long SESSION_TTL_MS = 5000L;

    private SelfKillPass() {
    }

    public static void enter(Entity player) {
        try {
            if (player == null) {
                return;
            }
            ACTIVE.put(player.getUUID(), Long.valueOf(TrustedClock.monoMillis() + WINDOW_MS));
            BOUND.put(player.getUUID(), new java.lang.ref.WeakReference<Entity>(player));
            sweep();
        } catch (Throwable t) {
            SilentWatch.note("SelfKillPass.enter", t);
        }
    }

    public static void leave(Entity player) {
        try {
            if (player != null) {
                ACTIVE.remove(player.getUUID());
                if (!SESSION.containsKey(player.getUUID())) {
                    BOUND.remove(player.getUUID());
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SelfKillPass.leave", t);
        }
    }

    /** 开启/续期持久会话（物品在背包期间每 tick 调一次）。 */
    public static void enterSession(Entity player) {
        try {
            if (player != null) {
                // 每 tick 心跳（含濒死/死亡界面期间，由 DeathTickSweep 在早退之前调用）：
                // 物品不在背包 / 玩家退出 / 换世界导致 tick 停了 ⇒ SESSION_TTL_MS 后自动失效，
                // 不再出现"重进存档后人能动但写血仍被永久拒绝"的残留状态。
                SESSION.put(player.getUUID(), Long.valueOf(TrustedClock.monoMillis()));
                BOUND.put(player.getUUID(), new java.lang.ref.WeakReference<Entity>(player));
            }
        } catch (Throwable t) {
            SilentWatch.note("SelfKillPass.enterSession", t);
        }
    }

    /** 关闭持久会话（右键关物品时调）。 */
    public static void leaveSession(Entity player) {
        try {
            if (player != null) {
                SESSION.remove(player.getUUID());
                ACTIVE.remove(player.getUUID());
                BOUND.remove(player.getUUID());
            }
        } catch (Throwable t) {
            SilentWatch.note("SelfKillPass.leaveSession", t);
        }
    }

    /** 当前是否处于自伤放行窗口或持久会话。 */
    public static boolean active(Entity player) {
        try {
            if (player == null) {
                return false;
            }
            // 【2026-12-16】实例绑定校验：同 UUID 的其它实体（复制 UUID/换实例）不继承放行。
            java.lang.ref.WeakReference<Entity> boundRef = BOUND.get(player.getUUID());
            if (boundRef != null) {
                Entity bound = boundRef.get();
                if (bound == null) {
                    BOUND.remove(player.getUUID());
                    SESSION.remove(player.getUUID());
                    ACTIVE.remove(player.getUUID());
                    return false;
                }
                if (bound != player) {
                    return false;
                }
            }
            Long seen = SESSION.get(player.getUUID());
            if (seen != null) {
                if (TrustedClock.monoMillis() - seen.longValue() <= SESSION_TTL_MS) {
                    return true;
                }
                SESSION.remove(player.getUUID());
                if (!ACTIVE.containsKey(player.getUUID())) {
                    BOUND.remove(player.getUUID());
                }
            }
            Long until = ACTIVE.get(player.getUUID());
            if (until == null) {
                return false;
            }
            if (TrustedClock.monoMillis() >= until.longValue()) {
                ACTIVE.remove(player.getUUID());
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void sweep() {
        try {
            long now = TrustedClock.monoMillis();
            Iterator<Map.Entry<UUID, Long>> it = ACTIVE.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, Long> e = it.next();
                if (e.getValue() == null || now >= e.getValue().longValue()) {
                    it.remove();
                }
            }
            if (ACTIVE.size() > 64) {
                ACTIVE.clear();
            }
            BOUND.entrySet().removeIf(e -> {
                java.lang.ref.WeakReference<Entity> r = e.getValue();
                return r == null || r.get() == null;
            });
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 服务端停止/世界卸载时全清，避免跨存档残留。 */
    public static void clearAll() {
        try {
            ACTIVE.clear();
            SESSION.clear();
            BOUND.clear();
        } catch (Throwable t) {
            SilentWatch.note("SelfKillPass.clearAll", t);
        }
    }

    /** 是否有任何自伤窗口开着（给事件总线热路径做零成本早退；过期条目在这里顺手剪掉）。 */
    public static boolean anyActive() {
        try {
            long now = TrustedClock.monoMillis();
            if (!ACTIVE.isEmpty()) {
                Iterator<Map.Entry<UUID, Long>> it = ACTIVE.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<UUID, Long> e = it.next();
                    if (e.getValue() == null || now >= e.getValue().longValue()) {
                        it.remove();
                    }
                }
                if (!ACTIVE.isEmpty()) {
                    return true;
                }
            }
            if (!SESSION.isEmpty()) {
                Iterator<Map.Entry<UUID, Long>> it = SESSION.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<UUID, Long> e = it.next();
                    if (e.getValue() == null || now - e.getValue().longValue() > SESSION_TTL_MS) {
                        it.remove();
                        if (!ACTIVE.containsKey(e.getKey())) {
                            BOUND.remove(e.getKey());
                        }
                    }
                }
                return !SESSION.isEmpty();
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("SelfKillPass.anyActive", t);
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "自伤放行=窗口" + ACTIVE.size() + "/会话" + SESSION.size();
    }
}
