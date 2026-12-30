package net.minecraft.server;
public class MinecraftServer {
    public boolean running = true;
    public boolean stopped = false;
    public boolean sameThread = true;
    public int tickCount = 0;
    private final PlayerList playerList = new PlayerList();
    public boolean isSameThread() { return sameThread; }
    public boolean isStopped() { return stopped; }
    public boolean isRunning() { return running; }
    public int getTickCount() { return tickCount; }
    public PlayerList getPlayerList() { return playerList; }
}
