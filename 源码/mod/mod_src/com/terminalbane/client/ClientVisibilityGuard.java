package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneCore;
import com.terminalbane.core.BaneGuard;
import com.terminalbane.core.ClassOrigin;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.Suppressor;
import com.terminalbane.core.TypePurge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * 【20261225】客户端可见性白名单（只对“持剑 + 第三方非玩家生物 + 在视锥 + 64 格内”生效）。
 *
 * <p>背景：对手可覆写 {@code shouldRender()} / {@code isVisible()} 或换渲染器槽位，让实体在服务端明明活着、
 * 剑也能砍到，客户端却永远不画。全返回被摘掉后这类 Renderer 覆写仍然可能存在。这里在
 * {@code EntityRenderer.shouldRender} 返回 false 时做最后一次兜底：
 * <ul>
 *   <li>不碰真玩家/本地玩家/我方实体/终审幽灵/类型清场目标；</li>
 *   <li>要求手持剑（避免平时把全地图的隐藏实体都翻出来）；</li>
 *   <li>要求实体仍在玩家 64 格内且（原始包围盒或位置兜底球）在视锥内 ⇒ <b>不破坏视锥剔除</b>，
 *       只兜“在视野内却被 shouldRender 隐藏”的情况；</li>
 *   <li>原包围盒被压成 0/移走时，用 position + 身高的 3×3×身高兜底球判视锥。</li>
 * </ul>
 * 不做任何状态写入，只返回“该不该画”。
 */
public final class ClientVisibilityGuard {

    private static final double RANGE = 64.0D;

    private ClientVisibilityGuard() {
    }

    /** 该实体是否应被强制视为可见（由 SafeRendererDispatchMixin 在原 shouldRender=false 后调用）。 */
    public static boolean forceVisible(Entity e, Frustum frustum) {
        try {
            if (e == null || frustum == null || e.level() == null) {
                return false;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) {
                return false;
            }
            // 【20261225】改血死亡动画窗口内（最多约 1.2 秒）：不因“已 removed/幽灵/类型压制/最近清除”
            //   被 shouldRender 的隐藏挡在画面外；窗口结束后恢复原判据。仍保留视野/距离/自顾检查。
            boolean deathFx = ClientDeathFx.isActive(e);
            if (e == mc.player || e.level() != mc.level || (e.isRemoved() && !deathFx)) {
                return false;
            }
            if (!(e instanceof LivingEntity) || e instanceof Player) {
                return false;
            }
            if (!deathFx && (!BaneConfig.clientHooks || !BaneGuard.holding(mc.player))) {
                return false;
            }
            double dx = e.getX() - mc.player.getX();
            double dy = e.getY() - mc.player.getY();
            double dz = e.getZ() - mc.player.getZ();
            if (dx * dx + dy * dy + dz * dz > RANGE * RANGE) {
                return false;
            }
            if (ClassOrigin.isSelfClass(e.getClass())) {
                return false;
            }
            if (!deathFx) {
                try {
                    if (Suppressor.isClientGhostOnly(e) || TypePurge.typeBanned(e.getClass().getName())
                            || BaneCore.isRecentlyPurged(e)) {
                        return false;
                    }
                } catch (Throwable ignored) {
                    /* 允许：状态查询失败时保守不翻出（下面仍受幽灵渲染闸拦截） */
                    return false;
                }
            }
            try {
                ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
                if (id != null && "terminalbane".equals(id.getNamespace())) {
                    return false;
                }
            } catch (Throwable ignored) {
                /* 允许：读不到注册名则按普通第三方处理 */
            }
            // 视锥：优先真实包围盒；被改小/移走时用位置+身高兜底球（仍要真的在荧幕里）。
            boolean inView = false;
            try {
                AABB box = e.getBoundingBox();
                if (box != null) {
                    inView = frustum.isVisible(box);
                }
            } catch (Throwable ignored) {
                /* 允许：包围盒异常走兜底球 */
            }
            if (!inView) {
                double h = e.getBbHeight();
                if (!(h > 0.2D && h < 16.0D)) {
                    h = 2.0D;
                }
                AABB fb = new AABB(e.getX() - 1.5D, e.getY() - 0.5D, e.getZ() - 1.5D,
                        e.getX() + 1.5D, e.getY() + h + 0.5D, e.getZ() + 1.5D);
                inView = frustum.isVisible(fb);
            }
            if (!inView) {
                return false;
            }
            GuardEvents.reportThrottled("forceVisible:" + e.getClass().getName(),
                    "[修1252 可见性白名单] 渲染器 shouldRender 隐藏了持剑目标 ⇒ 已强制放行："
                            + e.getClass().getName() + " @ " + String.format(java.util.Locale.ROOT, "%.1f", Math.sqrt(dx * dx + dy * dy + dz * dz)) + "格");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
