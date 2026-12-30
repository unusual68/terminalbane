package com.terminalbane.item;
import net.minecraft.world.entity.Entity;
import net.minecraft.server.level.ServerPlayer;
public final class BaneSwordItem {
    public static int drops;
    public static void autoDrop(Entity e, ServerPlayer p) { drops++; }
}
