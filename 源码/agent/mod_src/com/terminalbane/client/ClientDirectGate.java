package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.TypePurge;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;

import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DH · 修579】<b>客户端「直发包闸」扩包型</b>（在 Boss 条闸之外，再守住同步类直发包）。
 *
 * <p>动机：修576 的直发包闸只守 Boss 条；对手对我们的「在案目标」还会直发
 * {@code ClientboundSetEntityDataPacket}（刷同步数据）/ {@code ClientboundSetEquipmentPacket}
 * （刷装备渲染）——这些包若被放行，客户端会继续按对手数据渲染"在案目标"。
 *
 * <p>判据（结构、不认 mod 名）：包内实体 id → 客户端实体 → 类名命中 <b>在案类型名单</b>
 * （{@link TypePurge#inCaseTypes()}，即我们正在清场的第三方类型）⇒ **取消该包** + 记账。
 * 我们的实体（com.terminalbane.*）与不在案实体永不拦；开关 {@code clientDirectGate}（默认 true）。
 *
 * <p>热路径纪律：只在收包线程做一次 map 查找 + 名单 contains；日志 2s 节流。
 * 计数进自证行：{@code 直包闸=数据N/装备M}。
 */
public final class ClientDirectGate {

    /** 拦下的同步数据包次数。 */
    public static final AtomicLong DATA = new AtomicLong();
    /** 拦下的装备包次数。 */
    public static final AtomicLong EQUIP = new AtomicLong();
    private static volatile long LAST_MS;

    private ClientDirectGate() {
    }

    /** 自证行片段。 */
    public static String line() {
        return "直包闸=数据" + DATA.get() + "/装备" + EQUIP.get();
    }

    /** 总闸（默认 true）。 */
    public static boolean on() {
        try {
            return BaneConfig.clientDirectGate;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 同步数据包闸：命中在案类型 ⇒ true（调用方取消）。 */
    public static boolean guardSetEntityData(int entityId) {
        return gate(entityId, true);
    }

    /** 装备包闸：命中在案类型 ⇒ true（调用方取消）。 */
    public static boolean guardSetEquipment(int entityId) {
        return gate(entityId, false);
    }

    private static boolean gate(int entityId, boolean data) {
        try {
            if (!on()) {
                return false;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return false;
            }
            Entity e = mc.level.getEntity(entityId);
            if (e == null) {
                return false;
            }
            String cn = e.getClass().getName();
            if (cn.startsWith("com.terminalbane")) {
                return false;
            }
            Set<String> inCase = TypePurge.inCaseTypes();
            if (inCase == null || inCase.isEmpty() || !inCase.contains(cn)) {
                return false;
            }
            if (data) {
                DATA.incrementAndGet();
            } else {
                EQUIP.incrementAndGet();
            }
            long now = TrustedClock.monoMillis();
            if (now - LAST_MS > 2000L) {
                LAST_MS = now;
                GuardEvents.reportThrottled("cdg:" + cn,
                        "[车45DH 直包闸] 已拦在案类型的同步包：" + (data ? "实体数据" : "装备")
                                + " ← " + cn + "（id=" + entityId + "，累计 数据" + DATA.get() + "/装备" + EQUIP.get() + "）");
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}