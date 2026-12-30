package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【第32轮修291 · 取长补短⑨超强制渲染】渲染层强制覆盖（对手「强制渲染死亡界面」的对抗面）。
 * <p>
 * 手段背景：对手可以「改 GameRenderer 的渲染方法去渲死亡界面」（超强制渲染），
 * 或把死亡界面画到玩家脸上，用来制造「你死了」的假象（假死骗局）。
 * <p>
 * 我方刀法（渲染层，两层）：
 * <ol>
 *   <li>{@code RenderGuiEvent.Pre}：若「死亡界面在屏幕上 + 我方玩家实际存活/带剑（金身）」⇒
 *       **取消这一帧的整个 GUI 渲染** —— 对手画的死亡界面这一帧直接不出现（比关 screen 更硬）；</li>
 *   <li>{@code RenderGuiEvent.Post}：紧接着由我方自绘一条「金身 · 死亡界面已被覆盖」的提示 + 边框，
 *       让玩家看到的是我方画面（=强制渲染我们自己的内容）。</li>
 * </ol>
 * 诚实边界：这是**渲染层**对抗，不改对手的代码；对手若在更底层（原生层/自定义渲染目标）绘制，
 * 只能靠 {@code RenderAudit} 审计 + 一键禁用。
 */
// 【修848】★不能用 @Mod.EventBusSubscriber★：
//   FML 的注解自动注册会 `eventClass.getDeclaredConstructor().newInstance()` 去算 listenerList，
//   而 Forge 的 RenderGuiEvent.Pre/Post **没有无参构造器**（只有 (Window, GuiGraphics, float)）
//   ⇒ 启动期 NoSuchMethodException ⇒ CONSTRUCT 生命周期失败 ⇒ 进不去游戏。
//   改成手动 EventBus.register（只扫 @SubscribeEvent 方法，不实例化事件类），见 TerminalBaneMod。
//@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID, value = Dist.CLIENT,
//        bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class SuperForceRender {

    private static boolean ateThisFrame;
    /** 【接手轮 · 复核 P2-8】本帧是否已经画过覆盖（Pre 就地画 / Post 兜底，防重复）。 */
    private static boolean drawnThisFrame;
    private static long covered;

    @SubscribeEvent
    public static void onGuiPre(RenderGuiEvent.Pre event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            ateThisFrame = false;
            drawnThisFrame = false;
            if (!BaneConfig.superForceRender) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            boolean deathScreen = mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen;
            boolean alive = mc.player.getHealth() > 0.0F && !mc.player.isDeadOrDying();
            // 【修1112】2026-12-07 13:07 局：对手把客户端同步血槽写 0 ⇒ alive 恒 false ⇒
            //   本类一帧都没覆盖过（stats 里 covered=0），死亡界面照常上屏。
            //   改用护体判定：wardedNow 成立 + 死亡屏 ⇒ 直接吞帧；真死时 allowDeathProgress(REAL_DEAD)
            //   会让 wardedNow 变 false ⇒ 不会吞掉"重生/返回标题"（P2-8 的软锁风险仍在可控范围）。
            boolean warded = false;
            try {
                warded = com.terminalbane.core.HolderWard.wardedNow(mc.player);
            } catch (Throwable ignored) {
                /* 允许：读不到护体时按"没护体"处理（退回原行为） */
            }
            // 【审查修复 P2-8 · 2026-12-01】只在**确实活着**时压制死亡屏。
            //   旧条件 (alive || gold)：玩家已死但手里拿着剑（gold=true）也会取消整帧 GUI ⇒
            //   原版死亡界面被吞掉，看不到"重生/返回标题"，与 P1-1 的软锁是同一个坑。
            //   另注：Pre 被 cancel 会连带跳过同帧所有 HUD（含其它 mod），这是本功能的固有代价 ——
            //   要彻底解耦应改成"不取消、只画覆盖层"，见审查报告 P2-8。
            // 【修1114】服务端真死标记在场 ⇒ 绝不吞帧（否则把"重生/返回标题"一起吞掉）。
            if (deathScreen && !com.terminalbane.core.ServerDeathMark.active() && (alive || warded)) {
                event.setCanceled(true);
                ateThisFrame = true;
                covered++;
                // 【接手轮 · 复核 P2-8】★就地绘制★（否则这个功能是死的）：
                //   ForgeGui 在 Pre 被取消后**立即 return** ⇒ `RenderGuiEvent.Post` **永不触发**
                //   ⇒ 原来写在 onGuiPost 里的"金身覆盖"边框与提示**一次都没画出来过**；
                //   连带同帧其它 Post 处理器（HUD_FIX 金丝雀等）也被一并跳过。
                //   Pre 自己能拿到 GuiGraphics（javap 实证：getGuiGraphics() 在 RenderGuiEvent 基类上
                //   ⇒ Pre/Post 都继承），所以这里画；onGuiPost 保留作兜底。
                try {
                    drawCovered(event.getGuiGraphics());
                    drawnThisFrame = true;
                } catch (Throwable ignored) {
                    /* 允许：画不出来也不能连累渲染线程；Post 若触发还有一次机会 */
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public static void onGuiPost(RenderGuiEvent.Post event) {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            if (!ateThisFrame) {
                return;
            }
            if (drawnThisFrame) {
                return;   // 【接手轮】Pre 已经画过 ⇒ 不重复
            }
            try {
                drawCovered(event.getGuiGraphics());
                drawnThisFrame = true;
            } catch (Throwable ignored) {
                /* 允许：兜底路径画失败也不外抛 */
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【接手轮 · 复核 P2-8】把"金身覆盖"抽出来，Pre / Post 两条路共用同一次绘制。 */
    private static void drawCovered(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        if (g == null || mc == null) {
            return;
        }
        int w = mc.getWindow().getGuiScaledWidth();
        int h = mc.getWindow().getGuiScaledHeight();
        int color = 0xFF2BE0A0;
        g.fill(0, 0, w, 2, color);
        g.fill(0, h - 2, w, h, color);
        g.fill(0, 0, 2, h, color);
        g.fill(w - 2, 0, w, h, color);
        g.drawString(mc.font, "\u3010\u91d1\u8eab\u3011\u6b7b\u4ea1\u754c\u9762\u5df2\u88ab\u8986\u76d6", 8, 8, color, true);
    }

    public static String stats() {
        return "superForceRender[覆盖帧=" + covered + "]";
    }

    private SuperForceRender() {
    }
}