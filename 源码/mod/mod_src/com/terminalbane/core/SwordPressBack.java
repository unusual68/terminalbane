package com.terminalbane.core;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.food.FoodData;
import net.minecraftforge.server.ServerLifecycleHooks;

/**
 * 【学第三方模组 + funny · 按回去】剑在物品栏里时，把玩家状态每 tick / 每 30ms 强行按回安全态。
 *
 * <p>对照来源：
 * <ul>
 *   <li>第三方模组 {@code SilentClass1598iMUdj5iL57X.defPlayer}：由剑的 {@code inventoryTick} 直接调用，
 *       不依赖玩家 tick 事件总线；每 tick 满血 20、清火/补氧/清摔落、死亡计时/受伤计时归位、
 *       {@code canUpdate=true}、abilities（mayfly / mayBuild / instabuild）、revive、
 *       从虚空底部拉回、重新登记进世界实体表。</li>
 *   <li>funny {@code Util1.up/updateP} + {@code Util1Thread}：物品栏 tick 记名字集合；
 *       独立守护线程每 30ms 扫描服务端玩家，强行满血/清火/revive/invisible=false/
 *       abilities（invulnerable / mayfly / mayBuild）/补剑/关死亡界面。</li>
 * </ul>
 *
 * <p>本实现取两者可安全移植的部分：
 * <ol>
 *   <li><b>物品 {@code inventoryTick} 路径</b>（{@code BaneSwordItem.inventoryTick} 调 {@link #apply}）：
 *       即使 Forge 玩家 tick 事件被摘，只要原版背包 tick 还在跑，按回就还在跑；</li>
 *   <li><b>BaneGuard 玩家 tick 路径</b>：名单护体（无实体剑）也覆盖；</li>
 *   <li><b>30ms 守护线程</b>（经 {@code SentinelGuard} 注册，通用做法funny {@code Util1Thread}）：
 *       只把任务 {@code server.execute(...)} 投回服务端主线程再改实体，避免跨线程写对象图；</li>
 *   <li>强制态：在线且未 removed（ghost/真死链交给 PlayerPresenceGuard / 生命周期协调器）、
 *       非旁观、非 REAL_DEAD、持有/背包有剑（{@code BaneGuard.holding}）、防御总闸开启；
 *       {@code revive}、满血（20 或更高上限的满值并写原始同步槽）、{@code dead=false}、
 *       {@code deathTime=0}、{@code hurtTime=0}、{@code canUpdate(true)}、{@code invisible=false}、
 *       清火/清剩余火/补满氧气/清摔落、饱食 20 饱和 10、abilities
 *       {@code invulnerable / mayfly / mayBuild / instabuild}=true；</li>
 *   <li>补剑复用 {@link BaneGuard#refillTick}（防复制判据不另写一套）。</li>
 * </ol>
 *
 * <p><b>不照搬</b>：改名 "Silent God"、经验等级设 Integer.MAX_VALUE、吸收值 Float.MAX_VALUE、
 * 换 FoodData / 属性表类、暴力重插 ChunkMap（这些要么是外观/破坏性副作用，要么已有更稳的
 * AttributeBaseline / PlayerPresenceGuard / VoidPlatformGuard 负责）。
 *
 * <p>与 {@link AbilityBaseline} 的联动：按回期间 {@link #isActive(ServerPlayer)} 为 true，
 * AbilityBaseline 跳过审计，否则它每 2 秒会把我们主动授予的 abilities 当"被篡改"压回去。
 * 关掉本开关后，AbilityBaseline 会自然把这四个值恢复为基线。
 */
public final class SwordPressBack {

    private static final AtomicLong APPLIED = new AtomicLong();
    private static final AtomicLong BG_ROUNDS = new AtomicLong();
    private static final AtomicLong BG_PLAYERS = new AtomicLong();
    private static final AtomicLong REFILLS = new AtomicLong();
    private static final AtomicLong DEAD_CLEARED = new AtomicLong();
    private static final AtomicBoolean PENDING = new AtomicBoolean(false);
    private static volatile boolean started = false;

    /** 当前服务端里“见过我方剑”的玩家 UUID；换世界时随 MinecraftServer 弱引用自然淘汰。 */
    private static final Map<MinecraftServer, Set<UUID>> TRACKED =
            java.util.Collections.synchronizedMap(new WeakHashMap<MinecraftServer, Set<UUID>>());
    private static final Map<UUID, Long> LAST_REFILL = new ConcurrentHashMap<UUID, Long>();
    private static final Set<UUID> ANNOUNCED = ConcurrentHashMap.newKeySet();

    private SwordPressBack() {
    }

    /** 开关 + 防御总闸（安全/研究/防御关/观察档不按回）。 */
    public static boolean enabled() {
        try {
            return BaneConfig.swordPressBack && DefensePolicy.enabled() && DefenseSeal.damageMode() != 2;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 供 AbilityBaseline 判断此刻 abilities 是否由按回主动接管。 */
    public static boolean isActive(ServerPlayer sp) {
        if (sp == null || !enabled() || sp.isSpectator()) {
            return false;
        }
        try {
            if (PlayerLifecycleCoordinator.allowDeathProgress(sp)) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            return BaneGuard.holding(sp);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void remember(ServerPlayer sp) {
        try {
            if (sp == null || sp.server == null) {
                return;
            }
            Set<UUID> set = TRACKED.get(sp.server);
            if (set == null) {
                set = ConcurrentHashMap.newKeySet();
                TRACKED.put(sp.server, set);
            }
            set.add(sp.getUUID());
        } catch (Throwable ignored) {
        }
    }

    private static boolean wasTracked(MinecraftServer server, UUID id) {
        try {
            Set<UUID> set = TRACKED.get(server);
            return set != null && set.contains(id);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 对一个玩家执行“按回去”。可由物品 inventoryTick（主线程）或服务端主线程任务调用。
     * 内部所有检查都幂等；任何异常只吞掉并记账，不影响下一 tick。
     */
    public static void apply(ServerPlayer sp) {
        if (sp == null || sp.server == null) {
            return;
        }
        if (!enabled() || sp.isSpectator()) {
            return;
        }
        try {
            // 只对仍在线、仍在玩家表里的服务器玩家执行；退出/被踢后不复活。
            if (sp.connection == null || sp.server.getPlayerList().getPlayer(sp.getUUID()) != sp) {
                return;
            }
            if (PlayerLifecycleCoordinator.allowDeathProgress(sp)) {
                return;
            }
            if (!BaneGuard.holding(sp)) {
                return;
            }
            remember(sp);
            // ghost removal / 真正摘除交给 PlayerPresenceGuard + PlayerAnchor；这里不盲目 unsetRemoved
            // （否则会留下“不在实体表/追踪表里的服务器玩家”）。
            if (sp.isRemoved()) {
                return;
            }
            // 1) reviveCaps + 清死亡/受伤位；dead 直接反射写（SRG/Mojmap 双名）
            sp.revive();
            clearDead(sp);
            sp.deathTime = 0;
            sp.hurtTime = 0;
            // 2) 血量：确保 max_health 安全后回到满值（至少 20），并写原始同步槽（绕过被覆写的 setHealth）
            float target = 20.0F;
            try {
                AttributeInstance inst = sp.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (inst != null) {
                    if (AttributeBaseline.ensureSafeMaxHealth(sp, false)) {
                        float max = sp.getMaxHealth();
                        if (Float.isFinite(max) && max > target) {
                            target = max;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            sp.setHealth(target);
            try {
                FakeHolderDataGuard.writeRaw(sp, target);
            } catch (Throwable ignored) {
            }
            // 3) 外观与更新
            sp.setInvisible(false);
            sp.canUpdate(true);
            // 4) 火/氧/摔落
            sp.clearFire();
            sp.setRemainingFireTicks(0);
            try {
                if (sp.getAirSupply() < sp.getMaxAirSupply()) {
                    sp.setAirSupply(sp.getMaxAirSupply());
                }
            } catch (Throwable ignored) {
            }
            sp.resetFallDistance();
            sp.fallDistance = 0.0F;
            // 5) 饥饿恒满（第三方模组 setFoodLevel(20)；我方同款饱食 10）
            try {
                FoodData fd = sp.getFoodData();
                if (fd != null) {
                    fd.setFoodLevel(20);
                    fd.setSaturation(10.0F);
                }
            } catch (Throwable ignored) {
            }
            // 6) abilities：funny(invulnerable/mayfly/mayBuild) ∪ 第三方模组(mayfly/mayBuild/instabuild)
            //    只改标志不主动改 flying；飞行仍由 SwordFlight 统一开关/同步。
            Abilities a = sp.getAbilities();
            if (a != null) {
                a.invulnerable = true;
                a.mayfly = true;
                a.mayBuild = true;
                a.instabuild = true;
            }
            APPLIED.incrementAndGet();
            if (ANNOUNCED.size() < 256 && ANNOUNCED.add(sp.getUUID())) {
                GuardEvents.reportThrottled("pressBackOn:" + sp.getUUID(),
                        "【通用保活 · 按回去】剑在背包即每 tick 强行按回：满血/清火/revive/"
                                + "abilities/mayfly/instabuild（30ms 守护线程独立续跑）");
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordPressBack.apply", t);
        }
    }

    /** 反射清 LivingEntity.dead（Mojmap/SRG 双名）；失败不影响血量/DeathTime 归位。 */
    private static void clearDead(ServerPlayer sp) {
        String[] names = {"dead", "f_20890_"};
        for (String name : names) {
            try {
                java.lang.reflect.Field f = net.minecraft.world.entity.LivingEntity.class.getDeclaredField(name);
                f.setAccessible(true);
                if (f.getBoolean(sp)) {
                    f.setBoolean(sp, false);
                    DEAD_CLEARED.incrementAndGet();
                }
                return;
            } catch (Throwable ignored) {
                /* 允许：试下一个映射名 */
            }
        }
    }

    /**
     * 守护线程每一轮：扫服务端玩家，按回 + 丢失时走原防复制补剑。
     * 只在 {@code server.execute} 的主线程任务里调用，绝不跨线程改实体。
     */
    public static void tickAll(MinecraftServer server) {
        try {
            if (server == null || !server.isRunning() || !enabled()) {
                return;
            }
            BG_ROUNDS.incrementAndGet();
            long now = TrustedClock.monoMillis();
            java.util.List<ServerPlayer> players = server.getPlayerList().getPlayers();
            for (int i = 0; i < players.size(); i++) {
                try {
                    ServerPlayer sp = players.get(i);
                    if (sp == null || sp.isSpectator()) {
                        continue;
                    }
                    boolean tracked = wasTracked(server, sp.getUUID());
                    boolean holding = BaneGuard.holding(sp);
                    if (!tracked && !holding) {
                        continue; // 没碰过剑的玩家不管
                    }
                    if (holding) {
                        remember(sp);
                        apply(sp);
                        BG_PLAYERS.incrementAndGet();
                        continue;
                    }
                    // 名字集合在（曾拿过剑）但此刻没剑 ⇒ 走我们已有的防复制补剑判据
                    Long last = LAST_REFILL.get(sp.getUUID());
                    if (last != null && now - last.longValue() < 250L) {
                        continue;
                    }
                    LAST_REFILL.put(sp.getUUID(), Long.valueOf(now));
                    int before = countSword(sp);
                    BaneGuard.refillTick(sp);
                    if (countSword(sp) > before) {
                        REFILLS.incrementAndGet();
                        ActionLedger.record("pressBack", "按回去后台补剑："
                                + sp.getName().getString() + "（原判据）");
                    }
                } catch (Throwable t) {
                    SilentWatch.note("SwordPressBack.tickAll.player", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SwordPressBack.tickAll", t);
        }
    }

    private static int countSword(ServerPlayer sp) {
        try {
            net.minecraft.world.item.Item sw = BaneGuard.swordItem();
            if (sw == null) {
                return 0;
            }
            int n = 0;
            for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
                net.minecraft.world.item.ItemStack st = sp.getInventory().getItem(i);
                if (st != null && st.getItem() == sw) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 启动 30ms 守护线程（由 mod 初始化调用一次；经 SentinelGuard 可自动重建）。 */
    public static void start() {
        try {
            if (started) {
                return;
            }
            started = true;
            SentinelGuard.register("sword-pressback", new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(30L);
                            if (!enabled()) {
                                PENDING.set(false);
                                continue;
                            }
                            MinecraftServer srv = ServerLifecycleHooks.getCurrentServer();
                            if (srv == null || !srv.isRunning()) {
                                PENDING.set(false);
                                continue;
                            }
                            // 合并任务：上一轮还没执行就不堆积；只持有 server 引用，实际改实体在服务端主线程。
                            if (!PENDING.compareAndSet(false, true)) {
                                continue;
                            }
                            try {
                                srv.execute(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            tickAll(srv);
                                        } finally {
                                            PENDING.set(false);
                                        }
                                    }
                                });
                            } catch (Throwable t) {
                                PENDING.set(false);
                            }
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable t) {
                            SilentWatch.note("SwordPressBack.thread", t);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            SilentWatch.note("SwordPressBack.start", t);
        }
    }

    /** 一行自证（自检/桥状态可读）。 */
    public static String summary() {
        return "按回去=" + APPLIED.get() + " · 后台轮=" + BG_ROUNDS.get() + " · 后台按回=" + BG_PLAYERS.get()
                + " · 补剑=" + REFILLS.get() + " · 清dead=" + DEAD_CLEARED.get();
    }
}
