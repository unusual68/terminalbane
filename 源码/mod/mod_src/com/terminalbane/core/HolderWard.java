package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【车45EH · 修598】**持剑神躯**（参照 Source of Annihilation / 全知之刃的 {@code ProtectList} 护体思路）。
 *
 * <p>对「身上带着元设定权柄（含背包；另外保留 10 秒宽限）」的玩家，在**读取层 / 移除层**加固：
 * <ul>
 *   <li><b>读取锚定</b>（{@code holderWardRead}）：{@code getHealth()} 读作 ≥1；{@code isAlive()}=true；
 *       {@code isDeadOrDying()}=false；死亡计时恒 0；</li>
 *   <li><b>移除闸</b>（{@code holderWardNoRemove}）：{@code setRemoved} / {@code setLevelCallback} 一律取消
 *       （正常死亡 {@code KILLED} 仍放行）；</li>
 *   <li><b>硬免疫</b>（{@code holderWardInvuln}）：{@code isInvulnerableTo()}=true（连 /kill 类也免疫；虚空仍放行）。</li>
 * </ul>
 *
 * <p>全部只在「玩家 + 防御总开关开 + 带剑（含 10 秒宽限） + 神躯总开关开 + 对应子开关开」时生效；
 * 其它实体一律不动。挂钩在 {@code LivingSemanticsMixin} / {@code LivingEntityTickGateMixin} /
 * {@code HolderWardEntityMixin} 三处。
 */
public final class HolderWard {

    private HolderWard() {
    }

    /** 总判定：玩家 + 防御总开关 + 带剑（含 10 秒宽限） + 神躯总开关。 */
    /** 【修626-AU · 3】"最近持剑"记忆：uuid → 最后一次处于金身状态的时刻。 */
    /** 【修806】守卫容器：清空等于所有人立刻失去免死宽限。 */
    /**
     * 【修1014】裸装假玩家：**只有"仍然空手"时才不吃金身**。
     *
     * <p>病根：修844/849 用 `if (EntityRole.isBare(e)) return false;` 把所有裸靶一律排除，
     * 而 UI 与 `/tbk fake bare` 的回执一直写着"往他背包里放剑才会开始有护体"——
     * 11-29 10:39 局用户按提示放进 `terminalbane:bane_sword`，护体仍然没开、假人被打没：
     * 那句 early-return 在 `isOurs && hasSword` 分支**之前**就把它挡掉了。
     *
     * <p>现在：裸装 + **我方剑在背包** ⇒ 不再按"裸装"排除，走正常持剑判据；
     * 空手 ⇒ 依旧不吃金身（保留"放剑才有防御"的测试语义）。
     */
    private static boolean bareWithoutSword(Entity e) {
        try {
            if (!EntityRole.isBare(e)) {
                return false;
            }
            // 【修1026 · M4】"背包里此刻有剑"升级为"已武装"（此刻有剑 OR 最近持剑在宽限期内）：
            //   对手清包/换 DeathInventory 后紧接一刀不再让这一层 silent fail-open。
            if (e instanceof Player p && FakeHolderSpawner.isOurs(p)
                    && FakeHolderSwordWard.armedForBare(p, DefenseSeal.wardHoldGraceMs())) {
                // 【修1014】一次性留证：从这一帧起，裸靶开始吃持剑金身
                if (WARD_ANNOUNCED.add(p.getUUID())) {
                    GuardEvents.reportThrottled("bareWardOn:" + p.getUUID(),
                            "§5[元设定权柄] §e【修1014】裸靶 " + p.getName().getString()
                                    + " 背包里检测到 terminalbane:bane_sword ⇒ 持剑金身**已生效**");
                    ActionLedger.record("bareWardOn", p.getName().getString() + " 带剑护体生效");
                }
                return false;   // 带我方剑 ⇒ 允许护体
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("HolderWard.bareWithoutSword", t);
            return true;        // 判不了 ⇒ 保持旧行为（别把裸靶变成打不动的）
        }
    }

    /** 【修1014】"裸靶带剑护体已生效"一次性留证。 */
    private static final com.terminalbane.core.CanonicalSet WARD_ANNOUNCED = new com.terminalbane.core.CanonicalSet();

    /** 【2026-12-18 · 外部模组对照】名单护体模式是否开启（Permanent Defense）。
     *  【修1282】名单为空时不算开启：空名单只会把所有人判成"无护体"，
     *  把持剑护体整体关掉（实机：名单模式=true + 名单空 ⇒ 持剑仍被超级史蒂夫打死）。
     *  回落旧行为：按持有我方剑判定。 */
    public static boolean whitelistActive() {
        try {
            if (!BaneConfig.defenseWhitelistMode) {
                return false;
            }
            String list = BaneConfig.defenseWhitelist;
            return list != null && !list.trim().isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    // 一次发布原串和精确匹配集合；只保存最近一份配置，不缓存玩家或判定结果。
    private record Whitelist(String source, java.util.Set<String> names) {}
    private static volatile Whitelist parsedWhitelist;

    private static boolean listed(String list, String name) {
        Whitelist current = parsedWhitelist;
        if (current == null || !list.equals(current.source)) {
            java.util.Set<String> names = new java.util.HashSet<>();
            for (String token : list.split("[,;\\n\\r\\s]+")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty()) names.add(trimmed);
            }
            current = new Whitelist(list, java.util.Set.copyOf(names));
            parsedWhitelist = current;
        }
        return current.names.contains(name);
    }

    /** 名单内玩家名（外部模组 Permanent Defense 的 IO10000 名单同款）。 */
    public static boolean whitelistContains(Player p) {
        try {
            if (p == null) {
                return false;
            }
            String list = BaneConfig.defenseWhitelist;
            if (list == null || list.trim().isEmpty()) {
                return false;
            }
            String name;
            try {
                name = p.getGameProfile().getName();
            } catch (Throwable ignored) {
                name = p.getName().getString();
            }
            if (name == null) {
                return false;
            }
            return listed(list, name);
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【2026-12-18 · 外部模组对照】非玩家生物持剑防御（外部模组 isDef 对 Mob/ArmorStand 持剑者返回 true）。 */
    public static boolean mobSwordWard(Entity e) {
        try {
            if (e == null || e instanceof Player) {
                return false;
            }
            if (!(e instanceof net.minecraft.world.entity.Mob)
                    && !(e instanceof net.minecraft.world.entity.decoration.ArmorStand)) {
                return false;
            }
            if (!(e instanceof net.minecraft.world.entity.LivingEntity le)) {
                return false;
            }
            if (FakeHolderSpawner.removing() && FakeHolderSpawner.isOurs(e)) {
                return false;
            }
            if (ModeGate.noIntervention() || !DefensePolicy.enabled()) {
                return false;
            }
            if (DefenseSeal.safeMode() || DefenseSeal.labMode()) {
                return false;
            }
            if (le.isSpectator() || le.level() == null) {
                return false;
            }
            net.minecraft.world.item.Item sw = BaneGuard.swordItem();
            if (sw == null) {
                return false;
            }
            return le.getMainHandItem().is(sw);
        } catch (Throwable t) {
            return false;
        }
    }

    /** HookBridge 反射入口（保持 HookBridge 只依赖 java.*；返回读层/免死是否护体）。 */
    public static boolean hookWard(Object obj) {
        try {
            if (!(obj instanceof Entity e)) {
                return false;
            }
            return swordWardActive(e) || mobSwordWard(e);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final GuardedMap<java.util.UUID, Long> LAST_HOLD =
            new GuardedMap<java.util.UUID, Long>();

    /** 【修626-AU · 3】**死亡免疫判定**：当前金身 或 **刚刚（默认 5 秒内）还持有剑**。
     *  <p>治"换手/开背包/切物品"那零点几秒的裸奔窗口 —— 免伤仍按持剑判定，但**免死**放宽到宽限期。 */
    public static boolean deathActive(Entity e) {
        if (FakeHolderSpawner.removing() && FakeHolderSpawner.isOurs(e)) return false;
        // 【修844】同上：裸装假玩家该能被打死
        if (bareWithoutSword(e)) return false;
        if (e instanceof Player && PlayerLifecycleCoordinator.allowDeathProgress(e)) return false;
        // 【修652】持剑宽限只补换手空窗，不能在用户关掉总闸后继续免死。
        if (ModeGate.noIntervention() || (e instanceof Player p && !DefensePolicy.enabled())) {
            return false;
        }
        // 【2026-12-16】修899 的“击杀失败 60 秒加护”只覆盖带我方剑体系的人：
        //   旧实现放在方法最前且不看实体 ⇒ 任何实体（含怪/第三方/裸装玩家）都被判死亡免伤，
        //   LivingEntityTickGateMixin 随后把每个生物每 tick 的 deathTime 压回 0（全场 60 秒杀不死）。
        if (e instanceof Player pBoost && DefenseBoost.active() && boostCovers(pBoost)) {
            return true;
        }
        try {
            // 【2026-12-18 · 外部模组对照】非玩家持剑生物（Mob/ArmorStand）的剑防御
            if (mobSwordWard(e)) {
                return true;
            }
            // 护盾档允许真实掉血，但死亡闸仍接管最终致死；受击金额由 SwordShield 结算。
            if (structuralActive(e) || companion(e)) {
                return true;
            }
            if (!(e instanceof Player p)) {
                return false;
            }
            // 【2026-12-18 · 外部模组对照】名单护体开启：只按名单判定（不回落魂绑/宽限）
            if (whitelistActive()) {
                return whitelistContains(p);
            }
            // 【修827】我方假玩家：**背包里带剑也算金身**（用来测"空手出场→放剑→有防御"）
            //   只对 isOurs 的假玩家生效，真人仍按手上持剑判定。
            if (FakeHolderSpawner.isOurs(p)
                    && FakeHolderSwordWard.armedForBare(p, DefenseSeal.wardHoldGraceMs())) {
                return true;
            }
            // 【修685】魂绑：本局曾拥有过我方剑 ⇒ 夺剑/换背包之后死亡免疫仍在
            //   （与 BaneGuard.protectedNow 同一判据；两处必须同时成立才放行死亡，
            //    只补一处等于没补 —— 见 PlayerLifecyclePolicy.shouldBlockDeath 的 hasPact && protectedNow）
            // 【修790】判据收敛到 WardPolicy（行为等价：魂绑 或 最近持剑在宽限内）
            return WardPolicy.decide(SwordSoulbound.isBound(p.getUUID()),
                    LAST_HOLD.get(p.getUUID()), TrustedClock.monoMillis(),
                    DefenseSeal.wardHoldGraceMs());
        } catch (Throwable t) {
            // 【修626-AY · F3】★失败即保守★：判定异常时**保持保护**（旧行为 return false ⇒ 金身被判"没生效"，
            //   保护静默消失 = fail-open，是个洞）。同时记账，便于发现异常来源。
            try {
                SilentWatch.note("HolderWard.failclosed", t);
                ActionLedger.record("wardFailClosed", "金身判定异常 ⇒ 保守判为生效：" + t);
            } catch (Throwable ignored) {
            }
            return true;
        }
    }

    /** 【2026-12-16】加护覆盖对象：带我方剑体系（持剑/剑契/魂绑）的真人；不覆盖怪物/对手/裸装玩家。 */
    public static boolean boostCovers(Entity e) {
        try {
            if (!(e instanceof Player p)) return false;
            if (OwnedFakePlayer.isOwnInstance(p) || FakeHolderSpawner.isOurs(p)) return false;
            return BaneGuard.holding(p) || SwordPact.active(p) || SwordSoulbound.isBound(p.getUUID());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 结构层：玩家 + 防御总开关 + 神躯 + 当前受保护（持剑/剑契/宽限）。与 damageMode 无关。 */
    public static boolean structuralActive(Entity e) {
        if (FakeHolderSpawner.removing() && FakeHolderSpawner.isOurs(e)) return false;
        // 【修849】裸装假玩家不吃结构神躯：否则 /kill、移除闸都会把它护住 ⇒ 杀不死
        if (bareWithoutSword(e)) return false;
        if (e instanceof Player && PlayerLifecycleCoordinator.allowDeathProgress(e)) return false;
        try {
            // 【修663】**假玩家神躯**：与档位（damageMode）/是否持剑**解耦**。
            //   2026-11-04 实机：假玩家手里那把剑会被对手换掉（同局 假剑占位=43），
            //   一旦判据还挂在 holding 上，保护就静默消失 —— 假玩家"看着无敌，其实裸奔"。
            if (FakeHolderWard.active(e)) {
                try {
                    if (e instanceof Player p663) {
                        LAST_HOLD.put(p663.getUUID(), Long.valueOf(TrustedClock.monoMillis()));
                    }
                } catch (Throwable ignored) {
                    /* 允许：只用于"最近持剑"宽限记账，写不进去不影响本次判定 */
                }
                return true;
            }
            if (!(e instanceof Player p)) {
                if (mobSwordWard(e)) {
                    return true;
                }
                return false;
            }
            if (!DefenseSeal.defenseEnabled() || !DefenseSeal.holderWard()) {
                return false;
            }
            boolean on = BaneGuard.protectedNow(p);
            if (on) {
                try {
                    LAST_HOLD.put(p.getUUID(), Long.valueOf(TrustedClock.monoMillis()));
                } catch (Throwable ignored) {
                }
            }
            return on;
        } catch (Throwable t) {
            try {
                SilentWatch.note("HolderWard.failclosed", t);
                ActionLedger.record("wardFailClosed", "神躯结构判定异常 ⇒ 保守判为生效：" + t);
            } catch (Throwable ignored) {
            }
            return true;
        }
    }

    /**
     * 【修726】"剑防御"的无条件判定：玩家 + 防御总闸 + 神躯总闸 + 当前/曾持有我方剑。
     * 不再看 damageMode、holderWardInvuln/Read/NoRemove 这些子开关（子开关只影响旁观档说明，
     * 不能成为模组绕过路径）。用户要关就关总闸；关子开关不再让剑防御裸奔。
     */
    public static boolean swordWardActive(Entity e) {
        try {
            if (!(e instanceof Player p)) {
                return false;
            }
            if (FakeHolderSpawner.removing() || PlayerLifecycleCoordinator.allowDeathProgress(e)) {
                return false;
            }
            if (!DefenseSeal.defenseEnabled() || !DefenseSeal.holderWard()) {
                return false;
            }
            // 安全/实验模式是用户显式停机，不是模组绕过路径。
            if (DefenseSeal.safeMode() || DefenseSeal.labMode()) {
                return false;
            }
            // 持剑时直接算；盾破脆弱期也仍算（否则护盾档又开一个洞）。
            if (whitelistActive()) {
                return whitelistContains(p);
            }
            return BaneGuard.holding(p) || BaneGuard.protectedNow(p);
        } catch (Throwable t) {
            SilentWatch.note("HolderWard.swordWardActive", t);
            return true; // 判据异常按保护（fail-closed）
        }
    }

    /** 硬免疫/读取锚定的总判定：只有金身档（damageMode=0）才启用；保留旧语义供 WardDeathGuard 使用。 */
    public static boolean active(Entity e) {
        return (structuralActive(e) && DefenseSeal.damageMode() == 0) || mobSwordWard(e);
    }

    /**
     * 【修667 · 2026-11-08】**"它是我方持剑者"——与档位无关的那一个**。
     *
     * <p>为什么必须单独有一个：{@link #readActive} 只在**金身档**（{@code damageMode==0}）为真
     * （护盾档要给真人看真实掉血，所以它是关的）。但「清死亡物品 / 拦掉包 / 拦清包」这些判据要问的
     * 不是"要不要粉饰血量"，而是"这人是不是我带剑的我方玩家" —— 它们原来都写成 readActive，
     * 于是在**护盾档（本局 damageMode=1）整条静默不跑**：
     * 2026-11-08 00:43 局 {@code 死亡物品自动清=0 格}，对手模组的死亡物品留在背包里反复触发。
     */
    public static boolean wardedNow(Entity e) {
        try {
            return readActive(e) || deathActive(e);
        } catch (Throwable t) {
            SilentWatch.note("HolderWard.wardedNow", t);
            return false;
        }
    }

    /** 读取层是否生效（玩家神躯；【车45EM】含傀儡/宠物轻神躯外扩）。 */
    public static boolean readActive(Entity e) {
        if (FakeHolderSpawner.removing() && FakeHolderSpawner.isOurs(e)) return false;
        // 【修844】裸装假玩家不吃神躯：否则"出场零防御"的假人打不死，测防御没法验
        if (bareWithoutSword(e)) return false;
        if (e instanceof Player && PlayerLifecycleCoordinator.allowDeathProgress(e)) return false;
        // 【2026-12-18 · 外部模组对照】非玩家持剑生物：档位无关的读取锚定
        if (mobSwordWard(e)) return true;
        if (structuralActive(e)) {
            // 【修726】真人剑防御：读取锚定不再看档位/子开关；否则模组切护盾档就能看到真实血量并判死。
            if (swordWardActive(e)) {
                return true;
            }
            // 护盾档要让玩家看到真实掉血，读取锚定只在金身档启用；移除闸不受此限制。
            return DefenseSeal.holderWardRead() && DefenseSeal.damageMode() == 0;
        }
        return companion(e);
    }

    /** 移除层是否生效（玩家神躯；【车45EM】含傀儡/宠物轻神躯外扩）。 */
    public static boolean noRemoveActive(Entity e) {
        if (FakeHolderSpawner.removing() && FakeHolderSpawner.isOurs(e)) return false;
        // 【修849】同上：裸装假玩家该能被移除
        if (bareWithoutSword(e)) return false;
        // 【2026-12-18 · 外部模组对照】非玩家持剑生物：移除闸
        if (mobSwordWard(e)) return true;
        if (structuralActive(e)) {
            // 【修726】真人剑防御：移除闸不再看 holderWardNoRemove 子开关。
            if (swordWardActive(e)) {
                return true;
            }
            // 【P0-1】移除闸与硬免疫解耦：护盾档也要拦住第三方结构性摘除。
            return DefenseSeal.holderWardNoRemove();
        }
        return companion(e);
    }

    /**
     * 【车45EM ·修602 / 修605】傀儡/宠物**轻神躯**（默认开；【修605】含剑御傀儡）：读取层＋移除层外扩。
     * <p>载体：被驯服的宠物（{@code TamableAnimal} 已驯服，狼/猫/鹦鹉等）；剑御傀儡暂无独立载体，
     * 先覆盖宠物。只做「读取锚定＋移除闸」，**不做硬免疫**（轻档）。
     */
    /** 【修608 · 同伴防删】剑御傀儡专闸：**全理由不可移除**（含 KILLED）；逃生闸＝{@code puppetWard} 关。 */
    public static boolean puppetLock(Entity e) {
        try {
            if (!BaneConfig.puppetWard || e == null) {
                return false;
            }
            // 【接手轮 · 复核 P1-4】同上：这里的返回值直接决定"是否施以神躯保护"
            if (e.getClass().getName().startsWith("com.terminalbane.entity.SwordWarden")
                    && com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass())) {
                return true;
            }
            // 【2026-12-14】剑御靶子（TestDummy 开 dummySwordWard）也享受全理由移除闸：
            //   参考实现的 existence_eraser/detachStrongLockedEntities 走 setRemoved(DISCARDED/KILLED)，
            //   靶子原本只有 hurt()/die() override，拦不到 setRemoved ⇒ 被直接清除。
            if (dummySwordWardActive(e)) {
                return true;
            }
            return false;
        } catch (Throwable t) {
            // 【修626-AY · F3】★失败即保守★：判定异常时**保持保护**（旧行为 return false ⇒ 金身被判"没生效"，
            //   保护静默消失 = fail-open，是个洞）。同时记账，便于发现异常来源。
            try {
                SilentWatch.note("HolderWard.failclosed", t);
                ActionLedger.record("wardFailClosed", "金身判定异常 ⇒ 保守判为生效：" + t);
            } catch (Throwable ignored) {
            }
            return true;
        }
    }

    /** 【修608】被拦下的同伴移除次数（自证）。 */
    public static final java.util.concurrent.atomic.AtomicLong BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();

    public static void noteBlocked() {
        try {
            BLOCKED.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "同伴闸=拦" + BLOCKED.get() + FakeHolderWard.line();
    }

    /**
     * 【2026-12-14】**底层实体表移除闸**统一判据（EntityLookup/EntityTickList.remove）：
     * 剑御靶子/傀儡无条件守；持剑真玩家也守，但排除良性卸载流程（正常登出/换维度/服停），
     * 以免重演"拦 UNLOADED_WITH_PLAYER 导致登出卡死被踢"的事故。
     */
    public static boolean tableRemoveGuard(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            // 靶子/傀儡：全理由守（含 CHANGED_DIMENSION）。
            if (puppetLock(e) || dummySwordWardActive(e)) {
                return true;
            }
            // 持剑真玩家：swordWardActive 已排除 FakeHolderSpawner.removing() / 死亡进度流程。
            if (!(e instanceof Player) || !swordWardActive(e)) {
                return false;
            }
            // 良性卸载/服停仍放行（与 HolderWardEntityMixin 的良性豁免同口径）。
            java.util.UUID id = e.getUUID();
            if (FakeHolderSpawner.removing()) {
                return false;
            }
            net.minecraft.server.MinecraftServer srv = e.getServer();
            if (srv == null || !srv.isRunning() || srv.isStopped()) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("HolderWard.tableRemoveGuard", t);
            return false;
        }
    }

    /**
     * 【2026-12-14】剑御靶子判定：{@code com.terminalbane.entity.TestDummy} 且已开 {@code dummySwordWard}。
     *
     * <p>把它接入现有的读取层锚定（{@link #readActive}→{@link #companion}）与移除闸
     * （{@link #noRemoveActive}、{@link #puppetLock}），这样剑御靶子自动复用玩家版那套
     * setRemoved/同步数据/读取层 mixin 防护，而不是只在实体类里 override hurt()/die()（那样
     * 被 attack 的 setRemoved/改同步槽绕过）。
     */
    public static boolean dummySwordWardActive(Entity e) {
        try {
            if (e == null || e instanceof Player) {
                return false;
            }
            if (!e.getClass().getName().equals("com.terminalbane.entity.TestDummy")
                    || !ClassOrigin.isSelfClass(e.getClass())) {
                return false;
            }
            try {
                return BaneConfig.class.getField("dummySwordWard").getBoolean(null);
            } catch (Throwable ignored) {
                return false;
            }
        } catch (Throwable t) {
            SilentWatch.note("HolderWard.dummySwordWardActive", t);
            return false;
        }
    }

    public static boolean companion(Entity e) {
        try {
            if (!BaneConfig.puppetWard || e == null || e instanceof Player) {
                return false;
            }
            // 【修605】剑御傀儡：自家傀儡纳入轻神躯（用户指令「把剑御傀儡的防御打开」）——
            //   读取层（血量读≥1/存活/死亡判定）＋移除层（setRemoved/setLevelCallback 闸）；
            //   它自身的七件套（吞攻击/伤害归零/免死/自保数据）继续叠加，两层互补。
            try {
                if (e.getClass().getName().startsWith("com.terminalbane.entity.SwordWarden")
                        && com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass())) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            // 【2026-12-14】剑御靶子纳入轻神躯（读取锚定 + 移除闸），与 SwordWarden 同级。
            if (dummySwordWardActive(e)) {
                return true;
            }
            if (e instanceof net.minecraft.world.entity.TamableAnimal ta) {
                if (!ta.isTame()) {
                    return false;
                }
                // 【接手轮 · 2026-10-17 · 红队加固②】★只保护"原版/我方的"被驯服宠物★
                //   威胁模型：对手可以让自己的实体表现为"被驯服的宠物"⇒ 白嫖我们的轻神躯
                //   （读取锚定＝血量读作≥1、移除闸＝不许被移除）⇒ **我们的盾反过来保护它**。
                //   口径：我方类 ⇒ 保护；原版类 ⇒ 保护（正常宠物）；**第三方类 ⇒ 不保护**（除非显式点名）。
                if (com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass())
                        || com.terminalbane.core.ClassOrigin.isSelfTypeStrict(e.getClass().getName())) {
                    return true;
                }
                // 【审查 P1-6】原版类也要确认主人：只要主人不是"当前被保护的玩家"（或主人未知），
                //   就不该白拿轻神躯（否则敌方玩家的狼/猫/鹦鹉都打不死）。
                try {
                    java.util.UUID owner = ta.getOwnerUUID();
                    if (owner == null) {
                        return false;
                    }
                    net.minecraft.server.MinecraftServer srv = e.getServer();
                    if (srv != null) {
                        net.minecraft.server.level.ServerPlayer sp =
                                srv.getPlayerList().getPlayer(owner);
                        if (sp != null) {
                            return com.terminalbane.core.BaneGuard.protectedNow(sp);   // 只保护"持剑者自己的"宠物
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许：主人读不到 ⇒ 不保护（宁可少保一只） */
                }
                return false;   // 【审查 P1-6】原版类但主人不在保护名单 ⇒ 不保护
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 硬免疫是否生效。 */
    public static boolean invulnActive(Entity e) {
        // 【修663】假玩家的硬免疫**不看档位**：护盾档下 active() 恒 false（那是给真人看的掉血档），
        //   但假玩家的"无敌"是用户显式开关 ⇒ 必须独立生效，否则开关只在金身档有效。
        if (FakeHolderWard.active(e)) {
            return DefenseSeal.holderWardInvuln();
        }
        // 【修726】真人剑防御：持剑/剑契/魂绑/宽限期内无条件免疫，不再看 damageMode 与子开关。
        if (swordWardActive(e)) {
            return true;
        }
        return active(e) && DefenseSeal.holderWardInvuln();
    }
}
