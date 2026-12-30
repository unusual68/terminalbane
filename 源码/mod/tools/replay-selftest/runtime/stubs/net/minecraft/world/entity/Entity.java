package net.minecraft.world.entity;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.level.Level;
public class Entity {
    public final UUID uuid;
    public final int id;
    public Level level;
    public boolean realPlayer;
    public final List<Entity> parts = new ArrayList<Entity>();
    public boolean partsNull = false;
    public Entity(UUID uuid, int id, Level level) {
        this.uuid = uuid;
        this.id = id;
        this.level = level;
    }
    public Level level() { return level; }
    public UUID getUUID() { return uuid; }
    public int getId() { return id; }
    public Collection<Entity> getParts() { return partsNull ? null : parts; }
}
