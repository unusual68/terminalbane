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

    private static final long INIT_RETRY_NANOS = 1_000_000_000L;
    private static volatile long retryAfterNanos;
    private static volatile boolean ready;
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
        if (ready) {
            return;
        }
        long now = System.nanoTime();
        if (now < retryAfterNanos) {
            return;
        }
        try {
            mcClass = Class.forName("net.minecraft.client.Minecraft", false,
                    ClientReflect.class.getClassLoader());
            getInstance = method(mcClass, "getInstance", "m_91087_");
            levelField = field(mcClass, "level", "f_91073_");
            playerField = field(mcClass, "player", "f_91074_");
            Class<?> levelClass = Class.forName("net.minecraft.client.multiplayer.ClientLevel", false,
                    ClientReflect.class.getClassLoader());
            entitiesForRendering = method(levelClass, "entitiesForRendering", "m_104735_");
            isPaused = method(mcClass, "isPaused", "m_91104_");
            // 【修654】成员级降级：只要 getInstance 到手，mc() 就该能用（FPS/界面/诊断都依赖它）；
            //   level/player/entitiesForRendering 缺一个只影响对应功能，不能拖垮整条反射桥。
            //   本局实证：fps 全为 ? 的一种可能是 ready 被 entitiesForRendering 拖成 false ⇒ mc() 恒 null。
            ready = getInstance != null;
        } catch (Throwable ignored) {
            ready = false;
        }
        if (!ready) {
            // 【修653】进世界/资源重载前客户端实例可能尚未就绪：不能一次失败就永久空转。
            retryAfterNanos = System.nanoTime() + INIT_RETRY_NANOS;
            mcClass = null;
        }
    }

    /** 【修653】生产运行在 SRG 名下；开发/测试可能是 Mojmap 名。两套都试，禁止只写一套。 */
    private static Method method(Class<?> owner, String mojmap, String srg) {
        String[] names = {mojmap, srg};
        for (String n : names) {
            try {
                Method m = owner.getMethod(n);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
                /* 允许：该映射名下不存在；继续尝试下一套名字 */
            }
        }
        return null;
    }

    private static Field field(Class<?> owner, String mojmap, String srg) {
        String[] names = {mojmap, srg};
        for (String n : names) {
            Class<?> c = owner;
            while (c != null) {
                try {
                    Field f = c.getDeclaredField(n);
                    f.setAccessible(true);
                    return f;
                } catch (Throwable ignored) {
                    /* 允许：本层没有该字段；沿父类继续找 */
                    c = c.getSuperclass();
                }
            }
        }
        return null;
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
            // 【修653b】静默空列表会让客户端类型清场/傀儡上报永远空转且无人知晓 ⇒ 记一次。
            if (entitiesFailed.compareAndSet(false, true)) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane")
                        .warn("[ClientReflect] clientEntities() 失败，客户端类型清场将空转：" + t);
            }
            return Collections.emptyList();
        }
    }

    /** 【修653b】clientEntities 失败只报一次（避免每帧刷屏）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean entitiesFailed =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 当前是否有 overlay（资源重载/加载界面）；拿不到返回 null（调用方按"未加载"处理）。 */
    public static Object overlay() {
        if (!client()) {
            return null;
        }
        try {
            java.lang.reflect.Method m = method(mcClass, "getOverlay", "m_91110_");
            if (m == null) {
                return null;
            }
            return m.invoke(mc());
        } catch (Throwable t) {
            return null;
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
            Method profileOf = method(p.getClass(), "getGameProfile", "m_36316_");
            Object profile = profileOf == null ? null : profileOf.invoke(p);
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
            java.lang.reflect.Field f = field(mcClass, "screen", "f_91080_");
            Object s = f == null ? null : f.get(mc);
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
            Method mainHand = method(p.getClass(), "getMainHandItem", "m_21205_");
            Object stack = mainHand == null ? null : mainHand.invoke(p);
            if (stack == null) {
                return "?";
            }
            Method getItem = method(stack.getClass(), "getItem", "m_41720_");
            Object item = getItem == null ? null : getItem.invoke(stack);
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
