package net.minecraft.world.entity.player;

/** 自测桩：只保留日志用的玩家名。 */
public class Player {

    private final String name;

    public Player(String name) {
        this.name = name;
    }

    public String getScoreboardName() {
        return name;
    }
}
