package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修810】对象级执法（对标对手的 {@code ObjectKillEnforcer}）。
 *
 * <p>我方处决链只覆盖 {@code Entity} 与 {@code ItemStack}；对手的 `ObjectKillEnforcer` + `ObjectLinker`
 * 还覆盖 BlockEntity 这类"不是实体但会 tick 的对象"。本类补这一层的**最小可用**版本：
 *
 * <ul>
 *   <li>只处理 {@link BlockEntity}（方块实体：箱子、熔炉、刷怪笼、对手自定义方块…）；</li>
 *   <li>只删**包名匹配**的目标（{@link #PREFIXES}），默认空表（需显式配置）；</li>
 *   <li>**默认关闭**（{@link #enabled}），只能由桥端点显式打开；</li>
 *   <li>只扫玩家周围 N 个区块（{@code radiusChunks()}），不做全图 —— 全图扫描会自己拖停 tick。</li>
 * </ul>
 *
 * <p>移除方式：先 `setRemoved()`（让后续 tick 早退），再 `level.removeBlockEntity(pos)`
 * （从区块的 blockEntity 表里摘掉）。两者都失败就只记账。
 */
public final class ObjectPurge {

    /** 开关（默认关）。 */
    public static volatile boolean enabled = false;

    /** 可清理对象包前缀（默认空，由使用者显式配置）。 */
    public static volatile String[] PREFIXES = new String[0];

    /** 【修1067】扫描半径（区块）：默认 4 = 玩家周围 9x9 区块；配置键 objectPurgeRadiusChunks。 */
    public static final int DEF_RADIUS_CHUNKS = 4;

    /** 【修1067】单轮最多处理多少个（防一次删太多卡服）：配置键 objectPurgeMaxPerRound。 */
    private static final int DEF_MAX_PER_ROUND = 64;

    /** 半径钳制（1..8）：防配置写炸把 tick 扫成全图。 */
    private static int radiusChunks() {
        int v = com.terminalbane.core.BaneConfig.objectPurgeRadiusChunks;
        return (v >= 1 && v <= 8) ? v : DEF_RADIUS_CHUNKS;
    }

    /** 单轮上限钳制（1..4096）。 */
    private static int maxPerRound() {
        int v = com.terminalbane.core.BaneConfig.objectPurgeMaxPerRound;
        return (v >= 1 && v <= 4096) ? v : DEF_MAX_PER_ROUND;
    }

    public static final AtomicLong REMOVED = new AtomicLong();
    public static final AtomicLong ROUNDS = new AtomicLong();
    public static final AtomicLong SEEN = new AtomicLong();

    private ObjectPurge() {
    }

    /** 是否属于要清理的对象。 */
    public static boolean isTarget(String className) {
        if (className == null) {
            return false;
        }
        String[] ps = PREFIXES;
        if (ps == null) {
            return false;
        }
        for (String p : ps) {
            if (p != null && p.length() > 0 && className.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 【修1061】从对抗实体类名学习 BlockEntity 前缀：玩家用剑打过谁，谁的包前缀就进清理名单
     * （对手的实体类与其自定义方块实体通常同包）。去重、上限 16 个；前缀只取包名前 3 段，
     * 避免把过深的类名当错误前缀。与 {@link OpponentLedger}（修1060）同源触发。
     */
    public static synchronized void learn(String fullClassName) {
        try {
            // 【修1081-低危12】只在 objectPurgeEnabled 时学习：关闭后不再扩大包名名单
            //   （旧代码即使总闸关着，剑打任何第三方实体也会把"包名前 3 段"学进名单）。
            if (!BaneConfig.objectPurgeEnabled) {
                return;
            }
            if (fullClassName == null || fullClassName.length() == 0) {
                return;
            }
            String[] seg = fullClassName.split("\\.");
            if (seg.length < 2) {
                return; // 无包名的默认包类（几乎不可能）不学
            }
            int take = Math.min(3, seg.length - 1); // 取包名前 ≤3 段（例如 com.example.mod）
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < take; i++) {
                if (i > 0) {
                    b.append('.');
                }
                b.append(seg[i]);
            }
            String prefix = b.toString();
            String[] cur = PREFIXES;
            for (String p : cur) {
                if (prefix.equals(p) || prefix.startsWith(p + ".") || p.startsWith(prefix + ".")) {
                    return; // 已有等价/更宽前缀
                }
            }
            if (cur.length >= 16) {
                return; // 名单上限：满员不学（防膨胀）
            }
            String[] next = new String[cur.length + 1];
            System.arraycopy(cur, 0, next, 0, cur.length);
            next[cur.length] = prefix;
            PREFIXES = next;
            GuardEvents.reportThrottled("objPurgeLearn",
                    "[修1061 对象清场] 学到对手 BlockEntity 前缀 " + prefix
                            + "（来自对抗实体 " + fullClassName + "）｜当前名单 " + java.util.Arrays.toString(PREFIXES));
        } catch (Throwable t) {
            SilentWatch.note("ObjectPurge.learn", t);
        }
    }

    /**
     * 扫玩家周围区块，摘掉匹配的 BlockEntity。
     *
     * @return 本轮移除条数
     */
    public static int purge(ServerLevel level, net.minecraft.world.entity.player.Player around) {
        // 【修1061】启用来源有两个：桥端点（enabled）与 mod 配置键 objectPurgeEnabled——任一为真即执法。
        if (!(enabled || BaneConfig.objectPurgeEnabled) || level == null || around == null) {
            return 0;
        }
        int removed = 0;
        try {
            int cx = around.chunkPosition().x;
            int cz = around.chunkPosition().z;
            ROUNDS.incrementAndGet();
            com.terminalbane.core.CapabilityProof.call("object");
            final int R = radiusChunks(); final int MP = maxPerRound();
            for (int dx = -R; dx <= R && removed < MP; dx++) {
                for (int dz = -R; dz <= R && removed < MP; dz++) {
                    if (!level.hasChunk(cx + dx, cz + dz)) {
                        continue;
                    }
                    LevelChunk chunk = level.getChunk(cx + dx, cz + dz);
                    if (chunk == null) {
                        continue;
                    }
                    Map<net.minecraft.core.BlockPos, BlockEntity> map = chunk.getBlockEntities();
                    if (map == null || map.isEmpty()) {
                        continue;
                    }
                    for (Map.Entry<net.minecraft.core.BlockPos, BlockEntity> e
                            : new java.util.ArrayList<Map.Entry<net.minecraft.core.BlockPos, BlockEntity>>(map.entrySet())) {
                        if (removed >= MP) {
                            break;
                        }
                        BlockEntity be = e.getValue();
                        if (be == null) {
                            continue;
                        }
                        SEEN.incrementAndGet();
                        String cn = be.getClass().getName();
                        if (!isTarget(cn)) {
                            continue;
                        }
                        // 【修812】"链接对象"清理：方块实体若是容器，先把内容清空
                        //   （对手可以把关键物品塞进自己的容器方块里，只摘方块会留下内容物）
                        try {
                            if (be instanceof net.minecraft.world.Container ctr) {
                                ctr.clearContent();
                            }
                        } catch (Throwable t) {
                            SilentWatch.note("ObjectPurge.clearContent", t);
                        }
                        try {
                            be.setRemoved();
                        } catch (Throwable ignored) {
                            /* 允许：setRemoved 失败仍尝试从表里摘 */
                        }
                        try {
                            level.removeBlockEntity(e.getKey());
                            removed++;
                            REMOVED.incrementAndGet();
                            ActionLedger.record("修810 摘对象", "移除对手对象：" + cn + " @ " + e.getKey());
                        } catch (Throwable t) {
                            SilentWatch.note("ObjectPurge.remove", t);
                        }
                    }
                }
            }
            if (removed > 0) {
                com.terminalbane.core.CapabilityProof.hit("object",
                        SEEN.get() + " 个对象在扫", removed + " 个已移除");
                GuardEvents.reportThrottled("objectPurge",
                        "【修810】已摘除 " + removed + " 个对手对象（累计 " + REMOVED.get() + "）");
            }
        } catch (Throwable t) {
            SilentWatch.note("ObjectPurge.purge", t);
        }
        return removed;
    }

    public static String line() {
        return (enabled ? "开" : "关") + " ｜ 累计移除 " + REMOVED.get()
                + " ｜ 轮次 " + ROUNDS.get()
                + " ｜ 前缀 " + java.util.Arrays.toString(PREFIXES);
    }
}
