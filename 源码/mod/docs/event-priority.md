# TerminalBane 事件优先级表（生成物）

> 生成：`python3 tools/gen-event-priority.py`；共 **106** 个 `@SubscribeEvent`。
> 读法：同一事件内，优先级从高到低执行；同优先级顺序**未定义**。
> 「同组」列 >1 表示该事件下同优先级有多个监听器（⚠）：它们之间的先后**不可依赖**，
> 若业务上需要固定顺序（例如「闸门必须先于记账」），必须显式写 `priority = EventPriority.XXX`。

| 事件 | 优先级 | 同组 | 接收已取消 | 类 | 方法 | 行 |
|---|---|---|---|---|---|---|
| `AttachCapabilitiesEvent<BlockEntity>` | NORMAL |  |  | `core.CapabilityAudit.java` | `onAttachBlockEntity` | 70 |
| `AttachCapabilitiesEvent<Entity>` | NORMAL |  |  | `core.CapabilityAudit.java` | `onAttachEntity` | 55 |
| `AttachCapabilitiesEvent<ItemStack>` | NORMAL |  |  | `core.CapabilityAudit.java` | `onAttachItem` | 60 |
| `AttachCapabilitiesEvent<LevelChunk>` | NORMAL |  |  | `core.CapabilityAudit.java` | `onAttachChunk` | 65 |
| `AttackEntityEvent` | LOWEST |  | 是 | `core.EventCancelAudit.java` | `onAttackEntity` | 44 |
| `AttackEntityEvent` | NORMAL |  |  | `core.HitAnyEntityEvents.java` | `onAttackEntity` | 27 |
| `BlockEvent.BreakEvent` | LOWEST |  | 是 | `core.EventCancelAudit.java` | `onBlockBreak` | 78 |
| `CommandEvent` | LOWEST | ⚠2 | 是 | `core.CommandUnblock.java` | `onCommand` | 34 |
| `CommandEvent` | LOWEST | ⚠2 | 是 | `core.EventCancelAudit.java` | `onCommand` | 104 |
| `EntityEvent.Size` | NORMAL |  |  | `core.SpawnGuardEvents.java` | `onEntitySize` | 45 |
| `EntityItemPickupEvent` | NORMAL |  |  | `core.InventoryPulseEvents.java` | `onPickup` | 22 |
| `EntityJoinLevelEvent` | LOWEST |  | 是 | `core.EventCancelAudit.java` | `onEntityJoin` | 83 |
| `EntityJoinLevelEvent` | NORMAL | ⚠2 |  | `core.EntityPurge.java` | `onEntityJoinLevel` | 48 |
| `EntityJoinLevelEvent` | NORMAL | ⚠2 |  | `core.SpawnGuardEvents.java` | `onEntityJoin` | 67 |
| `EntityRenderersEvent.RegisterLayerDefinitions` | NORMAL |  |  | `client.BoltRenderSetup.java` | `onRegisterLayers` | 21 |
| `EntityRenderersEvent.RegisterRenderers` | NORMAL |  |  | `client.BoltRenderSetup.java` | `onRegisterRenderers` | 35 |
| `InputEvent.InteractionKeyMappingTriggered` | NORMAL |  |  | `client.AnyEntityAttackClient.java` | `onInteractionKey` | 81 |
| `InputEvent.Key` | NORMAL |  |  | `client.ClientEvents.java` | `onRawKeyInput` | 271 |
| `InputEvent.MouseButton` | NORMAL |  |  | `client.ClientEvents.java` | `onRawMouseInput` | 280 |
| `ItemTossEvent` | NORMAL |  |  | `core.InventoryPulseEvents.java` | `onToss` | 31 |
| `LevelEvent.PotentialSpawns` | NORMAL |  |  | `core.SpawnGuardEvents.java` | `onPotentialSpawns` | 26 |
| `LivingAttackEvent` | HIGHEST |  | 是 | `core.BaneGuard.java` | `onAttack` | 164 |
| `LivingAttackEvent` | LOWEST |  | 是 | `core.EventCancelAudit.java` | `onLivingAttack` | 51 |
| `LivingAttackEvent` | NORMAL | ⚠2 |  | `core.EntityPurge.java` | `onJumpGuardAttack` | 183 |
| `LivingAttackEvent` | NORMAL | ⚠2 |  | `entity.AnnihilationBeast.java` | `guardAttack` | 992 |
| `LivingDamageEvent` | LOWEST | ⚠2 | 是 | `core.EventCancelAudit.java` | `onLivingDamage` | 63 |
| `LivingDamageEvent` | LOWEST | ⚠2 | 是 | `core.SettlementTakeover.java` | `onDamageLast` | 142 |
| `LivingDamageEvent` | NORMAL |  |  | `entity.AnnihilationBeast.java` | `guardDamage` | 1015 |
| `LivingDeathEvent` | HIGHEST |  | 是 | `core.BaneGuard.java` | `onDeath` | 781 |
| `LivingDeathEvent` | LOWEST |  | 是 | `core.EventCancelAudit.java` | `onLivingDeath` | 68 |
| `LivingDeathEvent` | NORMAL | ⚠2 |  | `core.KillFeed.java` | `onDeath` | 69 |
| `LivingDeathEvent` | NORMAL | ⚠2 |  | `entity.AnnihilationBeast.java` | `guardDeath` | 1026 |
| `LivingEquipmentChangeEvent` | NORMAL |  |  | `core.InventoryPulseEvents.java` | `onEquip` | 58 |
| `LivingEvent.LivingJumpEvent` | NORMAL |  |  | `core.EntityPurge.java` | `onLivingJumpForGuard` | 161 |
| `LivingHealEvent` | LOWEST |  | 是 | `core.SettlementTakeover.java` | `onHeal` | 176 |
| `LivingHurtEvent` | HIGHEST | ⚠2 | 是 | `core.BaneGuard.java` | `onHurt` | 402 |
| `LivingHurtEvent` | HIGHEST | ⚠2 |  | `core.SettlementTakeover.java` | `onHurtCapture` | 70 |
| `LivingHurtEvent` | LOWEST | ⚠2 | 是 | `core.EventCancelAudit.java` | `onLivingHurt` | 56 |
| `LivingHurtEvent` | LOWEST | ⚠2 | 是 | `core.SettlementTakeover.java` | `onHurtLast` | 97 |
| `LivingHurtEvent` | NORMAL | ⚠4 |  | `core.CausalMirror.java` | `onHurt` | 108 |
| `LivingHurtEvent` | NORMAL | ⚠4 |  | `core.EntityPurge.java` | `onJumpGuardHurt` | 198 |
| `LivingHurtEvent` | NORMAL | ⚠4 |  | `core.HitLightningEvents.java` | `onLivingHurt` | 28 |
| `LivingHurtEvent` | NORMAL | ⚠4 |  | `entity.AnnihilationBeast.java` | `guardHurt` | 1004 |
| `PlayerContainerEvent.Close` | NORMAL |  |  | `core.InventoryPulseEvents.java` | `onContainerClose` | 78 |
| `PlayerContainerEvent.Open` | NORMAL |  |  | `core.InventoryPulseEvents.java` | `onContainerOpen` | 69 |
| `PlayerEvent.Clone` | NORMAL |  |  | `core.PlayerLifecycleEvents.java` | `onClone` | 91 |
| `PlayerEvent.ItemCraftedEvent` | NORMAL |  |  | `core.InventoryPulseEvents.java` | `onCraft` | 40 |
| `PlayerEvent.ItemSmeltedEvent` | NORMAL |  |  | `core.InventoryPulseEvents.java` | `onSmelt` | 49 |
| `PlayerEvent.PlayerChangedDimensionEvent` | NORMAL |  |  | `core.PlayerLifecycleEvents.java` | `onDimension` | 43 |
| `PlayerEvent.PlayerLoggedInEvent` | NORMAL |  |  | `core.PlayerLifecycleEvents.java` | `onLogin` | 13 |
| `PlayerEvent.PlayerLoggedOutEvent` | NORMAL |  |  | `core.PlayerLifecycleEvents.java` | `onLogout` | 30 |
| `PlayerEvent.PlayerRespawnEvent` | NORMAL |  |  | `core.PlayerLifecycleEvents.java` | `onRespawn` | 61 |
| `PlayerInteractEvent` | LOWEST |  | 是 | `core.EventCancelAudit.java` | `onPlayerInteract` | 73 |
| `RegisterClientCommandsEvent` | NORMAL |  |  | `client.ClientEvents.java` | `onRegisterClientCommands` | 682 |
| `RegisterClientReloadListenersEvent` | NORMAL |  |  | `client.ClientReloadEvents.java` | `onRegister` | 15 |
| `RegisterKeyMappingsEvent` | NORMAL |  |  | `client.ClientInit.java` | `onRegisterKeyMappings` | 51 |
| `RegisterShadersEvent` | NORMAL |  |  | `client.cosmic.BaneCosmicSetup.java` | `onRegisterShaders` | 19 |
| `RenderGuiEvent.Post` | NORMAL | ⚠6 |  | `client.DefenseHudOverlay.java` | `onHudRender` | 47 |
| `RenderGuiEvent.Post` | NORMAL | ⚠6 |  | `client.HealthBarOverlay.java` | `onGuiPost` | 29 |
| `RenderGuiEvent.Post` | NORMAL | ⚠6 |  | `client.HeldItemRescueOverlay.java` | `onHudRender` | 93 |
| `RenderGuiEvent.Post` | NORMAL | ⚠6 |  | `client.HudRescueOverlay.java` | `onHudRender` | 53 |
| `RenderGuiEvent.Post` | NORMAL | ⚠6 |  | `client.SuperForceRender.java` | `onGuiPost` | 94 |
| `RenderGuiEvent.Post` | NORMAL | ⚠6 |  | `client.SwapOverlay.java` | `onGuiPost` | 37 |
| `RenderGuiEvent.Pre` | NORMAL |  |  | `client.SuperForceRender.java` | `onGuiPre` | 42 |
| `RenderGuiOverlayEvent.Pre` | net |  |  | `client.ScreenPurgeEvents.java` | `onOverlayPre` | 106 |
| `RenderHandEvent` | HIGHEST |  |  | `client.PlayerRendererRestore.java` | `onRenderHandEarly` | 167 |
| `RenderHandEvent` | LOWEST |  |  | `client.PlayerRendererRestore.java` | `onRenderHandLate` | 177 |
| `RenderLevelStageEvent` | NORMAL | ⚠3 |  | `client.FakeHolderFallbackRender.java` | `onRenderStage` | 145 |
| `RenderLevelStageEvent` | NORMAL | ⚠3 |  | `client.PlayerRendererRestore.java` | `onLevelStage` | 213 |
| `RenderLevelStageEvent` | NORMAL | ⚠3 |  | `core.HitchLedger.java` | `onLevelStage` | 77 |
| `RenderLivingEvent.Pre` | LOWEST |  | 是 | `client.FakeHolderFallbackRender.java` | `onRenderLivingPre` | 123 |
| `RenderTooltipEvent.Pre` | NORMAL |  |  | `client.renderer.BaneTooltipRenderer.java` | `onTooltipPre` | 55 |
| `ScreenEvent.Opening` | net | ⚠2 |  | `client.ScreenPurgeEvents.java` | `onOpening` | 26 |
| `ScreenEvent.Opening` | net | ⚠2 |  | `client.ScreenPurgeEvents.java` | `onOpeningBan` | 60 |
| `ScreenEvent.Render.Post` | NORMAL |  |  | `client.renderer.BaneHoverArc.java` | `onScreenRenderPost` | 36 |
| `ScreenEvent.Render.Pre` | net |  |  | `client.ScreenPurgeEvents.java` | `onScreenRenderPre` | 82 |
| `ServerStartedEvent` | NORMAL | ⚠2 |  | `core.DatapackTagSentinel.java` | `onServerStarted` | 77 |
| `ServerStartedEvent` | NORMAL | ⚠2 |  | `core.ReadSurfaceAudit.java` | `onServerStarted` | 100 |
| `ServerStoppingEvent` | NORMAL |  |  | `core.ReadSurfaceAudit.java` | `onServerStopping` | 115 |
| `TagsUpdatedEvent` | NORMAL |  |  | `core.DatapackTagSentinel.java` | `onTagsUpdated` | 90 |
| `TickEvent.ClientTickEvent` | NORMAL | ⚠2 |  | `client.ClientEvents.java` | `onClientTick` | 289 |
| `TickEvent.ClientTickEvent` | NORMAL | ⚠2 |  | `client.ScreenPurgeEvents.java` | `onClientTick` | 125 |
| `TickEvent.PlayerTickEvent` | NORMAL | ⚠3 |  | `core.BaneGuard.java` | `onPlayerTick` | 955 |
| `TickEvent.PlayerTickEvent` | NORMAL | ⚠3 |  | `core.InventoryGuard.java` | `onPlayerTick` | 76 |
| `TickEvent.PlayerTickEvent` | NORMAL | ⚠3 |  | `core.SwingStrike.java` | `onPlayerTick` | 125 |
| `TickEvent.RenderTickEvent` | NORMAL |  |  | `client.ClientEvents.java` | `onRenderTick` | 600 |
| `TickEvent.ServerTickEvent` | NORMAL | ⚠2 |  | `core.EntityPurge.java` | `onServerTick` | 268 |
| `TickEvent.ServerTickEvent` | NORMAL | ⚠2 |  | `entity.AnnihilationBeast.java` | `onServerTick` | 1257 |
| `net.minecraftforge.client.event.ComputeFovModifierEvent` | NORMAL |  |  | `client.ClientEvents.java` | `onComputeFov` | 176 |
| `net.minecraftforge.client.event.InputEvent.InteractionKeyMappingTriggered` | net |  |  | `client.HudRescueOverlay.java` | `onClick` | 209 |
| `net.minecraftforge.client.event.RenderHandEvent` | NORMAL |  |  | `client.HudRescueOverlay.java` | `onRenderHand` | 169 |
| `net.minecraftforge.client.event.ScreenEvent.Opening` | NORMAL |  |  | `client.ClientEvents.java` | `onScreenOpening` | 196 |
| `net.minecraftforge.event.RegisterCommandsEvent` | NORMAL |  |  | `core.EntityPurge.java` | `onRegisterCommands` | 43 |
| `net.minecraftforge.event.TickEvent.ClientTickEvent` | NORMAL |  |  | `client.PlayerRendererRestore.java` | `onClientTick` | 107 |
| `net.minecraftforge.event.entity.living.LivingDamageEvent` | HIGHEST |  | 是 | `core.BaneGuard.java` | `onLivingDamage` | 494 |
| `net.minecraftforge.event.entity.living.LivingDeathEvent` | LOWEST |  | 是 | `core.SettlementTakeover.java` | `onDeathLast` | 214 |
| `net.minecraftforge.event.entity.player.PlayerContainerEvent.Close` | NORMAL |  |  | `core.InventoryGuard.java` | `onContainerClose` | 66 |
| `net.minecraftforge.event.entity.player.PlayerContainerEvent.Open` | NORMAL |  |  | `core.InventoryGuard.java` | `onContainerOpen` | 61 |
| `net.minecraftforge.event.entity.player.PlayerInteractEvent.LeftClickBlock` | NORMAL |  |  | `core.BaneGuard.java` | `onLeftClickBlock` | 1724 |
| `net.minecraftforge.event.level.BlockEvent.BreakEvent` | NORMAL | ⚠2 |  | `core.EntityPurge.java` | `onBlockBreak` | 88 |
| `net.minecraftforge.event.level.BlockEvent.BreakEvent` | NORMAL | ⚠2 |  | `core.EntityPurge.java` | `onBlockBreakDig` | 128 |
| `net.minecraftforge.event.level.LevelEvent.Unload` | NORMAL |  |  | `core.BaneGuard.java` | `onLevelUnload` | 935 |
| `net.minecraftforge.event.server.ServerStoppedEvent` | NORMAL | ⚠2 |  | `core.BaneGuard.java` | `onServerStopped` | 923 |
| `net.minecraftforge.event.server.ServerStoppedEvent` | NORMAL | ⚠2 |  | `core.PlayerLifecycleEvents.java` | `onServerStopped` | 110 |
| `net.minecraftforge.event.server.ServerStoppingEvent` | NORMAL |  |  | `entity.AnnihilationBeast.java` | `onServerStopping` | 1650 |
| `net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent` | NORMAL |  |  | `client.ClientInit.java` | `onClientSetup` | 78 |
