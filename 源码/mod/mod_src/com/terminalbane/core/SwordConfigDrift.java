package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 【P2 · 2026-10-19】**剑配置漂移自证**：把“实机值 ≠ 代码默认值”的剑相关键，在进世界时打一行出来。
 *
 * <p>动机（实测）：实机 {@code swordStormShield=false}（代码默认 true ⇒ 护盾其实没开）、
 * {@code swordEnchants=true}（默认 false）、{@code attackRange=64}（默认 32）……
 * 这些“更强/更弱”的值散在 7KB 的 properties 里，界面上不显眼，于是“以为开着其实没开 / 以为默认其实超模”。
 *
 * <p>只报**会造成误判**的几项（不是全量 diff，避免刷屏）；每局一次；只观测，不改配置。
 */
public final class SwordConfigDrift {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");
    // 【修1020】"每局一次"闩改 final 容器：旧写法是非 final 静态布尔，会被对手每刀字段回滚清成 false
    //   ⇒ 同一局反复打印（11:57 局跑1→跑4），也让"一次性自证"失去意义。
    private static final java.util.concurrent.atomic.AtomicBoolean DONE =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private SwordConfigDrift() {
    }

    /** 每局调一次（内部只跑一次）。 */
    public static void checkOnce() {
        if (!DONE.compareAndSet(false, true)) {
            return;
        }
        try {
            StringBuilder sb = new StringBuilder();
            cmpBool(sb, "swordStormShield", BaneConfig.swordStormShield, true);
            cmpBool(sb, "swordEnchants", BaneConfig.swordEnchants, false);
            cmpBool(sb, "immuneDamage", BaneConfig.immuneDamage, true);
            cmpBool(sb, "immuneDeath", BaneConfig.immuneDeath, true);
            cmpBool(sb, "labMode", BaneConfig.labMode, false);
            cmpDouble(sb, "attackRange", BaneConfig.attackRange, 32.0D);
            cmpDouble(sb, "regenPerTick", BaneConfig.regenPerTick, 0.5D);
            cmpDouble(sb, "swordYaHoldPurgeRadius", BaneConfig.swordYaHoldPurgeRadius, 64.0D);
            cmpDouble(sb, "swordSwingBroadcastRange", BaneConfig.swordSwingBroadcastRange, 32.0D);
            cmpDouble(sb, "swordPactSeconds", BaneConfig.swordPactSeconds, 20.0D);
            cmpDouble(sb, "damageMode", BaneConfig.damageMode, 0.0D);
            // 【D1/D2/A1/A2/O2 · 2026-10-19】每次进世界固定打一行“加强档实况”，不只报漂移
            String features = SwordPact.line() + "｜" + SwordShield.line() + "｜"
                    + AttackRetry.line() + "｜" + RebuildWatch.line() + "｜" + InventoryPulse.line()
                    + "｜" + DefenseSelfCheck.line() + "｜" + NbtMarkAudit.line();
            String line = (sb.length() == 0
                    ? "【P2 剑配置】全部为代码默认"
                    : "【P2 剑配置漂移】实机值≠代码默认：" + sb + " ⇒ 这些是当前生效值，不是默认值")
                    + "｜" + features;
            LOG.info("[TerminalBane] {}", line);
            try {
                ActionLedger.record("swordConfigDrift", line);
            } catch (Throwable ignored) {
            /* 允许：观测/清理失败不影响主流程 */
            }
            try {
                GuardEvents.reportThrottled("sworddrift", line);
            } catch (Throwable ignored) {
            /* 允许：观测/清理失败不影响主流程 */
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordConfigDrift.checkOnce", t);
        }
    }

    private static void cmpBool(StringBuilder sb, String key, boolean live, boolean def) {
        if (live != def) {
            sep(sb).append(key).append('=').append(live).append("（默认").append(def).append('）');
        }
    }

    private static void cmpDouble(StringBuilder sb, String key, double live, double def) {
        if (Math.abs(live - def) > 1.0E-6D) {
            sep(sb).append(key).append('=').append(live).append("（默认").append(def).append('）');
        }
    }

    private static StringBuilder sep(StringBuilder sb) {
        if (sb.length() > 0) {
            sb.append("；");
        }
        return sb;
    }
}
