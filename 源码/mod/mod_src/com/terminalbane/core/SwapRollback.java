package com.terminalbane.core;

import java.lang.ref.WeakReference;
import java.util.Map;
import net.minecraft.world.entity.Entity;

/**
 * 【修936】**换类回滚保险**：孪生替换/降级换类成功后，如果目标 {@value #GRACE_MS}ms 内
 * **还没被移除**，就自动把 klass 换回原类。
 *
 * <p>为什么必须有：换类是一种"借用对象内存"的手法，一旦目标没被清掉，那个实例就带着
 * 错误的类继续存在于世界里 —— 其它模组对它做强转（`(SomeEntity) e`）就会 `ClassCastException`，
 * 严重时污染存档（下次读档按原类型重建，但**本局**已经错乱）。
 *
 * <p>纪律：只记弱引用、上限 {@value #MAX} 条、每 20 tick 由 EntityPurge 驱动。
 */
public final class SwapRollback {

    private static final long GRACE_MS = 5_000L;
    private static final int MAX = 64;

    private static final class Rec {
        final WeakReference<Entity> ref;
        final Class<?> original;
        final long dueMs;
        final String tag;

        Rec(Entity e, Class<?> original, long dueMs, String tag) {
            this.ref = new WeakReference<Entity>(e);
            this.original = original;
            this.dueMs = dueMs;
            this.tag = tag;
        }
    }

    private static final Map<Integer, Rec> PENDING =
            new java.util.concurrent.ConcurrentHashMap<Integer, Rec>();
    private static final java.util.concurrent.atomic.AtomicLong ROLLED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private SwapRollback() {
    }

    /** 登记"如果 5 秒内没死就换回来"。 */
    public static void register(Entity target, Class<?> original, String tag) {
        try {
            if (target == null || original == null) {
                return;
            }
            if (PENDING.size() >= MAX) {
                PENDING.clear();
            }
            PENDING.put(Integer.valueOf(System.identityHashCode(target)),
                    new Rec(target, original, TrustedClock.monoMillis() + GRACE_MS, tag));
        } catch (Throwable t) {
            SilentWatch.note("SwapRollback.register", t);
        }
    }

    /** 由 EntityPurge 每 20 tick 驱动。 */
    public static void tick() {
        try {
            if (PENDING.isEmpty()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            for (Map.Entry<Integer, Rec> en : PENDING.entrySet()) {
                Rec r = en.getValue();
                Entity e = r.ref.get();
                if (e == null) {
                    PENDING.remove(en.getKey());
                    continue;
                }
                boolean gone = e.isRemoved() || !BaneCore.stillInLevel(e);
                if (gone) {
                    PENDING.remove(en.getKey());
                    continue;
                }
                if (now < r.dueMs) {
                    continue;
                }
                // 超时还活着 ⇒ 换回原类
                boolean fixed = false;
                try {
                    fixed = KlassPtr.swapRestore(e, r.original) && e.getClass() == r.original;
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                PENDING.remove(en.getKey());
                if (fixed) {
                    ROLLED.incrementAndGet();
                    // 【修926b】换回原类后补一次"摘 + 广播"：这类目标多半是半幽灵（换类期间被当自家类拒打），
                    //   光换回来不会让它消失 ⇒ 客户端模型/判定箱继续挂着（2026-11-28 篡改型生物实机）。
                    try {
                        if (e.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                            com.terminalbane.core.StoragePurger.purge(sl, e);
                            com.terminalbane.core.RemovalPacket.broadcast(sl, e);
                        }
                        com.terminalbane.core.GhostRegistry.rememberGhost(e);
                    } catch (Throwable ignored) {
                        /* 允许：补摘失败不影响回滚结论 */
                    }
                }
                last = r.tag + "：" + e.getName().getString()
                        + " 未被移除 ⇒ " + (fixed ? "已换回原类" : "换回失败");
                GuardEvents.reportThrottled("swapRollback:" + e.getUUID(),
                        "[修936 换类回滚] " + last);
                try {
                    ActionLedger.cause("修936 换类回滚", r.tag, last);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwapRollback.tick", t);
        }
    }

    public static String line() {
        return "换类回滚=在册" + PENDING.size() + "/已回滚" + ROLLED.get() + "（末次 " + last + "）";
    }
}
