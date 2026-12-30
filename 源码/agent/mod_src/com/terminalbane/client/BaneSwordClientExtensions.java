package com.terminalbane.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;

/**
 * 【2026-12-18 · 外部模组同款】第一人称手持变换。
 *
 * <p>完全照抄外部模组 {@code SilentClass104Kqyf7bTqGs#applyForgeHandTransform} 的默认分支
 * （其动画预设默认为 "1-7"，跳过 24 项自定义动作 switch）：
 * 使用中（按住右键）时把剑举到镜头前，三段平移 + XYZ 旋转；不使用时交还原版。
 * 仍保留 {@link BaneConfig#swordBlockAnim} 开关以兼容本模组 GUI。
 */
public class BaneSwordClientExtensions implements IClientItemExtensions {

    private static final BaneSwordClientExtensions INSTANCE = new BaneSwordClientExtensions();

    public static BaneSwordClientExtensions get() {
        return INSTANCE;
    }

    @Override
    public boolean applyForgeHandTransform(PoseStack pose, LocalPlayer player, HumanoidArm arm, ItemStack stack,
                                           float partialTick, float equipProcess, float swingProcess) {
        try {
            if (!BaneConfig.swordBlockAnim || player == null || pose == null || stack == null) {
                return false;
            }
            if (!player.isUsingItem() || !ItemStack.matches(player.getUseItem(), stack)) {
                return false;
            }
            int n = arm == HumanoidArm.RIGHT ? 1 : -1;
            pose.translate(n * 0.56f, -0.52f + equipProcess * -0.6f, -0.72f);
            pose.translate(n * -0.14142136f, 0.08f, 0.14142136f);
            pose.translate(0.0, 0.1145, 0.0);
            pose.mulPose(Axis.XP.rotationDegrees(-102.25f));
            pose.mulPose(Axis.YP.rotationDegrees(n * 13.365f));
            pose.mulPose(Axis.ZP.rotationDegrees(n * 78.05f));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
