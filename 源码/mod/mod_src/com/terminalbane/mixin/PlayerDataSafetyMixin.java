package com.terminalbane.mixin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** P1：存档位置安全子集；只修 NaN/Infinity/越界坐标，不接管正常保存与重生。 */
@Mixin(value = PlayerDataStorage.class, remap = false)
public class PlayerDataSafetyMixin {
    private static boolean finite(double x) { return Double.isFinite(x) && Math.abs(x) < 30_000_000.0D; }

    @Inject(method = "m_78433_(Lnet/minecraft/world/entity/player/Player;)V", at = @At("HEAD"), remap = false)
    private void terminalbane$sanitizeSave(Player player, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PlayerDataSafetyMixin#terminalbane$sanitizeSave")) return;
        try {
            if (player == null || player.level() == null) return;
            if (!finite(player.getX()) || !finite(player.getY()) || !finite(player.getZ())
                    || player.getY() < player.level().getMinBuildHeight() - 64.0D
                    || player.getY() > player.level().getMaxBuildHeight() + 64.0D) {
                net.minecraft.core.BlockPos p = player.level().getSharedSpawnPos();
                player.setPosRaw(p.getX() + 0.5D, Math.max(p.getY(), player.level().getMinBuildHeight() + 1.0D), p.getZ() + 0.5D);
                player.setDeltaMovement(0.0D, 0.0D, 0.0D);
                player.fallDistance = 0.0F;
                com.terminalbane.core.GuardEvents.reportThrottled("playerDataSaveRepair",
                        "玩家存档安全：发现非法坐标，保存前回退出生点");
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("PlayerDataSafetyMixin.save", t);
        }
    }

    @Inject(method = "m_78435_(Lnet/minecraft/world/entity/player/Player;)Lnet/minecraft/nbt/CompoundTag;", 
            at = @At("RETURN"), remap = false)
    private void terminalbane$sanitizeLoad(Player player, CallbackInfoReturnable<CompoundTag> cir) {
        if (!com.terminalbane.core.MixinGate.allow("PlayerDataSafetyMixin#terminalbane$sanitizeLoad")) return;
        try {
            CompoundTag tag = cir.getReturnValue();
            if (tag == null || player == null || player.level() == null || !tag.contains("Pos", 9)) return;
            ListTag pos = tag.getList("Pos", 6);
            if (pos.size() < 3) return;
            double x = pos.getDouble(0), y = pos.getDouble(1), z = pos.getDouble(2);
            if (finite(x) && finite(y) && finite(z)
                    && y >= player.level().getMinBuildHeight() - 64.0D
                    && y <= player.level().getMaxBuildHeight() + 64.0D) return;
            net.minecraft.core.BlockPos p = player.level().getSharedSpawnPos();
            ListTag safe = new ListTag();
            safe.add(DoubleTag.valueOf(p.getX() + 0.5D));
            safe.add(DoubleTag.valueOf(Math.max(p.getY(), player.level().getMinBuildHeight() + 1.0D)));
            safe.add(DoubleTag.valueOf(p.getZ() + 0.5D));
            tag.put("Pos", safe);
            ListTag motion = new ListTag();
            motion.add(DoubleTag.valueOf(0.0D)); motion.add(DoubleTag.valueOf(0.0D)); motion.add(DoubleTag.valueOf(0.0D));
            tag.put("Motion", motion);
            tag.putFloat("FallDistance", 0.0F);
            com.terminalbane.core.GuardEvents.reportThrottled("playerDataLoadRepair",
                    "玩家存档安全：发现非法坐标，加载时回退出生点");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("PlayerDataSafetyMixin.load", t);
        }
    }
}
