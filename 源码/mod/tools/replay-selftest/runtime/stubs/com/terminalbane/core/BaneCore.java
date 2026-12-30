package com.terminalbane.core;
import net.minecraft.world.entity.Entity;
public final class BaneCore {
    public static boolean isRealPlayer(Entity e) { return e != null && e.realPlayer; }
}
