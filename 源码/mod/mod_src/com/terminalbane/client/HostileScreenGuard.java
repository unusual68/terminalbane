package com.terminalbane.client;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.ActionLedger;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;

/**
 * 【修1121 · 2026-12-07】**反复弹出的第三方界面 ⇒ 会话内封禁**（治「死亡界面一直闪」）。
 *
 * <p><b>这局要治的现象</b>（16:13:44 ~ 16:14:20，latest_game.log）：全知之刃的持有者脚本
 * {@code IlllIllllII.lllIlIlllIl.IIIIIlIIlIl.lIlIlIIlIIl.lIlllIlIIll#execute} 在**物品 tick** 里
 * 每 ~200ms 做一轮：{@code setHealth(0)}（被写血闸拦）→ {@code discard/setRemoved}
 * （被移除闸拦）→ {@code kick @s}（被防踢拦）→ **推一个自己的死亡界面**
 * {@code IlllIllllII.lllIlIlllIl.IIIIIlIIlIl.IlIIIllIlIl}。
 *
 * <p>我们的 {@code DeathScreenWatch} 每 200ms 把界面关掉一次，对手下一轮又推 ⇒
 * **屏幕 4~5 Hz 一开一关**，玩家看到的就是"死亡界面一直闪"（日志：10 秒内同 key 另被抑制 44~45 条）。
 *
 * <p><b>为什么既有的两道闸没拦住</b>：
 * <ol>
 *   <li>{@code DeathScreenGateMixin} 的判据是"类名像死亡界面"或"此刻 deathTime>0"；对手的类名
 *       是全混淆的 {@code IlIIIllIlIl}，而我们的客户端血量钉把 {@code deathTime} 清成 0 ⇒ 两条都不成立；</li>
 *   <li>{@code DeathScreenWatch} 只会**关已经开着的门**（事后），关门与开门赛跑 ⇒ 闪。</li>
 * </ol>
 *
 * <p><b>本类刀法</b>：把"反复弹"本身当判据 —— 同一第三方界面类在 5 秒内出现第 2 次，
 * 或**持剑 + 5 秒内出现过死亡态**时由第三方 tick/脚本推屏（不是按键、不是网络包）⇒
 * **会话内封禁该类**：{@code setScreen} 直接取消（门都开不了），{@code ScreenEvent.Render.Pre}
 * 直接不画（就算对手绕过 setScreen 直写字段，也只是一张不显示的屏）。重启客户端自动恢复。
 *
 * <p><b>安全边界</b>：只碰**第三方**界面（原版 / Forge / Mojang / LWJGL / 我方 / 盟友一律放行）；
 * 按键打开（{@code KeyboardHandler}/{@code MouseHandler}/{@code KeyMapping}/{@code Screen} 栈）
 * 与网络包打开（{@code ClientPacketListener} 栈）不参与"推屏"判据；总闸 {@code screenBanGuard} 关掉即完全恢复原版。
 */
public final class HostileScreenGuard {

    /** 已封禁的界面类名（会话内）。 */
    private static final Set<String> BANNED = ConcurrentHashMap.newKeySet();
    /** 类名 → [最近一次出现时刻, 累计次数]。 */
    private static final Map<String, long[]> SEEN = new ConcurrentHashMap<>();
    /** 类名 → 最近一次 setScreen 的来源（{@link #ORIGIN_INPUT} 等）。 */
    private static final Map<String, Integer> LAST_ORIGIN = new ConcurrentHashMap<>();
    private static final AtomicLong BANS = new AtomicLong();
    private static final AtomicLong CANCELLED = new AtomicLong();
    private static final AtomicLong MUTED = new AtomicLong();
    /** 最近一次"客户端处于死亡态"的时刻（deathTime>0 / 血≤0 / 服务端真死标）。 */
    private static volatile long lastDyingMs;
    /** 【20261227 热修】最近一次真实键盘/鼠标输入的时刻（用于识别"按键触发的 tick 轮询面板"）。 */
    private static volatile long lastUserInputMs;
    private static volatile String lastBan = "";

    private HostileScreenGuard() {
    }

    public static boolean enabled() {
        try {
            return BaneConfig.screenBanGuard;
        } catch (Throwable t) {
            return true;   // 配置读不到时按开处理：这条只影响第三方界面，误伤面很小
        }
    }

    /** 是不是"第三方界面"（要判的）；原版 / Forge / Mojang / LWJGL / 我方 / 盟友都放行。 */
    public static boolean thirdParty(String cn) {
        if (cn == null || cn.isEmpty()) {
            return false;
        }
        if (cn.startsWith("net.minecraft.") || cn.startsWith("net.minecraftforge.")
                || cn.startsWith("com.terminalbane.") || cn.startsWith("com.mojang.")
                || cn.startsWith("org.lwjgl.")) {
            return false;
        }
        try {
            if (com.terminalbane.core.AllyMods.isAlly(cn)) {
                return false;
            }
        } catch (Throwable ignored) {
            /* 允许：盟友名单读不到时按"非盟友"处理（下面还有类名/来源两道判据兜底） */
        }
        return true;
    }

    /**
     * 每客户端 tick 调一次：记住"刚刚出现过死亡态"。
     *
     * <p>为什么不能只看调用瞬间：我们的客户端血量钉/死亡计时清零会在**同一 tick 内**把
     * {@code deathTime} 按回 0，等对手 200ms 后推屏时已经读不到了（这正是修1119 判据在这局失效的原因）。
     */
    public static void noteState(net.minecraft.client.Minecraft mc) {
        try {
            if (mc == null || mc.player == null) {
                return;
            }
            boolean dying = mc.player.deathTime > 0 || mc.player.getHealth() <= 0.0F;
            if (!dying) {
                dying = com.terminalbane.core.ServerDeathMark.active();
            }
            if (dying) {
                lastDyingMs = TrustedClock.monoMillis();
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就保持上一次记忆，不清零（宁可多记 5 秒，也不漏推屏） */
        }
    }

    /** 最近 windowMs 内是否出现过死亡态。 */
    public static boolean recentDying(long windowMs) {
        long t = lastDyingMs;
        return t != 0L && TrustedClock.monoMillis() - t <= windowMs;
    }

    public static boolean banned(String cn) {
        return cn != null && BANNED.contains(cn);
    }

    /**
     * 【修1299】持我方剑（吞真死开启）或护体 ⇒ 第三方死亡/结算界面一帧都不该出现。
     *
     * <p>不依赖 {@code hudRescue}（用户把它关了）：有剑/护体就保护，没有就完全放行。
     */
    public static boolean deathShielded(net.minecraft.client.Minecraft mc) {
        try {
            if (mc == null || mc.player == null) {
                return false;
            }
            if (com.terminalbane.core.HolderWard.wardedNow(mc.player)) {
                return true;
            }
            return BaneConfig.swallowRealDeath
                    && com.terminalbane.core.BaneGuard.holding(mc.player)
                    && !com.terminalbane.core.ServerDeathMark.forced();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1299】该第三方死亡/结算界面是否应被首帧封禁 + 不画。 */
    public static boolean deathScreenToMute(String cn) {
        if (!enabled() || !thirdParty(cn) || !DeathScreenPurge.isDeathish(cn)) {
            return false;
        }
        return deathShielded(net.minecraft.client.Minecraft.getInstance());
    }

    /**
     * 记录"这个界面是谁推的"（由 {@code DeathScreenGateMixin} 在 setScreen 处调）。
     *
     * <p>为什么要有它：按键打开的正常界面（配置/背包/任务书）可能被玩家反复开关，
     * 不能因为"5 秒内开了两次"就封禁。只有**不是按键打开**的界面才参与"反复弹"判据。
     */
    public static void noteOrigin(String cn, int origin) {
        try {
            if (cn != null) {
                LAST_ORIGIN.put(cn, origin);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 这一类界面最近一次是不是**玩家按键**打开的（按键界面不参与封禁判据）。 */
    public static boolean openedByUser(String cn) {
        if (cn == null) {
            return false;
        }
        // 【20261227 热修】800ms 内有真实键鼠输入 ⇒ 按玩家意图处理（很多模组面板在 ClientTick 里轮询按键，
        //   栈里看不到 KeyboardHandler/KeyMapping；旧判据会把它们误判成脚本推屏并封禁）。
        if (recentUserInput(800L)) {
            return true;
        }
        Integer o = LAST_ORIGIN.get(cn);
        return o != null && o == ORIGIN_INPUT;
    }

    /**
     * 看到一个第三方界面（哨兵每 200ms 调）：同类名 5 秒内重复出现 ⇒ 封禁。
     *
     * @return 该界面当前是否已封禁
     */
    public static boolean observe(String cn) {
        if (!enabled() || !thirdParty(cn)) {
            return false;
        }
        if (BANNED.contains(cn)) {
            return true;
        }
        // 玩家自己按键开出来的界面（配置/任务书/背包扩展）不算"反复弹"——反复开关是正常操作。
        if (openedByUser(cn)) {
            return false;
        }
        long now = TrustedClock.monoMillis();
        if (SEEN.size() > 128) {
            SEEN.clear();   // 有界：正常局里第三方界面类不会超过十几个
        }
        long[] slot = SEEN.get(cn);
        if (slot == null) {
            SEEN.put(cn, new long[]{now, 1L});
            return false;
        }
        slot[1]++;
        boolean repeat = now - slot[0] <= 5000L;
        slot[0] = now;
        if (repeat) {
            ban(cn, "5 秒内重复弹出（第 " + slot[1] + " 次）");
            return true;
        }
        return false;
    }

    /** 封禁一个界面类（幂等）。 */
    public static void ban(String cn, String why) {
        try {
            if (!enabled() || !thirdParty(cn)) {
                return;
            }
            if (!BANNED.add(cn)) {
                return;
            }
            long n = BANS.incrementAndGet();
            String writer = "";
            try {
                writer = com.terminalbane.core.Exterminate.firstRealFrame();
            } catch (Throwable ignored) {
            }
            lastBan = cn + "｜" + why + "｜推屏者=" + writer;
            try {
                ActionLedger.record("screenBan", "封禁反复弹出的第三方界面：" + cn + "｜" + why + "｜推屏者=" + writer);
            } catch (Throwable ignored) {
            }
            GuardEvents.reportThrottled("screen-ban:" + cn,
                    "§5[元设定权柄] §e[修1121 界面封禁] §f" + cn + "§7（" + why + "）"
                            + "⇒ 本会话内不再创建、不再绘制；重启客户端恢复。累计 " + n + " 个。");
        } catch (Throwable ignored) {
        }
    }

    /** 这一帧要不要"静音"这个界面（不画）。 */
    public static boolean muteRender(String cn) {
        return enabled() && BANNED.contains(cn);
    }

    public static void noteCancelled() {
        CANCELLED.incrementAndGet();
    }

    public static void noteMuted() {
        MUTED.incrementAndGet();
    }

    /** 推屏来源：按键/鼠标（正常开界面）、网络包（服务端要求）、其它（tick/脚本推屏）。 */
    public static final int ORIGIN_INPUT = 0;
    public static final int ORIGIN_PACKET = 1;
    public static final int ORIGIN_SCRIPT = 2;

    /** 【20261227 热修】键盘/鼠标原始输入事件（由 ClientEvents 订阅）记一次；只记时间，不存按键内容。 */
    public static void noteUserInput() {
        try {
            lastUserInputMs = TrustedClock.monoMillis();
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 最近 windowMs 内是否有真实输入；用于把"按键触发、由 tick 轮询打开"的第三方面板认成玩家意图。 */
    public static boolean recentUserInput(long windowMs) {
        long t = lastUserInputMs;
        return t != 0L && TrustedClock.monoMillis() - t <= windowMs;
    }

    /**
     * 看**谁在调 setScreen**（只看前 48 帧，开销可忽略：setScreen 本身很少调）。
     *
     * <p>正常玩家开界面一定经过 {@code KeyboardHandler}/{@code MouseHandler}/{@code KeyMapping}，
     * 或由已打开界面的按钮点击（栈里有 {@code Screen}）；服务端要求开界面走 {@code ClientPacketListener}。
     * 两者都不是 ⇒ tick/脚本在推屏。
     */
    public static int origin() {
        try {
            // 【20261227 热修】很多模组的面板由 ClientTick 轮询按键打开（栈里没有 KeyboardHandler），
            //   旧判据会误判成 ORIGIN_SCRIPT ⇒ 重复出现后封禁本会话。800ms 内有真实键鼠输入即按
            //   玩家输入处理；不按任何模组名/类名特判。
            if (recentUserInput(800L)) {
                return ORIGIN_INPUT;
            }
            return StackWalker.getInstance().walk(frames -> {
                Iterator<StackWalker.StackFrame> it = frames.iterator();
                for (int i = 0; i < 48 && it.hasNext(); i++) {
                    String c = it.next().getClassName();
                    if (c.startsWith("net.minecraft.client.KeyboardHandler")
                            || c.startsWith("net.minecraft.client.MouseHandler")
                            || c.startsWith("net.minecraft.client.KeyMapping")
                            || c.startsWith("net.minecraft.client.gui.screens.Screen")
                            || c.startsWith("net.minecraft.client.gui.components.")
                            || c.startsWith("net.minecraft.client.gui.screens.inventory.")) {
                        return ORIGIN_INPUT;
                    }
                    if (c.startsWith("net.minecraft.client.multiplayer.ClientPacketListener")) {
                        return ORIGIN_PACKET;
                    }
                }
                return ORIGIN_SCRIPT;
            });
        } catch (Throwable t) {
            return ORIGIN_SCRIPT;
        }
    }

    public static String summary() {
        try {
            if (BANS.get() == 0 && CANCELLED.get() == 0 && MUTED.get() == 0) {
                return "界面封禁=0";
            }
            return "界面封禁=" + BANS.get() + "/拦开=" + CANCELLED.get() + "/静音帧=" + MUTED.get()
                    + (lastBan.isEmpty() ? "" : "（最近：" + lastBan + "）");
        } catch (Throwable t) {
            return "界面封禁=?";
        }
    }
}
