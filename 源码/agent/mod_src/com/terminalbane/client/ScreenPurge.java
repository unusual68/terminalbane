package com.terminalbane.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AE · 2026-10-11】**清屏模式**（J 键开关）：拦掉一切**非原版界面**以及**挡在屏幕上的第三方叠加层**。
 *
 * <p><b>用户需求原文</b>：「按 J 开启和关闭，内容是关闭一切非原版界面或者挡在屏幕上的东西」。
 *
 * <p><b>做法（三层）</b>：
 * <ol>
 *   <li>{@code ScreenEvent.Opening}：**第三方界面根本开不起来**（在 {@code setScreen} 之前就取消）；</li>
 *   <li>客户端每 tick：**已经开着的**第三方界面直接关掉（覆盖"开关打开前就存在"的情况）；</li>
 *   <li>{@code RenderGuiOverlayEvent.Pre}：**第三方命名空间的 HUD 叠加层**不画（血条/水印/假状态条之类）；
 *       另可用 {@code screenPurgeHideHud} 把**原版 HUD 也一起藏**（真正干净的屏幕）。</li>
 * </ol>
 *
 * <p><b>白名单**：原版界面（{@code net.minecraft.*}）、Forge（{@code net.minecraftforge.*}）、
 * 以及**我们自己的界面**（{@code com.terminalbane.*}，例如 K 菜单）**一律放行** —— 否则开关一开，
 * 连自己的控制台都用不了。</p>
 *
 * <p>自证 {@code line()}；台账 tag {@code screenPurge}。
 */
public final class ScreenPurge {

    /** 拦下的第三方界面次数。 */
    public static final AtomicLong SCREENS_BLOCKED = new AtomicLong();
    /** 关掉的"已经在屏上"的第三方界面次数。 */
    public static final AtomicLong SCREENS_CLOSED = new AtomicLong();
    /** 拦下的第三方叠加层次数。 */
    public static final AtomicLong OVERLAYS_BLOCKED = new AtomicLong();
    private static volatile java.util.Set<String> LAST_OVERLAYS = new java.util.HashSet<String>();

    private ScreenPurge() {
    }

    /** 开关是否打开（配置项，由 J 键翻转）。 */
    public static boolean on() {
        try {
            return com.terminalbane.core.BaneConfig.screenPurge;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 这个界面是不是"非原版"（要拦的）。 */
    public static boolean thirdParty(Screen s) {
        try {
            if (s == null) {
                return false;
            }
            String n = s.getClass().getName();
            return !allowed(n);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 白名单：原版 / Forge / 我方（含 K 菜单、召唤页、体检页等）。 */
    public static boolean allowed(String className) {
        if (className == null) {
            return true;
        }
        // 【修662】盟友 mod 的界面不拦（清屏模式默认关；开了也不该把友军菜单一起关掉）
        if (com.terminalbane.core.AllyMods.isAlly(className)) {
            return true;
        }
        return className.startsWith("net.minecraft.")
                || className.startsWith("net.minecraftforge.")
                || className.startsWith("com.terminalbane.")
                || className.startsWith("com.mojang.")
                || className.startsWith("org.lwjgl.");
    }

    /** 叠加层的命名空间要不要拦（非原版就拦）。 */
    public static boolean thirdPartyOverlay(net.minecraft.resources.ResourceLocation id) {
        try {
            if (id == null) {
                return false;
            }
            String ns = id.getNamespace();
            if (com.terminalbane.core.AllyMods.isAlly(ns)) {
                return false;   // 【修662】盟友的叠加层不拦
            }
            return !("minecraft".equals(ns) || "terminalbane".equals(ns) || "forge".equals(ns));
        } catch (Throwable t) {
            return false;
        }
    }

    /** J 键：翻转开关（带提示）。 */
    public static void toggle() {
        try {
            com.terminalbane.core.BaneConfig.screenPurge = !com.terminalbane.core.BaneConfig.screenPurge;
            com.terminalbane.core.BaneConfig.save();
            boolean on = com.terminalbane.core.BaneConfig.screenPurge;
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                // 【修1087】提示改成"可逆"口吻：实机有人按 J 后看到画面变黑，以为坏了、不知道再按一次能恢复。
                mc.player.displayClientMessage(Component.literal(on
                        ? "§5[元设定权柄] §a清屏模式 §l已开启§r§7：只拦第三方界面/叠加层，世界照常显示"
                        + "（§e再按 J 关闭§7）"
                        : "§5[元设定权柄] §c清屏模式 §l已关闭§r§7：恢复原状"), true);
                if (on && com.terminalbane.core.BaneConfig.screenPurgeFrameClear) {
                    mc.player.displayClientMessage(Component.literal(
                            "§e[修1087] §7「抹帧」层仍为开（screenPurgeFrameClear=true），画面会被清空；"
                                    + "不需要拦 GLSL 画屏就去配置里关掉它"), false);
                }
            }
            log("开关 → " + (on ? "开" : "关"), true);
        } catch (Throwable ignored) {
        }
    }

    /** 每 tick：把"已经在屏上"的第三方界面关掉。 */
    public static void tick() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.screen == null) {
                return;
            }
            // 【修1299】持剑/护体时的第三方死亡界面：与清屏开关、hudRescue 无关，见到就封+关。
            String cn1299 = mc.screen.getClass().getName();
            if (HostileScreenGuard.deathScreenToMute(cn1299)) {
                HostileScreenGuard.ban(cn1299, "修1299 第三方死亡界面（tick 兜底）");
                mc.setScreen(null);
                SCREENS_CLOSED.incrementAndGet();
                log("已关掉第三方死亡界面 " + cn1299, false);
                return;
            }
            if (!on()) {
                return;
            }
            if (thirdParty(mc.screen)) {
                String cls = mc.screen.getClass().getName();
                mc.setScreen(null);
                SCREENS_CLOSED.incrementAndGet();
                log("已关掉屏上的第三方界面 " + cls, false);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 叠加层被拦时调用（记账/自证）。 */
    public static void noteOverlay(net.minecraft.resources.ResourceLocation id) {
        try {
            OVERLAYS_BLOCKED.incrementAndGet();
            String s = String.valueOf(id);
            synchronized (LAST_OVERLAYS) {
                if (LAST_OVERLAYS.size() < 64) {
                    LAST_OVERLAYS.add(s);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void log(String msg, boolean always) {
        try {
            com.terminalbane.core.ActionLedger.record("screenPurge", msg);
            com.terminalbane.core.GuardEvents.reportThrottled("screenPurge",
                    "[修626-AE 清屏模式] " + msg);
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（体检页用）。 */
    public static String line() {
        try {
            String recent;
            synchronized (LAST_OVERLAYS) {
                recent = LAST_OVERLAYS.isEmpty() ? "无" : LAST_OVERLAYS.toString();
            }
            return "清屏模式=" + (on() ? "开" : "关")
                    + "｜拦界面" + SCREENS_BLOCKED.get() + "/已关" + SCREENS_CLOSED.get()
                    + "｜拦叠加层" + OVERLAYS_BLOCKED.get() + "（最近：" + recent + "）";
        } catch (Throwable t) {
            return "清屏模式=?";
        }
    }
}
