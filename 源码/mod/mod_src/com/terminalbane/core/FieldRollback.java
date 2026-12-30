package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 字段回溯（第31轮修11 · **通用**）。
 * <p>
 * 对玩家做「关键字段快照」并回滚：<b>经验等级 / 总经验被清零</b> → 写回快照。
 * （正常变化只更新快照，所以升级 / 打怪 / 花经验都不会被误回滚。）
 */
public final class FieldRollback {

    /** 玩家 → [经验等级, 总经验] 快照。 */
    private static final java.util.Map<java.util.UUID, int[]> SNAP = new java.util.concurrent.ConcurrentHashMap<>();
    private static long counter;

    private FieldRollback() {
    }

    /** 由服务端每 tick 驱动（内部 100 tick ≈ 5 秒节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (!BaneConfig.fieldRollback || server == null) {
                return;
            }
            busCheck(); // 【第32轮修241 f2】EVENT_BUS 字段快照（每 tick 自节流）
            // 【perf653】5s 周期从 tick 0 挪到 tick 60（≈3s），与其它 5s 任务错峰；周期仍是 100 tick。
            if (++counter % 100 != 60) {
                return;
            }
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                try {
                    int level = player.experienceLevel;
                    int exp = player.totalExperience;
                    // 【修1090】真死不给补经验：玩家正常死亡会清等级（keepInventory 关时），
                    //   旧逻辑下一轮把快照写回去 = 白刷一级/一堆经验。死亡当场丢弃快照，复活后重拍。
                    if (player.isDeadOrDying() || player.deathTime > 0) {
                        SNAP.remove(player.getUUID());
                        continue;
                    }
                    int[] snap = SNAP.get(player.getUUID());
                    if (snap == null) {
                        SNAP.put(player.getUUID(), new int[]{level, exp});
                        continue;
                    }
                    if (level == 0 && exp == 0 && snap[0] >= 3) {
                        // 被清零（且原本不是低级）→ 回滚；低等级不救，避免跟正常死亡/消费打架
                        player.experienceLevel = snap[0];
                        player.totalExperience = snap[1];
                        GuardEvents.reportThrottled("fieldexp",
                                "字段回溯：经验被清零，已回滚（Lv " + snap[0] + "）");
                    } else {
                        // 正常变化（升级 / 花经验）→ 只把快照抬到「见过的最大」
                        snap[0] = Math.max(snap[0], level);
                        snap[1] = Math.max(snap[1], exp);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ============ 【第32轮修241 f2】EVENT_BUS 字段快照（防"换假总线瘫痪我方监听"） ============
    /** 首次见到的真总线对象引用（快照）。 */
    private static volatile Object BUS_SNAP;
    /** 【perf653】EVENT_BUS 反射字段缓存：原来每 20 tick 都 getField + setAccessible。 */
    private static volatile java.lang.reflect.Field EVENT_BUS_FIELD;
    private static long busCounter;

    /**
     * 攻击面（攻防清单 #14/f2）：对手用反射/Unsafe 把 {@code MinecraftForge.EVENT_BUS} 换成假总线 ⇒
     * 我方全部 @SubscribeEvent 瘫痪（bus-probe 只能发现不能恢复）。
     * <p>处置：①字段漂移 ⇒ 日志点名 ②把真总线快照<b>重新挂回</b>我方监听器（真总线引用还在我们手里）；
     * ③尽力把字段值还原（static final 反射写 JDK17 可能拒 ⇒ best-effort，失败不崩）。
     * <p>诚实边界：这是<b>事后检测+恢复</b>（秒级窗口内我方监听确实收不到事件）——写入瞬间无钩子拦不住。
     */
    private static void busCheck() {
        try {
            if (++busCounter % 20 != 0) {
                return; // 1 秒一轮（tick 20/s）
            }
            java.lang.reflect.Field f = EVENT_BUS_FIELD;
            if (f == null) {
                // 只解析一次；解析失败下轮自然重试（字段没找到时不缓存失败结果）。
                f = net.minecraftforge.common.MinecraftForge.class.getField("EVENT_BUS");
                f.setAccessible(true);
                EVENT_BUS_FIELD = f;
            }
            Object cur = f.get(null);
            if (cur == null) {
                return;
            }
            if (BUS_SNAP == null) {
                BUS_SNAP = cur;
                return;
            }
            if (cur == BUS_SNAP) {
                return;
            }
            GuardEvents.reportThrottled("bus241",
                    "【修241 f2】EVENT_BUS 被换成假总线（class=" + cur.getClass().getName()
                            + "）⇒ 已把真总线重挂回我方监听 + 尽力还原字段");
            // ① 真总线重挂：我方监听器（BusGuard 自己的重注册通道）挂回快照总线
            try {
                ((net.minecraftforge.eventbus.api.IEventBus) BUS_SNAP).register(BusGuard.class);
            } catch (Throwable ignored) {
            }
            // ② 尽力还原字段（static final 反射写可能被 JDK 拒 ⇒ 不强求）
            try {
                f.set(null, BUS_SNAP);
            } catch (Throwable t) {
                // 【审查修复 P1-7 · 2026-12-01】原调用是 setObjectField(f, null, BUS_SNAP)：
                //   形参是 (instance, field, value)，传反了 ⇒ 每次都 return false（静默），
                //   回滚从未生效。EVENT_BUS 是 **static final**，必须走静态写入口。
                if (!UnsafeKit.setStaticFinal(f, BUS_SNAP)) {
                    ActionLedger.record("fieldRollback", "EVENT_BUS 回滚失败（静态写被拒）");
                }
            }
        } catch (Throwable ignored) {
        }
    }
}