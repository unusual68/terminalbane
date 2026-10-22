package com.terminalbane.mixin;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.HolderWard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修626-N · 2026-10-11】**假死亡界面闸（客户端）**——把"只记账"升级为"拦得住"。
 *
 * <p><b>要治的对手</b>：{@code entityeraser_re} 实证有整套 {@code DeathBuffer}/{@code DeathRenderer}
 * （自定义 GLSL/GDI 后端），把死亡做成一屏自己的"回放"（文案「无法重生」「无法退出」「X被移除了」）；
 * 别的对手也会直接推一个自己的死亡/结算界面 ⇒ 玩家以为自己死了。
 *
 * <p><b>我们已有的两层</b>：
 * <ol>
 *   <li>读取锚定（{@code LivingSemanticsMixin}，修598）：神躯的 {@code getHealth}≥1 / {@code isAlive}=true /
 *       {@code isDeadOrDying}=false ⇒ 靠"读死亡状态"来弹界面的路子本来就走不通；</li>
 *   <li>{@code DeathScreenWatch}（修395）：每 2 秒看当前 {@code Screen}，是第三方且玩家濒死就**记账+实名**，
 *       但注释写明"**不做任何界面写回**"。</li>
 * </ol>
 * <p>缺的正是"**拦**"这一层——本类补上：在 {@code Minecraft#setScreen}（{@code m_91152_}）的 HEAD 处，
 * 若**新界面是死亡/结算类**且**本地玩家处于神躯**（{@link HolderWard#readActive}）⇒ **取消这次界面切换**，
 * 并写共享动作台账（tag {@code fakeDeath}）+ 节流告警，**带写入者调用栈**（谁在放界面，一眼可见）。
 *
 * <p><b>安全边界</b>：只拦"死亡/结算"语义的界面（类名含 DeathScreen/GameOverScreen/Death…Screen），
 * 正常 GUI（背包/聊天/配置/我们自己的页面）一律放行；总闸＝{@code hudRescue}（与 DeathScreenWatch 同一个），
 * 关掉即完全恢复原版行为。
 */
@Mixin(value = Minecraft.class, remap = false)
public class DeathScreenGateMixin {

    @Inject(method = "m_91152_(Lnet/minecraft/client/gui/screens/Screen;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateDeathScreen(Screen screen, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("DeathScreenGateMixin#terminalbane$gateDeathScreen")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("DeathScreenGateMixin#terminalbane$gateDeathScreen");
        try {
            if (screen == null || !BaneConfig.hudRescue) {
                return;
            }
            Minecraft mc = (Minecraft) (Object) this;
            if (mc.player == null || !HolderWard.readActive(mc.player)) {
                return;
            }
            // 【审查 mixin P1-5】真死（isDeadOrDying / 血量 0 / deathTime>0）时**必须放行**原版死亡界面，
            //   否则持剑者真被剑/虚空杀死后没有重生按钮 ⇒ 软锁。只拦"假死界面"。
            try {
                if (mc.player.isDeadOrDying() || mc.player.getHealth() <= 0.0F
                        || mc.player.deathTime > 0) {
                    return;
                }
            } catch (Throwable ignored) {
                /* 允许：读不到就按假死处理 */
            }
            String cn = screen.getClass().getName();
            boolean deathish = cn.contains("DeathScreen") || cn.contains("GameOverScreen")
                    || (cn.contains("Death") && (cn.contains("Screen") || cn.contains("Gui") || cn.contains("Render")));
            if (!deathish) {
                return;
            }
            String who = "";
            try {
                who = com.terminalbane.core.Exterminate.firstRealFrame();
            } catch (Throwable ignored) {
            }
            com.terminalbane.core.ActionLedger.record("fakeDeath",
                    "已拦下死亡/结算界面：" + cn + "｜写入者栈=" + who);
            com.terminalbane.core.GuardEvents.reportThrottled("fake-death:" + cn,
                    "【假死界面】已拦下界面接管：" + cn + "｜写入者栈=" + who);
            ci.cancel();
        } catch (Throwable ignored) {
        }
    }
}
