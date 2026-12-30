package com.terminalbane.item;

import com.terminalbane.TerminalBaneMod;
import com.terminalbane.entity.ResearchMob;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.UseOnContext;

/** 【修750】研究台生物投放器：右键方块生成对应 Mode 的 ResearchMob。 */
public class ResearchSpawnItem extends Item {

    private final ResearchMob.Mode mode;

    public ResearchSpawnItem(ResearchMob.Mode mode, Properties properties) {
        super(properties);
        this.mode = mode;
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        if (!(ctx.getLevel() instanceof ServerLevel level)) {
            return InteractionResult.SUCCESS;
        }
        BlockPos pos = ctx.getClickedPos().relative(ctx.getClickedFace());
        Player owner = ctx.getPlayer();
        float yaw = owner == null ? 0.0F : owner.getYRot();
        if (mode == ResearchMob.Mode.ANCHOR_EATER_SWARM) {
            for (int i = 0; i < 4; i++) {
                spawn(level, pos, ResearchMob.Mode.ANCHOR_EATER, i * 0.8D - 1.2D, 0.0D, yaw, owner);
            }
        } else if (mode == ResearchMob.Mode.MIRROR_ENVOY) {
            spawn(level, pos, mode, 0.0D, 0.0D, yaw, owner);
            spawn(level, pos, ResearchMob.Mode.DECOY, 1.0D, 0.0D, yaw, owner);
            spawn(level, pos, ResearchMob.Mode.DECOY, -1.0D, 0.0D, yaw, owner);
        } else if (mode == ResearchMob.Mode.MIRROR_LEGION) {
            spawn(level, pos, mode, 0.0D, 0.0D, yaw, owner);
            for (int i = 0; i < 5; i++) {
                double a = i * Math.PI * 2.0D / 5.0D;
                spawn(level, pos, ResearchMob.Mode.DECOY, Math.cos(a) * 1.5D, Math.sin(a) * 1.5D, yaw, owner);
            }
        } else {
            spawn(level, pos, mode, 0.0D, 0.0D, yaw, owner);
        }
        ItemStack stack = ctx.getItemInHand();
        if (ctx.getPlayer() == null || !ctx.getPlayer().isCreative()) {
            stack.shrink(1);
        }
        return InteractionResult.sidedSuccess(level.isClientSide());
    }

    private static void spawn(ServerLevel level, BlockPos pos, ResearchMob.Mode mode,
                              double dx, double dz, float yaw, Player owner) {
        ResearchMob mob = new ResearchMob(TerminalBaneMod.RESEARCH_MOB.get(), level);
        mob.setMode(mode);
        mob.setOwner(owner);
        mob.moveTo(pos.getX() + 0.5D + dx, pos.getY(), pos.getZ() + 0.5D + dz, yaw, 0.0F);
        level.addFreshEntity(mob);
    }
}
