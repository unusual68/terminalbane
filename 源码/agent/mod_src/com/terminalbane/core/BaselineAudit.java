package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修367-W33 · 基线投毒防护（baseline poisoning）】（红队第十一轮 W33）
 *
 * <p>推演结论：{@code ModeGuard:55}／{@code AbilityBaseline:50}／{@code GuardTicker:84,100}／
 * {@code FieldIsolation:84}／{@code WorldGenGuard:57} —— **全部"首次见到的值直接当基线，零合理性校验"**。
 * 对手只要**抢在我方首次采样之前**把值改成恶意值（gameType／abilities／gameRule／我方开关），
 * 我方**从此永远认为"正常"** ⇒ 自愈链的**根基被投毒**。
 *
 * <p>★诚实样板：{@code AttributeBaseline} 用**硬编码 20.0** 当基线 ⇒ **天然抗投毒** ——
 * 这正好说明「**硬判据 > 采样基线**」。
 *
 * <p>刀法：各基线建立点调用本类做**合理性检查**（值本身是否已经"不可能正常"）；
 * 命中 ⇒ 记账 ＋ 告警 `[修367-W33 基线投毒]`（**只告警**：不强行改基线，避免误伤合法玩法）。
 */
public final class BaselineAudit {

    private static final AtomicLong SUSPECTS = new AtomicLong();
    private static volatile String lastNote = "";

    private BaselineAudit() {
    }

    /** 记账 ＋ 告警：某处「基线值本身就是恶意值」。 */
    public static void suspect(String what) {
        try {
            long n = SUSPECTS.incrementAndGet();
            lastNote = what;
            GuardEvents.reportThrottled("baselineaudit367",
                    "[修367-W33 基线投毒] " + what + "（第 " + n + " 处）⇒ 基线本身已被写成恶意值，"
                            + "该守卫会永远认为「正常」（采样基线天生可被投毒；硬判据不受影响）");
        } catch (Throwable t) {
            SilentWatch.note("BaselineAudit.suspect", t);
        }
    }

    /** 游戏模式基线：旁观模式当基线 ⇒ 剑直接不能攻击。 */
    public static void checkModeBase(String name) {
        try {
            if ("SPECTATOR".equals(name)) {
                suspect("游戏模式基线=SPECTATOR ⇒ 剑将永远无法攻击");
            }
        } catch (Throwable t) {
            SilentWatch.note("BaselineAudit.mode", t);
        }
    }

    /** abilities 基线合理性。 */
    public static void checkAbilitiesBase(boolean invulnerable, boolean instabuild, boolean mayfly,
                                          boolean flying, double walk) {
        try {
            if (invulnerable) {
                suspect("abilities 基线 invulnerable=true ⇒ 处决免伤将成为常态");
            }
            if (instabuild) {
                suspect("abilities 基线 instabuild=true");
            }
            if (flying && !mayfly) {
                suspect("abilities 基线 flying=true 但 mayfly=false（非法组合）");
            }
            if (walk < 0.05D) {
                suspect("abilities 基线 walkSpeed=" + walk + "（≈ 走不动）");
            }
        } catch (Throwable t) {
            SilentWatch.note("BaselineAudit.abilities", t);
        }
    }

    /** 我方开关基线：安全底线开关的基线是 false（防线在基线里就是关的）。 */
    public static void checkSwitchBase(String field, boolean value) {
        try {
            if (!value) {
                suspect("开关基线 " + field + "=false ⇒ 我方防线开关在基线里就是关的（可能被改后当基线）");
            }
        } catch (Throwable t) {
            SilentWatch.note("BaselineAudit.switch", t);
        }
    }

    /** 游戏规则快照合理性：「玩家无敌」组合。 */
    public static void checkRulesBase(String fallDamage, String fireDamage, String naturalRegen) {
        try {
            if ("false".equals(fallDamage) && "false".equals(fireDamage)) {
                suspect("gameRule 基线 fallDamage=false 且 fireDamage=false（玩家=无敌组合）");
            } else if ("false".equals(naturalRegen)) {
                suspect("gameRule 基线 naturalRegeneration=false（不回血）");
            }
        } catch (Throwable t) {
            SilentWatch.note("BaselineAudit.rules", t);
        }
    }

    /** 可疑基线累计处数。 */
    public static long suspects() {
        return SUSPECTS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = SUSPECTS.get();
            if (n == 0L) {
                return "基线审计=正常";
            }
            return "基线可疑=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "基线审计=?";
        }
    }
}