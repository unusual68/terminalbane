package com.terminalbane.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【车45DH · 修579】<b>客户端直发包闸·扩包型</b>（mixin 侧）。
 *
 * <p>在 {@code ClientPacketListener} 的两个同步包 handler 的 HEAD 过闸：
 * <ul>
 *   <li>{@code handleSetEntityData}（SRG {@code m_6455_}）——刷同步数据；</li>
 *   <li>{@code handleSetEquipment}（SRG {@code m_7277_}）——刷装备渲染。</li>
 * </ul>
 * 判据/记账在 {@link com.terminalbane.client.ClientDirectGate}：实体 id → 客户端实体 →
 * 类名命中在案类型名单 ⇒ 取消本包。不在案实体、我方实体一律放行。
 * 开关沿用 {@code clientDirectGate}；目标名变化时静默跳过（remap = false + SRG 名）。
 */
@Mixin(value = net.minecraft.client.multiplayer.ClientPacketListener.class, remap = false)
public class ClientDirectGateMixin {

    @Inject(method = "m_6455_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateEntityData(net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket packet, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ClientDirectGateMixin#terminalbane$gateEntityData")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit("ClientDirectGateMixin#terminalbane$gateEntityData");
            if (com.terminalbane.client.ClientDirectGate.guardSetEntityData(packet.id())) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_7277_", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$gateEquipment(net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket packet, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("ClientDirectGateMixin#terminalbane$gateEquipment")) {
            return;
        }
        try {
            com.terminalbane.core.AppliedMark.hit("ClientDirectGateMixin#terminalbane$gateEquipment");
            if (com.terminalbane.client.ClientDirectGate.guardSetEquipment(packet.getEntity())) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }

    // ================= 【修626-X E2】四条"绕过实体层"的客户端入站包 =================

    /** 【接手轮 · 复核 P2-4】包的 id 字段句柄缓存（官方名 / SRG 名都试）。 */
    private static java.lang.reflect.Field IDS_FIELD;

    /** 【接手轮】把包的 id 列表**就地**换成 {@code keep}（字段是 final ⇒ 走 Unsafe 兜底）。 @return 是否成功 */
    private static boolean filterIds(
            net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket packet,
            it.unimi.dsi.fastutil.ints.IntList keep) {
        try {
            java.lang.reflect.Field f = IDS_FIELD;
            if (f == null) {
                for (String n : new String[]{"entityIds", "f_182717_"}) {
                    try {
                        f = net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket.class
                                .getDeclaredField(n);
                        f.setAccessible(true);
                        break;
                    } catch (Throwable ignored) {
                        /* 允许：试下一个候选名（官方名 / SRG 名） */
                    }
                }
                IDS_FIELD = f;
            }
            if (f == null) {
                return false;
            }
            try {
                f.set(packet, keep);
                return true;
            } catch (Throwable ignored) {
                return com.terminalbane.core.UnsafeKit.setObjectField(packet, f, keep);
            }
        } catch (Throwable t) {
            return false;
        }
    }

    /** ① 移除实体包：**包里含我方实体**（傀儡/神躯/同伴）⇒ 逐个摘掉（对手想偷偷把我们从客户端摘掉）。 */
    @Inject(method = "m_182047_(Lnet/minecraft/network/protocol/game/ClientboundRemoveEntitiesPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$removeEntitiesGate(
            net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket packet,
            CallbackInfo ci) {
                if (!com.terminalbane.core.MixinGate.allow("ClientDirectGateMixin#terminalbane$removeEntitiesGate")) {
                    return;
                }
        com.terminalbane.core.AppliedMark.hit("ClientDirectGateMixin#removeEntitiesGate");
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.level == null || packet == null) {
                return;
            }
            int[] ids;
            try {
                ids = packet.getEntityIds().toIntArray();
            } catch (Throwable t) {
                return;
            }
            if (ids == null || ids.length == 0) {
                return;
            }
            com.terminalbane.core.NetGates.REMOVE_SEEN.incrementAndGet();
            // 【接手轮 · 复核 P2-4】★逐 id 过滤★（不再"整包全是我方才拒绝"）：
            //   旧写法只要对手往包里塞**一个**无关 id，整包就放行 ⇒ 我们的傀儡照样从客户端被摘掉
            //   （这就是该闸的绕过口）。现在按 id 判定：把我方的 id 从包里**摘掉**，其余**原样**
            //   交给原版处理（既不让我们消失，也不吞掉合法的移除）。
            it.unimi.dsi.fastutil.ints.IntArrayList keep = new it.unimi.dsi.fastutil.ints.IntArrayList();
            int oursCount = 0;
            for (int id : ids) {
                net.minecraft.world.entity.Entity e = mc.level.getEntity(id);
                if (e != null && com.terminalbane.core.NetGates.ours(e)) {
                    oursCount++;
                } else {
                    keep.add(id);
                }
            }
            if (oursCount == 0) {
                return;   // 与我方无关 ⇒ 原样放行
            }
            com.terminalbane.core.NetGates.REMOVE_BLOCKED.incrementAndGet();
            if (filterIds(packet, keep)) {
                com.terminalbane.core.NetGates.note("移除实体", "已从包中摘掉我方实体 " + oursCount
                        + " 个（保留其它 " + keep.size() + " 个 ⇒ 放行）");
                com.terminalbane.core.GuardEvents.reportThrottled("netRemove",
                        "[修626-X E2 包闸] 「移除我方实体」包：拦下 " + oursCount + " 个 id、放行 "
                                + keep.size() + " 个（逐 id 过滤）");
            } else {
                // 过滤不动（反射拿不到字段等）⇒ 退回"整包拦"：宁可少放行合法移除，也不让我们被摘掉
                ci.cancel();
                com.terminalbane.core.NetGates.note("移除实体",
                        "无法逐 id 过滤（" + ids.length + " 个 id）⇒ 整包拒绝执行");
                com.terminalbane.core.GuardEvents.reportThrottled("netRemove2",
                        "[修626-X E2 包闸] 无法逐 id 过滤 ⇒ 整包拒绝（" + ids.length + " 个）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** ② 假死包（PlayerCombatKill）：神躯在场 ⇒ 拒收（假死亡界面的官方触发路径）。 */
    @Inject(method = "m_142747_(Lnet/minecraft/network/protocol/game/ClientboundPlayerCombatKillPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$fakeKillGate(
            net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket packet,
            CallbackInfo ci) {
                if (!com.terminalbane.core.MixinGate.allow("ClientDirectGateMixin#terminalbane$fakeKillGate")) {
                    return;
                }
        com.terminalbane.core.AppliedMark.hit("ClientDirectGateMixin#fakeKillGate");
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            if (com.terminalbane.core.BaneConfig.hudRescue
                    && com.terminalbane.core.HolderWard.readActive(mc.player)) {
                ci.cancel();
                com.terminalbane.core.NetGates.FAKE_KILL_BLOCKED.incrementAndGet();
                com.terminalbane.core.NetGates.note("假死包", "神躯在场 ⇒ 拒收 PlayerCombatKill（假死亡界面）");
                com.terminalbane.core.GuardEvents.reportThrottled("netFakeKill",
                        "[修626-X E2 包闸] 收到假死包 PlayerCombatKill ⇒ 已拒收（神躯在场）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** ③ 加入实体包：**点名对手的实体**被塞进客户端 ⇒ 记账（谁在重建/塞东西）。 */
    @Inject(method = "m_6771_(Lnet/minecraft/network/protocol/game/ClientboundAddEntityPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$addEntityAudit(
            net.minecraft.network.protocol.game.ClientboundAddEntityPacket packet,
            CallbackInfo ci) {
                if (!com.terminalbane.core.MixinGate.allow("ClientDirectGateMixin#terminalbane$addEntityAudit")) {
                    return;
                }
        com.terminalbane.core.AppliedMark.hit("ClientDirectGateMixin#addEntityAudit");
        try {
            if (packet == null) {
                return;
            }
            com.terminalbane.core.NetGates.ADD_SEEN.incrementAndGet();
            // 【修626-AB】口径对齐（遗留项①）：用 EntityType.getBaseClass() 把"包里的类型"映射回**类名**，
            //   再问类型按住名单（那份名单就是按类名记的）⇒ 现在能真拦"被按住的类型重新进客户端"。
            String baseCls = null;
            try {
                Class<?> c = packet.getType().getBaseClass();
                baseCls = c == null ? null : c.getName();
            } catch (Throwable ignored) {
            }
            try {
                if (baseCls != null && com.terminalbane.core.TypePurge.typeBannedLoose(baseCls)) {
                    ci.cancel();
                    com.terminalbane.core.NetGates.ADD_BLOCKED.incrementAndGet();
                    com.terminalbane.core.NetGates.note("加实体",
                            "被「类型按住」的实体想重新进客户端：" + baseCls + " ⇒ 已拒收");
                    com.terminalbane.core.GuardEvents.reportThrottled("netAddBanned",
                            "[修626-AB E2 包闸] 被类型按住的实体（" + baseCls + "）想重新进客户端 ⇒ 已拒收");
                    return;
                }
            } catch (Throwable ignored) {
            }
            String ns = null;
            try {
                net.minecraft.resources.ResourceLocation rl =
                        net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(packet.getType());
                ns = rl == null ? null : rl.getNamespace();
            } catch (Throwable ignored) {
            }
            if (ns != null && com.terminalbane.client.AgentBridge.isDrillNamespace(ns)) {
                com.terminalbane.core.NetGates.ADD_FOREIGN.incrementAndGet();
                com.terminalbane.core.NetGates.note("加实体", "点名对手的实体被塞进客户端：命名空间=" + ns);
            }
        } catch (Throwable ignored) {
        }
    }

    /** ④ 重生包：只记账（正常游戏包，不拦）。 */
    @Inject(method = "m_7992_(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$respawnAudit(
            net.minecraft.network.protocol.game.ClientboundRespawnPacket packet,
            CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("ClientDirectGateMixin#respawnAudit");
        try {
            com.terminalbane.core.NetGates.RESPAWN_SEEN.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

}
