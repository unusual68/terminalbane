package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LightningBolt;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修447 · 击杀闪电照「永爱之刃」形态】。
 *
 * <p><b>学谁</b>：永爱靶 `util/ForeverUtil.killEntity(...)`（926 条指令）在击杀收尾时会生成
 * `ModEntities.RAINBOW_LIGHTING` —— 也就是它自己的**彩虹闪电实体**，而且**每次都劈**（无概率、无节流）。
 * 我方此前有「击杀闪电」，但被【修310】的三道闸门压着（概率 35%、1.2 秒节流、6 格去重），
 * 于是「永爱每次都劈、我方常常不劈」。
 *
 * <p><b>做法</b>：永爱形态 = 每次必劈 ＋ {@code slayLightningBurstCount} 道**环绕**目标（默认 3 道、间隔 120°、半径 1.2，
 * y 取目标脚下一格 —— 与永爱一致）；
 * 配色沿用我方闪电配色（永爱形态下强制 3 = 彩虹，即 {@code cosmic} 那套沿高度渐变的观感）。
 * 全部 {@code setVisualOnly(true)}（纯表现：不引燃、不造成伤害），并登记 {@link com.terminalbane.client.ColoredBolts}
 * 让渲染端按配色画。
 *
 * <p>闸门开关：{@link BaneConfig#slayLightningLikeForever} —— true 时忽略概率/节流/去重闸门（照永爱）；
 * false 时回到【修310】的降量行为（由 {@code BaneCore.slayAllowed} 判）。
 */
public final class ForeverBolts {

    /** 触发次数（一次击杀 = 一簇）。 */
    public static final AtomicLong BURSTS = new AtomicLong();
    /** 实际生成的闪电道数。 */
    public static final AtomicLong BOLTS = new AtomicLong();

    private ForeverBolts() {
    }

    /** 击杀时来一簇（永爱形态）。 */
    public static void slayBurst(ServerLevel server, Entity target) {
        if (server == null || target == null) {
            return;
        }
        int n = BaneConfig.slayLightningLikeForever
                ? Math.max(1, Math.min(8, BaneConfig.slayLightningBurstCount))
                : 1;
        int useType = BaneConfig.slayLightningLikeForever ? 3 : BaneConfig.hitLightningUseType;
        for (int i = 0; i < n; i++) {
            LightningBolt bolt = null;
            try {
                bolt = com.terminalbane.TerminalBaneMod.TERMINAL_BOLT.get().create(server);
                if (bolt instanceof com.terminalbane.entity.TerminalBolt tb) {
                    tb.setUseType(useType);
                }
            } catch (Throwable ignored) {
            }
            if (bolt == null) {
                try {
                    bolt = net.minecraft.world.entity.EntityType.LIGHTNING_BOLT.create(server);
                } catch (Throwable ignored) {
                }
            }
            if (bolt == null) {
                return;
            }
            // 【修449】照永爱实测形态：**都劈在同一个点**（目标脚下那一格）；不再环绕散开。
            double px = target.getX();
            double pz = target.getZ();
            if (!BaneConfig.slayLightningSamePoint) {
                double ang = n <= 1 ? 0.0D : (2.0D * Math.PI * i / (double) n);
                double r = n <= 1 ? 0.0D : 1.2D;
                px += Math.cos(ang) * r;
                pz += Math.sin(ang) * r;
            }
            bolt.moveTo(px, target.getY() - 1.0D, pz);
            bolt.setVisualOnly(true);
            server.addFreshEntity(bolt);
            try {
                com.terminalbane.client.ColoredBolts.mark(bolt.getId());
            } catch (Throwable ignored) {
            }
            BOLTS.incrementAndGet();
        }
        BURSTS.incrementAndGet();
    }

    /** 自证行片段。 */
    public static String line() {
        return "闪电簇=" + BURSTS.get() + "/道" + BOLTS.get();
    }
}