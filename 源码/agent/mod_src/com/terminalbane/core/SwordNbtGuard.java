package com.terminalbane.core;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修450 · 剑的附魔保全】。
 *
 * <p><b>症状</b>：用户报“拿了对手模组，剑的附魔也没了”。现场碳查结果：
 * <ul>
 *   <li>我方配置 `swordKeepEnchants=true`、`swordEnchants=true` ⇒ {@code BaneGuard.maintainSword} **只保留/补满**附魔，
 *       唯一会删 `Enchantments` 的分支（`swordKeepEnchants=false`）**没被打开**；</li>
 *   <li>对手模组靶全库（第三方完整包）**没有** `Enchantments` / `setTag` / `removeTag` 的字符串 ⇒ 它也没有“删附魔”的代码。</li>
 * </ul>
 * ⇒ 两边都没“主动删”，那问题就落在**物品栈被整体替换/重挂**（对手换玩家对象/换 Inventory 副本、
 * 或者我们自己的“写回/对账”路径拿到了一份**旧快照**）这种“静默抹掉”的情形上 —— 这类只能**看护 + 取证**。
 *
 * <p><b>做法（结构判据，不点名任何 mod）</b>：每 500ms 扫一次**我方剑**（主手/副手/背包全部槽）：
 * <ol>
 *   <li>记「最近一次附魔非空」的 **NBT 快照**（深拷贝）；</li>
 *   <li>若下一次扫到附魔数由 &gt;0 变 0（=被抹）⇒ **按快照回写**（恢复附魔/名字/其他键），并记台账
 *       `[修450 附魔保全] 剑 NBT 被抹（附魔 X→0）⇒ 已按快照恢复`（含时间点，便于下次定因）；</li>
 *   <li>只动**我方剑**，绝不触碰别人的物品。</li>
 * </ol>
 */
public final class SwordNbtGuard {

    /** 回写恢复次数。 */
    public static final AtomicLong RESTORED = new AtomicLong();
    /** 记录的“带附魔快照”次数。 */
    public static final AtomicLong SNAPSHOTS = new AtomicLong();

    private static final com.terminalbane.core.CanonicalMap<CompoundTag> BEST = new com.terminalbane.core.CanonicalMap<CompoundTag>();
    private static final com.terminalbane.core.CanonicalMap<Integer> LAST_ENCH = new com.terminalbane.core.CanonicalMap<Integer>();

    private static volatile long lastMs = 0L;
    /** 【D7 · 2026-10-20】500 → 1000ms：并跳过“没带剑”的玩家（没有可保全的剑，白扫 41 格）。 */
    private static final long INTERVAL_MS = 1000L;
    /** 【P3 · 2026-10-20】每个玩家上次扫描时的背包版本 + 时刻：版本没变就跳过（NBT 篡改不触发事件，2 秒兜底）。 */
    private static final Map<UUID, long[]> LAST_SCAN = new ConcurrentHashMap<>();

    private SwordNbtGuard() {
    }

    /** 生命周期 epoch 切换：旧实例的 NBT 快照不可用于新 ServerPlayer。 */
    public static void forget(java.util.UUID id) {
        if (id == null) return;
        BEST.remove(id);
        LAST_ENCH.remove(id);
        LAST_SCAN.remove(id);
    }

    /** 由 GuardTicker 每 tick 调用（内部 500ms 节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            // 【2026-10-20】安全/研究档：不回写 NBT（普通剑基线）。
            if (ModeGate.noIntervention()) {
                return;
            }
            if (server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < INTERVAL_MS) {
                return;
            }
            lastMs = now;
            java.util.List<ServerPlayer> players = null;
            try {
                players = server.getPlayerList().getPlayers();
            } catch (Throwable ignored) {
            }
            if (players == null) {
                return;
            }
            for (ServerPlayer p : players) {
                try {
                    // 【D7】没带剑 ⇒ 没有可保全的剑，跳过（holding 是版本缓存，调用很便宜）
                    if (!com.terminalbane.core.BaneGuard.holding(p)) {
                        continue;
                    }
                    // 【P3】背包版本没变 ⇒ 上一轮扫描结果仍然有效，跳过 41 格扫描；
                    //   但 NBT 篡改不触发背包事件，所以最多 2 秒必须兜底重扫一次。
                    long ver = InventoryPulse.version(p);
                    long[] ls = LAST_SCAN.get(p.getUUID());
                    if (ls != null && ls[0] == ver && now - ls[1] < 2000L) {
                        continue;
                    }
                    if (LAST_SCAN.size() > 64) {
                        LAST_SCAN.clear();
                    }
                    LAST_SCAN.put(p.getUUID(), new long[]{ver, now});
                    scan(p);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void scan(ServerPlayer p) {
        UUID id = p.getUUID();
        int best = 0;
        for (ItemStack st : stacks(p)) {
            if (st == null || st.isEmpty() || !isOurs(st)) {
                continue;
            }
            int en = enchCount(st);
            if (en > best) {
                best = en;
            }
            if (en > 0) {
                CompoundTag tag = st.getTag();
                CompoundTag snap = tag == null ? new CompoundTag() : tag.copy();
                BEST.put(id, snap);
                SNAPSHOTS.incrementAndGet();
            }
        }
        // 【修 · 2026-10-18】★无条件保底★：`prev>0` 只覆盖"曾经有附魔又被抹"的情况；
        //   新剑从未附魔过（prev=0）时旧代码永远不会补 —— 实机"我们的剑没有附魔"就是这么来的。
        if (best == 0) {
            try {
                for (ItemStack st : stacks(p)) {
                    if (st != null && !st.isEmpty() && isOurs(st) && enchCount(st) == 0) {
                        com.terminalbane.core.BaneGuard.maintainSword(st);
                    }
                }
            } catch (Throwable ignored) {
                SilentWatch.count("SwordNbtGuard.maintain", ignored);
            }
        }
        Integer prev = LAST_ENCH.get(id);
        if (best == 0 && prev != null && prev > 0) {
            // 附魔被抹 ⇒ 按快照回写（只写回我方剑，且仅当它当前确实没附魔）
            CompoundTag snap = BEST.get(id);
            if (snap != null) {
                int fixed = 0;
                for (ItemStack st : stacks(p)) {
                    if (st == null || st.isEmpty() || !isOurs(st) || enchCount(st) > 0) {
                        continue;
                    }
                    try {
                        st.setTag(snap.copy());
                        fixed++;
                    } catch (Throwable ignored) {
                    }
                }
                // 【修450b】无论快照有没有，附魔为空就无条件补一次（不依赖“手里是否拿着剑”）
                try {
                    for (ItemStack st : stacks(p)) {
                        if (st != null && !st.isEmpty() && isOurs(st) && enchCount(st) == 0) {
                            com.terminalbane.core.BaneGuard.maintainSword(st);
                            fixed++;
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (fixed > 0) {
                    // 【修 · 2026-10-18】写回 NBT 后必须同步客户端（否则 tooltip 仍显示"没附魔"）
                    try {
                        p.inventoryMenu.broadcastChanges();
                    } catch (Throwable ignored) {
                /* 允许：同步失败不影响 NBT 恢复 */
                    }
                    RESTORED.incrementAndGet();
                    GuardEvents.reportThrottled("ench450:" + id,
                            "[修450 附魔保全] 剑 NBT 被抹（附魔 " + prev + "→0）⇒ 已按快照恢复 " + fixed
                                    + " 个栈（附魔/名字一并回写；同一现象连续出现请看时间点定位凶手）");
                }
            }
        }
        LAST_ENCH.put(id, best);
    }

    /** 主手 + 副手 + 背包全部槽。 */
    private static List<ItemStack> stacks(ServerPlayer p) {
        List<ItemStack> out = new ArrayList<>();
        try {
            out.add(p.getMainHandItem());
        } catch (Throwable ignored) {
        }
        try {
            out.add(p.getOffhandItem());
        } catch (Throwable ignored) {
        }
        try {
            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                out.add(p.getInventory().getItem(i));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static boolean isOurs(ItemStack st) {
        try {
            return st.is(com.terminalbane.TerminalBaneMod.BANE_SWORD.get());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 附魔条数（直接读 NBT，避开版本差异）。 */
    private static int enchCount(ItemStack st) {
        try {
            CompoundTag tag = st.getTag();
            if (tag == null) {
                return 0;
            }
            int n = 0;
            ListTag l = tag.getList("Enchantments", 10);
            if (l != null) {
                n += l.size();
            }
            ListTag l2 = tag.getList("StoredEnchantments", 10);
            if (l2 != null) {
                n += l2.size();
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "附魔保全=" + RESTORED.get() + "/快照" + SNAPSHOTS.get();
    }
}