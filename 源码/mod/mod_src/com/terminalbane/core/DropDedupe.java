package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-P · 2026-10-11】**掉落物去重兜底**（治用户实机反馈：每防一次清包，地上就多一份掉落物）。
 *
 * <p><b>机制判断</b>：对手的"清包"往往**先把东西丢到地上**（战利品结算 / 背包外抛），我方随后把
 * "清/移除"这一步拦下（神躯免死、移除闸、容器写回）——**但掉落已经生成**。对手每试一次、我们就拦一次
 * ⇒ 地上多一份，越拦越多。
 *
 * <p><b>两道治法</b>：
 * <ol>
 *   <li>源头：{@code LivingWardMixin} 把神躯/傀儡的 {@code dropAllDeathLoot}（{@code m_6668_}）也取消
 *       ⇒ 我方保护对象**永不产出战利品**（无论谁调那一步）；</li>
 *   <li>兜底（本类）：仍然每 1 秒扫一遍 {@code ItemEntity}，把**同一维度 + 同一物品 NBT + 相距 ≤1.0 格 +
 *       生成时间相差 ≤20 tick（1 秒）**的"同批重复"合并掉（保留最早那个，丢弃后来的别的）⇒ 不管重复是
 *       哪条路径产生的，地上不会越堆越多。</li>
 * </ol>
 *
 * <p><b>安全边界</b>：只处理"**完全相同的物品** + 几乎同一位置 + 同一秒内生成"——这是重复的特征；
 * 正常两次独立掉落（时间/位置/NBT 任一不同）不动。开关 {@code dropDedupe}（默认开）；
 * 台账 tag {@code dropDedupe}；自证 {@code 掉落去重=N}。
 */
public final class DropDedupe {

    /** 去重次数（自证）。 */
    public static final AtomicLong DEDUPED = new AtomicLong();
    /** 节流：全局 1 秒一轮。 */
    private static volatile long last;
    /** 同批判定：生成时间差上限（tick）。 */
    private static final int AGE_WINDOW = 20;
    /** 同批判定：距离上限（格）。 */
    private static final double SAME_POS = 1.0D;

    private DropDedupe() {
    }

    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.dropDedupe || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - last < 1000L) {
                return;
            }
            // 【修1282·性能】去重只在"刚刚摘过容器"的 30 秒内才可能有用（重复掉落是清包/摘除的副产物）。
            //   以前无条件每秒 getAllEntities() 全量扫 + O(n²) 比对，QoS 峰值 115ms，直接压帧。
            long lp = StoragePurger.LAST_PURGE_MS;
            if (lp <= 0L || now - lp > 30000L) {
                return;
            }
            last = now;
            for (ServerLevel lv : server.getAllLevels()) {
                try {
                    sweep(lv);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void sweep(ServerLevel lv) {
        List<ItemEntity> items = new ArrayList<ItemEntity>();
        for (Entity e : lv.getAllEntities()) {
            if (e instanceof ItemEntity it && !it.isRemoved() && it.isAlive()) {
                items.add(it);
            }
        }
        if (items.size() < 2) {
            return;
        }
        // 【修626-AC · 性能】上限：地上掉落物很多时，O(n²) 两两比较会卡帧 ⇒ 只扫最近的 160 个
        //   （重复总是发生在同一格的同批掉落，取前 160 个足够；其余下轮再轮空处理）。
        int cap = Math.min(items.size(), 160);
        for (int i = 0; i < cap; i++) {
            ItemEntity a = items.get(i);
            if (a == null || a.isRemoved()) {
                continue;
            }
            for (int k = i + 1; k < cap; k++) {
                ItemEntity b = items.get(k);
                if (b == null || b.isRemoved()) {
                    continue;
                }
                if (Math.abs(a.tickCount - b.tickCount) > AGE_WINDOW) {
                    continue;
                }
                if (a.distanceToSqr(b) > SAME_POS * SAME_POS) {
                    continue;
                }
                try {
                    if (!a.getItem().isEmpty() && net.minecraft.world.item.ItemStack.isSameItemSameTags(
                            a.getItem(), b.getItem())) {
                        // 保留先出现（tickCount 更大 = 更早生成）的那个，丢掉后来的重复份
                        ItemEntity drop = (a.tickCount >= b.tickCount) ? b : a;
                        drop.discard();
                        DEDUPED.incrementAndGet();
                        ActionLedger.record("dropDedupe", "合并重复掉落：" + drop.getItem().getCount()
                                + "x " + drop.getItem().getHoverName().getString()
                                + " @ " + ((int) drop.getX()) + "," + ((int) drop.getY()) + "," + ((int) drop.getZ())
                                + " 维度=" + lv.dimension().location());
                        if (drop == a) {
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "掉落去重=" + DEDUPED.get();
    }
}
