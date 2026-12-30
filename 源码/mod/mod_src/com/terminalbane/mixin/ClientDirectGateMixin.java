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
            // P0：第三方/旧客户端可能构造空 metadata 列表；原版客户端会在 iterator 处 NPE，
            // 进而表现为复活后卡住、实体查询/渲染链失联。空列表没有状态可应用，直接丢弃。
            // P0：空 metadata 列表会让原版客户端在 iterator 处 NPE；直接丢弃无状态包。
            if (packet == null || packet.packedItems() == null || packet.packedItems().isEmpty()) {
                // 【20261223-4】原来只 return = 放行原方法：packedItems()==null 时原版 handler 照旧 for-each NPE。
                //   空/空表没有状态可应用，直接取消。
                ci.cancel();
                return;
            }
            if (com.terminalbane.client.ClientDirectGate.guardSetEntityData(packet.id())) {
                ci.cancel();
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#1", ignored);}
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
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#2", ignored);}
    }

    // ================= 【修626-X E2】四条"绕过实体层"的客户端入站包 =================

    /** 【接手轮 · 复核 P2-4】包的 id 字段句柄缓存（官方名 / SRG 名都试）。 */
    private static java.lang.reflect.Field IDS_FIELD;

    /** 【20261225】是否带改血锁提示（HealthHints.locked）。 */
    private static boolean healthLocked(net.minecraft.world.entity.Entity e) {
        try {
            com.terminalbane.core.HealthHints.Entry h = com.terminalbane.core.HealthHints.get(e);
            return h != null && h.locked;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【20261225】本机集成服里这个客户端实体是否仍然存在且未 removed（同 id、同 UUID）。 */
    private static boolean stillAliveOnIntegratedServer(net.minecraft.client.Minecraft mc,
                                                        net.minecraft.world.entity.Entity clientEntity) {
        try {
            if (mc == null || clientEntity == null || mc.level == null) {
                return false;
            }
            net.minecraft.server.MinecraftServer srv = mc.getSingleplayerServer();
            if (srv == null) {
                return false;   // 独立服务器无法核实 ⇒ 不拦
            }
            net.minecraft.server.level.ServerLevel sl = srv.getLevel(mc.level.dimension());
            if (sl == null) {
                return false;
            }
            net.minecraft.world.entity.Entity serverEntity = sl.getEntity(clientEntity.getId());
            return serverEntity != null
                    && !serverEntity.isRemoved()
                    && serverEntity.getUUID().equals(clientEntity.getUUID());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【接手轮】把包的 id 列表**就地**换成 {@code keep}（字段是 final ⇒ 走 Unsafe 兜底）。 @return 是否成功 */
    private static boolean filterIds(
            net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket packet,
            it.unimi.dsi.fastutil.ints.IntList keep) {
        try {
            java.lang.reflect.Field f = IDS_FIELD;
            if (f == null) {
                Throwable lastMiss = null;
                for (String n : new String[]{"entityIds", "f_182717_"}) {
                    try {
                        f = net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket.class
                                .getDeclaredField(n);
                        f.setAccessible(true);
                        lastMiss = null;
                        break;
                    } catch (Throwable t) {
                        // 【20261225】官方名 entityIds 在 SRG 运行期必失败、随后 f_182717_ 成功；
                        //   这是正常候选回退，不再记 SilentWatch（旧实现每次都刷一条静默异常噪声）。
                        lastMiss = t;
                    }
                }
                if (f == null && lastMiss != null) {
                    com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#3", lastMiss);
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
            // 【20261225】假移除包拦截：改血/锁血目标在服务端仍然活着（本机集成服可核实）却被
            //   客户端移除包摘掉 ⇒ 视为第三方伪造移除，从包里剔掉该 id；真被服务端移除的目标
            //   在服务端 getEntity 已查不到，允许正常消失（不会留幽灵）。
            int lockedCount = 0;
            for (int id : ids) {
                net.minecraft.world.entity.Entity e = mc.level.getEntity(id);
                if (e != null && com.terminalbane.core.NetGates.ours(e)) {
                    oursCount++;
                } else if (e != null && healthLocked(e) && stillAliveOnIntegratedServer(mc, e)) {
                    lockedCount++;
                } else {
                    keep.add(id);
                }
            }
            if (oursCount == 0 && lockedCount == 0) {
                return;   // 与我方/改血锁无关 ⇒ 原样放行
            }
            com.terminalbane.core.NetGates.REMOVE_BLOCKED.incrementAndGet();
            if (filterIds(packet, keep)) {
                com.terminalbane.core.NetGates.note("移除实体", "已从包中摘掉我方实体 " + oursCount
                        + " 个、改血锁目标 " + lockedCount + " 个（保留其它 " + keep.size() + " 个 ⇒ 放行）");
                com.terminalbane.core.GuardEvents.reportThrottled("netRemove",
                        "[修626-X E2 包闸] 「移除实体」包：拦下我方 " + oursCount + " 个、改血锁假移除 "
                                + lockedCount + " 个、放行 " + keep.size() + " 个（逐 id 过滤）");
                if (lockedCount > 0) {
                    com.terminalbane.core.GuardEvents.reportThrottled("netRemoveFakeLocked",
                            "[20261225 假移除包拦截] 改血锁目标服务端仍存活，已拒绝客户端移除 " + lockedCount + " 个");
                }
            } else {
                // 【修1218】过滤不动（反射字段缺失/签名变更）⇒ **整包放行**：
                //   整包 cancel 会把所有合法移除一起吞掉，客户端残留一堆已死实体，
                //   比"我们某一个实体被摘掉"破坏面大得多。只留一条告警便于发现过滤失效。
                com.terminalbane.core.NetGates.note("移除实体",
                        "无法逐 id 过滤（" + ids.length + " 个 id）⇒ 整包放行（本闸失效）");
                com.terminalbane.core.GuardEvents.reportThrottled("netRemove2",
                        "[修1218 包闸降级] 无法逐 id 过滤 ⇒ 整包放行（" + ids.length + " 个 id，"
                                + "我方实体可能被摘，但不再吞掉合法移除）");
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#4", ignored);}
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
            // 【2026-12-16】强杀自伤死亡包（带零宽标记）⇒ 打 forced 标：连“持剑吞真死界面”也让路
            try {
                if (packet != null && packet.getMessage() != null
                        && packet.getMessage().getString().contains(com.terminalbane.core.ServerDeathMark.FORCED_MARK)) {
                    com.terminalbane.core.ServerDeathMark.markForced();
                }
            } catch (Throwable ignored) {
                com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#forcedMark", ignored);
            }
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            // 【修1112】旧判据只用 HolderWard.readActive —— 它在护盾档（damageMode=1）且主手换过剑时
            //   为 false（readActive 的金身分支要求 damageMode==0）。2026-12-07 13:07 局：
            //   玩家手上就是 bane_sword，假死包仍被放行 ⇒ 死亡界面照出。
            //   改用 wardedNow（= readActive || deathActive，含免死宽限/魂绑）+ 服务端恢复窗口。
            // 【修1114】先判"包从哪来"：网络来源 = 服务端真死 ⇒ 打标 + 放行，绝不拒收。
            //   旧实现在真死时仍因 warded=true 拒收 ⇒ 没有界面、没有重生入口（联机时 phase=OFFLINE，
            //   DeathRescue 也不会自动重生 ⇒ 彻底卡死）。假死包是进程内伪造，栈里没有网络帧。
            boolean fromNet = com.terminalbane.core.ServerDeathMark.fromNetwork();
            // 【修1218】单机/局域网同进程没有 Netty 网络线程栈，fromNetwork() 恒 false；
            //   若仍走下面的 warded gate，服务端真死包会被当"假死"拒收 ⇒ 没死亡界面、没重生入口。
            //   同进程服务端下发的 CombatKill 一律按真死放行（宁可多给一次界面，也不能卡死）。
            boolean localIntegrated = false;
            try {
                localIntegrated = mc.hasSingleplayerServer();
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#localIntegrated", t);
            }
            if (fromNet || localIntegrated) {
                com.terminalbane.core.ServerDeathMark.mark("CombatKill 网络包");
                boolean wardedNet = com.terminalbane.core.HolderWard.wardedNow(mc.player);
                if (wardedNet) {
                    // 可疑：服务端说死了，我们这边还认为护体在场（可能是进程内往 channel 注入）
                    com.terminalbane.core.ServerDeathMark.noteSuspect();
                    com.terminalbane.core.GuardEvents.reportThrottled("netFakeKillSuspect",
                            "[修1114 死亡包] 网络来源的 PlayerCombatKill 但护体判据仍成立 ⇒ 按真死放行（待复核）");
                }
                return;
            }
            boolean gate = com.terminalbane.core.BaneConfig.hudRescue
                    || com.terminalbane.core.DefenseSeal.healthAlwaysFull();
            boolean warded = com.terminalbane.core.HolderWard.wardedNow(mc.player);
            boolean pending = com.terminalbane.core.PlayerLifecycleCoordinator
                    .protectedRecoveryPending(mc.player.getUUID());
            if (gate && (warded || pending)) {
                ci.cancel();
                com.terminalbane.core.ServerDeathMark.noteFake();
                com.terminalbane.core.NetGates.FAKE_KILL_BLOCKED.incrementAndGet();
                com.terminalbane.core.NetGates.note("假死包",
                        "护体/恢复窗口 ⇒ 拒收 PlayerCombatKill（warded=" + warded + "/pending=" + pending + "）");
                com.terminalbane.core.GuardEvents.reportThrottled("netFakeKill",
                        "[修626-X E2 包闸] 收到假死包 PlayerCombatKill ⇒ 已拒收（warded="
                                + warded + "/pending=" + pending + "）");
            } else {
                // 【修1146 · v62】真死包被放行却漏打标（单机/自开服 local 通道）：
                //   fromNetwork() 依赖 Netty 网络线程栈，单机同进程 channel 上没有该栈 ⇒ false，
                //   于是这里既不 noteFake 也不 mark。后果：ServerDeathMark.active() 恒 false，
                //   ClientHealthPin 把 realDead 判成 false ⇒ 血被钉回 20、死亡界面被强关 ⇒
                //   「血没清零就死了 / 死亡界面反复弹」。包既然放行（=服务端真死）就补打标。
                com.terminalbane.core.ServerDeathMark.mark("CombatKill 放行(含单机 local 通道)");
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#5", ignored);}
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
            // 【20261223】已抹除目标的 AddEntity 包：客户端已登记"该 UUID 是幽灵" ⇒ 整个包拒收，
            //   不让它在客户端再 new 实体/再进登记闸（否则服务端反复下发或第三方重发时会"已拒绝生成"刷屏）。
            try {
                java.util.UUID ghostId = packet.getUUID();
                if (ghostId != null && com.terminalbane.core.GhostRegistry.isRememberedGhost(ghostId)) {
                    ci.cancel();
                    com.terminalbane.core.NetGates.ADD_BLOCKED.incrementAndGet();
                    com.terminalbane.core.GuardEvents.reportThrottled("netAddGhost:" + ghostId,
                            "[20261223 E2 包闸] 已抹除目标的 AddEntity 包想重新进客户端 ⇒ 已拒收（UUID "
                                    + ghostId + "）");
                    return;
                }
            } catch (Throwable ignored) {
                com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#addGhost", ignored);
            }
            // 【修626-AB】口径对齐（遗留项①）：用 EntityType.getBaseClass() 把"包里的类型"映射回**类名**，
            //   再问类型按住名单（那份名单就是按类名记的）⇒ 现在能真拦"被按住的类型重新进客户端"。
            String baseCls = null;
            try {
                Class<?> c = packet.getType().getBaseClass();
                baseCls = c == null ? null : c.getName();
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#6", ignored);}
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
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#7", ignored);}
            String ns = null;
            try {
                net.minecraft.resources.ResourceLocation rl =
                        net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(packet.getType());
                ns = rl == null ? null : rl.getNamespace();
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#8", ignored);}
            if (ns != null && com.terminalbane.client.AgentBridge.isDrillNamespace(ns)) {
                com.terminalbane.core.NetGates.ADD_FOREIGN.incrementAndGet();
                com.terminalbane.core.NetGates.note("加实体", "点名对手的实体被塞进客户端：命名空间=" + ns);
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#9", ignored);}
    }

    /** 【2026-12-16】重生包 HEAD：标记“原版重生流程中”，允许它自己关闭死亡界面。 */
    @Inject(method = "m_7992_(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V",
            at = @At("HEAD"), remap = false)
    private void terminalbane$respawnBegin(
            net.minecraft.network.protocol.game.ClientboundRespawnPacket packet,
            CallbackInfo ci) {
        com.terminalbane.core.ServerDeathMark.beginRespawn();
    }

    /** ④ 重生包：记账 + 【修1237】重生后重置玩家对象缓存（在 TAIL，此时 mc.player 已是新真身）。 */
    @Inject(method = "m_7992_(Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;)V",
            at = @At("TAIL"), remap = false)
    private void terminalbane$respawnAudit(
            net.minecraft.network.protocol.game.ClientboundRespawnPacket packet,
            CallbackInfo ci) {
        com.terminalbane.core.AppliedMark.hit("ClientDirectGateMixin#respawnAudit");
        try {
            // 【修1114】重生完成 ⇒ 服务端真死事务结束，清掉死亡标记（恢复客户端防线）。
            com.terminalbane.core.ServerDeathMark.clear();
            com.terminalbane.core.NetGates.RESPAWN_SEEN.incrementAndGet();
            // 【修1237】清掉对象守护的旧玩家缓存：否则 sameId 判据把 mc.player 写回旧尸体 ⇒
            //   控制的是幽灵（不在 tick 表、动不了），屏幕里显示真身——"控制另一个玩家"。
            com.terminalbane.client.ClientObjectGuard.resetPlayerCache();
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:ClientDirectGateMixin#10", ignored);}
    }

}
