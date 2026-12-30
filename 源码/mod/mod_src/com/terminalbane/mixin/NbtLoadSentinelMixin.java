package com.terminalbane.mixin;

import com.terminalbane.core.StoreSentinel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Function;

/**
 * 【第32轮修214】**存档哨兵**：拦"从存档 / NBT 重生"的目标（攻防推演第 ① 条口子）。
 * <p>
 * 挂接点：{@code EntityType.loadEntityRecursive(CompoundTag, Level, Function)}（SRG {@code m_20645_}）
 * —— 反序列化"NBT → 实体"的**唯一必经出口**（区块 Entities、结构文件、刷怪笼、实体重载都走它；
 * 批量版 {@code m_147045_} 也是逐个走这里）。
 * <p>
 * 判据全在 {@link StoreSentinel#shouldDrop}：命中在案目标（隔离档案 / 压制名单 / 类型清场 / 封印窗口）
 * 的实体**当场不返回** —— 它连"注册进自家静态复活表"这一步都做不到。
 * <p>
 * 安全性：本注入只做"要不要放它进来"，不动原版语义；异常一律吞掉；
 * mixins.json 的 {@code defaultRequire=0} ⇒ 万一 SRG 名对不上也只是不生效，不会崩。
 */
@Mixin(value = EntityType.class, remap = false)
public class NbtLoadSentinelMixin {

    @Inject(method = "m_20645_", at = @At("RETURN"), cancellable = true, remap = false)
    private static void terminalbane$dropRevivedFromNbt(CompoundTag tag, Level level,
                                                        Function<Entity, Entity> fn,
                                                        CallbackInfoReturnable<Entity> cir) {
        if (!com.terminalbane.core.MixinGate.allow("NbtLoadSentinelMixin#terminalbane$dropRevivedFromNbt")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("NbtLoadSentinelMixin#terminalbane$dropRevivedFromNbt");
        try {
            Entity e = cir.getReturnValue();
            if (e != null && StoreSentinel.shouldDrop(e)) {
                cir.setReturnValue(null);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:NbtLoadSentinelMixin#1", ignored);}
    }
}
