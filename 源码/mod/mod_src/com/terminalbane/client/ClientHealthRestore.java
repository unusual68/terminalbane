package com.terminalbane.client;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.FakeHolderDataGuard;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.PlayerLifecycleCoordinator;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.world.food.FoodData;

/**
 * 【修680】单机客户端显示兜底：只在服务端确认原实例仍活着、正处于保护恢复窗口时，
 * 将该服务端实例的真实血量/食物度同步到本地副本。没有权威确认时什么也不改。
 * 不创建、替换或重新加入玩家；不把客户端历史值当作复活依据。
 */
public final class ClientHealthRestore {
    private static final AtomicLong ROUNDS = new AtomicLong();
    private static final AtomicLong HEALTH = new AtomicLong();
    private static final AtomicLong FOOD = new AtomicLong();
    private static final AtomicLong SCREENS = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();
    private static volatile String last = "尚未触发";

    private ClientHealthRestore() { }

    /** 只做恒定次数的本地字段读取；不在渲染线程扫世界、反射或抓栈。 */
    public static void tick() {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks()) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) return;
            IntegratedServer server = mc.getSingleplayerServer();
            if (server == null || !server.isRunning() || server.isStopped()) return;
            LocalPlayer player = mc.player;
            UUID id = player.getUUID();
            ROUNDS.incrementAndGet();
            // 受保护原实例在线 + 真血槽 >0 + 保护恢复窗口，缺一不可；
            // 多人服务器或真实死亡（包括服务端血量 0）均返回 null。
            PlayerLifecycleCoordinator.ProtectedVitals vitals =
                    PlayerLifecycleCoordinator.protectedClientVitals(id);
            if (vitals == null || mc.player != player || mc.level != player.level()) return;
            float localHealth = FakeHolderDataGuard.rawHealth(player);
            if (Float.isFinite(localHealth) && localHealth <= 0.0F
                    && FakeHolderDataGuard.writeRaw(player, vitals.health)) {
                HEALTH.incrementAndGet();
                last = "客户端血 " + localHealth + " → 服务端真血 " + vitals.health;
                GuardEvents.reportThrottled("clientHealth680:" + id,
                        "【修680】原玩家服务端真血=" + vitals.health
                                + "，客户端误显示=" + localHealth + " ⇒ 同一客户端实例已同步");
            }
            FoodData food = player.getFoodData();
            int serverFood = vitals.food;
            // 只接受服务端大于零的事实；原版 FoodData 类型防止伪装子类误报 0。
            if (food != null && food.getClass() == FoodData.class && food.getFoodLevel() == 0
                    && serverFood > 0 && serverFood <= 20) {
                food.setFoodLevel(serverFood);
                if (food.getFoodLevel() == serverFood) {
                    FOOD.incrementAndGet();
                    last = "客户端食物 0 → 服务端 " + serverFood;
                } else {
                    FAILED.incrementAndGet();
                }
            }
            // 之前已经出现的原版死亡界面不会因为加血自动消失：必须只清这一种界面，
            // 并在写回后核对真实同步槽与屏幕；自定义叠层留给既有防线处理。
            if (mc.screen != null && mc.screen.getClass() == DeathScreen.class
                    && FakeHolderDataGuard.rawHealth(player) > 0.0F) {
                mc.setScreen(null);
                if (mc.screen == null) {
                    SCREENS.incrementAndGet();
                    last = "原玩家存活，清掉残留原版死亡界面";
                } else {
                    FAILED.incrementAndGet(); // 下一个 tick 仍重试，不用 lastScreen 去重。
                }
            }
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("ClientHealthRestore.tick", t);
        }
    }

    public static String line() {
        return "客户端真值=巡" + ROUNDS.get() + "/血" + HEALTH.get() + "/食" + FOOD.get()
                + "/界面" + SCREENS.get() + "/失败" + FAILED.get() + "（" + last + "）";
    }
}
