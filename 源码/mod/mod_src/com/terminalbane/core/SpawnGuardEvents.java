package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 【2026-12-18 · 通用做法/funny P1-1】防重生四层补齐（事件侧）：
 * 1. {@link LevelEvent.PotentialSpawns}：时停期间清空自然刷怪候选；
 * 2. {@link EntityEvent.Size}：已灭绝/已清场/已抹除实体尺寸压成 0×0（碰撞与渲染同时失效）；
 * 3. {@link EntityJoinLevelEvent}：类型灭绝/在案清场类型拒绝加入世界（补齐 EntityPurge 之前只查 typeHunt 的一层）。
 * 渲染兜底沿用既有 InCaseRenderMuteMixin/RenderLivingEvent 通道。
 */
public final class SpawnGuardEvents {

    private SpawnGuardEvents() {
    }

    @SubscribeEvent
    public static void onPotentialSpawns(LevelEvent.PotentialSpawns event) {
        try {
            if (ModeGate.skip("SpawnGuardEvents.potentialSpawns")) {
                return;
            }
            if (!TimeStall.isActive()) {
                return;
            }
            List<MobSpawnSettings.SpawnerData> snapshot =
                    new ArrayList<MobSpawnSettings.SpawnerData>(event.getSpawnerDataList());
            for (MobSpawnSettings.SpawnerData data : snapshot) {
                event.removeSpawnerData(data);
            }
        } catch (Throwable t) {
            SilentWatch.count("SpawnGuardEvents#onPotentialSpawns", t);
        }
    }

    @SubscribeEvent
    public static void onEntitySize(EntityEvent.Size event) {
        try {
            if (ModeGate.skip("SpawnGuardEvents.size")) {
                return;
            }
            Entity e = event.getEntity();
            if (e == null) {
                return;
            }
            if (TypePurge.typeBannedLoose(e.getClass().getName())
                    || ExtinctionStore.isExtinct(e)
                    || KillStateTable.isErased(e)
                    || SpawnField.reject(e)) {
                event.setNewSize(EntityDimensions.scalable(0.0F, 0.0F), false);
                event.setNewEyeHeight(0.0F);
            }
        } catch (Throwable t) {
            SilentWatch.count("SpawnGuardEvents#onEntitySize", t);
        }
    }

    @SubscribeEvent
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        try {
            if (ModeGate.skip("SpawnGuardEvents.join")) {
                return;
            }
            Entity e = event.getEntity();
            if (e == null) {
                return;
            }
            if (TypePurge.typeBannedLoose(e.getClass().getName())
                    || ExtinctionStore.isExtinct(e)
                    || KillStateTable.isErased(e)
                    || SpawnField.reject(e)) {
                event.setCanceled(true);
                return;
            }
        } catch (Throwable t) {
            SilentWatch.count("SpawnGuardEvents#onEntityJoin", t);
        }
    }
}
