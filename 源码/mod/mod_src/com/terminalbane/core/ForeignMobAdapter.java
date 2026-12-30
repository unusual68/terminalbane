package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修914】**外部模组适配入口（兼容壳）**。
 *
 * <p>历史：修904/910/912 在这里写过 ds / 某状态模组 的点名实现（硬编码类名 + 专属断点）。
 * 修914 起全部下沉到 {@code com.terminalbane.core.ledger}：
 * {@link com.terminalbane.core.ledger.LedgerRegistry} 用**结构/行为探测**自动识别
 * 「守卫集合 / 真值-皮囊 / 内核钳制 / 字段镜像」四种形状，本类只保留原方法签名，
 * 让 {@link BaneCore} 的调用点零改动。
 *
 * <p>本文件**不得**再出现任何外部模组的类名字面量（由 `tests/test_generic_adapters.py` 守卫）。
 */
public final class ForeignMobAdapter {

    private ForeignMobAdapter() {
    }

    /** 能适配就处决（返回 true = 已处理，调用方立即结束本条链）。 */
    public static boolean attemptKill(Entity target, Player actor) {
        try {
            // 【修914】防御决策走封条（禁止直读 BaneConfig 的 sealed 字段）
            if (target == null || DefenseSeal.safeMode() || !BaneConfig.combatMaster) {
                return false;
            }
            return com.terminalbane.core.ledger.LedgerRegistry.kill(target, actor);
        } catch (Throwable t) {
            SilentWatch.note("ForeignMobAdapter.attemptKill", t);
            return false;
        }
    }

    /** 改血：把外部账本/字段写到指定值（不强制移除）。 */
    public static boolean setHealthOnly(Entity target, float value) {
        try {
            if (target == null) {
                return false;
            }
            // 【修941】自家实体/玩家一律不碰（旧兜底会把裸靶自己的血写掉并钉住）
            if (!com.terminalbane.core.ledger.LedgerRegistry.mayTouch(target)) {
                return false;
            }
            boolean ok = com.terminalbane.core.ledger.LedgerRegistry.writeOnly(target, value, null);
            if (!ok) {
                // 【修938】兜底：直接写实体自身血量字段 + 登记持续压（60 秒），并在日志里说明
                ok = com.terminalbane.core.ledger.FieldMirrorAdapter.writeOwnFields(target, value, 60_000L);
                GuardEvents.reportThrottled("healthOnlyFallback:" + target.getUUID(),
                        "[修938 改血兜底] 适配器未命中 ⇒ 走字段镜像 + 持续压｜目标="
                                + target.getName().getString() + "｜结果=" + ok);
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("ForeignMobAdapter.setHealthOnly", t);
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return com.terminalbane.core.ledger.LedgerRegistry.line();
    }
}
