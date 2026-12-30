package net.minecraft.world.entity.player;

import net.minecraft.world.Container;

/** 自测桩：只保留 player 字段（判断"是不是该玩家自己的背包"）。 */
public class Inventory implements Container {

    public final Player player;

    public Inventory(Player player) {
        this.player = player;
    }
}
