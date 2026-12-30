package com.terminalbane.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修 · 2026-10-20】**DistanceManager.removePlayer 空集合护栏**。
 *
 * <p>实机（CR56 后新局）：玩家在 y=-60 的虚空平台出生，第一次移动就刷
 * `Failed to handle packet ServerboundMovePlayerPacket`：
 * <pre>
 * NullPointerException: Cannot invoke "it.unimi.dsi.fastutil.objects.ObjectSet.remove(Object)"
 *   because "objectset" is null
 *   at net.minecraft.server.level.DistanceManager.m_140828_(DistanceManager.java:252)
 *   at net.minecraft.server.level.ChunkMap.m_140184_(ChunkMap.java:1070)
 * </pre>
 * `m_140828_` = `removePlayer(SectionPos, ServerPlayer)`：它假设 `playersPerChunk` 里一定有该 section 的集合，
 * 但玩家在登录/传送时可能先有 `lastSectionPos`（例如世界默认 y=64 的 section），而 `addPlayer` 只登记了实际位置
 * ⇒ 第一次移动 `removePlayer(旧 section)` 拿到 null ⇒ NPE。后果：**移动包全部失败、区块追踪断**，
 * 客户端就“看不见任何方块”。
 *
 * <p>本护栏只做一件事：**该 section 没有记录时直接取消 removePlayer**（本来也无物可删），
 * 让 `ChunkMap.move` 继续 `addPlayer(新 section)`，追踪自愈。不改正常路径。
 */
@Mixin(value = DistanceManager.class, remap = false)
public class DistanceRemoveGuardMixin {

    /** `playersPerChunk`（SRG f_140760_）：chunkSection long → 该 section 的玩家集合。 */
    @Shadow
    @Final
    private Long2ObjectMap<ObjectSet<ServerPlayer>> f_140760_;

    @Inject(method = "m_140828_(Lnet/minecraft/core/SectionPos;Lnet/minecraft/server/level/ServerPlayer;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardMissingSet(SectionPos pos, ServerPlayer player, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("DistanceRemoveGuardMixin#terminalbane$guardMissingSet")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("DistanceRemoveGuardMixin#terminalbane$guardMissingSet");
        try {
            if (pos == null) {
                ci.cancel();
                return;
            }
            if (f_140760_ == null) {
                try { com.terminalbane.core.ChunkTrackingHeal.heal(player); } catch (Throwable ignored) { /* 允许：自愈失败也不能让 removePlayer 变 NPE */ com.terminalbane.core.SilentWatch.note("mixin:DistanceRemoveGuardMixin#1", ignored);}
                ci.cancel(); // 连表都没了 ⇒ 原版必 NPE；取消是唯一安全解
                return;
            }
            // 【修 · 2026-10-20 修正】playersPerChunk 的键是 **ChunkPos.toLong()**，不是 SectionPos.asLong()！
            //   原来用 section 键去查 ⇒ 几乎永远 null ⇒ 把每一次 removePlayer 都取消掉（反而留下脏集合）。
            long chunkKey = pos.chunk().toLong();
            ObjectSet<ServerPlayer> set = f_140760_.get(chunkKey);
            if (set == null) {
                // 【修 · 2026-10-20】取消 NPE 只是止痛：这里补登记 + 直接下发区块（见 ChunkTrackingHeal）。
                boolean healed = false;
                try {
                    com.terminalbane.core.ChunkTrackingHeal.heal(player);
                    healed = f_140760_ != null && f_140760_.containsKey(chunkKey);
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("mixin:DistanceRemoveGuardMixin#2", t);
                }
                // 【修1218】self heal 失败必须可见：原 cancel 会继续留下脏追踪，玩家"看不见方块"
                if (!healed) {
                    com.terminalbane.core.GuardEvents.reportThrottled("distanceHealFail:" + chunkKey,
                            "[修1218 区块追踪] removePlayer 的 chunk 记录缺失且自愈失败 ⇒ 已取消本次移除（防 NPE），"
                                    + "玩家可能短时看不到方块");
                }
                ci.cancel();
                com.terminalbane.core.GuardEvents.reportThrottled(
                        "distanceRemoveNull:" + chunkKey,
                        "[修 · 2026-10-20] DistanceManager.removePlayer 的 chunk 记录缺失 ⇒ 取消（防 NPE）；chunk="
                                + pos.x() + "," + pos.z() + " sectionY=" + pos.y());
            }
        } catch (Throwable ignored) { /* 允许：读不到集合时不做判断（保持原版行为） */ com.terminalbane.core.SilentWatch.note("mixin:DistanceRemoveGuardMixin#3", ignored);}
    }
}
