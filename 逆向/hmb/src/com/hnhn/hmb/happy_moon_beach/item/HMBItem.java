/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.item;

import com.hnhn.hmb.happy_moon_beach.MainMod;
import com.hnhn.hmb.happy_moon_beach.init.Items;
import com.hnhn.hmb.happy_moon_beach.item.ModSword;
import com.hnhn.hmb.happy_moon_beach.util.ObjectDestroy;
import java.awt.Color;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.common.ForgeMod;
import org.jetbrains.annotations.NotNull;

public final class HMBItem
extends ModSword {
    private static final Set<String> FunnyP = new HashSet<String>();
    private static final Minecraft mc = Minecraft.m_91087_();
    private static final boolean isGod = false;
    private static final boolean clearBlocks = MainMod.getBoolean("Mod.clearBlocks");
    private final List<ModSword.ToggleEntry> TOGGLE_TOOLTIPS = List.of(new ModSword.ToggleEntry("tooltip.hmb.clear_blocks", () -> clearBlocks, "tooltip.hmb.clear_blocks_desc"), new ModSword.ToggleEntry("tooltip.hmb.is_god_mode", () -> false, "tooltip.hmb.is_god_mode_descr"));
    private static final List<ModSword.TooltipEntry> STATIC_TOOLTIPS = List.of(new ModSword.TooltipEntry("tooltip.hmb.swing_kill", false), new ModSword.TooltipEntry("tooltip.hmb.cannot_kill_renders", true), new ModSword.TooltipEntry("tooltip.hmb.config_file", false), new ModSword.TooltipEntry("tooltip.hmb.notification", true), new ModSword.TooltipEntry("tooltip.hmb.music", false), new ModSword.TooltipEntry("tooltip.hmb.background", true), new ModSword.TooltipEntry("tooltip.hmb.author01", false), new ModSword.TooltipEntry("tooltip.hmb.author02", true), new ModSword.TooltipEntry("tooltip.hmb.credits01", false), new ModSword.TooltipEntry("tooltip.hmb.credits02", true));

    public static boolean isP(String string) {
        if (string == null) {
            return false;
        }
        return FunnyP.contains(string);
    }

    public static void add(String string) {
        if (string == null || HMBItem.isP(string)) {
            return;
        }
        FunnyP.add(string);
    }

    @Override
    public final String getNameKey() {
        return "item.hmb.happy_moon_beach";
    }

    public final void m_7373_(ItemStack itemStack, Level level, List<Component> list, TooltipFlag tooltipFlag) {
        for (ModSword.TooltipEntry record : STATIC_TOOLTIPS) {
            list.add(this.tr(record.key(), record.secondary()));
        }
        for (ModSword.ToggleEntry toggleEntry : this.TOGGLE_TOOLTIPS) {
            this.addToggle(list, toggleEntry);
        }
        list.add((Component)Component.m_237113_((String)I18n.m_118938_((String)"item.modifiers.mainhand", (Object[])new Object[0])));
        list.add((Component)Component.m_237113_((String)("H\u1ea1nh Nguy\u1ec7t H\u1ea3i Ng\u1ea1n " + I18n.m_118938_((String)"attribute.name.generic.attack_speed", (Object[])new Object[0]))));
        list.add((Component)Component.m_237113_((String)("F\u00e9licit\u00e9 Lunerive " + I18n.m_118938_((String)"attribute.name.generic.attack_damage", (Object[])new Object[0]))));
    }

    public final boolean m_7579_(ItemStack itemStack, LivingEntity livingEntity, LivingEntity livingEntity2) {
        if (livingEntity instanceof Player) {
            Player player = (Player)livingEntity;
            if (livingEntity2 != null) {
                ObjectDestroy.doInteract(player, (Entity)livingEntity2);
            }
        }
        return false;
    }

    public final UseAnim m_6164_(ItemStack itemStack) {
        return UseAnim.BLOCK;
    }

    public final int m_8105_(ItemStack itemStack) {
        return Integer.MAX_VALUE;
    }

    public final InteractionResult m_6225_(UseOnContext useOnContext) {
        if (!useOnContext.m_43725_().f_46443_) {
            this.destroyBlockAt(useOnContext.m_43725_(), useOnContext.m_8083_(), useOnContext.m_43723_());
        }
        return InteractionResult.SUCCESS;
    }

    public final boolean m_8096_(BlockState blockState) {
        return true;
    }

    private final void destroyBlockAt(Level level, BlockPos blockPos, @Nullable Player player) {
        if (!level.m_46749_(blockPos) || !clearBlocks) {
            return;
        }
        LevelChunk levelChunk = level.m_46745_(blockPos);
        BlockState blockState = level.m_8055_(blockPos);
        BlockState blockState2 = Blocks.f_50016_.m_49966_();
        if (blockState.m_60795_()) {
            return;
        }
        BlockEntity blockEntity = levelChunk.m_5685_(blockPos, LevelChunk.EntityCreationType.CHECK);
        if (player != null) {
            Block.m_49881_((BlockState)blockState, (Level)level, (BlockPos)blockPos, (BlockEntity)level.m_7702_(blockPos), (Entity)player, (ItemStack)new ItemStack((ItemLike)Items.HMB.get()));
        } else {
            Block.m_49950_((BlockState)blockState, (Level)level, (BlockPos)blockPos);
        }
        levelChunk.m_8114_(blockPos);
        level.m_7471_(blockPos, true);
        level.m_46747_(blockPos);
        level.markAndNotifyBlock(blockPos, levelChunk, blockState, Blocks.f_50016_.m_49966_(), 5, 1);
    }

    private final void destroyAround(LivingEntity livingEntity) {
        Player player;
        Level level = livingEntity.m_9236_();
        if (level.f_46443_) {
            return;
        }
        Player player2 = livingEntity instanceof Player ? (player = (Player)livingEntity) : null;
        player = livingEntity.m_20183_();
        for (BlockPos blockPos : BlockPos.m_121940_((BlockPos)player.m_7918_(-1, -1, -1), (BlockPos)player.m_7918_(1, 1, 1))) {
            this.destroyBlockAt(level, blockPos.m_7949_(), player2);
        }
    }

    public final float m_8102_(ItemStack itemStack, BlockState blockState) {
        return Float.POSITIVE_INFINITY;
    }

    public final void setDamage(ItemStack itemStack, int n) {
    }

    public final InteractionResultHolder<ItemStack> m_7203_(Level level, Player player, InteractionHand interactionHand) {
        if (player == null) {
            throw new RuntimeException("Player null?");
        }
        if (clearBlocks) {
            this.destroyAround((LivingEntity)player);
        }
        player.m_6672_(interactionHand);
        ObjectDestroy.doInteract(player, HMBItem.mc.f_91076_);
        return super.m_7203_(level, player, interactionHand);
    }

    public final InteractionResult m_6880_(ItemStack itemStack, Player player, LivingEntity livingEntity, InteractionHand interactionHand) {
        if (player != null && livingEntity != null) {
            ObjectDestroy.doInteract(player, (Entity)livingEntity);
        }
        return super.m_6880_(itemStack, player, livingEntity, interactionHand);
    }

    public final boolean onLeftClickEntity(ItemStack itemStack, Player player, Entity entity) {
        if (player != null && entity != null) {
            ObjectDestroy.doInteract(player, entity);
        }
        return super.onLeftClickEntity(itemStack, player, entity);
    }

    public final void m_5551_(ItemStack itemStack, Level level, LivingEntity livingEntity, int n) {
        if (livingEntity instanceof Player) {
            Player player = (Player)livingEntity;
            if (clearBlocks) {
                this.destroyAround(livingEntity);
            }
            ObjectDestroy.doInteract(player, HMBItem.mc.f_91076_);
        }
    }

    public final ItemStack m_5922_(ItemStack itemStack, Level level, LivingEntity livingEntity) {
        if (livingEntity instanceof Player) {
            Player player = (Player)livingEntity;
            ObjectDestroy.doInteract(player, HMBItem.mc.f_91076_);
        }
        return ItemStack.f_41583_;
    }

    public final boolean m_5812_(ItemStack itemStack) {
        return true;
    }

    public final boolean onEntitySwing(ItemStack itemStack, LivingEntity livingEntity) {
        if (livingEntity instanceof Player) {
            Player player = (Player)livingEntity;
            ObjectDestroy.doInteract(player, HMBItem.mc.f_91076_);
        }
        return super.onEntitySwing(itemStack, livingEntity);
    }

    public final boolean m_142522_(ItemStack itemStack) {
        return true;
    }

    public final int m_142158_(ItemStack itemStack) {
        Random random = new Random();
        return random.nextInt(1, 13);
    }

    public final int m_142159_(ItemStack itemStack) {
        float f = (float)Util.m_137550_() / 5000.0f % 1.0f;
        int n = Color.HSBtoRGB(f, 1.0f, 1.0f);
        int n2 = n >> 16 & 0xFF;
        int n3 = n >> 8 & 0xFF;
        int n4 = n & 0xFF;
        return this.getMCColorValue(n2, n3, n4);
    }

    private final int getMCColorValue(int n, int n2, int n3) {
        int[] nArray = new int[]{0, 170, 43520, 43690, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};
        int n4 = nArray[15];
        double d = Double.MAX_VALUE;
        for (int n5 : nArray) {
            int n6 = n5 >> 16 & 0xFF;
            int n7 = n5 >> 8 & 0xFF;
            int n8 = n5 & 0xFF;
            double d2 = (n - n6) * (n - n6) + (n2 - n7) * (n2 - n7) + (n3 - n8) * (n3 - n8);
            if (!(d2 < d)) continue;
            d = d2;
            n4 = n5;
        }
        return n4;
    }

    public final void m_6883_(ItemStack itemStack, Level level, Entity entity, int n, boolean bl) {
        if (entity instanceof Player) {
            ServerPlayer serverPlayer;
            LocalPlayer localPlayer;
            Player player = (Player)entity;
            HMBItem.add(player.m_7755_().getString());
            player.m_21153_(20.0f);
            if (player.m_21223_() < 20.0f) {
                player.m_7583_();
                player.revive();
                player.onAddedToWorld();
                player.m_6885_();
            }
            player.canUpdate(true);
            player.m_20095_();
            player.m_252836_();
            player.m_150110_().f_35938_ = true;
            player.m_150110_().f_35936_ = true;
            player.m_150110_().f_35937_ = true;
            player.m_150110_().f_35934_ = true;
            player.f_146810_ = false;
            player.m_6842_(false);
            player.m_20331_(true);
            player.f_146809_ = false;
            player.m_146924_(false);
            player.m_20340_(true);
            player.m_147244_(false);
            if (HMBItem.mc.f_91080_ instanceof DeathScreen) {
                player.m_6915_();
                if (HMBItem.mc.f_91080_ != null) {
                    HMBItem.mc.f_91080_ = null;
                }
                if (player instanceof LocalPlayer) {
                    localPlayer = (LocalPlayer)player;
                    localPlayer.m_108763_();
                } else if (player instanceof ServerPlayer) {
                    serverPlayer = (ServerPlayer)player;
                    serverPlayer.m_9230_();
                }
            }
            player.getPersistentData().m_128350_("Health", 20.0f);
            player.m_21051_(Attributes.f_22276_).m_22100_(20.0);
            localPlayer = player.m_21051_(Attributes.f_22281_);
            serverPlayer = player.m_21051_((Attribute)ForgeMod.BLOCK_REACH.get());
            AttributeInstance attributeInstance = player.m_21051_((Attribute)ForgeMod.ENTITY_REACH.get());
            if (localPlayer != null) {
                localPlayer.m_22100_(2048.0);
            }
            if (serverPlayer != null) {
                serverPlayer.m_22100_(1024.0);
            }
            if (attributeInstance != null) {
                attributeInstance.m_22100_(1024.0);
            }
            if (player.f_36078_ < Integer.MAX_VALUE) {
                player.f_36078_ = Integer.MAX_VALUE;
            }
            if (player instanceof LocalPlayer) {
                LocalPlayer localPlayer2 = (LocalPlayer)player;
                localPlayer2.m_108711_(false);
                localPlayer2.m_108760_(20.0f);
            } else if (player instanceof ServerPlayer) {
                ServerPlayer serverPlayer2 = (ServerPlayer)player;
                serverPlayer2.m_8985_(Integer.MAX_VALUE);
                serverPlayer2.m_9174_(Integer.MAX_VALUE);
            }
        }
    }

    public final void initializeClient(Consumer<IClientItemExtensions> consumer) {
        consumer.accept(new IClientItemExtensions(){

            @NotNull
            public final BlockEntityWithoutLevelRenderer getCustomRenderer() {
                return mc.m_91291_().getBlockEntityRenderer();
            }
        });
    }
}

