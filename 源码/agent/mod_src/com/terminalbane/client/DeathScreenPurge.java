package com.terminalbane.client;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.HolderWard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

/**
 * 【修672】<b>死亡界面残留清除</b>——治「类已经换回来了，屏幕上那个界面对象还挂着」。
 *
 * <h2>为什么前面几层都没治住（2026-11-08 19:16 局实证）</h2>
 * 对手把 {@code Minecraft} 换成自己的子类 {@code DeathMinecraft}，它<b>覆写了 runTick</b>：
 * <pre>
 *   while (f_91019_) {
 *       第三方死亡界面 fs = new 第三方死亡界面();
 *       this.f_91080_ = fs;            // ← 直接写 screen 字段
 *       第三方死亡渲染界面.draw();
 *       ... m_91383_(...)              //   照常渲染
 *   }
 * </pre>
 * 于是出现两个绕过：
 * <ol>
 *   <li><b>绕过 {@code ScreenEvent.Opening}</b>：它不走 {@code setScreen}，直接赋值字段
 *       ⇒ 修198 的 {@code onScreenOpening} 拦不到（本局日志里那条"已拦截假死死亡界面"是别的路径打的）；</li>
 *   <li><b>类换回之后仍留着</b>：我们把 {@code DeathMinecraft} 换回原版
 *       （{@code 类指针还原：Minecraft本体 … 第 1 次成功}），原版 runTick 不再写这个字段，
 *       但<b>已经写进去的界面对象还在</b> ⇒ 原版继续渲染它 ⇒ 玩家看到"血量满、护盾 80、死亡界面还在"。</li>
 * </ol>
 *
 * <h2>刀法</h2>
 * 每 tick 看一次当前 {@code screen}：若是 <b>第三方</b>的死亡/结算界面
 * （类名含 death/dead/gameover，且不属于 {@code net.minecraft.*} / 我方），
 * 且<b>本地玩家明确活着</b>（血 &gt;0、deathTime==0）⇒ 直接 {@code setScreen(null)}。
 *
 * <p>为什么这样不会误关真死界面：判据同时要求
 * ①<b>第三方类</b>（原版 {@code DeathScreen} 一律不动——真死时那是应该出现的）
 * ②<b>本地活着</b>（真死时血是 0）。两条都成立只可能是"假死"。
 *
 * <p>诚实边界：只清 {@code Minecraft.screen} 里挂着的界面对象；对手若在更底层（自定义渲染目标）
 * 直接画到帧缓冲上，本类管不到（那属于渲染层，见 SuperForceRender / RenderAudit）。
 */
public final class DeathScreenPurge {

    private static final AtomicLong PURGED = new AtomicLong();
    private static final AtomicLong SEEN = new AtomicLong();
    private static volatile String last = "-";
    /** 同一个界面对象只清一次（防与对手拉锯刷屏）。 */
    private static volatile Object lastScreen;

    private DeathScreenPurge() {
    }

    /** 客户端 tick 调用（由 ClientEvents 挂；与 mixin 无关，safeMode 下照跑）。 */
    public static void tick() {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks() || !com.terminalbane.core.DefenseSeal.defenseEnabled()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            Screen scr = mc.screen;
            if (scr == null) {
                lastScreen = null;
                return;
            }
            SEEN.incrementAndGet();
            if (scr == lastScreen) {
                return;   // 同一个对象已经处理过（对手又设回新的才再处理）
            }
            String cn = scr.getClass().getName();
            boolean warded = false;
            boolean alive = false;
            boolean holdingSword = false;
            try {
                warded = HolderWard.wardedNow(mc.player);
                alive = mc.player.getHealth() > 0.0F && mc.player.deathTime <= 0;
                // 【修1120】此刻持剑 ⇒ 第三方接管屏一律清掉（不看服务端是否已判死）
                holdingSword = BaneConfig.swallowRealDeath
                        && com.terminalbane.core.BaneGuard.holding(mc.player)
                        && !com.terminalbane.core.ServerDeathMark.forced();
            } catch (Throwable ignored) {
                /* 允许：读不到玩家状态时按"不活着"处理（绝不误关真死界面） */
            }
            // 【修1120】持剑 + 服务端死标 + 第三方类 ⇒ 即使类名混淆也算死亡接管
            boolean deathish = isDeathish(cn)
                    || (holdingSword && !cn.startsWith("net.minecraft.") && !cn.startsWith("com.terminalbane.")
                        && com.terminalbane.core.ServerDeathMark.active());
            if (!com.terminalbane.core.PlayerWardPolicy.closeDeathScreen(
                    warded, deathish, false, alive, holdingSword)) {
                return;
            }
            lastScreen = scr;
            mc.setScreen(null);
            // 【修1299】首次清掉就封禁该类：下一帧由事件/渲染层直接拦，不再闪。
            HostileScreenGuard.ban(cn, "修1299 第三方死亡界面（残留清除时封禁）");
            PURGED.incrementAndGet();
            last = scr.getClass().getSimpleName();
            GuardEvents.reportThrottled("deathpurge672",
                    "【修672 死亡界面残留清除】已清掉挂在屏幕上的第三方界面 "
                            + scr.getClass().getSimpleName() + "（护体=" + warded + "/本地活着=" + alive + "）");
        } catch (Throwable ignored) {
            /* 允许：界面清理失败不能连累客户端 tick */
        }
    }

    /**
     * 是不是「死亡/结算」类界面。
     *
     * <p><b>原版与我方的一律不算</b>：真死时原版 {@code DeathScreen} 应该出现，
     * 清它等于把玩家蒙在鼓里（这是本工程反复强调的诚实边界）。
     */
    static boolean isDeathish(String className) {
        if (className == null) {
            return false;
        }
        if (className.startsWith("net.minecraft.") || className.startsWith("com.terminalbane.")) {
            return false;
        }
        String n = className.toLowerCase(Locale.ROOT);
        return n.contains("death") || n.contains("dead") || n.contains("gameover");
    }

    /** 自证行片段。 */
    public static String line() {
        return "死亡界面残留=见到" + SEEN.get() + "/清" + PURGED.get() + "（" + last + "）";
    }
}
