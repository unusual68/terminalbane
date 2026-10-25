package com.terminalbane.core;

import net.minecraft.core.NonNullList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR88d · A10】**引用身份校验（扩展）**：只读比对玩家背包列表与同步数据 map 的**对象身份**。
 *
 * <p>为什么需要它：{@code EntityListGuard} 已经守了实体表，但背包/同步数据被“换壳”时，
 * 仅看值可能看不出问题——同值但换了对象，后续所有写入都会落到假容器上。
 * 这里每 20 tick 对每个在线玩家缓存：
 * <ul>
 *   <li>{@code Inventory.items} 的 {@code NonNullList} 引用；</li>
 *   <li>{@code SynchedEntityData.itemsById} 的 map 引用。</li>
 * </ul>
 * 身份变了就记一条（对象类 + UUID + 新旧类名）。**只读，不写回**；写回仍由既有的
 * {@code InventoryGuard}/{@code EntityListGuard} 负责，避免两个模块同时抢写。
 *
 * <p>开关：{@code identityAudit}（默认开）。
 */
public final class IdentityAudit {

    private static final AtomicLong CHECKS = new AtomicLong();
    private static final AtomicLong CHANGED = new AtomicLong();
    private static final Map<String, Object> REFS = new ConcurrentHashMap<String, Object>();
    private static final Map<String, Long> LAST = new ConcurrentHashMap<String, Long>();
    private static long tickCounter;

    private IdentityAudit() {
    }

    /** 服务端每 tick 调用（内部 20 tick 节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.identityAudit || server == null) {
                return;
            }
            if (++tickCounter % 20L != 0L) {
                return;
            }
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (p == null) {
                    continue;
                }
                UUID id = p.getUUID();
                if (id == null) {
                    continue;
                }
                try {
                    Inventory inv = p.getInventory();
                    check("inv:" + id, readField(inv, NonNullList.class, "items", "f_35974_"));
                    Object data = p.getEntityData();
                    check("sync:" + id, readField(data, Map.class, "itemsById", "f_135345_"));
                } catch (Throwable t) {
                    SilentWatch.note("IdentityAudit.player", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("IdentityAudit.tick", t);
        }
    }

    private static void check(String key, Object current) {
        if (current == null) {
            return;
        }
        CHECKS.incrementAndGet();
        Object prev = REFS.putIfAbsent(key, current);
        if (prev == null) {
            return;
        }
        if (prev == current) {
            return;
        }
        REFS.put(key, current);
        CHANGED.incrementAndGet();
        long now = TrustedClock.monoMillis();
        Long last = LAST.get(key);
        if (last == null || now - last.longValue() > 30_000L) {
            LAST.put(key, Long.valueOf(now));
            String msg = "[CR88d 身份] " + key + " 容器被换对象："
                    + prev.getClass().getName() + " → " + current.getClass().getName();
            GuardEvents.reportThrottled("identity:" + key, msg);
            ActionLedger.record("identity", msg);
        }
    }

    /** 按 Mojmap / SRG 两个字段名读；拿不到返回 null（只读，不初始化）。 */
    private static Object readField(Object target, Class<?> expected, String... names) {
        if (target == null) {
            return null;
        }
        if (names != null) {
            for (String n : names) {
                try {
                    Field f = target.getClass().getDeclaredField(n);
                    f.setAccessible(true);
                    return f.get(target);
                } catch (NoSuchFieldException ignored) {
                    // 试下一个名字
                } catch (Throwable t) {
                    SilentWatch.note("IdentityAudit.readField", t);
                    return null;
                }
            }
        }
        // 【CR88f · M-6】映射名变了也不要静默失效：按期望类型兜底找第一个可读字段。
        try {
            for (Field f : target.getClass().getDeclaredFields()) {
                if (expected != null && !expected.isAssignableFrom(f.getType())) {
                    continue;
                }
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                f.setAccessible(true);
                return f.get(target);
            }
        } catch (Throwable t) {
            SilentWatch.note("IdentityAudit.readFieldFallback", t);
        }
        return null;
    }

    /** 自证行片段。 */
    public static String line() {
        return "身份=查" + CHECKS.get() + "/换" + CHANGED.get() + "/在案" + REFS.size();
    }

    /** 清空统计（测试隔离用）。 */
    public static void reset() {
        CHECKS.set(0L);
        CHANGED.set(0L);
        REFS.clear();
        LAST.clear();
        tickCounter = 0L;
    }
}
