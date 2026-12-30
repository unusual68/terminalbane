package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 【修1110】客户端玩家补 tick（治「进世界就动不了」）。
 *
 * <p>实机取证（12-05 16:43 局）：进世界 3 分半，玩家坐标 {@code (8.5,-60.0,-0.5)} 一格没动；
 * 同一时间段里 {@code PosTrace} 的 {@code move()} 钩子**一次都没触发**（"位置追踪" 0 条），
 * 但渲染线程、Forge 客户端 tick、左键/右键探针全都在跑。
 * <p>结论：不是输入没进来，也不是 {@code travel} 被覆盖——是**玩家实体本 tick 压根没有被 tick**
 * （{@code ClientLevel.tickEntities()} 那一段被第三方跳过，对手 mod 的 {@code TimeDataHandler}
 * 被直接插进了 {@code net.minecraft.client.Minecraft} / {@code Level} / {@code ServerLevel}）。
 * <p>做法：每 tick 比对 {@code LocalPlayer.tickCount}——原版 {@code Entity.baseTick()} 每 tick 必 +1。
 * 若本 tick 没涨，说明玩家漏 tick 了，**当场补一次**（只补漏掉的，不重复跑）。
 * <p>安全边界：玩家已移除 / 被我方 {@link com.terminalbane.core.TimeStop} 点名冻结（那是我方主动的时停）时一律不补。
 */
public final class PlayerTickKeepaliveClient {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 上一次看到的 tickCount（Integer.MIN_VALUE = 还没建立基线）。 */
    private static int lastTickCount = Integer.MIN_VALUE;
    /** 累计补 tick 次数。 */
    private static int rescued;
    /** 因为"我方主动冻结"而跳过的次数。 */
    private static int skippedFrozen;
    /** 【修1214】把"重生后卡在 removed 态"的本地玩家救回来的次数。 */
    private static int rescuedRemoved;
    private static long lastLogAt;
    private static long lastRescueLogAt;

    private PlayerTickKeepaliveClient() {
    }

    public static int rescued() {
        return rescued;
    }

    public static void tick() {
        if (!BaneConfig.tickKeepalive) {
            return;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                lastTickCount = Integer.MIN_VALUE;
                return;
            }
            LocalPlayer p = mc.player;
            if (p == null) {
                lastTickCount = Integer.MIN_VALUE;
                return;
            }
            if (p.isRemoved()) {
                // 【修1214】★重生后的"假移除"自愈★
                //   2026-12-10 03:29 局：被击杀 → 重生后 LocalPlayer 停在 removed 态，
                //   这里原本直接 return ⇒ 补 tick 永远不执行 ⇒ 人不动、镜头不动、输入全丢。
                //   判据只用"还活着"（血>0 且没有死亡计时）：真死/死亡动画期间一律不碰。
                rescueRemoved(mc, p);
                lastTickCount = p.tickCount;
                return;
            }
            // 我方主动时停（TimeStop 点名冻结）⇒ 不补，否则等于自己打自己
            if (com.terminalbane.core.TimeStop.isFrozen(p)) {
                skippedFrozen++;
                lastTickCount = p.tickCount;
                return;
            }
            int tc = p.tickCount;
            if (lastTickCount != Integer.MIN_VALUE && tc == lastTickCount) {
                // 本 tick 玩家没有被 tick —— 补一次。
                // 【关键】补之前先把类换回 LocalPlayer：p.tick() 是虚分派，若类还是 ClientLoliPlayer，
                //   补的这一次仍然跑对手实现（等于没补）。tick 前抢回（preTick）之后对手可能又换，
                //   所以这里必须再确认一次。
                try {
                    if (p.getClass() != LocalPlayer.class) {
                        com.terminalbane.core.BaneGuard.tryUnswap(p, LocalPlayer.class);
                    }
                } catch (Throwable ignored) {
                }
                try {
                    p.tick();
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("PlayerTickKeepaliveClient.tick", t);
                }
                rescued++;
                long now = TrustedClock.monoMillis();
                if (rescued <= 3 || now - lastLogAt >= 30000L) {
                    lastLogAt = now;
                    LOG.warn("[修1110 玩家补tick] 客户端玩家本 tick **未被 tick**（tickCount 停在 {}，位置=({},{},{})，类={}）"
                                    + " ⇒ 已当场补 1 次｜累计 {}｜冻结跳过 {}",
                            tc, fmt(p.getX()), fmt(p.getY()), fmt(p.getZ()),
                            p.getClass().getName(), rescued, skippedFrozen);
                    com.terminalbane.core.GuardEvents.reportThrottled("tickkeepalive-client",
                            "【修1110】客户端玩家漏 tick ⇒ 已补（累计 " + rescued + " 次，治「动不了」）");
                }
            }
            lastTickCount = p.tickCount;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("PlayerTickKeepaliveClient.tick", t);
        }
    }

    /**
     * 【修1214】把"重生后卡在 removed 态"的本地玩家救回来。
     *
     * <p>为什么安全：只在 **血>0 且 deathTime==0**（不是真死）时动手，并且
     * 只做两件事——清掉移除标记、若实体表里没有就按同一 id 放回去；
     * 不 new、不换 UUID、不改血量/位置。
     */
    private static void rescueRemoved(Minecraft mc, LocalPlayer p) {
        try {
            // 【2026-12-13】自伤会话内不救：否则刚死就被清移除态回插，看起来“没杀死”
            if (com.terminalbane.core.SelfKillPass.active(p)) {
                return;
            }
            if (p.getHealth() <= 0.0F || p.deathTime > 0) {
                return;   // 真死/正在死：交给原版
            }
            // 【修1218】setRemoved(null) 在 1.20.1 不会清零非空 removalReason，走底层字段写
            com.terminalbane.core.RawEntity.clearRemoval(p);
            // 只清移除标记，不碰客户端实体表（ClientLevel 的 addEntity 是 private）：
            //   玩家 tick 由 Minecraft.tick 直接驱动，清掉标记后即可恢复正常；
            //   实体表缺项那一路已有「修676 回插」在处理。
            boolean present = mc.level != null && mc.level.getEntity(p.getId()) == p;
            rescuedRemoved++;
            long now = TrustedClock.monoMillis();
            if (rescuedRemoved <= 3 || now - lastRescueLogAt >= 30000L) {
                lastRescueLogAt = now;
                LOG.warn("[修1214 重生自愈] 本地玩家停在 removed 态（血={} 死亡计时={} 在表={}）"
                                + " ⇒ 已清除移除态并回插｜累计 {}",
                        p.getHealth(), p.deathTime, present, rescuedRemoved);
                com.terminalbane.core.GuardEvents.reportThrottled("respawn-selfheal-client",
                        "【修1214】重生后本地玩家卡在 removed 态 ⇒ 已自愈（累计 " + rescuedRemoved + " 次）");
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("PlayerTickKeepaliveClient.rescueRemoved", t);
        }
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }
}
