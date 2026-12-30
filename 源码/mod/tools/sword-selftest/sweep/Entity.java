package net.minecraft.world.entity;

import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

public class Entity {
    public final Level world;
    public final double x, z;
    public double y;
    public float width = 0.6F, height = 2;
    public boolean removed, present = true;
    public Entity(Level world, double x, double z) { this.world = world; this.x = x; this.z = z; }
    public Level level() { return world; }
    public double getX() { return x; }
    public double getY() { return y; }
    public double getZ() { return z; }
    public float getBbHeight() { return height; }
    public float getBbWidth() { return width; }
    public AABB getBoundingBox() {
        return new AABB(x - width / 2, y, z - width / 2, x + width / 2, y + height, z + width / 2);
    }
    public double distanceToSqr(Entity e) {
        return (x-e.x)*(x-e.x) + (y-e.y)*(y-e.y) + (z-e.z)*(z-e.z);
    }
    public boolean isRemoved() { return removed; }
    @Override public boolean equals(Object other) { throw new AssertionError("entity.equals"); }
    @Override public int hashCode() { throw new AssertionError("entity.hashCode"); }
}
