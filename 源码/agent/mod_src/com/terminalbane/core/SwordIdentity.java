package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * 【修341-W9 · 手持剑身份校验】（红队第三轮 W9）
 *
 * <p>推演结论：我方「带剑金身」的判据很强 —— {@code instanceof BaneSwordItem}（类判据），
 * **同名伪造物品根本进不来**（这一点是安全的）。真正的缝在**反方向**：
 * 对手把玩家手里的**真剑换成一把"看起来是剑"的假剑**（同名物品 / 换图标 / 换显示名的普通剑），
 * 占住槽位 ⇒
 * <ul>
 *   <li>我方 {@code instanceof} 判定为 false ⇒ **带剑金身失效**（玩家却看着手里就是剑）；</li>
 *   <li>现有补剑逻辑是「剑**没了**才补」⇒ **槽位被占住时不会补**（这才是致命的）。</li>
 * </ul>
 *
 * <p>刀法（客观判据，不点名任何 mod）：每秒扫一次玩家**主手 / 副手 / 全背包**，凡
 * 「**看起来像剑**」（注册名含 sword / 显示名含「剑」/ 注册名含 bane）但
 * 「**不是** {@code BaneSwordItem}」的堆叠 ⇒ 告警（节流），把这件事变成**可见**。
 *
 * <p>纪律：只告警、不擅自替换（替换会与背包守护/同步链互相干扰；发现异常后由玩家用界面或补剑链处理）。
 */
public final class SwordIdentity {

    private static final AtomicLong ALERTS = new AtomicLong();
    private static volatile long lastScanMs = 0L;
    private static volatile String lastNote = "";

    // ==================================================================================
    // 【车45EW · 修613】打磨：Item 级缓存（杀掉"每秒全背包"的稳态开销）
    // ----------------------------------------------------------------------------------
    // 现场（QoS）：同类反查在「物品上报」里峰值 315ms（每 5s 一次）；而本类**每秒**扫全背包
    // （主手/副手/36 槽），每个非空堆叠都做 `BuiltInRegistries.ITEM.getKey(...)`（反查，重）
    // 且历史上对同一堆叠要查 2 次（id + 修604 复检）＋ `getHoverName()` 组件解析。
    // 修法：Item 是单例 ⇒ ①注册名字符串缓存 ②"无自定义名的默认显示名"缓存（带自定义名的堆叠
    // 才走实时解析）⇒ 稳态每堆叠只剩 2 次 O(1) 查表 + 一个 contains。
    // ==================================================================================
    private static final java.util.concurrent.ConcurrentHashMap<net.minecraft.world.item.Item, String> ID_CACHE =
            new java.util.concurrent.ConcurrentHashMap<net.minecraft.world.item.Item, String>();
    private static final java.util.concurrent.ConcurrentHashMap<net.minecraft.world.item.Item, String> PLAIN_NAME_CACHE =
            new java.util.concurrent.ConcurrentHashMap<net.minecraft.world.item.Item, String>();

    /** 【修613】Item→注册名字符串（`ns:path`；查不到给空串），只解析一次。 */
    private static String itemId(net.minecraft.world.item.Item item) {
        try {
            return ID_CACHE.computeIfAbsent(item, it -> {
                try {
                    net.minecraft.resources.ResourceLocation loc =
                            net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(it);
                    return loc == null ? "" : loc.toString();
                } catch (Throwable t) {
                    return "";
                }
            });
        } catch (Throwable t) {
            return "";
        }
    }

    /** 【修613】Item→默认显示名（无自定义名的堆叠用；带自定义名的堆叠仍走实时解析）。 */
    private static String plainName(net.minecraft.world.item.Item item) {
        try {
            return PLAIN_NAME_CACHE.computeIfAbsent(item, it -> {
                try {
                    return new ItemStack(it).getHoverName().getString();
                } catch (Throwable t) {
                    return "";
                }
            });
        } catch (Throwable t) {
            return "";
        }
    }

    private SwordIdentity() {
    }

    /** 每秒一次（由 BaneGuard 的玩家 tick 驱动调用）。 */
    public static void tick(Player player) {
        try {
            if (player == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            // 【D7 · 2026-10-20】1s → 2s：全背包反查主要是“可见性告警”，2 秒足够；
            //   真被换了剑的瞬间由金身/剑契兜底（不依赖这条告警）。
            if (now - lastScanMs < 2000L) {
                return;
            }
            lastScanMs = now;
            // 【修1085】先算"背包里还有没有我方剑"——主手被第三方剑占据时，这决定是
            //   "玩家自己在切武器"（还有剑 ⇒ 只告警）还是"我方剑被整把换走"（没剑 ⇒ 抢回）。
            boolean hasOur = hasOurSword(player);
            check(player, player.getMainHandItem(), "主手", -1, hasOur);
            check(player, player.getOffhandItem(), "副手", -2, hasOur);
            try {
                net.minecraft.world.entity.player.Inventory inv = player.getInventory();
                int size = inv.getContainerSize();
                for (int i = 0; i < size; i++) {
                    check(player, inv.getItem(i), "背包槽" + i, i, hasOur);
                }
            } catch (Throwable t) {
                SilentWatch.note("SwordIdentity.inv", t);
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordIdentity.tick", t);
        }
    }

    /** 告警累计（可视面用）。 */
    public static long alerts() {
        return ALERTS.get();
    }

    /** 最近一次命中描述。 */
    public static String lastNote() {
        return lastNote;
    }

    /** 一行摘要。 */
    public static String summary() {
        try {
            long n = ALERTS.get();
            if (n == 0L) {
                return "假剑占位=0";
            }
            return "假剑占位=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "假剑占位=?";
        }
    }

    private static void check(Player player, ItemStack st, String where, int slot, boolean hasOur) {
        try {
            if (st == null || st.isEmpty()) {
                return;
            }
            // 【车45EW ·修613】缓存化：Item 级查表（不再每槽 2 次 getKey 反查 + 组件解析）
            final net.minecraft.world.item.Item item = st.getItem();
            final String id = itemId(item);
            final String idLower = id.toLowerCase(java.util.Locale.ROOT);
            String name = "";
            try {
                // 带自定义名的堆叠（改名剑是重点场景）走实时解析；其余用 Item 级默认名缓存
                name = st.hasCustomHoverName() ? String.valueOf(st.getHoverName().getString()) : plainName(item);
            } catch (Throwable ignored) {
            }
            // 【修604 · 插单】零误伤前置（「蛋变剑」根因修复）：
            //   ① 自家命名空间（terminalbane:*）**永不当冒牌剑**——旧判据 contains("bane")
            //      会命中自家 namespace "terminalbane" 本身 ⇒ 自家物品全被当成“冒牌剑”自动换掉；
            //   ② 刷怪蛋（*_spawn_egg）**结构性排除**（蛋永远不是剑）。
            //   【修613】改用缓存的 id 字符串解析（原来这里再查一次 getKey）。
            try {
                int colon = id.indexOf(':');
                if (colon > 0) {
                    if ("terminalbane".equals(id.substring(0, colon))) {
                        return;
                    }
                    if (id.substring(colon + 1).endsWith("_spawn_egg")) {
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
            boolean looksLikeSword = idLower.contains("sword")
                    || name.contains("剑") || idLower.contains("bane");
            if (!looksLikeSword) {
                return;
            }
            if (st.getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                return; // 我方真剑
            }
            // ——【修346-W9 · 修604】判据收窄（零误伤）：自家命名空间/刷怪蛋已在上方提前放行；只有「**冒充我方剑**」才动手：
            //   ① 注册名含 bane（如 bane_sword）② 或显示名与我方剑一致
            boolean impostor = id.toLowerCase(java.util.Locale.ROOT).contains("bane")
                    || (OUR_SWORD_NAME.length() > 0 && name.equals(OUR_SWORD_NAME));
            long n = ALERTS.incrementAndGet();
            lastNote = where + " · " + id;
            if (impostor && BaneConfig.swordIdentityFix) {
                boolean ok = replace(player, st, where, slot);
                GuardEvents.reportThrottled("swidfix:" + id,
                        "[修346-W9 自动换回] " + where + "里是冒充我方剑的冒牌货（" + id + " / " + name
                                + "）⇒ " + (ok ? "已换回真剑" : "换回失败（见游戏日志）") + "（第 " + n + " 次）");
            } else if (!hasOur && (slot == -1 || slot == -2) && BaneConfig.swordIdentitySeize
                    && maySeize(player)) {
                // 【修1085】★持剑抢回★：主手/副手被**第三方真剑**占住 + 背包里连我方剑都没有
                //   ⇒ 这不是"玩家切武器"，是"我方剑被整把换走"。带剑金身的判据是主手/背包里
                //   有 BaneSwordItem，剑被换走 = 免伤/免死/回血全失效（12-03 局实锤：
                //   第三方武器/stars/第三方生物蛋 轮番占主手）。这里把手里那把换成真剑。
                //   闸：maySeize（服务端 + 非容器/非创造）——客户端不动背包（等同步）。
                boolean ok = replace(player, st, where, slot);
                GuardEvents.reportThrottled("swidseize:" + id,
                        "[修1085 持剑抢回] " + where + "被第三方剑占住（" + id + " / " + name
                                + "）且背包已无我方剑 ⇒ " + (ok ? "已抢回真剑" : "抢回失败")
                                + "（第 " + n + " 次）");
            } else {
                // 【修1100】文案纠偏：旧文案对**任何槽位**都说"此时带剑金身不会生效"——
                //   12-03 局玩家主手拿真剑、只是背包槽 5/7 有下界合金剑/帕姆，也刷这句，
                //   61 条告警里绝大多数是误导。只有主手/副手被占才影响金身。
                boolean hand = (slot == -1 || slot == -2);
                String impact = hand
                        ? (hasOur ? "⇒ 占住" + where + "；主手不是真剑 ⇒ 带剑金身不生效（背包里还有真剑，切回即可）"
                                  : "⇒ " + where + "被占且背包已无我方剑 ⇒ 带剑金身不会生效")
                        : "⇒ 只占" + where + "，不影响主手带剑金身";
                GuardEvents.reportThrottled("swid:" + id,
                        "[修341-W9 剑身份] " + where + "里有一把「像剑但不是我们的剑」：" + id
                                + "（名字：" + name + "）⇒ 疑被替换／占位；" + impact
                                + (impostor ? "（冒牌货，但自动换回开关已关）" : "（非冒牌货 ⇒ 只告警，不替换）"));
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordIdentity.check", t);
        }
    }

    /** 我方剑的显示名（首次用到时从真剑物品栈取；用于识别"名字被冒充"的假剑）。 */
    private static volatile String OUR_SWORD_NAME = "";

    /** 【修1085】背包（含双手）里是否还有我方真剑。 */
    private static boolean hasOurSword(Player player) {
        try {
            if (player.getMainHandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                return true;
            }
            if (player.getOffhandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                return true;
            }
            net.minecraft.world.entity.player.Inventory inv = player.getInventory();
            int size = inv.getContainerSize();
            for (int i = 0; i < size; i++) {
                ItemStack s = inv.getItem(i);
                if (s != null && !s.isEmpty()
                        && s.getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordIdentity.hasOur", t);
        }
        return false;
    }

    /** 【修1085】抢回闸：只在服务端动手，且不碰"玩家自己在存/取"的场景（容器/创造）。 */
    private static boolean maySeize(Player player) {
        try {
            if (!(player instanceof net.minecraft.server.level.ServerPlayer sp)) {
                return false; // 客户端不动背包（服务端改完会同步过来）
            }
            return !SwordStashGuard.looksStored(sp);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修346】把冒牌货换成真剑（手持写手持槽，背包按索引写回）。 */
    private static boolean replace(Player player, ItemStack fake, String where, int slot) {
        try {
            ItemStack real = null;
            try {
                real = new ItemStack(com.terminalbane.TerminalBaneMod.BANE_SWORD.get());
            } catch (Throwable t) {
                SilentWatch.note("SwordIdentity.build", t);
            }
            if (real == null || real.isEmpty()) {
                return false;
            }
            if (OUR_SWORD_NAME.length() == 0) {
                try {
                    OUR_SWORD_NAME = real.getHoverName().getString();
                } catch (Throwable ignored) {
                }
            }
            if (slot == -1) {
                player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, real);
            } else if (slot == -2) {
                player.setItemInHand(net.minecraft.world.InteractionHand.OFF_HAND, real);
            } else {
                player.getInventory().setItem(slot, real);
            }
            // 【修 · 2026-10-18】换回后同步客户端（否则客户端仍显示冒牌剑）
            try {
                player.inventoryMenu.broadcastChanges();
            } catch (Throwable ignored) {
                /* 允许：同步失败不影响换回本身 */
            }
            GuardEvents.reportThrottled("swidrepl:" + slot,
                    "[修346-W9 自动换回] 已把 " + where + " 的冒牌剑替换为真剑");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SwordIdentity.replace", t);
            return false;
        }
    }
}