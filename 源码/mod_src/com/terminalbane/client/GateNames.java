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
        // ── 持剑神躯 · 实体层（HolderWardEntityMixin）──
        put("HolderWardEntityMixin#terminalbane$wardInvulnerable",
                "神躯·硬免疫｜关掉：对方任何伤害源都能打到你（连 /kill 也拦不住的那层没了）");
        put("HolderWardEntityMixin#terminalbane$wardNoRemove",
                "神躯·拦「被移除」标记｜关掉：第三方一句 setRemoved 就能把神躯摘掉");
        put("HolderWardEntityMixin#terminalbane$wardNoLeave",
                "神躯·拦「换追踪回调」｜关掉：对方换掉 levelCallback 就能把你从追踪里摘出去（不报错、直接消失）");
        put("HolderWardEntityMixin#terminalbane$wardKill",
                "神躯·拦 kill()｜关掉：第三方直接调 kill() 就能杀死神躯");
        put("HolderWardEntityMixin#terminalbane$wardRemove",
                "神躯·拦 remove(原因)｜关掉：对方按原因调 remove 就能移除神躯");
        put("HolderWardEntityMixin#terminalbane$wardDiscard",
                "神躯·拦 discard()｜关掉：对方一句 discard() 就能丢弃神躯");
        put("HolderWardEntityMixin#terminalbane$wardIsRemoved",
                "神躯·「已被移除」读作否｜关掉：对方让 isRemoved 变真后，后续判定都会当神躯不存在");

        // ── 持剑神躯 · 生物层（LivingWardMixin）──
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
                "神躯·拦 remove(原因)（生物层）｜关掉：第三方按原因 remove 仍会被拦住；与实体层那条是**同一语义的两个入口**，要真正放开需两条都关");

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
                "移动包审计（**不拦截**）｜关掉：只停止审计/学习；这一项从来不 cancel 伪造移动包");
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
        put("KickGuardMixin#terminalbane$guardKick",
                "防踢/防断｜关掉：第三方发起的断连会生效");
        put("NbtLoadSentinelMixin#terminalbane$dropRevivedFromNbt",
                "存档/NBT 重生哨兵｜关掉：已隔离目标可从 NBT 复活");
        put("PacketGuardMixin#terminalbane$guardMovePacket",
                "客户端移动包审计｜关掉：停止移动包审计/守卫");
        put("ParticleGuardMixin#terminalbane$guardParticle",
                "粒子闸｜关掉：对手粒子刷屏会生效");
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
        put("InCaseRenderMuteMixin#terminalbane$muteInCaseRender",
                "在案类型渲染哑火｜关掉：在案（被清场/禁生成）的实体又会画出模型"
                        + "（旧「换空渲染器」通道造不出渲染器，这条 mixin 才是主通道）");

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
