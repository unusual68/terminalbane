package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.item.BaneSwordItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【第32轮修102】剑·锁定目标 —— 通用做法的 LockOnManager：
 * <p>持剑 + 潜行时，自动锁定 12 格内最近的敌人，并把视角平滑拧过去（松开潜行 = 恢复自由）。
 * <p>纯客户端行为；开关 {@link BaneConfig#swordLockOn}（默认开）。
 */
public final class SwordAim {

    private SwordAim() {
    }

    /** 客户端 tick 调用（由 {@code EntityPurge.onClientTick} 挂）。 */
    public static void tickClient() {
        try {
            if (!BaneConfig.swordLockOn) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer player = mc.player;
            if (player == null || mc.level == null) {
                return;
            }
            if (!(player.getMainHandItem().getItem() instanceof BaneSwordItem)) {
                return;
            }
            if (!player.isShiftKeyDown()) {
                return; // 潜行 = 锁定（同外部模组）
            }
            LivingEntity target = findTarget(mc, player);
            if (target == null) {
                return;
            }
            float wantYaw = yawTo(player, target);
            float wantPitch = pitchTo(player, target);
            player.setYRot(approach(player.getYRot(), wantYaw, 10.0F));
            player.setXRot(approach(player.getXRot(), wantPitch, 8.0F));
        } catch (Throwable ignored) {
        }
    }

    /** 12 格内最近的活体敌人（非玩家）。【修1104】幽灵副本（服务端已无/类型在案）不再锁定
     *  —— 锁了就是把视角拧到一个"打不中"的目标上，越锁越打不中。 */
    private static LivingEntity findTarget(Minecraft mc, LocalPlayer player) {
        LivingEntity best = null;
        double bestDist = 12.0D * 12.0D;
        for (LivingEntity e : mc.level.getEntitiesOfClass(LivingEntity.class, player.getBoundingBox().inflate(12.0D))) {
            try {
                if (e == player || e instanceof Player || !e.isAlive()) {
                    continue;
                }
                // 【修1104】幽灵过滤：压制名单 UUID / 10 分钟幽灵名单 / 类型在案 ⇒ 不锁
                try {
                    if (com.terminalbane.core.Suppressor.isClientGhostOnly(e)
                            || com.terminalbane.core.TypePurge.typeBanned(e.getClass().getName())) {
                        continue;
                    }
                } catch (Throwable ignored) {
                    /* 允许：判定失败按正常目标处理（宁可多锁，不可漏锁） */
                }
                double d = e.distanceToSqr(player);
                if (d < bestDist) {
                    bestDist = d;
                    best = e;
                }
            } catch (Throwable ignored) {
            }
        }
        return best;
    }

    private static float yawTo(Entity from, Entity to) {
        double dx = to.getX() - from.getX();
        double dz = to.getZ() - from.getZ();
        return (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
    }

    private static float pitchTo(Entity from, Entity to) {
        double dx = to.getX() - from.getX();
        double dy = to.getEyeY() - from.getEyeY();
        double dz = to.getZ() - from.getZ();
        double dh = Math.sqrt(dx * dx + dz * dz);
        return (float) (-Math.toDegrees(Math.atan2(dy, dh)));
    }

    /** 朝目标值步进（限速，度/tick）。 */
    private static float approach(float cur, float want, float maxStep) {
        float d = Mth.wrapDegrees(want - cur);
        if (d > maxStep) {
            d = maxStep;
        }
        if (d < -maxStep) {
            d = -maxStep;
        }
        return cur + d;
    }
}