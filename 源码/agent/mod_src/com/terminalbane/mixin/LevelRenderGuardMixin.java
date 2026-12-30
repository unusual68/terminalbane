package com.terminalbane.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修982】**渲染实体表健康闸**：客户端遍历实体表前先试迭代一次，坏了就跳过这一帧。
 *
 * <h2>实机崩溃（2026-11-27 22:08:35，客户端）</h2>
 * <pre>
 * NullPointerException: Cannot invoke "IntArrayList.getInt(int)" because "this.wrapped" is null
 *   at Int2ObjectOpenHashMap$MapIterator.nextEntry
 *   at Int2ObjectOpenHashMap$ValueIterator.next
 *   at LevelRenderer.m_109599_(LevelRenderer.java:1198)     ← 遍历"可见实体"
 * </pre>
 * 含义：客户端的实体表被人换成了会坏掉的代理实现（对手 mod 的 {@code ProxyInt2ObjectMap extends
 * Int2ObjectOpenHashMap}），我方清场又从这个表里摘过实体 ⇒ 迭代器内部持有的键快照被置空
 * ⇒ **渲染线程直接 NPE 崩游戏**。症状先于崩溃出现：实体已经被摘走，但它的**渲染/碰撞箱/血条**还在屏幕上。
 *
 * <h2>这一闸做什么</h2>
 * 每 500ms 在渲染线程上**试迭代**前若干个可见实体；一旦抛异常就置「坏表」粘性标志，
 * **之后每一帧都取消 renderLevel（整帧世界渲染）**，直到某次探测成功为止。
 * 代价是坏表期间画面冻结（不是死机）；收益是**不崩**。表恢复正常后自动放行（不需要重启）。
 * <p>【修982b】原版只取消「探测那一帧」：失败后 500ms 内的帧既不探测也不取消，原版循环照跑 ⇒ 照样 NPE。
 *
 * <h2>边界</h2>
 * 只做"试探 + 跳过"，不重建任何容器、不改实体数据；异常一律节流记录。
 * 另：跨 jar 血条摘表（IdTableAdapter.drainPending）也搭在这里跑 —— 渲染线程就是客户端主线程。
 */
@Mixin(value = net.minecraft.client.renderer.LevelRenderer.class, remap = false, priority = 9000)
public class LevelRenderGuardMixin {

    private static volatile long tb$lastCheck = 0L;
    /** 【修982b】坏表粘性标志：一旦探测失败，**接下来每一帧都要取消**，直到探测成功为止。
     *  修982 只取消"探测那一帧" ⇒ 之后 500ms 内的帧不再探测也不再取消，原版循环照跑 ⇒ 照样 NPE 崩。 */
    private static volatile boolean tb$broken = false;
    private static final long TB$CHECK_MS = 500L;
    private static final int TB$PROBE = 64;
    private static final java.util.concurrent.atomic.AtomicLong TB$BAD =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong TB$SKIPPED =
            new java.util.concurrent.atomic.AtomicLong();

    @Inject(method = "m_109599_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardRenderEntities(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("LevelRenderGuardMixin#terminalbane$guardRenderEntities")) {
            return;
        }
        // 【修1250/1251】帧前把逻辑世界/渲染世界与实体渲染器表对齐：
        //   · 某实体 的 BadClientLevel 曾把 LevelRenderer.level 指向空影子世界 ⇒ 看不见方块/生物；
        //   · 某内容模组 曾把其它模组的实体渲染器全换成空渲染器（ImmutableMap 换表）⇒ 生物不画。
        //   两者都必须在真正画这一帧之前修好，所以挂在 renderLevel HEAD（每帧，内部只在被换时写回）。
        try {
            com.terminalbane.client.ClientObjectGuard.enforceBeforeRender();
        } catch (Throwable ignored) { /* 允许：渲染前守护失败不影响渲染 */ com.terminalbane.core.SilentWatch.note("mixin:LevelRenderGuardMixin#pre0", ignored);}
        try {
            com.terminalbane.client.RenderHostRestore.enforceBeforeRender();
        } catch (Throwable ignored) { /* 允许：渲染前守护失败不影响渲染 */ com.terminalbane.core.SilentWatch.note("mixin:LevelRenderGuardMixin#pre1", ignored);}
        // 【P0-3】渲染帧驱动兜底：客户端 tick 被冻结/停摆时，残影清除与中和会话维护改由渲染帧（同一主线程）驱动。
        try {
            com.terminalbane.client.EntityPurgeClient.tickFromRender();
        } catch (Throwable ignored) { /* 允许：维护失败不影响渲染闸 */ com.terminalbane.core.SilentWatch.note("mixin:LevelRenderGuardMixin#0", ignored);}
        // 【修972b】跨 jar 摘表在这里执行：渲染线程 = 客户端主线程，第三方 HashMap 只允许在这一条线程上改。
        try {
            com.terminalbane.core.ledger.IdTableAdapter.drainPending();
        } catch (Throwable ignored) { /* 允许：摘表失败不影响渲染闸 */ com.terminalbane.core.SilentWatch.note("mixin:LevelRenderGuardMixin#1", ignored);}
        long now = com.terminalbane.core.TrustedClock.monoMillis();
        if (now - tb$lastCheck >= TB$CHECK_MS) {
            tb$lastCheck = now;
            boolean healthy = false;
            try {
                net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
                net.minecraft.client.multiplayer.ClientLevel lv = mc == null ? null : mc.level;
                if (lv == null) {
                    healthy = true;                 // 没有世界 ⇒ 不存在坏表
                } else {
                    java.util.Iterator<Entity> it = lv.entitiesForRendering().iterator();
                    int n = 0;
                    while (it.hasNext() && n++ < TB$PROBE) {
                        it.next();
                    }
                    healthy = true;
                }
            } catch (Throwable t) {
                long bad = TB$BAD.incrementAndGet();
                try {
                    com.terminalbane.core.GuardEvents.reportThrottled("renderTable982",
                            "[修982 渲染表健康闸] 客户端实体表迭代异常（第 " + bad + " 次）⇒ 本帧起每帧跳过世界渲染"
                                    + "（不跳过就是渲染线程 NPE 崩游戏）｜" + t.getClass().getSimpleName()
                                    + ": " + t.getMessage());
                } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:LevelRenderGuardMixin#2", ignored);}
            }
            tb$broken = !healthy;
        }
        if (tb$broken) {
            long skipped = TB$SKIPPED.incrementAndGet();
            if (skipped % 600L == 1L) {             // 约 10 秒一条，别刷屏
                try {
                    com.terminalbane.core.GuardEvents.reportThrottled("renderSkip982",
                            "[修982 渲染表健康闸] 坏表未恢复 ⇒ 已连续跳过 " + skipped
                                    + " 帧世界渲染（画面会冻结，不是死机）");
                } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:LevelRenderGuardMixin#3", ignored);}
            }
            ci.cancel();
        }
    }
}