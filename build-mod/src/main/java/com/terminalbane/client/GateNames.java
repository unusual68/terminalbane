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
