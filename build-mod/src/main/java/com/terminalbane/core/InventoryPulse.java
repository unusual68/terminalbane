package com.terminalbane.core;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.player.Player;

/**
 * 【D7 · 2026-10-20】**背包变更脉冲**：给“全背包扫描”类守护提供一个廉价的事件失效信号。
 *
 * <p>要治的病：{@code BaneGuard.holding}（每帧被 HolderWard 的读取钩子调用）、
 * {@code SwordNbtGuard}（500ms 全背包）、{@code SwordIdentity}（1s 全背包）都在**周期性扫 41 格**，
 * 而绝大多数时候背包根本没变。文档里的帧热点采样已实证 {@code BaneGuard.holding} 占 5.8%/6.6%。
 *
 * <p>做法：由 {@link InventoryPulseEvents} 在拾取/丢弃/合成/烧炼/换装备/开关容器/换维度/重生时
 * 给该玩家 +1 版本号。扫描方缓存“上次结果 + 版本号”：版本没变就直接复用，不再扫背包。
 * 这是**失效通知**，不是“唯一真相源”——直接字段写（对手手法）不会触发事件，
 * 所以各扫描方仍保留一个兜底 TTL/周期（见各自的注释）。
 *
 * <p>只读 + 计数，不改任何游戏状态；失败方向保守（拿不到版本返回 0，调用方会当“变了”去重扫）。
 */
public final class InventoryPulse {

    /** UUID → [版本号, 最近变化时刻]。 */
    private static final Map<UUID, long[]> STATE = new ConcurrentHashMap<>();
    public static final AtomicLong TOUCHES = new AtomicLong();

    private InventoryPulse() {
    }

    public static void touch(Player p) {
        try {
            if (p != null) {
                touch(p.getUUID());
            }
        } catch (Throwable ignored) {
            /* 允许：打点失败只会让调用方多扫一次 */
        }
    }

    public static void touch(UUID id) {
        try {
            if (id == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            long[] s = STATE.computeIfAbsent(id, k -> new long[]{0L, now});
            s[0]++;
            s[1] = now;
            TOUCHES.incrementAndGet();
            if (STATE.size() > 64) {
                STATE.entrySet().removeIf(e -> now - e.getValue()[1] > 600_000L);
            }
        } catch (Throwable ignored) {
            /* 允许：打点失败只会让调用方多扫一次 */
        }
    }

    /** 当前版本号（拿不到返回 0：调用方会当成“变了”去重扫）。 */
    public static long version(Player p) {
        try {
            long[] s = p == null ? null : STATE.get(p.getUUID());
            return s == null ? 0L : s[0];
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static void forget(UUID id) {
        try {
            if (id != null) {
                STATE.remove(id);
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    public static void clearAll() {
        try {
            STATE.clear();
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响主流程 */
        }
    }

    public static String line() {
        try {
            return "背包脉冲=" + TOUCHES.get() + " 次（在案 " + STATE.size() + " 人）";
        } catch (Throwable t) {
            return "背包脉冲=?";
        }
    }
}
