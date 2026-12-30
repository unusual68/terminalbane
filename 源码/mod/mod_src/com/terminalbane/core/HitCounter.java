package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.living.LivingHurtEvent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EM · 修602】<b>受击自动反制升级</b>：谁打你 ⇒ 轻拆甲（短窗）＋「建议点名·受击反制」。
 *
 * <p>判据（结构性）：受击方＝带剑玩家（{@code BaneGuard.protectedNow}）；来源方＝非玩家、非我方。
 * 动作：给来源实体开 6 秒拆甲窗（{@link ArmorBreak#open}）＋生成一条嫌疑建议（默认<b>只建议</b>，
 * 走既有「一键采纳全部建议」）。开关 {@code hitCounter}。
 */
public final class HitCounter {

    public static final AtomicLong HITS = new AtomicLong();
    public static final AtomicLong SUGGESTS = new AtomicLong();

    private HitCounter() {
    }

    /** BaneGuard.onHurt 调用。 */
    public static void onHurt(LivingHurtEvent event) {
        try {
            // 【修603】只认本域（拦“借刀开拆甲窗/投毒建议”）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.HitCounter")) {
                return;
            }
            if (!BaneConfig.hitCounter || event == null) {
                return;
            }
            if (!(event.getEntity() instanceof Player player)) {
                return;
            }
            if (!BaneGuard.protectedNow(player)) {
                return;
            }
            Entity src = null;
            try {
                src = event.getSource().getEntity();
            } catch (Throwable ignored) {
            }
            if (src == null || src instanceof Player) {
                return;
            }
            String cn = src.getClass().getName();
            if (cn.startsWith("com.terminalbane")) {
                return;
            }
            HITS.incrementAndGet();
            try {
                ArmorBreak.open(src, 6000L);
            } catch (Throwable ignored) {
            }
            String root = SuspectsFile.rootOf(cn);
            if (!root.isEmpty()) {
                SUGGESTS.incrementAndGet();
                String shortName = cn;
                int dot = cn.lastIndexOf('.');
                if (dot >= 0) {
                    shortName = cn.substring(dot + 1);
                }
                SuspectsFile.note("建议点名·受击反制", "受击来源：" + shortName, root);
                GuardEvents.reportThrottled("hit602:" + root,
                        "【受击反制】已给攻击者开短窗拆甲＋生成建议点名：" + root);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "受击反制=打" + HITS.get() + "/议" + SUGGESTS.get();
    }
}
