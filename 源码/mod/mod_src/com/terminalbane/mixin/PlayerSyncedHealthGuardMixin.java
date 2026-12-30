package com.terminalbane.mixin;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修908 · 补1】**字段级写血闸**：拦"直接写同步血量"（绕过 {@code setHealth} 的那条路）。
 *
 * <p>背景：{@code PlayerHealthWriteGuardMixin} 拦的是 {@code LivingEntity.m_21153_(F)V}；
 * 但对手可以直接 {@code entityData.set(DATA_HEALTH, 0)}（甚至反射拿 accessor 后走同一条 set），
 * 一样能把护体玩家写死。本 Mixin 挂在**同步数据的唯一写入点**
 * {@code SynchedEntityData.m_135381_(accessor, value)} 上：只拦
 * 「护体玩家 + DATA_HEALTH + 值在变小」这一种组合，其余全部放行。
 */
@Mixin(value = SynchedEntityData.class, remap = false)
public class PlayerSyncedHealthGuardMixin {

    /** LivingEntity 的 DATA_HEALTH（f_20961_，Float 型）；首次用时反射取。 */
    private static volatile EntityDataAccessor<?> HEALTH_908;
    private static volatile boolean healthLookupTried;

    private static EntityDataAccessor<?> healthAccessor() {
        if (!healthLookupTried) {
            healthLookupTried = true;
            try {
                java.lang.reflect.Field f = net.minecraft.world.entity.LivingEntity.class
                        .getDeclaredField("f_20961_");
                f.setAccessible(true);
                Object v = f.get(null);
                if (v instanceof EntityDataAccessor<?> a) {
                    HEALTH_908 = a;
                }
            } catch (Throwable ignored) { /* 允许：拿不到就不拦（退回 setHealth 闸） */ com.terminalbane.core.SilentWatch.note("mixin:PlayerSyncedHealthGuardMixin#1", ignored);}
        }
        return HEALTH_908;
    }

    @Inject(method = "m_135381_(Lnet/minecraft/network/syncher/EntityDataAccessor;Ljava/lang/Object;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSyncedHealth(EntityDataAccessor<?> key, Object value, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PlayerSyncedHealthGuardMixin#terminalbane$guardSyncedHealth")) {
            return;
        }
        try {
            EntityDataAccessor<?> hp = healthAccessor();
            if (hp == null || key != hp || !(value instanceof Float f)) {
                return;
            }
            // 取 owner（f_135344_）：只处理护体玩家
            net.minecraft.world.entity.Entity owner = null;
            try {
                java.lang.reflect.Field of = SynchedEntityData.class.getDeclaredField("f_135344_");
                of.setAccessible(true);
                Object o = of.get(this);
                if (o instanceof net.minecraft.world.entity.Entity e) {
                    owner = e;
                }
            } catch (Throwable ignored) { /* 允许 */ com.terminalbane.core.SilentWatch.note("mixin:PlayerSyncedHealthGuardMixin#2", ignored);}
            if (owner == null) {
                return;
            }
            if (com.terminalbane.core.DeathGuard.shouldBlockHealthWrite(owner, f.floatValue())) {
                com.terminalbane.core.DeathGuard.noteHealthBlocked(owner, f.floatValue());
                ci.cancel();
            }
        } catch (Throwable ignored) { /* 允许：闸门失败不影响数据同步 */ com.terminalbane.core.SilentWatch.note("mixin:PlayerSyncedHealthGuardMixin#3", ignored);}
    }
}
