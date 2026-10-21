package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.KlassGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;
import net.minecraftforge.client.gui.overlay.ForgeGui;

/**
 * 【2026-10-21 · 评审 P1-3】类指针守护的**客户端半边**。
 *
 * <p>为什么单独一个类：{@link KlassGuard} 是 core 类，DEDICATED_SERVER 也会加载；
 * 只要它字节码里有 {@code LocalPlayer/ClientLevel} 的符号引用，Forge RuntimeDistCleaner
 * 就会在类验证期报 "invalid dist DEDICATED_SERVER"（GameTest 实测会拖垮测试）。
 * 现在 core 只反射调用本类，client 符号全部留在这里。
 */
public final class KlassGuardClient {

    private static int counter;

    private KlassGuardClient() {
    }

    /** 由 {@link KlassGuard#tickClient()} 反射调用；内部 20 tick 节流。 */
    public static void tick() {
        try {
            if (!BaneConfig.klassGuard) {
                return;
            }
            if (++counter % 20 != 0) {
                return;
            }
            KlassGuard.noteSweep();
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            KlassGuard.checkStrictPublic("本地玩家", mc.player, LocalPlayer.class, true);
            KlassGuard.checkStrictPublic("本地世界", mc.level, ClientLevel.class, true);
            KlassGuard.checkStrictPublic("Minecraft本体", mc, Minecraft.class, true);
            try {
                KlassGuard.checkStrictPublic("Boss血条", mc.gui == null ? null : mc.gui.getBossOverlay(),
                        BossHealthOverlay.class, true);
            } catch (Throwable ignored) {
                /* 允许：Boss 血条字段缺失时跳过这一项 */
            }
            KlassGuard.checkStrictPublic("GUI", mc.gui, ForgeGui.class, true);
            KlassGuard.checkStrictPublic("关卡渲染器", mc.levelRenderer, LevelRenderer.class, true);
            KlassGuard.checkStrictPublic("游戏渲染器", mc.gameRenderer, GameRenderer.class, true);
            KlassGuard.checkStrictPublic("实体渲染调度器", mc.getEntityRenderDispatcher(),
                    EntityRenderDispatcher.class, true);
            try {
                for (EntityType<?> t : BuiltInRegistries.ENTITY_TYPE) {
                    KlassGuard.checkStrictPublic("实体类型", t, EntityType.class, false);
                }
            } catch (Throwable ignored) {
                /* 允许：注册表遍历失败时跳过这一项 */
            }
        } catch (Throwable ignored) {
            /* 允许：客户端巡检失败不能连累客户端 tick */
        }
    }
}
