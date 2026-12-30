package com.terminalbane.core;

import net.minecraft.core.NonNullList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 槽位级背包回溯（第31轮修12 · **通用**，B 组 6）。
 * <p>
 * 与 {@link InventoryGuard}（整体清包兜底）互补：这里做的是**逐槽**判定。
 * 每 0.4 秒拍一张 41 槽快照，只在下面两种情况才回滚：
 * <ol>
 *   <li><b>列表掉包</b>：{@code Inventory} 的 {@code NonNullList} 字段被换成**不是原版 {@code NonNullList} 本体**的
 *       第三方子类 → 修回原版列表 + 用快照还原内容（items=36 / armor=4 / offhand=1）；</li>
 *   <li><b>异物注入</b>：某槽原来是原版物品，现在被换成**第三方物品类**，且同时满足
 *       「原物品不在背包其它槽」+「原物品不在附近地上」+「这个异物本来不在背包里」
 *       —— 三条都成立才认定是第三方塞进来的，回滚并丢掉异物。</li>
 * </ol>
 * <b>刻意不做</b>的判定：某槽「变空」或「换成别的原版物品」（那通常是玩家自己吃/丢/整理背包，
 * 回滚会变成刷物品）；只满足部分条件的异物替换也一律放行（玩家自己在搬 mod 物品）。
 * 开关：{@link BaneConfig#slotRollback}（默认开，可在【清场】页关）。
 */
public final class SlotRollback {

    /** 原版 Inventory 槽位总数：36 主背包 + 4 护甲 + 1 副手。 */
    private static final int TOTAL_SLOTS = 41;

    /** 检查周期（毫秒）。 */
    private static final long INTERVAL_MS = 400L;

    private static final Map<UUID, ItemStack[]> SNAPSHOTS = new HashMap<>();
    private static long lastCheck = 0L;

    private SlotRollback() {
    }

    /** 第31轮修21：Inventory 里能认出的 NonNullList 字段数（>0 = 反射可用；供「启动自检」判断）。 */
    public static int inventoryListFieldCount() {
        int n = 0;
        try {
            for (Field field : Inventory.class.getDeclaredFields()) {
                if (NonNullList.class.isAssignableFrom(field.getType())) {
                    n++;
                }
            }
        } catch (Throwable ignored) {
        }
        // 【修385-W37】契约自检：原版 Inventory 必然含 NonNullList 字段；反射结果恒 0 ⇒ 疑被第三方
        // 把 getDeclaredFields()/isAssignableFrom 之类调用改成默认值（这会让 SlotRollback 整条静默失效）
        ReflectContract.positive(n, "Inventory 的 NonNullList 字段数（反射链）");
        return n;
    }

    public static void tick(MinecraftServer server) {
        try {
            if (server == null || !BaneConfig.slotRollback) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < INTERVAL_MS) {
                return;
            }
            lastCheck = now;
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                try {
                    check(player);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 玩家登出时清理缓存（由 {@link InventoryGuard} 的登出回调调用）。 */
    public static void forget(UUID id) {
        try {
            SNAPSHOTS.remove(id);
        } catch (Throwable ignored) {
        }
    }

    /** 【修384】清空**所有**快照（换世界/换局用：旧世界的槽位快照被当成本世界状态会写回幽灵物品）。 */
    public static void forgetAll() {
        try {
            SNAPSHOTS.clear();
        } catch (Throwable ignored) {
        }
    }

    private static void check(ServerPlayer player) {
        Inventory inventory = player.getInventory();
        if (inventory == null) {
            return;
        }
        UUID id = player.getUUID();
        ItemStack[] snapshot = SNAPSHOTS.get(id);

        // 1) 列表掉包 → 先修回来（修的过程中用快照填内容）
        boolean repaired = repairLists(inventory, snapshot);

        if (snapshot == null) {
            SNAPSHOTS.put(id, capture(inventory));
            return;
        }

        // 【第32轮修147】误伤守卫（治"背包拿不了东西"）：
        // 玩家正开着别的容器（在搬运箱子）=「把原物品放进箱子 + 把第三方物品拿进背包」的
        // 正常整理行为，本轮不做逐槽回滚；把当前状态记为快照（搬运结果 = 新基线）。
        boolean busy = false;
        try {
            // 【第32轮修147】创造模式：拿任何（含第三方）物品都合法 → 一律豁免
            busy = player.isCreative()
                    || (player.containerMenu != null && player.containerMenu != player.inventoryMenu);
        } catch (Throwable ignored) {
        }
        if (busy) {
            SNAPSHOTS.put(id, capture(inventory));
            return;
        }

        // 2) 逐槽：只有「三条铁证」齐了才回滚
        int restored = 0;
        int size = Math.min(snapshot.length, inventory.getContainerSize());
        for (int i = 0; i < size; i++) {
            ItemStack old = snapshot[i];
            if (old == null || old.isEmpty()) {
                continue;
            }
            ItemStack current;
            try {
                current = inventory.getItem(i);
            } catch (Throwable t) {
                current = null;
            }
            if (current == null || current.isEmpty()) {
                // 变空 = 玩家自己丢/吃/用掉，交给"变空不回滚"的既定策略
                continue;
            }
            // 【修1090】身份回溯：我方打过 UID 的剑被换成**任何别的东西**（包括原版→原版顶替），
            //   旧版 `isForeignItem` 只认第三方类，铁剑换下界合金剑这种根本看不见。
            //   必须同时排除"玩家自己把剑挪到别的槽 / 丢到地上"，否则会复制物品。
            String oldUid = ItemIdentityMark.uidOf(old);
            if (oldUid != null) {
                String curUid = ItemIdentityMark.uidOf(current);
                if (!oldUid.equals(curUid)
                        && !uidElsewhere(inventory, oldUid, i)
                        && !nearDropped(player, old)) {
                    try {
                        inventory.setItem(i, old.copy());
                        restored++;
                    } catch (Throwable ignored) {
                    }
                    continue;
                }
            }
            if (!isForeignItem(current)) {
                continue;
            }
            // 铁证 1：原物品没被挪到背包别处
            if (containsSame(inventory, old)) {
                continue;
            }
            // 铁证 2：原物品不是刚被丢在附近地上
            if (nearDropped(player, old)) {
                continue;
            }
            // 铁证 3：这个异物本来不在背包里（= 凭空出现，而不是玩家自己的东西挪过来）
            if (wasInSnapshot(snapshot, current)) {
                continue;
            }
            try {
                inventory.setItem(i, old.copy());
                restored++;
            } catch (Throwable ignored) {
            }
        }

        if (repaired) {
            GuardEvents.reportThrottled("slot:list",
                    "槽位回溯：背包列表被第三方掉包 → 已修回原版列表并还原内容");
        }
        if (restored > 0) {
            // 【修 · 2026-10-18】还原后同步客户端（否则客户端仍显示被掉包的物品）
            try {
                player.inventoryMenu.broadcastChanges();
            } catch (Throwable ignored) {
                /* 允许：同步失败不影响回溯本身 */
            }
        }
        if (restored > 0) {
            GuardEvents.reportThrottled("slot:item",
                    "槽位回溯：写回 " + restored + " 个被第三方物品顶替的槽位");
            SNAPSHOTS.put(id, capture(inventory));
            return;
        }

        // 3) 内容正常 → 更新快照（用槽位指纹判等，避免每 0.4 秒 new 一堆 ItemStack）
        if (!sameAsSnapshot(inventory, snapshot)) {
            SNAPSHOTS.put(id, capture(inventory));
        }
    }

    // ------------------------------------------------------------------ 判定

    /** 这个物品是不是「第三方物品」（类名来源判定；不看 mod 名字）。 */
    public static boolean isForeignItem(ItemStack stack) {
        try {
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            String cls = stack.getItem().getClass().getName();
            // 【修662】盟友 mod 的物品不是"第三方物品"（否则槽位回溯会把玩家刚拿到的友军物品判成篡改）
            if (AllyMods.isAllyItem(stack)) {
                return false;
            }
            // 【第32轮修241 b4】双判据：包名伪装（net.minecraft.x 但来源在 /mods/）⇒ 按第三方物品处理
            if (ClassOrigin.disguised(cls, stack.getItem().getClass())) {
                return true;
            }
            if (cls.startsWith("net.minecraft.") || cls.startsWith("net.minecraftforge.")) {
                return false;
            }
            return !cls.startsWith("com.terminalbane.");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 背包里是否还有「同一个物品 + 不少于原数量」的栈（判断原物品是不是只是被挪走）。 */
    private static boolean containsSame(Inventory inventory, ItemStack wanted) {
        try {
            int size = Math.min(TOTAL_SLOTS, inventory.getContainerSize());
            for (int i = 0; i < size; i++) {
                ItemStack now = inventory.getItem(i);
                if (now != null && !now.isEmpty() && now.is(wanted.getItem())
                        && now.getCount() >= wanted.getCount()) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【修1090】这个 UID 是否还在背包别的槽（= 玩家自己挪走了，不是被顶替）。 */
    private static boolean uidElsewhere(Inventory inventory, String uid, int except) {
        try {
            int size = Math.min(TOTAL_SLOTS, inventory.getContainerSize());
            for (int i = 0; i < size; i++) {
                if (i == except) {
                    continue;
                }
                String u = ItemIdentityMark.uidOf(inventory.getItem(i));
                if (uid.equals(u)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 快照里是否已经有这个异物（有 = 玩家自己的东西，不是被塞进来的）。 */
    private static boolean wasInSnapshot(ItemStack[] snapshot, ItemStack foreign) {
        try {
            for (ItemStack old : snapshot) {
                if (old != null && !old.isEmpty() && old.is(foreign.getItem())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 原物品是不是刚被丢在玩家 4 格内。 */
    private static boolean nearDropped(ServerPlayer player, ItemStack wanted) {
        try {
            return !player.level().getEntities(player, player.getBoundingBox().inflate(4.0D),
                    e -> e instanceof ItemEntity ie
                            && ie.getItem() != null && !ie.getItem().isEmpty()
                            && ie.getItem().is(wanted.getItem())
                            && ie.getItem().getCount() >= wanted.getCount()).isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 把被掉包的 {@code NonNullList} 字段换回原版列表（否则 add() 永久失效）。 */
    private static boolean repairLists(Inventory inventory, ItemStack[] snapshot) {
        boolean repaired = false;
        try {
            for (Field field : Inventory.class.getDeclaredFields()) {
                if (!NonNullList.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                Object value = field.get(inventory);
                if (value == null || value.getClass() == NonNullList.class) {
                    continue;
                }
                int need = defaultSizeOf(field.getName());
                if (need <= 0) {
                    // 认不出来的 NonNullList：按它自己的尺寸修回去（不猜容量、不动内容）
                    need = Math.max(((NonNullList<?>) value).size(), 1);
                }
                NonNullList<ItemStack> fresh = NonNullList.withSize(need, ItemStack.EMPTY);
                field.set(inventory, fresh);
                repaired = true;
                // 用快照把能放回去的放回去（items=36 / armor=4 / offhand=1 分区间）
                if (snapshot != null) {
                    int from = rangeStart(field.getName());
                    if (from >= 0) {
                        for (int i = 0; i < need; i++) {
                            int idx = from + i;
                            if (idx < 0 || idx >= snapshot.length) {
                                continue;
                            }
                            ItemStack old = snapshot[idx];
                            if (old != null && !old.isEmpty()) {
                                try {
                                    fresh.set(i, old.copy());
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return repaired;
    }

    /**
     * 原版 Inventory 三个列表的容量。
     * <p>
     * ⚠️ 必须**双认**：开发环境字段名是官方名（items / armor / offhand），
     * 而**生产环境（Forge 1.20.1 SRG）字段名叫 {@code f_35974_} / {@code f_35975_} / {@code f_35976_}**
     * —— 只认官方名的话护甲表会被误造成 36 格（第31轮修12 自查修掉的 bug）。
     *
     * @return 容量；{@code <=0} 表示「认不出来」（调用方按原尺寸处理）
     */
    private static int defaultSizeOf(String fieldName) {
        String n = fieldName == null ? "" : fieldName.toLowerCase();
        if (n.contains("armor") || n.contains("f_35975_")) {
            return 4;
        }
        if (n.contains("offhand") || n.contains("f_35976_")) {
            return 1;
        }
        if (n.contains("item") || n.contains("f_35974_")) {
            return 36;
        }
        return 0;
    }

    /** 该列表在 41 槽快照里的起始下标（items=0 / armor=36 / offhand=40）；{@code -1}=不还原内容。 */
    private static int rangeStart(String fieldName) {
        String n = fieldName == null ? "" : fieldName.toLowerCase();
        if (n.contains("armor") || n.contains("f_35975_")) {
            return 36;
        }
        if (n.contains("offhand") || n.contains("f_35976_")) {
            return 40;
        }
        if (n.contains("item") || n.contains("f_35974_")) {
            return 0;
        }
        return -1;
    }

    // ------------------------------------------------------------------ 快照

    private static int slots(Inventory inventory) {
        return Math.min(TOTAL_SLOTS, inventory.getContainerSize());
    }

    private static ItemStack[] capture(Inventory inventory) {
        int size = slots(inventory);
        ItemStack[] copy = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            ItemStack stack;
            try {
                stack = inventory.getItem(i);
            } catch (Throwable t) {
                stack = null;
            }
            copy[i] = (stack == null || stack.isEmpty()) ? ItemStack.EMPTY : stack.copy();
        }
        return copy;
    }

    /** 槽位指纹比较（只比物品 + 数量，不 new 对象）。 */
    private static boolean sameAsSnapshot(Inventory inventory, ItemStack[] snapshot) {
        try {
            int size = Math.min(snapshot.length, inventory.getContainerSize());
            for (int i = 0; i < size; i++) {
                ItemStack old = snapshot[i];
                ItemStack now;
                try {
                    now = inventory.getItem(i);
                } catch (Throwable t) {
                    return false;
                }
                boolean oldEmpty = old == null || old.isEmpty();
                boolean nowEmpty = now == null || now.isEmpty();
                if (oldEmpty != nowEmpty) {
                    return false;
                }
                if (oldEmpty) {
                    continue;
                }
                if (!old.is(now.getItem()) || old.getCount() != now.getCount()) {
                    return false;
                }
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}