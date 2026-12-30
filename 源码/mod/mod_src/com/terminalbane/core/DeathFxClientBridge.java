package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Client death FX reflection bridge（common → client）.
 *
 * <p>Why: {@code HealthOnlyAttack}/{@code HealthHintPacket}/{@code BaneSwordItem} are common classes loaded
 * on DEDICATED_SERVER too; they must never symbolically reference {@code com.terminalbane.client.ClientDeathFx}
 * (client-only classes would be resolved on the server). This bridge checks {@code FMLEnvironment.dist} first and
 * is a hard no-op on dedicated servers; on clients it reflectively calls the static registration methods.
 *
 * <p>Used for:
 * <ul>
 *   <li>内置服：改血进入死亡态时立即登记（不等客户端 tick / 队列消费）；</li>
 *   <li>联机：terminalbane:hp deathFx 包到达时立即登记（不等客户端 tick）；</li>
 *   <li>剑左键客户端分支：本地一命中就登记（不等服务端包）。</li>
 * </ul>
 * 失败只留痕，不影响调用方；缓存 Method 句柄，避免每次命中反射查找。
 */
public final class DeathFxClientBridge {

    private static final String CLIENT_CLASS = "com.terminalbane.client.ClientDeathFx";
    private static volatile Method beginMethod;
    private static volatile Method beginRawMethod;

    private DeathFxClientBridge() {
    }

    /** 登记一个实体目标（传了实体对象，但 client 类只取 id/UUID/名字；内置服服务端实体不会被当客户端实体用）。 */
    public static void begin(Entity e, String source) {
        if (e == null) {
            return;
        }
        try {
            if (!isClient()) {
                return;
            }
            Method m = beginMethod;
            if (m == null) {
                Class<?> c = Class.forName(CLIENT_CLASS, false, DeathFxClientBridge.class.getClassLoader());
                m = c.getMethod("begin", Entity.class, String.class);
                beginMethod = m;
            }
            m.invoke(null, e, source);
        } catch (Throwable t) {
            SilentWatch.note("DeathFxClientBridge.begin", t);
        }
    }

    /** 仅按 entityId + UUID 登记（联机包路径）。 */
    public static void beginRaw(int entityId, UUID uuid, String source) {
        if (uuid == null) {
            return;
        }
        try {
            if (!isClient()) {
                return;
            }
            Method m = beginRawMethod;
            if (m == null) {
                Class<?> c = Class.forName(CLIENT_CLASS, false, DeathFxClientBridge.class.getClassLoader());
                m = c.getMethod("beginRaw", int.class, UUID.class, String.class);
                beginRawMethod = m;
            }
            m.invoke(null, Integer.valueOf(entityId), uuid, source);
        } catch (Throwable t) {
            SilentWatch.note("DeathFxClientBridge.beginRaw", t);
        }
    }

    /** 专用服务器/未初始化环境一律 no-op，绝不因缺 client 类而抛 ClassNotFound。 */
    private static boolean isClient() {
        try {
            return net.minecraftforge.fml.loading.FMLEnvironment.dist
                    == net.minecraftforge.api.distmarker.Dist.CLIENT;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
