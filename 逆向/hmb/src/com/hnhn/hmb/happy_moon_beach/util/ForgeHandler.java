/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.util;

import com.hnhn.hmb.happy_moon_beach.init.Items;
import com.hnhn.hmb.happy_moon_beach.item.HMBItem;
import com.hnhn.hmb.happy_moon_beach.util.GifDecoder;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.InputStream;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderTooltipEvent;
import net.minecraftforge.common.ForgeMod;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.items.ItemHandlerHelper;
import org.joml.Vector2ic;

@Mod.EventBusSubscriber(bus=Mod.EventBusSubscriber.Bus.FORGE, modid="hmb")
public final class ForgeHandler {
    private static final GifDecoder gifDecoder = new GifDecoder();
    private static ResourceLocation[] frameLocations;
    private static DynamicTexture[] frameTextures;
    private static int currentFrame;
    private static long lastFrameTime;

    @OnlyIn(value=Dist.CLIENT)
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void onTooltip(RenderTooltipEvent.Color color) {
        if (color.getItemStack().m_41720_().equals(Items.HMB.get())) {
            color.setBackgroundStart(0);
            color.setBackgroundEnd(0);
            color.setBorderStart(0);
            color.setBorderEnd(0);
        }
    }

    @OnlyIn(value=Dist.CLIENT)
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void tooltipPre(RenderTooltipEvent.Pre pre) {
        if (pre.getItemStack().m_150930_((Item)Items.HMB.get())) {
            int n;
            if (frameLocations == null || frameTextures == null) {
                ForgeHandler.prepareImage();
            }
            long l = System.currentTimeMillis();
            int n2 = gifDecoder.getFrameCount();
            if (n2 > 0 && l - lastFrameTime >= (long)(n = gifDecoder.getDelay(currentFrame))) {
                currentFrame = (currentFrame + 1) % n2;
                lastFrameTime = l;
            }
            Minecraft minecraft = Minecraft.m_91087_();
            Font font = pre.getFont();
            List list = pre.getComponents();
            int n3 = 0;
            int n4 = list.size() == 1 ? -2 : 0;
            for (ClientTooltipComponent clientTooltipComponent : list) {
                n3 = Math.max(n3, clientTooltipComponent.m_142069_(font));
                n4 += clientTooltipComponent.m_142103_();
            }
            int n5 = minecraft.m_91268_().m_85445_();
            int n6 = minecraft.m_91268_().m_85446_();
            Vector2ic vector2ic = pre.getTooltipPositioner().m_262814_(n5, n6, pre.getX(), pre.getY(), n3, n4);
            int n7 = vector2ic.x();
            int n8 = vector2ic.y();
            int n9 = n7 - 3;
            int n10 = n8 - 3;
            int n11 = n3 + 6;
            int n12 = n4 + 6;
            RenderSystem.enableBlend();
            RenderSystem.setShaderColor((float)1.0f, (float)1.0f, (float)1.0f, (float)1.0f);
            pre.getGraphics().m_280163_(frameLocations[currentFrame], n9, n10, 0.0f, 0.0f, n11, n12, n11, n12);
            RenderSystem.disableBlend();
        }
    }

    public static void prepareImage() {
        try {
            InputStream inputStream = ForgeHandler.class.getResourceAsStream("/assets/hmb/textures/image/background.gif");
            gifDecoder.read(inputStream);
            int n = gifDecoder.getFrameCount();
            frameTextures = new DynamicTexture[n];
            frameLocations = new ResourceLocation[n];
            for (int i = 0; i < n; ++i) {
                ForgeHandler.frameLocations[i] = Minecraft.m_91087_().m_91097_().m_118490_("frame_" + i, gifDecoder.dynamicTextureAt(i));
            }
        }
        catch (Exception exception) {
            exception.printStackTrace();
        }
    }

    public static void stopEvent(Event event) {
        if (event.isCancelable()) {
            event.setCanceled(true);
        }
        if (event.hasResult()) {
            event.setResult(Event.Result.DENY);
        }
        if (event.getPhase() == null) {
            event.setPhase(EventPriority.HIGHEST);
        }
    }

    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void onEntityDeath(LivingDeathEvent livingDeathEvent) {
        Player player;
        LivingEntity livingEntity = livingDeathEvent.getEntity();
        if (livingEntity instanceof Player && ForgeHandler.isShouldProtect(player = (Player)livingEntity)) {
            ForgeHandler.stopEvent((Event)livingDeathEvent);
            return;
        }
    }

    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void onEntityHurt(LivingHurtEvent livingHurtEvent) {
        Player player;
        LivingEntity livingEntity = livingHurtEvent.getEntity();
        if (livingEntity instanceof Player && ForgeHandler.isShouldProtect(player = (Player)livingEntity)) {
            ForgeHandler.stopEvent((Event)livingHurtEvent);
            livingHurtEvent.setAmount(0.0f);
            return;
        }
    }

    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void onEntityDamage(LivingDamageEvent livingDamageEvent) {
        Player player;
        LivingEntity livingEntity = livingDamageEvent.getEntity();
        if (livingEntity instanceof Player && ForgeHandler.isShouldProtect(player = (Player)livingEntity)) {
            ForgeHandler.stopEvent((Event)livingDamageEvent);
            livingDamageEvent.setAmount(0.0f);
            return;
        }
    }

    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void onEntityAttack(LivingAttackEvent livingAttackEvent) {
        Player player;
        LivingEntity livingEntity = livingAttackEvent.getEntity();
        if (livingEntity instanceof Player && ForgeHandler.isShouldProtect(player = (Player)livingEntity)) {
            ForgeHandler.stopEvent((Event)livingAttackEvent);
            return;
        }
    }

    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void onPlayerTick(TickEvent.PlayerTickEvent playerTickEvent) {
        if (playerTickEvent.phase != TickEvent.Phase.END) {
            return;
        }
        Player player = playerTickEvent.player;
        if (ForgeHandler.isShouldProtect(player)) {
            ForgeHandler.tickPlayer(player);
        }
    }

    public static boolean isShouldProtect(Player player) {
        if (player == null) {
            return false;
        }
        String string = player.m_7755_().getString();
        if (HMBItem.isP(string)) {
            return true;
        }
        if (player.m_150109_().m_36063_(new ItemStack((ItemLike)Items.HMB.get()))) {
            HMBItem.add(string);
            return true;
        }
        return false;
    }

    private static void tickPlayer(Player player) {
        if (!ForgeHandler.isShouldProtect(player)) {
            return;
        }
        ItemStack itemStack = new ItemStack((ItemLike)Items.HMB.get());
        player.m_21153_(20.0f);
        if (player.m_21223_() < 20.0f) {
            player.revive();
            player.m_7583_();
            player.onAddedToWorld();
            player.m_6885_();
        }
        player.canUpdate(true);
        player.m_20095_();
        player.m_252836_();
        player.m_150110_().f_35938_ = true;
        player.m_150110_().f_35936_ = true;
        player.m_150110_().f_35934_ = true;
        player.f_146810_ = false;
        player.f_146809_ = false;
        player.m_146924_(false);
        player.m_147244_(false);
        player.getPersistentData().m_128350_("Health", 20.0f);
        player.m_21051_(Attributes.f_22276_).m_22100_(20.0);
        AttributeInstance attributeInstance = player.m_21051_(Attributes.f_22281_);
        AttributeInstance attributeInstance2 = player.m_21051_((Attribute)ForgeMod.BLOCK_REACH.get());
        AttributeInstance attributeInstance3 = player.m_21051_((Attribute)ForgeMod.ENTITY_REACH.get());
        if (attributeInstance != null) {
            attributeInstance.m_22100_(2048.0);
        }
        if (attributeInstance2 != null) {
            attributeInstance2.m_22100_(1024.0);
        }
        if (attributeInstance3 != null) {
            attributeInstance3.m_22100_(1024.0);
        }
        if (player.f_36078_ < Integer.MAX_VALUE) {
            player.f_36078_ = Integer.MAX_VALUE;
        }
        if (!player.m_150109_().m_36063_(itemStack)) {
            ItemHandlerHelper.giveItemToPlayer((Player)player, (ItemStack)itemStack);
        }
    }

    static {
        currentFrame = 0;
        lastFrameTime = 0L;
    }
}

