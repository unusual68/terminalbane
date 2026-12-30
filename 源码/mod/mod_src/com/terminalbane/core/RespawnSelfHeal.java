package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;

/**
 * 【修1214】重生自愈：把"同 UUID 的残留玩家实例"清干净，保证重生后还能动。
 *
 * <h2>为什么需要</h2>
 * <p>2026-12-10 03:29 局实证（监守者击杀 → 点重生 → 人卡死）：
 * <pre>
 * 03:29:37  修899 直杀探测：3itfrc 被直接置移除态（reason=KILLED）
 * 03:29:37  修683 服务端选择器回填：原实例不在实体段容器里 ⇒ 已把同一实例放回
 * 03:29:39  Force-added player with duplicate UUID 9f6da109-…
 * 03:29:39  生命周期：RESPAWN_COMMITTED epoch=5
 * 03:29:44  修906 换类闸：旧=993173373@ServerPlayer 新=1298354724@ServerPlayer
 * 03:29:44  修1110 卡死现场：存活=true 已移除=true 玩家tick+=0 move调用+=0
 * </pre>
 * <p>链路：死亡瞬间玩家实例已被置 removed，紧接着"选择器回填"又把它塞回实体段容器；
 * 原版重生随即 new 出同 UUID 的新实例 ⇒ 服务端同时存在两个同 UUID 玩家，实体追踪/区块分区
 * 被撕裂 ⇒ 客户端重建 LocalPlayer 后拿不到正确归属，停在 removed 态、不 tick、输入全丢。
 *
 * <h2>这条修复做什么</h2>
 * <ol>
 *   <li>重生提交后，扫玩家名单与当前维度实体表，把**同 UUID 但不是本实例**的对象摘掉；</li>
 *   <li>确保本实例不在 removed 态；</li>
 *   <li>全程只清"重复者"，不 new、不换 UUID、不动新玩家的血量/背包/位置。</li>
 * </ol>
 *
 * <p>与 {@code FakeHolderAnchor.ensureStoredForRealPlayer} 的"尸体不回填"互补：
 * 那条从**源头**不让 repeat 发生，这条负责**事后**把已经发生的 repeat 收干净。
 */
public final class RespawnSelfHeal {

    private RespawnSelfHeal() {
    }

    /** 重生提交后调用（服务端主线程）。返回清理掉的重复实例数。 */
    public static int heal(ServerPlayer sp) {
        if (sp == null) {
            return 0;
        }
        // 【2026-12-13】自伤会话内不要“救”回来：那会把刚打死的持有者清移除态/回插。
        if (SelfKillPass.active(sp)) {
            return 0;
        }
        MinecraftServer server = sp.getServer();
        if (server == null || server.isStopped()) {
            return 0;
        }
        UUID id = sp.getUUID();
        int cleaned = 0;
        PlayerList list = server.getPlayerList();

        // ① 名单里的重复项：只可能是旧实例（新实例就是 sp 自己）
        List<ServerPlayer> dups = null;
        try {
            for (ServerPlayer other : list.getPlayers()) {
                if (other != sp && id.equals(other.getUUID())) {
                    if (dups == null) {
                        dups = new ArrayList<ServerPlayer>();
                    }
                    dups.add(other);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("RespawnSelfHeal.scanList", t);
        }
        if (dups != null) {
            for (ServerPlayer old : dups) {
                try {
                    // 【修1218】走底层写，避免被自家移除闸 cancel 后只清名单不清实体段
                    RawEntity.setRemovalRaw(old, Entity.RemovalReason.DISCARDED);
                } catch (Throwable t) {
                    SilentWatch.note("RespawnSelfHeal.dupSetRemoved", t);
                }
                try {
                    list.remove(old);
                    cleaned++;
                } catch (Throwable t) {
                    // 旧连接已断时 remove 可能抛；实例已被置 removed 也算达成目的
                    SilentWatch.note("RespawnSelfHeal.dupRemove", t);
                }
            }
        }

        // ② 实体表里的重复项（可能已经不在名单，但还挂在 section 里）
        try {
            List<Entity> stray = null;
            for (Entity e : sp.serverLevel().getEntities().getAll()) {
                if (e != sp && e instanceof ServerPlayer && id.equals(e.getUUID())) {
                    if (stray == null) {
                        stray = new ArrayList<Entity>();
                    }
                    stray.add(e);
                }
            }
            if (stray != null) {
                for (Entity e : stray) {
                    try {
                        RawEntity.setRemovalRaw(e, Entity.RemovalReason.DISCARDED);
                        cleaned++;
                    } catch (Throwable t) {
                        SilentWatch.note("RespawnSelfHeal.straySetRemoved", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("RespawnSelfHeal.scanLevel", t);
        }

        // ③ 自己不能在 removed 态（原版重生偶尔会带着旧标记过来）
        try {
            if (sp.isRemoved()) {
                // 【修1218】setRemoved(null) 在 1.20.1 对已 removed 实例不会清零，
                //   必须走 RawEntity 的字段直写才真的救得回来
                RawEntity.clearRemoval(sp);
                GuardEvents.reportThrottled("respawnUnremove:" + id,
                        "[修1214 重生自愈] 新实例带着 removed 态 ⇒ 已清除（否则客户端不 tick、动不了）");
            }
        } catch (Throwable t) {
            SilentWatch.note("RespawnSelfHeal.unsetRemoved", t);
        }

        if (cleaned > 0) {
            GuardEvents.report("[修1214 重生自愈] 已清理同 UUID 残留实例 " + cleaned
                    + " 个（" + sp.getName().getString() + "）⇒ 避免实体追踪断裂");
        }
        return cleaned;
    }
}
