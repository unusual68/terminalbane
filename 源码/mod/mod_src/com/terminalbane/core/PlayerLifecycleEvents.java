package com.terminalbane.core;

import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** P0：玩家死亡/换维度克隆后的状态清理与位置同步，避免旧实体缓存让新玩家失联。 */
@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID,
        bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class PlayerLifecycleEvents {
    private PlayerLifecycleEvents() {}

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        try {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp) {
                PlayerLifecycleCoordinator.login(sp);
                SwordSoulbound.restore(sp);
                // 【20261222 · 建议 7.5】登录即下发 ERASED/灭绝快照（专用服客户端本地无真源）
                try {
                    com.terminalbane.net.BaneSyncNet.snapshotTo(sp);
                } catch (Throwable ignored) {
                }
                // 【修1123】进世界/重连同属"大件装载"，给 5 秒宽限（区块/实体/AI 一起涌进来）。
                DimensionGrace.begin(5000L);
            }
        } catch (Throwable t) { SilentWatch.note("PlayerLifecycleEvents.login", t); }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        try {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp) {
                PlayerLifecycleCoordinator.logout(sp);
                // 【2026-12-13】退出即撤销自伤会话 + 清掉本局误封的自己，避免跨存档残留
                SelfKillPass.leaveSession(sp);
                DeathTickSweep.onLogout(sp);
                HardBan.clearUuid(sp.getUUID());
            }
        } catch (Throwable t) { SilentWatch.note("PlayerLifecycleEvents.logout", t); }
    }

    @SubscribeEvent
    public static void onDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        try {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp) {
                PlayerLifecycleCoordinator.dimensionChanged(sp);
                // 【20261222 · 建议 7.5】换维度后重发快照，避免客户端在切换窗口拿旧镜像
                try {
                    com.terminalbane.net.BaneSyncNet.snapshotTo(sp);
                } catch (Throwable ignored) {
                }
                // 【修1123】跨维度后 8 秒宽限：审计/清场重活让路，只保"人能动"。
                //   本局 19:04 进入下界时 tick 停摆 31837ms（栈=EntityPurge→GuardTicker），
                //   切换完成后玩家 5 秒只 tick 了 1 次 ⇒ 表现就是"进下界动不了"。
                DimensionGrace.begin();
            }
        } catch (Throwable t) { SilentWatch.note("PlayerLifecycleEvents.dimension", t); }
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        try {
            if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer sp) {
                PlayerLifecycleCoordinator.respawnCommitted(sp);
                // 【修1214】先收尸：同 UUID 的旧实例若还挂在名单/实体段里，会撕裂追踪
                //   （2026-12-10 03:29 局：Force-added duplicate UUID ⇒ 重生后 LocalPlayer
                //   停在 removed 态、不 tick、动不了）。
                try {
                    RespawnSelfHeal.heal(sp);
                } catch (Throwable t) {
                    SilentWatch.note("PlayerLifecycleEvents.respawnHeal", t);
                }
                SwordSoulbound.restore(sp);
                // 【2026-12-16】自伤死亡物品：取回暂离的第三方物品 + 给重生宽限期（8 秒内不重复杀）
                DeathTickSweep.onRespawn(sp);
                // 【20261222 · 建议 7.5】重生后重发快照
                try {
                    com.terminalbane.net.BaneSyncNet.snapshotTo(sp);
                } catch (Throwable ignored) {
                }
                sp.setDeltaMovement(0.0D, 0.0D, 0.0D);
                sp.fallDistance = 0.0F;
                sp.inventoryMenu.sendAllDataToRemote();
                // 【修1123】重生 = 换维度的一种（客户端要重建 LocalPlayer + 重挂全部 capability）。
                DimensionGrace.begin(5000L);
            }
        } catch (Throwable t) { SilentWatch.note("PlayerLifecycleEvents.respawn", t); }
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        try {
            net.minecraft.world.entity.player.Player old = event.getOriginal();
            net.minecraft.world.entity.player.Player now = event.getEntity();
            if (!(old instanceof net.minecraft.server.level.ServerPlayer oldSp)
                    || !(now instanceof net.minecraft.server.level.ServerPlayer)) return;
            SwordSoulbound.remember(oldSp);
            PlayerLifecycleCoordinator.clone(old, now, event.isWasDeath());
            // Clone 的出生位置/动量/朝向都交给原版 respawn 规则；这里不复制旧尸体状态。
            if (now instanceof net.minecraft.server.level.ServerPlayer sp) {
                sp.inventoryMenu.sendAllDataToRemote();
                if (sp.containerMenu != sp.inventoryMenu) sp.containerMenu.broadcastChanges();
            }
        } catch (Throwable t) {
            SilentWatch.note("PlayerLifecycleEvents.clone", t);
        }
    }

    @SubscribeEvent
    public static void onServerStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
        try {
            SwordEntry.clearAll(); // 本局的命中窗口和横扫冷却不跨存档
            PlayerLifecycleCoordinator.clearAll();
            SelfKillPass.clearAll();   // 【2026-12-13】避免自伤会话跨世界/跨存档残留
            // 【20261222 · 建议 7.5/7.1】服务端停止：清客户端镜像与实体强引用锚点，避免跨档残留引用
            KillStateTable.clearRemote();
            ExtinctionStore.clearRemote();
            EntityAnchors.clearAll();
        }
        catch (Throwable t) { SilentWatch.note("PlayerLifecycleEvents.serverStopped", t); }
    }
}
