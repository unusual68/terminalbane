package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修431 · 取长补短】<b>伤害记账 + 补刀</b>。
 *
 * <p>动机（对手侧实证）：外部模组 6.8.10sp 的
 * {@code 外部受伤Ex(…)} 会把 {@code living.m_20088_()}（SynchedEntityData）的 klass 换成
 * {@code 外部同步血量代理}，用其中的 {@code hurtOffset} 把"这一刀该扣多少血"<b>记下来</b>；
 * 后续再按账单补刀，而不是指望单次伤害一定生效。
 *
 * <p>我们这边的对应问题是：{@link BaneCore#execute(Entity, net.minecraft.world.entity.player.Player)}
 * 里"真伤 20000 + 写 0 血"偶发<b>不生效</b>（伤害被拦 / 血表被架空 / 尸体被对手顶回），
 * 而现有的 {@link Suppressor#register(Entity)} 阶梯压制是"按名单反复压"，<b>不记"我欠这一刀多少"</b>。
 *
 * <p>本类做两件事：
 * <ol>
 *   <li><b>记账</b>：{@link #owe(Entity, float)} —— 处决没打成（没 hurt 成功 / 读完血 &gt; 0 / 已 removed 又被顶回）就挂账；</li>
 *   <li><b>补刀</b>：{@link #tick(MinecraftServer)} —— 每 tick 取最多 {@link #PER_TICK} 条账单：
 *       前 {@link #RETRY_STAGE1} 次"重放真伤 + 写 0 血"；之后<b>升级为硬摘</b>
 *       （{@link StoragePurger#purge} + {@link Suppressor#register} + {@code setRemoved(KILLED)}）；
 *       超过 {@link #MAX_TRIES} 仍活着 ⇒ 记"死账"（供自证与后续人工判读）。</li>
 * </ol>
 *
 * <p>纪律：本类只处理<b>已被 {@code execute()} 判定为敌人的目标</b>（由调用方决定），
 * 自己不点名任何 mod/实体类型；全部动作走 {@link CallerGuard} 认可的内部路径。
 * 所有计数都进自证行（{@link GuardPulse}）：{@code 欠账=/补刀=/死账=}。
 */
public final class HurtLedger {

    /** 累计挂账次数。 */
    public static final AtomicLong OWED = new AtomicLong();
    /** 补刀后目标真的消失（removed / 清出实体表）的次数。 */
    public static final AtomicLong PAID = new AtomicLong();
    /** 补刀次数用尽仍未消失 ⇒ 死账（后续人工/下一车处理）。 */
    public static final AtomicLong DEAD = new AtomicLong();

    /** 每 tick 最多处理几条账单（减压；手机端 tick 很贵）。 */
    private static final int PER_TICK = 8;
    /** 账单上限（防内存/防刷）。 */
    private static final int MAX_BILL = 512;
    /** 前几次走"重放真伤"，之后升级为硬摘。 */
    private static final int RETRY_STAGE1 = 3;
    /** 总尝试上限。 */
    private static final int MAX_TRIES = 6;
    /** 账单存活时间：超过就作废（默认 12 秒，与 Suppressor 阶梯一致）。 */
    private static final long TTL_MS = 12_000L;

    /** 单条账单。 */
    private static final class Debt {
        final WeakReference<Entity> ref;
        float amount;
        int tries;
        final long born;
        final int entityId;

        Debt(Entity e, float amount) {
            this.ref = new WeakReference<>(e);
            this.amount = amount;
            this.born = TrustedClock.monoMillis();
            this.entityId = e.getId();
        }

        Entity entity(MinecraftServer server) {
            Entity e = ref.get();
            if (e != null && (!e.isRemoved() || BaneCore.stillInLevel(e))) {
                return e;
            }
            if (server == null) {
                return null;
            }
            // 弱引用失效 ⇒ 按实体 id 在各维度实体表里找回来（它在别处又被顶回时也能追）
            try {
                for (net.minecraft.server.level.ServerLevel lv : server.getAllLevels()) {
                    if (lv == null) {
                        continue;
                    }
                    Entity byId = lv.getEntity(entityId);
                    if (byId != null && (!byId.isRemoved() || BaneCore.stillInLevel(byId))) {
                        return byId;
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    private static final Map<UUID, Debt> BILL = new ConcurrentHashMap<>();

    private HurtLedger() {
    }

    /** 玩家生命周期切换不得把旧实例欠款补到新实例上。 */
    public static void forget(UUID id) {
        if (id != null) BILL.remove(com.terminalbane.core.Identity.canonical(id));
    }

    /** 挂账：这一刀（amount）没打到实处，记下来待补。 */
    public static void owe(Entity target, float amount) {
        if (target == null) {
            return;
        }
        try {
            UUID id = com.terminalbane.core.Identity.canonical(target.getUUID());
            if (id == null) {
                return;
            }
            Debt d = BILL.get(id);
            if (d == null) {
                if (BILL.size() >= MAX_BILL) {
                    return;
                }
                BILL.put(id, new Debt(target, Math.max(1.0F, amount)));
                OWED.incrementAndGet();
            } else {
                // 再次挂账：欠款累加（越欠越狠），但不清零尝试次数
                d.amount = d.amount + Math.max(1.0F, amount * 0.25F);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 当前在账条数（自证/判读用）。 */
    public static int pending() {
        return BILL.size();
    }

    /** 每 tick 补刀（由 {@link GuardTicker#tick} 调用）。 */
    public static void tick(MinecraftServer server) {
        if (BILL.isEmpty()) {
            return;
        }
        int done = 0;
        try {
            long now = TrustedClock.monoMillis();
            Iterator<Map.Entry<UUID, Debt>> it = BILL.entrySet().iterator();
            while (it.hasNext() && done < PER_TICK) {
                Map.Entry<UUID, Debt> en = it.next();
                Debt d = en.getValue();
                if (d == null || now - d.born > TTL_MS) {
                    it.remove();
                    continue;
                }
                done++;
                Entity t = d.entity(server);
                if (t == null || (t.isRemoved() && !BaneCore.stillInLevel(t))) {
                    it.remove();
                    PAID.incrementAndGet();
                    continue;
                }
                d.tries++;
                try {
                    // 【修1105】就绪门（修422 纪律补齐）：阶段 1 的写血 0/重放真伤 ⇒ die→loot 崩溃链；
                    //   未就绪时只做阶段 2 的非致命硬摘（容器手术/字段级移除不掉战利品，安全）。
                    if (d.tries <= RETRY_STAGE1 && !com.terminalbane.core.ReadyGate.lethalOk()) {
                        com.terminalbane.core.ReadyGate.noteBlocked();
                        d.tries = RETRY_STAGE1; // 本轮直接走阶段 2（非致命），下轮再补致命重试
                    }
                    if (d.tries <= RETRY_STAGE1) {
                        // 阶段 1：重放真伤 + 写 0 血（等价于"按账单再补这一刀"）
                        t.invulnerableTime = 0;
                        if (t instanceof LivingEntity le) {
                            le.setHealth(0.0F);
                            t.hurt(t.damageSources().genericKill(), d.amount);
                            // 【修433 · 取长补短】把欠款同时落到同步数据层（外部同步数据 式）
                            try {
                                HealthFieldProbe.debitByDataItem(le, d.amount);
                            } catch (Throwable ignored) {
                            }
                        } else {
                            t.discard();
                        }
                    } else {
                        // 阶段 2：升级为硬摘（八表显式清单 + 阶梯压制 + 字段级移除）
                        // 【接手轮·为何这里**不用** KillService】这是补刀升级链的最后一档（前 3 次重放真伤都失败后），
                        //   要的是容器手术 + 字段级移除，不是干净路径。分层口径见 KillService 类注释。
                        boolean purged = StoragePurger.purge(t.level(), t);
                        // 【P0-2】只有 purge 后身份快照确认不在 level，才写 KILLED；否则留着账单下轮再补。
                        if (!BaneCore.stillInLevel(t)) {
                            Suppressor.register(t);
                            t.setRemoved(Entity.RemovalReason.KILLED);
                        } else {
                            SilentWatch.count("HurtLedger.stage2.stillThere");
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (t.isRemoved() && !BaneCore.stillInLevel(t)) {
                    it.remove();
                    PAID.incrementAndGet();
                } else if (d.tries >= MAX_TRIES) {
                    it.remove();
                    DEAD.incrementAndGet();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段（供 GuardPulse 用；也可单独调用）。 */
    public static String line() {
        return "欠账=" + OWED.get() + " 补刀=" + PAID.get() + " 死账=" + DEAD.get();
    }
}