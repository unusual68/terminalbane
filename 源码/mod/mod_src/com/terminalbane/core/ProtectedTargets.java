package com.terminalbane.core;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修696d】给 agent 侧 {@code KillEntityGuard} 发布“哪些 UUID 是假玩家”的只读名单。
 *
 * <p>为什么走系统属性：agent 的 {@code 外部收尾} 入口闸只调用
 * {@link System#getProperty}，所以目标类加载器（对手模组的 第三方类加载器）**不需要**
 * 看见 mod 或 agent 的类；同一个 JVM 里客户端/服务端都能读。
 * <p>只发布**真·假玩家** UUID；归零兽/剑御傀儡/外观假人由 agent 按
 * {@code com.terminalbane.entity.} 类名前缀保护。
 */
public final class ProtectedTargets {

    /** 与 agent KillEntityGuard 约定的属性名（改名要两处同步）。 */
    public static final String PROP = "terminalbane.protectedTargets";
    /** 【修697】与 agent KillPlayerGuard 约定的属性名（玩家 UUID，逗号分隔）。 */
    public static final String PLAYER_PROP = "terminalbane.protectedPlayers";

    private static final Set<UUID> IDS = ConcurrentHashMap.newKeySet();
    /** 【修697】上次发布给 agent 的玩家名单（只有变化才写系统属性）。 */
    private static volatile String lastPlayers = "";

    private ProtectedTargets() {
    }

    public static void add(UUID id) {
        try {
            if (id != null && IDS.add(id)) {
                publish();
            }
        } catch (Throwable t) {
            SilentWatch.note("ProtectedTargets.add", t);
        }
    }

    public static void remove(UUID id) {
        try {
            if (id != null && IDS.remove(id)) {
                publish();
            }
        } catch (Throwable t) {
            SilentWatch.note("ProtectedTargets.remove", t);
        }
    }

    public static void clear() {
        try {
            if (!IDS.isEmpty()) {
                IDS.clear();
                publish();
            }
        } catch (Throwable t) {
            SilentWatch.note("ProtectedTargets.clear", t);
        }
    }

    public static int size() {
        return IDS.size();
    }

    /**
     * 【修697】把“护体/魂绑”玩家 UUID 发布给 agent 的 killPlayer 入口闸。
     *
     * <p>为什么走系统属性、且由 EntityPurge 驱动：agent 的入口闸要能读，又不能让
     * {@code 第三方工具} 所在的 第三方类加载器 看见 mod 类；EntityPurge 在安全模式/研究档
     * 下仍然跑，所以名单不会因为模式暂停而失效。只有集合变化时才 {@code setProperty}。
     */
    public static void syncPlayers(net.minecraft.server.MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            StringBuilder sb = new StringBuilder(64);
            int n = 0;
            for (net.minecraft.server.level.ServerPlayer p : server.getPlayerList().getPlayers()) {
                boolean prot;
                try {
                    prot = DeathItemGuard.protectedPlayer(p);
                } catch (Throwable t) {
                    prot = false;
                }
                if (!prot) {
                    continue;
                }
                if (n++ > 0) {
                    sb.append(',');
                }
                sb.append(p.getUUID());
            }
            String s = sb.toString();
            if (!s.equals(lastPlayers)) {
                lastPlayers = s;
                System.setProperty(PLAYER_PROP, s);
            }
        } catch (Throwable t) {
            SilentWatch.note("ProtectedTargets.syncPlayers", t);
        }
    }

    /** 【修697】当前发布的受保护玩家数（诊断用；空串=0）。 */
    public static int playerCount() {
        String s = lastPlayers;
        if (s == null || s.isEmpty()) {
            return 0;
        }
        int n = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == ',') {
                n++;
            }
        }
        return n;
    }

    private static void publish() {
        try {
            StringBuilder sb = new StringBuilder(64);
            for (UUID id : IDS) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(id);
            }
            System.setProperty(PROP, sb.toString());
        } catch (Throwable t) {
            SilentWatch.note("ProtectedTargets.publish", t);
        }
    }
}
