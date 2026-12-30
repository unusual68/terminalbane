package com.terminalbane.client;

import com.terminalbane.core.ClientGhostDrop;
import com.terminalbane.core.GuardEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;

/**
 * 【修1104】幽灵实锤反馈的客户端执行端（只能由 {@code GhostMissPacket.handle} 经反射进入）。
 *
 * <p>前置事实链（服务端已实锤）：玩家挥剑/右键 → {@code ServerboundInteractPacket(entityId)}
 * 到服务端 → {@code handleInteract} 里 {@code getTarget(level)} 按 id 查实体表 → **返回 null**
 * （javap 反编译：{@code ifnull 102} 直接 return，原版零日志零反馈）→ 服务端广播本反馈包。
 *
 * <p>本类做的事：按 id 找客户端副本，命中即 {@link ClientGhostDrop#drop} 整摘
 * （removeEntity + entityStorage 双表摘除 + 补移除态）⇒ 渲染、名牌、碰撞箱（准心选择）一起消失。
 * 从"玩家第一次打它"到"它从画面上消失"只用一个往返，不再依赖扫描名单。
 */
public final class GhostMissClient {

    /** 实锤摘除计数（自证行用）。 */
    public static final java.util.concurrent.atomic.AtomicLong DROPPED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 客户端也查无此 id 的次数（幽灵已被摘/对手只给服务端发了假 id）。 */
    public static final java.util.concurrent.atomic.AtomicLong NONE =
            new java.util.concurrent.atomic.AtomicLong();

    private GhostMissClient() {
    }

    /** 【修1104】由 GhostMissPacket 在主线程调用。 */
    public static void handle(int entityId) {
        try {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel lv = mc == null ? null : mc.level;
            if (lv == null) {
                return;
            }
            Entity e = null;
            try {
                e = lv.getEntity(entityId);
            } catch (Throwable ignored) {
                /* 允许：查表失败按"无副本"处理 */
            }
            if (e == null) {
                long n = NONE.incrementAndGet();
                if (n <= 5L || n % 20L == 0L) {
                    GuardEvents.reportThrottled("ghostMissNone",
                            "[修1104 幽灵实锤] id=" + entityId + " 客户端也无此副本（已清/假 id）｜累计 " + n);
                }
                return;
            }
            // 本地玩家永不摘（自己攻击自己的 id 不存在这种事，防御性跳过）
            if (mc.player != null && e == mc.player) {
                return;
            }
            boolean ok = false;
            try {
                ok = ClientGhostDrop.drop(lv, e);
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.count("GhostMissClient#drop", t);
            }
            long d = DROPPED.incrementAndGet();
            GuardEvents.reportThrottled("ghostMiss:" + entityId,
                    "[修1104 幽灵实锤] 交互目标 id=" + entityId + "（"
                            + safeType(e) + "）服务端查无此人 ⇒ 客户端副本整摘=" + ok
                            + "｜累计 " + d);
            try {
                com.terminalbane.core.ActionLedger.record("ghostMiss",
                        "服务端实锤幽灵 id=" + entityId + "（" + safeType(e) + "）已摘=" + ok);
            } catch (Throwable ignored) {
                /* 允许：台账失败不影响摘除 */
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.count("GhostMissClient#handle", t);
        }
    }

    /** 自证行片段（客户端通道）。 */
    public static String line() {
        return "幽灵实锤=摘" + DROPPED.get() + "/无副本" + NONE.get();
    }

    private static String safeType(Entity e) {
        try {
            return e.getType().toShortString();
        } catch (Throwable ignored) {
            return e == null ? "null" : e.getClass().getSimpleName();
        }
    }
}
