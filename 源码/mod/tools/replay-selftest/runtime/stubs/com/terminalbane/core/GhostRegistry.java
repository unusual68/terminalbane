package com.terminalbane.core;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
public final class GhostRegistry {
    public static final Set<UUID> ghosts = new HashSet<UUID>();
    public static void rememberGhost(Entity e) {
        if (e == null || BaneCore.isRealPlayer(e)) return;
        ghosts.add(e.getUUID());
    }
    public static boolean isRememberedGhost(UUID id) { return id != null && ghosts.contains(id); }
}
