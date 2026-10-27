# Mixin 目标与配对表（自动生成）

> 由 `tools/gen-mixin-targets.py` **从源码推导**：按"目标原版类"聚合我方 mixin。
> 用途：发现"**我们的攻击和我们的护栏打在同一个原版类上**"（表格里类别混杂的目标行）。
> 注意：护栏可能在不同类上，本表只能显示**同目标共处**，不能证明"已配对"。

共 40 个目标类；其中 **6 个目标上有多类 mixin 共存**（可能自交互）。

## 多类共存的目标（重点看这些）

| 目标类 | mixin（类别 · 注入点数） |
|---|---|
| `ClientPacketListener` | `CustomPayloadAuditMixin`（attack·1）；`ClientDirectGateMixin`（defense·6）；`PacketGuardMixin`（defense·1）；`PosTraceMixin`（observe·2） |
| `Entity` | `EntityTickGateMixin`（attack·1）；`TargetArmorBreakMixin`（attack·1）；`TeleportGuardMixin`（defense·1）；`SetPosTraceMixin`（defense·8）；`EntityRemovedGuardMixin`（defense·1）；`HolderWardEntityMixin`（defense·7） |
| `EntityTickList` | `EntityTickListAddGuardMixin`（attack·1）；`EntityTickListNullGuardMixin`（core·1） |
| `LivingEntity` | `LivingEntityTickGateMixin`（attack·1）；`LivingEntityHealthPinMixin`（attack·2）；`LivingEntityHealthTakeoverMixin`（attack·5）；`LivingWardMixin`（attack·6）；`SwordSweepMixin`（core·1）；`LivingEntityHealthGateMixin`（defense·2）；`EffectTraceMixin`（observe·2）；`DamageTraceMixin`（observe·2） |
| `ParticleEngine` | `ParticleFreezeMixin`（attack·1）；`ParticleGuardMixin`（defense·1） |
| `ServerGamePacketListenerImpl` | `ServerPacketGateMixin`（attack·12）；`KickGuardMixin`（defense·1） |

## 全部目标

| 目标类 | 类别 | mixin 数 | 注入点合计 |
|---|---|---|---|
| `?` | attack | 1 | 3 |
| `AttributeInstance` | observe | 1 | 1 |
| `BossHealthOverlay` | attack | 1 | 1 |
| `ClassInstanceMultiMap` | attack | 1 | 2 |
| `ClientPacketListener` | attack/defense/observe | 4 | 10 |
| `Commands` | observe | 1 | 1 |
| `Connection` | observe | 2 | 3 |
| `DistanceManager` | defense | 1 | 1 |
| `Entity` | attack/defense | 6 | 19 |
| `EntityLookup` | attack | 1 | 1 |
| `EntityRenderDispatcher` | attack | 1 | 1 |
| `EntitySection` | attack | 1 | 1 |
| `EntityTickList` | attack/core | 2 | 2 |
| `EntityType` | defense | 1 | 1 |
| `Inventory` | defense | 2 | 3 |
| `ItemInHandRenderer` | observe | 1 | 2 |
| `Level` | attack | 1 | 1 |
| `LevelTicks` | attack | 1 | 1 |
| `LightningBoltRenderer` | core | 1 | 7 |
| `LivingEntity` | attack/core/defense/observe | 8 | 21 |
| `Minecraft` | defense | 1 | 1 |
| `Mob` | defense | 1 | 2 |
| `MouseHandler` | observe | 1 | 1 |
| `NaturalSpawner` | attack | 1 | 1 |
| `NbtIo` | observe | 1 | 4 |
| `ParticleEngine` | attack/defense | 2 | 2 |
| `PersistentEntitySectionManager` | attack | 1 | 2 |
| `PersistentEntitySectionManager$Callback` | defense | 1 | 1 |
| `Player` | defense | 1 | 1 |
| `PlayerDataStorage` | observe | 1 | 1 |
| `ServerBossEvent` | attack | 1 | 1 |
| `ServerChunkCache` | attack | 1 | 1 |
| `ServerGamePacketListenerImpl` | attack/defense | 2 | 13 |
| `ServerLevel` | attack | 2 | 5 |
| `ServerLevel$EntityCallbacks` | defense | 1 | 3 |
| `SynchedEntityData` | defense | 1 | 1 |
| `TextureManager` | core | 1 | 1 |
| `TransientEntitySectionManager` | attack | 1 | 1 |
| `TransientEntitySectionManager$Callback` | defense | 1 | 1 |
| `VoidStartPlatformFeature` | defense | 1 | 1 |
