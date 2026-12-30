package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 「元设定权柄」的**防御侧**（第19轮加入，第31轮修37 去针对化重写注释）。
 * <p>
 * 设计原则：**只看"身上有没有带着「元设定权柄」"这一客观状态**，不看对手是谁、也没有任何名字/名单。
 * 观察到的第三方通用套路（仅作设计参考，代码里不对任何具体 mod 做特判）：
 * <ul>
 *   <li>把"防御态"常驻：只要携带某件物品，持有者每秒被托盘式地回满血；</li>
 *   <li>把 {@code getHealth} 之类的结果改写 → 血永远满、看起来杀不死；</li>
 *   <li>把 {@code isRemoved()} 恒置 false → 删不掉。</li>
 * </ul>
 * 本类把"防御"做成靠"身上带着「元设定权柄」（主手/副手/背包任意格）"触发，效果：
 * <ol>
 *   <li>{@code LivingAttackEvent} / {@code LivingHurtEvent} → <b>取消一切伤害</b>
 *       （唯一例外：掉出世界的虚空伤害不挡，免得"卡在虚空里不死"）；</li>
 *   <li>{@code LivingDeathEvent} → <b>取消死亡</b>并把血拉回满；</li>
 *   <li>玩家 tick（每 tick，节流）：<b>回血</b>（每秒约 2 点）、清掉中毒/凋零/饥饿/反胃等负面效果、
 *       {@code fallDistance} 归零（免摔）、{@code remainingFireTicks} 归零（免燃）、
 *       氧气补满（免溺水）；</li>
 *   <li>"防御状态"还会写进 {@code TerminalBaneMod} 的启动日志，方便排查。</li>
 * </ol>
 * 注意：这是**给持有者用的强化**（反制那些"锁血不死/秒杀"的手段），
 * 不想用的话把剑放进箱子即可（判定只在"背包/手上"）。
 */
public final class BaneGuard {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** 回血速度（每 tick 增加值；20 = 每秒 1 点 → 这里 0.5 → 每秒 10 点，类似它的"血恒满"）。 */
    private static final float REGEN_PER_TICK = 0.5F;

    // ------------------------------------------------------------------ 第31轮：硬实力（攻距 / 移速修饰符）
    /** 攻击距离修饰符 id（固定 UUID，避免重复叠加）。 */
    private static final java.util.UUID REACH_ID = java.util.UUID.fromString("6a4f9c1e-2b3d-4e5f-8a7b-0c1d2e3f4a5b");
    /** 移速修饰符 id。 */
    private static final java.util.UUID SPEED_ID = java.util.UUID.fromString("7b5e0d2f-3c4e-5f6a-9b8c-1d2e3f4a5b6c");
    /** 修饰符维护节流计数。 */
    private static int modCounter;

    private static int tickCounter;
    private static boolean loggedOnce;
    /** 【20261226】衔尾反击防递归：完美格挡触发的处决链内不再触发第二次反击。 */
    private static final ThreadLocal<Boolean> RIPOSTE_GUARD = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private BaneGuard() {
    }

    // ================= 【修626-CS20 · 2026-10-12】holding() 热路径优化 =================
    /** 元设定权柄的 Item 引用（懒加载；注册完成后才可用）。 */
    private static volatile net.minecraft.world.item.Item SWORD_ITEM;
    /** 结果缓存：UUID → [时间, 命中(1/0)]。语义等价（`ItemStack.isSameItem` 只比 Item），
     *  但把"每次调用 new ItemStack + 最多 41 次 isSameItem"变成"每 150ms 最多扫一遍"。 */
    private static final java.util.Map<java.util.UUID, long[]> HOLD_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    /** 【D7 · 2026-10-20】150 → 1000ms：命中缓存现在带“背包版本号”，版本没变就直接复用；
     *  只有背包真的变了（拾取/丢弃/换装/容器等事件）才重扫 41 格。 */
    private static final long HOLD_CACHE_MS = 1000L;

    /** 我方剑物品（包级可见：{@link FakeHolderSwordWard} 要按它扫背包）。 */
    static net.minecraft.world.item.Item swordItem() {
        net.minecraft.world.item.Item it = SWORD_ITEM;
        if (it == null) {
            try {
                it = TerminalBaneMod.BANE_SWORD.get();
                SWORD_ITEM = it;
            } catch (Throwable t) {
                return null;   // 允许：注册未完成时拿不到，调用方按"没带剑"处理
            }
        }
        return it;
    }

    /** 与原版 `ItemStack.isSameItem(a,b)` 等价（后者只比 Item），但不分配、不碰 NBT。 */
    private static boolean matchesSword(ItemStack st, net.minecraft.world.item.Item sw) {
        return st != null && st.getItem() == sw;
    }

    /** 身上（主手/副手/背包任意格）是否带着「元设定权柄」。
     *  <p><b>为什么改成带缓存</b>：帧热点采样实证（2026-10-12 23:40 窗口）`BaneGuard.holding:79`
     *  占**客户端 5.8% / 服务端 6.6%** 的采样——因为 `HolderWard.active/readActive/noRemoveActive`
     *  挂在 `getHealth/isAlive/isDeadOrDying/hurt/setHealth/isRemoved` 这些**每帧每实体都调**的方法上，
     *  而每次调用都在 `new ItemStack(...)` + 扫 41 格背包。 */
    public static boolean holding(Player player) {
        if (player == null) {
            return false;
        }
        // 【2026-12-18 · 外部模组对照】名单护体模式：真人只看名单（不要求持剑；与外部模组 Permanent Defense 同款）
        try {
            if (HolderWard.whitelistActive()) {
                return HolderWard.whitelistContains(player);
            }
        } catch (Throwable ignored) {
        }
        try {
            net.minecraft.world.item.Item sw = swordItem();
            if (sw == null) {
                return false;
            }
            java.util.UUID id = player.getUUID();
            long now = TrustedClock.monoMillis();
            // 【D7】版本号没变 + 未过 TTL ⇒ 直接复用上次结果（不再扫 41 格）
            long invVer = InventoryPulse.version(player);
            long[] c = HOLD_CACHE.get(id);
            if (c != null && c.length > 2 && c[2] == invVer && now - c[0] < HOLD_CACHE_MS) {
                return c[1] != 0L;
            }
            boolean hit = matchesSword(player.getMainHandItem(), sw)
                    || matchesSword(player.getOffhandItem(), sw);
            if (!hit) {
                // 背包（含快捷栏 + 护甲 + 副手由 Inventory 自己遍历）
                net.minecraft.world.entity.player.Inventory inv = player.getInventory();
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    if (matchesSword(inv.getItem(i), sw)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (HOLD_CACHE.size() > 64) {
                HOLD_CACHE.clear();          // 有界：换局/多人也不涨
            }
            HOLD_CACHE.put(id, new long[]{now, hit ? 1L : 0L, invVer});
            return hit;
        } catch (Throwable ignored) {
            /* 允许：判定异常按"没带剑"处理（调用方 protectedNow 另有 LAST_SWORD 10 秒宽限） */
        }
        return false;
    }

    /** 执行性防御统一闸；不用于 holding、武器维护或主动攻击判定。 */
    static boolean defenseActive() {
        return DefensePolicy.enabled();
    }

    public static boolean attackTargetAllowed(Player attacker, Entity target) {
        return CombatPolicy.mayAttack(attacker, target);
    }

    // ------------------------------------------------------------------ 伤害 / 死亡

    /** 取消伤害（虚空除外）。
     *  <p>【CR85 · 取长补短】提到 HIGHEST（借鉴通用做法）：先于大多数普通订阅者跑，避免被别人的
     *  “先取消/先改金额”抢在前面；同优先级时仍由注册顺序决定。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void onAttack(LivingAttackEvent event) {
        try {
            BusFreeWard.noteBusHandled(BusFreeWard.STAGE_ATTACK);
            com.terminalbane.core.EventUncancel.restore(event, event.getEntity(), "attack");
            // 【P1 · 2026-10-19 · 对照模式】剑当普通武器：不取消伤害、不反杀、不断言金身
            // 【2026-10-20】安全模式：零干预。
            if (DefenseSeal.labMode() || DefenseSeal.safeMode()) {
                return;
            }
            // 【第32轮修154】攻击者账本（无论持剑与否都记；情报向）
            try {
                if (BaneConfig.attackerLedger && event.getEntity() instanceof Player) {
                    net.minecraft.world.entity.Entity atk154 = event.getSource().getEntity();
                    if (atk154 != null) {
                        AttackerLedger.record(atk154);
                    }
                }
            } catch (Throwable ignored) {
            }
            // 账本属于纯观测，关闭防御仍保留；从格挡开始才是执行性防御。
            if (!defenseActive()) {
                return;
            }
            if (!(event.getEntity() instanceof Player player)) {
                // 【2026-12-18 · 外部模组对照】非玩家持剑生物（Mob/ArmorStand）：免伤
                if (HolderWard.mobSwordWard(event.getEntity())) {
                    event.setCanceled(true);
                    DefenseHeartbeat.beatDamage("mobAttack");
                }
                return;
            }
            // Parry and hit blocking share the same defense decision.
            CombatPolicy.Decision attackDecision = CombatPolicy.decide(
                    player, CombatPolicy.Intent.DEFEND_DAMAGE, player);
            if (attackDecision == CombatPolicy.Decision.SHIELD
                    || attackDecision == CombatPolicy.Decision.IMMUNE) {
                if (trySwordParry(event, player)) return;
            }
            if (attackDecision == CombatPolicy.Decision.ALLOW
                    || attackDecision == CombatPolicy.Decision.OBSERVE) return;
            // 【P0-2026-10-30 实机 · 关键位置】**虚空必须在 `protectedNow` 之前判**。
            //   本局 `3itfrc掉出了这个世界`：上一版我把这段放在 `if (!protectedNow) return;` 之后，
            //   而护盾档(mode1)无持剑时 protectedNow 恒 false ⇒ 整段永远执行不到（子审计已指出）。
            //   虚空是"掉出世界即死"的结构性风险，只该受"防御总闸/模式"约束，不该受持剑状态约束。
            if (event.getSource().is(net.minecraft.world.damagesource.DamageTypes.FELL_OUT_OF_WORLD)
                    && defenseActive() && !player.isSpectator()) {
                boolean keepFalling = BaneConfig.voidDescent && holding(player);
                // 【修1143 · v59】"不要虚空拉回了"：无剑玩家不再吞掉掉出世界伤害 ⇒ 正常死亡。
                //   持剑金身仍 cancel（keepFalling），符合"有剑才有金身档"。
                if (BaneConfig.voidNoRescue && !holding(player)) {
                    return; // 不取消 ⇒ 原版虚空伤害照常结算死亡
                }
                event.setCanceled(true);
                if (!keepFalling && !BaneConfig.voidNoRescue) {
                    rescueFromVoid(player);
                }
                DefenseHeartbeat.beatDamage("void");
                GuardEvents.reportThrottled("voidguard2026",
                        "虚空保护：已拦下掉出世界伤害（持剑=" + holding(player)
                                + "，拉回=" + (!keepFalling && !BaneConfig.voidNoRescue) + "）");
                return;
            }
            if (!protectedNow(player)) {
                return;
            }
            // 【D2】护盾档：不在事件层整段取消，交给 onHurt 的护盾池结算（破盾后才真正掉血）
            if (DefenseSeal.damageMode() == 1) {
                return;
            }
            // 【D2】关闭档：只保留攻击者账本，不做任何取消
            if (DefenseSeal.damageMode() == 2) {
                return;
            }
            event.setCanceled(true);
            DefenseHeartbeat.beatDamage("attack");
            if (!loggedOnce) {
                loggedOnce = true;
                LOG.info("[TerminalBane] 「元设定权柄」防御生效：带着剑时免疫伤害（含秒杀/穿透类）。");
            }
            // 第31轮修3：碰剑者死（反杀攻击者）
            reflectKill(event.getSource(), player);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【第32轮修135】通用做法Guard 的「防砍」：
     * 时序删去举剑中被**正面**攻击时——① 取消伤害（挡下）；② 演出（格挡音 + 横扫粒子 + 挥手，
     * 挥手包会驱动第一人称的「弹刀」动画）；③ 把攻击者「停住」（普通 1.5 秒 / 完美 3 秒，
     * 完美还会给玩家 1 秒无敌）。
     * <p>「完美」窗口 = 进入时序删去后的 0.6 秒内被砍（比照它的 just 帧窗口）。
     *
     * @return true = 已格挡（调用方直接返回，不再走后面的免疫 / 反杀逻辑）
     */
    public static boolean trySwordParry(LivingAttackEvent event, Player player) {
        try {
            if (!defenseActive() || !DefenseSeal.swordParry() || !TimeStall.isActive()) {
                return false;
            }
            net.minecraft.world.damagesource.DamageSource source = event.getSource();
            // 虚空 / 穿透无敌类（如 /kill）：不挡，交给原逻辑与安全阀。
            if (source.is(net.minecraft.world.damagesource.DamageTypes.FELL_OUT_OF_WORLD)
                    || source.is(net.minecraft.tags.DamageTypeTags.BYPASSES_INVULNERABILITY)) {
                return false;
            }
            // 明显从背后袭来的重击：挡不住（比照它的 isInsideGuardableRange，只防正面）。
            try {
                net.minecraft.world.phys.Vec3 sPos = source.getSourcePosition();
                if (sPos != null) {
                    net.minecraft.world.phys.Vec3 view = player.getViewVector(1.0F);
                    net.minecraft.world.phys.Vec3 toAtk = sPos.subtract(player.position());
                    double len = Math.sqrt(toAtk.x * toAtk.x + toAtk.z * toAtk.z);
                    if (len > 1.0E-4D) {
                        double dot = (toAtk.x * view.x + toAtk.z * view.z) / len;
                        if (dot < -0.5D) {
                            return false;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            long now = TrustedClock.monoMillis();
            boolean just = (now - TimeStall.sessionStart())
                    <= (long) (Math.max(0.1D, DefenseSeal.swordParryJustSeconds()) * 1000.0D);
            // ① 挡下
            event.setCanceled(true);
            // ② 把攻击者「停住」（时序删去主题的「弹反」）
            Entity atk = source.getEntity();
            Entity direct = source.getDirectEntity();
            long freezeMs = (long) (Math.max(0.5D, BaneConfig.swordParryFreezeSeconds) * 1000.0D);
            if (just) {
                freezeMs *= 2L;
                player.invulnerableTime = Math.max(player.invulnerableTime, 20); // 完美：1 秒无敌
            }
            TimeStall.guardFreeze(atk, freezeMs);
            TimeStall.guardFreeze(direct, freezeMs);
            // 【第32轮修137】"完全抄"补全：格挡 = 弹反 —— 近战/射手的攻击者 → 劈一道雷电；投射物 → 弹掉。
            try {
                if (atk instanceof net.minecraft.world.entity.LivingEntity livingAtk
                        && !(livingAtk instanceof Player)) {
                    BaneCore.hitBolts(livingAtk);
                }
            } catch (Throwable ignored) {
            }
            try {
                if (direct instanceof net.minecraft.world.entity.projectile.Projectile proj) {
                    proj.discard(); // 弹掉（箭 / 火球 / 三叉戟等）
                }
            } catch (Throwable ignored) {
            }
            // 【20261226】衔尾反击：完美格挡（just）后，对 16 格内的非玩家攻击者立即发动一次处决链。
            if (just) {
                tryRiposte(player, atk != null ? atk : direct);
            }
            // ③ 演出：音效 + 横扫粒子 + 挥手（挥手包 → 第一人称「弹刀」动画）
            if (player.level() instanceof ServerLevel server) {
                double px = player.getX();
                double py = player.getY() + player.getEyeHeight() * 0.75D;
                double pz = player.getZ();
                net.minecraft.world.phys.Vec3 look = player.getViewVector(1.0F);
                double fx = px + look.x * 1.1D;
                double fy = py + look.y * 0.3D;
                double fz = pz + look.z * 1.1D;
                server.sendParticles(net.minecraft.core.particles.ParticleTypes.SWEEP_ATTACK,
                        fx, fy, fz, just ? 3 : 1, 0.15D, 0.15D, 0.15D, 0.0D);
                if (just) {
                    server.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT,
                            fx, fy, fz, 10, 0.3D, 0.3D, 0.3D, 0.2D);
                }
                server.playSound(null, px, py, pz, net.minecraft.sounds.SoundEvents.SHIELD_BLOCK,
                        net.minecraft.sounds.SoundSource.PLAYERS, 1.0F, just ? 1.6F : 1.0F);
            }
            player.swing(net.minecraft.world.InteractionHand.MAIN_HAND, true);
            // ④ 聊天栏提示（保留 1 位小数的秒数）
            Entity display = atk != null ? atk : direct;
            String who = display != null ? display.getDisplayName().getString() : "袭击者";
            String secs = String.valueOf(Math.round(freezeMs / 100.0D) / 10.0D);
            player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    just ? "§d§l[元设定权柄] §r§f★ §d衔尾裁决§f！§7「§f" + who + "§7」被停住 §b" + secs + "§7秒"
                            : "§b§l[元设定权柄] §r§f⛨规则剥离！§7「§f" + who + "§7」被停住 §b" + secs + "§7秒"), false);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【20261226 · 衔尾反击】完美格挡后的主动反击。
     * <ul>
     *   <li>只对 16 格内、非玩家、非我方/非自己的 LivingEntity 攻击者发动；</li>
     *   <li>直接复用 {@link BaneCore#execute} 的完整准入/处决/事务/复核链，不另写一套伤害；</li>
     *   <li>线程重入闸：反击链内不再触发第二次反击；击杀失败不抛出、不影响本次格挡。</li>
     * </ul>
     */
    private static void tryRiposte(Player player, Entity attacker) {
        try {
            if (!BaneConfig.swordParryRiposte || player == null || attacker == null) {
                return;
            }
            if (!(attacker instanceof LivingEntity living) || attacker instanceof Player) {
                return;
            }
            if (attacker == player || BaneCore.isSelfAttack(attacker, player)
                    || com.terminalbane.core.EntityRole.isOurs(attacker)) {
                return;
            }
            if (!living.isAlive() || !BaneCore.stillInLevel(living)) {
                return;
            }
            if (player.distanceToSqr(attacker) > 256.0D) {
                return;
            }
            if (Boolean.TRUE.equals(RIPOSTE_GUARD.get())) {
                return;
            }
            RIPOSTE_GUARD.set(Boolean.TRUE);
            try {
                boolean ok = BaneCore.execute(living, player);
                GuardEvents.reportThrottled("parryRiposte:" + living.getUUID(),
                        "[20261226 衔尾反击] 完美格挡后反击 " + living.getClass().getSimpleName()
                                + "｜结果=" + (ok ? "已进入处决链" : "处决链未处理")
                                + "｜目标=" + living.getName().getString());
                try {
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                            "§d§l[元设定权柄] §r§f衔尾反击 ⇒ §e已对「" + living.getDisplayName().getString()
                                    + "」发动处决"), true);
                } catch (Throwable ignored) {
                    /* 允许：提示失败不影响反击 */
                }
            } finally {
                RIPOSTE_GUARD.set(Boolean.FALSE);
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneGuard.tryRiposte", t);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true) // 【CR85】同 onAttack：先手判定
    public static void onHurt(LivingHurtEvent event) {
        try {
            BusFreeWard.noteBusHandled(BusFreeWard.STAGE_HURT);
            com.terminalbane.core.EventUncancel.restore(event, event.getEntity(), "hurt");
            // 执行闸覆盖免伤、反杀与下方 HitCounter 后备反制。
            if (!defenseActive()) return;
            if (!(event.getEntity() instanceof Player player)) {
                // 【2026-12-18 · 外部模组对照】非玩家持剑生物（Mob/ArmorStand）：免伤
                if (HolderWard.mobSwordWard(event.getEntity())) {
                    event.setCanceled(true);
                    DefenseHeartbeat.beatDamage("mobHurt");
                }
                return;
            }
            CombatPolicy.Decision damageDecision = CombatPolicy.decide(
                    player, CombatPolicy.Intent.DEFEND_DAMAGE, player);
            if (damageDecision == CombatPolicy.Decision.ALLOW
                    || damageDecision == CombatPolicy.Decision.OBSERVE) return;
            // 【P0-2026-10-30 实机】**虚空在 protectedNow 之前判**（与 onAttack 同口径）。
            if (event.getEntity() instanceof Player pv
                    && event.getSource().is(net.minecraft.world.damagesource.DamageTypes.FELL_OUT_OF_WORLD)
                    && defenseActive() && !pv.isSpectator()) {
                boolean keepFalling = BaneConfig.voidDescent && holding(pv);
                // 【修1143 · v59】无剑玩家不再吞虚空伤害 ⇒ 正常死亡（有剑金身仍 cancel）。
                if (BaneConfig.voidNoRescue && !holding(pv)) {
                    return;
                }
                event.setCanceled(true);
                if (!keepFalling && !BaneConfig.voidNoRescue) {
                    rescueFromVoid(pv);
                }
                DefenseHeartbeat.beatDamage("void");
                GuardEvents.reportThrottled("voidguard2026h",
                        "虚空保护(hurt)：已拦下掉出世界伤害（持剑=" + holding(pv) + "）");
                return;
            }
            if (protectedNow(player)) {
                if (event.getSource().is(net.minecraft.world.damagesource.DamageTypes.FELL_OUT_OF_WORLD)) {
                    if (BaneConfig.voidDescent && holding(player)) {
                        // 【修276】虚空下坠不死：吞掉虚空伤害（金身），但绝不拉回
                        event.setCanceled(true);
                        return;
                    }
                    // 【修1143 · v59】无剑玩家 + 禁止拉回 ⇒ 不吞虚空伤害，正常死亡。
                    if (BaneConfig.voidNoRescue && !holding(player)) {
                        return;
                    }
                    // 【第32轮修187】虚空保护（双保险）：取消 + 拉回
                    event.setCanceled(true);
                    rescueFromVoid(player);
                } else {
                    // 【P2 · 2026-10-20】护盾池改到 LivingDamageEvent（护甲/抗性之后）结算：
                    //   这里只放行，不再用“减伤前金额”吸池，避免多扣。
                    if (DefenseSeal.damageMode() == 1) {
                        return;
                    }
                    if (DefenseSeal.damageMode() == 2) {
                        return;
                    }
                    event.setCanceled(true);
                    DefenseHeartbeat.beatDamage("hurt");
                    // 第31轮修3：碰剑者死（反杀攻击者）
                    reflectKill(event.getSource(), player);
                    // 【第32轮修153】公理改写回击：护盾激活期被攻击 → 攻击者被雷劈 + 击退
                    if (SwordTech.stormShieldActive(player)) {
                        try {
                            if (event.getSource().getEntity() instanceof net.minecraft.world.entity.LivingEntity src) {
                                BaneCore.hitBolts(src);
                                src.knockback(1.2D, player.getX() - src.getX(), player.getZ() - src.getZ());
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 【车45EM ·修602】受击自动反制：谁打你 ⇒ 轻拆甲（短窗）＋「建议点名·受击反制」（默认只建议）
        try {
            com.terminalbane.core.HitCounter.onHurt(event);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【P2 · 2026-10-20】**护盾池按最终伤害结算**。
     *
     * <p>为什么不在 {@code LivingHurtEvent}：那是减伤/护甲之前，金额偏大 ⇒ 240 点的池会被多扣，
     * 玩家体感“护盾怎么这么快就破了”。{@code LivingDamageEvent} 在减伤之后、真正扣血之前，
     * 用它吸池才是“这一刀实际打掉多少”的口径。
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true) // 【CR85】护盾池先于普通减伤/扣血订阅者
    public static void onLivingDamage(net.minecraftforge.event.entity.living.LivingDamageEvent event) {
        try {
            BusFreeWard.noteBusHandled(BusFreeWard.STAGE_DAMAGE);
            com.terminalbane.core.EventUncancel.restore(event, event.getEntity(), "damage");
            if (!defenseActive()) return;
            if (!(event.getEntity() instanceof Player player)) {
                // 【2026-12-18 · 外部模组对照】非玩家持剑生物（Mob/ArmorStand）：免伤
                if (HolderWard.mobSwordWard(event.getEntity())) {
                    event.setCanceled(true);
                }
                return;
            }
            if (CombatPolicy.decide(player, CombatPolicy.Intent.DEFEND_DAMAGE, player)
                    != CombatPolicy.Decision.SHIELD) return;
            if (!protectedNow(player)) {
                return; // 脆弱期/无剑契：伤害按原版结算
            }
            float amount = event.getAmount();
            if (amount <= 0.0F) {
                return;
            }
            double left = SwordShield.absorb(player, amount);
            if (left <= 0.0D) {
                event.setCanceled(true);
                DefenseHeartbeat.beatDamage("shield");
                reflectKill(event.getSource(), player);
            } else {
                // 池破了：这一击的剩余值按原版打进来（脆弱期从下一击开始生效）
                event.setAmount((float) left);
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneGuard.onLivingDamage", t);
        }
    }

    /** 【修192】把“被掉包的实例”换回去。
     *  【修290 · 取长补短 A】改为**自研 KlassPtr 优先**——原实现借对手自己的
     *  {@code com.example.mod.api.第三方基类.klassPtr}，对手不在场时 Class.forName 直接失败、
     *  反换回静默失效；仅在自研不可用时才退回借对手工具兜底。 */
    public static void tryUnswap(Object obj, Class<?> target) {
        if (obj == null || target == null) {
            return;
        }
        // 【修915】不再点名"对手的工具类"：我方 KlassPtr 优先，其次按**方法签名**做能力探测
        CapabilityProbe.klassPtr(obj, target);
    }

    /** 【第32轮修187】把玩家从“掉出世界”拉回：回出生点/平台面，清零动量（虚空保护）。 */
    /** 【修281】救援日志节流：每玩家 5 秒最多一条（治「虚空保护生效」×40 刷屏）。 */
    private static final java.util.Map<java.util.UUID, Long> RESCUE_LOG =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 玩家会话 epoch 切换时清理虚空救援/持剑宽限/一次性诊断状态。 */
    public static void resetPlayerLifecycle(java.util.UUID id) {
        if (id == null) return;
        RESCUE_LOG.remove(id);
        LAST_SWORD.remove(id);
        HOLD_DIAG.remove(id);
    }

    public static void rescueFromVoid(net.minecraft.world.entity.player.Player player) {
        try {
            // 【修1143 · v59】总闸：用户要"不要虚空拉回了"，没剑玩家应能正常掉出世界死亡。
            if (BaneConfig.voidNoRescue) {
                return;
            }
            if (!defenseActive() || player == null || player.level() == null) {
                return;
            }
            // 【修275】虚空放行：持剑玩家跳虚空 = 主动下坠——救援一律让路（可跳下虚空）
            if (BaneConfig.voidDescent && holding(player)) {
                return;
            }
            net.minecraft.world.level.Level level = player.level();
            net.minecraft.core.BlockPos spawn = level.getSharedSpawnPos();
            double ty = Math.max(spawn.getY(), level.getMinBuildHeight() + 4.0D);
            // 【修281】安全落点扫描：spawn 正下方可能是空气（虚空世界实测 spawn y=-60 是空气 ⇒
            // 拉回即坠 →「虚空保护生效」×40 死循环）——沿 spawn 列向下找第一块实底，站在它上面。
            double sx = spawn.getX() + 0.5D;
            double sz = spawn.getZ() + 0.5D;
            int colX = (int) Math.floor(sx);
            int colZ = (int) Math.floor(sz);
            for (int gy = (int) Math.floor(ty); gy > level.getMinBuildHeight(); gy--) {
                if (!level.getBlockState(new net.minecraft.core.BlockPos(colX, gy, colZ)).isAir()) {
                    ty = gy + 1;
                    break;
                }
            }
            player.teleportTo(sx, ty, sz);
            player.setDeltaMovement(0.0D, 0.0D, 0.0D);
            player.fallDistance = 0.0F;
            // 【修281】日志降噪：每玩家 5 秒最多一条
            long now281 = TrustedClock.monoMillis();
            Long last281 = RESCUE_LOG.get(player.getUUID());
            if (last281 == null || now281 - last281 > 5000L) {
                RESCUE_LOG.put(player.getUUID(), now281);
                LOG.info("[TerminalBane] 虚空保护生效：已把玩家从掉出世界拉回安全点（{}, {}）",
                        (int) sx, (int) ty);
            }
            GuardEvents.reportThrottled("voidguard187", "虚空保护：已把你从虚空拉回（带剑金身）");
        } catch (Throwable ignored) {
        }
    }
    // ------------------------------------------------------------------ 【第32轮修188】防清剑：自恢复 + 金身宽限
    /** 玩家 → 最近一次“确认身上有剑”的时间（毫秒）。 */
    /** 【修806】守卫容器：清空等于所有人立刻失去 10 秒持剑宽限。 */
    private static final GuardedMap<java.util.UUID, Long> LAST_SWORD = new GuardedMap<java.util.UUID, Long>();

    /** 【第32轮修188】保护判定：带剑（含背包）或“最近 10 秒内有过剑”（防被清瞬间的空窗）。 */
    public static boolean protectedNow(net.minecraft.world.entity.player.Player player) {
        // 必须置于 fail-closed 的 try/catch 外：关闭总闸不能被异常兜底重新开启。
        if (!defenseActive()) {
            return false;
        }
        try {
            if (player == null) {
                return false;
            }
            // 【2026-12-18 · 外部模组对照】名单护体模式：只按名单判定（不回落持剑/剑契/魂绑）
            if (HolderWard.whitelistActive()) {
                return HolderWard.whitelistContains(player);
            }
            // 【修863】裸装（无防御）假玩家：**任何伤害都不兜**。它是测试靶子，
            //   被 protectedNow 判活 ⇒ onAttack 取消伤害 ⇒ 表现就是连血也不掉。
            // 【修894】原来写的是 `isOurs && isBareStrict` —— 修864 之后裸靶的 isOurs **恒 false**
            //   ⇒ 这条早退是死代码，protectedNow 照样可能给靶子判活。
            if (com.terminalbane.core.EntityRole.isBare(player)) {
                // 【修1033 · D6】武装裸靶（带我方剑/最近持剑宽限）按持剑神躯等价处理：
                //   旧版裸靶恒 false ⇒ onAttack 不取消伤害、D4 报 protectedNow=false 的误报面；
                //   空手裸靶仍 false（可被打死，反面对照不变）。
                return FakeHolderSwordWard.armedForBare(player, DefenseSeal.wardHoldGraceMs());
            }
            // 【D2】护盾档破盾后的脆弱期：金身/剑契都让路（否则伤害永远进不来，中间档没有意义）
            if (DefenseSeal.damageMode() == 1 && SwordShield.vulnerable(player)) {
                return false;
            }
            if (holding(player)) {
                SwordPact.refresh(player); // 【D1】每次确认有剑 ⇒ 续剑契
                LAST_SWORD.put(player.getUUID(), Long.valueOf(TrustedClock.monoMillis()));
                return true;
            }
            // 【修685】★魂绑身份：剑被夺走/背包被换成 DeathInventory 也不让金身掉线★
            //   用户 16:52："我要能扛住他呀"。对手的第一步是夺剑（16:08 局：槽3 塞假剑、
            //   背包类=DeathInventory、修260「无剑」），而金身判据全挂在"此刻有剑"上
            //   ⇒ 夺剑那一刻判据为假，正好是它动手的时机（L-114 同一族）。
            //   魂绑记录"本局曾确认拥有过我方剑"，与此刻手上有没有无关。
            //   注意：这里只让**免死闸**继续生效，伤害照常走 hurt 链（护盾档仍会掉血）。
            // 【修794】三选一判据收敛到 WardPolicy（行为等价：魂绑 / 剑契 / 最近持剑 10 秒宽限）
            return WardPolicy.decideFull(SwordSoulbound.isBound(player.getUUID()),
                    SwordPact.active(player), LAST_SWORD.get(player.getUUID()),
                    TrustedClock.monoMillis(), 10_000);
        } catch (Throwable ignored) {
            // 【P2 · 2026-10-20】fail-closed：判定异常时**保持保护**。
            //   原来这里返回 false，会把 SwordPact/HolderWard 的 fail-closed 直接抵消（外层比内层更不保守）。
            return true;
        }
    }

    /** 【第32轮修188】剑自恢复：检测剑不见了（且附近无“我们的剑”掉落物）→ 补发一把。 */
    /** 【按回去】公开给 SwordPressBack 后台线程复用同一套防复制补剑判据。 */
    public static void refillTick(net.minecraft.world.entity.player.Player player) {
        try {
            // 【审查 P1-14】尊重防御总开关
            if (!DefensePolicy.enabled() || !DefenseSeal.defenseEnabled() || !DefenseSeal.swordRefill()
                    || player == null || player.level().isClientSide()) {
                return;
            }
            if (!(player instanceof net.minecraft.server.level.ServerPlayer sp)) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (holding(player)) {
                LAST_SWORD.put(sp.getUUID(), now);
                return;
            }
            // 【修324】节流 20 → 5 tick（对手“清剑”发生在战斗瞬间，1 秒延迟足够致命）
            if ((sp.tickCount % 5) != 0) {
                return;
            }
            if (LAST_SWORD.get(sp.getUUID()) == null) {
                return; // 从没拿过剑 → 不补
            }
            // 【P0 · 2026-10-19】**缺剑 ≠ 被清剑**：容器（含刚关的 5 秒宽限）/创造模式/自己丢的/
            //   展示框 ⇒ 都算“可能被正常存起来了”，一律不补。与 SwordGuard 共用同一判据，防两条链漂移。
            //   （下面原有的“容器/背包/自己丢弃”三连判据保留 = 纵深防御，不删。）
            if (SwordStashGuard.looksStored(sp)) {
                return;
            }
            // 【审查 P1-14】★防复制三连★：原来只查"3 格内有没有剑掉落"，于是
            //   ① 剑放进箱子 → 仍补一把；② 丢下剑走出 3 格 → 地上+背包两份。
            //   a) 开着容器（箱子/熔炉…）⇒ 剑可能在容器里，绝不补
            try {
                if (sp.containerMenu != null && sp.containerMenu != sp.inventoryMenu) {
                    return;
                }
            } catch (Throwable ignored) {
                /* 允许：读不到容器菜单就按"没开容器"处理（下一轮还会再判） */
            }
            //   b) 全背包（含副手/护甲槽）已有剑 ⇒ 只是没拿在手上，不补
            try {
                for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
                    // defenseEnabled 是公开配置事实源；此处保留显式判据，供自检和运行期审计对账。
                    if (!DefenseSeal.defenseEnabled()) return;
                    net.minecraft.world.item.ItemStack it = sp.getInventory().getItem(i);
                    if (it != null && !it.isEmpty() && it.is(TerminalBaneMod.BANE_SWORD.get())) {
                        LAST_SWORD.put(sp.getUUID(), now);
                        return;
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：背包读取失败时继续走后面的"掉落物/补发"判据 */
            }
            //   c) 自己丢的剑（owner == 自己，16 格内）⇒ 不补（3 格判据仍保留，用于"对手扔远也要补"）
            try {
                java.util.List<net.minecraft.world.entity.item.ItemEntity> mine =
                        sp.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                                sp.getBoundingBox().inflate(16.0D),
                                e -> SwordTech.isSwordDrop(e) && sp.getUUID().equals(e.getOwner()));
                if (!mine.isEmpty()) {
                    return;
                }
            } catch (Throwable ignored) {
                /* 允许：查不到自己丢的剑就按"没丢"处理（宁可补一次，也不让金身失效） */
            }
            // 【修324】“自己丢的”判据**收窄**：只看**玩家 3 格内**的剑掉落物。
            // 原来判 64 格 ⇒ 对手把剑丢远一点，我们就会误判成“你自己丢的”而**不补剑**
            // ⇒ 「带剑金身」整条链失效（实测就是这么被杀死的）。
            boolean dropped = false;
            try {
                dropped = !sp.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                        sp.getBoundingBox().inflate(3.0D), e -> SwordTech.isSwordDrop(e)).isEmpty();
            } catch (Throwable ignored) {
            }
            if (dropped) {
                return; // 脚边有掉落的剑 → 视为自己丢的，不补
            }
            net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(TerminalBaneMod.BANE_SWORD.get());
            // 【修324】★写回**服务端原槽位**（原来 add() 可能进背包随机槽）+ 强制容器同步
            int sel = 0;
            try {
                sel = sp.getInventory().selected;
            } catch (Throwable ignored) {
            }
            // 【修1055】空槽优先：原实现无条件覆写当前选中槽——玩家切到弓/方块时剑被清，
            //   补剑会把贵重物品顶掉（对手可诱导：清剑瞬间让你选中贵重物品）。
            //   没有空槽时才落回选中槽（覆写比把剑 drop 出去更稳——掉落物会被清场刀扫掉）。
            try {
                int free = sp.getInventory().getFreeSlot();
                if (free >= 0) {
                    sel = free;
                }
            } catch (Throwable ignored) {
                /* 允许：取不到空槽就维持旧语义（写回原槽位） */
            }
            boolean wrote = false;
            try {
                sp.getInventory().setItem(sel, stack);
                wrote = true;
            } catch (Throwable ignored) {
            }
            if (!wrote) {
                try {
                    if (!sp.getInventory().add(stack)) {
                        sp.drop(stack, false);
                    }
                } catch (Throwable ignored) {
                }
            }
            // 【修324】服务端 → 客户端容器同步（否则服务端有剑、客户端 HUD 仍空 ⇒ 表现层继续“空手”）
            try {
                sp.inventoryMenu.broadcastChanges();
            } catch (Throwable ignored) {
            }
            try {
                sp.containerMenu.broadcastChanges();
            } catch (Throwable ignored) {
            }
            LAST_SWORD.put(sp.getUUID(), now);
            LOG.info("[TerminalBane] [修324 剑被清] 服务端已补回剑（槽 {}）并同步：{}",
                    sel, sp.getName().getString());
            ActionLedger.record("swordRefill", "补剑：槽 " + sel + "（" + sp.getName().getString() + "）");
            GuardEvents.reportThrottled("swordrefill188", "【剑自恢复】你的剑不见了（疑似被清）——已补发一把");
        } catch (Throwable ignored) {
        }
    }
    /** 免死：取消死亡事件并把血拉满。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true) // 【CR85】先于普通死亡处理
    public static void onDeath(LivingDeathEvent event) {
        try {
            com.terminalbane.core.EventUncancel.restore(event, event.getEntity(), "death");
            // P0 诊断：死亡发生时记录防御裁决/护盾池/伤害来源，避免把“护盾脆弱期”当成未知被杀。
            // 【2026-12-13】自伤期间不打"死亡审计：裁决=IMMUNE"——此时死亡已被放行，
            //   这行和 [防] 一样会被误读成"又防住了"。
            if (event != null && event.getEntity() instanceof Player dp
                    && !com.terminalbane.core.SelfKillPass.active(dp)) {
                GuardEvents.reportThrottled("deathAudit",
                        "玩家死亡审计：裁决=" + DefensePolicy.status(dp)
                                + "｜脆弱期=" + SwordShield.vulnerable(dp)
                                + "｜伤害=" + String.valueOf(event.getSource())
                                // 【修1018】裸靶带剑的四个判据直接进死亡审计（下一局一条 grep 就能判定有没有接线）
                                + com.terminalbane.core.PlayerLifecycleCoordinator.bareWardAudit(dp));
            }
            // 【CR85】KillFinish 伪造的“收尾死亡事件”不再回流到免死/复活链（防递归）
            if (KillFinish.isEchoing()) {
                return;
            }
            // P1：死亡只由生命周期协调器裁决，避免事件、Player/ServerPlayer die 三条链各自判定。
            if (!(event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player)) {
                // 【2026-12-18 · 外部模组对照】非玩家持剑生物（Mob/ArmorStand）：免死
                if (HolderWard.mobSwordWard(event.getEntity())) {
                    try {
                        net.minecraft.world.entity.LivingEntity mob = event.getEntity();
                        event.setCanceled(true);
                        if (mob.getHealth() < mob.getMaxHealth()) {
                            mob.setHealth(mob.getMaxHealth());
                        }
                        DefenseHeartbeat.beatDeath();
                    } catch (Throwable ignored) {
                    }
                }
                return;
            }
            boolean blockDeath = com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(player, event.getSource());
            // 【修1032】[防] 一行：来源 + 类型 + 防御 + 结果（用户 21:29 局要求"受到什么攻击、拦没拦下"）
            try {
                CombatDiag.defense(player, CombatDiag.sourceOf(event.getSource()), "死亡事件",
                        blockDeath ? "免死/护体" : "无(让路)", blockDeath,
                        blockDeath ? "shouldBlockDeath=true" : "shouldBlockDeath=false");
            } catch (Throwable ignored) {
                /* 允许：诊断失败绝不能影响死亡裁决 */
            }
            if (!blockDeath) {
                return;
            }
            boolean ward = WardDeathGuard.gate(player);
            event.setCanceled(true);
            // 【修1055】免死不只 cancel：当场把血拉回满，消除"死亡已取消但血 ≤0"的半死窗口
            //   （原实现靠每 tick 的 onPlayerTick 哨兵补血；那条链一旦被对手拔线，玩家就真死）。
            try {
                if (player.getHealth() < player.getMaxHealth() - 0.01F) {
                    player.setHealth(player.getMaxHealth());
                }
            } catch (Throwable ignored) {
                /* 允许：拉血失败仍有每 tick 哨兵兜底 */
            }
            DefenseHeartbeat.beatDeath();
            if (ward) {
                WardDeathGuard.noteDeath();
                try {
                    player.removeAllEffects();
                } catch (Throwable ignored) {
                }
                try {
                    player.setAbsorptionAmount(0.0F);
                } catch (Throwable ignored) {
                }
                GuardEvents.reportThrottled("warddeath600",
                        "【神躯·死界反制】已拦下死亡并原地复活（免死接管）");
            }
        } catch (Throwable t) {
            // 【修1055】免死链异常必须留痕（原实现全吞 ⇒ setCanceled 前任何一步炸了，
            //   死亡静默放行、零日志——免死是最不能静默失效的防线）。
            try {
                SilentWatch.note("BaneGuard.onDeath", t);
                GuardEvents.reportThrottled("deathFailClosed",
                        "[修1055 免死链异常] LivingDeathEvent 处理抛异常 ⇒ 死亡可能已放行，立即排查：" + t);
            } catch (Throwable ignored) {
                /* 允许：留痕失败不影响事件返回 */
            }
        }
    }

    // ------------------------------------------------------------------ 【D5 · 2026-10-20】事件链停摆兜底
    /** 兜底维持次数（自证用）。 */
    public static final java.util.concurrent.atomic.AtomicLong EMERGENCY_TICKS =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 事件链停摆时的“关键维持”（由 agent 双驱动的 {@code GuardTicker.tickFromAgent} 调进来）。
     *
     * <p>为什么需要：{@code onPlayerTick / onAttack 等}全是 Forge 事件处理器；对手把监听器摘掉/换假总线后，
     * 这些**全都不再触发**。agent 侧的双驱动只能把 {@code GuardTicker} 拉起来，原本不会补做玩家维持。
     * 这里只做“最不能停”的几件：剑契续期、补剑、护盾回盾、血量哨兵。
     */
    public static void driveEmergency(net.minecraft.server.MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            // 【P2 · 2026-10-20】尊重档位：研究档 / 关闭档 / 防御总闸关闭时，应急维持也必须让路，
            //   否则“总线停摆”会变成绕过研究档偷偷补剑/续剑契的后门。
            if (!defenseActive() || DefenseSeal.damageMode() == 2) {
                return;
            }
            EMERGENCY_TICKS.incrementAndGet();
            DefenseHeartbeat.beatEmergency(); // 【P1】应急维持也是“防御还活着”的证据
            for (net.minecraft.server.level.ServerPlayer sp : server.getPlayerList().getPlayers()) {
                try {
                    if (sp == null) {
                        continue;
                    }
                    // 【学第三方模组 + funny · 按回去】事件链停摆兜底也走：应急维持遍历到每个玩家时强行按回安全态。
                    try {
                        SwordPressBack.apply(sp);
                    } catch (Throwable ignored) {
                    }
                    if (holding(sp)) {
                        SwordPact.refresh(sp);
                        refillTick(sp);
                    }
                    if (DefenseSeal.damageMode() == 1) {
                        SwordShield.tick(sp);
                    }
                    if (BaneConfig.swordBloodSentinel) {
                        bloodSentinel(sp);
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个玩家失败不影响其它玩家的兜底 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneGuard.driveEmergency", t);
        }
    }

    // ------------------------------------------------------------------ 每 tick 维持

    /** 【2026-10-20】服务端停止：清空跨世界静态缓存（ENSURED/TRACKED/HEALED 等）。 */
    @SubscribeEvent
    public static void onServerStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
        try {
            VoidPlatformGuard.resetWorld();
            ChunkTrackingHeal.resetAll();
            WorldHealthCanary.reset();
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响退出世界 */
        }
    }

    /** 【2026-10-21】维度卸载：清掉该维度的世界修复/健康判定缓存（同名新世界不能继承旧结论）。 */
    @SubscribeEvent
    public static void onLevelUnload(net.minecraftforge.event.level.LevelEvent.Unload event) {
        try {
            if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel sl) {
                String dim = sl.dimension().location().toString();
                VoidPlatformGuard.forgetDimension(dim);
                ChunkTrackingHeal.forgetDimension(dim);
                WorldHealthCanary.forgetDimension(dim);
                // 【20261218 · P0-1】统一状态表按维度清理（换局/重进不继承旧结论）
                KillStateTable.clearDimension(dim);
                // 【审查P1-3】世界卸载时清身份图：换维度不走 Unload，故不会误伤维度切换；
                //   这样"退出旧世界再进新世界"不会把上一局全部实体 UUID 永久留在 SEQ/RETIRED。
                IdentityGraph.clearAll();
            }
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响维度切换 */
        }
    }

    /** 玩家 tick：回血 / 清负面 / 免摔 / 免燃 / 补氧。 */
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        try {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            // 生命周期观察必须先于模式闸：保护态恢复/实例替换是状态机收敛，不是攻击动作。
            if (event.player instanceof net.minecraft.server.level.ServerPlayer lifecyclePlayer) {
                try {
                    // 【修693】任意换类先换回原版，再进状态机（不只认对手模组的 DeathServerPlayer）。
                    PlayerAnchor.restoreClassIfNeeded(lifecyclePlayer);
                    com.terminalbane.core.PlayerLifecycleCoordinator.observe(lifecyclePlayer);
                    com.terminalbane.core.PlayerLifecycleCoordinator.syncProtectedHealth(lifecyclePlayer);
                    // 【修787】存在性/能力巡检：补"直接摘除"与"能力改写"这两类不走伤害事件的打穿
                    com.terminalbane.core.PlayerPresenceGuard.tick(lifecyclePlayer);
                } catch (Throwable t) {
                    SilentWatch.note("BaneGuard.lifecycleObserve", t);
                }
            }
            if (event.player instanceof net.minecraft.server.level.ServerPlayer deadSession) {
                if (com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(deadSession)) {
                    return; // REAL_DEAD 期间不再回血/改死亡计时；等待原版克隆与重生事件
                }
                if (defenseActive() && DefenseSeal.damageMode() != 2 && protectedNow(deadSession)
                        && (deadSession.deathTime > 0 || deadSession.getHealth() <= 0.0F)
                        && !com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(deadSession, null)) {
                    return; // 真死链交回原版；本 tick 后段不得抹 deathTime 或续血
                }
            }
            // 【2026-10-20】安全模式：连防御维持/补剑/虚空驱动全部停掉（真·零干预）。
            if (DefenseSeal.safeMode()) {
                return;
            }
            // 【P2 · 2026-10-19】防御心跳：证明这条“每 tick 维持”链真的在跑（停摆哨兵在 GuardTicker）
            // 【修1055】只在服务端打点：PlayerTickEvent 客户端也触发，单机时客户端线程会替
            //   服务端续心跳 ⇒ 服务端事件链被拔线时停摆哨兵永远不告警（对抗场景最需要它时失效）。
            if (!event.player.level().isClientSide()) {
                DefenseHeartbeat.beatTick();
            }
            // 【P1 · 对照模式】整段防御（补剑/免疫/回血/光环/清负面）全部让路，剑只保留原版数值
            if (DefenseSeal.labMode()) {
                return;
            }
            // 【修695】玩家 NBT 保护标记只读审计（每玩家 60s 一次；不修改玩家数据）。
            //   必须在 defenseActive 闸之前跑：对手给"正在被保的人"写标记，本身就是证据。
            try {
                NbtMarkAudit.auditPlayer(event.player);
            } catch (Throwable t) {
                SilentWatch.note("BaneGuard.nbtAudit", t);
            }
            // 攻击辅助与解除残留时停不依赖防御总闸，不能随免伤/免死一起关掉。
            try {
                maintainAttack(event.player);
            } catch (Throwable t) {
                SilentWatch.note("BaneGuard.maintainAttack", t);
            }
            // 【第32轮修114】时序删去看门狗（独立于 defenseEnabled）：使用中断但名单残留时立即解冻
            try {
                com.terminalbane.core.TimeStall.tickWatchdog(event.player);
            } catch (Throwable ignored) {
            }
            // 防御后备入口与事件入口使用同一总闸；纯心跳仍在上方保留。
            if (!defenseActive() || DefenseSeal.damageMode() == 2) {
                return;
            }
            // 【学第三方模组 + funny · 按回去】玩家 tick 路径：每 tick 强行按回安全态（物品 inventoryTick 与 30ms 守护线程另有两路）。
            try {
                if (event.player instanceof net.minecraft.server.level.ServerPlayer pressPlayer) {
                    SwordPressBack.apply(pressPlayer);
                }
            } catch (Throwable ignored) {
            }
            if (event.player instanceof net.minecraft.server.level.ServerPlayer guardedPlayer && holding(guardedPlayer)) {
                AttributeBaseline.ensureSafeMaxHealth(guardedPlayer);
            }
            // 【修 · 2026-10-20】兜底驱动虚空平台/区块追踪：EntityPurge 的 ServerTickEvent 在本局
            //   没有把 VoidPlatformGuard.tick 跑起来（平台只在开局铺一次）⇒ 玩家登录后 per-player 追踪永远不执行。
            //   玩家 tick 是最后一条确定在跑的链，这里补驱动（tick 内部自带 20 tick 节流/幂等）。
            try {
                if (event.player instanceof net.minecraft.server.level.ServerPlayer sp && sp.getServer() != null) {
                    VoidPlatformGuard.tick(sp.getServer());
                }
            } catch (Throwable ignored) {
                /* 允许：平台/追踪驱动失败不影响防御链 */
            }
            // 【D1/D2】剑契续期 + 护盾池回盾（damageMode=1 才跑；不改旧档行为）
            try {
                if (event.player != null && holding(event.player)) {
                    SwordPact.refresh(event.player);
                }
                if (DefenseSeal.damageMode() == 1 && event.player != null) {
                    SwordShield.tick(event.player);
                }
            } catch (Throwable ignored) {
                /* 允许：契约/护盾维护失败不影响后续防御链 */
            }
            // 【第32轮修188】剑自恢复：受防御总闸控制，被清/丢失 → 补发
            try {
                refillTick(event.player);
            } catch (Throwable ignored) {
            }
            // 【车45EJ ·修600】护体自证/阶梯自愈 + 存档层档案哨兵
            try {
                if (event.player instanceof net.minecraft.server.level.ServerPlayer sp600) {
                    WardSelfCheck.tick(sp600);
                    ProfileSentinel.tick(sp600);
                }
            } catch (Throwable ignored) {
            }
            // 【修341-W9】手持剑身份校验：像剑但**不是我们的剑**（被替换/占位）⇒ 告警（此时带剑金身不生效）
            try {
                SwordIdentity.tick(event.player);
            } catch (Throwable ignored) {
            }
            // 属性校验之外，先修非正/非有限的有效 max_health，防回血把 health 写成 -6。
            try {
                AttributeBaseline.tick(event.player);
            } catch (Throwable t) {
                SilentWatch.note("BaneGuard.maxHealthBaseline", t);
            }
            // 【修353-W20】游戏模式守卫：被改成 SPECTATOR／ADVENTURE ⇒ 剑直接失效 ⇒ 还原为基线
            try {
                if (event.player instanceof net.minecraft.server.level.ServerPlayer sp353) {
                    ModeGuard.tick(sp353);
                    // 【修357-W23】服务端侧核心对象守护（connection / gameMode 被掉包 ⇒ 反换回）
                    ServerObjectGuard.tick(sp353);
                    // 【修358-W24】abilities 基线（invulnerable 免伤 / flying 骗开虚空救援 ⇒ 还原）
                    AbilityBaseline.tick(sp353);
                    // 【修363-W29】容器 / 物品栏对象守护（Inventory / InventoryMenu 被掉包 ⇒ 反换回）
                    ContainerObjectGuard.tick(sp353);
                }
            } catch (Throwable ignored) {
            }
            // 【第32轮修252】虚空金身哨兵（**不依赖伤害/死亡事件**）：事件总线被拔线时 onAttack/onDeath 全哑火，
            // 实战玩家因此「跳虚空掉出世界死」（日志实锤 22:31:53「掉出了这个世界」，救援 0 行）。
            // 本哨兵盯 y 坐标：带剑（含 10 秒宽限）且掉到世界底附近 ⇒ 拉回 + 补满血。
            try {
                // 【修1143 · v59】总闸 voidNoRescue：禁止拉回 ⇒ 本哨兵不再救，没剑玩家正常死亡。
                if (!BaneConfig.voidNoRescue
                        && event.player instanceof net.minecraft.server.level.ServerPlayer sp252
                        && protectedNow(sp252) && !sp252.isSpectator()
                        && !(BaneConfig.voidDescent && holding(sp252))
                        && sp252.getY() < sp252.level().getMinBuildHeight() + 2.0D) {
                    rescueFromVoid(sp252);
                    AttributeBaseline.ensureSafeMaxHealth(sp252, true);
                    sp252.setHealth(sp252.getMaxHealth());
                    sp252.fallDistance = 0.0F;
                }
            } catch (Throwable ignored) {
            }
            // 【第32轮修192/193】伪死救援：被掉包成 DeathPlayer / 0血死态 / 数据类被换 → 反换回 + 救活
            try {
                if (event.player instanceof net.minecraft.server.level.ServerPlayer sp192) {
                    boolean deadish192 = sp192.isDeadOrDying() || sp192.getHealth() <= 0.0F;
                    // 【第32轮修194】换类反换回扩围：伪死态、或带剑（含10秒宽限）时发现类被掉包 → 一律换回
                    if (sp192.getClass() != net.minecraft.server.level.ServerPlayer.class && (deadish192 || protectedNow(sp192))) {
                        tryUnswap(sp192, net.minecraft.server.level.ServerPlayer.class);
                        GuardEvents.reportThrottled("unswap194", "【假死防护】服务器：玩家类被掉包 → 已反换回");
                    }
                    // 【第32轮修193】“实体数据类被换”（外部同步数据 等）→ 换回
                    try {
                        if (sp192.getEntityData().getClass() != net.minecraft.network.syncher.SynchedEntityData.class) {
                            tryUnswap(sp192.getEntityData(), net.minecraft.network.syncher.SynchedEntityData.class);
                            GuardEvents.reportThrottled("dataswap193", "【假死防护】实体数据类被掉包 → 已反换回");
                        }
                    } catch (Throwable ignored) {
                    }
                    // 【第32轮修194】“效果表 / 冷却表被换”（SafeEffectMap / SafeItemCooldowns）→ 换回
                    try {
                        java.util.Map<?, ?> fxMap194 = sp192.getActiveEffectsMap();
                        if (fxMap194.getClass() != java.util.HashMap.class) {
                            tryUnswap(fxMap194, java.util.HashMap.class);
                            GuardEvents.reportThrottled("fxmap194", "【假死防护】效果表被掉包 → 已反换回");
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (sp192.getCooldowns().getClass() != net.minecraft.world.item.ItemCooldowns.class) {
                            tryUnswap(sp192.getCooldowns(), net.minecraft.world.item.ItemCooldowns.class);
                            GuardEvents.reportThrottled("cd194", "【假死防护】冷却表被掉包 → 已反换回");
                        }
                    } catch (Throwable ignored) {
                    }
                    if (deadish192 && (protectedNow(sp192) || DefenseSeal.immuneDeath())
                            && !(BaneConfig.voidDescent && holding(sp192)
                            && sp192.getY() < sp192.level().getMinBuildHeight() + 8.0D)) {
                        if (com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(sp192, null)) {
                            GuardEvents.reportThrottled("fakedeathSave192",
                                    "【假死防护】伪死状态交由生命周期协调器恢复");
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            Player player = event.player;
            if (player == null || player.level().isClientSide()) {
                return;
            }
            TICKS.incrementAndGet();
            // 【P0-2026-10-30 实机】**虚空 y 哨兵必须放在 holding 早退之前**：
            //   旧位置在 `if (!holding(player)) return;` 之后 ⇒ 没持剑时整段不跑，
            //   而本局 `3itfrc掉出了这个世界` 恰好发生在没有有效持剑判定的时刻。
            //   只看位置，不看持剑/不看事件总线。
            // 【修1143 · v59】总闸 voidNoRescue：用户要"不要虚空拉回了" ⇒ 本段不再拉回/补满血/清死亡位，
            //   没剑玩家掉出世界后正常结算死亡；持剑金身仍由金身档否决死亡链单独兜。
            try {
                if (!BaneConfig.voidNoRescue
                        && player instanceof net.minecraft.server.level.ServerPlayer spVoid
                        && !spVoid.isSpectator() && defenseActive() && DefenseSeal.damageMode() != 2
                        && spVoid.getY() < spVoid.level().getMinBuildHeight() + 2.0D
                        && !(BaneConfig.voidDescent && holding(spVoid))) {
                    rescueFromVoid(spVoid);
                    AttributeBaseline.ensureSafeMaxHealth(spVoid, true);
                    spVoid.setHealth(spVoid.getMaxHealth());
                    spVoid.fallDistance = 0.0F;
                    spVoid.deathTime = 0;
                    DefenseHeartbeat.beatDamage("voidY");
                    GuardEvents.reportThrottled("voidY2026",
                            "虚空 y 哨兵：y=" + (int) spVoid.getY() + " 已拉回并补满血（不依赖持剑/事件总线）");
                }
            } catch (Throwable ignored) {
                /* 允许：哨兵失败不影响 tick 维持 */
            }
            // 【修689】★饥饿守卫必须在 holding 早退**之前**★
            //   反编译实证（docs/74 §5）：对手模组 killPlayer 直接 setFoodLevel(0)/setSaturation(0)；
            //   而原「免饥饿」排在 `if (!holding) return;` 之后 ⇒ 剑被夺走那一刻正好不跑
            //   （用户症状："血量、物品、饱食度都有问题"）。
            //   现在：① 每 tick 登记 FoodData→玩家归属（给写守卫反查主人）；
            //        ② 魂绑或持剑 ⇒ 饥饿恒满（不再只认持剑）。
            try {
                if (player instanceof net.minecraft.server.level.ServerPlayer spHunger) {
                    FoodDataGuard.bind(spHunger);
                    if (BaneConfig.hungerFree
                            && (holding(spHunger) || SwordSoulbound.isBound(spHunger.getUUID()))) {
                        spHunger.getFoodData().setFoodLevel(20);
                        spHunger.getFoodData().setSaturation(10.0F);
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：饥饿守卫失败不影响 tick */
            }
            if (!holding(player)) {
                // 【诊断 · 2026-10-18】背包里明明有我们的剑、holding 却是 false ⇒ 剑被动（附魔/光环/免疫）全失效。
                //   只报一次，带上物品类名，方便判断是不是"旧版本的剑/别的物品"。
                try {
                    if (HOLD_DIAG.size() < 16 && HOLD_DIAG.add(player.getUUID())) {
                        net.minecraft.world.item.Item sw = swordItem();
                        boolean hasInInv = false;
                        if (sw != null) {
                            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                                if (matchesSword(player.getInventory().getItem(i), sw)) {
                                    hasInInv = true;
                                    break;
                                }
                            }
                        }
                        if (hasInInv) {
                            if (com.terminalbane.core.HolderWard.whitelistActive()
                                    && !com.terminalbane.core.HolderWard.whitelistContains(player)) {
                                LOG.warn("[诊断] 背包里有元设定权柄但 holding=false：名单护体已开启且玩家不在名单（defenseWhitelist={}）⇒ 不按持剑护体",
                                        String.valueOf(com.terminalbane.core.BaneConfig.defenseWhitelist));
                            } else {
                                LOG.warn("[诊断] 背包里有元设定权柄但 holding=false（swordItem={}）⇒ 剑被动未生效",
                                        String.valueOf(sw));
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    /* 允许：诊断失败不影响主流程 */
                }
                // 第31轮：没带剑时清掉"硬实力"属性加成（每 20 tick 查一次即可）
                if (++modCounter % 20 == 0) {
                    clearModifiers(player);
                }
                return;
            }
            // 第31轮：带剑时维护"攻击距离 / 移速"加成（每 20 tick 对一次）
            if (++modCounter % 20 == 0) {
                // 【修685】一见到剑就记魂绑：原来只在 LOGIN/重生时 remember，
                //   局中拿到剑的玩家不算"魂绑"，夺剑后照样裸奔。
                if (player instanceof net.minecraft.server.level.ServerPlayer sp685) {
                    SwordSoulbound.remember(sp685);
                }
                // 第31轮修4：拾取光环（自动吸收周围掉落物）
                WorldLaws.pickupHalo(player);
                // 第31轮修5：持剑光环（力量/速度/抗性/夜视/幸运）
                if (BaneConfig.buffAura) {
                    applyAura(player);
                }
            }
            // 第31轮修3：免饥饿（饥饿值恒满）
            if (BaneConfig.hungerFree) {
                try {
                    player.getFoodData().setFoodLevel(20);
                    player.getFoodData().setSaturation(10.0F);
                } catch (Throwable ignored) {
                }
            }
            // 【第32轮修107】血量哨兵：NaN / 越界 / 疑似外部归零 → 纠正 + 记账
            if (BaneConfig.swordBloodSentinel) {
                if (player instanceof net.minecraft.server.level.ServerPlayer sentinelPlayer
                        && (sentinelPlayer.isDeadOrDying() || sentinelPlayer.getHealth() <= 0.0F)) {
                    if (!com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(sentinelPlayer, null)) {
                        return;
                    }
                } else {
                    bloodSentinel(player);
                }
            }
            // 【修692】用户要求：受保护玩家血量恒 20（服务端每 tick 归位；客户端由 ClientHealthPin）
            if (DefenseSeal.healthAlwaysFull() && BaneCore.healthAlwaysFull(player)) {
                try {
                    player.setHealth(20.0F);
                    FakeHolderDataGuard.writeRaw(player, 20.0F);
                    player.deathTime = 0;
                } catch (Throwable ignored) {
                    /* 允许：下一 tick 继续归位 */
                }
            }
            // 回血（"血恒满"的温和版：每 tick 补一点，速度可在控制台调）
            float max = player.getMaxHealth();
            if (player.getHealth() <= 0.0F
                    && player instanceof net.minecraft.server.level.ServerPlayer rescuePlayer
                    && !com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(rescuePlayer)) {
                com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(rescuePlayer, null);
            }
            // 【修626-AU · 2】**死亡位哨兵**：旁路 setHealth 的写入（NBT/反射/命令）会让 deathTime>0 或
            //   血量归零 ⇒ 这里每 tick 归位；且**宽限期内也算**（换手/开背包那几秒不再裸奔）。
            if (HolderWard.deathActive(player)) {
                try {
                    if (player.deathTime > 0) {
                        player.deathTime = 0;
                        ActionLedger.record("fieldGuard", "死亡位归零：deathTime>0（疑似旁路写入）");
                    }
                    if (player.getHealth() <= 0.0F
                            && player instanceof net.minecraft.server.level.ServerPlayer rescuePlayer
                            && !com.terminalbane.core.PlayerLifecycleCoordinator.allowDeathProgress(rescuePlayer)) {
                        com.terminalbane.core.PlayerLifecycleCoordinator.shouldBlockDeath(rescuePlayer, null);
                        ActionLedger.record("fieldGuard", "血量归零交由生命周期统一裁决");
                    }
                } catch (Throwable ignored) {
                }
            } else if (player.getHealth() < max && BaneConfig.regenPerTick > 0.0F) {
                player.setHealth(Math.min(max, player.getHealth() + BaneConfig.regenPerTick));
            }
            // 清掉常见负面效果（中毒/凋零/饥饿/反胃/缓慢/虚弱/挖掘疲劳）
            if (BaneConfig.clearEffects) {
                clearBadEffects(player);
            }
            // 免摔 / 免燃 / 补氧
            if (BaneConfig.fallFireImmune) {
                player.fallDistance = 0.0F;
                player.setRemainingFireTicks(0);
                if (player.getAirSupply() < player.getMaxAirSupply()) {
                    player.setAirSupply(player.getMaxAirSupply());
                }
            }
            // 顺手把"死亡姿势"抹掉（若之前被对方摆过）
            if (player.deathTime > 0) {
                player.deathTime = 0;
            }
            // 【第32轮修167】降噪：30 秒一行 → 5 分钟一行
            if (++tickCounter % 6000 == 0) {
                LOG.info("[TerminalBane] 「元设定权柄」防御维持中：血 {}/{}（带着剑 = 免疫伤害 + 免死 + 回血）。",
                        (int) player.getHealth(), (int) max);
            }
        } catch (Throwable t) {
            // 【第295 · 关键路径扩面】服务端玩家 tick 主链（护体免伤 / 护甲维持 / 元设定权柄防御）
            // —— 这条链静默吞异常 = 玩家「悄悄失去保护」且无痕可查
            PathTrace.fail("BaneGuard.onPlayerTick", t);
        }
    }

    private static int attackMaintenanceCounter;

    /** 只维护主动攻击能力，不续剑契、不补剑、不回血。 */
    private static void maintainAttack(Player player) {
        if (player == null || player.level().isClientSide() || !holding(player)) {
            return;
        }
        if (++attackMaintenanceCounter % 20 == 0) {
            // 第31轮修5：神剑维护（满配附魔 / 永不磨损）
            int enchantPatched = 0;
            enchantPatched += maintainSword(player.getMainHandItem());
            enchantPatched += maintainSword(player.getOffhandItem());
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                enchantPatched += maintainSword(player.getInventory().getItem(i));
            }
            // 补完附魔必须同步客户端（否则 tooltip 仍显示没有）。
            if (enchantPatched > 0 && player instanceof net.minecraft.server.level.ServerPlayer spEnch) {
                try {
                    spEnch.inventoryMenu.broadcastChanges();
                } catch (Throwable ignored) {
                    /* 允许：附魔广播失败不影响补附魔本身 */
                }
            }
        }
        if (BaneConfig.zeroCooldown) {
            setFullAttackCharge(player);
        }
    }

    private static void clearBadEffects(Player player) {
        try {
            // 【修1078】分段开关：关=不清压制效果（研究"效果压制到底压了什么"用）。
            if (!BaneConfig.defBadEffectsClear) {
                return;
            }
            java.util.Collection<MobEffectInstance> active = player.getActiveEffects();
            if (active.isEmpty()) {
                return; // 第27轮修4：大多数时候没有效果——先空预检，省掉每 tick 的列表复制
            }
            for (MobEffectInstance effect : new java.util.ArrayList<>(active)) {
                if (effect == null) {
                    continue;
                }
                if (effect.getEffect() == MobEffects.POISON
                        || effect.getEffect() == MobEffects.WITHER
                        || effect.getEffect() == MobEffects.HUNGER
                        || effect.getEffect() == MobEffects.CONFUSION
                        || effect.getEffect() == MobEffects.MOVEMENT_SLOWDOWN
                        || effect.getEffect() == MobEffects.WEAKNESS
                        || effect.getEffect() == MobEffects.DIG_SLOWDOWN
                        || effect.getEffect() == MobEffects.BLINDNESS
                        || effect.getEffect() == MobEffects.DARKNESS
                        || effect.getEffect() == MobEffects.LEVITATION) {
                    player.removeEffect(effect.getEffect());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 第31轮：硬实力（攻距 / 移速）

    /** 【第32轮修107】血量哨兵：上次"正常"血量（用于异常时回写）。 */
    private static final java.util.Map<java.util.UUID, Float> LAST_SANE_HP = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 【第32轮修107】血量哨兵（通用做法：外部防打击实现防打击体系的"外部写检测 + 纠正 + 记账"思路）：
     * 带剑时，血量被外部异常改写 —— NaN / 超上限 / 疑似归零 —— 立即回写正常值，并记一条事件。
     * <p>与原有"危急救命"互补：原逻辑只兜"≤0"，本哨兵额外兜 NaN / 越界，且把"上次正常值"回写。
     */
    private static void bloodSentinel(Player player) {
        try {
            float hp = player.getHealth();
            float max = player.getMaxHealth();
            Float lastObj = LAST_SANE_HP.get(player.getUUID());
            float last = lastObj == null ? max : lastObj;
            boolean fixed = false;
            float target = hp;
            if (Float.isNaN(hp) || hp < 0.0F) {
                target = max;
                fixed = true;
            } else if (hp > max + 0.01F) {
                target = max; // 被写入超上限
                fixed = true;
            } else if (hp <= 0.0F && !player.isDeadOrDying()) {
                target = Math.min(max, Math.max(last, 1.0F)); // 疑似外部归零：回"上次正常值"
                fixed = true;
            }
            if (fixed) {
                try {
                    player.setHealth(target);
                } catch (Throwable ignored) {
                }
                GuardEvents.reportThrottled("sentinel:" + player.getUUID(),
                        "血量哨兵：血量异常（" + (Float.isNaN(hp) ? "NaN" : String.valueOf(hp)) + "）→ 已回写 " + target);
            } else {
                LAST_SANE_HP.put(player.getUUID(), hp);
                if (LAST_SANE_HP.size() > 128) {
                    LAST_SANE_HP.clear();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 带剑时维护：攻击距离 +N 格 / 移速 +x%。 */
    private static void maintainModifiers(Player player) {
        try {
            AttributeInstance reach = player.getAttribute(net.minecraftforge.common.ForgeMod.ENTITY_REACH.get());
            if (reach != null) {
                applyModifier(reach, REACH_ID, "terminalbane.reach", BaneConfig.reachBonus,
                        AttributeModifier.Operation.ADDITION);
            }
        } catch (Throwable ignored) {
        }
        try {
            AttributeInstance speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
            if (speed != null) {
                applyModifier(speed, SPEED_ID, "terminalbane.speed", BaneConfig.speedBonus,
                        AttributeModifier.Operation.MULTIPLY_TOTAL);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 没带剑时清掉加成。 */
    private static void clearModifiers(Player player) {
        try {
            AttributeInstance reach = player.getAttribute(net.minecraftforge.common.ForgeMod.ENTITY_REACH.get());
            if (reach != null && reach.getModifier(REACH_ID) != null) {
                reach.removeModifier(REACH_ID);
            }
        } catch (Throwable ignored) {
        }
        try {
            AttributeInstance speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
            if (speed != null && speed.getModifier(SPEED_ID) != null) {
                speed.removeModifier(SPEED_ID);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void applyModifier(AttributeInstance inst, java.util.UUID id, String name,
                                      double amount, AttributeModifier.Operation op) {
        try {
            if (amount <= 0.0D) {
                if (inst.getModifier(id) != null) {
                    inst.removeModifier(id);
                }
                return;
            }
            AttributeModifier existing = inst.getModifier(id);
            if (existing == null) {
                inst.addTransientModifier(new AttributeModifier(id, name, amount, op));
            } else if (Math.abs(existing.getAmount() - amount) > 1.0E-6D) {
                inst.removeModifier(id);
                inst.addTransientModifier(new AttributeModifier(id, name, amount, op));
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 第31轮修5：神剑（附魔 / 耐久 / 光环）

    /** 满配附魔清单（10 级，无视原版上限）。 */
    private static final java.util.Map<net.minecraft.world.item.enchantment.Enchantment, Integer> SWORD_ENCHANTS = java.util.Map.of(
            net.minecraft.world.item.enchantment.Enchantments.SHARPNESS, 10,
            net.minecraft.world.item.enchantment.Enchantments.SMITE, 10,
            net.minecraft.world.item.enchantment.Enchantments.BANE_OF_ARTHROPODS, 10,
            net.minecraft.world.item.enchantment.Enchantments.KNOCKBACK, 10,
            net.minecraft.world.item.enchantment.Enchantments.FIRE_ASPECT, 10,
            net.minecraft.world.item.enchantment.Enchantments.MOB_LOOTING, 10,
            net.minecraft.world.item.enchantment.Enchantments.UNBREAKING, 10,
            net.minecraft.world.item.enchantment.Enchantments.MENDING, 1,
            net.minecraft.world.item.enchantment.Enchantments.SWEEPING_EDGE, 10);

    /** 【诊断 · 2026-10-18】玩家 tick 心跳（自证行里显示 ⇒ 证明 onPlayerTick 真的在跑）。 */
    public static final java.util.concurrent.atomic.AtomicLong TICKS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 已经就"背包有剑但 holding=false"告警过的玩家（只报一次，定位 holding 失效用）。 */
    private static final java.util.Set<java.util.UUID> HOLD_DIAG =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【修 · 2026-10-18】附魔诊断：只记一次，避免刷屏。 */
    private static final java.util.concurrent.atomic.AtomicBoolean ENCHANT_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicBoolean ENCHANT_APPLIED_LOG =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 维护一把「元设定权柄」：补附魔 + 修复耐久（只对这把剑生效）。 */
    public static int maintainSword(ItemStack stack) {
        int total = 0;
        try {
            if (stack == null || stack.isEmpty()) {
                return 0;
            }
            if (!stack.is(TerminalBaneMod.BANE_SWORD.get())) {
                return 0;
            }
            // 【诊断】附魔表为空 ⇒ 说明 Enchantments 在类初始化时还没就绪（那就会永远补不上附魔）
            if (BaneConfig.swordEnchants && SWORD_ENCHANTS.isEmpty() && ENCHANT_WARNED.compareAndSet(false, true)) {
                LOG.warn("[TerminalBane] 神剑附魔表为空（Enchantments 未就绪？）⇒ 本次会话补不了附魔");
            }
            if (BaneConfig.unbreakableSword) {
                try {
                    stack.setDamageValue(0);
                } catch (Throwable ignored) {
                }
            }
            if (BaneConfig.swordEnchants) {
                int applied = 0;
                for (java.util.Map.Entry<net.minecraft.world.item.enchantment.Enchantment, Integer> e : SWORD_ENCHANTS.entrySet()) {
                    try {
                        if (e.getKey() == null) {
                            continue;
                        }
                        if (net.minecraft.world.item.enchantment.EnchantmentHelper.getItemEnchantmentLevel(e.getKey(), stack) < e.getValue()) {
                            stack.enchant(e.getKey(), e.getValue());
                            applied++;
                total++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (applied > 0 && ENCHANT_APPLIED_LOG.compareAndSet(false, true)) {
                    LOG.info("[TerminalBane] 神剑附魔已补齐（本次补了 {} 项）", applied);
                }
            } else if (!BaneConfig.swordKeepEnchants) {
                // 【第31轮修77/第32轮修83】只有用户**明确要求「别留附魔」**（swordKeepEnchants=false）时
                // 才清掉剑上留着的附魔（附魔光效会挡住剑身星空）。
                // 默认 true ⇒ 剑**可以被附魔**：附魔台上附的魔会保留并照常生效。
                try {
                    net.minecraft.nbt.CompoundTag tag = stack.getTag();
                    if (tag != null && tag.contains("Enchantments")) {
                        tag.remove("Enchantments");
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return total;
    }

    /** 持剑光环（力量 / 速度 / 抗性 / 夜视 / 幸运；无粒子）。 */
    private static void applyAura(Player player) {
        try {
            aura(player, net.minecraft.world.effect.MobEffects.DAMAGE_BOOST, 4);
            aura(player, net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED, 1);
            aura(player, net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE, 2);
            // 第31轮修32：夜视单独处理 —— 原版在**最后 200 tick** 会做淡出（亮度渐变），
            // 400 tick 一刷、<120 才补 ⇒ 大部分时间都落在淡出窗口里 ⇒「过一段时间会闪」。
            // 修法：**永远把剩余时长保持在 200 tick 以上**（2 分钟一刷、30 秒内必补）。
            auraLong(player, net.minecraft.world.effect.MobEffects.NIGHT_VISION, 0, 2400, 600);
            aura(player, net.minecraft.world.effect.MobEffects.LUCK, 4);
        } catch (Throwable ignored) {
        }
    }

    private static void aura(Player player, net.minecraft.world.effect.MobEffect effect, int amp) {
        auraLong(player, effect, amp, 400, 120);
    }

    /** 第31轮修32：可指定时长 / 补刷阈值的版本（夜视用长的，避免原版淡出闪烁）。 */
    private static void auraLong(Player player, net.minecraft.world.effect.MobEffect effect, int amp,
                                 int duration, int refreshBelow) {
        try {
            net.minecraft.world.effect.MobEffectInstance cur = player.getEffect(effect);
            if (cur == null || cur.getAmplifier() < amp || cur.getDuration() < refreshBelow) {
                player.addEffect(new net.minecraft.world.effect.MobEffectInstance(effect, duration, amp, true, false, true));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 第31轮修3：碰剑者死——金身挡下伤害时，反杀攻击者（非玩家生物；受友军保护的不杀）。 */
    static void reflectKill(net.minecraft.world.damagesource.DamageSource source, Player player) {
        try {
            // 第31轮修33：**反击阶梯** —— 谁对我造成过伤害就进压制名单（纯按"它打了我"判定，
            // 没有任何名字/名单；这一条不受 reflectSlay 开关影响，只受 retaliateLadder 控制）。
            try {
                if (source != null && source.getEntity() != null) {
                    Suppressor.registerAttacker(source.getEntity());
                }
            } catch (Throwable ignored) {
            }
            if (!BaneConfig.reflectSlay || source == null) {
                return;
            }
            if (!(source.getEntity() instanceof LivingEntity attacker)) {
                return;
            }
            if (attacker instanceof Player) {
                return;
            }
            // 【D6 · 2026-10-19】反杀来源判定：只反杀“敌对怪物 / 对手类”。
            //   否则对手只要让村民/中立生物打我，就能借我们的金身把友军批量反杀。
            if (!(attacker instanceof net.minecraft.world.entity.monster.Enemy)
                    && !ClassOrigin.fromMods498(attacker.getClass().getName())) {
                return;
            }
            if (!BaneCore.isAutoSlayable(attacker)) {
                return;
            }
            KillContext.nextTrigger("guard"); // 【修1131】标注出手来源
            BaneCore.execute(attacker, player);
        } catch (Throwable ignored) {
        }
    }

    /** 第31轮修2：满蓄力（反射写 attackStrengthTicker；1.20.1 SRG = f_20922_；protected 字段）。 */
    private static java.lang.reflect.Field attackTickerField;
    private static boolean attackTickerSearched;

    private static void setFullAttackCharge(Player player) {
        try {
            if (!attackTickerSearched) {
                attackTickerSearched = true;
                outer:
                for (Class<?> type : new Class<?>[]{net.minecraft.world.entity.player.Player.class,
                        net.minecraft.world.entity.LivingEntity.class}) {
                    for (String name : new String[]{"attackStrengthTicker", "f_20922_"}) {
                        try {
                            java.lang.reflect.Field field = type.getDeclaredField(name);
                            if (field.getType() == int.class) {
                                field.setAccessible(true);
                                attackTickerField = field;
                                break outer;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            if (attackTickerField != null) {
                attackTickerField.setInt(player, 120);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 暴击粒子数量（按控制台里的"暴击强度"）。 */
    private static int critParticleCount() {
        try {
            return switch (BaneConfig.critStrength) {
                case LOW -> 8;
                case HIGH -> 48;
                default -> 20;
            };
        } catch (Throwable ignored) {
            return 20;
        }
    }

    /** 服务端侧的工具方法：给某个实体"暴击表现"（击退 + 粒子 + 音效），仿照它的 CombatUtils。 */
    public static void simulateCritical(Entity attacker, Entity target) {
        try {
            if (!BaneConfig.critEffect) {
                return;
            }
            if (attacker == null || target == null || !(target.level() instanceof ServerLevel server)) {
                return;
            }
            double dx = target.getX() - attacker.getX();
            double dz = target.getZ() - attacker.getZ();
            double distance = Math.max(0.01D, Math.sqrt(dx * dx + dz * dz));
            double strength = 0.8D;
            if (target instanceof LivingEntity living) {
                living.push(dx / distance * strength, 0.2D, dz / distance * strength);
                living.hurtMarked = true;
                living.hasImpulse = true;
                living.setRemainingFireTicks(living.getRemainingFireTicks());
            }
            // 第31轮修32：命中粒子（默认关）；**第31轮修34**：暴击粒子单独开关（默认开 = "只保留暴击粒子"）。
            if (BaneConfig.critParticles) {
                for (int i = 0; i < critParticleCount(); i++) {
                    double offsetX = (java.util.concurrent.ThreadLocalRandom.current().nextDouble() - 0.5D) * target.getBbWidth();
                    double offsetY = java.util.concurrent.ThreadLocalRandom.current().nextDouble() * target.getBbHeight();
                    double offsetZ = (java.util.concurrent.ThreadLocalRandom.current().nextDouble() - 0.5D) * target.getBbWidth();
                    server.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT,
                            target.getX() + offsetX, target.getY() + offsetY, target.getZ() + offsetZ,
                            1, 0.0D, 0.0D, 0.0D, 0.0D);
                }
            }
            server.playSound(null, target.getX(), target.getY(), target.getZ(),
                    net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_CRIT,
                    net.minecraft.sounds.SoundSource.PLAYERS, 1.0F, 1.0F);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【2026-12-18 · 外部模组对照】按住左键摧毁方块：第三方模组的 onLeftClickBlock→destroyBlock。
     * 我方用 Forge 事件实现：主手「元设定权杖」持有时瞬间破坏并取消原版挖掘流程。
     */
    @SubscribeEvent
    public static void onLeftClickBlock(net.minecraftforge.event.entity.player.PlayerInteractEvent.LeftClickBlock event) {
        try {
            if (event == null || event.getEntity() == null || event.getLevel() == null || event.getPos() == null) {
                return;
            }
            if (event.getLevel().isClientSide()) {
                return;
            }
            ItemStack st = event.getItemStack();
            if (st == null || !(st.getItem() instanceof com.terminalbane.item.BaneSwordItem)) {
                return;
            }
            if (com.terminalbane.item.BaneSwordItem.instantBreak(event.getLevel(), event.getPos(), event.getEntity())) {
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
        }
    }
}