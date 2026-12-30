package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;

/**
 * 【新增 · 2026-12-13 / 加强版】**背包死亡物品**后端（前端 {@code item/DeathTickItem}）。
 *
 * <h3>语义</h3>
 * 物品留在背包里，每 {@link BaneConfig#deathTickItemPeriodMs} 毫秒（默认 0 = 每次 tick）
 * 就把持有者自己打进死亡链；只伤持有者，不打其他玩家/生物/我方实体。
 *
 * <h3>【2026-12-16】真玩家专线（对标“永恒星辉之刃”类持有即保护；不丢物品、直接强杀）</h3>
 * 实机日志（shenqi-1.0.0-r30）证明了两件事：
 * <ol>
 *   <li>旧路径对真玩家跑 {@code Suppressor.hardAssault} / {@code escalate(6)} / {@code BaneCore.execute}，
 *       会把 {@code net.minecraft.server.level.ServerPlayer} 拉进**类型清场**（全维度全灭 90 秒）并反复
 *       摘表/总攻 ⇒ 服务端 tick 185ms、卡 6 秒、帧 421ms（★掉帧根因；而且把真实玩家摘出世界是错的）；</li>
 *   <li>对手的保护大多依赖“**持有某物品**”：背包里有它 ⇒ 伤害/死亡事件全部取消 + 每 tick 锁血/清死亡态 +
 *       客户端看到自己有这把物品就自动关死亡界面并请求复活；只靠事件反取消（且 EventBus 类在 Mixin 之前
 *       加载，注入并不生效）杀不掉。</li>
 * </ol>
 * 因此真玩家改走**专用轻量死亡线**（不再走 mob 的处决/类型清场/摘表）：
 * <ol>
 *   <li>先把血量写成 0（放行态内），调用原版 {@code die()}；第三方物品**不丢、不摘、不动**；</li>
 *   <li>{@code die()} 被别人的事件/覆写拦住时，**强杀**：直写 {@code LivingEntity.dead=true} +
 *       补发 {@code ClientboundPlayerCombatKillPacket}；dead 置位后保持自伤会话心跳 ⇒
 *       对手每 tick 的 setHealth(20) 被写血闸拦下，服务端真血槽保持 0；客户端由
 *       DeathScreenGateMixin 阻止第三方 setScreen(null) 关掉死亡界面；</li>
 *   <li>确认（dead 字段已置位）后才 {@link PlayerLifecycleCoordinator#markRealDeath}；失败回滚血量/物品。</li>
 * </ol>
 *
 * <p>【2026-12-15】前一轮修复保留：心跳前置（濒死/死亡界面也续期）、每玩家状态、失败指数退避、
 * 非真玩家走旧处决链、关闭/登出清理状态。
 */
public final class DeathTickSweep {

    /** 触发轮数。 */
    public static final AtomicLong ROUNDS = new AtomicLong();
    /** 打进死亡链的次数。 */
    public static final AtomicLong KILLS = new AtomicLong();
    /** 一轮结束后仍活着的次数。 */
    public static final AtomicLong BLOCKED = new AtomicLong();
    /** 【2026-12-16】真玩家“强制死亡态”兜底命中次数。 */
    public static final AtomicLong FORCED = new AtomicLong();

    /**
     * 【2026-12-16】重生后的宽限：给玩家时间右键关掉死亡物品/取出它，避免“重生即再死”的死循环。
     * 只在<玩家刚重生>后生效；首次使用/重新开启（{@link #arm}）会清零立即生效。
     */
    private static final long RESPAWN_GRACE_MS = 8000L;

    /** 每玩家状态：节流/退避/失败计数/暂离物品。 */
    private static final ConcurrentHashMap<UUID, State> BY_PLAYER = new ConcurrentHashMap<>();
    /** 【2026-12-16】已被死亡物品强杀成功的真玩家（服务端 tick 续会话/钉血，不依赖物品 inventoryTick）。 */
    private static final java.util.Set<UUID> FORCED_DEAD = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile String lastNote = "无";

    /** LivingEntity.dead（Mojang / SRG 两名都试，见 WriteSurface.DEAD）。 */
    private static volatile Field DEAD_FIELD;
    private static volatile boolean DEAD_FIELD_TRIED;

    private static final class State {
        long lastMs;
        long lastHeavyMs;
        long graceUntil;
        int fails;
    }

    private DeathTickSweep() {
    }

    /** 背包 tick 入口（服务端调用）。 */
    public static void onInventoryTick(ServerPlayer holder) {
        try {
            if (holder == null || holder.level() == null || holder.level().isClientSide()) {
                return;
            }
            if (!BaneConfig.deathTickItemEnabled) {
                return;
            }
            // 【2026-12-16】先还原被对手换掉的玩家类，再用结构性判据分真/非真（不依赖 attackFakePlayers，
            //   也不因 ServerPlayer 子类（Disguised）把真玩家判成“非真玩家”走 mob 链）。
            try {
                if (holder.getClass() != net.minecraft.server.level.ServerPlayer.class) {
                    PlayerAnchor.restoreClassIfNeeded(holder);
                }
            } catch (Throwable t) {
                SilentWatch.note("DeathTickSweep.restoreClass", t);
            }
            long now = TrustedClock.monoMillis();
            State st = BY_PLAYER.computeIfAbsent(holder.getUUID(), k -> new State());
            boolean real = BaneCore.isStructuralRealPlayer(holder);
            if (real) {
                // 真玩家：dead 字段已置位 = 已进入死亡（继续心跳，用于挡第三方回血），
                // 等原版 tickDeath 20 tick 收尾/重生。
                if (deadFlagSet(holder)) {
                    SelfKillPass.enterSession(holder);
                    return;
                }
                // 重生宽限：**不续会话**（让 Session 自然过期 ⇒ 我方持剑/金身护体恢复），
                // 给玩家 8 秒右键关掉死亡物品，避免“重生即再死”的死循环。
                if (now < st.graceUntil) {
                    return;
                }
                // 0 血但 dead 未置位（被对手写成 0）：不早退，继续走强制死亡兜底。
                SelfKillPass.enterSession(holder);
            } else {
                // 非真玩家：心跳前置，濒死/死亡界面也续期
                SelfKillPass.enterSession(holder);
                if (holder.isDeadOrDying()) {
                    return;
                }
            }
            long period = Math.max(0L, BaneConfig.deathTickItemPeriodMs);
            if (period > 0L && now - st.lastMs < period) {
                return;
            }
            st.lastMs = now;
            ROUNDS.incrementAndGet();

            DamageSource src = DeathCard.source(holder);
            if (src == null) {
                src = holder.damageSources().genericKill();
            }
            boolean prevBypass = Suppressor.enterBypassFast();
            SelfKillPass.enter(holder);
            try {
                boolean dead;
                if (real) {
                    dead = selfKillReal(holder, src, st, now);
                } else {
                    dead = selfKillNonReal(holder, src, st, now);
                }
                if (dead) {
                    st.fails = 0;
                    if (real) {
                        FORCED_DEAD.add(holder.getUUID());
                    }
                    // 只有确认已死才提交 REAL_DEAD（旧实现先提交再打，活着也会被置 REAL_DEAD）。
                    PlayerLifecycleCoordinator.markRealDeath(holder, src);
                    ActionLedger.record("deathTickSelfKill2",
                            "背包死亡物品：自伤强杀成功（" + lastNote + "）");
                } else {
                    st.fails++;
                    BLOCKED.incrementAndGet();
                    GuardEvents.reportThrottled("deathTickSelfBlock2",
                            "§5[元设定权柄] §c背包死亡物品：本轮未致死（退避第 "
                                    + st.fails + " 次）：" + lastNote);
                }
            } finally {
                Suppressor.exitBypass(prevBypass);
                // 不在 finally 收回自伤窗口：Session 由物品心跳续期；物品离开背包 5 秒后自动过期。
            }
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.onInventoryTick", t);
        }
    }

    // ================================================================== 真玩家专线

    /**
     * 真玩家自伤：轻量、不回摘表、不跑 mob 总攻/类型清场。
     *
     * @return true = {@code dead} 字段已置位（真的进了死亡流程）
     */
    private static boolean selfKillReal(ServerPlayer holder, DamageSource src, State st, long now) {
        KILLS.incrementAndGet();
        int f = Math.max(0, st.fails);
        long gap = f <= 0 ? 1000L : Math.min(10000L, 1000L << Math.min(f, 4));
        if (now - st.lastHeavyMs >= gap) {
            st.lastHeavyMs = now;
            try {
                // 仅对持有者本人做“血不在普通槽也能写”的破防（内部自带 4ms 预算）；不再跑 mob 总攻。
                SelfKillHealthBreaker.breakAll(holder);
            } catch (Throwable t) {
                SilentWatch.note("DeathTickSweep.realHealthBreaker", t);
            }
        }

        // 1) 先把血量写成 0（在放行态内，自家写血闸会放行）。第三方物品**不动**（不丢、不摘）。
        setHealthZero(holder);

        // 2) 走原版死亡（被对手事件取消也没关系，下面还有强制死亡态兜底）。
        boolean dead = deadFlagSet(holder);
        if (!dead) {
            try {
                holder.die(src);
            } catch (Throwable t) {
                SilentWatch.note("DeathTickSweep.realDie", t);
            }
        }
        dead = deadFlagSet(holder);
        if (dead) {
            // 补一个带“强杀自伤”零宽标记的死亡包：客户端据此不被“持剑吞真死界面”拦下
            sendKillPacket(holder, src);
            lastNote = "真玩家原版die通过（已补强杀标记死亡包）";
            return true;
        }

        // 3) 仍被别人的事件/覆写拦住：**强杀**——直写死亡态 + 补发死亡包。
        //    dead 字段只有我们和原版 die 会写；对手每 tick 只能锁血/清死亡计时/关屏，改不回它。
        //    随后本类在 dead=true 期间保持自伤会话心跳 ⇒ 对手每 tick 的 setHealth(20) 被写血闸拦下，
        //    服务端真血槽保持 0、客户端死亡界面由 DeathScreenGateMixin 守住（不让第三方 setScreen(null) 关掉）。
        setHealthZero(holder);
        forceDeadFlag(holder);
        sendKillPacket(holder, src);
        dead = deadFlagSet(holder);
        if (dead) {
            FORCED.incrementAndGet();
            lastNote = "真玩家die被拦→强制死亡态+补发死亡包";
            return true;
        }

        // 4) 失败回滚：不能把活人留在 0 血且没有死亡态。
        try {
            restoreAliveHealth(holder);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.rollbackHealth", t);
        }
        lastNote = "真玩家强杀未生效（已回滚血量）";
        return false;
    }

    /** 血量写成 0（setHealth + 同步槽直写双保险；调用方已开 Suppressor 放行）。 */
    private static void setHealthZero(ServerPlayer holder) {
        try {
            holder.setHealth(0.0F);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.setHealth0", t);
        }
        try {
            FakeHolderDataGuard.writeRaw(holder, 0.0F);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.raw0", t);
        }
    }

    /** 失败回滚：把血按回有效值（调用方在放行态内）。 */
    private static void restoreAliveHealth(ServerPlayer holder) {
        float max = holder.getMaxHealth();
        if (!(max > 0.0F) || !Float.isFinite(max)) {
            max = 1.0F;
        }
        float want = Math.max(1.0F, max);
        try {
            holder.setHealth(want);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.restoreHealthSet", t);
        }
        try {
            FakeHolderDataGuard.writeRaw(holder, want);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.restoreHealthRaw", t);
        }
        try {
            holder.deathTime = 0;
            holder.hurtTime = 0;
            holder.hurtMarked = false;
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.restoreTimers", t);
        }
    }

    /** 读取数（Mojang/SRG 双名）。 */
    private static boolean deadFlagSet(ServerPlayer holder) {
        Field f = deadField();
        if (f == null) {
            return false;
        }
        try {
            return f.getBoolean(holder);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.deadFlag", t);
            return false;
        }
    }

    private static void forceDeadFlag(ServerPlayer holder) {
        Field f = deadField();
        if (f == null) {
            return;
        }
        try {
            f.setBoolean(holder, true);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.forceDeadFlag", t);
        }
    }

    private static Field deadField() {
        if (DEAD_FIELD_TRIED) {
            return DEAD_FIELD;
        }
        synchronized (DeathTickSweep.class) {
            if (DEAD_FIELD_TRIED) {
                return DEAD_FIELD;
            }
            DEAD_FIELD_TRIED = true;
            for (String name : WriteSurface.DEAD) {
                try {
                    Field f = net.minecraft.world.entity.LivingEntity.class.getDeclaredField(name);
                    f.setAccessible(true);
                    DEAD_FIELD = f;
                    break;
                } catch (ReflectiveOperationException ignored) {
                    /* 该名不存在 ⇒ 试下一个（Mojang 名 / SRG 名） */
                } catch (RuntimeException e) {
                    SilentWatch.note("DeathTickSweep.deadField", e);
                }
            }
        }
        return DEAD_FIELD;
    }

    /** 补发死亡界面触发包（网络包 ⇒ 客户端会按服务端真死放行并打标）。 */
    private static void sendKillPacket(ServerPlayer holder, DamageSource src) {
        try {
            if (holder.connection == null) {
                return;
            }
            Component msg = null;
            try {
                if (src != null) {
                    msg = src.getLocalizedDeathMessage(holder);
                }
            } catch (Throwable t) {
                SilentWatch.note("DeathTickSweep.deathMsg", t);
            }
            if (msg == null) {
                msg = Component.translatable("death.attack.generic", holder.getDisplayName());
            }
            // 零宽标记：客户端识别为“死亡物品强杀”，死亡界面优先于“持剑吞真死界面”设置
            msg = Component.empty().append(msg).append(Component.literal(ServerDeathMark.FORCED_MARK));
            holder.connection.send(new ClientboundPlayerCombatKillPacket(holder.getId(), msg));
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.killPacket", t);
        }
    }

    // ================================================================== 非真玩家（旧链）

    /** 非真玩家（自家假玩家等）保持旧处决链 + 收尾。 */
    private static boolean selfKillNonReal(ServerPlayer holder, DamageSource src, State st, long now) {
        long heavyGap = st.fails <= 0 ? 2000L
                : Math.min(30000L, 2000L << Math.min(st.fails, 4));
        if (now - st.lastHeavyMs >= heavyGap) {
            st.lastHeavyMs = now;
            try { SelfKillHealthBreaker.breakAll(holder); }
            catch (Throwable t) { SilentWatch.note("DeathTickSweep.healthBreaker", t); }
            heavyPrelude(holder);
        }
        KILLS.incrementAndGet();
        try {
            BaneCore.execute(holder, holder);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.execute", t);
        }
        boolean dead = holderDown(holder);
        if (!dead) {
            dead = fallbackRounds(holder, src);
        }
        if (dead) {
            finishNonRealHolder(holder, src);
            lastNote = "非真玩家自伤：旧收尾链";
        } else {
            lastNote = "非真玩家自伤未生效";
        }
        return dead;
    }

    /** 全手段前置（旧实现内联在 onInventoryTick，2 秒一次；现按退避节流调用）。 */
    private static void heavyPrelude(ServerPlayer holder) {
        try { ArmorBreak.open(holder, 8000L); }
        catch (Throwable t) { SilentWatch.note("DeathTickSweep.armorBreak", t); }
        try { DamagePlan.begin(holder, "deathTickSweep"); }
        catch (Throwable t) { SilentWatch.note("DeathTickSweep.damagePlan", t); }
        try { CustomLifeProbe.zero(holder); }
        catch (Throwable t) { SilentWatch.note("DeathTickSweep.customLife", t); }
        try { Suppressor.hardAssault(holder); }
        catch (Throwable t) { SilentWatch.note("DeathTickSweep.hardAssault", t); }
    }

    /** 非真玩家：dead 字段已置位 或 已移除且不在世界。 */
    private static boolean holderDown(ServerPlayer holder) {
        try {
            if (deadFlagSet(holder)) {
                return true;
            }
            return holder.isRemoved() && !BaneCore.stillInLevel(holder);
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.holderDown", t);
            return false;
        }
    }

    /** 主链没打死时的多段兜底（非真玩家）。 */
    private static boolean fallbackRounds(ServerPlayer holder, DamageSource src) {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (holderDown(holder)) {
                return true;
            }
            try {
                holder.invulnerableTime = 0;
                holder.hurtTime = 0;
                holder.deathTime = 0;
            } catch (Throwable t) {
                SilentWatch.note("DeathTickSweep.fallbackReset", t);
            }
            try {
                holder.hurt(src, Float.MAX_VALUE);
            } catch (Throwable t) {
                SilentWatch.note("DeathTickSweep.hurt", t);
            }
            if (!holderDown(holder)) {
                try {
                    holder.setHealth(0.0F);
                    holder.die(src);
                } catch (Throwable t) {
                    SilentWatch.note("DeathTickSweep.die", t);
                }
            }
            if (!holderDown(holder)) {
                try {
                    holder.deathTime = 20;
                    holder.remove(Entity.RemovalReason.KILLED);
                } catch (Throwable t) {
                    SilentWatch.note("DeathTickSweep.remove", t);
                }
            }
        }
        return holderDown(holder);
    }

    /** 非真玩家持有者：保留旧收尾链（摘表/收容/KillFinish/冻结）。 */
    private static void finishNonRealHolder(ServerPlayer holder, DamageSource src) {
        try {
            try {
                holder.setHealth(0.0F);
                holder.die(src);
            } catch (Throwable t) {
                SilentWatch.note("DeathTickSweep.vanillaDie", t);
            }
            holder.setHealth(0.0F);
            holder.deathTime = 20;
            try {
                if (holder.connection != null) {
                    holder.connection.send(new ClientboundPlayerCombatKillPacket(
                            holder.getId(), src.getLocalizedDeathMessage(holder)));
                }
            } catch (Throwable t) {
                SilentWatch.note("DeathTickSweep.combatKill", t);
            }
            if (!(holder.isRemoved() && !BaneCore.stillInLevel(holder))) {
                StoragePurger.purgeForced(holder.level(), holder);
                DeepRemovalCoverage.apply(holder);
            }
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.fastPurge", t);
        }
        try {
            if (ImmortalCustody.isImmortal(holder)) {
                ImmortalCustody.custodyHardRead(holder);
            }
        } catch (Throwable t) { SilentWatch.note("DeathTickSweep.custody", t); }
        try { KillFinish.finish(holder); }
        catch (Throwable t) { SilentWatch.note("DeathTickSweep.killFinish", t); }
        try { RemovedStateSeal.freezeAfterErase(holder); }
        catch (Throwable t) { SilentWatch.note("DeathTickSweep.freeze", t); }
    }

    // ================================================================== 生命周期钩子

    /** 【2026-12-16】重生：取回暂离的第三方物品（同类已在背包则不重复给），并给 8 秒宽限期。 */
    public static void onRespawn(ServerPlayer sp) {
        try {
            if (sp == null) {
                return;
            }
            FORCED_DEAD.remove(sp.getUUID());
            State st = BY_PLAYER.get(sp.getUUID());
            if (st == null) {
                return;
            }
            // 重生：先退掉自伤会话（宽限内让自家持剑/金身护体恢复；8 秒后重新激活再杀）
            SelfKillPass.leaveSession(sp);
            st.graceUntil = TrustedClock.monoMillis() + RESPAWN_GRACE_MS;
            st.fails = 0;
            st.lastMs = 0L;
            st.lastHeavyMs = 0L;
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.onRespawn", t);
        }
    }

    /** 【2026-12-16】登出：清状态（不碰物品）。 */
    public static void onLogout(ServerPlayer sp) {
        try {
            if (sp != null) {
                BY_PLAYER.remove(sp.getUUID());
                FORCED_DEAD.remove(sp.getUUID());
            }
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.onLogout", t);
        }
    }

    /** 【2026-12-16】关闭死亡物品：清状态（不碰物品）。 */
    public static void release(ServerPlayer sp) {
        try {
            if (sp != null) {
                BY_PLAYER.remove(sp.getUUID());
                FORCED_DEAD.remove(sp.getUUID());
            }
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.release", t);
        }
    }

    /** 【2026-12-16】重新开启死亡物品：清掉重生宽限，立即生效。 */
    public static void arm(ServerPlayer sp) {
        try {
            if (sp == null) {
                return;
            }
            State st = BY_PLAYER.computeIfAbsent(sp.getUUID(), k -> new State());
            st.graceUntil = 0L;
            st.fails = 0;
            st.lastMs = 0L;
            st.lastHeavyMs = 0L;
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.arm", t);
        }
    }

    /** 清掉某个玩家的节流/退避状态（兼容旧调用）。 */
    public static void forget(UUID id) {
        if (id != null) {
            BY_PLAYER.remove(id);
            FORCED_DEAD.remove(id);
        }
    }

    /**
     * 【2026-12-16】服务端每 tick 驱动（由 {@link GuardTicker#tick} 调）：已被强杀成功的玩家即使物品
     * inventoryTick 不再执行（物品被清/被禁用/被对手跳过），也持续续自伤会话并钉真血槽 0，
     * 防止对手把血写回 >0 后原版重生闸（getHealth > 0）拒绝重生、卡在半死态。
     */
    public static void serverTick(net.minecraft.server.MinecraftServer server) {
        if (server == null || FORCED_DEAD.isEmpty()) {
            return;
        }
        try {
            for (UUID id : FORCED_DEAD) {
                net.minecraft.server.level.ServerPlayer sp = server.getPlayerList().getPlayer(id);
                if (sp == null || !deadFlagSet(sp)) {
                    FORCED_DEAD.remove(id);
                    continue;
                }
                SelfKillPass.enterSession(sp);
                try {
                    FakeHolderDataGuard.writeRaw(sp, 0.0F);
                } catch (Throwable t) {
                    SilentWatch.note("DeathTickSweep.forcedRaw0", t);
                }
                try {
                    if (sp.getHealth() > 0.0F) {
                        sp.setHealth(0.0F);
                    }
                } catch (Throwable t) {
                    SilentWatch.note("DeathTickSweep.forcedSet0", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("DeathTickSweep.serverTick", t);
        }
    }

    /** 自证行片段（体检页）。 */
    public static String line() {
        return "背包死亡物品(加强自伤)=触发" + ROUNDS.get() + "/击" + KILLS.get()
                + "/未死" + BLOCKED.get() + "/强制死亡" + FORCED.get()
                + "（最近：" + lastNote + "）｜" + SelfKillHealthBreaker.line();
    }

    /** 测试隔离用。 */
    public static void reset() {
        ROUNDS.set(0L);
        KILLS.set(0L);
        BLOCKED.set(0L);
        FORCED.set(0L);
        BY_PLAYER.clear();
        FORCED_DEAD.clear();
        lastNote = "无";
    }
}
