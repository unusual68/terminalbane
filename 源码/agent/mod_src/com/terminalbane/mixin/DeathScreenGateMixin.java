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
            // 【2026-12-16】真死界面不可被第三方关掉：服务端真死包（网络来源）已到 ⇒ ServerDeathMark.active。
            //   对手（如 shenqi 持刀客户端）会每 tick/每 10 tick 调 setScreen(null) 关死亡界面并请求复活；
            //   这里把“当前是死亡界面 + 要切到 null”的调用取消。例外：我方“持剑吞真死界面”配置、
            //   以及原版重生流程自己关屏（respawnInProgress）。
            Minecraft mcKeep = (Minecraft) (Object) this;
            // 【2026-12-16】不止拦 null：把当前 DeathScreen 换成任何非“退出/断线”界面也算关闭真死界面
            //   （旧判据只拦 setScreen(null)，第三方先把界面换成自己的壳再关就绕过了）。
            boolean leavingTrueDeath = screen == null || !allowLeavingDeathScreen(screen);
            if (leavingTrueDeath && mcKeep.player != null
                    && mcKeep.screen instanceof net.minecraft.client.gui.screens.DeathScreen
                    && com.terminalbane.core.ServerDeathMark.active()
                    && !com.terminalbane.core.ServerDeathMark.respawnInProgress()) {
                boolean holdingSwordKeep = false;
                try {
                    holdingSwordKeep = BaneConfig.swallowRealDeath
                            && com.terminalbane.core.BaneGuard.holding(mcKeep.player);
                } catch (Throwable ignored) { /* 允许：读不到背包按未持剑处理 */
                    com.terminalbane.core.SilentWatch.note("mixin:DeathScreenGateMixin#keepHold", ignored);
                }
                boolean forcedSelfKill = com.terminalbane.core.ServerDeathMark.forced();
                if (forcedSelfKill || !holdingSwordKeep) {
                    com.terminalbane.core.AppliedMark.hit("DeathScreenGateMixin#keepTrueDeathScreen");
                    com.terminalbane.core.GuardEvents.reportThrottled("keepTrueDeathScreen",
                            "§5[元设定权柄] §e真死界面保护：已拦下第三方关闭死亡界面（服务端已判死）");
                    ci.cancel();
                    return;
                }
            }
            // 【修1299】去掉 hudRescue 早退：持剑/护体时的死亡界面防护与 hudRescue 无关
            //   （用户关闭 hudRescue 后本闸整段失效，导致第三方死亡界面只能事后关、闪一帧）。
            if (screen == null) {
                return;
            }
            Minecraft mc = (Minecraft) (Object) this;
            if (mc.player == null) {
                return;
            }
            String cn = screen.getClass().getName();
            // 【修1119】判据补"死亡态"：全知之刃的接管屏类名是混淆的 IlIIIllIlIl，不含 Death/GameOver
            //   ⇒ 旧判据直接放行，屏幕先弹出来、修395 两秒后才写回，玩家已经看见。
            //   这里把"玩家正处于死亡态（deathTime>0 / 濒死）+ 新界面是第三方"也算接管：
            //   死亡那几秒里打开第三方界面的唯一可能就是对手在推屏，正常玩法不会。
            boolean dying = false;
            try {
                dying = mc.player.deathTime > 0 || mc.player.isDeadOrDying();
            } catch (Throwable ignored) { /* 允许：读不到按非死亡态，退回类名判据 */ }
            // 【修1121】第三方判据补齐 Forge/Mojang/LWJGL/盟友：旧实现把 net.minecraftforge.* 当第三方，
            //   会把 Forge 自己的界面也卷进来（这次没出事，但判据必须干净）。
            boolean thirdParty = com.terminalbane.client.HostileScreenGuard.thirdParty(cn);
            // 【修1120】此刻持剑（不含剑契/魂绑/宽限）：真死界面一并拦的唯一否决条件。
            boolean holdingSword = false;
            try {
                holdingSword = BaneConfig.swallowRealDeath
                        && com.terminalbane.core.BaneGuard.holding(mc.player);
            } catch (Throwable ignored) {
                /* 允许：读不到背包按未持剑处理（退回修1114 行为） */
            }
            // 【修1121】★"死亡界面一直闪"的正面拦截★
            //   16:13:44 局：对手脚本在物品 tick 里每 200ms 推一次自己的死亡界面（类名全混淆），
            //   我们的哨兵每 200ms 关一次 ⇒ 4~5Hz 一开一关。这里把"反复弹"的类直接封禁：
            //   ① 已封禁 ⇒ 连 setScreen 都不让它发生（门都开不了，零闪烁）；
            //   ② 持剑 + 5 秒内出现过死亡态 + 不是按键/网络包推的屏 ⇒ 当场封禁（第一次就拦住）；
            //   ③ 下面 closeDeathScreen 判定为"该关"的，同样顺手封禁（关门的同时锁门）。
            boolean holdingForBan = false;
            try {
                holdingForBan = com.terminalbane.core.BaneGuard.holding(mc.player);
            } catch (Throwable ignored) {
            }
            if (thirdParty && com.terminalbane.client.HostileScreenGuard.enabled()) {
                // 先记来源：按键打开的界面不参与"反复弹"判据（玩家反复开关配置是正常操作）。
                int origin = com.terminalbane.client.HostileScreenGuard.origin();
                com.terminalbane.client.HostileScreenGuard.noteOrigin(cn, origin);
                if (com.terminalbane.client.HostileScreenGuard.banned(cn)) {
                    com.terminalbane.client.HostileScreenGuard.noteCancelled();
                    ci.cancel();
                    return;
                }
                if (holdingForBan && com.terminalbane.client.HostileScreenGuard.recentDying(5000L)
                        && origin == com.terminalbane.client.HostileScreenGuard.ORIGIN_SCRIPT) {
                    com.terminalbane.client.HostileScreenGuard.ban(cn, "持剑+濒死态下由 tick/脚本推屏");
                    com.terminalbane.client.HostileScreenGuard.noteCancelled();
                    ci.cancel();
                    return;
                }
            }
            boolean deathish = (dying && thirdParty) || cn.contains("DeathScreen") || cn.contains("GameOverScreen")
                    // 【修1120】服务端已判死 + 持剑 + 第三方混淆名界面 ⇒ 也算死亡接管：
                    //   持剑时客户端可能已把 deathTime 钉成 0，dying 判据会失效。
                    || (holdingSword && thirdParty && com.terminalbane.core.ServerDeathMark.active())
                    || (cn.contains("Death") && (cn.contains("Screen") || cn.contains("Gui") || cn.contains("Render")));
            // 【修669】★判据改档位无关★：旧实现要求 HolderWard.readActive（只在金身档成立）**且**
            //   protectedRecoveryPending（要求会话已进 PROTECTED_DYING）。护盾档（本局 damageMode=1）
            //   两条都不成立 ⇒ 这道闸一次都不拦，屏幕上照样弹出第三方死亡界面（14:36 局）。
            //   现在：护体成立（wardedNow = readActive || deathActive）且本地还活着就关；
            //   服务端已确认在恢复窗口内时无条件关。
            boolean warded = HolderWard.wardedNow(mc.player);
            boolean alive = false;
            try {
                alive = mc.player.getHealth() > 0.0F && mc.player.deathTime <= 0;
            } catch (Throwable ignored) { /* 允许：读不到本地玩家状态时按"不活着"处理（退回原版死亡界面，不误拦） */ com.terminalbane.core.SilentWatch.note("mixin:DeathScreenGateMixin#1", ignored);}
            boolean pending = com.terminalbane.core.PlayerLifecycleCoordinator
                    .protectedRecoveryPending(mc.player.getUUID());
            if (!com.terminalbane.core.PlayerWardPolicy.closeDeathScreen(
                    warded, deathish, pending, alive, holdingSword)) {
                return;
            }
            String who = "";
            try {
                who = com.terminalbane.core.Exterminate.firstRealFrame();
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:DeathScreenGateMixin#2", ignored);}
            com.terminalbane.core.ActionLedger.record("fakeDeath",
                    "已拦下死亡/结算界面：" + cn + "｜写入者栈=" + who);
            com.terminalbane.core.GuardEvents.reportThrottled("fake-death:" + cn,
                    "【假死界面】已拦下界面接管：" + cn + "｜写入者栈=" + who);
            // 【修1121】关门同时锁门：这张屏已被判定该关 ⇒ 封禁，避免对手下一轮再推（闪烁的根因）。
            if (thirdParty) {
                com.terminalbane.client.HostileScreenGuard.ban(cn, "死亡/接管界面（setScreen 闸拦下）");
                com.terminalbane.client.HostileScreenGuard.noteCancelled();
            }
            ci.cancel();
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:DeathScreenGateMixin#3", ignored);}
    }

    /** 【2026-12-16】允许离开死亡界面的白名单：退出到标题、断线/重连界面（其余替换一律拦）。 */
    private static boolean allowLeavingDeathScreen(Screen next) {
        if (next == null) {
            return false;
        }
        String n = next.getClass().getName();
        return n.equals("net.minecraft.client.gui.screens.TitleScreen")
                || n.equals("net.minecraft.client.gui.screens.GenericDirtMessageScreen")
                || n.equals("net.minecraft.client.gui.screens.DisconnectedScreen")
                || n.startsWith("net.minecraft.client.gui.screens.ConnectScreen");
    }
}
