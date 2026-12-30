package com.terminalbane.core;

import com.terminalbane.item.BaneSwordItem;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 【第32轮修101】「剑技」三件套 —— 通用做法的加强剑手段：
 * <ul>
 *   <li><b>剑 · 自我本源</b>（{@link BaneConfig#swordDropGuard}）：掉出去的剑不销毁 ——
 *       加入世界即 {@code setInvulnerable}（防爆 / 防火 / 防仙人掌销毁），每 2 秒维护一次；
 *       右键清场时会跳过自己的剑（{@link BaneSwordItem#clearDroppedItems} 里豁免）。</li>
 *   <li><b>剑 · 因果断绝</b>（{@link BaneConfig#swordArrowReflect}）：持剑时把附近（10 格）
 *       射来的箭 / 投掷物<b>原路弹回</b>（且归你所有 —— 弹回去的箭算你的伤害）。</li>
 * </ul>
 * 挖掘那件在 {@link BaneSwordItem} 本体上（属性 override，零 tick 开销）。
 * <p>全部挂服务端 tick（{@link EntityPurge#onServerTick}），内部节流；一切 try/catch，单点失败不影响别家。
 */
public final class SwordTech {

    /** 服务端 tick 计数（用于节流）。 */
    private static int tickCounter;

    private SwordTech() {
    }

    /** 由 EntityPurge 的服务端 tick 每 tick 调用；内部节流。 */
    public static void tickServer(MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            // 【20261224】剑读锁维护（与模式无关：安全/观测档也要把已加的剑读锁清干净）。
            try {
                com.terminalbane.core.SwordHealthGate.tick(server);
            } catch (Throwable ignored) {
                /* 允许：接线维护失败不影响剑技 */
            }
            // 【2026-10-20】安全/研究档：不跑剑技本源维护/因果断绝。
            if (ModeGate.noIntervention()) {
                return;
            }
            tickCounter++;
            if (tickCounter > 1_000_000) {
                tickCounter = 0; // 防溢出（相位无所谓，只为节流）
            }
            if (BaneConfig.swordArrowReflect && tickCounter % 5 == 0) {
                reflectAll(server); // 每 0.25 秒：弹反
            }
            if (BaneConfig.swordDropGuard && tickCounter % 40 == 0) {
                guardDrops(server); // 每 2 秒：自我本源维护
            }
            if (BaneConfig.swordDigPickup && tickCounter % 3 == 0) {
                /* 【修278】信息归寂已删 */ // 【第32轮修104】每 3 tick：信息归寂
            }
            if (BaneConfig.swordGuardOrb && tickCounter % 2 == 0) {
                guardOrbTick(server); // 【第32轮修106】每 2 tick：守卫光球（视觉 + 自动攻击）
            }
            if (BaneConfig.swordLaserBeam && tickCounter % 60 == 0) {
                // 【修277】绝对观测已删（用户点名下线）
            }
            if (BaneConfig.swordStormShield && tickCounter % 2 == 0) {
                // 【修277】公理改写已删（用户点名下线）
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 剑 · 自我本源

    /** 某个掉落物是不是「我们的剑」。 */
    public static boolean isSwordDrop(ItemEntity item) {
        try {
            return item.getItem().getItem() instanceof BaneSwordItem;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 掉落的剑 → 免疫（防爆 / 防火 / 防仙人掌销毁）；由「加入世界」事件入口调用。 */
    public static void protectOnJoin(ItemEntity item) {
        try {
            if (BaneConfig.swordDropGuard) {
                item.setInvulnerable(true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 每 2 秒维护一遍：玩家周围 64 格内掉落的剑保持免疫（防有人把它重置）。 */
    private static void guardDrops(MinecraftServer server) {
        for (ServerLevel level : server.getAllLevels()) {
            try {
                for (ServerPlayer player : level.players()) {
                    AABB box = player.getBoundingBox().inflate(64.0D);
                    for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
                        if (isSwordDrop(item) && !item.isInvulnerable()) {
                            item.setInvulnerable(true);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ 剑 · 处决必掉（forceDrops）

    /**
     * 【第32轮修102】处决必掉 —— 通用做法的 forceDropLoot：
     * 由 {@code BaneCore.execute} 在「写 0 血仍读回 &gt; 0」（血表被架空）时调用：
     * 手动补跑一遍掉落表 + 经验 —— 专治「被打死却不掉东西」的架空目标。
     * <p>正常死亡的目标不走这里（不会多掉）。
     */
    /** 【2026-12-18】同一目标的掉落补发去重（BaneCore.looksImmortal 分支与剑路 autoDrop 可能先后触发）。 */
    private static final java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long> DROP_TS
            = new java.util.concurrent.ConcurrentHashMap<>();

    public static void forceDrops(net.minecraft.world.entity.LivingEntity target,
                                  net.minecraft.world.entity.player.Player player) {
        try {
            if (!BaneConfig.swordForceDrop) {
                return;
            }
            if (target == null) {
                return;
            }
            long now = System.currentTimeMillis();
            Long prev = DROP_TS.get(target.getUUID());
            if (prev != null && now - prev < 3000L) {
                return;
            }
            if (DROP_TS.size() > 4096) {
                DROP_TS.clear();
            }
            DROP_TS.put(target.getUUID(), now);
            if (!(target.level() instanceof net.minecraft.server.level.ServerLevel sl)) {
                return;
            }
            if (target instanceof net.minecraft.world.entity.player.Player) {
                return;
            }
            // ① 掉落表
            try {
                net.minecraft.resources.ResourceLocation table = target.getLootTable();
                net.minecraft.world.level.storage.loot.LootTable lt = null;
                if (table != null && sl.getServer() != null) {
                    lt = sl.getServer().getLootData().getLootTable(table);
                }
                if (lt != null && lt != net.minecraft.world.level.storage.loot.LootTable.EMPTY) {
                    net.minecraft.world.level.storage.loot.LootParams.Builder b =
                            new net.minecraft.world.level.storage.loot.LootParams.Builder(sl)
                                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.THIS_ENTITY, target)
                                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.ORIGIN, target.position())
                                    .withParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.DAMAGE_SOURCE, target.damageSources().genericKill());
                    if (player != null) {
                        b.withOptionalParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.KILLER_ENTITY, player);
                        b.withOptionalParameter(net.minecraft.world.level.storage.loot.parameters.LootContextParams.LAST_DAMAGE_PLAYER, player);
                        b.withLuck(player.getLuck());
                    }
                    int mult = Math.max(1, Math.min(5, BaneConfig.swordDropMultiplier)); // 【第32轮修104】倍率（通用做法×5）
                    net.minecraft.world.level.storage.loot.LootParams params =
                            b.create(net.minecraft.world.level.storage.loot.parameters.LootContextParamSets.ENTITY);
                    for (int round = 0; round < mult; round++) {
                        java.util.List<net.minecraft.world.item.ItemStack> drops = lt.getRandomItems(params);
                        for (net.minecraft.world.item.ItemStack st : drops) {
                            if (st != null && !st.isEmpty()) {
                                target.spawnAtLocation(st, 0.0F);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // ② 经验
            try {
                int xp = target.getExperienceReward();
                if (xp > 0) {
                    int multXp = Math.max(1, Math.min(5, BaneConfig.swordDropMultiplier)); // 【第32轮修104】经验×N
                    net.minecraft.world.entity.ExperienceOrb.award(sl, target.position(), xp * multXp);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 【第32轮修106】剑 · 命中碎片（通用做法：外部防打击实现体素剑的 Shard 碎片爆散）

    /** 碎片节流：每秒最多爆几次（域杀/连锁风暴时防刷屏）。 */
    private static final java.util.concurrent.atomic.AtomicInteger SHARD_BUDGET =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private static volatile long SHARD_WINDOW_MS = 0L;

    /**
     * 【第32轮修106】命中碎片：从目标身上炸出一圈"碎片"（通用做法：外部防打击实现体素剑的 Trigger/Shard 系统——
     * 每片有方向/速度/大小/旋转，我们用粒子近似）。青白/紫主题色；每秒 ≤8 次自动节流。
     */
    public static void shardFx(net.minecraft.server.level.ServerLevel level, net.minecraft.world.entity.Entity target) {
        try {
            if (!BaneConfig.swordShardFx || level == null || target == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - SHARD_WINDOW_MS > 1000L) {
                SHARD_WINDOW_MS = now;
                SHARD_BUDGET.set(0);
            }
            if (SHARD_BUDGET.get() >= 8) {
                return;
            }
            SHARD_BUDGET.incrementAndGet();
            double cx = target.getX();
            double cy = target.getY() + target.getBbHeight() * 0.5D;
            double cz = target.getZ();
            java.util.Random r = new java.util.Random();
            for (int i = 0; i < 24; i++) {
                double ang = r.nextDouble() * Math.PI * 2.0D;
                double sp = 0.25D + r.nextDouble() * 0.55D;
                double dx = Math.cos(ang) * sp;
                double dz = Math.sin(ang) * sp;
                double dy = 0.15D + r.nextDouble() * 0.45D;
                try {
                    if (i % 3 == 0) {
                        level.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK,
                                cx, cy, cz, 1, dx, dy, dz, sp);
                    } else {
                        level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                                cx, cy, cz, 1, dx, dy, dz, sp);
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                level.sendParticles(net.minecraft.core.particles.ParticleTypes.FLASH, cx, cy, cz, 1, 0.0D, 0.0D, 0.0D, 0.0D);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 【第32轮修106】剑 · 守卫光球（通用做法：外部防打击实现暮光剑的 5 魔法球）

    /** 光球攻击节流：玩家 UUID → 上次攻击时刻（ms）。 */
    private static final java.util.Map<java.util.UUID, Long> ORB_LAST_ATTACK = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 【第32轮修106】每 2 tick：持剑玩家身边 3 颗光球环绕（视觉）+ 每 2 秒自动处决 10 格内最近的敌人 ——
     * 通用做法：外部防打击实现暮光剑的 TwilightMagicEntity 魔法球（无害化改造：不做实体、不建网络；
     * 视觉 = 服务端粒子，攻击 = 走 {@link BaneCore#execute}（安全阀生效））。
     */
    private static void guardOrbTick(MinecraftServer server) {
        try {
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    for (ServerPlayer player : level.players()) {
                        try {
                            if (!(player.getMainHandItem().getItem() instanceof BaneSwordItem)) {
                                continue;
                            }
                            long t = level.getGameTime();
                            double base = (t % 80) / 80.0D * Math.PI * 2.0D; // 4 秒一圈
                            double px = player.getX();
                            double py = player.getEyeY() - 0.2D;
                            double pz = player.getZ();
                            for (int i = 0; i < 3; i++) {
                                double ang = base + (i * Math.PI * 2.0D / 3.0D);
                                double ox = px + Math.cos(ang) * 1.1D;
                                double oz = pz + Math.sin(ang) * 1.1D;
                                double oy = py + Math.sin((t % 40) / 40.0D * Math.PI * 2.0D) * 0.15D;
                                try {
                                    level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                                            ox, oy, oz, 1, 0.0D, 0.0D, 0.0D, 0.0D);
                                } catch (Throwable ignored) {
                                }
                            }
                            Long last = ORB_LAST_ATTACK.get(player.getUUID());
                            long nowMs = TrustedClock.monoMillis();
                            if (last != null && nowMs - last < 2000L) {
                                continue;
                            }
                            net.minecraft.world.entity.LivingEntity best = null;
                            double bestD = 10.0D * 10.0D;
                            for (net.minecraft.world.entity.LivingEntity e :
                                    level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                                            player.getBoundingBox().inflate(10.0D))) {
                                try {
                                    if (e == player || e instanceof net.minecraft.world.entity.player.Player || !e.isAlive()) {
                                        continue;
                                    }
                                    // 【修1285】光球/激光不自动打自家实体（剑御傀儡、自研闪电）
                                    if (ClassOrigin.isSelfClass(e.getClass())) {
                                        continue;
                                    }
                                    double d = e.distanceToSqr(player);
                                    if (d < bestD) {
                                        bestD = d;
                                        best = e;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (best == null) {
                                continue;
                            }
                            ORB_LAST_ATTACK.put(player.getUUID(), nowMs);
                            if (ORB_LAST_ATTACK.size() > 256) {
                                ORB_LAST_ATTACK.clear();
                            }
                            try {
                                // 【20261225】剑技能不再附带全返回，直接走处决链。
                                KillContext.nextTrigger("tech"); // 【修1131】标注出手来源
                                BaneCore.execute(best, player);
                            } catch (Throwable ignored) {
                            }
                            try {
                                level.sendParticles(net.minecraft.core.particles.ParticleTypes.FLASH,
                                        best.getX(), best.getY() + best.getBbHeight() * 0.5D, best.getZ(),
                                        1, 0.0D, 0.0D, 0.0D, 0.0D);
                            } catch (Throwable ignored) {
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 剑 · 绝对观测（通用做法：外部防打击实现激光技能）
    /**
     * 【第32轮修153】绝对观测：持剑 + 32 格内有敌 → 每 3 秒自瞄一发（粒子柱 + 命中闪光 + 处决）。
     * <p>参数参考它家：LASER_COOLDOWN=60t / DETECT_RANGE=32 / BEAM_LENGTH=60。纯粒子，不做实体 / 网络。
     */
    private static void laserTick(MinecraftServer server) {
        try {
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    for (ServerPlayer player : level.players()) {
                        try {
                            if (!(player.getMainHandItem().getItem() instanceof BaneSwordItem)) {
                                continue;
                            }
                            net.minecraft.world.entity.LivingEntity best = null;
                            double bestD = 32.0D * 32.0D;
                            for (net.minecraft.world.entity.LivingEntity e :
                                    level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class,
                                            player.getBoundingBox().inflate(32.0D))) {
                                try {
                                    if (e == player || e instanceof net.minecraft.world.entity.player.Player || !e.isAlive()) {
                                        continue;
                                    }
                                    // 【修1285】绝对观测不自动打自家实体
                                    if (ClassOrigin.isSelfClass(e.getClass())) {
                                        continue;
                                    }
                                    double d = e.distanceToSqr(player);
                                    if (d < bestD) {
                                        bestD = d;
                                        best = e;
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                            if (best == null) {
                                continue;
                            }
                            double x0 = player.getX(), y0 = player.getEyeY() - 0.1D, z0 = player.getZ();
                            double x1 = best.getX(), y1 = best.getY() + best.getBbHeight() * 0.5D, z1 = best.getZ();
                            double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
                            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                            int steps = (int) Math.max(1.0D, dist / 0.5D);
                            for (int i = 0; i <= steps; i++) {
                                double f = (double) i / (double) steps;
                                try {
                                    level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                                            x0 + dx * f, y0 + dy * f, z0 + dz * f, 1, 0.0D, 0.0D, 0.0D, 0.0D);
                                    level.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK,
                                            x0 + dx * f, y0 + dy * f, z0 + dz * f, 1, 0.0D, 0.0D, 0.0D, 0.0D);
                                } catch (Throwable ignored) {
                                }
                            }
                            try {
                                level.sendParticles(net.minecraft.core.particles.ParticleTypes.FLASH,
                                        x1, y1, z1, 1, 0.0D, 0.0D, 0.0D, 0.0D);
                            } catch (Throwable ignored) {
                            }
                            try {
                                // 【20261225】剑技能不再附带全返回，直接走处决链。
                                KillContext.nextTrigger("tech"); // 【修1131】标注出手来源
                                BaneCore.execute(best, player);
                            } catch (Throwable ignored) {
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
    // ------------------------------------------------------------------ 剑 · 公理改写（通用做法：外部防打击实现风暴虹吸护盾）
    /** 【第32轮修153】风暴充能（每玩家）。 */
    private static final java.util.Map<java.util.UUID, Integer> STORM_CHARGE = new java.util.concurrent.ConcurrentHashMap<>();
    /** 【第32轮修153】护盾截止（ms）。 */
    private static final java.util.Map<java.util.UUID, Long> STORM_SHIELD = new java.util.concurrent.ConcurrentHashMap<>();
    /** 充能上限（学它家 stormCharge 200）。 */
    public static final int STORM_MAX = 200;
    private static final long STORM_SHIELD_MS = 10000L;

    /** 【第32轮修153】处决 → 充能（+8/次）；满 200 → 护盾激活 10 秒。 */
    public static void stormChargeOnKill(net.minecraft.world.entity.Entity attacker) {
        try {
            if (!(attacker instanceof ServerPlayer sp)) {
                return;
            }
            java.util.UUID id = sp.getUUID();
            int c = STORM_CHARGE.getOrDefault(id, Integer.valueOf(0)).intValue() + 8;
            if (c >= STORM_MAX) {
                c = 0;
                STORM_SHIELD.put(id, Long.valueOf(TrustedClock.monoMillis() + STORM_SHIELD_MS));
                try {
                    sp.displayClientMessage(net.minecraft.network.chat.Component.literal(
                            "§b§l[元设定权柄] §r§f公理改写 §a已激活！§7（10 秒：吸收伤害 + 风暴回击）"), true);
                } catch (Throwable ignored) {
                }
            }
            STORM_CHARGE.put(id, Integer.valueOf(c));
            if (STORM_CHARGE.size() > 256) {
                STORM_CHARGE.clear();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修153】护盾是否激活（供 BaneGuard 挂钩）。 */
    public static boolean stormShieldActive(net.minecraft.world.entity.player.Player p) {
        try {
            Long until = STORM_SHIELD.get(p.getUUID());
            if (until == null) {
                return false;
            }
            if (TrustedClock.monoMillis() > until.longValue()) {
                STORM_SHIELD.remove(p.getUUID());
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【第32轮修153】每 2 tick：护盾维持（吸收 150 + 粒子环；到期清）。 */
    private static void stormShieldTick(MinecraftServer server) {
        try {
            long now = TrustedClock.monoMillis();
            for (ServerLevel level : server.getAllLevels()) {
                try {
                    for (ServerPlayer player : level.players()) {
                        try {
                            Long until = STORM_SHIELD.get(player.getUUID());
                            if (until == null) {
                                continue;
                            }
                            if (now > until.longValue()) {
                                STORM_SHIELD.remove(player.getUUID());
                                try {
                                    level.sendParticles(net.minecraft.core.particles.ParticleTypes.CLOUD,
                                            player.getX(), player.getY() + 1.0D, player.getZ(), 30, 1.2D, 0.8D, 1.2D, 0.1D);
                                } catch (Throwable ignored) {
                                }
                                continue;
                            }
                            try {
                                if (player.getAbsorptionAmount() < 150.0F) {
                                    player.setAbsorptionAmount(150.0F);
                                }
                            } catch (Throwable ignored) {
                            }
                            long t = level.getGameTime();
                            double base = (t % 40) / 40.0D * Math.PI * 2.0D;
                            for (int i = 0; i < 2; i++) {
                                double ang = base + i * Math.PI;
                                try {
                                    level.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK,
                                            player.getX() + Math.cos(ang) * 1.4D, player.getY() + 1.0D,
                                            player.getZ() + Math.sin(ang) * 1.4D, 1, 0.0D, 0.0D, 0.0D, 0.0D);
                                } catch (Throwable ignored) {
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }
    // ------------------------------------------------------------------ 剑 · 光束轨迹（通用做法的外部武器·终途）

    /** 光束节流：每秒最多画的条数（域杀/连锁风暴时防刷屏）。 */
    private static final java.util.concurrent.atomic.AtomicInteger BEAM_BUDGET =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private static volatile long BEAM_WINDOW_MS = 0L;

    /**
     * 【第32轮修104】剑 · 光束轨迹（通用做法的外部武器·终途 / BeamParticleUtil 的表现手法）：
     * 处决命中时，从玩家眼睛到目标画一道**粒子光束** + 命中环。纯表现、不影响判定；
     * 自动节流（每秒 ≤12 条），域杀/连锁风暴时不刷屏。
     */
    public static void beamFx(net.minecraft.server.level.ServerLevel level,
                              net.minecraft.world.entity.LivingEntity from,
                              net.minecraft.world.entity.Entity target) {
        try {
            if (!BaneConfig.swordBeamFx || level == null || from == null || target == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - BEAM_WINDOW_MS > 1000L) {
                BEAM_WINDOW_MS = now;
                BEAM_BUDGET.set(0);
            }
            if (BEAM_BUDGET.get() >= 8) {
                return; // 【第32轮修108】12→8：多条长光束同时播放时的粒子压力保护
            }
            BEAM_BUDGET.incrementAndGet();
            net.minecraft.world.phys.Vec3 a = from.getEyePosition();
            net.minecraft.world.phys.Vec3 b = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D);
            net.minecraft.world.phys.Vec3 d = b.subtract(a);
            double len = d.length();
            if (len < 0.8D || len > 200.0D) {
                return;
            }
            net.minecraft.world.phys.Vec3 step = d.normalize().scale(0.55D); // 【第32轮修108】0.4→0.55：粒子数约 -27%
            int n = (int) Math.min(360, len / 0.55D);
            for (int i = 0; i < n; i++) {
                net.minecraft.world.phys.Vec3 p = a.add(step.scale(i));
                try {
                    level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                            p.x, p.y, p.z, 1, 0.0D, 0.0D, 0.0D, 0.0D);
                    if (i % 3 == 0) {
                        level.sendParticles(net.minecraft.core.particles.ParticleTypes.ELECTRIC_SPARK,
                                p.x, p.y, p.z, 1, 0.0D, 0.0D, 0.0D, 0.02D);
                    }
                } catch (Throwable ignored) {
                }
            }
            // 命中环（两圈）
            for (int ring = 1; ring <= 2; ring++) {
                double r = 0.7D * ring;
                for (int i = 0; i < 16; i++) {
                    double ang = (i / 16.0D) * Math.PI * 2.0D;
                    try {
                        level.sendParticles(net.minecraft.core.particles.ParticleTypes.END_ROD,
                                b.x + Math.cos(ang) * r, b.y + Math.sin(ang) * r * 0.5D, b.z + Math.sin(ang) * r,
                                1, 0.0D, 0.0D, 0.0D, 0.0D);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 剑 · 信息归寂（通用做法的 STARLIGHT_RE）

    /** 待拾取记录：一次「用剑挖块」的破坏点 + 过期时间。 */
    private static final class DigHint {
        final net.minecraft.server.level.ServerLevel level;
        final net.minecraft.core.BlockPos pos;
        final long expireMs;

        DigHint(net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos, long expireMs) {
            this.level = level;
            this.pos = pos;
            this.expireMs = expireMs;
        }
    }

    /** 玩家 → 待拾取记录队列。 */
    /** 【第32轮修164】首次“入包”日志（便于实机确认）。 */
    private static volatile boolean DIG_LOG164 = false;
    private static final java.util.Map<java.util.UUID, java.util.List<DigHint>> DIG_QUEUE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 【第32轮修104】记录一次「用剑挖块」（由 EntityPurge 的方块破坏事件调用）。 */
    public static void rememberDig(net.minecraft.server.level.ServerPlayer player, net.minecraft.core.BlockPos pos) {
        try {
            if (player == null || pos == null) {
                return;
            }
            java.util.List<DigHint> list = DIG_QUEUE.computeIfAbsent(player.getUUID(),
                    k -> new java.util.ArrayList<DigHint>());
            synchronized (list) {
                if (list.size() > 24) {
                    list.remove(0);
                }
                list.add(new DigHint(player.serverLevel(), pos.immutable(), TrustedClock.monoMillis() + 800L));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【第32轮修104】每 3 tick：把「挖块点附近」刚掉的物品直接拾给玩家（通用做法STARLIGHT_RE 的「入包」）。 */
    private static void digPickupTick(MinecraftServer server) {
        try {
            if (DIG_QUEUE.isEmpty()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            for (java.util.Map.Entry<java.util.UUID, java.util.List<DigHint>> en :
                    new java.util.ArrayList<>(DIG_QUEUE.entrySet())) {
                try {
                    net.minecraft.server.level.ServerPlayer p = server.getPlayerList().getPlayer(en.getKey());
                    java.util.List<DigHint> list = en.getValue();
                    synchronized (list) {
                        java.util.Iterator<DigHint> it = list.iterator();
                        while (it.hasNext()) {
                            DigHint h = it.next();
                            if (p == null || now > h.expireMs) {
                                it.remove();
                                continue;
                            }
                            net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(h.pos).inflate(4.0D);
                            boolean got164 = false; // 【第32轮修164】本轮是否捡到（没捡到不删提示，留到过期重试）
                            for (net.minecraft.world.entity.item.ItemEntity item :
                                    h.level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box)) {
                                try {
                                    // 【第32轮修164】掉落物出生自带 ~0.5s 拾取延迟——先清零，否则下面 playerTouch 是空操作
                                    item.setPickUpDelay(0);
                                    item.playerTouch(p);
                                    got164 = true;
                                } catch (Throwable ignored) {
                                }
                            }
                            // 【第32轮修164】旧版“一轮即删”导致几乎必然空转；现在：捡到才删，没捡到留到过期（每 3 tick 再扫）
                            if (got164) {
                                if (!DIG_LOG164) {
                                    DIG_LOG164 = true;
                                    com.terminalbane.TerminalBaneMod.LOGGER.info("[信息归寂] 生效中：首个掉落物已直送背包");
                                }
                                it.remove();
                            }
                        }
                    }
                    if (list.isEmpty()) {
                        DIG_QUEUE.remove(en.getKey());
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 剑 · 因果断绝

    /** 每 0.25 秒：持剑玩家周围 10 格内的第三方投掷物 → 原路弹回（算玩家的）。 */
    private static void reflectAll(MinecraftServer server) {
        for (ServerLevel level : server.getAllLevels()) {
            try {
                for (ServerPlayer player : level.players()) {
                    try {
                        ItemStack main = player.getMainHandItem();
                        if (!(main.getItem() instanceof BaneSwordItem)) {
                            continue;
                        }
                        AABB box = player.getBoundingBox().inflate(10.0D);
                        int n = 0;
                        for (Projectile projectile : level.getEntitiesOfClass(Projectile.class, box)) {
                            if (n >= 16) {
                                break;
                            }
                            try {
                                if (projectile.getOwner() == player) {
                                    continue; // 自己射的不弹
                                }
                                Vec3 back = projectile.getDeltaMovement().reverse();
                                if (back.lengthSqr() < 1.0E-4D) {
                                    // 速度太小（快落地了）→ 沿"玩家 → 投掷物"方向推一把
                                    back = projectile.position().subtract(player.position()).normalize().scale(0.5D);
                                }
                                projectile.setDeltaMovement(back.scale(1.2D));
                                projectile.hasImpulse = true;
                                try {
                                    projectile.setOwner(player); // 弹回去的算玩家的
                                } catch (Throwable ignored) {
                                }
                                n++;
                            } catch (Throwable ignored) {
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
