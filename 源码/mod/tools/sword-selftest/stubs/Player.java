package net.minecraft.world.entity.player;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

public class Player extends Entity {
    public Level world;
    public Player(Level world) { this.world = world; }
    public Level level() { return world; }
}
