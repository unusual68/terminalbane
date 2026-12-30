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

    /**
     * 取玩家的 FoodData（1.20.1：{@code Player.f_36081_} / {@code foodData}）。
     *
     * <p>走反射而不是字段直引：这个位置在各版本里改过名，而且本类属于 client 半边，
     * 少一个硬依赖就少一处 RuntimeDistCleaner 风险。取不到就返回 null（只少查一项）。
     */
    private static Object foodDataOf(net.minecraft.world.entity.player.Player p) {
        // 【修684】★旧实现读错了字段名★：它找的是 f_36081_，而 1.20.1 里
        //   f_36081_ = enchantmentSeed（int），真正的 foodData 是 f_36097_。
        //   反射读 int 字段会被装箱成 Integer ⇒ 每局都报一次
        //   「食物数据 被换成 java.lang.Integer」的假警报（14:18 / 16:07 两局各一条），
        //   而对手真把 FoodData 换成子类时反而**查不到**。
        //   现在先走原版访问器（真身），访问器取不到时再用**声明类型必须是 FoodData**的反射兜底。
        try {
            return p.getFoodData();
        } catch (Throwable ignored) {
            /* 允许：字段里装的是非 FoodData 对象时访问器可能抛，交给下面反射取真身 */
        }
        try {
            for (Class<?> c = p.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (String n : new String[]{"foodData", "f_36097_"}) {
                    try {
                        java.lang.reflect.Field f = c.getDeclaredField(n);
                        if (f.getType() != net.minecraft.world.food.FoodData.class) {
                            continue;   // 只认声明类型，杜绝再读成 enchantmentSeed(int)
                        }
                        f.setAccessible(true);
                        return f.get(p);
                    } catch (NoSuchFieldException ignored) {
                        /* 允许：换下一个候选名/上一层父类 */
                    }
                }
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("KlassGuardClient.foodDataOf", t);
        }
        return null;
    }

    /** 由 {@link KlassGuard#tickClient()} 反射调用；核心对象 5 tick 巡检，实体类型注册表 20 tick。 */
    public static void tick() {
        try {
            if (!BaneConfig.klassGuard) {
                return;
            }
            // 【第39轮】核心对象从 20 tick（1 秒）加快到 5 tick（4Hz）：参照第三方模组/外部模组/Lessier 的
            //   持续还原，对一次性掉包更快恢复；仍只做类比较，成本极低。
            if (++counter % 5 != 0) {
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
            // 【修679】背包与食物数据也要查：对手把 Inventory 换成 DeathInventory
            //   （2026-11-09 11:46 局日志：背包类=DeathInventory，选中槽物品类=ItemStack），
            //   同一套手法还包括 DeathServerPlayer / DeathMinecraft / DeathLocalPlayer /
            //   DeathForgeGui / DeathGameRenderer / DeathWindow —— 这一处以前漏查，
            //   于是背包被换成它的子类后，读出来的槽位/物品全是它编的（表现：物品紫黑、格子空）。
            try {
                if (mc.player != null) {
                    Object inv = mc.player.getInventory();
                    if (inv != null) {
                        KlassGuard.checkStrictPublic("背包", inv,
                                net.minecraft.world.entity.player.Inventory.class, true);
                    }
                    Object food = foodDataOf(mc.player);
                    if (food != null) {
                        KlassGuard.checkStrictPublic("食物数据", food,
                                net.minecraft.world.food.FoodData.class, true);
                    }
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("KlassGuardClient.inv", t);
            }
            // 注册表遍历保持每 20 tick 一次（与改前频率一致），避免 4 倍遍历成本。
            if (counter % 20 != 0) {
                return;
            }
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
