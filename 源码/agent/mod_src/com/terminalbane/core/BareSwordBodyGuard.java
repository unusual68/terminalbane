package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;

/**
 * 【修1033】**持剑裸靶的"持剑神躯等价集"**（用户 21:29 局反馈第二项）。
 *
 * <p>病根（21:32/21:34/21:36 局实锤）：修1018 只把**死亡事件**取消了，裸靶+剑仍会被我们自己的
 * 处决链/第三方写口做成"半幽灵"——移除被拦下了，但 `entityTable=false`、`deathTime>0`、
 * 血量被写 0，`修899 回访 真死3`；玩家视觉上就是"死了"。日志证据：
 * <pre>
 * 21:32:08 【修1018】裸靶 裸靶子-3itfrc-2 带剑免死已接管死亡（…allowDeathProgress=false）
 * 21:32:49 [D4 防御自检] 发现 1 项异常：[protectedNow=false(裸靶子-3itfrc-2)]
 * 21:36:49 [世界健康] 连续3次异常：裸靶子-3itfrc-4（chunk=true entityTable=false connection=true）
 * </pre>
 *
 * <p>做法：每 ~100ms 对"已武装"（{@link FakeHolderSwordWard#armedForBare}）的我方裸靶做四件事：
 * <ol>
 *   <li><b>血量恒定</b>：真血槽 &lt; 上限 ⇒ 直写真血槽（{@link FakeHolderDataGuard#writeRaw}，绕写血闸）；</li>
 *   <li><b>死亡态清零</b>：`deathTime=0 / hurtTime=0 / dead=false / pose=STANDING`；</li>
 *   <li><b>移除态清空</b>：`removalReason=null`（同一实例；{@link PlayerAnchor#clearRemoval}）；</li>
 *   <li><b>半幽灵回填</b>：实体表/段容器丢了 ⇒ {@link FakeHolderAnchor#ensureStoredForBare} 把同一实例放回
 *       （不 new、不换 UUID、不写血）。</li>
 * </ol>
 *
 * <p>边界（与 修1018/1026 一致）：
 * <ul>
 *   <li>**空手裸靶不保护**（armed=false ⇒ 直接跳过；反面对照"空手必须能被打死"）；</li>
 *   <li>总闸：`defenseEnabled + holderWard + bareSwordWard`，safeMode/labMode/用户移除时让路；</li>
 *   <li>不依赖 `fakeHolderInvulnerable`（修1026 起裸靶带剑走独立显式分支）；</li>
 *   <li>只读判据 + 少量直写；任何异常 SilentWatch 记账，绝不冒泡到 tick。</li>
 * </ul>
 */
public final class BareSwordBodyGuard {

    /** 内部节流：~100ms 一轮（2 tick），避免每 tick 对所有裸靶做体检。 */
    private static final long INTERVAL_MS = 100L;
    /** 自证计数。 */
    public static final AtomicLong TICKS = new AtomicLong();
    public static final AtomicLong HEALTH_FIXED = new AtomicLong();
    public static final AtomicLong DEATH_FIXED = new AtomicLong();
    public static final AtomicLong REMOVAL_FIXED = new AtomicLong();
    public static final AtomicLong STORED_FIXED = new AtomicLong();
    private static volatile long lastTickMs;
    private static volatile long lastStateMs;
    private static volatile String last = "-";

    private BareSwordBodyGuard() {
    }

    /** 由 {@link FakeHolderWard#tick} 每 server tick 驱动（内部 ~100ms 节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null || !server.isRunning() || server.isStopped() || server.isSameThread() == false) {
                return;
            }
            if (!DefenseSeal.defenseEnabled() || !DefenseSeal.holderWard()
                    || !DefenseSeal.bareSwordWard() || DefenseSeal.safeMode() || DefenseSeal.labMode()) {
                return;
            }
            if (FakeHolderSpawner.removing()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastTickMs < INTERVAL_MS) {
                return;
            }
            lastTickMs = now;
            TICKS.incrementAndGet();
            for (ServerPlayer sp : FakeHolderSpawner.bareAll()) {
                try {
                    guardOne(sp);
                } catch (Throwable t) {
                    SilentWatch.note("BareSwordBodyGuard.guardOne", t);
                }
            }
            // 【修1033 · D3】30 秒一条状态自证（现场可区分"没跑/跑了没修/修了什么"）
            try {
                if (now - lastStateMs >= 30_000L) {
                    lastStateMs = now;
                    GuardEvents.reportThrottled("bareSwordBodyState", line());
                }
            } catch (Throwable t) {
                SilentWatch.note("BareSwordBodyGuard.state", t);
            }
        } catch (Throwable t) {
            SilentWatch.note("BareSwordBodyGuard.tick", t);
        }
    }

    /** 单个裸靶的最低等价集（armed 才保护；空手直接返回）。 */
    private static void guardOne(ServerPlayer sp) {
        if (sp == null || sp.level() == null || sp.level().isClientSide()) {
            return;
        }
        if (!FakeHolderSpawner.isOurs(sp) || !FakeHolderSpawner.isBareStrict(sp)) {
            return;
        }
        Player p = sp;   // ServerPlayer extends Player（不用 instanceof 模式：javac 会报"子类型恒真"）
        // 【修1033】armed = 此刻/最近持剑宽限内（与 修1018/修1026 同一判据）；空手 ⇒ 不保护
        if (!FakeHolderSwordWard.armedForBare(p, DefenseSeal.wardHoldGraceMs())) {
            return;
        }
        // ① 血量恒定（真血槽直写；不经过可被 callback 架空的 setHealth 链）
        try {
            // 【修1033 · D2】基线用登记血（anchorHealthOf），别用可被写 0 的 getMaxHealth（修735 实测被写 0）
            float max = Math.max(1.0F, FakeHolderSpawner.anchorHealthOf(sp));
            float raw = FakeHolderDataGuard.rawHealth(sp);
            if (!(raw >= max - 0.01F)) {
                if (FakeHolderDataGuard.writeRaw(sp, max)) {
                    HEALTH_FIXED.incrementAndGet();
                    last = "血量按回 " + raw + "→" + max;
                    GuardEvents.reportThrottled("bareSwordFix:" + sp.getUUID() + ":hp",
                            "【修1033】带剑裸靶血量按回 " + raw + "→" + max);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BareSwordBodyGuard.health", t);
        }
        // ② 死亡态清零（deathTime 会推进 tickDeath => 客户端死亡动画/尸体）
        try {
            boolean fixed = false;
            if (sp.deathTime > 0) {
                sp.deathTime = 0;
                fixed = true;
            }
            if (sp.hurtTime > 0) {
                sp.hurtTime = 0;
                fixed = true;
            }
            // 【修1033 · D2】受击状态/无敌帧残留也清（避免"受击冻结"观感 + 后续伤害被无敌帧吞）
            if (sp.hurtMarked) {
                sp.hurtMarked = false;
            }
            if (sp.invulnerableTime > 0) {
                sp.invulnerableTime = 0;
            }
            if (clearDeadFlag(sp)) {
                fixed = true;
            }
            if (sp.getPose() == Pose.DYING) {
                sp.setPose(Pose.STANDING);
                fixed = true;
            }
            if (fixed) {
                DEATH_FIXED.incrementAndGet();
                last = "死亡态清零（deathTime/hurtTime/dead/pose）";
                GuardEvents.reportThrottled("bareSwordFix:" + sp.getUUID() + ":state",
                        "【修1033】带剑裸靶死亡态清零（deathTime/hurtTime/dead/pose/无敌帧）");
            }
        } catch (Throwable t) {
            SilentWatch.note("BareSwordBodyGuard.deathState", t);
        }
        // ③ 移除态清空（同实例；修969/PlayerAnchor 的既有实现）
        try {
            if (PlayerAnchor.removalReasonOf(sp) != null) {
                if (PlayerAnchor.clearRemoval(sp)) {
                    REMOVAL_FIXED.incrementAndGet();
                    last = "移除态清回 null";
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BareSwordBodyGuard.removal", t);
        }
        // ④ 半幽灵回填：实体表/段容器丢了就把同一实例放回（不加世界/不 new/不写血）
        try {
            if (!FakeHolderWard.inWorld(sp)) {
                if (FakeHolderAnchor.ensureStoredForBare(sp)) {
                    STORED_FIXED.incrementAndGet();
                    last = "实体表/段容器回填成功";
                    GuardEvents.reportThrottled("bareSwordStored:" + sp.getUUID(),
                            "【修1033】带剑裸靶 " + sp.getName().getString()
                                    + " 掉出实体表/段容器（半幽灵）⇒ 已把同一实例放回");
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BareSwordBodyGuard.stored", t);
        }
    }

    /** dead 是 protected 字段（LivingEntity.dead / SRG f_20890_）：反射清零，找不到就跳过。 */
    private static final java.util.Map<Class<?>, java.lang.reflect.Field> DEAD_FIELDS =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, java.lang.reflect.Field>();
    private static final java.lang.reflect.Field NO_FIELD;

    static {
        java.lang.reflect.Field none = null;
        try {
            none = BareSwordBodyGuard.class.getDeclaredField("NO_FIELD");
        } catch (Throwable t) {
            SilentWatch.note("BareSwordBodyGuard.NO_FIELD", t);
        }
        NO_FIELD = none;
    }

    private static boolean clearDeadFlag(net.minecraft.world.entity.LivingEntity le) {
        try {
            java.lang.reflect.Field f = DEAD_FIELDS.get(le.getClass());
            if (f == null) {
                f = findDeadField(le.getClass());
                if (f == null) {
                    DEAD_FIELDS.put(le.getClass(), NO_FIELD);
                    return false;
                }
                DEAD_FIELDS.put(le.getClass(), f);
            }
            if (f == NO_FIELD) {
                return false;
            }
            if (!f.getBoolean(le)) {
                return false;
            }
            f.setBoolean(le, false);
            return true;
        } catch (Throwable t) {
            SilentWatch.note("BareSwordBodyGuard.clearDeadFlag", t);
            return false;
        }
    }

    private static java.lang.reflect.Field findDeadField(Class<?> c) {
        for (Class<?> cur = c; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            for (String n : WriteSurface.DEAD) {
                try {
                    java.lang.reflect.Field f = cur.getDeclaredField(n);
                    f.setAccessible(true);
                    return f;
                } catch (NoSuchFieldException ignored) {
                    /* 允许：SRG/mojmap 双名逐个尝试 */
                }
            }
        }
        return null;
    }

    /** 自证行（体检页/诊断）。 */
    public static String line() {
        return "带剑裸靶神躯=巡" + TICKS.get() + "/血" + HEALTH_FIXED.get()
                + "/死态" + DEATH_FIXED.get() + "/移除" + REMOVAL_FIXED.get()
                + "/回填" + STORED_FIXED.get() + "（" + last + "）";
    }
}
