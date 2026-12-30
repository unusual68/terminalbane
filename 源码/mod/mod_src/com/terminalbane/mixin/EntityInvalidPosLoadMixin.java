package com.terminalbane.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修1103】**实体存档"非法位置"兜底**（治 9 连发的 {@code Loading entity NBT} 崩溃）。
 *
 * <p><b>病根（12-04 01:17~01:20 局，日志实锤）</b>：ThirdParty 被压制/深度清理后，
 * 区块存档里写进了位置为 {@code NaN/Infinity} 的残骸实体 NBT（vanilla 对 Pos 的
 * {@code Mth.clamp} 救不了 NaN）；下次加载区块时
 * {@code Entity#load} 抛 {@code IllegalStateException: Entity has invalid position}，
 * 外层包成 {@code ReportedException: Loading entity NBT} —— 本局连发 <b>9 次</b>，
 * 每次都打断区块实体批量加载（{@code EntityStorage.m_223456_} 的 stream 中断）。
 *
 * <p><b>做法</b>：{@code load}（{@code m_20258_}）HEAD 先洗一遍 NBT——
 * {@code Pos}/{@code Rotation}/{@code Motion} 里任何非 finite 值替换为 0，然后放行。
 * 实体照常进入世界（位置 0,0,0），交给既有压制/清理链路处置；崩不了、日志只有一条节流记录。
 */
@Mixin(value = Entity.class, priority = 15000)
public class EntityInvalidPosLoadMixin {

    private static boolean tb1103$finite(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    /** 把 list 里非 finite 的 double 归零；返回修正条数。 */
    private static int tb1103$sanitizeList(ListTag list) {
        if (list == null || list.isEmpty()) {
            return 0;
        }
        int fixed = 0;
        ListTag clean = new ListTag();
        for (int i = 0; i < list.size(); i++) {
            double v = list.getDouble(i);
            if (tb1103$finite(v)) {
                clean.add(DoubleTag.valueOf(v));
            } else {
                clean.add(DoubleTag.valueOf(0.0D));
                fixed++;
            }
        }
        if (fixed > 0) {
            for (int i = list.size() - 1; i >= 0; i--) {
                list.remove(i);
            }
            for (int i = 0; i < clean.size(); i++) {
                list.add(clean.get(i));
            }
        }
        return fixed;
    }

    @Inject(method = "m_20258_(Lnet/minecraft/nbt/CompoundTag;)V",
            at = @At("HEAD"), cancellable = false, remap = false)
    private void terminalbane$sanitizeNbtPos(CompoundTag tag, CallbackInfo ci) {
        try {
            if (tag == null) {
                return;
            }
            int fixed = 0;
            // Pos / Rotation / Motion 都是 double 列表
            if (tag.contains("Pos", 9)) {
                fixed += tb1103$sanitizeList(tag.getList("Pos", 6));
            }
            if (tag.contains("Rotation", 9)) {
                fixed += tb1103$sanitizeList(tag.getList("Rotation", 6));
            }
            if (tag.contains("Motion", 9)) {
                fixed += tb1103$sanitizeList(tag.getList("Motion", 6));
            }
            if (fixed > 0) {
                String tid = "?";
                try {
                    tid = tag.getString("id");
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityInvalidPosLoadMixin#1", ignored);}
                String uid = "?";
                try {
                    uid = tag.hasUUID("UUID") ? tag.getUUID("UUID").toString() : "-";
                } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityInvalidPosLoadMixin#2", ignored);}
                com.terminalbane.core.GuardEvents.reportThrottled("nbtPosFix1103",
                        "[修1103 NBT 兜底] 实体存档位置非法（" + fixed + " 个非 finite 值）"
                                + "｜类型=" + tid + "｜UUID=" + uid
                                + " ⇒ 已洗为合法值放行加载（防 Loading entity NBT 崩溃；残骸进世界后交防线处置）");
            }
        } catch (Throwable ignored) { /* 允许：兜底自身失败绝不影响加载 */ com.terminalbane.core.SilentWatch.note("mixin:EntityInvalidPosLoadMixin#3", ignored);}
    }
}
