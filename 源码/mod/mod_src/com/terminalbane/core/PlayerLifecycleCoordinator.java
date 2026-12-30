package com.terminalbane.core;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 玩家生命周期唯一裁决点。
 *
 * <p>死亡、保护态重生、克隆、换维度和登出都先在这里推进 UUID 会话 epoch，
 * 再让各个旧缓存失效。epoch 的意义是：同一 UUID 的新 ServerPlayer 不能继承
 * 旧实例的坐标、剑契、护盾、容器基线或世界修复状态。</p>
 */
public final class PlayerLifecycleCoordinator {
    public enum Phase {
        OFFLINE, ACTIVE, PROTECTED_DYING, REAL_DEAD, RESPAWN_REQUESTED, CLONING, DIMENSION_CHANGE
    }

    private static final class Session {
        final UUID id;
        final AtomicLong epoch = new AtomicLong(1L);
        volatile ServerPlayer instance;
        volatile Object levelIdentity;
        volatile Phase phase = Phase.OFFLINE;
        volatile long changedAt;
        volatile long protectedRespawnUntil;
        volatile long lastClientHealthSync;
        volatile boolean recoveryQueued;
        /** 【修681】本次 PROTECTED_DYING 内已尝试恢复的次数（窗口内有限重试，见 shouldBlockDeath）。 */
        volatile int recoveryAttempts;
        /** 【修684】上一次**真正**尝试恢复的时刻：重试必须按时间摊开，不能每个 tick 都烧一次预算。 */
        volatile long lastRecoveryAttemptMs;
        volatile ProtectedVitals publishedVitals; // 仅服务端线程发布，客户端只读快照

        Session(UUID id, ServerPlayer instance) {
            this.id = id;
            this.instance = instance;
            this.levelIdentity = instance.level();
            this.changedAt = TrustedClock.monoMillis();
        }

        long bump(ServerPlayer next, Phase nextPhase) {
            instance = next;
            publishedVitals = null; // 换实例 / 跨 epoch 后旧真值立即作废
            levelIdentity = next == null ? null : next.level();
            phase = nextPhase;
            changedAt = TrustedClock.monoMillis();
            return epoch.incrementAndGet();
        }
    }

    /** 【修680】只读的服务端真值，发布时绑定玩家对象身份与会话 epoch。 */
    public static final class ProtectedVitals {
        public final float health;
        public final int food;
        private final ServerPlayer instance;
        private final long epoch;
        private final long sampledAt;

        private ProtectedVitals(ServerPlayer instance, long epoch, long sampledAt, float health, int food) {
            this.instance = instance;
            this.epoch = epoch;
            this.sampledAt = sampledAt;
            this.health = health;
            this.food = food;
        }
    }

    /** 【修684】重试间隔：tick≈50ms，旧实现 5 次预算 ≈250ms 就烧完（16:09 局 1.3 秒内用完）。 */
    private static final long RECOVERY_RETRY_GAP_MS = 120L;
    /** 【修684】窗口内最多尝试次数（4s ÷ 120ms ≈ 33，留余量取 24）。 */
    private static final int RECOVERY_MAX_ATTEMPTS = 24;
    /** 【修684】保护窗口时长（与 protectedRespawnUntil 的 5s 同一量级，取 4s）。 */
    private static final long RECOVERY_WINDOW_MS = 4000L;

    private static final com.terminalbane.core.CanonicalMap<Session> SESSIONS = new com.terminalbane.core.CanonicalMap<Session>();
    private static final AtomicLong TRANSITIONS = new AtomicLong();
    private static final AtomicLong RESPAWN_REJECTS = new AtomicLong();
    /** 【修1018】"裸靶带剑免死"每个 UUID 只报一次（死亡可能每 tick 被反复尝试，别刷屏）。 */
    private static final CanonicalSet BARE_SWORD_ANNOUNCED = new CanonicalSet();

    private PlayerLifecycleCoordinator() {
    }

    private static Session session(ServerPlayer player) {
        if (player == null) {
            return null;
        }
        return SESSIONS.computeIfAbsent(player.getUUID(), id -> new Session(id, player));
    }

    private static Session existingSession(ServerPlayer player) {
        return player == null ? null : SESSIONS.get(player.getUUID());
    }

    /**
     * 【修668】**结构性在线判定**：有连接 + 名单里就是它（不看类的来源）。
     *
     * <p>为什么必须补这一条：对手模组把玩家类换成 {@code DeathServerPlayer}（{@code ServerPlayer} 的第三方子类），
     * {@link BaneCore#isRealPlayer} 会把"第三方子类"判成类伪装 ⇒ {@link #isOnlinePlayer} 直接 false
     * ⇒ {@link #shouldBlockDeath} 掉进下面"无连接 FakePlayer"那条分支（它要求 {@code connection == null}）
     * ⇒ 返回 false ⇒ **整条免死链当场放行**。2026-11-08 12:35 局"带着剑照样死"就是这条：
     * 日志里同一秒既有 {@code 写血守卫拦下 setHealth(0)}，又有 {@code 3itfrc死了}。
     *
     * <p>判据用结构性事实（连接 + PlayerList 里按自己的 UUID 就是它），不猜类来源；
     * 我方假玩家在调用点之前已被 {@code FakeHolderWard.active} 分流，不会走到这里。
     */
    private static boolean onlineByStructure(ServerPlayer player) {
        try {
            if (player == null || player.connection == null) return false;
            net.minecraft.server.MinecraftServer server = player.getServer();
            return server != null && server.getPlayerList().getPlayer(player.getUUID()) == player;
        } catch (Throwable t) {
            SilentWatch.note("PlayerLifecycleCoordinator.onlineByStructure", t);
            return false;
        }
    }

    private static boolean isOnlinePlayer(ServerPlayer player) {
        try {
            if (player == null || player.connection == null || !BaneCore.isRealPlayer(player)) return false;
            net.minecraft.server.MinecraftServer server = player.getServer();
            return server != null && server.getPlayerList().getPlayer(player.getUUID()) == player;
        } catch (Throwable t) {
            SilentWatch.note("PlayerLifecycleCoordinator.online", t);
            return false;
        }
    }

    /** 登录：同 UUID 的旧实例不能继续作为当前会话。 */
    public static long login(ServerPlayer player) {
        if (!isOnlinePlayer(player)) return 0L;
        Session s = session(player);
        if (s.instance != player || s.phase == Phase.OFFLINE || s.phase == Phase.REAL_DEAD
                || s.phase == Phase.RESPAWN_REQUESTED || s.phase == Phase.CLONING) {
            SwordSoulbound.remember(player);
            invalidatePlayerCaches(player.getUUID());
            long e = s.bump(player, Phase.ACTIVE);
            transition(player, "LOGIN", e);
            return e;
        }
        s.phase = Phase.ACTIVE;
        return s.epoch.get();
    }

    /**
     * 【修1018】裸靶带剑判定：我方登记裸靶 + 背包里有 {@code terminalbane:bane_sword} + 总开关开。
     *
     * <p>为什么必须有这一条：修1014 只放开了 HolderWard 的"裸装排除"，但死亡总闸
     * （{@link #allowDeathProgress} / 本方法开头的修862 early-return）仍把裸靶**无条件**放行 ⇒
     * 2026-11-29 11:57 局带剑裸靶被外部模组一刀击杀（修834 摘除）。判据异常按 false（fail-open 到原行为），
     * 绝不能因为异常把空手裸靶变成打不死的靶。
     */
    private static boolean bareSwordWard(ServerPlayer sp) {
        try {
            // 【修1021】总开关读封条快照（DefenseSeal），不直读 BaneConfig ——
            //   桥 /tb/toggle 只改 BaneConfig 字段，改不动封条，关不掉这条免死。
            // 【修1026 · M4】"此刻有剑"改成"已武装"：此刻有剑 OR 最近持剑在宽限期内（对手清包/换包后
            //   紧接一刀仍算武装）；读背包异常时沿用上次结论，不再 fail-open 到"未武装"。
            return PlayerLifecyclePolicy.bareSwordWard(
                    FakeHolderSpawner.isOurs(sp),
                    FakeHolderSpawner.isBareStrict(sp),
                    FakeHolderSwordWard.armedForBare(sp, DefenseSeal.wardHoldGraceMs()),
                    DefenseSeal.bareSwordWard());
        } catch (Throwable t) {
            SilentWatch.note("PlayerLifecycleCoordinator.bareSwordWard", t);
            return false;
        }
    }

    /** 【修1018】死亡审计附加段：非我方假人返回空串，不污染真人死亡审计行。 */
    public static String bareWardAudit(Player player) {
        try {
            if (!(player instanceof ServerPlayer sp) || !FakeHolderSpawner.isOurs(sp)) {
                return "";
            }
            boolean bare = FakeHolderSpawner.isBareStrict(sp);
            boolean sword = FakeHolderSwordWard.hasSword(sp);
            // 【修1026】审计同时给出"已武装"（含宽限/异常兜底），下一局可区分"用户没放剑"与"清包失效"
            boolean armed = FakeHolderSwordWard.armedForBare(sp, DefenseSeal.wardHoldGraceMs());
            return "｜裸靶=" + bare + "/hasSword=" + sword + "/armed=" + armed
                    + "/bareSwordWard=" + PlayerLifecyclePolicy.bareSwordWard(
                            true, bare, armed, DefenseSeal.bareSwordWard())
                    + "/allowDeathProgress=" + allowDeathProgress(sp);
        } catch (Throwable t) {
            SilentWatch.note("PlayerLifecycleCoordinator.bareWardAudit", t);
            return "";
        }
    }

    /** 统一死亡裁决：所有玩家 die/event/Mixin 入口都调此方法，禁止各自复制判据。 */
    public static boolean shouldBlockDeath(Player player, DamageSource source) {
        if (!(player instanceof ServerPlayer sp)) return false;
        // 【2026-12-16】换类修复提到最前：自伤会话/任何判据之前先把被换的类还原（否则后面的读取全是它编的）。
        PlayerAnchor.restoreClassIfNeeded(sp);
        // 【新增 · 2026-12-13】明确的自伤测试入口：放行持剑/金身档的死亡裁决
        // （设计如此：死亡物品在背包期间，持有者的护体免死全部让路；实例绑定见 SelfKillPass.BOUND）
        if (SelfKillPass.active(player)) return false;
        // 【修862】裸装假玩家：**不做任何死亡拦截**，让它正常走原版死亡 → 由 FakeHolderDeathGuard 摘除
        // 【修1018】带我方剑的裸靶（修1014 语义）不在这条例外里：放行它 = BaneGuard.onDeath 永远 cancel 不了，
        //   实测 11-29 11:57 局带剑裸靶被击杀。修1014 的 HolderWard 层必须有机会接管。
        if (FakeHolderSpawner.isOurs(sp) && FakeHolderSpawner.isBareStrict(sp) && !bareSwordWard(sp)) {
            return false;
        }
        // 【修1120】★持剑即不死（最高优先级）★ —— 用户 2026-12-07 16:02 明确要求。
        //   旧链路里 ownSwordHit=true 会直接放行真死（设计给"我方剑打我方假人靶"），
        //   而对手只要让"最近命中过"成立，就能把真人推进 REAL_DEAD（一旦 REAL_DEAD，
        //   deathActive/wardedNow/allowDeathProgress 全部让路，后面每道闸都失效）。
        //   这里把「真人 + 此刻确实持剑」提到所有历史判据之前：不看剑契、不看魂绑、不看宽限、
        //   不看 ownSwordHit，只要手上/副手/背包里有我方剑就否决死亡，并把血拉回、死亡位清零。
        // 【修1142 · v59】金身档"有剑才有金身"：撤销 v58 修1139 的"档位即金身、不要求持剑"。
        //   用户 2026-12-09 21:45 指令："有剑才有金身档" —— 无剑真人不再靠 damageMode=0 免死，
        //   这样没剑就能正常掉虚空死亡（配合 v59 关闭虚空拉回）。修1120 的持剑免死仍保留。
        //   注意：这里只认"此刻确实持剑" holding；魂绑/剑契/宽限那套短时防夺剑保护仍走
        //   structuralActive/protectedNow → hurt HEAD 拦截，不在本否决分支内。
        boolean goldenMode1139 = com.terminalbane.core.BaneConfig.goldenNoDeath
                && com.terminalbane.core.DefenseSeal.damageMode() == 0
                && BaneGuard.holding(sp);
        if (goldenMode1139
                && !com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                && !FakeHolderSpawner.isOurs(sp)
                && DefensePolicy.allowsDeathBlock(sp)) {
            // 【2026-12-15】统一修复入口：换回类/清移除态/真血槽写回 + 校验，不再只调可覆写的 setHealth
            // 【2026-12-16】恢复失败转入 PROTECTED_DYING 重试预算，不无限拦死
            blockWithRecovery(sp);
            HolderWard.noteBlocked();
            GuardEvents.reportThrottled("goldenNoDie1139:" + sp.getId(),
                    "【修1142 金身档不死】已否决 die（金身档｜持剑｜来源="
                            + (source == null ? "无伤害源" : source.getMsgId()) + "）");
            ActionLedger.record("goldenNoDie",
                    sp.getName().getString() + " 金身档否决死亡（来源="
                            + (source == null ? "?" : source.getMsgId()) + "）");
            return true;
        }
        if (com.terminalbane.core.BaneConfig.swallowRealDeath
                && !com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                && !FakeHolderSpawner.isOurs(sp)
                && DefensePolicy.allowsDeathBlock(sp)
                && BaneGuard.holding(sp)) {
            // 【2026-12-15】统一修复入口（见 restoreVitalState）
            blockWithRecovery(sp);
            HolderWard.noteBlocked();
            GuardEvents.reportThrottled("swordNoDie1120:" + sp.getId(),
                    "【修1120 持剑不死】已否决 die（此刻持剑｜来源="
                            + (source == null ? "无伤害源" : source.getMsgId()) + "）");
            ActionLedger.record("swordNoDie",
                    sp.getName().getString() + " 持剑否决死亡（来源="
                            + (source == null ? "?" : source.getMsgId()) + "）");
            return true;
        }
        // 【修966】裸靶豁免：降级换类会把裸靶的类换成 ServerPlayer ⇒ isOurs/isBareStrict 可能瞬间失真，
        //   于是它掉进下面这条"换类窗口一律拒死"里，1.5 秒内砍不死、血还被回填。
        //   结构性身份（我方 new 出来的实例句柄）不受换类影响，用它兜这一层。
        boolean ownBare966 = com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                || FakeHolderSpawner.isBareStrict(sp);
        // 【修906】换类闸：刚被换过类的 500ms 内，任何死亡裁决一律拒绝（把"换类+同 tick 判死"变成无效）
        if (!ownBare966 && com.terminalbane.core.ClassSwapGuard.inSwapWindow(sp)) {
            com.terminalbane.core.ClassSwapGuard.noteBlocked(sp);
            // 【2026-12-15】统一修复入口（换回类 + 清移除态 + 真血槽写回）
            blockWithRecovery(sp);
            return true;
        }
        // 【修663】假玩家**先走自己的分支**：不看"有没有连接"。
        //   旧判据是 connection == null，但 fakeHolderVisible=true（默认）会给假玩家装一个
        //   FakeConnListener ⇒ 这条分支永远不成立（本局 玩家生命周期=会话4：假玩家被当真人拉进会话机）。
        if (FakeHolderWard.active(sp)) {
            // 【修1018】裸靶带剑第一次真正拦下死亡：把"谁、哪几条判据成立"留成证据，
            //   否则现场只能看到"日志说不崩/说不死"而无法自证是哪条闸生效。
            if (FakeHolderSpawner.isBareStrict(sp) && BARE_SWORD_ANNOUNCED.add(sp.getUUID())) {
                GuardEvents.reportThrottled("bareSwordWardOn:" + sp.getUUID(),
                        "§5[元设定权柄] §e【修1018】裸靶 " + sp.getName().getString()
                                + " 带剑免死已接管死亡（isOurs=true｜isBare=true｜hasSword=true｜"
                                + "allowDeathProgress=false）");
                ActionLedger.record("bareSwordWardDeath", sp.getName().getString() + " 带剑裸靶拦下死亡");
            }
            FakeHolderWard.blocked("lifecycle-die", sp);
            return true; // 写前拒绝死亡，不恢复血量或创建实例。
        }
        // 【修668】被换类**不等于**下线：第三方子类会让 isRealPlayer(类伪装) 判 false，
        //   于是一个还在跑的真人掉进下面"无连接 FakePlayer"分支并被放行死亡（本局实证）。
        if (!isOnlinePlayer(sp) && onlineByStructure(sp)) {
            GuardEvents.reportThrottled("lifecycleOnlineByStructure:" + sp.getUUID(),
                    "生命周期：玩家类被换成 " + sp.getClass().getName()
                            + " ⇒ 按结构性在线处理（不当成下线/不当成 FakePlayer）");
        }
        if (!isOnlinePlayer(sp) && !onlineByStructure(sp)) {
            // FakePlayer 没有连接，永远进不了在线会话状态机；持剑诱饵只能走这条受控恢复分支。
            boolean protectedBySword = sp.connection == null && DefensePolicy.allowsDeathBlock(sp)
                    && BaneGuard.holding(sp) && (HolderWard.deathActive(sp) || BaneGuard.protectedNow(sp));
            if (!PlayerLifecyclePolicy.shouldBlockFakePlayerDeath(
                    sp.connection == null, DefensePolicy.allowsDeathBlock(sp), BaneGuard.holding(sp), protectedBySword)) {
                return false;
            }
            try {
                if (!AttributeBaseline.ensureSafeMaxHealth(sp, true)) return false;
                sp.setHealth(Math.max(1.0F, sp.getMaxHealth()));
                sp.deathTime = 0;
                sp.hurtTime = 0;
                sp.hurtMarked = false;
                return true;
            } catch (Throwable t) {
                SilentWatch.note("Lifecycle.fakePlayerRecovery", t);
                return false;
            }
        }
        Session s = session(sp);
        if (s.instance != sp) {
            invalidatePlayerCaches(sp.getUUID());
            s.bump(sp, Phase.ACTIVE);
        } else if (s.levelIdentity != sp.level()) {
            dimensionChanged(sp);
            s = SESSIONS.get(sp.getUUID());
        }
        // 【修668】REAL_DEAD 当初也是被"覆写的 getHealth()=0"骗出来的；真血槽还活着就不认这条死判。
        // 【修669】判活一律走 PlayerAnchor.rawAlive（只读字段 + 真血槽）：sp.isRemoved() 会被
        //   DeathServerPlayer 覆写成恒 true，用它判活等于把真血 20 的玩家判成"已移除"。
        boolean rawAlive = PlayerAnchor.rawAlive(sp);
        if (s.phase == Phase.REAL_DEAD && !rawAlive) return false;
        if (s.phase == Phase.REAL_DEAD) {
            s.phase = Phase.PROTECTED_DYING;   // 真值还活着 ⇒ 回到"保护中待恢复"
            s.changedAt = TrustedClock.monoMillis();
            GuardEvents.reportThrottled("lifecycleRealDeadReopened:" + sp.getUUID(),
                    "生命周期：REAL_DEAD 但真血槽仍 >0 ⇒ 收回死判（之前那次是被覆写的 getHealth() 骗的）");
        }
        if (s.phase == Phase.PROTECTED_DYING) {
            boolean ownSwordHit = WardPass.ownSwordHit(sp, source) || WardPass.ownHitRecent(sp);
            if (ownSwordHit) {
                s.phase = Phase.ACTIVE;
                markRealDeath(sp, "OWN_SWORD_REAL_DEATH");
                return false;
            }
            long now = TrustedClock.monoMillis();
            // 【修668】死亡信号也读真值：DeathServerPlayer 覆写了 isDeadOrDying()=true 与 getHealth()=0，
            //   用它们判"还在死"会让恢复窗口永远合不上（本局就是 20 秒一次循环进 PROTECTED_DYING）。
            boolean deadSignal = !rawAlive || sp.deathTime > 0;
            if (!deadSignal) {
                if (now - s.changedAt < 2000L) return true;
                s.phase = Phase.ACTIVE;
                s.changedAt = now;
                TRANSITIONS.incrementAndGet();
                GuardEvents.reportThrottled("lifecycleProtectedGraceExpired:" + sp.getUUID(),
                        "生命周期：保护恢复窗口届满但玩家健康，解除重生包闸");
                return true;
            }
            // 【修684】★重试必须按**时间**摊开，且**每次尝试都要先标 Reentry**★
            //   两个实测缺陷（2026-11-09 16:09 局）：
            //   ① 旧代码每个 tick 都调一次 recoverProtectedPlayer，而 tick≈50ms ⇒ 5 次预算
            //      在 1.3 秒内烧完（日志：16:09:05 首次失败 293ms → 16:09:06 就 retry-failed）；
            //   ② 本裁决常常跑在**对手的调用栈里**（ExternalEntity#m_8119_ → killPlayer → die），
            //      恢复里的 player.setHealth(...) 会经过我方自己的写血守卫/同步数据守卫，
            //      它们按"栈上最近的第三方帧"判第三方（BaneModRegistry.fromThirdParty 扫 8 帧）
            //      ⇒ **我们自己的修复写入被自己 cancel** ⇒ 真血槽永远 0.0 ⇒ 每次"失败"。
            //      证据：失败自证行「真血槽=0.0｜实际类=ServerPlayer｜移除态=null」——
            //      类已换回、移除态已是 null，唯独血没写进去（那就是被 cancel 的指纹）。
            long sinceAttempt = now - s.lastRecoveryAttemptMs;
            if (s.recoveryAttempts == 0 || sinceAttempt >= RECOVERY_RETRY_GAP_MS) {
                s.lastRecoveryAttemptMs = now;
                if (recoverProtectedPlayer(sp)) return true;
                s.recoveryAttempts++;
            }
            int attempts = s.recoveryAttempts;
            long elapsed = now - s.changedAt;
            if (attempts < RECOVERY_MAX_ATTEMPTS && elapsed < RECOVERY_WINDOW_MS) {
                if (attempts == 1) {
                    reportRecoveryFailure(sp, elapsed);
                }
                return true;   // 仍挡住死亡链，但**不**宣布真死；下一次重试要等够间隔
            }
            s.phase = Phase.ACTIVE;
            markRealDeath(sp, "protected-recovery-retry-failed");
            return false;
        }
        boolean ownSwordHit = WardPass.ownSwordHit(sp, source) || WardPass.ownHitRecent(sp);
        // 【修685】hasPact 补"魂绑身份"：对手第一步是夺剑/换背包，holding 会瞬间为假；
        //   protectedNow 那边也已接入魂绑 —— 两处都补，死亡拦截才成立。
        boolean hasPact = BaneGuard.holding(sp) || SwordPact.active(sp) || SwordSoulbound.isBound(sp.getUUID());
        boolean protectedByWard = HolderWard.deathActive(sp) || BaneGuard.protectedNow(sp);
        if (!protectedByWard && sp.connection == null && BaneGuard.holding(sp)) {
            protectedByWard = true;
        }
        boolean block = PlayerLifecyclePolicy.shouldBlockDeath(true, isOnlinePlayer(sp), ownSwordHit,
                DefensePolicy.allowsDeathBlock(sp), hasPact, protectedByWard);
        if (!block) {
            markRealDeath(sp, ownSwordHit ? "own-sword" : "unprotected");
            return false;
        }
        markProtectedDying(sp);
        Session pending = SESSIONS.get(sp.getUUID());
        if (pending != null && pending.instance == sp) {
            pending.lastRecoveryAttemptMs = TrustedClock.monoMillis();
        }
        if (recoverProtectedPlayer(sp)) return true;
        // 【修684】★一次失败不再直接写 REAL_DEAD★（旧行为是单向门：之后所有护体闸一起让路）
        //   把这次记为第 1 次尝试，仍挡住死亡链；由上面 PROTECTED_DYING 分支在
        //   4 秒 / 24 次窗口内继续救。超时才放行原版死亡链 —— 绝不把假保护变成永久卡死。
        if (pending != null && pending.instance == sp) {
            pending.recoveryAttempts = 1;
            reportRecoveryFailure(sp, 0L);
        }
        return true;
    }

    /** 保护态死亡：立刻恢复玩家，不等待客户端伪重生包或 LivingDeathEvent。 */
    private static void markProtectedDying(ServerPlayer player) {
        Session s = session(player);
        if (s.instance != player) {
            invalidatePlayerCaches(player.getUUID());
            s.bump(player, Phase.ACTIVE);
        }
        if (s.phase != Phase.PROTECTED_DYING) {
            s.phase = Phase.PROTECTED_DYING;
            s.changedAt = TrustedClock.monoMillis();
            s.protectedRespawnUntil = s.changedAt + 5000L;
            s.recoveryAttempts = 0;   // 【修681】新的一次死亡事务：重试预算归零
            TRANSITIONS.incrementAndGet();
            GuardEvents.reportThrottled("lifecycleProtectedDying:" + player.getUUID(),
                    "生命周期：进入 PROTECTED_DYING（服务端即时恢复，拒绝自动重生克隆）");
        }
    }

    private static void queueProtectedRecovery(ServerPlayer player, Session session) {
        if (player == null || session == null || session.recoveryQueued) return;
        net.minecraft.server.MinecraftServer server = player.getServer();
        if (server == null) return;
        synchronized (session) {
            if (session.recoveryQueued) return;
            session.recoveryQueued = true;
        }
        server.execute(() -> {
            try {
                if (SESSIONS.get(player.getUUID()) != session || session.instance != player
                        || !isOnlinePlayer(player) || session.phase != Phase.PROTECTED_DYING) return;
                boolean recovered = recoverProtectedPlayer(player);
                if (!recovered && session.phase == Phase.PROTECTED_DYING) {
                    session.phase = Phase.ACTIVE;
                    markRealDeath(player, "protected-recovery-unavailable");
                }
            } catch (Throwable t) {
                SilentWatch.note("Lifecycle.queuedRecovery", t);
            } finally {
                session.recoveryQueued = false;
            }
        });
    }

    /**
     * 【修681】恢复失败时把**真值**一次说清（只报一次/每次死亡事务）。
     *
     * <p>为什么必须报：13:26 局只留下一句 protected-recovery-retry-failed，看不出到底卡在
     * 血槽、移除态还是类指针上；而 `修466` 那行"血量 20.0 → 0.0"读的是**可被覆写**的
     * getHealth()，很可能是 DeathServerPlayer 编出来的假 0（L-101 同类）。
     * 这里全部走真值：真血槽 / removalReason 字段 / 实际类 / 最大生命。
     */
    private static void reportRecoveryFailure(ServerPlayer sp, long elapsedMs) {
        try {
            float raw;
            try {
                raw = FakeHolderDataGuard.rawHealth(sp);
            } catch (Throwable t) {
                raw = Float.NaN;
            }
            Entity.RemovalReason reason = PlayerAnchor.removalReasonOf(sp);
            String cls = sp.getClass().getName();
            float max;
            try {
                max = sp.getMaxHealth();
            } catch (Throwable t) {
                max = Float.NaN;
            }
            GuardEvents.reportThrottled("lifecycleRecoveryFail:" + sp.getUUID(),
                    "生命周期：首次保护恢复失败 ⇒ 将在窗口内重试｜真血槽=" + raw
                            + "｜最大生命=" + max + "｜移除态=" + (reason == null ? "null" : reason.name())
                            + "｜实际类=" + cls + "｜已过=" + elapsedMs + "ms");
        } catch (Throwable t) {
            SilentWatch.note("Lifecycle.reportRecoveryFailure", t);
        }
    }

    /**
     * 【2026-12-16】拦截后的统一修复 + 失败转恢复预算。
     * <p>旧实现 `restoreVitalState(sp); return true;` 忽略返回值：恢复持续失败时会一直拦死、
     * 但没有 PROTECTED_DYING 的 4 秒/24 次退出路径（可能软锁）。这里失败时标 PROTECTED_DYING
     * 并立即再尝试一次恢复；后续由该分支的重试预算裁决，超时放行原版死亡。
     */
    private static void blockWithRecovery(ServerPlayer sp) {
        try {
            if (restoreVitalState(sp)) {
                return;
            }
            markProtectedDying(sp);
            Session pending = SESSIONS.get(sp.getUUID());
            if (pending != null && pending.instance == sp) {
                pending.recoveryAttempts = Math.max(1, pending.recoveryAttempts);
            }
            boolean recovered = recoverProtectedPlayer(sp);
            GuardEvents.reportThrottled("lifecycleRestoreFallback:" + sp.getUUID(),
                    "生命周期：死亡拦截后统一恢复失败 ⇒ 转 PROTECTED_DYING 重试预算（立即重试="
                            + recovered + "）");
        } catch (Throwable t) {
            SilentWatch.note("Lifecycle.blockWithRecovery", t);
        }
    }

    /**
     * 【2026-12-15】拦截死亡后的统一修复入口：把真值状态修回原状并验证。
     *
     * <p>旧实现的金身/持剑/换类分支只调 {@code setHealth(max)} + 清死亡计时：不换回类、
     * 不清被直写的 removalReason、不校验真血槽（setHealth 可能被覆写或被自家闸吞掉）。
     * 对手先直写移除态或换类再调 die 时，这些分支返回“已拦”，人却已经不在世界里。
     *
     * <p>成功判据只看 {@link PlayerAnchor#rawAlive}（真血槽 + 移除态字段）；
     * 虚拟 {@code getHealth/setHealth} 只用于同步显示。
     */
    private static boolean restoreVitalState(ServerPlayer sp) {
        try {
            PlayerAnchor.repair(sp);
            if (!AttributeBaseline.ensureSafeMaxHealth(sp, true)) {
                return rawAliveSafe(sp);
            }
            Reentry.enter();
            try {
                float max = sp.getMaxHealth();
                if (!(max > 0.0F) || !Float.isFinite(max)) {
                    max = 1.0F;
                }
                float want = Math.max(1.0F, max);
                try {
                    sp.setHealth(want);
                } catch (Throwable t) {
                    SilentWatch.note("Lifecycle.restoreVital.setHealth", t);
                }
                float after = FakeHolderDataGuard.rawHealth(sp);
                if (!(after > 0.0F)) {
                    boolean rawWrote = FakeHolderDataGuard.writeRaw(sp, want);
                    GuardEvents.reportThrottled("lifecycleRestoreRaw:" + sp.getUUID(),
                            "生命周期：死亡拦截后 setHealth 未落地（真血槽=" + after
                                    + "）⇒ 直写回 " + want + "｜类="
                                    + sp.getClass().getSimpleName() + "｜raw=" + rawWrote);
                }
                sp.deathTime = 0;
                sp.hurtTime = 0;
                sp.hurtMarked = false;
            } finally {
                Reentry.exit();
            }
            return rawAliveSafe(sp);
        } catch (Throwable t) {
            SilentWatch.note("Lifecycle.restoreVitalState", t);
            return rawAliveSafe(sp);
        }
    }

    private static boolean rawAliveSafe(ServerPlayer sp) {
        try {
            return PlayerAnchor.rawAlive(sp);
        } catch (Throwable t) {
            SilentWatch.note("Lifecycle.rawAliveSafe", t);
            return false;
        }
    }

    private static boolean recoverProtectedPlayer(ServerPlayer player) {
        // 【修669】★恢复前必须先"把死亡态修回原状"★：换回类、按回 deathTime、清掉被直写的 removalReason。
        //   2026-11-08 14:36 局实证：日志里 "真人护体：…已换回原版" 的下一条就是 "protected-recovery-retry-failed"
        //   —— 类回原版了，但 DeathServerPlayer.baseTick 早就把 removalReason 写成 DISCARDED，
        //   而本方法的成功判据读 isRemoved()（= removalReason != null）⇒ 永远判"救不回来"。
        PlayerAnchor.repair(player);
        if (!AttributeBaseline.ensureSafeMaxHealth(player, true)) {
            GuardEvents.reportThrottled("lifecycleMaxHealthInvalid:" + player.getUUID(),
                    "生命周期：无法取得有效 max_health，放行原版死亡链以避免假保护软锁");
            return false;
        }
        // 【修684】★必须先标 Reentry 再写★：本方法经常在**对手调用栈**里执行（die() 由它触发），
        //   而 setHealth 会经过我方 LivingEntityHealthGateMixin / SynchedEntityDataGuardMixin；
        //   那两道闸对"栈上 8 帧内出现第三方帧"的写入一律 cancel（防对手夹帧绕过）——
        //   我们自己的修复写入正好满足这个形状 ⇒ 血永远写不进去。
        //   Reentry 是这两道闸唯一认可的"自己人修复动作"标记（见 Reentry 类注释）。
        Reentry.enter();
        // 【修685】分步自证：恢复失败时能一句话看出卡在哪一步（旧版只知道"失败"，
        //   16:09 局只能靠"类已换回/移除态 null/血还是 0"反推是 setHealth 被吞）。
        String step = "repair";
        try {
            step = "setHealth";
            float max = player.getMaxHealth();
            if (!(max > 0.0F) || !Float.isFinite(max)) {
                max = 1.0F;
            }
            player.setHealth(max);
            // 【修685】写入验证 + 兜底：setHealth 再被任何一层吞掉（守卫/覆写/属性钳制），
            //   就直接在真血槽上写一次（writeRaw 自带 Reentry）；不靠"调用成功"当"已经生效"。
            float after = FakeHolderDataGuard.rawHealth(player);
            if (!(after > 0.0F)) {
                boolean rawWrote = FakeHolderDataGuard.writeRaw(player, Math.max(1.0F, max));
                GuardEvents.reportThrottled("lifecycleRawFallback:" + player.getUUID(),
                        "生命周期：setHealth 未落地（真血槽=" + after + "）⇒ 直接写回 " + Math.max(1.0F, max)
                                + "｜类=" + player.getClass().getSimpleName() + "｜raw=" + rawWrote);
            }
            step = "deathTime";
            player.deathTime = 0;
            player.hurtTime = 0;
            player.hurtMarked = false;
            player.fallDistance = 0.0F;
            player.setRemainingFireTicks(0);
            // 【修693】connection 不是护体的先决条件：对手把 connection 换成会抛异常的桩时，
            //   旧代码在 teleport/send 抛异常 ⇒ 整个 recover 返回 false ⇒ 24 次预算烧完 ⇒ REAL_DEAD。
            //   现在这两步各自兜异常，恢复是否成功仍只看真血槽/移除态。
            step = "teleport";
            try {
                if (player.connection != null) {
                    player.connection.teleport(player.getX(), player.getY(), player.getZ(),
                            player.getYRot(), player.getXRot());
                }
            } catch (Throwable t) {
                GuardEvents.reportThrottled("lifecycleRecoverTeleport:" + player.getUUID(),
                        "生命周期：恢复时 connection.teleport 异常（不消耗重试预算，继续按真血槽判定）｜"
                                + t.getClass().getSimpleName());
                SilentWatch.note("Lifecycle.recoverTeleport", t);
            }
            step = "sendHealth";
            try {
                if (player.connection != null) {
                    player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHealthPacket(
                            player.getHealth(), player.getFoodData().getFoodLevel(),
                            player.getFoodData().getSaturationLevel()));
                }
            } catch (Throwable t) {
                GuardEvents.reportThrottled("lifecycleRecoverSend:" + player.getUUID(),
                        "生命周期：恢复时 connection.send 异常（不消耗重试预算，继续按真血槽判定）｜"
                                + t.getClass().getSimpleName());
                SilentWatch.note("Lifecycle.recoverSend", t);
            }
            Session session = SESSIONS.get(player.getUUID());
            if (session != null && session.instance == player && session.phase == Phase.PROTECTED_DYING) {
                session.protectedRespawnUntil = TrustedClock.monoMillis() + 5000L;
            }
            // 【修668】★成功判据必须读"真血槽"，不能读 getHealth()/isDeadOrDying()★：
            //   对手模组把玩家换成 DeathServerPlayer（ServerPlayer 的子类），它覆写了
            //   getHealth()=0、isDeadOrDying()=true ⇒ 旧判据恒 false ⇒ 每次恢复都被判"救不回来"
            //   ⇒ markRealDeath(protected-recovery-retry-failed) ⇒ 放行原版死亡链 ⇒ 克隆重生。
            //   本局（2026-11-08 12:35）日志实证：写血守卫已拦下 ExternalEntity 的 setHealth(0)，
            //   真血槽是 20.0，却被这两个覆写骗成"救不回来"。
            // 【修669】判据用 repair() 之后的真值（它与这里同一个口径：字段 + 真血槽）。
            return PlayerAnchor.rawAlive(player);
        } catch (Throwable t) {
            GuardEvents.reportThrottled("lifecycleRecoverStep:" + player.getUUID(),
                    "生命周期：保护恢复在步骤「" + step + "」抛异常 ⇒ "
                            + t.getClass().getName() + ": " + t.getMessage());
            SilentWatch.note("Lifecycle.recoverProtected", t);
            return false;
        } finally {
            Reentry.exit();
        }
    }

    /** True only while a server-confirmed protected recovery is active or its health-sync grace remains. */
    public static boolean protectedRecoveryPending(UUID id) {
        if (id == null) return false;
        Session s = SESSIONS.get(id);
        if (s == null) return false;
        if (s.phase == Phase.PROTECTED_DYING) return true;
        return s.phase == Phase.ACTIVE && TrustedClock.monoMillis() <= s.protectedRespawnUntil;
    }

    /**
     * 【修680】服务端 tick 发布当前会话原玩家的真值。客户端只读不可变快照，
     * 不从渲染线程触碰 ServerPlayer、PlayerList 或其同步数据。
     */
    public static void publishProtectedVitals(ServerPlayer sp) {
        if (sp == null) return;
        Session s = SESSIONS.get(sp.getUUID());
        if (s == null || s.instance != sp) return;
        long now = TrustedClock.monoMillis();
        boolean recovering = s.phase == Phase.PROTECTED_DYING && now - s.changedAt <= 5000L;
        boolean grace = s.phase == Phase.ACTIVE && now <= s.protectedRespawnUntil;
        if (!DefensePolicy.enabled() || (!recovering && !grace)
                || FakeHolderSpawner.isOurs(sp) || !onlineByStructure(sp) || !PlayerAnchor.rawAlive(sp)) {
            s.publishedVitals = null;
            return;
        }
        float health = FakeHolderDataGuard.rawHealth(sp);
        if (!Float.isFinite(health) || health <= 0.0F) {
            s.publishedVitals = null;
            return;
        }
        // 食物对象若被换成第三方子类，不把可覆写的读值当作权威。血量真值仍可单独发布。
        net.minecraft.world.food.FoodData foodData = sp.getFoodData();
        int food = foodData != null && foodData.getClass() == net.minecraft.world.food.FoodData.class
                ? foodData.getFoodLevel() : 0;
        s.publishedVitals = new ProtectedVitals(sp, s.epoch.get(), now, health, food);
    }

    /** 仅返回原实例/epoch 匹配且 1 秒内发布的快照；真实死亡或窗口过期立刻失效。 */
    public static ProtectedVitals protectedClientVitals(UUID id) {
        if (id == null || !DefensePolicy.enabled()) return null;
        Session s = SESSIONS.get(id);
        if (s == null) return null;
        ProtectedVitals v = s.publishedVitals;
        long now = TrustedClock.monoMillis();
        if (v == null || v.instance != s.instance || v.epoch != s.epoch.get()
                || now - v.sampledAt < 0L || now - v.sampledAt > 1000L) return null;
        boolean recovering = s.phase == Phase.PROTECTED_DYING && now - s.changedAt <= 5000L;
        boolean grace = s.phase == Phase.ACTIVE && now <= s.protectedRespawnUntil;
        return recovering || grace ? v : null;
    }

    /** Re-send health state while the client catches up after a death-screen recovery. Server thread only. */
    public static void syncProtectedHealth(ServerPlayer player) {
        if (player == null || !isOnlinePlayer(player)) return;
        Session s = SESSIONS.get(player.getUUID());
        long now = TrustedClock.monoMillis();
        if (s == null || s.instance != player || s.phase != Phase.ACTIVE
                || now > s.protectedRespawnUntil || now - s.lastClientHealthSync < 500L) return;
        if (!AttributeBaseline.ensureSafeMaxHealth(player, true)) return;
        // 【修684】同上：同步也走我方的写血闸，必须标 Reentry，否则在对手栈里同样写不进去。
        Reentry.enter();
        try {
            player.setHealth(Math.max(player.getHealth(), player.getMaxHealth()));
            player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHealthPacket(
                    player.getHealth(), player.getFoodData().getFoodLevel(), player.getFoodData().getSaturationLevel()));
            s.lastClientHealthSync = now;
        } catch (Throwable t) {
            SilentWatch.note("Lifecycle.syncProtectedHealth", t);
        } finally {
            Reentry.exit();
        }
    }

    /** 当前实例是否处于明确的真实死亡链（供读取锚定/移除闸放行原版流程）。 */
    public static boolean allowDeathProgress(Player player) {
        if (!(player instanceof ServerPlayer sp)) return false;
        // 【新增 · 2026-12-13】自伤测试：绕过持剑/金身/吞真死的拒绝，直接认真实死亡
        if (SelfKillPass.active(player)) return true;
        // 【修663e】我方生成的假玩家**永远**不进入"真实死亡"流程。
        //   2026-11-06 00:2x 局：它一旦被标成 REAL_DEAD，所有护体闸（移除/写血/免死）都会按设计放行
        //   ⇒ 实体被摘掉，我们只能在后面"换新"（=复活，用户明确不要）。
        //   从源头堵：它没有"真实死亡"这回事；合法消失只有用户点「移除全部假玩家」（removing()）。
        if (FakeHolderSpawner.isOurs(sp)) {
            // 【修862】裸装（无防御）假玩家例外：它本来就该被打死，死后由 FakeHolderDeathGuard 立刻摘除。
            //   修663e 那条"假玩家永远不进真实死亡流程"针对的是**有防御的**假玩家（进了就会被摘掉=要复活）。
            // 【修1018】但"裸靶 + 我方剑"（修1014 语义）＝已武装 ⇒ 不再走这条例外：这条是死亡链最前面的闸，
            //   它一返回 true，ServerPlayerDieMixin/LivingWardMixin/PlayerAnchor/HolderWard 全部按"真死"让路。
            return PlayerLifecyclePolicy.bareAllowsDeathProgress(
                    true, FakeHolderSpawner.isBareStrict(sp), bareSwordWard(sp));
        }
        // 无连接的 FakePlayer 从不属于在线会话；绝不能被当成“真实死亡”而放行防护。
        if (sp.connection == null) return false;
        // 【修1142 · v59】金身档真人 + 此刻持剑 ⇒ 永不进入/维持 REAL_DEAD。
        //   allowDeathProgress=true 是整条护体链的总让路开关，这里直接按住，避免被推进 REAL_DEAD 后全链失效。
        //   v58 修1139 曾不要求持剑；v59 按用户"有剑才有金身档"加回 holding —— 无剑真人可正常推进死亡。
        if (com.terminalbane.core.BaneConfig.goldenNoDeath
                && com.terminalbane.core.DefenseSeal.damageMode() == 0
                && BaneGuard.holding(sp)
                && !com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                && !FakeHolderSpawner.isOurs(sp)
                && DefensePolicy.allowsDeathBlock(sp)) {
            return false;
        }
        // 【修1120】真人 + 此刻持剑 ⇒ 不允许进入/维持"真实死亡推进"。
        //   原因：allowDeathProgress=true 是**整条护体链的总让路开关**（deathActive / wardedNow /
        //   移除闸 / 写血闸全部按它让路）。对手把真人推进 REAL_DEAD 之后，即使把剑塞回手里，
        //   旧实现也不会退出 REAL_DEAD ⇒ 表现为"手里拿着剑照样死、界面照样弹"。
        //   这里把"此刻持剑"作为退出条件：返回 false ⇒ BaneGuard 每 tick 的死亡位哨兵重新接管
        //   （血拉回、deathTime 归零），observe 下一 tick 看到"REAL_DEAD 但真血槽 >0"就会收回 ACTIVE。
        if (com.terminalbane.core.BaneConfig.swallowRealDeath
                && !com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                && !FakeHolderSpawner.isOurs(sp)
                && DefensePolicy.allowsDeathBlock(sp)
                && BaneGuard.holding(sp)) {
            return false;
        }
        Session s = SESSIONS.get(sp.getUUID());
        return s != null && s.instance == sp && s.phase == Phase.REAL_DEAD;
    }

    public static boolean allowDeathProgress(Entity entity) {
        return entity instanceof Player player && allowDeathProgress(player);
    }

    /** 保护恢复及血量同步期间的窗口：丢弃客户端迟到包并允许客户端关闭陈旧死亡界面。 */
    public static boolean suppressLateRespawn(ServerPlayer player) {
        if (player == null) return false;
        Session s = SESSIONS.get(player.getUUID());
        if (s == null || s.instance != player || s.phase != Phase.ACTIVE) return false;
        return TrustedClock.monoMillis() <= s.protectedRespawnUntil;
    }

    private static void markRealDeath(ServerPlayer player, String reason) {
        // 【修693】私有方法也能被反射调用：这条是“真死放行”的总闸，必须同样过调用者闸。
        if (!CallerGuard.isImmediateInternalCaller()) {
            CallerGuard.report("PlayerLifecycleCoordinator.markRealDeath", "外部置位 REAL_DEAD（私有入口）");
            return;
        }
        Session s = session(player);
        if (s.phase != Phase.REAL_DEAD) {
            SwordSoulbound.remember(player);
            invalidatePlayerCaches(player.getUUID());
            long e = s.bump(player, Phase.REAL_DEAD);
            transition(player, reason, e);
        }
    }

    /** 真正放行死亡时进入 REAL_DEAD，清除旧实例的派生缓存，避免后续 tick 继续操作尸体。 */
    public static void markRealDeath(Player player, DamageSource source) {
        // 【修693】REAL_DEAD 是“真死要认”的放行态：外部调用 = 一键把护体全部让路。
        if (!CallerGuard.isImmediateInternalCaller()) {
            CallerGuard.report("PlayerLifecycleCoordinator.markRealDeath", "外部置位 REAL_DEAD");
            return;
        }
        if (!(player instanceof ServerPlayer sp) || !isOnlinePlayer(sp)) return;
        String reason = WardPass.ownSwordHit(sp, source) || WardPass.ownHitRecent(sp)
                ? "OWN_SWORD_REAL_DEATH" : "REAL_DEATH";
        markRealDeath(sp, reason);
    }

    /** 每 tick 观察：保护态恢复到正常血量后才解除重生包闸。 */
    public static void observe(ServerPlayer player) {
        // 【修693】通用换类恢复：未知子类覆写 die/setHealth 时，至少每 tick 把类指针换回原版。
        PlayerAnchor.restoreClassIfNeeded(player);
        // 【修1218】类伪装/名单尚未登记的 CLONING 实例，isOnlinePlayer 可能假阴性 ⇒
        //   observe 直接 return，CLONING 永远没有出口。结构在线（有连接 + PlayerList 按 UUID 就是它）兜底。
        boolean structuralOnline = onlineByStructure(player);
        if (!isOnlinePlayer(player) && !structuralOnline) return;
        Session s = session(player);
        if (s.phase == Phase.OFFLINE) {
            long e = s.bump(player, Phase.ACTIVE);
            transition(player, "ONLINE_OBSERVED", e);
            return;
        }
        if (s.instance != player) {
            invalidatePlayerCaches(player.getUUID());
            s.bump(player, Phase.ACTIVE);
            return;
        }
        if (s.phase == Phase.CLONING && (isOnlinePlayer(player) || structuralOnline)) {
            s.phase = Phase.ACTIVE;
            s.levelIdentity = player.level();
            s.changedAt = TrustedClock.monoMillis();
            TRANSITIONS.incrementAndGet();
            GuardEvents.reportThrottled("lifecycleCloneObserved:" + player.getUUID(),
                    "生命周期：Clone 已在 PlayerList 登记（epoch=" + s.epoch.get() + "）");
            return;
        }
        if (s.levelIdentity != player.level()) {
            dimensionChanged(player);
            return;
        }
        // 【修1109】★REAL_DEAD 但真人已被复活 ⇒ 当场收回死判★
        //   12-05 局实锤：14:06:30 玩家在“无剑”状态被标 REAL_DEAD（unprotected），
        //   外部工具 立刻把真人拉回 20 血；但旧状态机只在 shouldBlockDeath（下一次“死亡”调用）
        //   才会重开 REAL_DEAD ⇒ 之后 9 分钟里：
        //     · allowDeathProgress=true ⇒ BaneGuard.onPlayerTick 每 tick 早退
        //       （防御心跳停摆 549 秒、回血/补剑/护盾/清负面全停）；
        //     · 所有 Mixin 死亡闸按“真死”让路（护体等于被静默关掉）。
        //   判据只用真值：rawAlive（读 removalReason + 原生血槽），不读可被覆写的方法。
        if (s.phase == Phase.REAL_DEAD && PlayerAnchor.rawAlive(player)
                && player.getHealth() > 0.0F && !player.isRemoved()) {
            s.phase = Phase.ACTIVE;
            s.changedAt = TrustedClock.monoMillis();
            s.recoveryAttempts = 0;
            TRANSITIONS.incrementAndGet();
            GuardEvents.reportThrottled("lifecycleRealDeadRevived:" + player.getUUID(),
                    "生命周期：REAL_DEAD 但真人已被复活（rawAlive+血>0）⇒ 收回死判，恢复防御链");
        }
        if (s.phase == Phase.PROTECTED_DYING && !player.isDeadOrDying()
                && !player.isRemoved() && player.getHealth() > 0.0F) {
            s.phase = Phase.ACTIVE;
            s.changedAt = TrustedClock.monoMillis();
            TRANSITIONS.incrementAndGet();
            GuardEvents.reportThrottled("lifecycleProtectedRecovered:" + player.getUUID(),
                    "生命周期：PROTECTED_DYING → ACTIVE（服务端恢复完成）");
        }
        // 【修1109】ACTIVE 但死亡计时残留 ⇒ 清零。
        //   BaneGuard.onPlayerTick 的“真死链交回原版”早退判据里有 `deathTime > 0`；
        //   第三方复活只写血、不归零 deathTime 时，每 tick 都会早退 ⇒ 防御心跳/维护链再次静默停摆。
        if (s.phase == Phase.ACTIVE && player.deathTime > 0 && player.getHealth() > 0.0F
                && !player.isRemoved()) {
            int oldDeathTime = player.deathTime;
            player.deathTime = 0;
            player.hurtTime = 0;
            player.hurtMarked = false;
            GuardEvents.reportThrottled("lifecycleDeathTimeStuck:" + player.getUUID(),
                    "生命周期：ACTIVE 但死亡计时残留=" + oldDeathTime + "（人已活）⇒ 清零，恢复每 tick 维护链");
        }
    }

    /** 服务端处理客户端重生请求；只有真实死亡信号能推进会话状态。 */
    public static boolean allowRespawn(ServerPlayer player) {
        if (player == null) return true;
        Session s = existingSession(player);
        if (s == null || s.instance != player) return true;
        long now = TrustedClock.monoMillis();
        boolean ownSwordHit = WardPass.ownHitRecent(player);
        boolean removed = player.isRemoved();
        boolean deadSignal = removed || player.isDeadOrDying() || player.getHealth() <= 0.0F
                || player.deathTime > 0;
        if (!deadSignal) return false; // 活着的会话无论 phase 如何都不能被陈旧包克隆。
        if (s.phase == Phase.PROTECTED_DYING && !ownSwordHit) {
            queueProtectedRecovery(player, s);
            return false;
        }
        if (s.phase == Phase.RESPAWN_REQUESTED && !removed
                && now - s.changedAt < 3000L) {
            return false; // 同一死亡事务里的重复/排队包只允许消费一次。
        }
        if (s.phase == Phase.RESPAWN_REQUESTED && now - s.changedAt >= 3000L) {
            s.phase = Phase.REAL_DEAD; // 有界重试：原版未完成实例替换时恢复可重试。
        }
        boolean lifecycleTransition = s.phase == Phase.CLONING || s.phase == Phase.DIMENSION_CHANGE;
        // 【修684】★REAL_DEAD 不再算"保护态"★
        //   2026-11-09 16:09 局：16:09:06 已 markRealDeath（重试烧完），但这一句仍把 REAL_DEAD
        //   当 protectedDying ⇒ 重生包被永久拒绝；而同一秒客户端死亡界面已被"假死防护"关掉
        //   ⇒ 玩家既不能点重生、也没有界面可点：整整 55 秒卡在"已死未重生"，
        //   对手每 tick 再调一次 die()（1011 条「3itfrc死了」），客户端 3fps。
        //   "真死要认"包含"允许它正常重生"：REAL_DEAD 之后只按原版语义走路。
        boolean protectedDying = s.phase == Phase.PROTECTED_DYING;
        boolean lateGrace = suppressLateRespawn(player);
        boolean respawnRequestedRecently = s.phase == Phase.RESPAWN_REQUESTED
                && !removed && now - s.changedAt < 3000L;
        if (!ownSwordHit && (PlayerLifecyclePolicy.rejectRespawn(true, removed, false,
                protectedDying, lifecycleTransition, lateGrace, respawnRequestedRecently)
                || PlayerLifecyclePolicy.shouldBlockRespawnPacket(true, removed, deadSignal, false,
                protectedDying, lifecycleTransition, lateGrace, respawnRequestedRecently))) {
            RESPAWN_REJECTS.incrementAndGet();
            GuardEvents.reportThrottled("lifecycleRespawnReject:" + player.getUUID(),
                    "生命周期：拒绝保护态 PERFORM_RESPAWN（epoch=" + s.epoch.get() + "）");
            return false;
        }
        if (!deadSignal) return true; // 活着的旧客户端包不能触发克隆。
        if (s.phase != Phase.REAL_DEAD && s.phase != Phase.RESPAWN_REQUESTED) {
            markRealDeath(player, ownSwordHit ? "OWN_SWORD_RESPAWN" : "RESPAWN_PACKET_DEAD");
            s = SESSIONS.get(player.getUUID());
        }
        if (s != null && s.instance == player && s.phase != Phase.RESPAWN_REQUESTED) {
            s.phase = Phase.RESPAWN_REQUESTED;
            s.changedAt = TrustedClock.monoMillis();
            TRANSITIONS.incrementAndGet();
        }
        return true;
    }

    /** Clone：新实例获得新 epoch，旧实例的所有按 UUID 缓存先失效。 */
    public static long clone(Player oldPlayer, Player nextPlayer, boolean wasDeath) {
        if (!(nextPlayer instanceof ServerPlayer next)) return 0L;
        UUID id = next.getUUID();
        if (!(oldPlayer instanceof ServerPlayer)) return 0L;
        Session s = session(next);
        invalidatePlayerCaches(id);
        long e = s.bump(next, Phase.CLONING);
        transition(next, "CLONE_START:" + wasDeath, e);
        // 生命周期事件的原版克隆/重生提交尚未全部完成；后续 PlayerRespawnEvent 才进入 ACTIVE。
        return e;
    }

    /** 重生完成事件：克隆阶段提交为 ACTIVE，恢复资源与位置同步只能从这里开始。 */
    public static long respawnCommitted(ServerPlayer player) {
        // 【修1218】与 observe 同口径：结构在线也算在线，避免重生提交时 CLONING 无出口。
        if (!isOnlinePlayer(player) && !onlineByStructure(player)) return 0L;
        Session s = session(player);
        // 【修1218】CLONING 超过 3 秒仍没收到 PlayerRespawnEvent ⇒ 强制转 ACTIVE，
        //   否则"已重生但状态机卡在克隆"会让后续重生包一直被拒。
        if (s.phase == Phase.CLONING
                && TrustedClock.monoMillis() - s.changedAt > 3000L) {
            GuardEvents.reportThrottled("lifecycleCloneStuck:" + player.getUUID(),
                    "生命周期：CLONING 停留超过 3 秒 ⇒ 强制转 ACTIVE（防重生包永久被拒）");
        }
        if (s.instance != player || s.phase == Phase.CLONING || s.phase == Phase.RESPAWN_REQUESTED
                || s.phase == Phase.REAL_DEAD || s.phase == Phase.OFFLINE) {
            if (s.instance != player) invalidatePlayerCaches(player.getUUID());
            long e = s.bump(player, Phase.ACTIVE);
            transition(player, "RESPAWN_COMMITTED", e);
            return e;
        }
        s.phase = Phase.ACTIVE;
        s.changedAt = TrustedClock.monoMillis();
        return s.epoch.get();
    }

    /** 换维度同样换 epoch；Forge 事件与 level 观察可能同拍到达，按 level identity 幂等。 */
    public static long dimensionChanged(ServerPlayer player) {
        if (!isOnlinePlayer(player)) return 0L;
        Session s = session(player);
        Object level = player.level();
        if (s.instance == player && s.levelIdentity == level && s.phase == Phase.ACTIVE) {
            return s.epoch.get();
        }
        invalidatePlayerCaches(player.getUUID());
        long e = s.bump(player, Phase.DIMENSION_CHANGE);
        s.phase = Phase.ACTIVE;
        transition(player, "DIMENSION_ACTIVE", e);
        return e;
    }

    /** 登出：移除会话并清理所有玩家级派生缓存。 */
    public static void logout(ServerPlayer player) {
        if (player == null) return;
        UUID id = player.getUUID();
        invalidatePlayerCaches(id);
        Session s = SESSIONS.remove(id);
        if (s != null) {
            s.phase = Phase.OFFLINE;
            TRANSITIONS.incrementAndGet();
        }
        GuardEvents.reportThrottled("lifecycleLogout:" + id, "生命周期：玩家会话已清理");
    }

    /** 服务端停止时清空会话，不保留跨世界状态。 */
    public static void clearAll() {
        for (UUID id : SESSIONS.keySet()) {
            invalidatePlayerCaches(id);
        }
        SESSIONS.clear();
    }

    private static void invalidatePlayerCaches(UUID id) {
        if (id == null) return;
        try { PositionGuard.reset(id); } catch (Throwable ignored) { /* 坐标快照失败不阻断生命周期 */ }
        try { SwordPact.clear(id); } catch (Throwable ignored) { /* 剑契清理失败下一入口重试 */ }
        try { SwordShield.clear(id); } catch (Throwable ignored) { /* 护盾清理失败不阻断生命周期 */ }
        try { CompanionAnchor.forget(id); } catch (Throwable ignored) { /* 锚点清理失败不阻断生命周期 */ }
        try { InventoryPulse.forget(id); } catch (Throwable ignored) { /* 背包脉冲清理失败不阻断生命周期 */ }
        try { InventoryGuard.forgetPlayer(id); } catch (Throwable ignored) { /* 背包缓存清理失败不阻断生命周期 */ }
        try { ContainerObjectGuard.reset(id); } catch (Throwable ignored) { /* 容器基线清理失败不阻断生命周期 */ }
        try { VoidPlatformGuard.forget(id); } catch (Throwable ignored) { /* 平台缓存清理失败不阻断生命周期 */ }
        try { ChunkTrackingHeal.forget(id); } catch (Throwable ignored) { /* 追踪缓存清理失败不阻断生命周期 */ }
        try { WorldHealthCanary.forget(id); } catch (Throwable ignored) { /* 健康缓存清理失败不阻断生命周期 */ }
        try { AbilityBaseline.forget(id); } catch (Throwable ignored) { /* 能力基线清理失败不阻断生命周期 */ }
        try { SwordFlight.forget(id); } catch (Throwable ignored) { /* 飞行授权清理失败不阻断生命周期 */ }
        try { PlayerIdentityGuard.forget(id); } catch (Throwable ignored) { /* 实例基线清理失败不阻断生命周期 */ }
        try { HandSwordGuard.forget(id); } catch (Throwable ignored) { /* 手持修复节流清理失败不阻断生命周期 */ }
        try { SwordNbtGuard.forget(id); } catch (Throwable ignored) { /* NBT快照清理失败不阻断生命周期 */ }
        try { ArmorBreak.forget(id); } catch (Throwable ignored) { /* 拆甲窗口清理失败不阻断生命周期 */ }
        try { HurtLedger.forget(id); } catch (Throwable ignored) { /* 欠账清理失败不阻断生命周期 */ }
        try { BaneGuard.resetPlayerLifecycle(id); } catch (Throwable ignored) { /* 防御宽限/节流清理失败不阻断生命周期 */ }
        try { AttributeBaseline.forget(id); } catch (Throwable ignored) { /* max-health scan throttle cleanup */ }
        resetClientRespawnState(id);
    }

    /** 专用服不得解析 client 类；用反射只在客户端存在时清自动重生节流。 */
    private static void resetClientRespawnState(UUID id) {
        try {
            Class<?> c = Class.forName("com.terminalbane.client.DeathRescue", false,
                    PlayerLifecycleCoordinator.class.getClassLoader());
            c.getMethod("reset", UUID.class).invoke(null, id);
        } catch (ClassNotFoundException ignored) {
            // 专用服务端没有 client 源集，这是预期路径。
        } catch (Throwable t) {
            SilentWatch.note("PlayerLifecycleCoordinator.clientReset", t);
        }
    }

    private static void transition(ServerPlayer player, String action, long epoch) {
        TRANSITIONS.incrementAndGet();
        GuardEvents.reportThrottled("lifecycle:" + action + ":" + player.getUUID(),
                "生命周期：" + action + " uuid=" + player.getUUID() + " epoch=" + epoch);
    }

    public static long epoch(UUID id) {
        Session s = id == null ? null : SESSIONS.get(id);
        return s == null ? 0L : s.epoch.get();
    }

    public static Phase phase(UUID id) {
        Session s = id == null ? null : SESSIONS.get(id);
        return s == null ? Phase.OFFLINE : s.phase;
    }

    public static long transitions() { return TRANSITIONS.get(); }
    public static long respawnRejects() { return RESPAWN_REJECTS.get(); }

    public static String line() {
        return "玩家生命周期=会话" + SESSIONS.size() + "/迁移" + TRANSITIONS.get()
                + "/重生拒绝" + RESPAWN_REJECTS.get();
    }
}
