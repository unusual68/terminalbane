package net.minecraft.server.level;

import net.minecraft.world.level.entity.EntityTickList;

public class ServerLevel {
    private EntityTickList list;
    public void replace(EntityTickList list) { this.list = list; }
}
