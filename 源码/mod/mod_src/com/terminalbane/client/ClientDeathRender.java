package com.terminalbane.client;

import com.terminalbane.core.SilentWatch;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.client.event.RenderLivingEvent;

/**
 * 【20261225】渲染前死亡动画驱动点（Forge 事件层）：
 * {@code RenderLivingEvent.Pre} 由 {@code LivingEntityRenderer.render} 在 setupRotations/overlay 之前发出，
 * 这里对“正在被渲染且 UUID 在名单里”的 LivingEntity 强制写 deathTime/hurtTime（见 ClientDeathFx.applyRender）。
 *
 * <p>【20261225 根因修复】倒地/红闪的最终保证在 {@code ClientDeathPoseMixin}（mixin/ClientDeathPoseMixin.java）：
 * 它在 {@code LivingEntityRenderer.render} 调完 setupRotations 之后补原版 Z 轴翻转、恢复 deathTime，并把
 * getOverlayCoords 调用点重定向为活动窗口强制红 overlay —— 覆盖第三方 Renderer 在 setupRotations 清零/压低
 * deathTime、以及自定义 getOverlayCoords 恒返回无 overlay 的情况。本类保留渲染前字段写入与首帧自证。
 *
 * <p>注册在 {@link ClientInit}（手写 MinecraftForge.EVENT_BUS.addListener，LOWEST + receiveCanceled），
 * 不走 @SubscribeEvent：避免 Dedicated Server 的事件注解扫描去加载 client 事件类，也不改 C5 事件表。
 * 事件被取消时不写字段（渲染器已提前 return），但若目标仍在动画窗口则记一笔“取消”供排查。
 */
public final class ClientDeathRender {

    private ClientDeathRender() {
    }

    public static void onRenderLivingPre(RenderLivingEvent.Pre<?, ?> event) {
        try {
            if (event == null) {
                return;
            }
            LivingEntity le = event.getEntity();
            if (le == null) {
                return;
            }
            if (event.isCanceled()) {
                // 已被其它渲染门取消：本帧不会真正绘制，不假装“渲染命中”；只记取消便于发现动画被藏。
                if (ClientDeathFx.isActive(le)) {
                    ClientDeathFx.noteCanceled();
                }
                return;
            }
            ClientDeathFx.applyRender(le);
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathRender.onRenderLivingPre", t);
        }
    }
}
