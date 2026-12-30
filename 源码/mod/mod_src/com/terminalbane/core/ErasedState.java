package com.terminalbane.core;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

/**
 * 【修996】ERASED 状态位（通用做法Sera 文档的清除链第 5 步）：把"我们已经把它抹掉了"变成**可查询的状态**，
 * 而不是每次靠 {@code isRemoved() && !stillInLevel()} 猜。
 *
 * <p>【20261218 · 加强计划 P0-1】存储已并入 {@link KillStateTable}：ERASED 与 PROTECTED 共用
 * 一张规范 UUID 表（互斥、带维度键与 TTL），本类只保留对外 API 与命中计数，不持有第二份表。
 * 【P0-3】{@link #sweep(MinecraftServer)} 周期复查防回挂：状态表已 ERASED 却仍出现在实体表里的实例
 * 再走一遍 {@link RemovalLadder} 清除链；{@link #mark(Entity)} 幂等（已 ERASED 时只刷新 TTL）。</p>
 */
public final class ErasedState {

    private static final AtomicLong MARKED = new AtomicLong();
    private static final AtomicLong HIT = new AtomicLong();
    private static final AtomicLong SWEEP_HIT = new AtomicLong();

    private ErasedState() {
    }

    /** 标记"已抹除"；同时做死亡态收尾（冻结回调/速度）。幂等：已 ERASED 时只刷新 TTL。 */
    public static void mark(Entity e) {
        try {
            if (e == null) {
                return;
            }
            boolean already = KillStateTable.isErased(e);
            KillStateTable.markErased(e);
            // 【20261222 · 建议 7.1】身份锚点：处决目标按对象身份/UUID 留强引用，
            //   供直接句柄复核与观察窗再收容使用（不把锚点本身当成“还在世界”判据）。
            try {
                EntityAnchors.capture(e);
            } catch (Throwable ignored) {
                /* 允许：锚点只是复核线索 */
            }
            // 【P0-2】建立/刷新通用中和会话（按类/行为特征，不写死模组名）
            try {
                NeutralizeSession.mark(e);
            } catch (Throwable t) {
                SilentWatch.note("ErasedState.neutralize", t);
            }
            if (!already) {
                MARKED.incrementAndGet();
                // 文档第 10 步：把"会被回调重新挂回世界"的入口一起按死
                try {
                    RemovedStateSeal.freezeAfterErase(e);
                } catch (Throwable ignored) {
                    /* 允许：收尾失败不影响状态位 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /**
     * 【P0-3】周期复查防回挂：扫到"状态表已 ERASED 但未彻底消失"的实例就再走清除链。
     * 返回本轮命中数；任何异常吞掉并留痕。
     */
    public static int sweep(MinecraftServer server) {
        int n = 0;
        try {
            if (server == null) {
                return 0;
            }
            // 锚点快照亮一次，按维度过滤（避免每个维度重复分配/遍历 2048 条）。
            java.util.List<EntityAnchors.Anchor> anchorSnap = EntityAnchors.snapshot();
            for (ServerLevel lv : server.getAllLevels()) {
                if (lv == null) {
                    continue;
                }
                // 【20261222 · 建议 7.1】多源并集 + 身份锚点：不再只扫可被过滤的 getAllEntities()，
                //   否则对手替换读面后，ERASED 残影永远扫不到、也不会再收容。
                java.util.List<Entity> pool = new java.util.ArrayList<Entity>();
                java.util.Set<Entity> seen = java.util.Collections.newSetFromMap(
                        new java.util.IdentityHashMap<Entity, Boolean>());
                try {
                    for (Entity e : EntityTablePurge.allEntities(lv)) {
                        if (e != null && seen.add(e)) {
                            pool.add(e);
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("ErasedState.sweep.union", t);
                }
                try {
                    for (Entity e : lv.getAllEntities()) {
                        if (e != null && seen.add(e)) {
                            pool.add(e);
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("ErasedState.sweep.visible", t);
                }
                try {
                    for (EntityAnchors.Anchor a : anchorSnap) {
                        if (a == null || a.entity == null) {
                            continue;
                        }
                        try {
                            if (a.entity.level() == lv && seen.add(a.entity)) {
                                pool.add(a.entity);
                            }
                        } catch (Throwable ignored) {
                            /* 允许：单个锚点位置读取失败 */
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("ErasedState.sweep.anchors", t);
                }
                for (Entity e : pool) {
                    if (e == null) {
                        continue;
                    }
                    // 【P0-3】ERASE 名单按身份（UUID/id/类）判定：自愈类重生 UUID 变化也要再清
                    if (!KillStateTable.isErased(e) && !NeutralizeSession.isErasedEntity(e)) {
                        continue;
                    }
                    boolean removed = false;
                    try {
                        removed = e.isRemoved();
                    } catch (Throwable t) {
                        SilentWatch.note("ErasedState.sweep.removed", t);
                    }
                    boolean inLevel = false;
                    try {
                        inLevel = BaneCore.stillInLevel(e);
                    } catch (Throwable t) {
                        SilentWatch.note("ErasedState.sweep.inLevel", t);
                    }
                    if (removed && !inLevel) {
                        continue;
                    }
                    SWEEP_HIT.incrementAndGet();
                    n++;
                    try {
                        RemovalLadder.run(lv, e, 50);
                    } catch (Throwable t) {
                        SilentWatch.note("ErasedState.sweep.ladder", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ErasedState.sweep", t);
        }
        return n;
    }

    /**
     * 【20261222 · 建议 7.7】墙钟看门狗恢复钩子：服务端 tick 停摆恢复后，只按身份锚点重投
     * RemovalLadder（不扫全表、不碰没锚点的实体），把被对手在停摆窗口内“放回/重挂”的目标再清一次。
     * 只在服务端主线程调用；任何异常吞掉。
     */
    public static int reassertAnchors(MinecraftServer server) {
        int n = 0;
        try {
            if (server == null || !server.isSameThread()) {
                return 0;
            }
            for (EntityAnchors.Anchor a : EntityAnchors.snapshot()) {
                Entity e = a == null ? null : a.entity;
                if (e == null) {
                    continue;
                }
                if (!(e.level() instanceof ServerLevel lv) || lv.getServer() != server) {
                    continue;
                }
                try {
                    if (!KillStateTable.isErased(e) && !NeutralizeSession.isErasedEntity(e)) {
                        continue;
                    }
                    boolean removed = e.isRemoved();
                    if (removed && !BaneCore.stillInLevel(e)) {
                        continue;
                    }
                    RemovalLadder.run(lv, e, 30);
                    n++;
                } catch (Throwable t) {
                    SilentWatch.note("ErasedState.reassertAnchors.item", t);
                }
            }
            if (n > 0) {
                SWEEP_HIT.addAndGet(n);
                GuardEvents.reportThrottled("erasedReassertAnchors",
                        "[20261222 墙钟恢复] 按身份锚点再清 " + n + " 个 ERASED 目标");
            }
        } catch (Throwable t) {
            SilentWatch.note("ErasedState.reassertAnchors", t);
        }
        return n;
    }

    public static boolean isErased(Entity e) {
        try {
            return e != null && isErased(e.getUUID());
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isErased(UUID id) {
        try {
            if (id == null) {
                return false;
            }
            // 【修1017】查走规范 UUID（对手换 UUID 后仍能命中"已抹除"）
            if (KillStateTable.isErased(id)) {
                HIT.incrementAndGet();
                return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 玩家重生/换维度/重置时撤销（同一 UUID 复用的情况）。 */
    public static void forget(UUID id) {
        try {
            if (id != null) {
                KillStateTable.forget(id);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    public static int size() {
        return KillStateTable.erasedCount();
    }

    public static String line() {
        return "已抹除=" + MARKED.get() + "/命中" + HIT.get() + "/回挂" + SWEEP_HIT.get() + "（在册" + size() + "）"
                + "｜" + EntityAnchors.line()
                + "｜" + TableDriftGuard.line();
    }
}
