package com.terminalbane.core;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * 【修934】**反持有扫描**（堆扫描的守方版）。
 *
 * <p>思路与攻方 {@link HeapHunter} 相反：不是找"我们的账本"，而是找**"对手存了我们"**——
 * 对手模组常把玩家/我方实体登记进自己的静态表（复活表、伤害归属表、雷表……），
 * 之后在任何时机从它的表里取出我们做直杀/传送/改血。
 *
 * <p>做法：遍历 {@code ModuleIndex} 里已索引的**外部 jar**，取它们的静态
 * `Map/Set/Collection`，一旦发现里面装着我们（护体玩家 / 我方实体）⇒ **把条目摘掉** + 报警。
 * 这既是"检测"，也是"清理"：对手拿不到我们，后续它那些"从表里取人再动手"的路径直接失效。
 *
 * <p>限流：每 10 秒一轮、每轮 ≤40 个类、无护体玩家时直接返回。
 */
public final class HeapAudit {

    private static final int MAX_CLASSES = 40;
    private static final java.util.concurrent.atomic.AtomicLong REMOVED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SEEN =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private HeapAudit() {
    }

    /** 由 EntityPurge 每 10 秒调一次。 */
    public static void sweep(net.minecraft.server.MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            java.util.List<Entity> ours = new java.util.ArrayList<Entity>();
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                if (DeathGuard.isProtectedPlayer(sp)) {
                    ours.add(sp);
                }
            }
            if (ours.isEmpty()) {
                return;
            }
            int scanned = 0;
            String ownJar = com.terminalbane.core.ledger.ModuleIndex.jarOf(
                    com.terminalbane.TerminalBaneMod.class);
            for (String jar : com.terminalbane.core.ledger.ModuleIndex.jars()) {
                // 【修935】绝不扫自己的 jar（否则会把我方玩家从**我们自己的**登记表里摘掉）
                if (ownJar != null && jar.equals(ownJar)) {
                    continue;
                }
                com.terminalbane.core.ledger.ModuleIndex.JarModel jm =
                        com.terminalbane.core.ledger.ModuleIndex.modelOf(jar);
                if (jm == null) {
                    continue;
                }
                for (com.terminalbane.core.ledger.ModuleIndex.ClassModel cm : jm.classes) {
                    if (scanned >= MAX_CLASSES) {
                        return;
                    }
                    if (cm.ref == null || cm.hooks.isEmpty()) {
                        continue;
                    }
                    if (cm.name != null && cm.name.startsWith("com.terminalbane.")) {
                        continue;   // 自己的类永不动
                    }
                    scanned++;
                    for (com.terminalbane.core.ledger.ModuleIndex.Hook h : cm.hooks) {
                        if (h.kind != 0 && h.kind != 1) {
                            continue;
                        }
                        Object container = h.kind == 0
                                ? com.terminalbane.core.ledger.Reflect.staticField(cm.ref, h.member)
                                : com.terminalbane.core.ledger.Reflect.callStatic(cm.ref, h.member, null);
                        if (container == null) {
                            continue;
                        }
                        for (Entity e : ours) {
                            if (purge(container, e)) {
                                REMOVED.incrementAndGet();
                                last = cm.name + "#" + h.member + " ⇒ 摘掉 " + e.getName().getString();
                                GuardEvents.reportThrottled("heapAudit:" + cm.name + h.member,
                                        "[修934 反持有] 外部登记表里发现我方对象，已摘除｜" + last);
                                try {
                                    ActionLedger.cause("修934 反持有", h.member, last);
                                } catch (Throwable ignored) {
                                    /* 允许 */
                                }
                            }
                        }
                    }
                }
            }
            SEEN.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.note("HeapAudit.sweep", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean purge(Object container, Entity e) {
        try {
            if (container instanceof Map<?, ?> raw) {
                Map<Object, Object> m = (Map<Object, Object>) raw;
                boolean any = false;
                for (Object k : new Object[]{e, e.getUUID(), Integer.valueOf(e.getId()),
                        String.valueOf(e.getId())}) {
                    try {
                        if (m.remove(k) != null) {
                            any = true;
                        }
                    } catch (Throwable ignored) {
                        /* 换下一种键 */
                    }
                }
                // 值里也查一遍（表可能是 id → 实体）
                try {
                    java.util.Iterator<?> it = m.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<?, ?> en = (Map.Entry<?, ?>) it.next();
                        if (en.getValue() == e) {
                            it.remove();
                            any = true;
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                return any;
            }
            if (container instanceof Set<?> rawSet) {
                Set<Object> s = (Set<Object>) rawSet;
                boolean any = false;
                for (Object k : new Object[]{e, e.getUUID(), Integer.valueOf(e.getId()),
                        String.valueOf(e.getId())}) {
                    try {
                        if (s.remove(k)) {
                            any = true;
                        }
                    } catch (Throwable ignored) {
                        /* 换下一种键 */
                    }
                }
                return any;
            }
            if (container instanceof Collection<?> rawCol) {
                Collection<Object> col = (Collection<Object>) rawCol;
                return col.remove(e);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return false;
    }

    public static String line() {
        return "反持有=摘除" + REMOVED.get() + "/轮" + SEEN.get() + "（末次 " + last + "）";
    }
}
