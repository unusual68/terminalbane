/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.item;

import com.hnhn.hmb.happy_moon_beach.minecraft.Text;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraftforge.common.MinecraftForge;

public abstract class ModSword
extends Item {
    protected ModSword() {
        super(new Item.Properties().m_41487_(1).m_41497_(Rarity.COMMON));
        MinecraftForge.EVENT_BUS.register((Object)this);
    }

    protected abstract String getNameKey();

    protected String getRainbowName() {
        return Text.rainbowMulti(Component.m_237115_((String)this.getNameKey()).getString());
    }

    public final Component m_7626_(ItemStack itemStack) {
        return Component.m_237113_((String)this.getRainbowName());
    }

    public final Component m_41466_() {
        return Component.m_237113_((String)this.getRainbowName());
    }

    protected final String m_41467_() {
        return this.getRainbowName();
    }

    public final String m_5524_() {
        return this.getRainbowName();
    }

    public final String m_5671_(ItemStack itemStack) {
        return this.getRainbowName();
    }

    protected final Component txt(String string, boolean bl) {
        String string2 = Component.m_237115_((String)string).getString();
        return Component.m_237113_((String)(bl ? Text.rainbow2(string2) : Text.rainbow(string2)));
    }

    protected final Component state(String string, boolean bl) {
        String string2 = Component.m_237115_((String)(bl ? "tooltip.hmb.on" : "tooltip.hmb.off")).getString();
        return this.txt(Component.m_237115_((String)string).getString() + ": " + string2, true);
    }

    protected final Component tr(String string, boolean bl) {
        return this.txt(Component.m_237115_((String)string).getString(), bl);
    }

    protected final void addToggle(List<Component> list, ToggleEntry toggleEntry) {
        list.add(this.state(toggleEntry.stateKey(), toggleEntry.value().getAsBoolean()));
        list.add(this.tr(toggleEntry.descriptionKey(), false));
    }

    protected record ToggleEntry(String stateKey, BooleanSupplier value, String descriptionKey) {
    }

    protected record TooltipEntry(String key, boolean secondary) {
    }
}

