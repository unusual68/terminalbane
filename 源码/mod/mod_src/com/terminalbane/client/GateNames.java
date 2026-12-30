package com.terminalbane.client;

import java.util.HashMap;
import java.util.Map;

/**
 * 【接手轮 · 2026-10-16】「单项关闭」页的**人话名**表。
 *
 * <p>id 本身（如 {@code HolderWardEntityMixin#terminalbane$wardNoRemove}）是给机器看的；
 * 这一层把它翻成"关掉它意味着什么"，因为这一页的用法就是**出事时的减法排查**：
 * 某条防线像是闯祸了 ⇒ 先只关它一条，看现象是否消失。
 *
 * <p>口径：
 * <ul>
 *   <li>名字 = 这条防线在干什么；</li>
 *   <li>说明 = **关掉它之后回到的原版行为**（这样用户能判断该不该关）。</li>
 * </ul>
 *
 * <p>完整性由自检保证：{@link com.terminalbane.core.MixinIds#IDS} 里每个 id 都必须在这里有名（否则自检红），
 * 反之这里也不许出现清单外的 id（防手写表与源码漂移）。
 */
public final class GateNames {

    private GateNames() {
    }

    /** id → 「名字｜关掉后会怎样」。 */
    private static final Map<String, String> M = new HashMap<String, String>();

    private static void put(String id, String text) {
        M.put(id, text);
    }

    static {
        // 【修730】消息选择器兜底（/say @e 少一只：原版 EntityType.isEnabled 过滤）
        // 【修735】属性/速度/碰撞箱写入闸（对手把 MAX_HEALTH 写 0 或把速度/包围盒写巨大）
        put("AttributeInstanceGuardMixin#guardBase",
                "属性守·MAX_HEALTH base 写入口｜关掉：第三方可把最大生命值写成 0（setHealth 全被 clamp 成 0）");
        put("EntityMotionGuardMixin#guardDeltaVec",
                "运动守·速度写入（Vec3）｜关掉：第三方可把速度写到百万级，travel() 遍历巨量碰撞把服务端拖死");
        put("EntityMotionGuardMixin#guardDeltaXyz",
                "运动守·速度写入（xyz）｜关掉：同 Vec3 入口");
        put("EntityBoxGuardMixin#guardBox",
                "运动守·包围盒写入｜关掉：第三方可把包围盒写巨大/零体积（tick 停摆或碰撞箱消失）");
        put("SelectorRescueMixin#say",
                "选择器·/say @e 补入归零兽｜关掉：消息里的 @e 展开不再兜底补入归零兽（实体表/段修复不受影响）");
        // 【20261222】读面过滤：ERASED/中和目标对第三方查询不可见（TB 自己旁路）
        put("EntityLookupGuardMixin#terminalbane$filterGetId",
                "读面过滤·按id查实体｜关掉：第三方按 id 查询能看到已抹除目标的残影");
        put("EntityLookupGuardMixin#terminalbane$filterGetUuid",
                "读面过滤·按UUID查实体｜关掉：第三方按 UUID 查询能看到已抹除目标的残影");
        put("EntityLookupGuardMixin#terminalbane$filterAll",
                "读面过滤·全表遍历｜关掉：第三方 getAll() 会枚举到已抹除目标的残影");
        put("EntityLookupGuardMixin#terminalbane$filterTypeTest",
                "读面过滤·类型遍历｜关掉：第三方类型查询会枚举到已抹除目标的残影");
        put("EntitySectionStorageFilterMixin#terminalbane$filterAabb",
                "读面过滤·AABB范围查询｜关掉：第三方范围查询会枚举到已抹除目标的残影");
        put("EntitySectionStorageFilterMixin#terminalbane$filterAabbType",
                "读面过滤·类型+AABB查询｜关掉：第三方类型范围查询会枚举到已抹除目标的残影");
        // 【修720】实体 tick 嵌套遍历保护（全知之刃 14:20 局二次遍历 EntityTickList ⇒ 崩服）
        put("EntityTickListNullGuardMixin#terminalbane$noNestedIteration",
                "实体tick·嵌套遍历保护｜关掉：实体 tick 内再次遍历实体表会直接抛异常崩服");
        // 【修1102 · 审查 P2】冻结/拒绝家族 14 项：此前只有子串匹配能关，界面列不出来
        put("FreezeDeny#LEVEL_TICK",
                "冻结族·方块实体 tick｜关掉：时序删去期间方块实体恢复 tick（箱子/熔炉会动）");
        put("FreezeDeny#LEVEL_TICKS",
                "冻结族·计划刻｜关掉：计划刻队列恢复执行（水/作物会更新）");
        put("FreezeDeny#SERVER_LEVEL",
                "冻结族·服务端世界 tick｜关掉：整个世界 tick 恢复（最危险的一项，出事最后才动它）");
        put("FreezeDeny#NATURAL_SPAWN",
                "冻结族·自然刷怪｜关掉：自然刷怪恢复（冻结期间不再拦刷怪）");
        put("FreezeDeny#CHUNK_LOAD",
                "冻结族·区块加载｜关掉：区块加载恢复（冻结期间不再拦读盘）");
        put("FreezeDeny#PARTICLE",
                "冻结族·粒子｜关掉：粒子恢复生成（纯客户端表现）");
        put("FreezeDeny#ENTITY_TICK",
                "冻结族·实体 tick｜关掉：被压制实体的 tick 恢复（它们会重新自愈/反击）");
        put("FreezeDeny#LIVING_TICK",
                "冻结族·生物 tick｜关掉：同上，生物专用入口");
        put("FreezeDeny#TABLE_LOOKUP",
                "拒绝族·实体表查询｜关掉：按 id/uuid 查询恢复返回（可能查到已判死实体）");
        put("FreezeDeny#TICKLIST_ADD",
                "拒绝族·tick 表插入｜关掉：实体可重新被塞进 tick 表（「摘了又回来」会复现）");
        put("FreezeDeny#SECTION_ADD",
                "拒绝族·空间分区插入｜关掉：实体可重新进入分区索引");
        put("FreezeDeny#MULTIMAP_ADD",
                "拒绝族·多值索引插入｜关掉：实体可重新进入多值索引");
        put("FreezeDeny#ENTITY_MANAGER_ADD",
                "拒绝族·实体管理器插入｜关掉：实体可重新被管理器接回");
        put("FreezeDeny#TRANSIENT_ADD",
                "拒绝族·瞬态表插入｜关掉：实体可重新进入瞬态实体表");
        // 假玩家写前保护：单项关闭页必须同时提供名称和关闭后的影响。
        put("FakeHolderDataItemMixin#terminalbane$preventHealthWrite",
                "假玩家·血量数据项保护｜关掉：数据项写入不再经过这道写前血量保护");
        put("FakeHolderLookupRemoveMixin#terminalbane$preventDetach",
                "假玩家·实体索引防删｜关掉：实体索引删除不再经过这道保护");
        put("FakeHolderPlayerListRemoveMixin#terminalbane$preventDetach",
                "假玩家·玩家名单防删｜关掉：玩家名单删除不再经过这道保护");
        put("FakeHolderTickRemoveMixin#terminalbane$preventDetach",
                "假玩家·更新列表防删｜关掉：更新列表删除不再经过这道保护");
        put("SynchedEntityDataGuardMixin#terminalbane$guardSet3",
                "同步数据·三参数写入保护｜关掉：三参数同步数据写入不再经过这道守卫");
        put("SynchedEntityDataReadGuardMixin#terminalbane$readGuard",
                "同步数据·读层真值｜关掉：第三方改写的 get 返回值不再被原始 DataItem 值纠正");
        put("FoodDataWriteGuardMixin#terminalbane$guardFoodLevel",
                "饥饿·写层守卫｜关掉：第三方可把护体玩家的饥饿值下调到 0");
        put("FoodDataWriteGuardMixin#terminalbane$guardSaturation",
                "饱食·写层守卫｜关掉：第三方可把护体玩家的饱和度下调到 0");
        put("ItemStackDeathItemGateMixin#terminalbane$deathItemTick",
                "死亡物品·tick拦截｜关掉：第三方覆盖层物品一类物品在背包里每 tick 调 killPlayer，不再被提前清零");
        put("WardUuidGuardMixin#terminalbane$wardUuid",
                "神躯·UUID换绑闸｜关掉：第三方可改你的 UUID（改完名单/会话/剑契全部对不上，等于「带着剑照样死」）");

        // ── 持剑神躯 · 实体层（HolderWardEntityMixin）──
        put("HolderWardEntityMixin#terminalbane$wardInvulnerable",
                "神躯·硬免疫｜关掉：对方任何伤害源都能打到你（连 /kill 也拦不住的那层没了）");
        put("HolderWardEntityMixin#terminalbane$wardNoRemove",
                "神躯·拦「被移除」标记｜关掉：第三方一句 setRemoved 就能把神躯摘掉");
        put("HolderWardEntityMixin#terminalbane$wardNoLeave",
                "神躯·拦「换追踪回调」｜关掉：对方换掉 levelCallback 就能把你从追踪里摘出去（不报错、直接消失）");
        // 【修832】客户端死亡拦截（防第三方在客户端调 die 导致 NPE 崩游戏）
        // 【修845】清屏模式第四层：连"直接画到屏幕上"的 GLSL 自绘也清掉
        // 【修851】改血深度：读取层截断（只对钉住目标）
        put("HealthReadCutMixin#terminalbane$cutGetHealth",
                "改血·读血返回0｜关掉：被钉住的目标读自己的血量会恢复真实值（部分实现会因此回血）");
        put("HealthReadCutMixin#terminalbane$cutMaxHealth",
                "改血·上限归零｜关掉：被钉住目标回血能回到满（上限恢复原值）");
        put("HealthReadCutMixin#terminalbane$hurtThenZero",
                "改血·受伤即归零｜关掉：打中后要等下一 tick 才归零，中间可能有回血窗口");
        put("HealthReadCutMixin#terminalbane$cutDeadOrDying",
                "改血·判死返回真｜关掉：被钉住的目标认为自己是活的，死亡流程可能不走");
        put("PurgeFrameMixin#terminalbane$purgeFrame",
                "清屏·拦自绘画面｜关掉：对手用 GLSL 直接画到屏幕上的假死亡界面/遮罩会重新出现（J 键清屏失效）");
        put("ClientDeathGuardMixin#terminalbane$noClientDie",
                "客户端·拦 die()｜关掉：任何 mod 在客户端命中时调 die() 都会因 level.getServer()==null 崩游戏");
        put("HolderWardEntityMixin#terminalbane$wardKill",
                "神躯·拦 kill()｜关掉：第三方直接调 kill() 就能杀死神躯");
        put("HolderWardEntityMixin#terminalbane$wardRemove",
                "神躯·拦 remove(原因)｜关掉：对方按原因调 remove 就能移除神躯");
        put("HolderWardEntityMixin#terminalbane$wardDiscard",
                "神躯·拦 discard()｜关掉：对方一句 discard() 就能丢弃神躯");
        put("HolderWardEntityMixin#terminalbane$wardIsRemoved",
                "神躯·「已被移除」读作否｜关掉：对方让 isRemoved 变真后，后续判定都会当神躯不存在");

        put("PlayerDataSafetyMixin#terminalbane$sanitizeSave",
                "存档安全·保存坐标校验｜关掉：非法坐标可能写入玩家存档");
        put("PlayerDataSafetyMixin#terminalbane$sanitizeLoad",
                "存档安全·加载坐标校验｜关掉：非法坐标可能让复活/登录失联");

        // ── 持剑神躯 · 生物层（LivingWardMixin）──
        put("LivingWardPlayerDieMixin#terminalbane$wardPlayerDie",
                "神躯·玩家死亡闸｜关掉：玩家覆写 die() 将绕过玩家侧免死判定");
        put("ItemReleaseContainmentMixin#terminalbane$containRelease",
                "右键释放兜底｜关掉：第三方释放回调抛异常会直接打断服务器 tick（本局耀阳元式崩溃点）");
        put("ServerPlayerDieMixin#terminalbane$wardServerPlayerDie",
                "神躯·ServerPlayer 死亡闸｜关掉：服务端玩家覆写 die() 将绕过免死判定");
        put("ServerPlayerTimeStopMixin#terminalbane$freezePlayerTick",
                "时序·ServerPlayer tick 冻结｜关掉：时间暂停期间玩家继续执行服务端 tick");
        put("RespawnGuardMixin#terminalbane$guardRespawn",
                 "生命周期·保护态重生包闸｜关掉：免死期间客户端自动重生包可能制造同 UUID 克隆");
         put("FakeDeathReadMixin#getHealth",
                "收尾·假死读数｜关掉：目标 getHealth 恢复真实值，引擎不会自己判死");
         put("EntitySelectorHideMixin#findEntities",
                "收尾·选择器隐形（实体）｜关掉：处决目标会重新出现在 /kill @e、execute as @e 里");
         put("EntitySelectorHideMixin#findPlayers",
                "收尾·选择器隐形（玩家）｜关掉：玩家选择器结果不做过滤");
         put("LivingWardMixin#terminalbane$wardHurt",
                "神躯·拦受伤｜关掉：第三方走 hurt() 的伤害会真的落在神躯身上");
        put("LivingWardMixin#terminalbane$wardDie",
                "神躯·拦死亡｜关掉：第三方调 die() 就能直接判神躯死亡");
        put("LivingWardMixin#terminalbane$wardTickDeath",
                "神躯·死亡计时归零｜关掉：死亡计时会涨，涨满按原版判死");
        put("LivingWardMixin#terminalbane$wardSetHealth",
                "神躯·拦「血量设为 0 以下」｜关掉：对方把血写成 0 就能带走神躯");
        put("LivingWardMixin#terminalbane$wardNoLoot",
                "神躯·死亡不掉落｜关掉：一旦被判定死亡，背包会按原版撒一地");
        put("LivingWardMixin#terminalbane$wardRemove",
                "神躯·拦 remove(原因)（生物层）｜关掉：第三方按原因 remove 仍会被拦住；与实体层那条是同一语义的两个入口，要真正放开需两条都关");

        // ── 血量语义层（LivingSemanticsMixin）──
        put("LivingSemanticsMixin#terminalbane$semanticHealth",
                "语义·血量读作 ≥1｜关掉：别人读到真实血量（可能读到 0 ⇒ 按原版判死）");
        put("LivingSemanticsMixin#terminalbane$semanticAlive",
                "语义·isAlive 恒真｜关掉：对方用 isAlive 就能判定「神躯死了」⇒ 走死亡链");
        put("LivingSemanticsMixin#terminalbane$semanticDeadOrDying",
                "语义·isDeadOrDying 恒假｜关掉：对方用它就能让神躯进死亡流程（含死亡界面）");

        // ── 写血闸（LivingEntityHealthGateMixin）──
        put("LivingEntityHealthGateMixin#terminalbane$blockHeal",
                "写血闸·拦治疗｜关掉：被压制目标的 heal() 会生效（★注意：自然回血也走 heal，"
                        + "如果你出现「血停在半颗心、回不上来」，先试关这一条）");
        put("LivingEntityHealthGateMixin#terminalbane$blockSetHealth",
                "写血闸·拦第三方写血｜关掉：第三方（含对手 mod）可以随便写你我方实体的血量");

        // ── 血量读写接管（LivingEntityHealthTakeoverMixin，仅 healthTakeover 打开且实体已登记时生效）──
        put("LivingEntityHealthTakeoverMixin#terminalbane$takeoverGetHealth",
                "血接管·读血量｜关掉：目标自己的 getHealth 继续生效（我们的表不再是唯一真值源）");
        put("LivingEntityHealthTakeoverMixin#terminalbane$takeoverSetHealth",
                "血接管·写血量｜关掉：目标的自愈/NBT 回写会直接写进原版血量");
        put("LivingEntityHealthTakeoverMixin#terminalbane$takeoverHeal",
                "血接管·拦治疗｜关掉：接管期间目标仍能 heal 把血抬回去");
        put("LivingEntityHealthTakeoverMixin#terminalbane$takeoverIsAlive",
                "血接管·判活固定为真｜关掉：目标 0 血时 isAlive=false，很多 mod 的 tick 会整段早退（deathTime 不涨）");
        put("LivingEntityHealthTakeoverMixin#terminalbane$takeoverIsDeadOrDying",
                "血接管·判死按表｜关掉：表里 0 血也不会进原版死亡倒计时");

        // ── 钉血（LivingEntityHealthPinMixin，CR88h 补闸门后新增可关项）──
        put("LivingEntityHealthPinMixin#terminalbane$healthPinBeforeBaseTick",
                "钉血·baseTick 前写 0｜关掉：死亡检查之前不再补写 0，目标可能在死亡检查前回血（钉血漏拍）");
        put("LivingEntityHealthPinMixin#terminalbane$healthPinBeforeTick",
                "钉血·tick 前写 0｜关掉：目标自己的 tick 里夹回血后，本次 super.tick 的死亡检查可能看到非 0");
        put("LivingEntityTickGateMixin#terminalbane$freezeLivingTick",
                "实体 tick 冻结/死亡计时锁｜关掉：被压制实体恢复原版 tick，神躯的 deathTime 也不再被按住");

        // ── 傀儡（MobWardMixin）──
        put("MobWardMixin#terminalbane$wardSetNoAi",
                "傀儡·不许被关 AI｜关掉：对方 setNoAi(true) 就能让傀儡变木头");
        put("MobWardMixin#terminalbane$wardSetTarget",
                "傀儡·不许被改攻击目标｜关掉：对方一件 setTarget 就能让傀儡反过来打你");

        // ── 服务端入包闸（ServerPacketGateMixin）──
        put("ServerPacketGateMixin#terminalbane$gateInteract",
                "入包闸·交互/攻击包｜关掉：不再拦「第三方伪造的交互/攻击包」"
                        + "（★与「打方块被踢」那件事相邻；若还遇到奇怪的断连，先单独关这一条对照）");
        put("ServerPacketGateMixin#terminalbane$gateContainer",
                "入包闸·容器点击｜关掉：对方能伪造容器栏位点击（偷/塞物品）");
        put("ServerPacketGateMixin#terminalbane$gateCreative",
                "入包闸·创造放物｜关掉：对方能伪造创造模式放物包");
        put("ServerPacketGateMixin#terminalbane$gateMove",
                "移动包审计（不拦截）｜关掉：只停止审计/学习；这一项从来不 cancel 伪造移动包");
        put("ServerPacketGateMixin#terminalbane$gateAction",
                "入包闸·玩家动作｜关掉：不再拦伪造的挖/放/丢动作包");
        put("ServerPacketGateMixin#terminalbane$gateUseItem",
                "入包闸·使用物品｜关掉：不再拦伪造的「用物品」包");
        put("ServerPacketGateMixin#terminalbane$gateUseItemOn",
                "入包闸·对方块用物品｜关掉：不再拦伪造的「对方块用物品」包");
        put("ServerPacketGateMixin#terminalbane$gateCarried",
                "入包闸·切换手持槽｜关掉：对方能伪造切换手持（配合其它包做花活）");
        put("ServerPacketGateMixin#terminalbane$gatePick",
                "入包闸·拾取方块｜关掉：不再拦伪造的「拾取方块」包");
        put("ServerPacketGateMixin#terminalbane$gateCommand",
                "入包闸·命令包｜关掉：不再拦伪造的命令包（对手替发命令）");
        put("ServerPacketGateMixin#terminalbane$gatePayload",
                "入包闸·自定义包｜关掉：不拦自定义负载包（对手的私有协议）");
        put("ServerPacketGateMixin#terminalbane$gateBook",
                "入包闸·编辑书本｜关掉：不再拦伪造的「写书」包（老式刷物/NBT 注入常走这里）");

        // ── 动态贴图 ──
        put("AnimatedTextureFreezeMixin#freeze",
                "冻结动态贴图｜关掉：水/岩浆/传送门的动画继续跑（卡顿时开它省性能）");

        // ── 2026-10-21 · 评审 P0-3：行为型 handler 全部纳入单项关闭清单（补人话名）──
        put("BossHealthOverlayGateMixin#terminalbane$gateUpdate",
                "Boss 血条·隐藏被处决目标｜关掉：残留 Boss 血条会继续显示");
        put("ClientDirectGateMixin#terminalbane$addEntityAudit",
                "客户端入站包·新增实体审计｜关掉：只停止审计，不改变拦截");
        put("ClientDirectGateMixin#terminalbane$fakeKillGate",
                "客户端入站包·假死/击杀闸｜关掉：对手伪造的击杀同步会生效");
        put("ClientDirectGateMixin#terminalbane$gateEntityData",
                "客户端入站包·实体数据闸｜关掉：对手可改写实体同步数据");
        put("ClientDirectGateMixin#terminalbane$gateEquipment",
                "客户端入站包·装备同步闸｜关掉：对手可伪造装备同步");
        put("ClientDirectGateMixin#terminalbane$removeEntitiesGate",
                "客户端入站包·移除实体闸｜关掉：对手可把已清实体从客户端摘掉/伪造移除");
        put("CustomPayloadAuditMixin#terminalbane$auditPayload",
                "自定义负载审计｜关掉：只停止审计，不改变拦截");
        put("DeathScreenGateMixin#terminalbane$gateDeathScreen",
                "死亡界面救援｜关掉：对手强制死亡界面/踢出时不再兜底");
        put("DistanceRemoveGuardMixin#terminalbane$guardMissingSet",
                "区块追踪·空集合护栏｜关掉：负 Y/登录移动可能触发 removePlayer NPE");
        put("EntityAddGuardMixin#terminalbane$blockAddEntity",
                "实体加入闸（level add）｜关掉：被压制实体可被重新加回世界");
        put("EntityAddGuardMixin#terminalbane$blockAddFresh",
                "实体加入闸（addFreshEntity）｜关掉：被压制实体可被重新加回世界");
        put("EntityManagerAddGuardMixin#terminalbane$blockAddWithEvent",
                "实体管理器加入闸｜关掉：对手可把实体塞回管理器");
        put("EntityRemovedGuardMixin#terminalbane$guardSetRemoved",
                "实体 removed 状态闸｜关掉：对手可伪造 removed 状态");
        put("InventoryDropAllGateMixin#terminalbane$dropAllGate",
                "清包·dropAll 闸｜关掉：第三方 dropAll 会清空背包");
        put("InventoryGuardMixin#terminalbane$guardClear",
                "背包·clear 闸｜关掉：第三方 clear 会清空背包");
        put("InventoryGuardMixin#returnPlaceGuard",
                "背包·归还护栏｜关掉：第三方包装列表导致关背包卡死时不再保护（不推荐）");
        put("InventoryGuardMixin#guardSwordRemoval",
                "背包·剑移除闸｜关掉：第三方可直接 removeItem/setItem 移走剑");
        put("ExternalCommandGuardMixin#guardPrefixed",
                "外部命令护栏·兜底｜关掉：绕过事件层的非玩家 /clear /give /kill 不再被 Commands 入口拦下");
        put("SwordLockClickMixin#clickBoundary",
                "锁剑·容器点击边界｜关掉：锁剑模式拿不到玩家点击上下文，槽位放置闸不生效");
        put("SwordLockSlotMixin#mayPlace",
                "锁剑·外部容器放置闸｜关掉：锁剑模式下可以把剑放进外部容器/合成格/末影箱");
        put("PlayerSetItemSlotGuardMixin#setItemSlot",
                "装备槽·剑写入闸｜关掉：第三方可替换装备槽的剑，锁剑模式也不拦非手部槽放剑");
        put("OwnRegistryFallbackMixin#fallback",
                "注册表回退·Mapped 层｜关掉：自有剑条目被移除后查询短暂落空");
        put("ForgeRegistryFallbackMixin#fallback",
                "注册表回退·Forge 层｜关掉：物品栈/命令/模型解析短暂找不到自有剑");
        put("KickGuardMixin#terminalbane$guardKick",
                "防踢/防断｜关掉：第三方发起的断连会生效");
        put("NbtLoadSentinelMixin#terminalbane$dropRevivedFromNbt",
                "存档/NBT 重生哨兵｜关掉：已隔离目标可从 NBT 复活");
        put("PacketGuardMixin#terminalbane$guardMovePacket",
                "客户端移动包审计｜关掉：停止移动包审计/守卫");
        put("ParticleGuardMixin#terminalbane$guardParticle",
                "粒子闸｜关掉：对手粒子刷屏会生效");
        put("PlayerRemoveGuardMixin#terminalbane$guardRemove", "移除闸·remove()（护体玩家被移除时取消）");
        put("PlayerRemoveGuardMixin#terminalbane$guardSetRemoved", "移除闸·setRemoved()（同 tick 突袭防线）");
        put("PlayerRemoveGuardMixin#terminalbane$guardDiscard", "移除闸·discard()（丢弃式移除）");
        put("PlayerHealthWriteGuardMixin#terminalbane$guardSetHealth", "写血闸·setHealth（护体玩家血量写低被拒）");
        put("PlayerRemoveGuardMixin#terminalbane$guardKill", "移除闸·kill()（护体玩家被 kill 时取消）");
        put("LevelRenderGuardMixin#terminalbane$guardRenderEntities", "渲染表健康闸（客户端实体表坏了就跳过本帧，防渲染线程 NPE）");
        put("PlayerAttackGuardMixin#terminalbane$guardAttackOnDetached", "攻击空世界闸（目标 level 为空时取消攻击，防崩）");
        put("PlayerDropGateMixin#terminalbane$dropGate",
                "玩家丢弃闸｜关掉：第三方强制丢弃会生效");
        put("SectionRemoveGuardPersistentMixin#terminalbane$guardRemove",
                "实体分区移除闸（持久）｜关掉：第三方可从持久分区摘除我方实体");
        put("SectionRemoveGuardTransientMixin#terminalbane$guardRemove",
                "实体分区移除闸（瞬态）｜关掉：第三方可从瞬态分区摘除我方实体");
        put("ServerBossEventGateMixin#terminalbane$gateAddPlayer",
                "Boss 事件闸｜关掉：对手可伪造 Boss 血条/事件");
        put("ServerCallbacksRemoveGuardMixin#terminalbane$onDestroyed",
                "服务端实体回调·销毁闸｜关掉：第三方可从销毁回调摘除我方实体");
        put("ServerCallbacksRemoveGuardMixin#terminalbane$onTickingEnd",
                "服务端实体回调·tick 表移除闸｜关掉：第三方可把我方实体移出 tick 表");
        put("ServerCallbacksRemoveGuardMixin#terminalbane$onTrackingEnd",
                "服务端实体回调·追踪结束闸｜关掉：第三方可停止追踪我方实体");
        put("ServerLevelFreezeMixin#terminalbane$freezeWeather",
                "天气冻结｜关掉：时序删去不再冻结天气");
        put("SetPosTraceMixin#tb$absMoveTo3",
                "位置写入闸·absMoveTo(3)｜关掉：不再拦第三方改我方位置");
        put("SetPosTraceMixin#tb$absMoveTo5",
                "位置写入闸·absMoveTo(5)｜关掉：不再拦第三方改我方位置");
        put("SetPosTraceMixin#tb$moveHead",
                "速度写入闸·move 限幅（8 格/次）｜关掉：第三方可直接 move 拖停 tick");
        put("SetPosTraceMixin#tb$moveTo",
                "位置写入闸·moveTo｜关掉：不再拦第三方改我方位置");
        put("SetPosTraceMixin#tb$setPos",
                "位置写入闸·setPos｜关掉：不再拦第三方改我方位置");
        put("SetPosTraceMixin#tb$setPosRaw",
                "位置写入闸·setPosRaw｜关掉：不再拦第三方改我方位置");
        put("TargetArmorBreakMixin#terminalbane$armorBreakInvuln",
                "拆甲·无敌窗口｜关掉：对手无敌窗口不再被拆");
        put("TeleportGuardMixin#terminalbane$guardTeleport",
                "传送闸｜关掉：第三方传送/拉扯会生效");
        put("VoidPlatformMixin#terminalbane$safeVoidPlatform",
                "虚空平台兜底｜关掉：虚空世界不再自动补平台");
        put("DuplicateUuidAddGuardMixin#terminalbane$guardDuplicateUuid",
                "重复UUID闸｜关掉：同 UUID 反复插入/回填不再被拦（风暴与假死来源之一）");
        put("InCaseRenderMuteMixin#terminalbane$muteInCaseRender",
                "在案类型渲染哑火｜关掉：在案（被清场/禁生成）的实体又会画出模型"
                        + "（旧「换空渲染器」通道造不出渲染器，这条 mixin 才是主通道）");
        put("RespawnApiGuardMixin#terminalbane$guardRespawnApi",
                "重生API闸｜关掉：第三方 respawn 接口可把护体玩家重挂回世界");
        // ── 【修960】时停视觉冻结 ──
        put("RainFreezeMixin#terminalbane$levelTick",
                "时停视觉·世界渲染 tick｜关掉：雨/云在时停里继续动");
        put("RainFreezeMixin#terminalbane$tickRain",
                "时停视觉·雨 tick｜关掉：雨声/雨滴更新继续");
        put("RainFreezeMixin#terminalbane$partialTick",
                "时停视觉·雨雪插值｜关掉：雨丝随帧插值飘动");
        put("LightFreezeMixin#terminalbane$checkBlock",
                "时停视觉·光照更新｜关掉：时停里区块亮度仍会刷新");
        put("PickupFreezeMixin#terminalbane$takeItem",
                "时停视觉·拾取动画｜关掉：时停里仍播放物品/经验拾取动画");
        put("EntityRenderFreezeMixin#terminalbane$partialTick",
                "时停视觉·实体渲染插值｜关掉：被冻实体停住后仍会滑一段");
        put("StallBlockEntityMixin#terminalbane$stallBlockEntities",
                "时序删去·方块实体｜关掉：熔炉/漏斗/刷怪笼在时停期间继续 tick");
        put("StallChunkMixin#terminalbane$stallChunk",
                "时序删去·区块tick｜关掉：作物/随机刻在时停期间继续推进");
        put("SwappedLocalPlayerHealthMixin#terminalbane$guardSwappedHealth",
                "换类防护·客户端血量｜关掉：被换成 DeathLocalPlayer 后血量读写不被拦");
        put("LocalPlayerSendGuardMixin#terminalbane$guardSendPosition",
                "坐标护栏·移动包发送前｜关掉：客户端坐标/朝向为 NaN 时会照发移动包，可能被原版服务端踢出世界");
        put("SwappedServerPlayerTickGuardMixin#terminalbane$guardSwappedTick",
                "换类防护·服务端tick｜关掉：ServerPlayer 被换类后 tick 不被拦");
        // 【修1102】补全旧清单一直没名的 12 条（自检「修1102 单项关闭」会点名；这里一次补齐）
        put("ClientDeathGuardMixin#terminalbane$noClientDropLoot",
                "客户端死亡·不掉落｜关掉：客户端本地玩家死亡会走掉落结算（可能刷出死亡掉落物）");
        put("PlayerDeathGuardMixin#terminalbane$noClientPlayerDie",
                "客户端死亡·不判死｜关掉：本地玩家受伤后会被客户端直接判死（绕过服务端）");
        put("ImmortalRenderGuardMixin#terminalbane$guardImmortal",
                "渲染遮蔽·不死类｜关掉：已收容的不死类会重新被渲染出来（看不见≠杀掉的前提）");
        put("SafeRendererDispatchMixin#terminalbane$safeShouldRender",
                "渲染类型闸·防崩｜关掉：渲染器与实体类型不匹配时不再跳过，Render thread 可能被强转异常打崩");







        // 【修1102】生成器新抽出的 3 条（旧手写清单漏项 —— 正是"名单缺一项 ⇒ 那项永远关不掉"）

        // 【20261222 · P0-1/P1-8】统一隐藏态视觉闸（渲染/命中盒）与 Boss 血条绘制层
        // 【P0-1】免伤主路径脱钩事件总线（LivingEntity/Player 的 ForgeHooks 重定向）
        put("BusFreeWardMixin#terminalbane$freeAttack",
                "脱钩兜底·生物攻击闸｜关掉：事件总线失效时生物受伤路径不再有兜底免伤");
        put("BusFreeWardMixin#terminalbane$freeHurt",
                "脱钩兜底·生物受击闸｜关掉：事件总线失效时生物受击不再兜底拦截");
        put("BusFreeWardMixin#terminalbane$freeDamage",
                "脱钩兜底·生物终伤闸｜关掉：事件总线失效时护盾池不再兜底吸收");
        put("BusFreeWardPlayerMixin#terminalbane$freePlayerAttack",
                "脱钩兜底·玩家攻击闸｜关掉：事件总线失效时玩家受击不再兜底免伤");
        put("BusFreeWardPlayerMixin#terminalbane$freePlayerHurt",
                "脱钩兜底·玩家受击闸｜关掉：事件总线失效时玩家受击不再兜底拦截");
        put("BusFreeWardPlayerMixin#terminalbane$freePlayerDamage",
                "脱钩兜底·玩家终伤闸｜关掉：事件总线失效时玩家护盾池不再兜底吸收");
        put("HiddenVisualGuardMixin#terminalbane$hideHiddenRender",
                "渲染遮蔽·统一隐藏态｜关掉：已抹除/中和/幽灵目标的模型可能重新出现在客户端");
        put("HiddenVisualGuardMixin#terminalbane$hideHiddenHitbox",
                "渲染遮蔽·F3+B命中盒｜关掉：已抹除目标的碰撞箱仍会被 F3+B 画出来");
        put("ClientDeathPoseMixin#terminalbane$deathPoseAfterSetupRotations",
                "死亡动画·倒地补偿｜关掉：在 setupRotations 中清零 deathTime 的自定义 Renderer 不再被补 90° 倒地");
        put("ClientDeathPoseMixin#terminalbane$deathOverlay",
                "死亡动画·红闪 overlay｜关掉：自定义 getOverlayCoords 恒返回无 overlay 的目标不再显示受伤红闪");
        put("ServerLevelFreezeMixin#terminalbane$freezeCustomSpawners",
                "时停·自定义刷怪器暂停｜幻翼/猫/巡逻队/村庄围攻等 tickCustomSpawners 在时停维度取消");
        put("LevelFreezeMixin#terminalbane$freezeSkyBrightness",
                "时停·天空亮度冻结｜updateSkyBrightness 在时停维度暂停");
        put("ClientLevelTickDispatchMixin#terminalbane$stallClientTime",
                "时停·客户端时间冻结｜ClientLevel.tickTime 在时停期暂停");
        put("ClientLevelTickDispatchMixin#terminalbane$stallClientGameTime",
                "时停·客户端世界时间不推进｜setGameTime 仅放行回退/同步");
        put("ClientLevelTickDispatchMixin#terminalbane$stallClientAnimateTick",
                "时停·客户端环境动画暂停｜animateTick 粒子/音效生成取消");
        put("ServerLevelTickDispatchMixin#terminalbane$stallPassenger",
                "时停·骑乘乘客冻结｜骑乘中的实体/玩家 tick 也按时停名单冻结（20261223 加强）");
        put("EchoDatapackNullGuardMixin#terminalbane$guardNullKey1",
                "全局拦截·datapack空key守卫(2参)｜DataPackRegistryEvent.NewRegistry 的 key/codec 为 null 时取消该次坏注册（默认关）");
        put("EchoDatapackNullGuardMixin#terminalbane$guardNullKey2",
                "全局拦截·datapack空key守卫(3参)｜DataPackRegistryEvent.NewRegistry 的 key/codec 为 null 时取消该次坏注册（默认关）");
        put("ServerPacketGateMixin#terminalbane$swordInteractTakeover",
                "剑·攻击包接管｜剑在主手时接管原版会拒绝/丢弃的攻击包（掉落物/经验球/箭、超 6 格目标）；关掉=恢复原版踢出/丢弃");
        put("RotationWriteTraceMixin#terminalbane$traceYawWrite",
                "朝向写入取证·yaw｜关掉：相机守卫告警里的写入者栈不再记录 yaw 写入现场");
        put("RotationWriteTraceMixin#terminalbane$tracePitchWrite",
                "朝向写入取证·pitch｜关掉：相机守卫告警里的写入者栈不再记录 pitch 写入现场");
        put("BossHealthOverlayGateMixin#terminalbane$hideDrawBar4",
                "血条渲染·隐藏已处决目标(四参)｜关掉：残留血条会重新画到屏幕上");
        put("BossHealthOverlayGateMixin#terminalbane$hideDrawBar6",
                "血条渲染·隐藏已处决目标(六参)｜关掉：残留血条会重新画到屏幕上");
        put("BossHealthOverlayGateMixin#terminalbane$guardStaleUpdate",
                "血条闸·过期更新包｜关掉：update 类包查无此血条时原版会 NPE（旧版已知问题）");
        put("InteractGhostProbeMixin#ghostMissProbe",
                "幽灵探针·打不中取证｜关掉：服务端查无此实体时不再留证（只是观测，不影响行为）");
        put("LivingSemanticsMixin#terminalbane$anchorHealthAtLeastOne",
                "语义击杀·血量读锚定｜关掉：被接管目标的 getHealth 不再被抬到 ≥1（Mixin 恒 1 的旧病会回来）");

        put("ClientLevelTickDispatchMixin#terminalbane$stallDispatchClient",
                "时停·客户端世界 tick 总闸｜关掉：时序删去期间客户端世界 tick 恢复（表现层继续走，和已冻结的服务端可能不同步）");
        put("ServerLevelTickDispatchMixin#terminalbane$stallDispatch",
                "时停·服务端世界 tick 总闸｜关掉：时序删去期间服务端世界 tick 恢复（被冻结的实体与世界重新运转）");
        put("ClientPacketGuardMixin#terminalbane$guardClientPacket",
                "客户端收包异常护栏｜关掉：第三方自定义包处理器抛异常不再被吞，可能让客户端断线/被踢回标题界面");
        put("CommandDispatcherWindowMixin#execute",
                "命令窗口隔离·入口｜关掉：执行命令时不再打开隔离窗口，命令选择器不再对第三方失明");
        put("EntitySelectorCommandWindowMixin#findEntities",
                "命令窗口隔离·实体选择器｜关掉：命令里的实体选择器不再失明（可能受残留目标/第三方拦截影响）");
        put("EntitySelectorCommandWindowMixin#findPlayers",
                "命令窗口隔离·玩家选择器｜关掉：命令里的玩家选择器不再失明（可能受第三方拦截影响）");
        put("EntityLookupGuardMixin#terminalbane$blockAdd",
                "实体表插入闸·底层｜关掉：压制/生成封印中的实体可再次被直接写进实体查找表（绕过 addFreshEntity）");
        put("EntitySectionAddGuardMixin#terminalbane$blockSectionAdd",
                "空间分区插入闸｜关掉：压制/生成封印中的实体可被直接写进区块空间分区（绕过实体表与 tick 表）");
        put("EntityTickListAddGuardMixin#terminalbane$blockTickAdd",
                "tick 表插入闸｜关掉：压制/生成封印中的实体可被直接塞回 tick 表，继续自我回血/重新注册");
        put("ExtinctionLoginMixin#terminalbane$extinctionLogin",
                "持久化灭绝·登录拒绝｜关掉：被标记灭绝的玩家 UUID 仍可加入服务器（只在显式标记后生效）");
        put("ForgeEntityListMixin#execute",
                "/forge entity list 自愈输出｜关掉：该命令不再自愈/兜底，实体表被改坏时会误报找不到实体");
        put("HealthNpeShieldMixin#terminalbane$healthNpeShield",
                "getHealth NPE 免疫盾｜关掉：第三方污染 getHealth 读取时恢复原版崩溃链（NPE 可能再次崩服）");
        put("InteractInvisibleGuardMixin#terminalbane$interact",
                "交互发包闸·右键实体｜关掉：对不可见目标右键时仍向服务端发交互包（可能被对手处理）");
        put("InteractInvisibleGuardMixin#terminalbane$interactAt",
                "交互发包闸·右键精确点｜关掉：对不可见目标精确右键时仍向服务端发交互包（可能被对手处理）");
        put("LevelFreezeMixin#terminalbane$freezeBlockEntities",
                "时停·方块实体冻结｜关掉：时序删去期间熔炉/漏斗/刷怪笼等方块实体恢复 tick");
        put("ParticleFreezeMixin#terminalbane$freezeParticles",
                "时停·粒子冻结｜关掉：时序删去期间粒子继续运动（纯客户端表现）");
        put("ServerLevelFreezeMixin#terminalbane$freezeTime",
                "时停·世界时钟冻结｜关掉：时序删去期间昼夜与天气继续推进");
        put("SpawnFreezeMixin#terminalbane$freezeNaturalSpawn",
                "时停·自然刷怪冻结｜关掉：时序删去期间自然刷怪恢复");
        put("TickFreezeMixin#terminalbane$freezeScheduledTicks",
                "时停·计划刻/方块刻冻结｜关掉：时序删去期间红石/植物/流体等计划刻恢复执行");
        put("ModMobRenderGuardMixin#terminalbane$hideModMob",
                "模组生物渲染硬闸｜关掉：第三方模组生物不再被强制隐藏（只影响客户端显示）");
        put("PathNavigationNullGuardMixin#terminalbane$moveToNullGuard",
                "寻路空指针护栏·moveTo｜关掉：路径被并发清空时 moveTo 可能空指针，导致服务端崩溃");
        put("PathNavigationNullGuardMixin#terminalbane$trimPathNullGuard",
                "寻路空指针护栏·trimPath｜关掉：路径被并发清空时 trimPath 可能空指针，导致服务端崩溃");
        put("PlayerSyncedHealthGuardMixin#terminalbane$guardSyncedHealth",
                "同步血量写闸｜关掉：第三方可直接写 DATA_HEALTH 把护体玩家写死（绕过 setHealth 闸）");
        put("SwordWardLookupRemoveMixin#terminalbane$swordWardLookupRemove",
                "剑御靶子·查找表移除闸｜关掉：剑御靶子/傀儡可被第三方从实体查找表直接摘掉（绕过 setRemoved）");
        put("SwordWardTickListRemoveMixin#terminalbane$swordWardTickListRemove",
                "剑御靶子·tick 表移除闸｜关掉：剑御靶子/傀儡可被第三方从 tick 表直接摘掉（绕过 setRemoved）");
        put("SynchedEntityDataNullGuardMixin#terminalbane$nullGuard",
                "同步槽缺槽 NPE 盾｜关掉：第三方访问未定义同步槽时 get() 可能抛空指针（读血/存盘崩溃链）");
        put("ThreadingDetectorGuardMixin#checkAndLock",
                "并发自检屏蔽·加锁｜关掉：共享随机源并发冲突会触发 ThreadingDetector 异常，攻击包可能被服务端丢弃");
        put("ThreadingDetectorGuardMixin#checkAndUnlock",
                "并发自检屏蔽·解锁｜关掉：同「加锁」：并发冲突时 ThreadingDetector 异常恢复");
    }

    /** 人话名（取「名字」那半）。 */
    public static String name(String id) {
        String v = M.get(id);
        if (v == null) {
            return id;   // 未收录 ⇒ 原样显示（自检会红，逼着补）
        }
        int bar = v.indexOf('｜');
        return bar > 0 ? v.substring(0, bar) : v;
    }

    /** 【修1102】完整性：列出在 {@link com.terminalbane.core.MixinIds#IDS} 里、但本表没名的 id。
     *  <p>原注释说"自检会红"但从未实现 —— 结果是 3 条新注入点悄悄漏了名（界面显示 id 本身）。
     *  现在由 SelfCheck 调用，缺一条就打红。 */
    public static java.util.List<String> missing() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            for (String id : com.terminalbane.core.MixinIds.IDS) {
                if (!M.containsKey(id)) {
                    out.add(id);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 说明（取「关掉后会怎样」那半）。 */
    public static String desc(String id) {
        String v = M.get(id);
        if (v == null) {
            return "未收录说明（请补 GateNames）";
        }
        int bar = v.indexOf('｜');
        return bar > 0 ? v.substring(bar + 1) : v;
    }

    /** 是否有名（给自检用）。 */
    public static boolean has(String id) {
        return M.containsKey(id);
    }

    /** 收录条数（给自检用）。 */
    public static int size() {
        return M.size();
    }
}
