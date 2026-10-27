package com.terminalbane.core;

/**
 * 【生成物 · 勿手改】所有可"单项关闭"的注入点 id（= 每一处 {@code MixinGate.allow("…")} 的传参）。
 *
 * <p>由 {@code tools/gen-mixin-ids.py} 生成；漂移检查：{@code python3 tools/gen-mixin-ids.py --check}
 * （已接进自检；改了 mixin 却忘了重生成 ⇒ 自检红）。
 *
 * <p>为什么要有这个文件：界面「单项关闭」页必须列出**全部**可关项，手写清单迟早漏——
 * 本项目吃过"名单缺一项 ⇒ 那一项永远关不掉"的亏。从源码抽 ⇒ 谁新加一条 allow(...) 谁就自动进清单。
 */
public final class MixinIds {

    private MixinIds() {
    }

    /** 全部可单项关闭的注入点 id（77 个）。 */
    public static final String[] IDS = {
            "AnimatedTextureFreezeMixin#freeze",
            "BossHealthOverlayGateMixin#terminalbane$gateUpdate",
            "ClientDirectGateMixin#terminalbane$addEntityAudit",
            "ClientDirectGateMixin#terminalbane$fakeKillGate",
            "ClientDirectGateMixin#terminalbane$gateEntityData",
            "ClientDirectGateMixin#terminalbane$gateEquipment",
            "ClientDirectGateMixin#terminalbane$removeEntitiesGate",
            "CustomPayloadAuditMixin#terminalbane$auditPayload",
            "DeathScreenGateMixin#terminalbane$gateDeathScreen",
            "DistanceRemoveGuardMixin#terminalbane$guardMissingSet",
            "EntityAddGuardMixin#terminalbane$blockAddEntity",
            "EntityAddGuardMixin#terminalbane$blockAddFresh",
            "EntityManagerAddGuardMixin#terminalbane$blockAddWithEvent",
            "EntityRemovedGuardMixin#terminalbane$guardSetRemoved",
            "HolderWardEntityMixin#terminalbane$wardDiscard",
            "HolderWardEntityMixin#terminalbane$wardInvulnerable",
            "HolderWardEntityMixin#terminalbane$wardIsRemoved",
            "HolderWardEntityMixin#terminalbane$wardKill",
            "HolderWardEntityMixin#terminalbane$wardNoLeave",
            "HolderWardEntityMixin#terminalbane$wardNoRemove",
            "HolderWardEntityMixin#terminalbane$wardRemove",
            "InCaseRenderMuteMixin#terminalbane$muteInCaseRender",
            "InventoryDropAllGateMixin#terminalbane$dropAllGate",
            "InventoryGuardMixin#terminalbane$guardClear",
            "KickGuardMixin#terminalbane$guardKick",
            "LivingEntityHealthGateMixin#terminalbane$blockHeal",
            "LivingEntityHealthGateMixin#terminalbane$blockSetHealth",
            "LivingEntityHealthPinMixin#terminalbane$healthPinBeforeBaseTick",
            "LivingEntityHealthPinMixin#terminalbane$healthPinBeforeTick",
            "LivingEntityHealthTakeoverMixin#terminalbane$takeoverGetHealth",
            "LivingEntityHealthTakeoverMixin#terminalbane$takeoverHeal",
            "LivingEntityHealthTakeoverMixin#terminalbane$takeoverIsAlive",
            "LivingEntityHealthTakeoverMixin#terminalbane$takeoverIsDeadOrDying",
            "LivingEntityHealthTakeoverMixin#terminalbane$takeoverSetHealth",
            "LivingEntityTickGateMixin#terminalbane$freezeLivingTick",
            "LivingSemanticsMixin#terminalbane$semanticAlive",
            "LivingSemanticsMixin#terminalbane$semanticDeadOrDying",
            "LivingSemanticsMixin#terminalbane$semanticHealth",
            "LivingWardMixin#terminalbane$wardDie",
            "LivingWardMixin#terminalbane$wardHurt",
            "LivingWardMixin#terminalbane$wardNoLoot",
            "LivingWardMixin#terminalbane$wardRemove",
            "LivingWardMixin#terminalbane$wardSetHealth",
            "LivingWardMixin#terminalbane$wardTickDeath",
            "MobWardMixin#terminalbane$wardSetNoAi",
            "MobWardMixin#terminalbane$wardSetTarget",
            "NbtLoadSentinelMixin#terminalbane$dropRevivedFromNbt",
            "PacketGuardMixin#terminalbane$guardMovePacket",
            "ParticleGuardMixin#terminalbane$guardParticle",
            "PlayerDropGateMixin#terminalbane$dropGate",
            "SectionRemoveGuardPersistentMixin#terminalbane$guardRemove",
            "SectionRemoveGuardTransientMixin#terminalbane$guardRemove",
            "ServerBossEventGateMixin#terminalbane$gateAddPlayer",
            "ServerCallbacksRemoveGuardMixin#terminalbane$onDestroyed",
            "ServerCallbacksRemoveGuardMixin#terminalbane$onTickingEnd",
            "ServerCallbacksRemoveGuardMixin#terminalbane$onTrackingEnd",
            "ServerLevelFreezeMixin#terminalbane$freezeWeather",
            "ServerPacketGateMixin#terminalbane$gateAction",
            "ServerPacketGateMixin#terminalbane$gateBook",
            "ServerPacketGateMixin#terminalbane$gateCarried",
            "ServerPacketGateMixin#terminalbane$gateCommand",
            "ServerPacketGateMixin#terminalbane$gateContainer",
            "ServerPacketGateMixin#terminalbane$gateCreative",
            "ServerPacketGateMixin#terminalbane$gateInteract",
            "ServerPacketGateMixin#terminalbane$gateMove",
            "ServerPacketGateMixin#terminalbane$gatePayload",
            "ServerPacketGateMixin#terminalbane$gatePick",
            "ServerPacketGateMixin#terminalbane$gateUseItem",
            "ServerPacketGateMixin#terminalbane$gateUseItemOn",
            "SetPosTraceMixin#tb$absMoveTo3",
            "SetPosTraceMixin#tb$absMoveTo5",
            "SetPosTraceMixin#tb$moveTo",
            "SetPosTraceMixin#tb$setPos",
            "SetPosTraceMixin#tb$setPosRaw",
            "TargetArmorBreakMixin#terminalbane$armorBreakInvuln",
            "TeleportGuardMixin#terminalbane$guardTeleport",
            "VoidPlatformMixin#terminalbane$safeVoidPlatform",
    };
}
