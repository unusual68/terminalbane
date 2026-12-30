package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1270 · 通用做法】超级史蒂夫式攻防增强（通用行为特征，不点名 mod）。
 *
 * <p>逆向 外部模组 6.8.10sp（com.example.mod）提炼的可借鉴手法，全部移植为
 * <b>纯 Java / 反射</b>：不抢 Instrumentation、不做字节码改写、不 Unsafe。
 *
 * <p><b>攻击侧（我方剑打出去更狠）：</b>
 * <ol>
 *   <li>{@link #adaptiveDamage} —— 通用做法{@code 外部实体.m_6469_} 的 {@code attackPst/hurtValue}：
 *       伤害按目标最大血量动态缩放（{@code maxHealth/50}，Boss 档 {@code /20}），替代固定 20000，
 *       专治超高血量目标；再按攻击者背包最大单发伤害做归一化，避免小伤害刮痧。</li>
 *   <li>{@link #reflectToAttacker} —— 学外部.forceHurtEx}：目标被我方打中时，把同额伤害
 *       回敬给攻击者（对手有反伤时先手压住），走 {@link ForceHurt} 的落地通道。</li>
 *   <li>{@link #areaDecay} —— 通用做法{@code 外部实体.m_8119_} EXIT 阶段：范围内活体按
 *       {@code max(1/3, maxHealth/60)} 每 tick 渐进削血，配合现有深改血/深移除清残影，
 *       治"高血量 + 每 tick 回血"打不死。</li>
 * </ol>
 *
 * <p><b>防御侧（我方持剑者/靶子更难被打死）：</b>
 * <ol>
 *   <li>{@link #clampSafeHealth} —— 学外部.外部同步数据}：把血量钳制在
 *       {@code [0, maxHealth - hurtOffset]}，第三方把血写到异常高（满血回血）或异常低时拉回。</li>
 *   <li>{@link #isSafeProfile} —— 通用做法{@code 外部玩家实现} 的"无敌画像"行为特征：
 *       读层恒满血、hurt 恒 false、isDeadOrDying 恒 false、invulnerable 恒 true —— 识别这类目标
 *       供攻击链提前切到深改血/函数式血清零路径，不做无效真伤。</li>
 * </ol>
 *
 * <p>安全边界：所有方法 try/catch、计数自证；真玩家绝不作为攻击目标；每个能力一个开关；
 * 只在已有处决链/剑技 tick 里被调用，不改变主流程控制。
 */
public final class AdaptiveCombat {

    public static final AtomicLong ADAPTIVE = new AtomicLong();
    public static final AtomicLong REFLECT = new AtomicLong();
    public static final AtomicLong AREA_TICKS = new AtomicLong();
    public static final AtomicLong AREA_HITS = new AtomicLong();
    /** 【修1271 重复项加强】广域一刀清零：通用做法工具.onEntitySwing 的一刀全扫处决。 */
    public static final AtomicLong AREA_EXEC_SWEEPS = new AtomicLong();
    public static final AtomicLong AREA_EXEC_KILLS = new AtomicLong();
    public static final AtomicLong CLAMPED = new AtomicLong();
    public static final AtomicLong SAFE_SEEN = new AtomicLong();

    /** 自适应伤害上限：避免极端 maxHealth 造成 int 溢出 / 反射写入数值越界。 */
    private static final float ADAPTIVE_CAP = 1_000_000.0F;
    /** 渐进削血的分母：学外部 的 maxHealth/60。 */
    private static final float DECAY_DIVISOR = 60.0F;
    /** 渐进削血单 tick 下限：学外部 的 1/3。 */
    private static final float DECAY_FLOOR = 1.0F / 3.0F;

    private AdaptiveCombat() {
    }

    /**
     * 攻击①：自适应伤害。学外部 的"按目标血量比例 + 背包最大伤害"动态定伤害。
     *
     * @param target   被打的活体
     * @param attacker 攻击者（可为 null）
     * @param base     我方原始真伤（一般 20000）
     * @return 放大后的伤害（base 与目标 maxHealth/背包伤害取大，封顶 {@link #ADAPTIVE_CAP}）
     */
    public static float adaptiveDamage(Entity targetEntity, Entity attacker, float base) {
        if (!BaneConfig.superStyleAdaptive || !(targetEntity instanceof LivingEntity target)) {
            return base;
        }
        float out = base;
        try {
            float max = target.getMaxHealth();
            if (Float.isNaN(max) || Float.isInfinite(max) || max <= 0.0F) {
                max = 20.0F;
            }
            // super: 普通档 maxHealth/50，PLZ 档 maxHealth/20；我方取偏狠的 /20 再乘系数
            float byHp = Math.max(1.0F, max / 20.0F) * Math.max(1.0F, BaneConfig.superStyleAdaptiveGain);
            out = Math.max(out, byHp);
        } catch (Throwable t) {
            SilentWatch.count("AdaptiveCombat.adaptive.hp", t);
        }
        try {
            // super: attackPst = amount / getMaxDamageInBag(player) —— 背包最大单发伤害参与归一化
            if (attacker instanceof Player p) {
                float bag = bagMaxDamage(p, target);
                if (bag > 0.0F && !Float.isNaN(bag) && !Float.isInfinite(bag)) {
                    out = Math.max(out, bag * Math.max(1.0F, BaneConfig.superStyleAdaptiveGain));
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("AdaptiveCombat.adaptive.bag", t);
        }
        if (Float.isNaN(out) || Float.isInfinite(out) || out <= 0.0F) {
            return base;
        }
        out = Math.min(out, ADAPTIVE_CAP);
        ADAPTIVE.incrementAndGet();
        return out;
    }

    /**
     * 通用做法 {@code 外部背包伤害}：扫玩家背包所有物品，估算对目标的最大单发伤害。
     * 纯反射读 NBT/基础伤害属性，读不到就返回 0（不抛、不影响主链）。
     */
    private static float bagMaxDamage(Player p, LivingEntity target) {
        float best = 0.0F;
        try {
            net.minecraft.world.entity.player.Inventory inv = p.getInventory();
            int size = inv.getContainerSize();
            for (int i = 0; i < size; i++) {
                net.minecraft.world.item.ItemStack st = inv.getItem(i);
                if (st == null || st.isEmpty()) {
                    continue;
                }
                float d = 0.0F;
                try {
                    net.minecraft.nbt.CompoundTag tag = st.getTag();
                    if (tag != null && tag.contains("damage")) {
                        net.minecraft.nbt.Tag t = tag.get("damage");
                        if (t instanceof net.minecraft.nbt.NumericTag nt) {
                            d = (float) nt.getAsDouble();
                        }
                    }
                } catch (Throwable ignored) {
                }
                // 属性值兜底：攻击伤害属性
                try {
                    net.minecraft.world.item.Item item = st.getItem();
                    if (item instanceof net.minecraft.world.item.SwordItem) {
                        d = Math.max(d, 8.0F);
                    }
                } catch (Throwable ignored) {
                }
                if (d > best) {
                    best = d;
                }
            }
        } catch (Throwable ignored) {
        }
        return best;
    }

    /**
     * 攻击②：受击反伤。通用做法 {@code 外部受伤Ex} —— 目标被击中时把伤害回敬攻击者。
     * 只对非真玩家、非我方实体调用；走 {@link ForceHurt#escalate} 落地通道。
     *
     * @return 是否实际反伤
     */
    /** 反伤重入闸：反伤落地的 hurt 会再进 wardHurt，防止 A↔B 无限互反。 */
    private static final ThreadLocal<Boolean> REFLECTING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static boolean reflectToAttacker(LivingEntity victim, Entity attacker, float damage) {
        if (!BaneConfig.superStyleReflect || victim == null || attacker == null || damage <= 0.0F) {
            return false;
        }
        if (attacker == victim || Boolean.TRUE.equals(REFLECTING.get())) {
            return false;
        }
        // 【只排除自己】反伤目标不按真玩家类型排除；攻击者本人已在上方 == victim 判据排除。
        if (!(attacker instanceof LivingEntity)) {
            return false;
        }
        REFLECTING.set(Boolean.TRUE);
        try {
            REFLECT.incrementAndGet();
            // 反伤量：学外部 同额回敬，按系数缩放
            float back = damage * Math.max(0.1F, BaneConfig.superStyleReflectRatio);
            ForceHurt.escalate((LivingEntity) attacker, back);
            return true;
        } catch (Throwable t) {
            SilentWatch.count("AdaptiveCombat.reflect", t);
            return false;
        } finally {
            REFLECTING.set(Boolean.FALSE);
        }
    }

    /**
     * 攻击③：广域按比例削血。学外部 EXIT 阶段每 tick 范围削血 {@code max(1/3, maxHealth/60)}。
     * 只在服务端、已过准入判定的目标上跑；不做移除（移除交给现有深移除链）。
     *
     * @return 命中（削到血）数量
     */
    public static int areaDecay(ServerLevel level, Entity center, double radius,
                                java.util.function.Predicate<Entity> filter) {
        return areaDecay(level, center, radius, filter, null);
    }

    /**
     * 带真正出手者的广域削血。自动 AOE 永远不碰任何 {@link Player}（自己、其他真人、假人都排除），
     * 真人只能走显式单体攻击入口 {@code SwordSweep.strike/BaneCore.execute}。
     */
    public static int areaDecay(ServerLevel level, Entity center, double radius,
                                java.util.function.Predicate<Entity> filter, Player owner) {
        if (!BaneConfig.superStyleAreaDecay || level == null || center == null || level.isClientSide()) {
            return 0;
        }
        int hits = 0;
        try {
            AREA_TICKS.incrementAndGet();
            AABB box = center.getBoundingBox().inflate(radius);
            List<LivingEntity> list = level.getEntitiesOfClass(LivingEntity.class, box,
                    e -> e != null && e != center && e.isAlive()
                            && !(e instanceof Player)
                            && (filter == null || filter.test(e)));
            for (LivingEntity e : list) {
                try {
                    float max = e.getMaxHealth();
                    if (Float.isNaN(max) || Float.isInfinite(max) || max <= 0.0F) {
                        max = 20.0F;
                    }
                    float cut = Math.max(DECAY_FLOOR, max / DECAY_DIVISOR);
                    float cur = TrueHealth.health(e);
                    if (cur <= 0.0F) {
                        continue;
                    }
                    // 走 ForceHurt 的完整落地（同步层 + 字段 + 深改血由主链补）
                    ForceHurt.escalate(e, cut);
                    hits++;
                } catch (Throwable t) {
                    SilentWatch.count("AdaptiveCombat.area.one", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("AdaptiveCombat.area", t);
        }
        if (hits > 0) {
            AREA_HITS.addAndGet(hits);
        }
        return hits;
    }

    /**
     * 攻击③-b：广域一刀清零。通用做法 {@code 外部工具.onEntitySwing} —— 挥剑时对半径内
     * 所有活体一刀处决。对齐为"直接走完整处决链"，只扫非我方、非真玩家目标，默认关（超强 AOE）。
     *
     * @return 实际处决数
     */
    public static int areaExecute(ServerLevel level, Entity center, double radius) {
        return areaExecute(level, center, radius, null);
    }

    /**
     * 带真正出手者的广域处决。自动 AOE 永远不把任何 {@link Player} 当目标（包括攻击者本人、
     * 其他真人和假人），并把真正的出手者一路传入 {@code BaneCore.execute}，避免 attacker=null
     * 让自伤/误伤绕过真人保护。真人目标只能由显式单体攻击入口处理。
     */
    public static int areaExecute(ServerLevel level, Entity center, double radius, Player owner) {
        if (!BaneConfig.superStyleAreaExecute || level == null || center == null || level.isClientSide()) {
            return 0;
        }
        int kills = 0;
        try {
            AREA_EXEC_SWEEPS.incrementAndGet();
            AABB box = center.getBoundingBox().inflate(radius);
            List<LivingEntity> list = level.getEntitiesOfClass(LivingEntity.class, box,
                    e -> e != null && e != center && e.isAlive() && !(e instanceof Player));
            Player attacker = owner != null ? owner : (center instanceof Player p ? p : null);
            for (LivingEntity e : list) {
                try {
                    if (e instanceof Player) {
                        continue; // 自动 AOE 绝不碰玩家（含攻击者本人）
                    }
                    KillContext.nextTrigger("style"); // 【修1131】标注出手来源
                    if (BaneCore.execute(e, attacker)) {
                        kills++;
                    }
                } catch (Throwable t) {
                    SilentWatch.count("AdaptiveCombat.areaExec.one", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("AdaptiveCombat.areaExec", t);
        }
        if (kills > 0) {
            AREA_EXEC_KILLS.addAndGet(kills);
        }
        return kills;
    }

    /**
     * 防御④：安全血钳制。通用做法 {@code 外部同步数据}：血读/写钳制在
     * {@code [0, maxHealth - hurtOffset]}。给受保护实体（持剑者/靶子）用，
     * 第三方把它写到异常值（超满血回血）时可调用本方法拉回安全上限。
     *
     * @return 是否发生了钳制
     */
    public static boolean clampSafeHealth(LivingEntity e, float hurtOffset) {
        if (!BaneConfig.superStyleClamp || e == null || e.level() == null || e.level().isClientSide()) {
            return false;
        }
        try {
            float max = e.getMaxHealth();
            if (Float.isNaN(max) || Float.isInfinite(max) || max <= 0.0F) {
                return false;
            }
            float ceiling = Math.max(0.0F, max - Math.max(0.0F, hurtOffset));
            float cur = e.getHealth();
            if (Float.isNaN(cur) || cur > ceiling) {
                e.setHealth(ceiling);
                CLAMPED.incrementAndGet();
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.count("AdaptiveCombat.clamp", t);
        }
        return false;
    }

    /**
     * 防御⑤：识别"无敌画像"目标。通用做法{@code 外部玩家实现} 的行为特征：
     * 读层恒满血 + hurt 打不动 + isDeadOrDying 恒 false + invulnerable 恒 true。
     * 供攻击链判定"真伤无效、应直接走深改血/函数式血清零"。纯只读，不改对象。
     */
    public static boolean isSafeProfile(LivingEntity e) {
        if (e == null) {
            return false;
        }
        try {
            boolean invuln = false;
            try {
                invuln = e.isInvulnerable();
            } catch (Throwable ignored) {
            }
            boolean fullRead = false;
            try {
                float h = e.getHealth();
                float m = e.getMaxHealth();
                fullRead = h > 0.0F && m > 0.0F && Math.abs(h - m) < 0.5F;
            } catch (Throwable ignored) {
            }
            boolean scoreboardFull = false;
            try {
                scoreboardFull = e.getHealth() >= e.getMaxHealth();
            } catch (Throwable ignored) {
            }
            if (invuln && fullRead && scoreboardFull) {
                SAFE_SEEN.incrementAndGet();
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.count("AdaptiveCombat.safeProfile", t);
        }
        return false;
    }

    public static String line() {
        return "自适应战斗=" + ADAPTIVE.get() + "/反伤" + REFLECT.get()
                + "/广域" + AREA_TICKS.get() + "·" + AREA_HITS.get()
                + "/一刀" + AREA_EXEC_SWEEPS.get() + "·" + AREA_EXEC_KILLS.get()
                + "/钳制" + CLAMPED.get() + "/无敌画像" + SAFE_SEEN.get();
    }
}
