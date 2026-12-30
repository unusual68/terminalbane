package com.terminalbane.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 【修374】《W21 状态对账》的**客户端侧直接调用版**。
 *
 * <p><b>为什么要单独一个类</b>：原实现（修354）在 {@code core/StateProbe} 里用**反射 + 字符串方法名**
 * 取 {@code Minecraft.getInstance()} / {@code player} / {@code getSingleplayerServer()} …
 * —— 但运行时环境是 **SRG 命名**（方法名是 {@code m_91087_} 这类），字符串不会被重映射
 * ⇒ 每 2 秒抛一次 {@code NoSuchMethodException: net.minecraft.client.Minecraft.getInstance()}
 * ⇒ **W21 状态对账实际上一次都没工作过**（本局实机铁证：静默异常=9、守卫异常热点=StateProbe.tick×9）。
 *
 * <p>修法：把「读两端状态」这件事搬到 {@code client} 包，用**编译期直接调用**写
 * （直接调用会被 Forge 在加载期重映射成 SRG，天然正确）；{@code core/StateProbe} 侧仍然
 * 只保留计数与上报（它可以被服务端加载 ⇒ 铁律：core 不得符号引用 client 包，故用反射调用**我方自己的**这个类）。
 */
public final class StateProbeClient {

    /** 血量容差（与 core 侧原实现一致）。 */
    private static final double TOL = 0.5D;

    /** 【修398】连续不一致轮数（2 秒/轮）达阈值才报；瞬态不报。 */
    private static final int NEED = 3;
    private static int hpStreak;
    private static int foodStreak;
    private static int specStreak;

    private StateProbeClient() {
    }

    /**
     * 【修398】「免死救命窗口」判定：服务端血量 ≤0 且我方**免死/带剑护体**在生效
     * ⇒ 这是 `BaneGuard.onPlayerTick` 的救命窗口（`health<=0 ⇒ setHealth(max)`）的瞬态，
     * **不算状态包被篡改**（本局实机 11:46:23 那条就是这样来的）。
     */
    private static boolean rescueWindow(ServerPlayer sp) {
        try {
            if (sp.getHealth() > 0.0F) {
                return false;
            }
            if (com.terminalbane.core.BaneConfig.immuneDeath) {
                return true;
            }
            // 带剑护体（与 protectedNow 同口径：手持终端剑）
            try {
                net.minecraft.world.item.ItemStack st = sp.getMainHandItem();
                if (st != null && !st.isEmpty()) {
                    net.minecraft.resources.ResourceLocation rl =
                            net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(st.getItem());
                    if (rl != null && rl.getPath().contains("bane_sword")) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 客户端每 tick 调用（2 秒节流由 core 侧 StateProbe.tickClient 负责）。 */
    public static void tick() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            LocalPlayer cp = mc.player; // 客户端玩家（可能为 null）
            if (cp == null) {
                return;
            }
            MinecraftServer srv = mc.getSingleplayerServer();
            if (srv == null) {
                return; // 专用服务器 / 未进单机世界
            }
            ServerPlayer sp = srv.getPlayerList().getPlayer(cp.getUUID());
            if (sp == null) {
                return;
            }
            // ① 血量（【修398】免死救命窗口豁免 + 连续 3 轮（≈6 秒）确认才报）
            double cd = cp.getHealth();
            double sd = sp.getHealth();
            if (Math.abs(cd - sd) > TOL) {
                if (rescueWindow(sp)) {
                    hpStreak = 0;
                    com.terminalbane.core.StateProbe.exempt(
                            "血量救命窗口：客户端=" + cd + " / 服务端=" + sd
                                    + "（服务端刚被打到 0，同 tick 会被免死救命拉回；非状态包被篡改）");
                } else if (++hpStreak >= NEED) {
                    hpStreak = 0;
                    com.terminalbane.core.StateProbe.report("血量不一致：客户端=" + cd + " / 服务端=" + sd
                            + "（连续 " + NEED + " 轮未恢复）");
                }
            } else {
                hpStreak = 0;
            }
            // ② 饥饿
            int cf = cp.getFoodData().getFoodLevel();
            int sf = sp.getFoodData().getFoodLevel();
            if (cf != sf) {
                if (++foodStreak >= NEED) {
                    foodStreak = 0;
                    com.terminalbane.core.StateProbe.report("饥饿不一致：客户端=" + cf + " / 服务端=" + sf);
                }
            } else {
                foodStreak = 0;
            }
            // ③ 是否旁观（游戏模式是否同步）
            boolean cs = cp.isSpectator();
            boolean ss = sp.isSpectator();
            if (cs != ss) {
                if (++specStreak >= NEED) {
                    specStreak = 0;
                    com.terminalbane.core.StateProbe.report("旁观状态不一致：客户端=" + cs + " / 服务端=" + ss);
                }
            } else {
                specStreak = 0;
            }
        } catch (Throwable t) {
            // 关键路径留痕（修294 分级留痕：首条必打 + 同点位 30 秒一条）
            com.terminalbane.core.SilentWatch.note("StateProbeClient.tick", t);
        }
    }
}