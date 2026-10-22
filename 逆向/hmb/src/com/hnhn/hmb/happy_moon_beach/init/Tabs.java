/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.init;

import com.hnhn.hmb.happy_moon_beach.init.Items;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ItemLike;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.RegistryObject;

public final class Tabs {
    public static final DeferredRegister<CreativeModeTab> REGISTRY = DeferredRegister.create((ResourceKey)Registries.f_279569_, (String)"hmb");
    public static final RegistryObject<CreativeModeTab> TAB = REGISTRY.register("hmd_mod_tab", () -> CreativeModeTab.builder().m_257737_(() -> new ItemStack((ItemLike)Items.HMB.get(), 1)).m_257941_((Component)Component.m_237113_((String)"Happy Moon Beach's Mod.")).m_257501_((itemDisplayParameters, output) -> output.m_246326_((ItemLike)Items.HMB.get())).m_257652_());
}

