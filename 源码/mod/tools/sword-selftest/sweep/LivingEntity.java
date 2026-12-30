package net.minecraft.world.entity;
import net.minecraft.world.level.Level;
public class LivingEntity extends Entity {
    public boolean alive = true;
    public LivingEntity(Level world, double x, double z) { super(world, x, z); }
    public boolean isAlive() { return alive; }
}
