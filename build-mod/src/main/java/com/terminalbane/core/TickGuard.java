package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * tick 表守护（第31轮修9 · **通用版**）。
 * <p>
 * MC 的实体 tick 靠 {@code EntityTickList}；被「换表 / 掏走玩家」之后，服务端就不再 tick 玩家
 * （表现：走不动 / 移动包没人处理）。这里**不去改任何字段**，只做一件事：
 * 每 20 tick 把在线玩家**塞回当前维度的 tick 表**（idempotent，重复塞无害）。
 * <p>
 * 因为「塞回当前表」不依赖「哪张表才是健康的」，所以对任何换表手段都通用，也没有写回字段的风险。
 */
public final class TickGuard {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    private static java.lang.reflect.Field serverTickListField;
    private static java.lang.reflect.Method tickListAdd;
    private static java.lang.reflect.Method tickListContains;
    private static java.lang.reflect.Field clientTickListField;
    private static java.lang.reflect.Method clientTickAdd;
    private static boolean resolved;
    private static boolean resolveWarned;
    private static boolean clientResolveWarned;
    private static long counter;
    private static long clientCounter;
    private static boolean loggedOnce;

    /** 第31轮修19：把玩家塞回 tick 表的累计次数（供「移动体检」诊断显示）。 */
    private static final java.util.concurrent.atomic.AtomicLong ADDS =
            new java.util.concurrent.atomic.AtomicLong();

    /** 第31轮修19：tick 表塞回次数。 */
    public static long addCount() {
        return ADDS.get();
    }

    /** 第31轮修21：反射是否解析成功（供「启动自检」判断，避免静默失效）。 */
    public static boolean ready() {
        return resolved && serverTickListField != null && tickListAdd != null;
    }

    private TickGuard() {
    }

    /** 服务端：把每个在线玩家塞回「当前维度的 tick 表」。 */
    public static void tickServer(MinecraftServer server) {
        try {
            if (!BaneConfig.fixWorldTables || server == null) {
                return;
            }
            if (++counter % 20 != 0) {
                return;
            }
            if (!resolved) {
                resolved = true;
                serverTickListField = findTickListField(ServerLevel.class);
                if (serverTickListField != null) {
                    // 第31轮修20：**必须双认官方名与 SRG 名**！
                    // 运行时（生产环境）EntityTickList 的成员名是 SRG：add = m_156908_、contains = m_156914_、
                    // 历史上这里只找官方名 "add" → NoSuchMethodException → tickListAdd=null →
                    // 每 tick 静默 return，**守护从修9 起一直没生效**（诊断里的「tick表塞回=0」就是证据）。
                    Class<?> listType = serverTickListField.getType();
                    tickListAdd = findEntityMethod(listType, new String[]{"add", "m_156908_"});
                    tickListContains = findEntityMethod(listType, new String[]{"contains", "m_156914_"});
                }
                if (serverTickListField == null || tickListAdd == null) {
                    if (!resolveWarned) {
                        resolveWarned = true;
                        LOG.warn("[TerminalBane] tick 表守护无法解析（字段={} 方法={}）——守护不可用（不再静默）",
                                serverTickListField, tickListAdd);
                    }
                    return;
                }
            }
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    Object list = serverTickListField.get(level);
                    if (list == null) {
                        continue;
                    }
                    for (ServerPlayer player : level.players()) {
                        try {
                            Object list2 = list;
                            // 第31轮修20：先在表里就别重复塞（contains 用双名解析；解析不到就退回"每次都塞"）
                            boolean needAdd = true;
                            if (tickListContains != null) {
                                try {
                                    needAdd = !((Boolean) tickListContains.invoke(list2, player));
                                } catch (Throwable ignored) {
                                    needAdd = true;
                                }
                            }
                            if (needAdd) {
                                tickListAdd.invoke(list2, player);
                                ADDS.incrementAndGet(); // 第31轮修19/20：真的补塞了才计数
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!loggedOnce) {
                loggedOnce = true;
                LOG.info("[TerminalBane] tick 表守护已就位（通用：每 20 tick 把玩家塞回当前 tick 表）。");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 客户端：把本地玩家塞回客户端 tick 表（20 tick 节流 + 字段/方法缓存）。 */
    public static void tickClient(net.minecraft.client.multiplayer.ClientLevel level, net.minecraft.world.entity.Entity player) {
        try {
            if (!BaneConfig.fixWorldTables || level == null || player == null) {
                return;
            }
            if (++clientCounter % 20 != 0) {
                return;
            }
            if (clientTickListField == null) {
                if (clientResolveFailed) {
                    return;
                }
                clientTickListField = findTickListField(net.minecraft.client.multiplayer.ClientLevel.class);
                if (clientTickListField == null) {
                    clientResolveFailed = true;
                    if (!clientResolveWarned) {
                        clientResolveWarned = true;
                        LOG.info("[TerminalBane] 客户端 tick 表守护：本版本客户端没有 EntityTickList 字段，跳过（无影响）");
                    }
                    return;
                }
                // 第31轮修20：客户端同样双认官方名 / SRG 名
                clientTickAdd = findEntityMethod(clientTickListField.getType(), new String[]{"add", "m_156908_"});
                if (clientTickAdd == null) {
                    clientResolveFailed = true; // 【车45DL · 修583】解析不到 ⇒ 不再每 20 tick 重试
                    return;
                }
            }
            Object list = clientTickListField.get(level);
            if (list == null) {
                return;
            }
            clientTickAdd.invoke(list, player);
        } catch (Throwable ignored) {
        }
    }

    /** 在类（含父类）里找类型名以 {@code EntityTickList} 结尾的字段。 */
    private static java.lang.reflect.Field findTickListField(Class<?> type) {
        try {
            Class<?> current = type;
            while (current != null && current != Object.class) {
                for (java.lang.reflect.Field field : current.getDeclaredFields()) {
                    if (field.getType().getName().endsWith("EntityTickList")) {
                        field.setAccessible(true);
                        return field;
                    }
                }
                current = current.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 第31轮修20：按「官方名 + SRG 名」双认，找一个形如 {@code (Entity)V} / {@code (Entity)Z} 的方法。
     * <p>
     * 生产环境（SRG）里 {@code EntityTickList.add} 叫 {@code m_156908_}、{@code contains} 叫 {@code m_156914_}；
     * 只写官方名会 {@code NoSuchMethodException} → 守护静默失效（修9~修19 的真实状况）。
     */
    private static java.lang.reflect.Method findEntityMethod(Class<?> type, String[] names) {
        for (String name : names) {
            try {
                java.lang.reflect.Method m = type.getDeclaredMethod(name, net.minecraft.world.entity.Entity.class);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /**
     * 第31轮修36：把实体从**服务端 tick 表**里摘掉。
     * <p>
     * 用途：目标"每 tick 自我回血 / 自我重新注册回来"时（实测：某 boss 实体被写血 0 之后又满血），
     * 只要它不再被 tick，它自己的 `tick()` 就没机会跑 ⇒ 杀不掉的问题自然解决。
     * SRG 名：{@code EntityTickList.remove = m_156912_}（javap 实测，与 {@code add=m_156908_} 同）
     */
    public static boolean removeFromTickList(ServerLevel level, net.minecraft.world.entity.Entity entity) {
        try {
            if (level == null || entity == null) {
                return false;
            }
            java.lang.reflect.Field f = serverTickListField;
            if (f == null) {
                if (passiveResolveFailed) {
                    return false;
                }
                f = findTickListField(level.getClass());
                if (f == null) {
                    passiveResolveFailed = true; // 【车45DL · 修583】解析不到 ⇒ 不再每次重试
                    return false;
                }
                serverTickListField = f;
            }
            Object list = f.get(level);
            if (list == null) {
                return false;
            }
            if (!tickRemoveTried) {
                tickListRemove = findEntityMethod(list.getClass(), new String[]{"remove", "m_156912_"});
                tickRemoveTried = true;
            }
            if (tickListRemove == null) {
                return false;
            }
            tickListRemove.invoke(list, entity);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static java.lang.reflect.Method tickListRemove;
    private static boolean tickRemoveTried;
    /** 【车45DL · 修583】客户端解析失败 ⇒ 不再重试。 */
    private static volatile boolean clientResolveFailed;
    /** 【车45DL · 修583】被动解析（去 tick 表）失败 ⇒ 不再重试。 */
    private static volatile boolean passiveResolveFailed;

    /** 第31轮修20：某个玩家现在在不在某维度的 tick 表里（供「移动体检」显示；解析不到返回 null）。 */
    public static Boolean inServerTickList(ServerLevel level, ServerPlayer player) {
        try {
            if (!resolved) {
                return null;
            }
            if (serverTickListField == null || tickListContains == null || level == null || player == null) {
                return null;
            }
            Object list = serverTickListField.get(level);
            if (list == null) {
                return null;
            }
            return (Boolean) tickListContains.invoke(list, player);
        } catch (Throwable ignored) {
            return null;
        }
    }
}