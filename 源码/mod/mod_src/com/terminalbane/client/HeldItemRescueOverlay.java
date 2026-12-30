package com.terminalbane.client;

import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【修389】手持保底渲染 —— 3D 手持被整个 override 时的「看得见」保底。
 *
 * <p><b>为什么需要它（修388 的诚实边界）</b>：对手用
 * {@code com.example.mod.…vanilla.EmptyPlayerRenderer extends PlayerRenderer} 把
 * {@code m_7392_}(render) 与 {@code m_117770_}/{@code m_117813_}(renderRightHand/renderLeftHand)
 * **整个 override 掉** ⇒ 第一人称手持物品**根本不画**；此时我方「手持对账」（修388）能把选中槽拨正，
 * 让**逻辑上**握着剑（金身/攻击判定恢复），但**画面上仍然看不到**。
 * 本类就是那层保底：在 {@code RenderGuiEvent.Post}（我方 GUI 帧末层）**自绘手持格 + 剑槽状态**，
 * 不依赖被接管的玩家渲染器与 hotbar 皮肤。
 *
 * <p><b>判据纪律（与 {@code core.HandSwordGuard} 一致）</b>：
 * “非空”判定**用注册名与 {@code Items.AIR} 比较，不看 {@code isEmpty()}**
 * ——对手的 {@code EmptyItemStack} 正是让 {@code isEmpty()} 说谎的“假空物品”；
 * 一旦发现「选中槽有物品但 isEmpty() 说空」⇒ 打「假空」红标并显示真实注册名。
 *
 * <p><b>诚实边界</b>：这是 **HUD 层图标保底**，不是真 3D 手持恢复；真 3D 恢复要靠拦对手的渲染器接管
 * （agent 侧修388 的 `[修388 渲染接管封印]` 已在做整类封印）。
 */
@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID,
        value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class HeldItemRescueOverlay {

    /** 格子边长（px）。 */
    private static final int CELL = 24;
    /** 已绘制帧数（自证金丝雀）。 */
    private static final AtomicLong FRAMES = new AtomicLong();
    /** 检测到「选中槽空但快捷栏有剑」的次数（=修388 手持对账的可见证据）。 */
    private static final AtomicLong MISPLACED = new AtomicLong();
    /** 检测到「选中槽有物但 isEmpty() 说空」（假空物品）的次数。 */
    private static final AtomicLong FAKE_EMPTY = new AtomicLong();
    private static volatile String lastNote = "";
    private static volatile String lastSig = "";
    /** 【车45BF ·修550】剑槽扫描节流（原来每帧扫 9 格 × isSword）；缓存最近一次结果。 */
    private static volatile long lastSwordScanMs;
    private static volatile int cachedSwordSlot = -1;

    private HeldItemRescueOverlay() {
    }

    /** 物品是否“真非空”：**不信 isEmpty()**，用注册表 key 判定（治假空物品）。 */
    private static boolean reallyNonEmpty(ItemStack st) {
        try {
            return st != null && st.getItem() != Items.AIR
                    && !"air".equals(String.valueOf(
                    BuiltInRegistries.ITEM.getKey(st.getItem()).getPath()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isSword(ItemStack st) {
        try {
            if (st == null) {
                return false;
            }
            if (st.getItem() instanceof com.terminalbane.item.BaneSwordItem) {
                return true;
            }
            return "terminalbane:bane_sword".equals(String.valueOf(
                    BuiltInRegistries.ITEM.getKey(st.getItem())));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String name(ItemStack st) {
        try {
            return String.valueOf(BuiltInRegistries.ITEM.getKey(st.getItem()).getPath());
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /** GUI 帧末：自绘「手持格 + 剑槽状态」。 */
    @SubscribeEvent
    public static void onHudRender(RenderGuiEvent.Post event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            if (!BaneConfig.hudRescue) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null || mc.options == null
                    || mc.options.hideGui || mc.screen != null) {
                return;
            }
            Inventory inv = mc.player.getInventory();
            if (inv == null) {
                return;
            }
            GuiGraphics g = event.getGuiGraphics();
            int w = mc.getWindow().getGuiScaledWidth();
            int h = mc.getWindow().getGuiScaledHeight();

            int sel = inv.selected;
            ItemStack selStack = inv.getItem(sel);
            boolean selNonEmpty = reallyNonEmpty(selStack);
            boolean selFakeEmpty = selNonEmpty && selStack.isEmpty(); // 有物却自称空 = 假空

// 【车45BF ·修550】剑槽扫描（9 格 × isSword）改每 100ms 一次（原来每帧扫）；其余判定不变
            int swordSlot;
            long nowScan = com.terminalbane.core.TrustedClock.monoMillis();
            if (nowScan - lastSwordScanMs >= 100L) {
                lastSwordScanMs = nowScan;
                int found = -1;
                for (int i = 0; i < 9; i++) {
                    if (isSword(inv.getItem(i))) {
                        found = i;
                        break;
                    }
                }
                cachedSwordSlot = found;
                swordSlot = found;
            } else {
                swordSlot = cachedSwordSlot;
            }

            // 位置：右下角、hotbar 上方（不与原版 hotbar / 补显条重叠）
            int x = w - CELL - 8;
            int y = h - CELL - 52;
            g.fill(x - 3, y - 3, x + CELL + 3, y + CELL + 3, 0x90101822);
            g.fill(x - 3, y - 3, x + CELL + 3, y - 1, 0xFF38E1FF);
            ItemStack shown = selNonEmpty ? selStack : (swordSlot >= 0 ? inv.getItem(swordSlot) : null);
            if (reallyNonEmpty(shown)) {
                try {
                    g.renderItem(shown, x, y);
                    g.renderItemDecorations(mc.font, shown, x, y);
                } catch (Throwable ignored) {
                }
            }
            // 标签与状态
            g.drawString(mc.font, "手持", x - 2, y - 13, 0xFF38E1FF, false);
            String state;
            int color;
            if (selNonEmpty) {
                state = "槽" + sel + " " + name(selStack) + (isSword(selStack) ? " ✓" : "");
                color = 0xFF9BE28B;
            } else if (swordSlot >= 0) {
                MISPLACED.incrementAndGet();
                lastNote = "剑在快捷栏" + swordSlot + "，选中槽" + sel + " 是空的";
                state = "剑在槽" + swordSlot + "（选中" + sel + "）";
                color = 0xFFFF7A6B;
            } else {
                state = "空手";
                color = 0xFFBFC7D5;
            }
            g.drawString(mc.font, state, x - 34, y + CELL + 3, color, false);
            if (selFakeEmpty) {
                FAKE_EMPTY.incrementAndGet();
                lastNote = "选中槽物品被读作空（假空）：" + name(selStack);
                g.drawString(mc.font, "假空:" + name(selStack), x - 44, y + CELL + 14, 0xFFFF5B5B, false);
                GuardEvents.reportThrottled("held389:fake",
                        "[修389 手持保底] 选中槽物品**被读成空**（假空物品，疑 EmptyItemStack 同族）：真实注册名="
                                + name(selStack) + " ⇒ 我方一切 isEmpty() 判据此刻不可信（已按注册名判定）");
            }
            FRAMES.incrementAndGet();
            try {
                String sig = (shown == null ? "" : name(shown)) + "|" + state;
                if (!sig.equals(lastSig)) {
                    lastSig = sig;
                    GuardEvents.reportThrottled("held389",
                            "[修389 手持保底] 手持=" + (reallyNonEmpty(shown) ? name(shown) : "空")
                                    + "｜状态：" + state);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（core 侧反射读取，见 GuardPulse.lines）。 */
    public static String summary() {
        try {
            long f = FRAMES.get();
            if (f == 0L) {
                return "手持保底=未绘制";
            }
            long m = MISPLACED.get();
            long fe = FAKE_EMPTY.get();
            if (m == 0L && fe == 0L) {
                return "手持保底=绘制" + f + "帧";
            }
            return "手持保底=绘制" + f + "帧（剑在快捷栏" + m + " ｜假空" + fe + "）：" + lastNote;
        } catch (Throwable t) {
            return "手持保底=?";
        }
    }
}