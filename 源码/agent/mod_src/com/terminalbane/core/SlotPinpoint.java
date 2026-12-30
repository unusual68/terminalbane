package com.terminalbane.core;

import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1086】**主/副手引用身份校验**（写拦截的等效实现，O(2)/tick）。
 *
 * <h2>为什么不是"把背包换成受控容器"</h2>
 * {@code Inventory.items} 是 {@code public final NonNullList}，Forge 各处都持有它的引用；
 * 换掉它需要 Unsafe 改 final 字段，收益是"写入即拒绝"，代价是整包兼容性风险
 * （漏斗/合成/村民交易/其它 mod 全可能踩空指针）。本工程选择<b>等效且安全</b>的路线：
 * 每 tick 只比对<b>主手与副手两个槽的对象引用</b>，发现"我方剑 → 第三方剑"的原地顶替
 * 立即写回上一 tick 的引用。
 *
 * <p>与 {@link InventoryGuard#checkSwordIdentity} 的分工：
 * <ul>
 *   <li>本类：<b>1 tick 窗口</b>，只看 2 个槽，判据是"引用变了 + 新的是剑"；</li>
 *   <li>InventoryGuard：全背包 41 槽、跨 tick 快照 diff（兜底，能抓移动到其它槽的情况）。</li>
 * </ul>
 * 代价：玩家主动从快捷栏切到另一把第三方剑时会被写回——这是<b>刻意</b>的：
 * 带剑金身要求手里是我方剑，切到对手剑本来就会让免伤失效。闸只留"创造模式/开着容器"。
 */
public final class SlotPinpoint {

    private static final Map<UUID, ItemStack> MAIN = new ConcurrentHashMap<>();
    private static final Map<UUID, ItemStack> OFF = new ConcurrentHashMap<>();
    private static final AtomicLong RESTORED = new AtomicLong();
    private static final AtomicLong ERRORS = new AtomicLong();

    private SlotPinpoint() {
    }

    /** 每 tick 由 {@link InventoryGuard#tick} 调用（服务端）。 */
    public static void tick(Player player) {
        try {
            if (player == null || player.level() == null || player.level().isClientSide()) {
                return;
            }
            UUID id = player.getUUID();
            if (!BaneGuard.protectedNow(player) || !seizable(player)) {
                forget(id);
                return;
            }
            Inventory inv = player.getInventory();
            if (inv == null) {
                return;
            }
            checkMain(player, inv, id);
            checkOff(player, inv, id);
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("SlotPinpoint.tick", t);
        }
    }

    private static void checkMain(Player player, Inventory inv, UUID id) {
        ItemStack cur = inv.getItem(inv.selected);
        ItemStack prev = MAIN.get(id);
        if (prev != null && prev != cur && isOurSword(prev) && isForeignSword(cur)) {
            inv.setItem(inv.selected, prev);
            inv.setChanged();
            sync(player);
            note(player, "主手", cur, prev);
        }
        MAIN.put(id, inv.getItem(inv.selected));
    }

    private static void checkOff(Player player, Inventory inv, UUID id) {
        ItemStack cur = player.getOffhandItem();
        ItemStack prev = OFF.get(id);
        if (prev != null && prev != cur && isOurSword(prev) && isForeignSword(cur)) {
            try {
                inv.offhand.set(0, prev);
                inv.setChanged();
                sync(player);
                note(player, "副手", cur, prev);
            } catch (Throwable t) {
                SilentWatch.note("SlotPinpoint.off", t);
            }
        }
        OFF.put(id, player.getOffhandItem());
    }

    private static void note(Player player, String where, ItemStack fake, ItemStack real) {
        long n = RESTORED.incrementAndGet();
        GuardEvents.reportThrottled("pinpoint:" + where + ":" + fake.getItem(),
                "[修1086 引用校验] " + where + "被原地顶替（" + idOf(fake) + "）⇒ 已写回上一 tick 的我方剑"
                        + "（" + idOf(real) + "，累计 " + n + " 次）");
    }

    /** 闸：创造模式 / 开着容器（搬运物品）时不抢。 */
    private static boolean seizable(Player player) {
        try {
            if (player.isCreative()) {
                return false;
            }
            return player.containerMenu == null || player.containerMenu == player.inventoryMenu;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isOurSword(ItemStack st) {
        try {
            return st != null && !st.isEmpty()
                    && st.getItem() instanceof com.terminalbane.item.BaneSwordItem;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 第三方"剑形物"：非空、不是我方剑、注册名/显示名像剑。
     *
     * <p>刻意不把"空手/镐子/方块"算进来 —— 玩家切工具、丢东西是合法操作，
     * 只有"手里被换成一把剑"才是顶替。
     */
    private static boolean isForeignSword(ItemStack st) {
        try {
            if (st == null || st.isEmpty()) {
                return false;
            }
            if (st.getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                return false;
            }
            String id = String.valueOf(net.minecraftforge.registries.ForgeRegistries.ITEMS
                    .getKey(st.getItem())).toLowerCase(java.util.Locale.ROOT);
            if (id.contains("sword") || id.contains("bane")) {
                return true;
            }
            String name = st.getHoverName().getString();
            return name != null && name.contains("剑");
        } catch (Throwable t) {
            return false;
        }
    }

    private static String idOf(ItemStack st) {
        try {
            return String.valueOf(net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(st.getItem()));
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void sync(Player player) {
        try {
            if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                sp.inventoryMenu.sendAllDataToRemote();
            }
        } catch (Throwable t) {
            SilentWatch.note("SlotPinpoint.sync", t);
        }
    }

    public static void forget(UUID id) {
        if (id == null) {
            return;
        }
        MAIN.remove(id);
        OFF.remove(id);
    }

    public static void forgetAll() {
        MAIN.clear();
        OFF.clear();
    }

    public static String summary() {
        return "引用校验写回=" + RESTORED.get() + (ERRORS.get() > 0L ? "｜异常=" + ERRORS.get() : "");
    }

    public static long restored() {
        return RESTORED.get();
    }
}
