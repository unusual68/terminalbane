package com.terminalbane.core;

import java.util.Map;
import net.minecraft.world.entity.Entity;

/**
 * 【修913b】**同 UUID 反复插入风暴闸**（这次崩溃的主因）。
 *
 * <p>12:47 局日志末尾刷了几百行：
 * <pre>
 * UUID of added entity already exists: ResistantEntity['星辉哈基米91'/10, … , y=-41 … y=-54]
 * </pre>
 * 同一个实体（id=10）在**同一条竖直线上被反复插入** —— ds 的守卫每 tick 把已移除/未登记的实体
 * 重新 `ensureManaged` 塞回实体管理器，而 vanilla 每次都会打这条 WARN、分配对象、写 section。
 * 持续下去就是：日志爆量 → 内存/CPU 打满 → 游戏被系统杀掉（没有 crash-report，属"被宿主杀"）。
 *
 * <p>本类给插入路径（`EntityManagerAddGuardMixin`）一个**每 UUID 计数**：
 * 1 秒内同一 UUID 被插入超过 {@value #LIMIT} 次 ⇒ 判定为风暴 ⇒ 直接进 {@link HardBan}（之后一律拒收）
 * 并拒绝本次插入。正常实体 1 秒内不会被插入 5 次，误伤面极小。
 */
public final class UuidStormGuard {

    private static final int LIMIT = 5;
    private static final long WINDOW_MS = 1000L;
    /** UUID → {窗口起点, 次数}。 */
    /** 【修924】每个 UUID 最近一次插入的位置（判"位移型 re-add"用）。 */
    private static final Map<java.util.UUID, double[]> LAST_POS =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, double[]>();
    private static final Map<java.util.UUID, long[]> COUNTS =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, long[]>();
    private static final java.util.concurrent.atomic.AtomicLong STORM =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";
    private static final int MAX_KEYS = 512;

    private UuidStormGuard() {
    }

    /** 插入路径调用：返回 true = 这是风暴，调用方应拒绝本次插入。 */
    public static boolean hitStorm(Entity e, String where) {
        try {
            if (e == null) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            java.util.UUID id = e.getUUID();
            // 【修924】位移型 re-add（传送/骑乘/换区块）不算风暴：位置动了 >2 格就重置计数
            try {
                double dx = e.getX(), dy = e.getY(), dz = e.getZ();
                double[] lastPos = LAST_POS.get(id);
                if (lastPos != null) {
                    double moved = Math.abs(lastPos[0] - dx) + Math.abs(lastPos[1] - dy) + Math.abs(lastPos[2] - dz);
                    if (moved > 2.0D) {
                        COUNTS.remove(id);
                    }
                }
                if (LAST_POS.size() > MAX_KEYS) {
                    LAST_POS.clear();   // 【修935】防无界增长
                }
                LAST_POS.put(id, new double[]{dx, dy, dz});
            } catch (Throwable ignored) {
                /* 允许 */
            }
            long[] c = COUNTS.get(id);
            if (c == null || now - c[0] > WINDOW_MS) {
                if (COUNTS.size() > MAX_KEYS) {
                    COUNTS.clear();
                }
                COUNTS.put(id, new long[]{now, 1L});
                return false;
            }
            c[1]++;
            if (c[1] <= LIMIT) {
                return false;
            }
            // 风暴：进永久封杀 + 记一次
            // 【修924】只做**本局内存封杀**（不落盘）：误判时不至于重启还封着
            HardBan.addTransient(e, "同UUID插入风暴(" + c[1] + "次/秒)@" + where);
            STORM.incrementAndGet();
            last = e.getClass().getSimpleName() + "#" + e.getId() + " " + c[1] + "次/秒";
            GuardEvents.reportThrottled("uuidStorm:" + id,
                    "[修913b 插入风暴] " + last + "｜闸=" + where
                            + " ⇒ 已永久封杀，后续插入一律拒绝（这就是日志刷屏与卡死的主因）");
            try {
                ActionLedger.cause("修913b 插入风暴", where,
                        e.getName().getString() + " " + c[1] + "次/秒");
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("UuidStormGuard.hitStorm", t);
            return false;
        }
    }

    /**
     * 【修1101】清空"本局插入风暴"的计数窗口。
     *
     * <p>为什么必须跟着「清黑名单」一起做：风暴闸的判据是"1 秒内同 UUID 插入 &gt;5 次"。
     * 用户点清黑名单时，计数窗口里往往还压着 6~26 次/秒的旧计数 ——
     * 下一次插入立刻又超阈值 ⇒ 立刻重新永久封杀 ⇒ 用户体感"清了没用/越清越多"。
     * 清窗口不改变任何封杀名单（名单由 {@link HardBan#clear()} 负责）。
     *
     * @return 清掉的计数键数量（用于回显）
     */
    public static int clearSession() {
        int n = COUNTS.size();
        try {
            COUNTS.clear();
            LAST_POS.clear();
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return n;
    }

    public static String line() {
        return "插入风暴闸=拦" + STORM.get() + "（末次 " + last + "）";
    }
}
