package com.terminalbane.core;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 【修275】击杀播报 —— 被「元设定权柄」消灭的生物，在**聊天栏**公告其「概念级」结局。
 * <p>
 * 双钩保底：① LivingDeathEvent（正常死亡链）② BaneCore.execute() 强杀链（die()/setRemoved 直删时
 * 死亡事件可能不发）——两边都调 {@link #announce}，内部按 UUID 节流去重（3 秒），不会刷屏。
 * <p>
 * 判定零名单：目标非玩家 + 攻击者是**主手持我方真剑**的玩家即播报。
 * 【修606 · 插单】口径收窄：旧口径 {@code BaneGuard.holding}=带剑(含背包) ⇒ 拿其他模组剑打也会播报
 * （并连带跑「词即效果」攻击链）。现在只认「**主手 = BaneSwordItem**」。
 */
public final class KillFeed {

    /**
     * 裁决词池（用户钦定概念级命名）。【修277 转职：词即效果】
     * ACTIONS[i] = 该词对应的真实攻防效果：0=抹除（存档级隔离）1=总攻（硬杀+类型清场）2=虚妄（buff 自己+硬杀）。
     */
    private static final String[] VERBS = {
            "悖论裁定", "存在归零", "叙事删除", "公理改写", "概念覆写", "观测否决", "逻辑坍缩",
            "元设定权柄", "根源抹消", "绝对无", "一切皆虚", "自证永恒", "无有因果", "万理失效",
            "世界注销", "脚本抹除", "底层重定义", "无解之理", "虚妄成真", "一念删档", "超限归一",
            "模因终焉", "现实覆写", "法则作废", "永寂宣告", "源初否定", "万象归零", "权限凌驾",
            "故事终结", "自我本源", "无穷湮灭", "形而上否决", "概念吞噬", "因果断绝", "时序删去",
            "维度归零", "概率湮灭", "万物虚妄", "绝对观测", "思想创世", "规则剥离", "代码根除",
            "奇点寂灭", "集合终末", "主规定真", "客观消弭", "衔尾裁决", "不可描述", "万相归无",
            "底层否决", "次元抹除", "信息归寂",
            // 【修278】加码 12 词（各配新攻击链）
            "真名否定", "权限剥夺", "次元放逐", "概念坍缩", "模因污染", "绝对抹杀",
            "真理矢贯", "万物刍狗", "覆写存在", "禁咒永劫", "零之宣告", "神罚天倾"
    };

    /** 【修277/280】词即效果：与 VERBS 一一对应（0=抹除 1=总攻 2=虚妄 3=真名否定 4=次元放逐 5=概念坍缩 6=万物刍狗 7=神罚天倾 8=时序摘除 9=天穹审判 10=永劫焚烧 11=概念吞噬 12=奇点连击 13=终极抹杀）。 */
    private static final byte[] ACTIONS = {
            1, 0, 1, 2, 1, 1, 1,
            1, 0, 0, 2, 2, 1, 1,
            0, 0, 1, 1, 2, 0, 1,
            0, 1, 1, 0, 1, 0, 1,
            1, 2, 1, 1, 11, 8, 1,
            9, 0, 2, 1, 2, 1, 1,
            12, 0, 1, 1, 1, 1, 0,
            13, 0, 11,
            3, 3, 4, 5, 0, 13, 12, 6, 3, 10, 9, 7
    };

    /** 【修277】普通目标词池下标（弱裁决）：量级不足的生物不配吃「叙事删除」级。 */
    private static final int[] WEAK = {1, 26, 35, 36, 42, 43, 47, 49, 50, 51};

    /** 尾缀短语池。 */
    private static final String[] TAILS = {
            "万相归无", "因果断绝", "绝对无", "虚妄成真", "万象归零", "奇点寂灭", "信息归寂",
            "次元抹除", "故事终结", "永寂宣告"
    };

    /** UUID → 上次播报时刻（3 秒节流去重）。 */
    private static final java.util.Map<java.util.UUID, Long> LAST =
            new java.util.concurrent.ConcurrentHashMap<>();

    private KillFeed() {
    }

    /** 死亡事件钩（正常死亡链）。 */
    @SubscribeEvent
    public static void onDeath(LivingDeathEvent event) {
        try {
            Entity t = event.getEntity();
            Entity a = event.getSource() == null ? null : event.getSource().getEntity();
            announce(t, a);
        } catch (Throwable ignored) {
        }
    }

    /** 播报（execute 强杀链也调这里；UUID 节流 3 秒去重）。 */
    /** 【修769】累计播报次数（给 APK 的 /tb/combat 用）。 */
    public static final java.util.concurrent.atomic.AtomicLong KILLS =
            new java.util.concurrent.atomic.AtomicLong();

    public static void announce(Entity target, Entity attacker) {
        try {
            KILLS.incrementAndGet();
            if (target == null || !BaneConfig.killNotify) {
                return;
            }
            if (target.level().isClientSide()) {
                return;
            }
            if (target instanceof net.minecraft.world.entity.player.Player) {
                return; // 只报生物
            }
            if (!(attacker instanceof ServerPlayer sp)) {
                return;
            }
            // 【修606 · 插单】只报「被**我方剑**消灭」：主手必须是真剑 ——
            //   旧口径 BaneGuard.holding=带剑(含背包) ⇒ 拿其他模组剑打也会播报/跑词效果链。
            try {
                if (!(sp.getMainHandItem().getItem() instanceof com.terminalbane.item.BaneSwordItem)) {
                    return;
                }
            } catch (Throwable ignored) {
            }
            long now = TrustedClock.monoMillis();
            Long last = LAST.get(target.getUUID());
            if (last != null && now - last < 3000L) {
                return;
            }
            LAST.put(target.getUUID(), now);
            if (LAST.size() > 2048) {
                LAST.clear();
            }
            String name = target.getDisplayName().getString();
            java.util.concurrent.ThreadLocalRandom rnd =
                    java.util.concurrent.ThreadLocalRandom.current();
            // 【修277 转职：词即效果 + 量级分池】普通怪只配吃弱裁决（单体效果）；精英/Boss 才配吃强裁决
            boolean elite277 = false;
            try {
                if (target instanceof net.minecraft.world.entity.LivingEntity le277
                        && le277.getMaxHealth() > 20.0F) {
                    elite277 = true;
                }
                if (target.hasCustomName()) {
                    elite277 = true;
                }
            } catch (Throwable ignored) {
            }
            int idx277 = elite277 ? rnd.nextInt(VERBS.length) : WEAK[rnd.nextInt(WEAK.length)];
            String verb = VERBS[idx277];
            byte act = ACTIONS[idx277 % ACTIONS.length]; // 【修280b】边界防护：模长，永不越界
            // 【修277/278】词即效果：播报即真打对应攻击链（0=抹除 1=总攻 2=虚妄 3=真名否定 4=次元放逐 5=概念坍缩 6=万物刍狗 7=神罚天倾）
            try {
                String cls277 = target.getClass().getName();
                switch (act) {
                    case 0: // 抹除：存档级隔离 5 分钟 + 硬杀
                        StoreSentinel.persistUuid(target.getUUID(), cls277, 300_000L);
                        StoreSentinel.persistType(cls277, 300_000L);
                        Suppressor.sweepType(cls277, 300_000L);
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 2: // 虚妄：回满自己 + 硬杀
                        sp.setHealth(sp.getMaxHealth());
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 3: // 真名否定/权限剥夺/覆写存在：类型 30 分钟清场 + 跨会话存档 + 硬杀
                        Suppressor.sweepType(cls277, 1_800_000L);
                        StoreSentinel.persistType(cls277, 1_800_000L);
                        StoreSentinel.persistUuid(target.getUUID(), cls277, 1_800_000L);
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 4: // 次元放逐：丢出世界（跌出底部）+ 硬杀
                        try {
                            target.teleportTo(target.getX(), target.level().getMinBuildHeight() - 32.0D, target.getZ());
                        } catch (Throwable ignored) {
                        }
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 5: { // 概念坍缩/真理矢贯：同型全灭（全维度同 class 一律硬杀）
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        int hit5 = 0;
                        for (net.minecraft.server.level.ServerLevel lv5 : target.level().getServer().getAllLevels()) {
                            try {
                                for (net.minecraft.world.entity.Entity e5 : lv5.getAllEntities()) {
                                    if (e5 != null && e5 != target && e5.getClass() == target.getClass()) {
                                        PanelHealthBreaker.strike(e5);
                                        Suppressor.hardAssault(e5);
                                        hit5++;
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                        if (hit5 > 0) {
                            sp.displayClientMessage(Component.literal(
                                    "§5§l[元设定权柄] §r§8✦ §f同型 §e" + hit5 + " §f只 §7一并坍缩"), false);
                        }
                        break;
                    }
                    case 6: { // 万物刍狗：半径 48 格内非玩家活物一律硬杀
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        int hit6 = 0;
                        java.util.List<net.minecraft.world.entity.LivingEntity> near6 = target.level().getEntitiesOfClass(
                                net.minecraft.world.entity.LivingEntity.class, target.getBoundingBox().inflate(48.0D),
                                e -> e != null && !(e instanceof net.minecraft.world.entity.player.Player) && e.isAlive());
                        for (int i6 = 0; i6 < near6.size() && i6 < 32; i6++) {
                            PanelHealthBreaker.strike(near6.get(i6));
                            Suppressor.hardAssault(near6.get(i6));
                            hit6++;
                        }
                        if (hit6 > 0) {
                            sp.displayClientMessage(Component.literal(
                                    "§5§l[元设定权柄] §r§8✦ §f刍狗 §e" + hit6 + " §f只 §7一并寂灭"), false);
                        }
                        break;
                    }
                    case 7: // 神罚天倾：雷殛 + 硬杀
                        try {
                            BaneCore.hitBolts(target);
                        } catch (Throwable ignored) {
                        }
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 8: // 时序摘除：冻结 30 秒再抹除（从时间线里摘掉它）
                        try {
                            TimeStall.guardFreeze(target, 30_000L);
                        } catch (Throwable ignored) {
                        }
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 9: // 天穹审判：升空 120 格再坠落（维度归零级）
                        try {
                            target.teleportTo(target.getX(), target.getY() + 120.0D, target.getZ());
                            target.setDeltaMovement(0.0D, -8.0D, 0.0D);
                            target.fallDistance = 100.0F;
                        } catch (Throwable ignored) {
                        }
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 10: // 永劫焚烧：点燃 1500 秒 + 硬杀（焚成灰烬）
                        try {
                            target.setRemainingFireTicks(30_000);
                        } catch (Throwable ignored) {
                        }
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 11: // 概念吞噬：四重 debuff + 硬杀（法则在它身上全部作废）
                        try {
                            if (target instanceof net.minecraft.world.entity.LivingEntity le11) {
                                le11.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                                        net.minecraft.world.effect.MobEffects.WITHER, 600, 4));
                                le11.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                                        net.minecraft.world.effect.MobEffects.POISON, 600, 4));
                                le11.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                                        net.minecraft.world.effect.MobEffects.MOVEMENT_SLOWDOWN, 600, 9));
                                le11.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                                        net.minecraft.world.effect.MobEffects.WEAKNESS, 600, 9));
                            }
                        } catch (Throwable ignored) {
                        }
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    case 12: { // 奇点连击：雷殛 ×3 + 硬杀（连环天罚）
                        for (int i12 = 0; i12 < 3; i12++) {
                            try {
                                BaneCore.hitBolts(target);
                            } catch (Throwable ignored) {
                            }
                        }
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    }
                    case 13: // 终极抹杀：全链总攻（存档隔离 1h + 类型清场 1h + 顽固清扫 + 焚烧 + 硬杀）
                        try {
                            StoreSentinel.persistUuid(target.getUUID(), cls277, 3_600_000L);
                            StoreSentinel.persistType(cls277, 3_600_000L);
                            Suppressor.sweepType(cls277, 3_600_000L);
                            Suppressor.scrubStubborn(target, -1.0F);
                            target.setRemainingFireTicks(30_000);
                        } catch (Throwable ignored) {
                        }
                        PanelHealthBreaker.strike(target);
                        Suppressor.hardAssault(target);
                        break;
                    default: // 1=总攻
                        PanelHealthBreaker.strike(target);
                        break;
                }
            } catch (Throwable ignored) {
            }
            String tail = TAILS[rnd.nextInt(TAILS.length)];
            sp.displayClientMessage(Component.literal(
                    "§5§l[元设定权柄] §r§8✦ §d§l" + verb + " §8· §f" + name
                            + " §7的概念被彻底 §c抹消 §8— §7" + tail + "§8，§f因果 §7已 §c断绝§8。"), false);
        } catch (Throwable ignored) {
        }
    }
}