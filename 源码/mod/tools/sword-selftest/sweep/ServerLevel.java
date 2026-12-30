package net.minecraft.server.level;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraftforge.entity.PartEntity;

public class ServerLevel extends Level {
    public final List<Entity> entities = new ArrayList<>();
    public final List<PartEntity<?>> parts = new ArrayList<>();
    public double wallZ = Double.POSITIVE_INFINITY;
    public int clips, scans;
    public ServerLevel getEntities() { return this; }
    public Iterable<Entity> getAll() { scans++; return entities; }
    public List<PartEntity<?>> getPartEntities() { return parts; }
    public BlockHitResult clip(ClipContext ray) {
        clips++;
        if (ray.to().z < wallZ) return null;
        return new BlockHitResult(ray.from().lerp(ray.to(), wallZ / ray.to().z), null, null, false);
    }
}
