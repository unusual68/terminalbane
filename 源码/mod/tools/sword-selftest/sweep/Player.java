package net.minecraft.world.entity.player;
import java.util.UUID;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
public class Player extends LivingEntity {
    public UUID uuid = UUID.randomUUID();
    public Player(Level world) { super(world, 0, 0); }
    public UUID getUUID() { return uuid; }
}
