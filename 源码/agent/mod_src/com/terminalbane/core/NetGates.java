package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-X · E2】**网络包闸**（客户端入站包：移除实体 / 假死 / 加入实体 / 重生）。
 *
 * <p><b>要治的病</b>：这四条包**绕过实体层**，是"客户端以为你没了"的常见成因——
 * <ul>
 *   <li>{@code ClientboundRemoveEntitiesPacket}：对手偷偷把**我方傀儡/神躯**从客户端摘掉（看起来"被移除"）；</li>
 *   <li>{@code ClientboundPlayerCombatKillPacket}：**假死亡界面**的官方触发路径；</li>
 *   <li>{@code ClientboundAddEntityPacket}：把我们刚清掉的实体**重新塞回来**（重建对抗）；</li>
 *   <li>{@code ClientboundRespawnPacket}：伪造重生/换维度来"重置"状态。</li>
 * </ul>
 *
 * <p><b>做法</b>（{@code ClientDirectGateMixin} 里对应四个 {@code @Inject}）：
 * ① 移除实体包**整包全是我方** ⇒ 拒绝执行；② 神躯在场时**拒收假死包**；
 * ③ 加入实体按点名对手**记账**（谁在往客户端塞东西）；④ 重生**记账**（不拦，属正常游戏包）。
 *
 * <p>自证 {@code line()}；台账 tag {@code netGate}。
 */
public final class NetGates {

    public static final AtomicLong REMOVE_SEEN = new AtomicLong();
    public static final AtomicLong REMOVE_BLOCKED = new AtomicLong();
    public static final AtomicLong FAKE_KILL_BLOCKED = new AtomicLong();
    public static final AtomicLong ADD_SEEN = new AtomicLong();
    public static final AtomicLong ADD_FOREIGN = new AtomicLong();
    /** 【修626-AB】被"类型按住"的实体想重新进客户端 ⇒ 拒收次数。 */
    public static final AtomicLong ADD_BLOCKED = new AtomicLong();
    public static final AtomicLong RESPAWN_SEEN = new AtomicLong();
    private static volatile String lastNote = "无";

    private NetGates() {
    }

    /** 这个实体是不是"我方要保的"（傀儡 / 神躯 / 同伴）。 */
    public static boolean ours(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            if (e instanceof com.terminalbane.entity.SwordWarden) {
                return true;
            }
            if (HolderWard.readActive(e) || HolderWard.companion(e) || WardPass.ourWarden(e)) {
                return true;
            }
            // 【修696c】真·假玩家在客户端是 RemotePlayer（原版类，ClassOrigin 认不出）——
            //   用服务端在册 UUID 识别；否则包闸会把"移除我方假玩家"的包原样放行。
            if (com.terminalbane.core.FakeHolderSpawner.isSpawned(e.getUUID())
                    || com.terminalbane.core.FakeHolderSpawner.isSpawnedVisual(e.getUUID())) {
                return true;
            }
            return ClassOrigin.isSelfClass(e.getClass());
        } catch (Throwable t) {
            return false;
        }
    }

    public static void note(String tag, String msg) {
        try {
            lastNote = msg;
            ActionLedger.record("netGate", tag + "｜" + msg);
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要。 */
    public static String line() {
        return "包闸=移除" + REMOVE_BLOCKED.get() + "/" + REMOVE_SEEN.get()
                + " 假死拦" + FAKE_KILL_BLOCKED.get() + " 加实体拦" + ADD_BLOCKED.get()
                + " 加实体" + ADD_FOREIGN.get() + "/" + ADD_SEEN.get()
                + " 重生" + RESPAWN_SEEN.get() + "（最近：" + lastNote + "）";
    }
}
