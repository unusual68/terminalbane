package net.minecraftforge.entity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
public class PartEntity<T extends Entity> extends Entity {
    private final T parent;
    public PartEntity(Level world, T parent, double x, double z) {
        super(world, x, z);
        this.parent = parent;
    }
    public T getParent() { return parent; }
}
