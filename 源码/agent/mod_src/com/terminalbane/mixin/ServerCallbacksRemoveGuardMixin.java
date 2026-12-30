package com.terminalbane.mixin;

import com.terminalbane.core.RemoveGuard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修156】“深层免删 · 服务端实体回调”（通用做法：外部防打击实现的 ServerLevel.EntityCallbacks 拦截层）：
 * 第三方经 {@code ServerLevel$EntityCallbacks} 的“销毁 / 追踪结束”回调摘除“我方目标” → 取消。
 * <p>用 targets 字符串引用（目标类为包私有）。
 *
 * <p><b>【接手轮 2026-10-16 · 复核修正】SRG 名对照表改为**字节码实证**</b>（原来是“顺序推断”，推错了一个）：
 * <pre>
 *   m_141989_  onCreated        （无实体级调用）
 *   m_141986_  onDestroyed      → ServerLevel.entityRemoved + ServerScoreboard
 *   m_141987_  onTickingStart   → EntityTickList.add
 *   m_141983_  onTickingEnd     → EntityTickList.remove   ←★ 本条以前被标成 onTrackingEnd（错标）
 *   m_141985_  onTrackingStart  → ServerChunkCache.addEntity（javap：`m_8463_` + List.add）
 *   m_141981_  onTrackingEnd    → ServerChunkCache.removeEntity（javap：`m_8443_` + List.remove）
 *   m_214006_  onSectionChange  → Entity.setLevel
 * </pre>
 * 【CR88h 复核】上面两行原先把 m_141985_ 与 m_141981_ 写反了（与下面 {@code terminalbane$onTrackingEnd}
 * 的方法注释、以及 javap 的 addEntity/removeEntity 实证都矛盾）。**代码注入的是 m_141981_（正确的移除路径）**，
 * 错的只是这张表 —— 但表错了会误导后来人"修反方向"，故按实证改正。
 * 实证方式：{@code javap -p -c 'net.minecraft.server.level.ServerLevel$EntityCallbacks'}，逐个看它调了谁。
 * ⇒ 结论：**“拦住对手停止追踪我方实体”这条声明防线以前并没有挂上**（挂到了 ticking-end）。
 * 本文件因此补上 {@code m_141985_} 的注入；原来那条 ticking-end（m_141983_）**保留**——
 * 它拦的是“被摘出 tick 表”，属于另一条保活线（是否保留/删除待定，见交接材料遗留清单）。
 */
@Mixin(targets = "net.minecraft.server.level.ServerLevel$EntityCallbacks", remap = false)
public class ServerCallbacksRemoveGuardMixin {

    /**
     * 【修1218】真死/已进入移除态的玩家必须让原版完成摘除：
     *   这里 cancel onDestroyed/onTickingEnd 会让旧玩家钩在 tick 表里，
     *   与"玩家漏 tick 补跑"守护形成"拦摘除 → 再补 tick"的循环（重生后动不了）。
     */
    private static boolean terminalbane$realDead(net.minecraft.world.entity.Entity e) {
        try {
            if (!(e instanceof net.minecraft.server.level.ServerPlayer sp)) {
                return false;
            }
            return com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(sp)
                    || com.terminalbane.core.RawEntity.removal(e) != null;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("mixin:ServerCallbacksRemoveGuardMixin#realDead", t);
            return false;
        }
    }

    @Inject(method = "m_141986_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$onDestroyed(net.minecraft.world.entity.Entity e, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerCallbacksRemoveGuardMixin#terminalbane$onDestroyed")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerCallbacksRemoveGuardMixin#terminalbane$onDestroyed");
        try {
            if (!terminalbane$realDead(e) && RemoveGuard.shouldGuard(e)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerCallbacksRemoveGuardMixin#1", ignored);}
    }

    // 【接手轮】改名为诚实的名字：m_141983_ 是 onTickingEnd（tick 表移除），不是 onTrackingEnd。
    //   行为**不变**（原来就在拦它），只是别再让标签骗人。
    @Inject(method = "m_141983_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$onTickingEnd(net.minecraft.world.entity.Entity e, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerCallbacksRemoveGuardMixin#terminalbane$onTickingEnd")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerCallbacksRemoveGuardMixin#terminalbane$onTickingEnd");
        try {
            if (!terminalbane$realDead(e) && RemoveGuard.shouldGuard(e)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ServerCallbacksRemoveGuardMixin#2", ignored);}
    }

    /**
     * 【接手轮 2026-10-16 · 2026-10-17 修正】补上**真正的 onTrackingEnd**
     * （{@code m_141981_} → ServerChunkCache.removeEntity；旧代码写的 {@code m_141985_} 实测是
     *  onTrackingStart/addEntity —— 封错方向会让我方实体对其它客户端不可见，而真正的移除闸没挂上）：
     * 这才是“对手把我们的实体从区块追踪里摘掉（客户端看不见、打不到）”的那一步。
     * 显式写全描述符：本类里有 Object 桥接方法（如 m_214006_），只写名字在将来的版本里可能撞上。
     */
    @Inject(method = "m_141981_(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"),
            cancellable = true, remap = false)
    private void terminalbane$onTrackingEnd(net.minecraft.world.entity.Entity e, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ServerCallbacksRemoveGuardMixin#terminalbane$onTrackingEnd")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("ServerCallbacksRemoveGuardMixin#terminalbane$onTrackingEnd");
        try {
            if (!terminalbane$realDead(e) && RemoveGuard.shouldGuard(e)) {
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：拦截失败不能连累服务端实体回调链（否则整条 tick 会炸） */ com.terminalbane.core.SilentWatch.note("mixin:ServerCallbacksRemoveGuardMixin#3", ignored);}
    }
}
