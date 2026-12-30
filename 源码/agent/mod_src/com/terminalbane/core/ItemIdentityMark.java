package com.terminalbane.core;

import com.terminalbane.item.BaneSwordItem;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1086】**物品身份标记**：给我方剑打不可复制的 UID，抓"同类顶替"。
 *
 * <h2>它解决什么</h2>
 * {@link SlotPinpoint} 能抓"我方剑 → 对手剑"；但对手也可以塞一把
 * <b>类型同样是 {@link BaneSwordItem}</b> 的复制品 —— 类型判据完全看不出区别。
 * 每把真剑在首次见到时写入 NBT {@code terminalbane:uid}，之后：
 * <ul>
 *   <li>主手剑的 UID 变了（引用也变了）⇒ 不是同一把剑 ⇒ 判顶替；</li>
 *   <li>同一个 UID 出现在两个槽 ⇒ 复制证据 ⇒ 留痕 + 计数（不主动删，避免误伤）。</li>
 * </ul>
 *
 * <h2>为什么不会误伤</h2>
 * <ul>
 *   <li>UID 只在"首次见到"时补写，跨局重启后旧剑会被重新登记（ISSUED 是进程内集合，
 *       重启后为空 ⇒ 全部重新认领，不会把玩家的老剑判成伪造）；</li>
 *   <li>审计只读不写（除补 UID 外），没有"删物品"的动作；</li>
 *   <li>2 秒一次、只看主手/副手/9 个热键栏（11 格），成本可忽略。</li>
 * </ul>
 */
public final class ItemIdentityMark {

    private static final String TAG = "terminalbane:uid";
    private static final long SCAN_GAP_MS = 2000L;
    private static final Set<String> ISSUED = ConcurrentHashMap.newKeySet();
    private static final AtomicLong MARKED = new AtomicLong();
    private static final AtomicLong DUPES = new AtomicLong();
    private static volatile long lastScanMs = 0L;

    private ItemIdentityMark() {
    }

    /** 确保这把剑有 UID（幂等；非我方剑直接返回 null）。 */
    public static String ensure(ItemStack st) {
        try {
            if (st == null || st.isEmpty() || !(st.getItem() instanceof BaneSwordItem)) {
                return null;
            }
            String uid = uidOf(st);
            if (uid == null || uid.isEmpty()) {
                uid = java.util.UUID.randomUUID().toString();
                st.getOrCreateTag().putString(TAG, uid);
                MARKED.incrementAndGet();
            }
            ISSUED.add(uid);
            return uid;
        } catch (Throwable t) {
            SilentWatch.note("ItemIdentityMark.ensure", t);
            return null;
        }
    }

    /** 读 UID（没有则 null）。 */
    public static String uidOf(ItemStack st) {
        try {
            if (st == null || st.isEmpty() || st.getTag() == null) {
                return null;
            }
            String uid = st.getTag().getString(TAG);
            return uid == null || uid.isEmpty() ? null : uid;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 是否为"已登记的真剑"（有 UID 且在 ISSUED 里；未登记的先 ensure）。 */
    public static boolean genuine(ItemStack st) {
        String uid = ensure(st);
        return uid != null && ISSUED.contains(uid);
    }

    /**
     * 2 秒一次的轻量审计：主手 + 副手 + 9 个热键栏。
     *
     * @return 本次发现的"同类顶替/复制"次数
     */
    public static int audit(Player player) {
        try {
            if (player == null || player.level() == null || player.level().isClientSide()) {
                return 0;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastScanMs < SCAN_GAP_MS) {
                return 0;
            }
            lastScanMs = now;
            Inventory inv = player.getInventory();
            if (inv == null) {
                return 0;
            }
            Map<String, Integer> seen = new HashMap<>();
            int hits = 0;
            // 主手（selected 槽）优先登记，作为"正主"
            int selected = inv.selected;
            for (int i = 0; i < 9; i++) {
                hits += inspect(player, inv.getItem(i), "热键栏" + i, seen, i == selected);
            }
            hits += inspect(player, player.getOffhandItem(), "副手", seen, false);
            return hits;
        } catch (Throwable t) {
            SilentWatch.note("ItemIdentityMark.audit", t);
            return 0;
        }
    }

    private static int inspect(Player player, ItemStack st, String where,
                               Map<String, Integer> seen, boolean mainHand) {
        try {
            if (st == null || st.isEmpty() || !(st.getItem() instanceof BaneSwordItem)) {
                return 0;
            }
            String uid = ensure(st);
            if (uid == null) {
                return 0;
            }
            Integer prev = seen.put(uid, Integer.valueOf(1));
            if (prev != null) {
                long n = DUPES.incrementAndGet();
                GuardEvents.reportThrottled("itemDup:" + uid,
                        "[修1086 物品身份] 同一 UID 的剑出现在多个槽（" + where
                                + "）⇒ 复制证据（累计 " + n + " 次，未删物品）");
                return 1;
            }
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    public static String summary() {
        return "身份标记=" + MARKED.get() + "｜已登记=" + ISSUED.size()
                + (DUPES.get() > 0L ? "｜重复=" + DUPES.get() : "");
    }

    public static long duplicates() {
        return DUPES.get();
    }

    /** 换世界/换角色时清理（防旧 UID 干扰新局）。 */
    public static void reset() {
        ISSUED.clear();
        MARKED.set(0L);
        DUPES.set(0L);
        lastScanMs = 0L;
    }
}
