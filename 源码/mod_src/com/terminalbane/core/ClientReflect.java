package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;

import net.minecraft.world.entity.Entity;

/**
 * 【CR75】core→client 反射桥：集中所有“读客户端对象”的反射，core 类不再符号引用
 * {@code Minecraft/ClientLevel/LocalPlayer}，避免 DEDICATED_SERVER 类验证期 RuntimeDistCleaner。
 *
 * <p>专用服：所有方法直接返回 null/空/false，不做 Class.forName。
 */
public final class ClientReflect {

    private static volatile boolean tried = false;
    private static volatile Class<?> mcClass;
    private static volatile Method getInstance;
    private static volatile Field levelField;
    private static volatile Field playerField;
    private static volatile Method entitiesForRendering;
    private static volatile Method isPaused;

    private ClientReflect() {
    }

    private static boolean client() {
        try {
            return net.minecraftforge.fml.loading.FMLEnvironment.dist
                    == net.minecraftforge.api.distmarker.Dist.CLIENT;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 公共只读判据：当前物理端是否客户端（专用服 false）。ChainMatrix 用它决定是否监控客户端链。 */
    public static boolean isClient() {
        return client();
    }

    private static synchronized void init() {
        if (tried) {
            return;
        }
        tried = true;
        try {
            mcClass = Class.forName("net.minecraft.client.Minecraft", false,
                    ClientReflect.class.getClassLoader());
            getInstance = mcClass.getMethod("getInstance");
            levelField = mcClass.getField("level");
            playerField = mcClass.getField("player");
            Class<?> levelClass = Class.forName("net.minecraft.client.multiplayer.ClientLevel", false,
                    ClientReflect.class.getClassLoader());
            entitiesForRendering = levelClass.getMethod("entitiesForRendering");
            isPaused = mcClass.getMethod("isPaused");
        } catch (Throwable ignored) {
            mcClass = null;
        }
    }

    public static Object mc() {
        if (!client()) {
            return null;
        }
        init();
        try {
            return mcClass == null ? null : getInstance.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object level() {
        Object mc = mc();
        if (mc == null) {
            return null;
        }
        try {
            return levelField == null ? null : levelField.get(mc);
        } catch (Throwable t) {
            return null;
        }
    }

    public static Object player() {
        Object mc = mc();
        if (mc == null) {
            return null;
        }
        try {
            return playerField == null ? null : playerField.get(mc);
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    public static Iterable<Entity> clientEntities() {
        Object level = level();
        if (level == null) {
            return Collections.emptyList();
        }
        try {
            Object v = entitiesForRendering == null ? null : entitiesForRendering.invoke(level);
            return v instanceof Iterable ? (Iterable<Entity>) v : Collections.emptyList();
        } catch (Throwable t) {
            return Collections.emptyList();
        }
    }

    public static boolean inWorld() {
        return level() != null;
    }

    public static boolean paused() {
        Object mc = mc();
        if (mc == null) {
            return false;
        }
        try {
            Object v = isPaused == null ? null : isPaused.invoke(mc);
            return v instanceof Boolean && (Boolean) v;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 本地玩家名（取不到返回 null）；用于命令目标判定。 */
    public static String playerName() {
        try {
            Object p = player();
            if (p == null) {
                return null;
            }
            Object profile = p.getClass().getMethod("getGameProfile").invoke(p);
            if (profile == null) {
                return null;
            }
            Object name = profile.getClass().getMethod("getName").invoke(profile);
            return name == null ? null : String.valueOf(name);
        } catch (Throwable t) {
            return null;
        }
    }

    public static void execute(Runnable r) {
        Object mc = mc();
        if (mc == null || r == null) {
            return;
        }
        try {
            mcClass.getMethod("execute", Runnable.class).invoke(mc, r);
        } catch (Throwable t) {
            /* 允许：投递失败时调用方自行忽略 */
        }
    }

    public static String screenName() {
        Object mc = mc();
        if (mc == null) {
            return "-";
        }
        try {
            java.lang.reflect.Field f = mcClass.getField("screen");
            Object s = f.get(mc);
            return s == null ? "-" : s.getClass().getSimpleName();
        } catch (Throwable t) {
            return "-";
        }
    }

    public static String heldItemName() {
        try {
            Object p = player();
            if (p == null) {
                return "?";
            }
            Object stack = p.getClass().getMethod("getMainHandItem").invoke(p);
            if (stack == null) {
                return "?";
            }
            Object item = stack.getClass().getMethod("getItem").invoke(stack);
            Class<?> reg = Class.forName("net.minecraft.core.registries.BuiltInRegistries", false,
                    ClientReflect.class.getClassLoader());
            Object itemReg = reg.getField("ITEM").get(null);
            Object key = itemReg.getClass().getMethod("getKey", Object.class).invoke(itemReg, item);
            return key == null ? "?" : String.valueOf(key);
        } catch (Throwable t) {
            return "?";
        }
    }

    public static int clientEntityCount() {
        int n = 0;
        for (Object ignored : clientEntities()) {
            n++;
        }
        return n;
    }

    /** 客户端类 line() 的反射读取；专用服返回 "-"（不加载 client 类）。 */
    public static String clientLine(String fqcn) {
        if (!client()) {
            return "-";
        }
        try {
            Class<?> c = Class.forName(fqcn, false, ClientReflect.class.getClassLoader());
            Object v = c.getMethod("line").invoke(null);
            return v == null ? "-" : String.valueOf(v);
        } catch (Throwable t) {
            return "-";
        }
    }

    /** ClientHalf.ROUNDS 的反射读取；专用服返回 0（不加载 ClientHalf）。 */
    public static long clientHalfRounds() {
        if (!client()) {
            return 0L;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.core.ClientHalf", false,
                    ClientReflect.class.getClassLoader());
            Object v = c.getField("ROUNDS").get(null);
            return v instanceof java.util.concurrent.atomic.AtomicLong
                    ? ((java.util.concurrent.atomic.AtomicLong) v).get() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }
}
