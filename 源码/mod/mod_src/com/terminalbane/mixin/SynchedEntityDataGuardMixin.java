package com.terminalbane.mixin;

import com.terminalbane.core.DefenseSeal;
import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneModRegistry;
import com.terminalbane.core.GuardEvents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修154】“玩家数据写守卫”（通用做法：外部防打击实现血量劫持的反面）：
 * 第三方类对**我方玩家实体**的 {@code SynchedEntityData.set(...)} → 取消 + 记账；
 * 原版 / Forge / 我们自己（框架判据）的写入不受影响。
 * <p>defaultRequire=0：目标名变化时静默跳过，不影响游戏。
 */
@Mixin(value = net.minecraft.network.syncher.SynchedEntityData.class, remap = false, priority = 12000)
public class SynchedEntityDataGuardMixin {
    @org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final
    private net.minecraft.world.entity.Entity f_135344_;
    /** 【修663】判定缓存改成**按 (实体, 槽位)**。
     *  旧实现是**一份全局静态缓存**：玩家同步数据每 tick 被原版写多次 ⇒ 100ms 窗口里几乎总是
     *  "上次判定=非第三方" ⇒ 第三方写血量直接放行（2026-11-04 局：全局限只拦到 4 次，服务端写死假玩家 0 次）。
     *  另外：**写 0/负数的浮点值**（血量/吸收）一律不查缓存、当场判定 —— 这类写极少，代价可忽略。 */
    private static final int SED_CACHE_MAX = 512;
    private static final java.util.Map<Long, long[]> SED_CACHE =
            new java.util.concurrent.ConcurrentHashMap<Long, long[]>();



    /** entity 字段（SRG f_135344_）反射句柄（缓存）。 */
    private static java.lang.reflect.Field ENTITY_FIELD;
    /** 【修264】上轮「重推客户端」时刻（30s 节流）。 */
    private static volatile long LAST_PUSH_MS;

    // 【审查 mixin P1-7】★删除对 m_135372_ 的注入★：tsrg/javap 实证它是 `define`（不是 set），
    //   取消它会让 accessor 未注册、后续 get/set 抛异常；写路径已由下面的 m_276349_ 覆盖。
    // 【接手轮 · 复核 P2-1】★删掉对 m_135381_ 的注入★：字节码实证 `m_135381_(k,v)` **内部就是调
    //   `m_276349_(k,v,force)`** ⇒ 对两者都注入 = 同一次 set 把守卫**跑两遍**（重复判定/重复计数/重复报告）。
    //   保留 m_276349_（最内层，覆盖所有 force 路径）与 m_135372_（它走 m_135385_，另一条独立路径）。
    @Inject(method = "m_276349_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSet3(net.minecraft.network.syncher.EntityDataAccessor<?> key, Object value, boolean force, CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("SynchedEntityDataGuardMixin#terminalbane$guardSet3");
        // 【修724】归零兽：第三方直接写同步数据（血量/隐身/静默/名字）一律驳回；我方修复在 Reentry 内放行。
        if (com.terminalbane.core.DefensePolicy.blockDataWrite(f_135344_, key, value)) {   // 【修974】统一守卫名单
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.BeastWard.blockSynchedWrite(f_135344_, key, value)) {
            ci.cancel();
            return;
        }
        if (com.terminalbane.core.MixinGate.allow("SynchedEntityDataGuardMixin#terminalbane$guardSet3")
                && com.terminalbane.core.FakeHolderDataGuard.block(f_135344_, key, value)) {
            ci.cancel();
            return;
        }
        if (terminalbane$typeGuard(key, value, ci)) {
            return;
        }
        terminalbane$guard(key, value, ci);
    }

    /**
     * 【车45CY · 修573】<b>同步槽类型守卫</b>（任何写入者都过这道闸）：
     * 值类型与槽位声明类型不符（例如把 Float 写进 INT 槽）⇒ 取消本次写入 + 记账取证（带写入者栈）。
     * <p>热路径极轻：先读总闸 + 类型判据（identity 比较 + instanceof），只有真不符才做取证；
     * 判据不认任何 mod 名；未知 serializer 一律放行不干涉。
     *
     * @return true = 已取消本次写入（调用方直接 return）
     */
    private boolean terminalbane$typeGuard(net.minecraft.network.syncher.EntityDataAccessor<?> key, Object value, CallbackInfo ci) {
        try {
            if (!com.terminalbane.core.SyncSlots.guardOn()) {
                return false;
            }
            if (com.terminalbane.core.SyncSlots.acceptWrite(key, value)) {
                return false;
            }
            ci.cancel();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void terminalbane$guard(net.minecraft.network.syncher.EntityDataAccessor<?> key, Object value, CallbackInfo ci) {
        // 【接手轮 · 复核 P2-5】我方"修复动作"（下面会调 sendAllDataToRemote 重推真实状态）会**再次**
        //   触发同一批 set ⇒ 重入。重入时直接放行：否则自己的修复动作会被自己拦掉（修不好）+重复记账。
        if (com.terminalbane.core.Reentry.inside()) {
            return;
        }
        try {
            // 【修264】渲染链侦测已搬 HudRescueOverlay.onHudRender（event.getGuiGraphics() 主场直取实例）。
            if (!DefenseSeal.dataWriteGuard()) {
                return;
            }
            Object self = this;
            net.minecraft.world.entity.Entity owner = null;
            try {
                if (ENTITY_FIELD == null) {
                    ENTITY_FIELD = net.minecraft.network.syncher.SynchedEntityData.class.getDeclaredField("f_135344_");
                    ENTITY_FIELD.setAccessible(true);
                }
                owner = (net.minecraft.world.entity.Entity) ENTITY_FIELD.get(self);
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:SynchedEntityDataGuardMixin#1", ignored);}
            if (!(owner instanceof net.minecraft.world.entity.player.Player)) {
                return; // 本守卫只管“玩家”——其余实体不管（避免影响世界运行）
            }
            // 【修626-CS26 · 2026-10-13】**判定结果 100ms 缓存**：本注入点在 `SynchedEntityData.set` 上，
            //   而**玩家实体的同步数据每 tick 会写多次**（血量/吸收/经验/饥饿/氧气/标志/姿态…）
            //   ⇒ 原实现等于每秒几百次「new Throwable + 全栈 + Unsafe 直读原始栈」。
            //   帧热点采样实证（2026-10-13 09:36–09:38 窗口）：本 mixin 占**服务端采样 ~45%**（29.6%+15.2%），
            //   且是 `BaneModRegistry#snapshotStack` 残余占比的主要来源。
            //   语义与代价：同一 100ms 窗口内沿用同一判定 —— 窗口内最坏情况是"多拦一次原版写"
            //   （可恢复：30s 节流的 sendAllDataToRemote 会重推真实状态）或"漏拦一次第三方写"（fail-open）。
            //   抓栈次数由每秒数百次降到 ≤10 次。
            long nowSed = TrustedClock.monoMillis();
            // 【修663】"写 0/负数"的浮点写（血量、吸收）不做缓存复用：这正是一击致死的那一类。
            boolean lethal = value instanceof Float && ((Float) value).floatValue() <= 0.0F;
            long cacheKey = (((long) System.identityHashCode(owner)) << 32) ^ (key.getId() & 0xFFFFFFFFL);
            long[] cached = lethal ? null : SED_CACHE.get(cacheKey);
            boolean thirdSed;
            if (cached != null && nowSed - cached[0] < 100L) {
                thirdSed = cached[1] != 0L;
            } else {
                thirdSed = BaneModRegistry.fromThirdParty(com.terminalbane.core.BaneModRegistry.snapshotStack());
                if (!lethal) {
                    if (SED_CACHE.size() > SED_CACHE_MAX) {
                        SED_CACHE.clear();
                    }
                    SED_CACHE.put(cacheKey, new long[]{nowSed, thirdSed ? 1L : 0L});
                }
            }
            if (thirdSed) {
                ci.cancel();
                GuardEvents.reportThrottled("sed:" + owner.getId(),
                        "玩家数据写守卫：拦截一次第三方写玩家同步数据｜被拒 key=" + key.getId() + " 值=" + value);
                // 【修264 顺带】拦住即修复：只拦 ⇒ 服务端/客户端可能停在被污染的旧状态，显示残缺持续。
                // 设计修正：被拒值本就是第三方脏写，**不采纳、不镜像**（镜像回去=白拦）；
                // 真修复=把服务端真实状态重推客户端——30s 节流 sendAllDataToRemote（背包/菜单数据重发，
                // HUD 剑图标的数据源正是快捷栏槽）。诚实边界：1.20.1 无 refresh() 公开接口（编译实证），
                // 实体数据整包重发不可得，只推菜单侧。
                long now = TrustedClock.monoMillis();
                if (now - LAST_PUSH_MS > 30_000L) {
                    LAST_PUSH_MS = now;
                    if (owner instanceof net.minecraft.server.level.ServerPlayer sp) {
                        try {
                            // 【接手轮 · 复核 P2-5】标记"这是我们的修复动作"（见 guard 入口的 inside 判据）
                            com.terminalbane.core.Reentry.enter();
                            try {
                                sp.inventoryMenu.sendAllDataToRemote();
                            } finally {
                                com.terminalbane.core.Reentry.exit();
                            }
                        } catch (Throwable ignored) { /* 允许：重推失败不影响拦截本身（30s 后还会再试） */ com.terminalbane.core.SilentWatch.note("mixin:SynchedEntityDataGuardMixin#2", ignored);}
                        com.terminalbane.core.GuardPulse.beat(com.terminalbane.core.GuardPulse.SEAL_FIX);
                        GuardEvents.reportThrottled("sed:fix",
                                "[修264 守卫修复] 拦住即修复：sendAllDataToRemote 重推服务端真实状态（被拒脏写不采纳）");
                    }
                }
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:SynchedEntityDataGuardMixin#3", ignored);}
    }
}