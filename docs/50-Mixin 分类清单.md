# Mixin 分类清单（自动生成）

> 共 **61** 个 mixin：已分类 **61**，未分类（视为 core，一律保留）**0**。生成器 `tools/gen-mixin-doc.py`。

## 类别含义与开关（**重启生效**）

| 类别 | 开关 | 关掉会怎样 |
|---|---|---|
| attack（攻） | `mixinAttack` | 打不动对手：守卫/夺血/类型封禁/包闸/移除闸不再注入 |
| defense（防） | `mixinDefense` | 你更容易被打死：金身/写血守卫/背包/命令/位置/防踢不再注入 |
| observe（观测） | `mixinObserve` | 台账变少；行为不变 |
| core（未分类） | 无（只有 `safeMode` 能整体跳过） | —— |

## 清单

| mixin | 类别 |
|---|---|
| `BossHealthOverlayGateMixin` | attack |
| `ChunkLoadFreezeMixin` | attack |
| `ClassInstanceMultiMapAddGuardMixin` | attack |
| `CustomPayloadAuditMixin` | attack |
| `EntityAddGuardMixin` | attack |
| `EntityLookupGuardMixin` | attack |
| `EntityManagerAddGuardMixin` | attack |
| `EntitySectionAddGuardMixin` | attack |
| `EntityTickGateMixin` | attack |
| `EntityTickListAddGuardMixin` | attack |
| `InCaseRenderMuteMixin` | attack |
| `LevelFreezeMixin` | attack |
| `LivingEntityHealthPinMixin` | attack |
| `LivingEntityHealthTakeoverMixin` | attack |
| `LivingEntityTickGateMixin` | attack |
| `LivingSemanticsMixin` | attack |
| `LivingWardMixin` | attack |
| `ParticleFreezeMixin` | attack |
| `ServerBossEventGateMixin` | attack |
| `ServerLevelFreezeMixin` | attack |
| `ServerPacketGateMixin` | attack |
| `SpawnFreezeMixin` | attack |
| `TargetArmorBreakMixin` | attack |
| `TickFreezeMixin` | attack |
| `TransientEntityAddGuardMixin` | attack |
| `AnimatedTextureFreezeMixin` | core（自身机制/护栏） |
| `EntityTickListNullGuardMixin` | core（自身机制/护栏） |
| `LightningBoltColorMixin` | core（自身机制/护栏） |
| `SwordSweepMixin` | core（自身机制/护栏） |
| `ClientDirectGateMixin` | defense |
| `DeathScreenGateMixin` | defense |
| `DistanceRemoveGuardMixin` | defense |
| `EntityRemovedGuardMixin` | defense |
| `HolderWardEntityMixin` | defense |
| `InventoryDropAllGateMixin` | defense |
| `InventoryGuardMixin` | defense |
| `KickGuardMixin` | defense |
| `LivingEntityHealthGateMixin` | defense |
| `MobWardMixin` | defense |
| `NbtLoadSentinelMixin` | defense |
| `PacketGuardMixin` | defense |
| `ParticleGuardMixin` | defense |
| `PlayerDropGateMixin` | defense |
| `SectionRemoveGuardPersistentMixin` | defense |
| `SectionRemoveGuardTransientMixin` | defense |
| `ServerCallbacksRemoveGuardMixin` | defense |
| `SetPosTraceMixin` | defense |
| `SynchedEntityDataGuardMixin` | defense |
| `TeleportGuardMixin` | defense |
| `VoidPlatformMixin` | defense |
| `ArchiveWriterTraceMixin` | observe |
| `ArchiveWriterTracePdsMixin` | observe |
| `AttributeTraceMixin` | observe |
| `ClientOutboundGateMixin` | observe |
| `CommandTraceMixin` | observe |
| `ConnectionSendTraceMixin` | observe |
| `DamageTraceMixin` | observe |
| `EffectTraceMixin` | observe |
| `ItemInHandProbeMixin` | observe |
| `MouseInputTraceMixin` | observe |
| `PosTraceMixin` | observe |

## 未分类的（建议逐步归类）

