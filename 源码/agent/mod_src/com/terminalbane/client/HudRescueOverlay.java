package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.GuardPulse;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【修264 主攻】断罪补显条 —— HUD 快捷栏图标的「最后一层保底」。
 * <p>实战现象（实锤）：同一帧内 GUI 快捷栏行 slot 0 有剑、HUD 底栏 9 格全空。同一份客户端物品表
 * 同帧读出两个值物理上不可能 ⇒ 必是渲染分叉：第三方把 hotbar 换皮成自己的空格子盖住内容
 * （截图格子宽约 2 倍原版，非原版坐标系），或渲染钩吞图标。
 * <p>刀法：在 RenderGuiEvent.Post（我方 GUI 帧末）自绘「9 格独立补显条」（原版 hotbar 正上方，
 * 不与原版像素重叠）——不依赖被换皮的坐标/图层，在自己的层上画客户端物品表的真相。
 * 被吞者盖不住帧末层 ⇒ 保底成立。HUD_FIX 计数=补显帧数（自证金丝雀：冻结=补显层被封）。
 * <p>诚实边界：只治「显示残缺」；数据层病根（第三方写玩家同步数据）由
 * SynchedEntityDataGuardMixin「拦住即修复」同车顺带治。
 */
@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID,
        value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class HudRescueOverlay {

    /** 补显格边长（px）。 */
    private static final int CELL = 18;
    /** 补显格间隙（px）。 */
    private static final int GAP = 2;
    /** 上轮补显摘要（变了才重触发留证，防刷屏）。 */
    private static volatile String lastSig = "";
    /** 【修404】补显绘制帧计数 / 最近报告时间（治“每帧发事件”）。 */
    private static final java.util.concurrent.atomic.AtomicLong PAINTED =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile long lastReportMs;
    /** 【车45BF ·修550】摘要重建 / 渲染链侦测 的节流戳（原来这两件每帧都算：9 次注册表查询 + 事件上报）。 */
    private static volatile long lastSigMs;
    private static volatile long lastDetectMs;
    /** 【修404】手持探针计数与最近值。 */
    private static final java.util.concurrent.atomic.AtomicLong HAND_PROBES =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile String lastHandProbe = "";

    private HudRescueOverlay() {
    }

    /** GUI 帧末补显快捷栏物品（数据源=客户端 Inventory=与 GUI 同一份真相）。 */
    @SubscribeEvent
    public static void onHudRender(RenderGuiEvent.Post event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            if (!BaneConfig.hudRescue) {
                return;
            }
            // 【修264】渲染链侦测（30s 节流）：GuiGraphics 实例类非原版=被换皮，疑吞 HUD 图标者——点名留证。
            // 【车45BF ·修550】外层再套 5 秒闸（原来每帧都调 reportThrottled：Map 查找 + 字符串拼接）
            try {
                long nowDet = com.terminalbane.core.TrustedClock.monoMillis();
                if (nowDet - lastDetectMs > 5000L) {
                    lastDetectMs = nowDet;
                    Object gg = event.getGuiGraphics();
                    if (gg != null) {
                        String cn = gg.getClass().getName();
                        GuardEvents.reportThrottled("sed:detect",
                                "[修264 渲染链] GuiGraphics 实例类=" + cn
                                        + (cn.startsWith("net.minecraft") ? "（原版未换皮）" : "（⚠️ 非原版=被换皮，疑吞 HUD 图标者）"));
                    }
                }
            } catch (Throwable ignored) {
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null || mc.options == null
                    || mc.options.hideGui || mc.screen != null) {
                return; // 打开背包时 GUI 自己显示得对，无需补显；F1 隐藏 GUI 时不画
            }
            Inventory inv = mc.player.getInventory();
            if (inv == null) {
                return;
            }
            GuiGraphics g = event.getGuiGraphics();
            int w = mc.getWindow().getGuiScaledWidth();
            int h = mc.getWindow().getGuiScaledHeight();
            int barW = 9 * CELL + 8 * GAP;
            int x0 = (w - barW) / 2;
            int y0 = h - CELL * 2 - 10; // 原版 hotbar 正上方独立条（不与原版像素重叠）
// 【车45BF ·修550】摘要只在 250ms 节流窗重建（原来每帧做 9 次注册表查询 + 拼 StringBuilder）
            long nowSig = com.terminalbane.core.TrustedClock.monoMillis();
            boolean rebuildSig = (nowSig - lastSigMs >= 250L);
            if (rebuildSig) {
                lastSigMs = nowSig;
            }
            StringBuilder sig = new StringBuilder();
            int painted = 0;
            int barX = w / 2 - 91;
            int barY = h - 22;
            // 【车45BF ·修550】「补显条」与「hotbar 原位补绘」两轮 9 格合并为一轮
            //（原来两轮：18 次 getItem + 两遍坐标算术；现在 9 次 getItem、绘制次数不变 ⇒ 视觉零变化）
            for (int i = 0; i < 9; i++) {
                ItemStack st = inv.getItem(i);
                boolean sel = i == inv.selected;
                int x = x0 + i * (CELL + GAP);
                g.fill(x, y0, x + CELL, y0 + CELL, sel ? 0x9044AAFF : 0x700A0E18);
                // 【修266 主攻】hotbar 图标保底：帧末在原版 hotbar 九格坐标补绘物品图标。
                //（实锤：第三方把 hotbar 换成圆角空格皮肤/吞图标，但 GuiGraphics.renderItem 路径活着
                //（补显条实证）⇒ 在帧末自己的层把图标画回 hotbar 原位——被吞者盖不住帧末层。）
                int hbx = barX + i * 20 + 3;
                int hby = barY + 3;
                if (sel) {
                    g.fill(hbx - 3, hby - 3, hbx + 17, hby + 17, 0x6044AAFF); // 选中格高亮（他们的皮肤可能没画选中框）
                }
                if (st == null || st.isEmpty()) {
                    continue;
                }
                try {
                    g.renderItem(st, x + 1, y0 + 1);
                    g.renderItemDecorations(mc.font, st, x + 1, y0 + 1);
                    g.renderItem(st, hbx, hby);
                    g.renderItemDecorations(mc.font, st, hbx, hby);
                } catch (Throwable ignored) {
                }
                painted++;
                if (rebuildSig) {
                    sig.append(i).append(':')
                            .append(BuiltInRegistries.ITEM.getKey(st.getItem()).getPath()).append('，');
                }
            }
            // 【修266 主攻】手持代理格：补显条右侧画「手」字格=选中槽物品（3D 手持被吞时的可见保底；
            // 真 3D 恢复需按 RenderHandEvent 探针二分吞点后另刀）。
            try {
                int hx = x0 + 9 * (CELL + GAP) + 6;
                g.fill(hx, y0, hx + CELL, y0 + CELL, 0x90FFAA44);
                g.drawString(mc.font, "手", hx + 5, y0 - 10, 0xFFFFCC66);
                ItemStack held = inv.getItem(inv.selected);
                if (held != null && !held.isEmpty()) {
                    g.renderItem(held, hx + 1, y0 + 1);
                    g.renderItemDecorations(mc.font, held, hx + 1, y0 + 1);
                }
            } catch (Throwable ignored) {
            }
            if (painted == 0) {
                return;
            }
            GuardPulse.beat(GuardPulse.HUD_FIX); // 自证金丝雀：每帧必动，冻结=补显层被封
            String s = sig.toString();
            // 【修404】不再每帧发事件（实机铁证：30 秒内被触发 500~1100 次 ⇒ 自愈抖动告警 + 白耗 CPU）
            // 【车45BF ·修550】摘要改成 250ms 重建 ⇒ 变化判定只在重建帧做（非重建帧 s 为空串）
            PAINTED.incrementAndGet();
            long now2 = com.terminalbane.core.TrustedClock.monoMillis();
            boolean changed = rebuildSig && !s.equals(lastSig);
            if (changed || now2 - lastReportMs > 5000L) {
                if (rebuildSig) {
                    lastSig = s;
                }
                lastReportMs = now2;
                GuardEvents.reportThrottled("hud:rescue",
                        "[修264 补显条] 累计绘制 " + PAINTED.get() + " 帧；快捷栏内容（" + s
                                + "）——HUD 被吞时此条为唯一可见视图");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修266 主攻】手持渲染探针（二分吞点）：事件触发=渲染链活（吞点在其后）；从未触发=renderHandsWithItems 被入口吞（mixin HEAD cancel 连事件都不发）。 */
    @SubscribeEvent
    public static void onRenderHand(net.minecraftforge.client.event.RenderHandEvent event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            ItemStack st = event.getItemStack();
            // 【修404】每帧一个事件 ⇒ 改成计数 + 变化时报告
            HAND_PROBES.incrementAndGet();
            String cur = (st == null || st.isEmpty()) ? "空"
                    : BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
            // 【D14】分段计数摘要（每 10 秒最多一条；只有真进过 ItemInHandRenderer 才有内容）
            try {
                HandRenderProbe.reportIfDue(System.currentTimeMillis());
            } catch (Throwable ignored) {
                // 允许：诊断失败不影响渲染
            }
            if (!cur.equals(lastHandProbe)) {
                lastHandProbe = cur;
                // 【日志审查修复 · 2026-12-01】原来这里无条件拼「手上仍空 ⇒ 吞点在本事件之后」，
                //   于是日志里出现自相矛盾的一行：`item=nbt_source ⇒ 渲染链活；手上仍空`。
                //   HandRenderProbe 的进/完计数（实机 98338/98338 全等）说明渲染是走完的，
                //   真正被吞的只是早期某一层。判据改成看 enter/complete 差，别再用固定文案吓人。
                long enteredProbe = HandRenderProbe.ENTERED.get();
                long completedProbe = HandRenderProbe.COMPLETED.get();
                String verdict = (enteredProbe > 0L && enteredProbe - completedProbe > 8L)
                        ? "；进" + enteredProbe + "/完" + completedProbe + " ⇒ 有帧在中途被打断"
                        : "；进" + enteredProbe + "/完" + completedProbe + " ⇒ 渲染链完整";
                GuardEvents.reportThrottled("hand:probe",
                    "[修266 手持探针] RenderHandEvent 触发 hand=" + event.getHand()
                            + " item=" + (st == null || st.isEmpty() ? "空"
                            : BuiltInRegistries.ITEM.getKey(st.getItem()).getPath())
                            + verdict + "｜累计探针 "
                            + HAND_PROBES.get() + " 次");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修267 顺带】输入吞二分探针（LOWEST 优先级=最后跑，看得到别人的取消）：左/右键输入到达与否+被取消与否留证。
     *  二分「输入真被吞 vs 反馈被吞」：到达+未取消但无效=反馈/判定被吞（嫌疑 PaintFramebuffer 合成劫持）；
     *  从未到达=KeyMapping/MouseHandler 层被吞。逆向结论：对手模组 KeyInputHandler 只开 Live2D GUI，无罪，凶手另在。 */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void onClick(net.minecraftforge.client.event.InputEvent.InteractionKeyMappingTriggered event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            // 【修487 · 车24】强制生成通道：右键手持「蛋」时，绕过被它变空气的 use 链，直连服务端 addFreshEntity
            if (!event.isAttack()) {
                try {
                    net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                    if (mc != null && mc.player != null) {
                        net.minecraft.world.item.ItemStack st = mc.player.getMainHandItem();
                        if (ForceSpawnClient.trySpawn(st)) {
                            GuardEvents.report("[修487 强制生成] 已发起（右键蛋 ⇒ 直连单机服务端 addFreshEntity；原 use 链已取消）");
                            event.setCanceled(true);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            GuardEvents.reportThrottled("click:probe",
                    "[修267 输入探针] 交互键触发到达 attack=" + event.isAttack()
                            + " hand=" + event.getHand()
                            + (event.isCanceled() ? "｜⚠️ 已被取消（输入真被吞，点名取消者=下一个刀口）"
                            : "｜未取消（若无效=反馈/判定被吞）"));
        } catch (Throwable ignored) {
        }
    }
}
