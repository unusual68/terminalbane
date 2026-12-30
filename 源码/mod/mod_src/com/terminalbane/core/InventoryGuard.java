package com.terminalbane.core;

import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;

/**
 * 防清包。
 * <p>
 * 目标 BOSS 的 {@code lambda$baseTick$0(Player)} 会：
 * <ol>
 *   <li>把 {@code player.inventory.items}（以及护甲/副手那两个列表）替换成它自己的
 *       {@code NonNullList} 子类——那个类的 {@code add/addAll} 全是空操作，物品再也放不回去；</li>
 *   <li>{@code clear()} 清光内容；</li>
 *   <li>然后 {@code while (isGodWorld) { ... wait(50); }} —— 50ms 一轮，永不退出。</li>
 * </ol>
 * 本类做两件事：
 * <ul>
 *   <li><b>兜底</b>：每 tick 记录背包快照，一旦发现列表被掉包或一次性掉太多物品，立刻还原并把列表修回正常。</li>
 *   <li>配合 mixin 直接取消那个死循环（见 {@code 第三方终端实体Mixin}）。</li>
 * </ul>
 */
public final class InventoryGuard {

    /** 原版 Inventory 容量：36 主背包 + 4 护甲 + 1 副手。 */
    private static final int TOTAL_SLOTS = 41;
    /** 至少要有这么多物品才认为"被清包"（避免误伤正常消耗）。 */
    private static final int MIN_ITEMS_TO_GUARD = 3;
    private static final long MESSAGE_COOLDOWN_MS = 5000L;

    /**
     * 第31轮修12：**去掉针对化** —— 不再匹配任何"对方类名前缀"。
     * 判定改为「来源」：只要 {@code Inventory} 里的 {@code NonNullList} 字段不是原版
     * {@code NonNullList} 本体（= 被换成了第三方子类），就按「被掉包」处理。
     */
    private static boolean isHijackedList(Object value) {
        return value != null && value.getClass() != NonNullList.class;
    }

    private static final Map<UUID, ItemStack[]> SNAPSHOTS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<UUID, Long> SNAPSHOT_EPOCHS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_MESSAGE = new java.util.concurrent.ConcurrentHashMap<>();
    /** 每名玩家最近的 level 身份；一名玩家换维度不能清掉其他玩家的库存基线。 */
    private static final Map<UUID, Object> LEVELS = new java.util.concurrent.ConcurrentHashMap<>();

    private InventoryGuard() {
    }

    // ------------------------------------------------------------------ 【P0 · 2026-10-19】容器开/关打点
    //   补剑链（SwordGuard / BaneGuard.refillTick）靠“最近动过容器 ⇒ 剑可能被正常存起来了”防复制。
    //   只靠 tick 轮询会漏掉“秒开秒关”的竞态；容器事件不看轮询节奏，能补上这个窗口。

    @SubscribeEvent
    public static void onContainerOpen(net.minecraftforge.event.entity.player.PlayerContainerEvent.Open event) {
        SwordStashGuard.noteContainer(event.getEntity());
    }

    @SubscribeEvent
    public static void onContainerClose(net.minecraftforge.event.entity.player.PlayerContainerEvent.Close event) {
        SwordStashGuard.noteContainer(event.getEntity());
    }

    /** 防清包总开关（留给以后做配置项）。 */
    public static boolean protectionEnabled() {
        return true;
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        // 【2026-10-21 · 评审 P0-1】安全/研究档：不拨选中槽、不还原背包（只记账“被模式跳过”）。
        if (ModeGate.skip("InventoryGuard")) {
            return;
        }
        // 第31轮修1：防清包 = 代码对抗组（默认开）
        // 【第32轮修147】开关统一：与 mixin 侧一致（invGuard 可关）。
        if (!DefenseSeal.invGuard()) {
            return;
        }
        Player player = event.player;
        if (player == null) {
            return;
        }
        // 【修388】手持对账：**双端都要跑**（客户端侧也要拨正选中槽，玩家才立刻看得到手上的剑）
        try {
            HandSwordGuard.tick(player);
        } catch (Throwable ignored) {
        }
        try {
            tick(player);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修384 主攻】进世界时清空**所有**跨局静态缓存（治「手上没有剑 / 幽灵剑」）。
     *
     * <p><b>实机铁证（2026-09-26 局 · 世界119）</b>：全新世界进世界 13 秒后
     * <pre>
     * [修260 剑槽] 变动：初见→-1（无剑）
     * [修260 剑槽] 变动：-1→0（无剑→快捷栏0）
     * [修263 双端对账] 不同步 1 槽（0: 服务端=空 / 客户端=terminalbane:bane_sword；）→ 服务端为准补写客户端副本
     * </pre>
     * <b>根因</b>：{@code SNAPSHOTS} 是 **static**，同一 JVM 里换世界不清 ⇒ 上一局的背包快照（≥3 件、含剑）
     * 被当成本世界状态；本世界背包是空的 ⇒ 第 135 行的整包判据
     * （{@code before>=3 && now*4<=before}）成立 ⇒ {@link #restore} 把**上一局的背包整包写回**
     * ⇒ 凭空出现一把剑（客户端/服务端不同步）⇒ 又被【修263】双端对账抹掉。两条我方链互搏，
     * 玩家看到的就是「手上有剑又没剑 / 手上没有剑」。
     *
     * <p>修法：进/退世界都清空（{@link SwordGuard}、{@link SlotRollback}、{@link AbilityBaseline}
     * 同族静态记忆一并清）。另在 {@link #tick} 里对「level 变了」做兜底自清。
     */
    /** 生命周期协调器使用：只清掉一个玩家的库存/双端对账缓存，不影响其他在线玩家。 */
    public static void forgetPlayer(UUID id) {
        if (id == null) {
            return;
        }
        LEVELS.remove(id);
        SNAPSHOTS.remove(id);
        SNAPSHOT_EPOCHS.remove(id);
        LAST_MESSAGE.remove(id);
        SWORD_SLOTS.remove(id);
        DUAL_LAST.remove(id);
        DUAL_THROTTLE.remove("dual:" + id);
        SwordGuard.forget(id);
        SlotRollback.forget(id);
        SwordStashGuard.forget(id);
        AbilityBaseline.forget(id);
        ContainerObjectGuard.reset(id);
    }

    /** 【修384】清空所有跨局静态缓存（换世界/换局/登出都调）。 */
    public static void forgetAll() {
        try {
            LEVELS.clear();
            SNAPSHOTS.clear();
            SNAPSHOT_EPOCHS.clear();
            LAST_MESSAGE.clear();
            SWORD_SLOTS.clear();
            DUAL_LAST.clear();
            DUAL_THROTTLE.clear();
        } catch (Throwable ignored) {
        }
        try {
            SwordGuard.forgetAll();
            SlotRollback.forgetAll();
            AbilityBaseline.forgetAll();
        } catch (Throwable ignored) {
        }
    }

    private static void tick(Player player) {
        Inventory inventory = player.getInventory();
        if (inventory == null) {
            return;
        }
        // 【修384】客户端侧**只做只读探针**：绝不写背包。
        // 客户端 Inventory 只是显示副本（服务端才是真相，服务端会 sendAllDataToRemote 同步过来）；
        // 在客户端 restore/骤变补写 = 造出「服务端没有、客户端有」的幽灵物品 ⇒ 与【修263】双端对账互搏。
        try {
            if (player.level() != null && player.level().isClientSide()) {
                checkSwordPlacement(player, inventory);
                return;
            }
        } catch (Throwable ignored) {
        }
        UUID id = player.getUUID();
        // 换世界/维度只失效当前玩家基线；绝不能清其他在线玩家的快照。
        try {
            Object level = player.level();
            Object previous = LEVELS.put(id, level);
            if (level != null && previous != null && level != previous) {
                putSnapshot(id, player, capture(inventory));
                return;
            }
        } catch (Throwable t) {
            SilentWatch.note("InventoryGuard.level", t);
        }
        // 【审查 P0-1】★死亡期间绝不还原、并立刻清快照★：
        //   死亡会触发 dropAll 清空背包，而 SNAPSHOTS 只在登录/换世界清 ⇒ 重生后整包回写 =
        //   "地上掉落仍在 + 背包被写回" = **物品复制**。这里以 isDeadOrDying/血量 0 为判据，
        //   同时清掉快照（重生后第一帧会重新建立基线）。
        try {
            if (player.isDeadOrDying() || player.getHealth() <= 0.0F) {
                SNAPSHOTS.remove(id);
                return;
            }
        } catch (Throwable t) {
            SilentWatch.note("InventoryGuard.dead", t);
        }
        ItemStack[] snapshot = SNAPSHOTS.get(id);
        long epoch = PlayerLifecycleCoordinator.epoch(id);
        Long snapshotEpoch = SNAPSHOT_EPOCHS.get(id);
        if (snapshot != null && snapshotEpoch != null && snapshotEpoch.longValue() != epoch) {
            SNAPSHOTS.remove(id);
            snapshot = null;
        }
        if (snapshot == null) {
            putSnapshot(id, player, capture(inventory));
            return;
        }

        // 【修1086 主攻】主/副手引用身份校验（O(2)/tick）：我方剑被原地顶替 ⇒ 当 tick 写回。
        //   与下面的全背包快照 diff 分工：这里抓"1 tick 内换掉"，那里抓"移到别的槽"。
        if (BaneConfig.slotPinpoint) {
            try {
                SlotPinpoint.tick(player);
            } catch (Throwable t) {
                SilentWatch.note("InventoryGuard.pinpoint", t);
            }
        }
        // 【修1086】物品身份审计（2s 节流）：UID 补登记 + 同 UID 多槽的复制证据。
        try {
            ItemIdentityMark.audit(player);
        } catch (Throwable ignored) {
            /* 允许：审计失败不影响守护 */
        }

        // 【修260 主攻】剑槽探针+落点矫正（先于骤变判据——不被 checkSuddenChange 短路）
        checkSwordPlacement(player, inventory);

        // 【修263 主攻】双端对账+强制重同步（治「GUI 有剑/HUD 快捷栏空」——服务端与客户端副本不同步）
        checkDualSync(player, inventory);

        boolean hijacked = hasHijackedList(inventory);
        int before = countItems(snapshot);
        int now = countItems(inventory);

        // 【第32轮修147】误伤守卫（治"背包拿不了东西"）：
        //   ① 玩家正开着别的容器（箱子/漏斗…）= 在搬运 → 物品变少是正常操作；
        //   ② 玩家附近地上有"快照里的物品" = 刚在丢弃 → 物品变少是正常操作；
        // 只有"物品凭空消失"（两条都不成立）才按清包还原。
        boolean moving = false;
        try {
            // 【第32轮修147】创造模式：丢/删物品是常规操作 → 一律按"正常操作"豁免
            moving = player.isCreative()
                    || (player.containerMenu != null && player.containerMenu != player.inventoryMenu);
        } catch (Throwable ignored) {
        }
        if (!moving) {
            moving = anySnapshotItemNearby(player, snapshot);
        }

        // 【第32轮修252】带剑玩家（含 10 秒宽限）**豁免误伤守卫**：身上有剑还一次掉 3/4 背包 = 一定是被打
        //（第三方模组的「死亡物品」清包实战：它不走 Inventory.clear() ⇒ guardClear 不响，
        //  快照兜底又被 moving 豁免放行 ⇒ 背包被清光。带剑者暴减直接还原，不吃 moving 豁免）。
        boolean baneProtected = com.terminalbane.core.BaneGuard.protectedNow(player);
        if (hijacked || (before >= MIN_ITEMS_TO_GUARD && now * 4 <= before && (baneProtected || !moving))) {
            repairLists(inventory);
            restore(inventory, snapshot);
            // 【修260 顺带】restore 后强制客户端同步（修259 注释承诺但代码漏了——幽灵显示口子）
            try {
                if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                    sp.inventoryMenu.sendAllDataToRemote();
                }
            } catch (Throwable ignored) {
            }
            notifyPlayer(player);
            putSnapshot(id, player, capture(inventory));
            return;
        }

        // 【修259 主攻】槽位骤变还原（治「创造拿剑被吃/被清包」）：
        // 有剑者的背包突然丢 ≥3 槽 ⇒ 必是被打（guardClear 没拦到=走了绕过 clear 的路径）⇒ 只补丢失槽+同步客户端
        if (checkSuddenChange(player, inventory, snapshot)) {
            putSnapshot(id, player, capture(inventory));
            return;
        }
        // 【修1084】剑身份对账（治「我方剑被原地换成对手剑」——12-02 局实锤：槽0 bane_sword→外部模组_lite）
        if (checkSwordIdentity(player, inventory, snapshot)) {
            putSnapshot(id, player, capture(inventory));
            return;
        }
        if (before != now) {
            putSnapshot(id, player, capture(inventory));
        }
    }

    /**
     * 【修259】槽位骤变还原（1 tick 响应）：
     * <ul>
     * <li>触发条件：{@link BaneGuard#protectedNow}（手持/背包有剑=明示保护）+ 骤丢 ≥3 非空槽；
     * 创造模式也照触发（修147 的 creative 豁免不再拦骤变还原——只拦逐槽误伤回滚）。</li>
     * <li>动作：<b>只补丢失槽</b>（snapshot 有→当前空），<b>绝不覆盖新增槽</b>（防我方快照吃掉刚拿的剑
     * ——「创造拿剑 Buff 出了剑没出」的误伤嫌疑就在旧 restore 整包覆盖上）+ 服务端 setChanged +
     * {@code sendAllDataToRemote()} <b>强制客户端槽位同步</b>（Buff 有了剑不见=显示不同步的刀口）。</li>
     * </ul>
     */
    /**
     * 【修1084】剑身份对账（治「我方剑被原地换成对手剑」）：
     * <ul>
     * <li>12-02 局实锤：槽0 的 bane_sword 被原地换成 外部模组_lite —— 槽位**非空**、总数**不变**，
     * 修259 骤变还原（只补"变空的槽"）与修147 数量对账（只看总量）全都无感。</li>
     * <li>判据：快照槽 i 是我方剑 && 当前槽非空 && **不是**我方剑 ⇒ 用快照复原该槽（顶替物就地清掉）。</li>
     * <li>闸：{@code protectedNow}（有剑才护）+ {@code reportThrottled}（留证节流）。玩家合法操作里
     * 只有 GUI 悬停数字键换物能造成同形态变化（极罕见），复原 + 留证可接受。</li>
     * </ul>
     */
    private static boolean checkSwordIdentity(Player player, Inventory inventory, ItemStack[] snapshot) {
        try {
            if (snapshot == null || !com.terminalbane.core.BaneGuard.protectedNow(player)) {
                return false;
            }
            int size = Math.min(snapshot.length, inventory.getContainerSize());
            boolean restored = false;
            for (int i = 0; i < size; i++) {
                ItemStack old = snapshot[i];
                if (!isOurSword(old)) {
                    continue;
                }
                ItemStack cur = null;
                try {
                    cur = inventory.getItem(i);
                } catch (Throwable ignored) {
                }
                if (cur == null || cur.isEmpty() || isOurSword(cur)) {
                    continue; // 空槽（修259 管）/仍是我方剑 ⇒ 不动
                }
                try {
                    inventory.setItem(i, old.copy());
                    restored = true;
                } catch (Throwable ignored) {
                }
            }
            if (!restored) {
                return false;
            }
            try {
                inventory.setChanged();
            } catch (Throwable ignored) {
            }
            try {
                if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                    sp.inventoryMenu.sendAllDataToRemote(); // 强制客户端槽位同步（防幽灵显示）
                }
            } catch (Throwable ignored) {
            }
            GuardEvents.reportThrottled("slot:swordId",
                    "[修1084 剑身份对账] 我方剑槽被原地顶替 ⇒ 已用快照复原（顶替物清掉）｜玩家="
                            + player.getName().getString());
            return true;
        } catch (Throwable t) {
            SilentWatch.note("InventoryGuard.swordIdentity", t);
            return false;
        }
    }

    /** 我方剑判定（注册名判据；ItemStack 子类/包装不影响）。 */
    private static boolean isOurSword(ItemStack st) {
        try {
            return st != null && !st.isEmpty()
                    && "terminalbane:bane_sword".equals(String.valueOf(
                            net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem())));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean checkSuddenChange(Player player, Inventory inventory, ItemStack[] snapshot) {
        try {
            if (snapshot == null || !com.terminalbane.core.BaneGuard.protectedNow(player)) {
                return false;
            }
            int size = Math.min(snapshot.length, inventory.getContainerSize());
            java.util.List<Integer> lost = new java.util.ArrayList<Integer>();
            for (int i = 0; i < size; i++) {
                ItemStack old = snapshot[i];
                if (old == null || old.isEmpty()) {
                    continue;
                }
                ItemStack cur = null;
                try {
                    cur = inventory.getItem(i);
                } catch (Throwable ignored) {
                }
                if (cur == null || cur.isEmpty()) {
                    lost.add(Integer.valueOf(i));
                }
            }
            // 【修261】阈值分档：有剑者 ≥2 槽骤丢即补（单槽变空仍豁免——防吃食物/丢 1 物被误补刷物品）；
            // ≥3 全员照旧。时序删去背包手术（对手模组 TimeStopHooks 冻 tick 内经 FieldHandler/Unsafe 直写
            // NonNullList ⇒ 不走 clear()/setItem() ⇒ 前置防线哑火）无法拦截反射直写——诚实边界：
            // 只能**事后对账补回**，本方法就是那把对账刀。留证带丢失槽清单（看挤占/清包模式）。
            // 入口已闸 protectedNow（有剑才进本方法）⇒ 这里必是有剑者，阈值恒 2（修261 跨作用域笔误修正）
            int threshold = 2;
            if (lost.size() < threshold) {
                return false;
            }
            StringBuilder lostSb = new StringBuilder();
            for (Integer li : lost) {
                if (lostSb.length() < 60) {
                    lostSb.append(li.intValue()).append(' ');
                }
            }
            for (Integer i : lost) {
                try {
                    inventory.setItem(i.intValue(), snapshot[i.intValue()].copy());
                } catch (Throwable ignored) {
                }
            }
            try {
                inventory.setChanged();
            } catch (Throwable ignored) {
            }
            try {
                if (player instanceof net.minecraft.server.level.ServerPlayer sp) {
                    sp.inventoryMenu.sendAllDataToRemote(); // 强制客户端槽位同步（Buff 有剑不见=显示不同步）
                }
            } catch (Throwable ignored) {
            }
            GuardEvents.reportThrottled("slot:sudden",
                    "[修259/261] 槽位骤变还原：骤丢 " + lost.size() + " 槽（丢失槽：" + lostSb.toString().trim()
                            + "）→ 已补回+强制客户端同步（时序删去背包手术/绕 clear() 的对账刀）");
            GuardPulse.beat(GuardPulse.RECON);
            return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【修260】剑槽跟踪表：UUID → 剑所在槽位号（-1=无剑），探针用。 */
    private static final Map<UUID, Integer> SWORD_SLOTS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 【修260 主攻】剑槽探针 + 落点矫正（治「创造拿剑 Buff 出了剑掉进主背包不进快捷栏」
     * ——篡改型Boss死亡物品过背包挤占快捷栏的现场）：
     * <ul>
     * <li><b>探针</b>：跟踪 bane_sword 槽位号，任何挪移/消失即留证「剑槽变动：0→12（快捷栏0→主背包12）」，
     * 消失时附背包非空槽摘要（看是不是被死亡物品挤/清）。</li>
     * <li><b>落点矫正</b>：剑<b>新落进</b>背包（>8）⇒ 与选中槽交换回快捷栏 + 强制客户端同步。
     * 只在变动瞬间矫正（剑在背包稳态不动它——不跟玩家刻意存放对着干）。</li>
     * </ul>
     */
    private static void checkSwordPlacement(Player player, Inventory inventory) {
        try {
            UUID id = player.getUUID();
            int size = slots(inventory);
            int swordSlot = -1;
            for (int i = 0; i < size; i++) {
                ItemStack st = inventory.getItem(i);
                if (st != null && !st.isEmpty() && "terminalbane:bane_sword".equals(
                        net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()).toString())) {
                    swordSlot = i;
                    break;
                }
            }
            Integer prev = SWORD_SLOTS.get(id);
            if (prev == null || prev.intValue() != swordSlot) {
                GuardEvents.reportThrottled("slot:sword",
                        "[修260 剑槽] 变动：" + (prev == null ? "初见" : String.valueOf(prev)) + "→" + swordSlot
                                + "（" + (prev == null ? "" : slotLabel(prev.intValue()) + "→") + slotLabel(swordSlot) + "）"
                                + (swordSlot < 0 ? "｜消失现场：" + brief(inventory) : ""));
                SWORD_SLOTS.put(id, Integer.valueOf(swordSlot));
                // 落点矫正：剑新落进背包（>8）且没开着别的容器 ⇒ 与选中槽交换回快捷栏
                boolean busy = player.containerMenu != null && player.containerMenu != player.inventoryMenu;
                if (swordSlot > 8 && !busy && player instanceof net.minecraft.server.level.ServerPlayer sp) {
                    int sel = inventory.selected;
                    if (sel < 0 || sel > 8) {
                        sel = 0;
                    }
                    ItemStack sword = inventory.getItem(swordSlot).copy();
                    ItemStack swapped = inventory.getItem(sel).copy();
                    inventory.setItem(sel, sword);
                    inventory.setItem(swordSlot, swapped.isEmpty() ? ItemStack.EMPTY : swapped);
                    inventory.setChanged();
                    sp.inventoryMenu.sendAllDataToRemote();
                    GuardPulse.beat(GuardPulse.SWORD_FIX);
                    GuardEvents.reportThrottled("slot:swordfix",
                            "[修260 落点矫正] 剑落进" + slotLabel(swordSlot) + "（不进快捷栏）→ 已与" + slotLabel(sel)
                                    + "交换归位快捷栏 + 强制客户端同步（死亡物品挤占快捷栏的兜底铁律）");
                    SWORD_SLOTS.put(id, Integer.valueOf(sel));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修263】双端对账上一轮状态：UUID → 上轮对账槽位摘要（防重复触发刷屏）。 */
    private static final Map<UUID, String> DUAL_LAST = new java.util.concurrent.ConcurrentHashMap<>();
    /** 【修263】双端对账节流时间戳（String 键=dual:UUID——LAST_MESSAGE 是 UUID 键，不混用）。 */
    private static final Map<String, Long> DUAL_THROTTLE = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 【修263 主攻】双端对账 + 强制重同步（治「GUI 有剑/HUD 快捷栏空」显示不同步——实锤现场：
     * GUI 快捷栏行=服务端菜单数据有剑、HUD/手上=客户端副本全空、Buff 在跳）：
     * <ul>
     * <li><b>对账</b>：服务端 Inventory 与客户端副本（单机同 JVM ⇒ {@code Minecraft.getInstance().player.getInventory()}
     * 直接读得到）逐槽比对，不一致即留证「slotN: 服务端=X / 客户端=Y」。</li>
     * <li><b>强制重同步</b>：{@code sendAllDataToRemote} 重发 + <b>直接补写客户端副本</b>
     * （服务端为准逐槽覆盖；对手模组时序删去窗口吃掉同步包也兜得住）。</li>
     * <li>节流：同一玩家 2 秒一轮；状态摘要不变不重触发（防刷屏）。</li>
     * </ul>
     */
    /**
     * 【修1126】"服务端空 / 客户端有第三方物品"不再算差异、更不会从客户端副本抹掉。
     * 单机集成服的 ServerPlayer 与 LocalPlayer 是两个 Inventory 实例，创造菜单/快捷栏
     * 拿东西时客户端先写、服务端下一包才同步。旧代码把这个窗口里的第三方剑当幽灵删掉，
     * 表现为"拿过我方剑后，再拿其他剑会消失"（12-09 局 13 条实锤）。
     * 修法：只有 {@code terminalbane:*} 的幽灵才删（对手伪造我方剑骗金身的攻击面保留），
     * 第三方交给原版同步包。
     */
    /** 客户端本地玩家；专用服/拿不到时返回 null（反射，避免 core 符号引用 client 包）。 */
    private static Player clientPlayerOrNull() {
        try {
            // 【修784】原单名反射在 SRG 下恒 null（防清包的客户端半边因此一直空转）。
            Object p = ClientReflect.player();
            return p instanceof Player ? (Player) p : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void checkDualSync(Player player, Inventory inventory) {
        try {
            if (!(player instanceof net.minecraft.server.level.ServerPlayer sp)) {
                return;
            }
            UUID id = player.getUUID();
            long now = TrustedClock.monoMillis();
            Long last = DUAL_THROTTLE.get("dual:" + id);
            if (last != null && now - last < 2_000L) {
                return;
            }
            // 取客户端副本（单机：Minecraft.getInstance().player 与服务端 player 是同一实体对象——
            // 这里取它的意义在于"双端独立 Inventory 实例"的多人场景；单机下退化为同一引用 ⇒ 恒同步。
            // ⇒ 真正的口子在「客户端 Inventory 被第三方掉包/代理」：hasHijackedList 的客户端侧补刀在下一段）
            // 【2026-10-21 · 评审 P1-3】不能直接写 Minecraft.getInstance().player：
            //   InventoryGuard 在 DEDICATED_SERVER 也会注册，类验证期会把 Minecraft/LocalPlayer 拉进来
            //   ⇒ Forge RuntimeDistCleaner 报错、监听器注册失败。改反射；拿不到就按“无客户端副本”。
            Player cplayer = clientPlayerOrNull();
            // ① 客户端侧 NonNullList 掉包检测（修 EntityListHandler.recreateProxy 同族：客户端副本被代理值掉包）
            if (cplayer != null) {
                Inventory cinv = cplayer.getInventory();
                if (cinv != null && hasHijackedList(cinv)) {
                    repairLists(cinv);
                    GuardPulse.beat(GuardPulse.DUAL_FIX);
                    GuardEvents.reportThrottled("dual:client",
                            "[修263 双端对账] 客户端 Inventory 列表被掉包（NonNullList 子类/代理值）→ 已修回原版列表（EntityListHandler.recreateProxy 同族封堵）");
                }
            }
            // ② 服务端 vs 客户端逐槽对账（同一实体引用时跳过——单机正常态）
            if (cplayer == player) {
                return;
            }
            Inventory cinv = cplayer == null ? null : cplayer.getInventory();
            if (cinv == null) {
                return;
            }
            int size = slots(inventory);
            StringBuilder diff = new StringBuilder();
            int ndiff = 0;
            for (int i = 0; i < size && diff.length() < 120; i++) {
                ItemStack s = inventory.getItem(i);
                ItemStack c = cinv.getItem(i);
                String sn = s == null || s.isEmpty() ? "空"
                        : net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
                String cn = c == null || c.isEmpty() ? "空"
                        : net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(c.getItem()).toString();
                if (!sn.equals(cn)) {
                    // 【修1126】★"服务端空 / 客户端有第三方物品"不算差异★
                    //   单机集成服里 ServerPlayer 与 LocalPlayer 是**两个 Inventory 实例**：
                    //   从创造菜单/快捷栏拿一件第三方物品，客户端先写、服务端由
                    //   ServerboundSetCreativeModeSlot/ContainerClick 下一包才同步。
                    //   这个窗口里旧代码把客户端那件当成"幽灵"抹掉 ⇒ 玩家看到
                    //   "拿过我方剑后，再拿其他剑会消失"（2026-12-09 局 13 条实锤：
                    //   forced_death / health_return_lock / 第三方武器）。
                    //   ★只认我方物品（terminalbane:*）的幽灵★：对手伪造 bane_sword 骗持剑金身
                    //   的攻击面照旧封死；第三方物品一律交给原版同步包，我们这里不碰。
                    if ("空".equals(sn) && c != null && !c.isEmpty() && !isOursItem(c)) {
                        continue;
                    }
                    ndiff++;
                    diff.append(i).append(": 服务端=").append(sn).append(" / 客户端=").append(cn).append("；");
                }
            }
            if (ndiff == 0) {
                DUAL_LAST.remove(id);
                return;
            }
            String sig = ndiff + "|" + diff;
            if (sig.equals(DUAL_LAST.get(id))) {
                return; // 同型不同步 2s 后再来一轮（防刷屏）
            }
            DUAL_LAST.put(id, sig);
            DUAL_THROTTLE.put("dual:" + id, now);
            // ③ 强制重同步：sendAllDataToRemote + 服务端为准逐槽补写客户端副本
            try {
                sp.inventoryMenu.sendAllDataToRemote();
            } catch (Throwable ignored) {
            }
            int fixed = 0;
            int skipped = 0;
            for (int i = 0; i < size; i++) {
                ItemStack s = inventory.getItem(i);
                ItemStack target = s == null ? ItemStack.EMPTY : s.copy();
                ItemStack c = cinv.getItem(i);
                boolean clientEmpty = c == null || c.isEmpty();
                boolean same = (target.isEmpty() && clientEmpty)
                        || (c != null && !c.isEmpty() && ItemStack.isSameItemSameTags(c, target));
                if (same) {
                    continue;
                }
                // 【修1006 + 修1126】只碰我方物品。三档：
                //   ① 服务端空、客户端有 ⇒ **只删我方物品的幽灵**（修1126：
                //      第三方物品是集成服正常同步窗口，不是幽灵，跳过后等原版包，绝不抹掉）；
                //   ② 服务端有、客户端空 ⇒ **不补写**，交给上面那句 sendAllDataToRemote 走原版同步
                //      （11-28 23:32 局就是这里把第三方模组的死亡物品塞进客户端背包，
                //       9 秒后它的 inventoryTick 调 native OverlayRenderer.loadImage 把 Render thread 崩了）；
                //   ③ 两边都有但不同 ⇒ 只有当其中一边是我们自己的物品时才替换，第三方一律等原版同步。
                if (target.isEmpty()) {
                    // 【修1126】第一档收紧：只有"客户端持有我方物品而服务端没有"才是真幽灵。
                    //   第三方物品（武器 / 刷怪蛋…）
                    //   一律跳过——这正是"再拿其他剑会消失"的根因。
                    if (!isOursItem(c)) {
                        skipped++;
                        continue;
                    }
                    /* ① 删幽灵：继续走下面的 setItem(EMPTY) */
                } else if (clientEmpty) {
                    skipped++;
                    continue;
                } else if (!isOursItem(c) && !isOursItem(target)) {
                    skipped++;
                    continue;
                }
                try {
                    cinv.setItem(i, target);
                    fixed++;
                } catch (Throwable ignored) {
                }
            }
            if (fixed > 0) {
                try {
                    cinv.setChanged();
                } catch (Throwable ignored) {
                }
                GuardPulse.beat(GuardPulse.DUAL_FIX);
                GuardEvents.reportThrottled("dual:fix",
                        "[修263 双端对账] 不同步 " + ndiff + " 槽（" + diff.toString().trim()
                                + "）→ 已 sendAllDataToRemote + 服务端为准补写客户端副本 " + fixed + " 槽（GUI 有剑/HUD 空的刀口）"
                                + (skipped > 0 ? "；跳过 " + skipped + " 槽（第三方物品只等原版同步＝修1006）" : ""));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修1006】是不是我方注册的物品（命名空间 terminalbane）：只有自己的东西才配"手写客户端副本"。 */
    private static boolean isOursItem(ItemStack st) {
        try {
            if (st == null || st.isEmpty()) {
                return false;
            }
            net.minecraft.resources.ResourceLocation k =
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem());
            return k != null && "terminalbane".equals(k.getNamespace());
        } catch (Throwable t) {
            SilentWatch.note("InventoryGuard.isOursItem", t);
            return false;
        }
    }

    private static String slotLabel(int slot) {
        if (slot < 0) {
            return "无剑";
        }
        if (slot <= 8) {
            return "快捷栏" + slot;
        }
        if (slot <= 35) {
            return "主背包" + slot;
        }
        if (slot <= 39) {
            return "护甲" + slot;
        }
        return "副手";
    }

    /** 【修260】消失现场摘要：背包非空槽一览（看是不是被死亡物品挤/清）。 */
    private static String brief(Inventory inventory) {
        StringBuilder sb = new StringBuilder();
        try {
            int size = slots(inventory);
            for (int i = 0; i < size && sb.length() < 80; i++) {
                ItemStack st = inventory.getItem(i);
                if (st != null && !st.isEmpty()) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(i).append('=')
                            .append(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()));
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private static int slots(Inventory inventory) {
        return Math.min(TOTAL_SLOTS, inventory.getContainerSize());
    }

    private static void putSnapshot(UUID id, Player player, ItemStack[] snapshot) {
        SNAPSHOTS.put(id, snapshot);
        SNAPSHOT_EPOCHS.put(id, PlayerLifecycleCoordinator.epoch(id));
        try {
            LEVELS.put(id, player == null ? null : player.level());
        } catch (Throwable t) {
            SilentWatch.note("InventoryGuard.snapshotLevel", t);
        }
    }

    private static ItemStack[] capture(Inventory inventory) {
        int size = slots(inventory);
        ItemStack[] copy = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            ItemStack stack = inventory.getItem(i);
            copy[i] = stack == null || stack.isEmpty() ? ItemStack.EMPTY : stack.copy();
        }
        return copy;
    }

    private static void restore(Inventory inventory, ItemStack[] snapshot) {
        int size = Math.min(snapshot.length, inventory.getContainerSize());
        for (int i = 0; i < size; i++) {
            ItemStack target = snapshot[i] == null ? ItemStack.EMPTY : snapshot[i].copy();
            try {
                inventory.setItem(i, target);
            } catch (Throwable ignored) {
            }
        }
        // 【修259】restore 后强制客户端同步（治「Buff 出了剑没出」的显示不同步）
        try {
            inventory.setChanged();
        } catch (Throwable ignored) {
        }
        GuardPulse.beat(GuardPulse.RESTORE);
    }

    private static int countItems(Inventory inventory) {
        int count = 0;
        int size = slots(inventory);
        for (int i = 0; i < size; i++) {
            try {
                ItemStack stack = inventory.getItem(i);
                if (stack != null && !stack.isEmpty()) {
                    count++;
                }
            } catch (Throwable ignored) {
            }
        }
        return count;
    }

    private static int countItems(ItemStack[] snapshot) {
        int count = 0;
        for (ItemStack stack : snapshot) {
            if (stack != null && !stack.isEmpty()) {
                count++;
            }
        }
        return count;
    }

    /**
     * 【第32轮修147】玩家附近 4 格内是否有"快照里的物品"掉在地上
     * （= 玩家刚在丢弃/整理，不是被第三方清包）。
     */
    private static boolean anySnapshotItemNearby(Player player, ItemStack[] snapshot) {
        try {
            java.util.List<net.minecraft.world.entity.item.ItemEntity> drops =
                    player.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                            player.getBoundingBox().inflate(4.0D));
            if (drops.isEmpty()) {
                return false;
            }
            for (ItemStack old : snapshot) {
                if (old == null || old.isEmpty()) {
                    continue;
                }
                for (net.minecraft.world.entity.item.ItemEntity ie : drops) {
                    try {
                        ItemStack it = ie.getItem();
                        if (it != null && !it.isEmpty() && it.is(old.getItem())) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 检测 Inventory 里的 NonNullList 字段是否被对方掉了包。 */
    private static boolean hasHijackedList(Inventory inventory) {
        try {
            for (Field field : Inventory.class.getDeclaredFields()) {
                if (!NonNullList.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                if (isHijackedList(field.get(inventory))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 把被掉包的列表换回正常的 NonNullList（否则 add() 永久失效，捡不起东西）。 */
    private static void repairLists(Inventory inventory) {
        try {
            for (Field field : Inventory.class.getDeclaredFields()) {
                if (!NonNullList.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                Object value = field.get(inventory);
                if (value instanceof NonNullList<?> list && isHijackedList(value)) {
                    // 注意：不能拿被掉包那张表的 size 去建新表 —— 对方的假表 size 是 0，
                    // 那样会让背包容量变成 0，物品再也放不回去（踩过一次）。
                    field.set(inventory, NonNullList.withSize(defaultSizeOf(field.getName(), list.size()), ItemStack.EMPTY));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 原版 Inventory 三个列表的容量：items=36、armor=4、offhand=1（SRG 名 f_35974_/f_35975_/f_35976_）。 */
    private static int defaultSizeOf(String fieldName, int fallback) {
        String name = fieldName == null ? "" : fieldName.toLowerCase();
        if (name.contains("armor") || name.contains("f_35975_")) {
            return 4;
        }
        if (name.contains("offhand") || name.contains("f_35976_")) {
            return 1;
        }
        if (name.contains("item") || name.contains("main") || name.contains("f_35974_")) {
            return 36;
        }
        return Math.max(fallback, 1);
    }

    private static void notifyPlayer(Player player) {
        try {
            long now = TrustedClock.monoMillis();
            Long last = LAST_MESSAGE.get(player.getUUID());
            if (last != null && now - last < MESSAGE_COOLDOWN_MS) {
                return;
            }
            LAST_MESSAGE.put(player.getUUID(), now);
            player.displayClientMessage(
                    Component.literal("§b[防清包] §f已拦截一次清包并还原你的背包。"), true);
        } catch (Throwable ignored) {
        }
    }
}