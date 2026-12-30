package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

/**
 * 【修724】归零兽的**无条件存活裁定**：不再区分“主人伤害窗口 / 第三方栈 / 良性卸载”。
 *
 * <h2>为什么（用户要求“扛住各个模组的攻击”）</h2>
 * 修696–723 的思路是“按调用者/按 reason 放行一部分”，这在单一对手下够用，但用户要的是
 * **各个模组**：任何模组都可能有自己的 {@code remove}/{@code setHealth}/{@code setRemoved}/
 * {@code discard}/{@code kill} 路径，且都可能把调用栈伪装成原版。只要还有一个“owner 窗口”
 * 或“良性 reason 放行”，就存在一条模组可以走的删除路。
 *
 * <p>本类把归零兽的存活判据收成一条：**只有带收尾令牌的显式退场（dismiss）才允许消失**。
 * 其余任何调用者、任何 reason、任何时刻（服务端运行中）一律 {@code true = 拦}。
 * 服停/客户端世界卸载时不拦，避免卸载流程被自己卡死（{@link #serverLive}）。
 *
 * <p>与 {@link Reentry} 的关系：我方自己的字段修复（清 removalReason、写回身份、重加表）
 * 必须在 {@link Reentry} 作用域内，否则会被这道闸自己拦住。
 */
public final class BeastWard {

    private static final String BEAST = "com.terminalbane.entity.AnnihilationBeast";

    private BeastWard() {
    }

    public static boolean isBeast(Entity e) {
        try {
            return e != null && BEAST.equals(e.getClass().getName());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 当前是否必须拦住“让这只兽消失”的动作（remove/setRemoved/discard/kill/摘表）。
     *
     * <p>服停/世界卸载返回 false：那些路径必须走完，否则单机退世界/停服会卡在实体表上。
     */
    public static boolean blocked(Entity e) {
        try {
            if (!isBeast(e)) {
                return false;
            }
            if (Reentry.inside()) {
                return false;
            }
            if (dismissed(e)) {
                return false;
            }
            Level level = e.level();
            if (level != null && level.isClientSide()) {
                // 【修725】旧客户端副本（已移除/NaN 且不在服务端活名单）允许真正清掉；
                // 活副本仍拦，防对手模组在客户端把它删掉。
                Boolean live = liveOnServer(e);
                if (Boolean.FALSE.equals(live)
                        && (RawEntity.removal(e) != null || !RawEntity.posFinite(e))) {
                    return false;
                }
                return true;
            }
            return serverLive(e);
        } catch (Throwable t) {
            // 判据异常时按“拦”处理：宁可多留一只，也不让一次异常放行整条删除路。
            return isBeast(e);
        }
    }

    /** 伤害/死亡/血量写入是否必须拦（不依赖服务端是否运行）。 */
    public static boolean blockHarm(Entity e) {
        try {
            return isBeast(e) && !Reentry.inside() && !dismissed(e);
        } catch (Throwable t) {
            return isBeast(e);
        }
    }

    /**
     * 服务端 {@code SynchedEntityData} 写入是否必须拦：挡住第三方直接写血量/隐身/静默槽。
     * 客户端放行（服务端同步包必须能落到客户端副本）；我方修复在 {@link Reentry} 内放行。
     */
    public static boolean blockSynchedWrite(Entity e, Object key, Object value) {
        try {
            if (!isBeast(e) || Reentry.inside() || dismissed(e)) {
                return false;
            }
            Level level = e.level();
            if (level != null && level.isClientSide()) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            return isBeast(e);
        }
    }

    /** 反射读服务端活名单（单机同 JVM；专用服客户端读不到 ⇒ null，按拦处理）。 */
    private static Boolean liveOnServer(Entity e) {
        try {
            Class<?> c = Class.forName("com.terminalbane.entity.AnnihilationBeast");
            java.lang.reflect.Method m = c.getMethod("isLiveEntity", Entity.class);
            Object v = m.invoke(null, e);
            return v instanceof Boolean ? (Boolean) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 服务端是否仍在正常运行（服停/关世界时允许卸载）。 */
    public static boolean serverLive(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            Level level = e.level();
            if (level != null && level.isClientSide()) {
                return true; // 客户端副本：服务端还在跑，删除路径也按“拦”处理
            }
            MinecraftServer server = e.getServer();
            return server != null && server.isRunning() && !server.isStopped();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读归零兽的收尾令牌状态（反射，避免 core 直接依赖 entity 包；离线夹具也不编 entity）。 */
    private static boolean dismissed(Entity e) {
        try {
            java.lang.reflect.Method m = e.getClass().getMethod("isDismissTrusted");
            return Boolean.TRUE.equals(m.invoke(e));
        } catch (Throwable t) {
            // 读不到时按“未收尾”处理：宁可拦，也不让伪造异常变成退场许可。
            return false;
        }
    }
}
