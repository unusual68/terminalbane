package com.terminalbane.core;

import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261227 · C-E】处决/清理后移除包的<b>节拍重播</b>（运行时）。
 *
 * <p>动机：{@link RemovalPacket} 只即时广播一次移除包；若被吞包、玩家重连或客户端晚到，
 * 客户端会留下“服务端已没有、还画着”的幽灵实体。本类在发送成功后把目标（主实体 id +
 * 多部位 id）交给纯调度表 {@link RemovalReplayTable}，在服务端 tick 的
 * {@code 1,2,3,5,8,13,21,34,55} 节拍重播移除包（128 个 id 一片）。</p>
 *
 * <p>边界与纪律：</p>
 * <ul>
 *   <li>{@link #schedule(Entity)} 仅在服务端、配置开启、非真玩家时登记；客户端/拿不到服务端跳过并计数；</li>
 *   <li>{@link #tick(MinecraftServer)} 只在服务端线程执行；服务端实例变化、停服/未运行、tick 回退时清空队列；</li>
 *   <li>每次到期先让调度表回调 {@link #stillTracked(UUID)}：只有仍在
 *       {@link KillStateTable#isErased(UUID)} 或 {@link GhostRegistry#isRememberedGhost(UUID)} 的目标才重播，
 *       否则丢弃该目标（不重播）；</li>
 *   <li>发包走 {@code server.getPlayerList().broadcastAll(new ClientboundRemoveEntitiesPacket(chunk))}，
 *       每 tick 受 {@link BaneConfig#removalReplayPacketsPerTick} 预算约束，装不下留到下 tick；</li>
 *   <li>失败一律 fail-safe（不发/保留到下一 tick），计数 + {@link SilentWatch} 留痕 +
 *       {@link GuardEvents#reportThrottled(String, String)} 限流日志；不点名任何第三方。</li>
 * </ul>
 */
public final class RemovalReplay {

    private static final Object SERVER_LOCK = new Object();
    /** 上一次 tick/登记的服务器实例；用于识别新世界/停服重来。 */
    private static volatile MinecraftServer lastServer;

    /** 成功登记（含同 UUID 合并）的次数。 */
    public static final AtomicLong SCHEDULED = new AtomicLong();
    /** 配置关闭而跳过的登记次数。 */
    public static final AtomicLong SKIPPED_DISABLED = new AtomicLong();
    /** 客户端侧/实体层为空而跳过的登记次数。 */
    public static final AtomicLong SKIPPED_CLIENT = new AtomicLong();
    /** 拿不到服务端（或服务端未运行）而跳过的次数。 */
    public static final AtomicLong SKIPPED_NO_SERVER = new AtomicLong();
    /** 真玩家目标而跳过的登记次数。 */
    public static final AtomicLong SKIPPED_PLAYER = new AtomicLong();
    /** 参数非法（id/uuid 取不到）或调度表拒收的次数。 */
    public static final AtomicLong SKIPPED_INVALID = new AtomicLong();
    /** tick 不在服务端线程而跳过的次数。 */
    public static final AtomicLong SKIPPED_OFF_THREAD = new AtomicLong();
    /** 到期目标已不在 ERASED/幽灵名单而被丢弃（不重播）的次数。 */
    public static final AtomicLong SKIPPED_STATE = new AtomicLong();
    /** 读取多部位 id 失败、仅保留主 id 的次数。 */
    public static final AtomicLong PARTS_FAILS = new AtomicLong();
    /** 重播实际广播出去的移除包数（每个包最多 128 个 id）。 */
    public static final AtomicLong REPLAY_PACKETS = new AtomicLong();
    /** 重播成功的“目标·节拍”次数（一个目标一个节拍可能包含多个包）。 */
    public static final AtomicLong SENT = new AtomicLong();
    /** 重播路径异常/发包失败次数。 */
    public static final AtomicLong FAILED = new AtomicLong();
    /** 服务端实例/世界切换触发的清空次数。 */
    public static final AtomicLong SERVER_CLEARS = new AtomicLong();
    /** 停服/未运行触发的清空次数。 */
    public static final AtomicLong STOP_CLEARS = new AtomicLong();
    /** 服务端 tick 回退触发的清空次数。 */
    public static final AtomicLong ROLLBACK_CLEARS = new AtomicLong();
    /** 配置关闭时清掉遗留队列的次数。 */
    public static final AtomicLong DISABLED_CLEARS = new AtomicLong();

    private RemovalReplay() {
    }

    /**
     * 登记一个刚广播过移除包的目标。
     *
     * <p>收集 {@code e.getId()} 与 {@code e.getParts()} 各部位 id（去重）后交给
     * {@link RemovalReplayTable#schedule(UUID, int[], long, int)}。调用方必须已经真正发出移除包；
     * 本方法自身不要求“一定登记成功”，失败只计数不影响主链。</p>
     *
     * @return 是否登记成功（合并到已有目标也算成功）
     */
    public static boolean schedule(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            if (!BaneConfig.removalReplay) {
                SKIPPED_DISABLED.incrementAndGet();
                return false;
            }
            Level level;
            try {
                level = e.level();
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.schedule.level", t);
                SKIPPED_CLIENT.incrementAndGet();
                return false;
            }
            if (level == null) {
                SKIPPED_CLIENT.incrementAndGet();
                return false;
            }
            boolean client;
            try {
                client = level.isClientSide();
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.schedule.client", t);
                SKIPPED_CLIENT.incrementAndGet();
                return false;
            }
            if (client) {
                SKIPPED_CLIENT.incrementAndGet();
                return false;
            }
            MinecraftServer server = null;
            try {
                server = level.getServer();
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.schedule.server", t);
            }
            if (server == null) {
                SKIPPED_NO_SERVER.incrementAndGet();
                return false;
            }
            boolean stopped;
            try {
                stopped = !server.isRunning() || server.isStopped();
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.schedule.running", t);
                SKIPPED_NO_SERVER.incrementAndGet();
                return false;
            }
            if (stopped) {
                SKIPPED_NO_SERVER.incrementAndGet();
                return false;
            }
            boolean realPlayer;
            try {
                realPlayer = BaneCore.isRealPlayer(e);
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.schedule.player", t);
                realPlayer = true; // fail-safe：判不出来就按真人跳过，绝不给真人重播移除包
            }
            if (realPlayer) {
                SKIPPED_PLAYER.incrementAndGet();
                return false;
            }
            UUID uuid;
            int mainId;
            try {
                uuid = e.getUUID();
                mainId = e.getId();
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.schedule.identity", t);
                SKIPPED_INVALID.incrementAndGet();
                return false;
            }
            if (uuid == null) {
                SKIPPED_INVALID.incrementAndGet();
                return false;
            }
            LinkedHashSet<Integer> set = new LinkedHashSet<Integer>();
            set.add(Integer.valueOf(mainId));
            try {
                // 【20261227 热修】Forge 的 Entity.getParts() 对普通实体返回 null（仅多部位实体返回数组）；
                //   旧写法直接 for-each 会每发一次移除包就 NPE（实机 55 分钟 1k+ 次，刷 SilentWatch 热点与日志）。
                Object rawParts = e.getParts();
                if (rawParts instanceof Entity[] parts) {
                    for (Entity part : parts) {
                        if (part != null && part != e) {
                            set.add(Integer.valueOf(part.getId()));
                        }
                    }
                } else if (rawParts instanceof Iterable<?> parts) {
                    for (Object po : parts) {
                        if (po instanceof Entity part && part != e) {
                            set.add(Integer.valueOf(part.getId()));
                        }
                    }
                }
            } catch (Throwable t) {
                long n = PARTS_FAILS.incrementAndGet();
                SilentWatch.note("RemovalReplay.schedule.parts", t);
                GuardEvents.reportThrottled("replayParts",
                        "[C-E 移除重播] 读取多部位 id 失败，本次仅重播主实体 id（累计=" + n + "）");
            }
            int[] ids = new int[set.size()];
            int i = 0;
            for (Integer v : set) {
                ids[i++] = v.intValue();
            }
            syncServer(server);
            long tick;
            try {
                tick = (long) server.getTickCount();
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.schedule.tick", t);
                tick = RemovalReplayTable.lastTick();
                if (tick == RemovalReplayTable.NO_TICK) {
                    SKIPPED_INVALID.incrementAndGet();
                    return false;
                }
            }
            if (RemovalReplayTable.observeTick(tick)) {
                // tick 回退在 tick() 之前就被登记调用撞见：同样计数+留痕（旧队列已在 observeTick 清空）
                long n = ROLLBACK_CLEARS.incrementAndGet();
                GuardEvents.reportThrottled("replayRollback",
                        "[C-E 移除重播] 服务端 tick 回退（新世界/重载），清空重播队列（累计=" + n + "，tick=" + tick + "）");
            }
            int maxTargets = BaneConfig.removalReplayMaxTargets;
            long evBefore = RemovalReplayTable.evictedTotal();
            RemovalReplayTable.Target target = RemovalReplayTable.schedule(uuid, ids, tick, maxTargets);
            if (target == null) {
                SKIPPED_INVALID.incrementAndGet();
                return false;
            }
            SCHEDULED.incrementAndGet();
            long evAfter = RemovalReplayTable.evictedTotal();
            if (evAfter > evBefore) {
                GuardEvents.reportThrottled("replayEvict",
                        "[C-E 移除重播] 队列已满（上限=" + maxTargets + "），淘汰登记最早的目标（累计淘汰=" + evAfter + "）");
            }
            return true;
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("RemovalReplay.schedule", t);
            return false;
        }
    }

    /**
     * 每服务端 tick 入口（由守护 tick 链调用）。
     *
     * @param server 当前服务端；null/非服务端线程时安全跳过
     */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null) {
                SKIPPED_NO_SERVER.incrementAndGet();
                return;
            }
            if (!BaneConfig.removalReplay) {
                clearDisabled();
                return;
            }
            boolean sameThread;
            try {
                sameThread = server.isSameThread();
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.tick.thread", t);
                sameThread = false;
            }
            if (!sameThread) {
                SKIPPED_OFF_THREAD.incrementAndGet();
                return;
            }
            boolean stopped;
            try {
                stopped = server.isStopped() || !server.isRunning();
            } catch (Throwable t) {
                SilentWatch.note("RemovalReplay.tick.running", t);
                stopped = true;
            }
            if (stopped) {
                clearForStop(server);
                return;
            }
            syncServer(server);
            long tick = (long) server.getTickCount();
            if (RemovalReplayTable.observeTick(tick)) {
                long n = ROLLBACK_CLEARS.incrementAndGet();
                GuardEvents.reportThrottled("replayRollback",
                        "[C-E 移除重播] 服务端 tick 回退（新世界/重载），清空重播队列（累计=" + n + "，tick=" + tick + "）");
            }
            int budget = BaneConfig.removalReplayPacketsPerTick <= 0 ? 1 : BaneConfig.removalReplayPacketsPerTick;
            long skipBefore = RemovalReplayTable.stateSkips();
            List<RemovalReplayTable.Target> batch = RemovalReplayTable.due(tick, budget, RemovalReplay::stillTracked);
            long skipped = RemovalReplayTable.stateSkips() - skipBefore;
            if (skipped > 0L) {
                long total = SKIPPED_STATE.addAndGet(skipped);
                GuardEvents.reportThrottled("replayState",
                        "[C-E 移除重播] 到期目标已不在 ERASED/幽灵名单，丢弃不重播（本次=" + skipped + "，累计=" + total + "）");
            }
            if (batch == null || batch.isEmpty()) {
                return;
            }
            int used = 0;
            for (RemovalReplayTable.Target target : batch) {
                if (target == null) {
                    continue;
                }
                UUID uuid = target.uuid();
                int[] ids = target.ids();
                int[][] chunks = RemovalReplayTable.chunk(ids, RemovalReplayTable.CHUNK_SIZE);
                if (chunks.length == 0) {
                    RemovalReplayTable.targetFinished(uuid);
                    continue;
                }
                if (used > 0 && used + chunks.length > budget) {
                    // 预算不足：本目标及后续目标保留原进度，留到下 tick（due 已按预算预选，这里再守一道）
                    break;
                }
                boolean ok = true;
                for (int[] chunk : chunks) {
                    if (chunk == null || chunk.length == 0) {
                        continue;
                    }
                    try {
                        server.getPlayerList().broadcastAll(new ClientboundRemoveEntitiesPacket(chunk));
                        REPLAY_PACKETS.incrementAndGet();
                        used++;
                    } catch (Throwable t) {
                        long n = FAILED.incrementAndGet();
                        SilentWatch.note("RemovalReplay.send", t);
                        GuardEvents.reportThrottled("replaySend",
                                "[C-E 移除重播] 移除包广播失败，本波保留到下一 tick 重试（累计失败=" + n + "）");
                        ok = false;
                        break;
                    }
                }
                if (!ok) {
                    break;
                }
                SENT.incrementAndGet();
                RemovalReplayTable.markDelayDone(uuid);
            }
        } catch (Throwable t) {
            long n = FAILED.incrementAndGet();
            SilentWatch.note("RemovalReplay.tick", t);
            GuardEvents.reportThrottled("replayTick",
                    "[C-E 移除重播] tick 异常（累计失败=" + n + "）");
        }
    }

    /**
     * 目标是否仍处于可重播状态：ERASED 状态表命中或幽灵名单命中。
     * 判定异常按“不在”处理（fail-safe：宁可不发，也不给未确认目标发移除包）。
     */
    private static boolean stillTracked(UUID uuid) {
        try {
            if (uuid == null) {
                return false;
            }
            return KillStateTable.isErased(uuid) || GhostRegistry.isRememberedGhost(uuid);
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplay.stillTracked", t);
            return false;
        }
    }

    /** 服务端实例变化（换世界/重开服）时清空队列；首次登记不记清空。 */
    private static void syncServer(MinecraftServer server) {
        if (server == null || server == lastServer) {
            return;
        }
        try {
            synchronized (SERVER_LOCK) {
                if (server == lastServer) {
                    return;
                }
                boolean hadPrev = lastServer != null;
                int had = RemovalReplayTable.size();
                RemovalReplayTable.clear();
                lastServer = server;
                if (hadPrev || had > 0) {
                    long n = SERVER_CLEARS.incrementAndGet();
                    GuardEvents.reportThrottled("replayReset",
                            "[C-E 移除重播] 服务端实例/世界切换，清空重播队列（丢弃 " + had + " 个目标，累计=" + n + "）");
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplay.syncServer", t);
        }
    }

    /** 停服/未运行时清空，避免旧服务端的排队目标带进下一次开服。 */
    private static void clearForStop(MinecraftServer server) {
        try {
            synchronized (SERVER_LOCK) {
                int had = RemovalReplayTable.size();
                boolean was = lastServer != null;
                RemovalReplayTable.clear();
                lastServer = null;
                if (was || had > 0) {
                    long n = STOP_CLEARS.incrementAndGet();
                    GuardEvents.reportThrottled("replayStop",
                            "[C-E 移除重播] 服务端停止/未运行，清空重播队列（丢弃 " + had + " 个目标，累计=" + n + "）");
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplay.clearForStop", t);
        }
    }

    /** 配置关闭时清掉遗留队列（关闭开关即回退旧行为：不再重播）。 */
    private static void clearDisabled() {
        try {
            if (RemovalReplayTable.stored() <= 0) {
                return;
            }
            synchronized (SERVER_LOCK) {
                if (RemovalReplayTable.stored() <= 0) {
                    return;
                }
                int had = RemovalReplayTable.size();
                RemovalReplayTable.clear();
                lastServer = null;
                long n = DISABLED_CLEARS.incrementAndGet();
                GuardEvents.reportThrottled("replayDisabled",
                        "[C-E 移除重播] 开关已关闭，清空遗留重播队列（丢弃 " + had + " 个目标，累计=" + n + "）");
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplay.clearDisabled", t);
        }
    }

    /** 清空队列/服务端锚点并复位全部累计统计。 */
    public static void reset() {
        try {
            synchronized (SERVER_LOCK) {
                lastServer = null;
                RemovalReplayTable.reset();
                SCHEDULED.set(0L);
                SKIPPED_DISABLED.set(0L);
                SKIPPED_CLIENT.set(0L);
                SKIPPED_NO_SERVER.set(0L);
                SKIPPED_PLAYER.set(0L);
                SKIPPED_INVALID.set(0L);
                SKIPPED_OFF_THREAD.set(0L);
                SKIPPED_STATE.set(0L);
                PARTS_FAILS.set(0L);
                REPLAY_PACKETS.set(0L);
                SENT.set(0L);
                FAILED.set(0L);
                SERVER_CLEARS.set(0L);
                STOP_CLEARS.set(0L);
                ROLLBACK_CLEARS.set(0L);
                DISABLED_CLEARS.set(0L);
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplay.reset", t);
        }
    }

    /** 当前队列里仍活跃的目标数。 */
    public static int size() {
        return RemovalReplayTable.size();
    }

    /** 自证行片段。 */
    public static String line() {
        try {
            return "移除重播=" + (BaneConfig.removalReplay ? "开" : "关")
                    + "/队列" + RemovalReplayTable.size()
                    + "/发" + REPLAY_PACKETS.get() + "包/" + SENT.get() + "波"
                    + "/状态跳" + SKIPPED_STATE.get()
                    + "/客户端跳" + SKIPPED_CLIENT.get()
                    + "/无服跳" + SKIPPED_NO_SERVER.get()
                    + "/玩家跳" + SKIPPED_PLAYER.get()
                    + "/关跳" + SKIPPED_DISABLED.get()
                    + "/非线程跳" + SKIPPED_OFF_THREAD.get()
                    + "/失败" + FAILED.get()
                    + "/清" + (SERVER_CLEARS.get() + STOP_CLEARS.get() + ROLLBACK_CLEARS.get() + DISABLED_CLEARS.get())
                    + "|" + RemovalReplayTable.line();
        } catch (Throwable t) {
            SilentWatch.note("RemovalReplay.line", t);
            return "移除重播=?";
        }
    }
}
