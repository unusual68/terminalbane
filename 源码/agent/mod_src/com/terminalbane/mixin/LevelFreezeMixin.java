package com.terminalbane.mixin;

import com.terminalbane.core.TimeStall;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【第32轮修125】时序删去 · 方块实体冻结：短路 {@code Level.tickBlockEntities}（SRG {@code m_46463_()}，
 * CFR 实锤：方法体遍历 tickingBlockEntities 逐个 tick）。
 * <p>
 * 效果：熔炉 / 刷怪笼 / 漏斗 / 酿造台等所有方块实体在时序删去期间不 tick；解冻恢复。
 * 注入 Level 基类（双端），客户端/服务端各自按本侧 TimeStall 状态判断。
 */
@Mixin(value = Level.class, remap = false)
public class LevelFreezeMixin {

    @Inject(method = "m_46463_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeBlockEntities(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("LevelFreezeMixin#terminalbane$freezeBlockEntities")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("LevelFreezeMixin#terminalbane$freezeBlockEntities");
        try {
            Level self = (Level) (Object) this;
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.LEVEL_TICK, TimeStall.isActive(self))) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:LevelFreezeMixin#1", ignored);}
    }

    /** 【20261223 · 参考 某剑类模组】天空亮度更新在时停期暂停（防止光照随时间/天气跳变）。 */
    @Inject(method = "m_46465_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$freezeSkyBrightness(CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("LevelFreezeMixin#terminalbane$freezeSkyBrightness")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("LevelFreezeMixin#terminalbane$freezeSkyBrightness");
        try {
            Level self = (Level) (Object) this;
            if (com.terminalbane.core.FreezeDeny.deny(com.terminalbane.core.FreezeDeny.Kind.SERVER_LEVEL,
                    TimeStall.isActive(self))) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
            com.terminalbane.core.SilentWatch.note("mixin:LevelFreezeMixin#sky", ignored);
        }
    }
}