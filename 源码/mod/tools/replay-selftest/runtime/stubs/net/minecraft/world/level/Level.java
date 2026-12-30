package net.minecraft.world.level;
import net.minecraft.server.MinecraftServer;
public class Level {
    public boolean clientSide;
    public MinecraftServer server;
    public boolean isClientSide() { return clientSide; }
    public MinecraftServer getServer() { return server; }
}
