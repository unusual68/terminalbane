package net.minecraft.world.level.entity;

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;

public class EntityTickList {
    public final Int2ObjectMap<Object> active = new Int2ObjectLinkedOpenHashMap<>();
    public final Int2ObjectMap<Object> passive = new Int2ObjectLinkedOpenHashMap<>();
    public Int2ObjectMap<Object> iterated;
}
