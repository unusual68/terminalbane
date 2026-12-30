package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/** 新旧两版使用相同的公开接口和输入，不把真实游戏里的独立挥剑链算入。 */
public final class EntryProbe {
    public static void main(String[] args) {
        Player player = new Player(new Level());
        Entity target = new Entity();
        int accepted = 0;
        for (String source : new String[]{"leftClick", "hurtEnemy", "leftClick", "hurtEnemy", "leftClick"}) {
            if (SwordEntry.claim(player, target, source)) accepted++;
        }
        System.out.printf("5 calls / 1 tick: accepted=%d, dedup=%d, watch=%d%n",
                accepted, SwordEntry.DEDUP.get(), SwordHealthGate.watched.get());
        if (args.length == 0 && (accepted != 1 || SwordHealthGate.watched.get() != 1
                || SwordEntry.DEDUP.get() != 4)) throw new AssertionError("entry contract");
    }
}
