package net.minecraft.world.level;

public final class Level {
    public long tick;
    public boolean unavailable;

    public long getGameTime() {
        if (unavailable) throw new IllegalStateException("no world clock");
        return tick;
    }
}
