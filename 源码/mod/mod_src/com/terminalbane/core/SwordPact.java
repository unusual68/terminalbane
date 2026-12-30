package com.terminalbane.core;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.entity.player.Player;

/**
 * 【D1 · 2026-10-19】**剑契**：把“金身”从「背包里有没有剑」解耦成一条独立的、会过期的契约。
 *
 * <p><b>要治的单点</b>：现在所有保护都收敛到 {@code BaneGuard.holding()}（背包任意格有剑）。
 * 对手只要能清剑/换剑/把剑藏起来，免伤、免死、光环、补剑就会**同时**失效。
 * 补剑是事后补救，但“被清的那一瞬间”仍然裸奔（只有 10 秒 {@code LAST_SWORD} 宽限）。
 *
 * <p><b>做法</b>：每次确认“身上有剑”时，把剑契续期到 {@code now + swordPactSeconds}。
 * 之后即使剑被清掉，金身仍按契约继续生效 N 秒；补剑链只负责“把剑还你”，不再负责“维持金身”。
 * 契约只续不凭空产生（从没拿过剑的玩家不会有契约），失败方向保守（判定异常 = 不过期）。
 *
 * <p>与 {@code LAST_SWORD}（10 秒硬编码宽限）的关系：两者取“更晚者”，剑契默认 20 秒 ⇒ 实际窗口更宽，
 * 但**只在 {@code swordPact=true} 时**；关掉立即退回旧行为。
 */
public final class SwordPact {

    private static final com.terminalbane.core.CanonicalMap<Long> UNTIL = new com.terminalbane.core.CanonicalMap<Long>();
    /** 【CR85 · 取长补短】本局绑定：拿过一次剑就进这个集合（外部模组 的等价物）。 */
    /** 【修806】守卫容器（剑契记忆，清空等于所有人都掉金身）。 */
    private static final GuardedSet<UUID> BOUND = new GuardedSet<UUID>();

    private SwordPact() {
    }

    /** 确认“身上有剑”时续期（由 BaneGuard.protectedNow / holding 路径调用）。 */
    public static void refresh(Player player) {
        try {
            if (!DefenseSeal.swordPact() || player == null) {
                return;
            }
            // 【CR85】先记本局绑定：粘性契约与“秒数”无关（秒数=0 也能只靠绑定生效）
            if (DefenseSeal.swordPactSticky()) {
                BOUND.add(player.getUUID());
            }
            double sec = DefenseSeal.swordPactSeconds();
            if (sec <= 0.0D) {
                UNTIL.remove(player.getUUID());
                return;
            }
            if (UNTIL.size() > 64) {
                UNTIL.clear(); // 有界：换局/多人也不涨
            }
            UNTIL.put(player.getUUID(), Long.valueOf(
                    TrustedClock.monoMillis() + (long) (Math.min(600.0D, sec) * 1000.0D)));
        } catch (Throwable ignored) {
            /* 允许：续期失败只会退回旧判据（不影响主流程） */
        }
    }

    /** 契约是否还在有效期内。 */
    public static boolean active(Player player) {
        try {
            if (!DefenseSeal.swordPact() || player == null) {
                return false;
            }
            // 【CR85】粘性契约：本局绑定过 ⇒ 即使 UNTIL 过期也继续保护（外部模组 的等价物）
            if (DefenseSeal.swordPactSticky() && BOUND.contains(player.getUUID())) {
                return true;
            }
            Long t = UNTIL.get(player.getUUID());
            if (t == null) {
                return false;
            }
            if (TrustedClock.monoMillis() <= t.longValue()) {
                return true;
            }
            UNTIL.remove(player.getUUID());
            return false;
        } catch (Throwable ignored) {
            return true; // 失败即保守：契约判定异常时按“仍有效”处理（fail-closed）
        }
    }

    /** 剩余毫秒（界面/自证用；无契约返回 0）。 */
    public static long remainingMs(Player player) {
        try {
            Long t = UNTIL.get(player.getUUID());
            if (t == null) {
                return 0L;
            }
            return Math.max(0L, t.longValue() - TrustedClock.monoMillis());
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /** 主动清除（死亡/换世界/被判定为异常时）。 */
    public static void clear(UUID id) {
        // 【修693】剑契是死亡免疫的身份层：外部清空 = 让持剑玩家变成 unprotected。
        if (!CallerGuard.isImmediateInternalCaller()) {
            CallerGuard.report("SwordPact.clear", "外部清空剑契");
            return;
        }
        try {
            if (id != null) {
                UNTIL.remove(id);
                BOUND.remove(id);
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    public static void clearAll() {
        if (!CallerGuard.isImmediateInternalCaller()) {
            CallerGuard.report("SwordPact.clearAll", "外部清空剑契");
            return;
        }
        try {
            UNTIL.clear();
            BOUND.reset();
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    /** 自证行片段。 */
    public static String line() {
        try {
            return "剑契=" + (DefenseSeal.swordPact()
                    ? "ON/" + (int) DefenseSeal.swordPactSeconds() + "s" + (DefenseSeal.swordPactSticky() ? "/粘性" : "")
                    : "OFF")
                    + "（在案 " + UNTIL.size() + " 人/绑定 " + BOUND.size() + " 人）";
        } catch (Throwable t) {
            return "剑契=?";
        }
    }
}
