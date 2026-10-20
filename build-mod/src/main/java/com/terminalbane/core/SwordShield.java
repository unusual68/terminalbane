package com.terminalbane.core;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

/**
 * 【D2 · 2026-10-19】**护盾池**：给剑一个“能被打穿、但很能扛”的中间档，而不是永远全免疫。
 *
 * <p>为什么要这个档：全免疫（{@code damageMode=0}）让任何实验都变成“打不死的靶子”，
 * 分不清是对手弱还是自己不会死；而完全关防御（{@code labMode}）又太脆。
 * 中间档 = **伤害先进护盾池（默认 240 点），池破后进入 2 秒脆弱期**（金身/护盾都不生效，伤害按原版结算），
 * 5 秒后开始回盾（12 点/秒）。
 *
 * <p><b>与 HolderWard 的关系</b>：{@code damageMode != 0} 时 {@code HolderWard.active()} 返回 false
 * ⇒ 读取锚定/移除闸/硬免疫整层让路；免死也只在 {@code damageMode=0} 时接管。
 * 这样“护盾档”是真的会掉血、真的会死（但比裸装强得多），适合做 A/B。
 *
 * <p>默认 {@code damageMode=0} ⇒ 不改变现有手感；要体验中间档在剑技V 页切“护盾池”。
 */
public final class SwordShield {

    /** [0]=当前池，[1]=破盾时刻，[2]=开始回盾时刻，[3]=脆弱期截止。 */
    private static final Map<UUID, double[]> STATE = new ConcurrentHashMap<>();

    private SwordShield() {
    }

    /** 是否处于“破盾脆弱期”（这期间金身/护盾都不生效）。 */
    public static boolean vulnerable(Player p) {
        try {
            if (p == null || BaneConfig.damageMode != 1) {
                return false;
            }
            double[] s = STATE.get(p.getUUID());
            return s != null && TrustedClock.monoMillis() < (long) s[3];
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 吸收一次伤害。
     *
     * @return 剩余未被吸收的伤害（0 = 全挡住；&gt;0 = 池已破，这一击按剩余值打进来）
     */
    public static double absorb(Player p, double amount) {
        try {
            if (p == null || amount <= 0.0D || BaneConfig.damageMode != 1) {
                return amount;
            }
            long now = TrustedClock.monoMillis();
            double[] s = STATE.computeIfAbsent(p.getUUID(), k -> new double[]{BaneConfig.shieldPoints, 0.0D, 0.0D, 0.0D});
            if (now < (long) s[3]) {
                return amount; // 脆弱期：不吸
            }
            double left = amount - s[0];
            if (left <= 0.0D) {
                s[0] -= amount;
                s[1] = now;
                return 0.0D;
            }
            // 池破：进入脆弱期，这一击的剩余伤害原样打进来
            s[0] = 0.0D;
            s[1] = now;
            s[2] = now + (long) (Math.max(1.0D, BaneConfig.shieldRefillSeconds) * 1000.0D);
            s[3] = now + (long) (Math.max(0.2D, BaneConfig.shieldBreakSeconds) * 1000.0D);
            try {
                p.displayClientMessage(Component.literal(
                        "§c§l[元设定权柄] §r§f护盾破碎 §7⇒ §c脆弱 " + BaneConfig.shieldBreakSeconds
                                + " 秒§7（这期间金身不生效）"), true);
            } catch (Throwable ignored) {
                /* 允许：提示失败不影响结算 */
            }
            GuardEvents.reportThrottled("shieldBreak", "护盾池破碎 ⇒ 脆弱期 "
                    + BaneConfig.shieldBreakSeconds + " 秒（伤害按原版结算）");
            return left;
        } catch (Throwable t) {
            SilentWatch.note("SwordShield.absorb", t);
            return amount;
        }
    }

    /** 每 tick：回盾（破盾后等待 refillSeconds 再开始，满池封顶）。 */
    public static void tick(Player p) {
        try {
            if (p == null || BaneConfig.damageMode != 1) {
                return;
            }
            long now = TrustedClock.monoMillis();
            double max = Math.max(1.0D, BaneConfig.shieldPoints);
            double[] s = STATE.computeIfAbsent(p.getUUID(), k -> new double[]{max, 0.0D, 0.0D, 0.0D});
            if (now < (long) s[3] || now < (long) s[2]) {
                return; // 脆弱期/等待回盾期
            }
            if (s[0] < max) {
                s[0] = Math.min(max, s[0] + Math.max(0.0D, BaneConfig.shieldRegen) / 20.0D);
            }
        } catch (Throwable ignored) {
            /* 允许：回盾失败下一 tick 再算 */
        }
    }

    public static double pool(Player p) {
        try {
            double[] s = p == null ? null : STATE.get(p.getUUID());
            return s == null ? Math.max(0.0D, BaneConfig.shieldPoints) : s[0];
        } catch (Throwable ignored) {
            return 0.0D;
        }
    }

    public static void clear(UUID id) {
        try {
            if (id != null) {
                STATE.remove(id);
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    public static void clearAll() {
        try {
            STATE.clear();
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    public static String line() {
        try {
            int mode = BaneConfig.damageMode;
            return "防御档=" + (mode == 0 ? "金身" : mode == 1 ? "护盾池" : "关")
                    + (mode == 1 ? "（" + (int) BaneConfig.shieldPoints + "点/回"
                    + (int) BaneConfig.shieldRegen + "每秒）" : "");
        } catch (Throwable t) {
            return "防御档=?";
        }
    }
}
