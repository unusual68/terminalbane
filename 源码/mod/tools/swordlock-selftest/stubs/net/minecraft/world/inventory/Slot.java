package net.minecraft.world.inventory;

import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/** 自测桩：只保留 container 字段。 */
public class Slot {

    public final Container container;

    public Slot(Container container) {
        this.container = container;
    }

    public boolean mayPlace(ItemStack stack) {
        return true;
    }
}
