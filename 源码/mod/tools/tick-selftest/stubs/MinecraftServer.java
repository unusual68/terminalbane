package net.minecraft.server;

import java.util.List;
import net.minecraft.server.level.ServerLevel;

public class MinecraftServer {
    private final List<ServerLevel> levels;
    public boolean sameThread = true;
    public boolean stopped;

    public MinecraftServer(ServerLevel... levels) { this.levels = List.of(levels); }
    public boolean isSameThread() { return sameThread; }
    public boolean isStopped() { return stopped; }
    public Iterable<ServerLevel> getAllLevels() { return levels; }
}
