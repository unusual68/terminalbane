package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.server.level.ServerPlayer;

/**
 * 【修1098】**字段锚**：对任意实体拍"字段底片"，并按需回滚到该底片。
 *
 * <h2>它解决什么</h2>
 * 现有六个字段类全是**自动、后台、只守自己**的：
 * <ul>
 *   <li>{@link FieldBacktrack} 只守我方 7 个核心类的 <b>静态</b>字段；</li>
 *   <li>{@link FieldRollback} 只回玩家经验；</li>
 *   <li>{@link PlayerFieldWatch} 只管护体玩家的 4 个字段；</li>
 *   <li>{@link FieldIsolation} / {@link StaticFieldSentinel} 只告警，不提供"回到某一刻"。</li>
 * </ul>
 * 对手的物品类手段（每刀 restoreAllField、把 phase/shield/revive 计时器拨回去）打的是
 * <b>实体实例字段</b>，上面六个类一个都覆盖不到；而且没有任何一个能被玩家<b>主动指向某个对象</b>。
 * 本类就是那只手：拍一张底片，随时洗回去。
 *
 * <h2>三条硬约束（决定了实现形态）</h2>
 * <ol>
 *   <li><b>运行期改写通道已判死</b>（修1097 {@code RtHealth}）⇒ 只能"读 → 比 → 写回"，
 *       不是拦截写。所以必须有显式"拍底片"动作，否则回滚没有基准。</li>
 *   <li><b>全实体每 tick 扫字段成本不可接受</b>（{@code EntityPurge} 预算已压到 5ms）⇒ 只做定点、手动。</li>
 *   <li><b>深拷贝实体引用会拖住整棵对象图</b> ⇒ 只存"值类型字段"，容器/实体引用一律跳过并计数说明。</li>
 * </ol>
 *
 * <h2>拍什么、不拍什么</h2>
 * <ul>
 *   <li><b>拍</b>：类层次（到 {@code Entity} 为止，不含 Object）里所有非 static、非 final、
 *       非 synthetic 的 {@code 基本类型 / 装箱 / String} 字段；9 个危险属性的 base 值；
 *       {@code persistentData} 的深拷贝。</li>
 *   <li><b>不拍</b>：身份与运动字段（{@code id} / {@code tickCount} / 朝向 / 位移 / 碰撞标记等，
 *       见 {@link #BANNED}）——回滚它们会把实体从实体表里踢出去、或造成瞬移与动画卡死；
 *       <b>战斗时序字段</b>（{@code deathTime} / {@code hurtTime} / {@code invulnerableTime} 等，
 *       见 {@link #COMBAT}）——拍了等于把"我方战果"也存进底片，回滚就撤销击杀；
 *       容器与对象引用（{@code Map} / {@code List} / {@code Entity}）——只存一层拷贝会让两边状态
 *       互相污染，宁可不碰。</li>
 * </ul>
 *
 * <h2>回滚语义（修1099）</h2>
 * 默认不是"完整还原"，而是<b>只降不升</b>：属性 base 与 {@code persistentData} 的数值键只在
 * "当前值<b>高于</b>底片"时压回去；低于底片一律保留——那是我方 {@link AttributePurge} /
 * {@link NbtStateScrub} 的压制结果，写回等于自己解除自己的压制。
 * 需要真正"回到原样"时把 {@link BaneConfig#fieldAnchorStrictRollback} 打开，并自行承担后果。
 *
 * <h2>边界</h2>
 * 默认拒绝对玩家操作（{@link BaneConfig#fieldAnchorSelf} 才放行），因为"错一次就是秒杀真人"；
 * 异常全吞，绝不影响世界 tick；每个目标最多保留 {@link BaneConfig#fieldAnchorGens} 代底片，
 * 同时最多 32 个目标（LRU 外的直接丢弃，避免长局累积）。
 */
public final class FieldAnchor {

    /**
     * 身份 / 运动 / 碰撞：回滚它们会把实体踢出实体表或造成瞬移，必须排除。
     *
     * <p><b>为什么每个名字写两遍</b>：开发环境（gradle runClient）字段是 MCP 名，
     * 玩家装的 jar 运行时是 <b>SRG 名</b>（{@code f_19848_} 这种）。只写 MCP 名的话，
     * 到了实机黑名单会<b>全部匹配不上</b>，等于没写——这正是"开发能过、装机就炸"的典型坑。
     * SRG 名取自本工程 {@code build/createMcpToSrg/output.tsrg}（1.20.1-20230612 映射，javap 复核）。
     */
    private static final Set<String> BANNED = Set.of(
            // Entity · 身份与运动（MCP / SRG）
            "id", "f_19848_",
            "tickCount", "f_19797_",
            "walkDist", "f_19787_",
            "walkDistO", "f_19867_",
            "moveDist", "f_19788_",
            "yRot", "f_19857_",
            "xRot", "f_19858_",
            "xRotO", "f_19860_",
            "yRotO", "f_19859_",
            "fallDistance", "f_19789_",
            "portalCooldown", "f_19839_",
            "boardingCooldown", "f_19851_",
            "onGround",
            "horizontalCollision", "f_19862_",
            "verticalCollision", "f_19863_",
            "verticalCollisionBelow", "f_201939_",
            "minorHorizontalCollision", "f_185931_",
            "noPhysics", "f_19794_",
            "noCulling", "f_19811_",
            "hasImpulse", "f_19812_",
            "justMoved",
            "wasOnFire", "f_146810_",
            "remainingFireTicks", "f_19831_",
            "firstTick", "f_19803_",
            "airSupply",
            // Entity · 无敌帧（回滚会把对手刚挨过的无敌重新拉满）
            "invulnerableTime", "f_19802_",
            // LivingEntity · 朝向与挥击动画
            "yHeadRot", "f_20885_",
            "yBodyRot", "f_20883_",
            "yHeadRotO", "f_20886_",
            "yBodyRotO", "f_20884_",
            "swinging", "f_20911_",
            "swingTime", "f_20913_"
    );

    /**
     * 【修1099】<b>战斗时序字段</b>：拍了会"把我方战果也存进底片"，回滚时再写回去——
     * 等于撤销击杀。这类字段一律不拍，也不允许通过严格模式放行。
     *
     * <p>最要命的是 {@code deathTime}：{@code LivingEntity.tickDeath()} 靠
     * {@code ++deathTime >= 20} 才进 {@code die()}。底片若停在 0，回滚一次就把死亡计时清零，
     * 对手<b>当场复活</b>；连续回滚就永远不死。这与修1093 的 {@code ClassDowngrade}
     * 自我抵消是同一族缺陷。
     *
     * <p>其余是受击硬直 / 伤害吸收 / 动画计时：回滚它们会让对手白拿一轮无敌帧或硬直，
     * 属于"打不死"的另一种成因。SRG 名同样取自 {@code output.tsrg} + {@code javap -p} 复核。
     */
    private static final Set<String> COMBAT = Set.of(
            "deathTime", "f_20919_",
            "hurtTime", "f_20916_",
            "noActionTime", "f_20891_",
            "lastHurt", "f_20898_",
            "lastHurtByPlayerTime", "f_20889_",
            "attackAnim", "f_20921_",
            "oAttackAnim", "f_20920_",
            "absorptionAmount", "f_20955_",
            "removeArrowTime", "f_20914_",
            "useItemRemaining", "f_20936_"
    );

    /** 9 个危险属性：与 {@link AttributePurge} 同一张表（那边是清零，这边是还原）。 */
    private static final Attribute[] ATTRS = {
            Attributes.MAX_HEALTH,
            Attributes.ATTACK_DAMAGE,
            Attributes.ARMOR,
            Attributes.ARMOR_TOUGHNESS,
            Attributes.KNOCKBACK_RESISTANCE,
            Attributes.MOVEMENT_SPEED,
            Attributes.ATTACK_SPEED,
            Attributes.FLYING_SPEED,
            Attributes.FOLLOW_RANGE
    };

    /** 每个目标最多几代底片（配置值做上下限夹取）。 */
    private static final int MAX_GENS = 5;
    /** 同时保留底片的目标上限。 */
    private static final int MAX_TARGETS = 32;
    /** 底片有效期（右键空气回滚的时间窗）。 */
    private static final long TTL_MS = 30_000L;

    /** 一代底片。 */
    static final class Gen {
        final long at;
        final String cls;
        final Map<Field, Object> vals;
        final double[] attrs;
        final CompoundTag nbt;
        final int skipped;
        /**
         * 【修1099】拍这张底片时的 {@link SwapEpoch}。底片里存的是 {@code Field} 对象，
         * 而 {@code Field} 绑定在<b>具体类</b>上：换类（孪生替换 / 降级）之后，用旧类的
         * Field 去读新对象必抛 {@code IllegalArgumentException}，表现为"回滚失败 N"，
         * 很容易被误读成"对手在保护这些字段"。纪元一对不上就直接判底片失效。
         */
        final long epoch;

        Gen(long at, String cls, Map<Field, Object> vals, double[] attrs, CompoundTag nbt, int skipped) {
            this.at = at;
            this.cls = cls;
            this.vals = vals;
            this.attrs = attrs;
            this.nbt = nbt;
            this.skipped = skipped;
            this.epoch = SwapEpoch.get();
        }
    }

    /** 【修1099】右键空气的回滚目标：实体 id + 时刻 + 维度（跨维度后同 id 可能是另一只）。 */
    static final class Last {
        final int id;
        final long at;
        final String dim;

        Last(int id, long at, String dim) {
            this.id = id;
            this.at = at;
            this.dim = dim;
        }
    }

    /** 实体 → 底片队列（最新在队尾）。 */
    private static final Map<UUID, Deque<Gen>> BOOK = new ConcurrentHashMap<UUID, Deque<Gen>>();
    /** 玩家 → 最后拍过的目标（右键空气时回滚谁）。 */
    private static final Map<UUID, Last> LAST = new ConcurrentHashMap<UUID, Last>();

    private static final AtomicLong SNAPS = new AtomicLong();
    private static final AtomicLong ROLLBACKS = new AtomicLong();
    private static final AtomicLong WROTE = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();

    private FieldAnchor() {
    }

    /**
     * 拍一张底片。
     *
     * @param sp     操作者（用于记录"右键空气回滚谁"；可为 null）
     * @param target 目标实体
     * @return 一行给玩家看的结果
     */
    public static String snap(ServerPlayer sp, Entity target) {
        if (!BaneConfig.fieldAnchor) {
            return "§c[字段锚] 已在配置中关闭（fieldAnchor=false）";
        }
        if (target == null) {
            return "§c[字段锚] 没有目标：请对准一个生物右键。";
        }
        if (!allow(target)) {
            return "§c[字段锚] 拒绝对该目标操作（玩家需 fieldAnchorSelf=true）。";
        }
        try {
            long now = TrustedClock.monoMillis();
            Map<Field, Object> vals = new LinkedHashMap<Field, Object>();
            int skipped = 0;
            int[] stats = new int[2];
            List<Field> fields = fieldsOf(target.getClass(), stats);
            for (int i = 0; i < fields.size(); i++) {
                Field f = fields.get(i);
                try {
                    Object v = f.get(target);
                    if (v == null) {
                        skipped++;
                        continue;
                    }
                    vals.put(f, v);
                } catch (Throwable t) {
                    skipped++;
                }
            }
            double[] attrs = readAttrs(target);
            CompoundTag nbt = null;
            try {
                CompoundTag src = target.getPersistentData();
                nbt = src == null ? new CompoundTag() : src.copy();
            } catch (Throwable ignored) {
                /* 允许：拿不到 persistentData 就只做字段层 */
            }

            Deque<Gen> q = BOOK.get(target.getUUID());
            if (q == null) {
                if (BOOK.size() >= MAX_TARGETS) {
                    evictOldest();
                }
                q = new ArrayDeque<Gen>();
                BOOK.put(target.getUUID(), q);
            }
            Gen g = new Gen(now, target.getClass().getName(), vals, attrs, nbt, skipped);
            synchronized (q) {
                // 与上一代完全相同的底片不重复入队（避免连点把历史挤掉）
                Gen last = q.peekLast();
                if (last != null && sameGen(last, g)) {
                    return "§7[字段锚] 与上一代底片相同（" + vals.size() + " 字段），未重复记录。";
                }
                q.addLast(g);
                int cap = Math.max(1, Math.min(MAX_GENS, BaneConfig.fieldAnchorGens));
                while (q.size() > cap) {
                    q.removeFirst();
                }
            }
            if (sp != null) {
                if (LAST.size() > 64) {
                    LAST.clear();
                }
                LAST.put(sp.getUUID(), new Last(target.getId(), now, dimOf(target)));
            }
            SNAPS.incrementAndGet();
            return "§b[字段锚] §a底片 #" + genNo(target) + " 已拍｜§f"
                    + target.getType().toShortString() + " §7(" + shortName(g.cls) + ")"
                    + "｜字段 §e" + vals.size() + " §7· 属性 §e" + countAttrs(attrs)
                    + " §7· NBT §e" + nbtSize(nbt)
                    + (skipped > 0 ? " §8(跳过 " + skipped + ")" : "")
                    + (stats[1] > 0 ? " §8· 战斗字段 " + stats[1] + " 不拍" : "")
                    + " §7｜§f30 秒内右键空气可回滚";
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("FieldAnchor.snap", t);
            return "§c[字段锚] 拍底片失败：" + t.getClass().getSimpleName();
        }
    }

    /** 回滚指定目标到最新一代底片。 */
    public static String rollback(Entity target) {
        if (!BaneConfig.fieldAnchor) {
            return "§c[字段锚] 已在配置中关闭（fieldAnchor=false）";
        }
        if (target == null) {
            return "§c[字段锚] 目标已不在世界。";
        }
        Deque<Gen> q = BOOK.get(target.getUUID());
        if (q == null) {
            return "§c[字段锚] 这个目标没有底片，先右键它拍一张。";
        }
        Gen g;
        synchronized (q) {
            g = q.peekLast();
        }
        if (g == null) {
            return "§c[字段锚] 底片队列为空。";
        }
        if (TrustedClock.monoMillis() - g.at > TTL_MS * 4L) {
            return "§c[字段锚] 底片已过期（超过 2 分钟），请重新拍。";
        }
        // 【修1099】换类后 Field 全部失效：直接判底片作废，而不是让每个字段各抛一次异常
        //   最后报成"失败 N"（那会被误读成"对手在保护这些字段"）。
        if (g.epoch != SwapEpoch.get()) {
            BOOK.remove(target.getUUID());
            return "§c[字段锚] 底片拍于换类前（纪元 " + g.epoch + " → " + SwapEpoch.get()
                    + "），旧类的 Field 已对不上，底片作废，请重新拍。";
        }
        if (!allow(target)) {
            return "§c[字段锚] 拒绝对该目标操作（玩家需 fieldAnchorSelf=true）。";
        }
        try {
            int changed = 0;
            int same = 0;
            int fail = 0;
            for (Map.Entry<Field, Object> en : g.vals.entrySet()) {
                Field f = en.getKey();
                try {
                    Object cur = f.get(target);
                    if (java.util.Objects.equals(cur, en.getValue())) {
                        same++;
                        continue;
                    }
                    f.set(target, en.getValue());
                    changed++;
                } catch (Throwable t) {
                    fail++;
                }
            }
            int[] held = new int[1];
            int attrChanged = writeAttrs(target, g.attrs, held);
            int nbtChanged = writeNbt(target, g.nbt, held);
            WROTE.addAndGet(changed + attrChanged + nbtChanged);
            ROLLBACKS.incrementAndGet();
            if (changed + attrChanged + nbtChanged == 0) {
                return "§7[字段锚] 与底片一致，无需回滚（比对 " + same + " 字段"
                        + (fail > 0 ? "，失败 " + fail : "")
                        + (held[0] > 0 ? "，压制态保留 " + held[0] : "") + "）。";
            }
            return "§b[字段锚] §a已回滚｜§f" + target.getType().toShortString()
                    + " §7字段 §e" + changed + " §7· 属性 §e" + attrChanged
                    + " §7· NBT §e" + nbtChanged
                    + (held[0] > 0 ? " §7· §8压制态保留 §e" + held[0] : "")
                    + " §7（一致 " + same + (fail > 0 ? "，失败 " + fail : "") + "）"
                    + " §8← 底片 #" + genNo(target) + " / " + ((TrustedClock.monoMillis() - g.at) / 1000L) + "s 前";
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.note("FieldAnchor.rollback", t);
            return "§c[字段锚] 回滚失败：" + t.getClass().getSimpleName();
        }
    }

    /** 右键空气：回滚该玩家 30 秒内最后拍过的目标。 */
    public static String rollbackLast(ServerPlayer sp) {
        if (sp == null) {
            return "§c[字段锚] 只有服务端玩家可用。";
        }
        Last rec = LAST.get(sp.getUUID());
        if (rec == null) {
            return "§c[字段锚] 还没有底片：先用它右键一个生物。";
        }
        long age = TrustedClock.monoMillis() - rec.at;
        if (age > TTL_MS) {
            return "§c[字段锚] 底片已过期（" + (age / 1000L) + "s > 30s），请重新对准目标右键。";
        }
        // 【修1099】实体 id 只在单个维度内唯一：跨维度后同 id 可能是另一只生物，
        //   不校验维度就会把底片套到错的对象上（还是"回滚成功"的假绿）。
        String nowDim = dimOf(sp);
        if (rec.dim != null && nowDim != null && !rec.dim.equals(nowDim)) {
            return "§c[字段锚] 目标在 " + rec.dim + "，你当前在 " + nowDim
                    + "，跨维度不回滚（id 会撞车）。";
        }
        Entity e = null;
        try {
            e = sp.serverLevel().getEntity(rec.id);
        } catch (Throwable ignored) {
            /* 允许 */
        }
        if (e == null || e.isRemoved()) {
            return "§c[字段锚] 目标已不在世界（可能被移除成了幽灵）。";
        }
        return rollback(e);
    }

    /** 只读差异：不写任何字段，给因果戳/排障用。 */
    public static String peek(Entity target) {
        Deque<Gen> q = BOOK.get(target.getUUID());
        if (q == null) {
            return "无底片";
        }
        Gen g;
        synchronized (q) {
            g = q.peekLast();
        }
        if (g == null) {
            return "无底片";
        }
        int diff = 0;
        for (Map.Entry<Field, Object> en : g.vals.entrySet()) {
            try {
                if (!java.util.Objects.equals(en.getKey().get(target), en.getValue())) {
                    diff++;
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        return "底片 #" + genNo(target) + "：" + diff + "/" + g.vals.size() + " 字段与底片不同";
    }

    public static String line() {
        return "字段锚=" + (BaneConfig.fieldAnchor ? "开" : "关")
                + "/拍" + SNAPS.get() + "/回" + ROLLBACKS.get() + "/写" + WROTE.get()
                + "/目标" + BOOK.size() + "/严格" + (BaneConfig.fieldAnchorStrictRollback ? "开" : "关");
    }

    // ---------------------------------------------------------------- 内部

    private static boolean allow(Entity e) {
        if (e == null || e.isRemoved()) {
            return false;
        }
        if (e instanceof ServerPlayer) {
            return BaneConfig.fieldAnchorSelf;
        }
        return true;
    }

    /** 收集值类型字段：父类在前、子类在后（写回时依赖字段先落位）。 */
    static List<Field> fieldsOf(Class<?> c) {
        return fieldsOf(c, null);
    }

    /**
     * @param stats 可选输出：{@code stats[0]}=因身份/运动被排除，{@code stats[1]}=因战斗时序被排除
     */
    static List<Field> fieldsOf(Class<?> c, int[] stats) {
        List<Field> out = new ArrayList<Field>();
        List<Class<?>> chain = new ArrayList<Class<?>>();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            chain.add(0, k);
        }
        for (int i = 0; i < chain.size(); i++) {
            Field[] fs;
            try {
                fs = chain.get(i).getDeclaredFields();
            } catch (Throwable t) {
                continue;
            }
            for (int j = 0; j < fs.length; j++) {
                Field f = fs[j];
                try {
                    int m = f.getModifiers();
                    if (Modifier.isStatic(m) || Modifier.isFinal(m) || f.isSynthetic()) {
                        continue;
                    }
                    if (BANNED.contains(f.getName())) {
                        if (stats != null && stats.length > 0) {
                            stats[0]++;
                        }
                        continue;
                    }
                    // 【修1099】战斗时序字段：拍了就等于把"我方战果"也存进底片
                    if (COMBAT.contains(f.getName())) {
                        if (stats != null && stats.length > 1) {
                            stats[1]++;
                        }
                        continue;
                    }
                    if (!valueType(f.getType())) {
                        continue;
                    }
                    f.setAccessible(true);
                    out.add(f);
                } catch (Throwable ignored) {
                    /* 允许：单个字段不可访问就跳过 */
                }
            }
        }
        return out;
    }

    /** 【修1099】维度标识：用于"右键空气回滚"时确认目标还在同一维度。 */
    private static String dimOf(Entity e) {
        try {
            return e == null ? null : String.valueOf(e.level().dimension().location());
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean valueType(Class<?> t) {
        return t.isPrimitive()
                || t == Integer.class || t == Long.class || t == Float.class || t == Double.class
                || t == Short.class || t == Byte.class || t == Boolean.class || t == Character.class
                || t == String.class;
    }

    private static double[] readAttrs(Entity e) {
        double[] out = new double[ATTRS.length];
        java.util.Arrays.fill(out, Double.NaN);
        if (!(e instanceof LivingEntity le)) {
            return out;
        }
        for (int i = 0; i < ATTRS.length; i++) {
            try {
                AttributeInstance inst = le.getAttribute(ATTRS[i]);
                if (inst != null) {
                    out[i] = inst.getBaseValue();
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        return out;
    }

    /**
     * 把属性 base 写回底片值。
     *
     * <p>【修1099】默认<b>只降不升</b>：当前值高于底片才压回去（对手堆属性），
     * 当前值低于底片则<b>保留</b>——那是我方 {@link AttributePurge} 的压制
     * （maxHealth/护甲/攻击 base 归零）。旧实现无条件写回，等于"回滚一次就把自己的压制解掉"，
     * 与修1093 {@code ClassDowngrade} 把孪生类降回原版是同一族自我抵消。
     *
     * @param heldOut 可选输出：{@code heldOut[0]}=因"比我方压制更低"而保留的项数
     */
    private static int writeAttrs(Entity e, double[] attrs, int[] heldOut) {
        if (!(e instanceof LivingEntity le) || attrs == null) {
            return 0;
        }
        int n = 0;
        for (int i = 0; i < ATTRS.length && i < attrs.length; i++) {
            if (Double.isNaN(attrs[i])) {
                continue;
            }
            try {
                AttributeInstance inst = le.getAttribute(ATTRS[i]);
                if (inst == null) {
                    continue;
                }
                double cur = inst.getBaseValue();
                if (Double.compare(cur, attrs[i]) == 0) {
                    continue;
                }
                if (!BaneConfig.fieldAnchorStrictRollback && cur < attrs[i]) {
                    if (heldOut != null && heldOut.length > 0) {
                        heldOut[0]++;
                    }
                    continue;
                }
                inst.setBaseValue(attrs[i]);
                n++;
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        return n;
    }

    /**
     * 把 {@code persistentData} 写回底片。
     *
     * <p>【修1099】与属性同一条规则：默认<b>只降不升</b>。{@link NbtStateScrub} 把
     * {@code revive/shield/invuln} 一类语义键清零后，旧实现会把底片里的原值写回去，
     * 等于"回滚一次就把 NBT 清洗撤销"。现在只有当前值<b>高于</b>底片才压回。
     */
    private static int writeNbt(Entity e, CompoundTag want, int[] heldOut) {
        if (want == null) {
            return 0;
        }
        int n = 0;
        try {
            CompoundTag cur = e.getPersistentData();
            if (cur == null) {
                return 0;
            }
            for (String k : new ArrayList<String>(want.getAllKeys())) {
                // 我们自己的 tb.* 键不回滚：那是台账/身份标记，不是对手状态
                if (k == null || k.startsWith("tb.")) {
                    continue;
                }
                try {
                    Tag oldT = want.get(k);
                    Tag curT = cur.get(k);
                    if (java.util.Objects.equals(curT, oldT)) {
                        continue;
                    }
                    if (!BaneConfig.fieldAnchorStrictRollback && oldT != null && curT != null
                            && oldT instanceof NumericTag nt && curT instanceof NumericTag ct) {
                        double a = nt.getAsDouble();
                        double b = ct.getAsDouble();
                        if (Double.isFinite(a) && Double.isFinite(b) && b <= a) {
                            if (heldOut != null && heldOut.length > 0) {
                                heldOut[0]++;
                            }
                            continue;
                        }
                    }
                    cur.put(k, oldT.copy());
                    n++;
                } catch (Throwable ignored) {
                    /* 允许：单键类型异常跳过 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return n;
    }

    private static boolean sameGen(Gen a, Gen b) {
        if (a.vals.size() != b.vals.size()) {
            return false;
        }
        for (Map.Entry<Field, Object> en : b.vals.entrySet()) {
            if (!java.util.Objects.equals(a.vals.get(en.getKey()), en.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static int genNo(Entity e) {
        Deque<Gen> q = BOOK.get(e.getUUID());
        if (q == null) {
            return 0;
        }
        synchronized (q) {
            return q.size();
        }
    }

    private static int countAttrs(double[] a) {
        int n = 0;
        if (a != null) {
            for (int i = 0; i < a.length; i++) {
                if (!Double.isNaN(a[i])) {
                    n++;
                }
            }
        }
        return n;
    }

    private static int nbtSize(CompoundTag t) {
        try {
            return t == null ? 0 : t.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static String shortName(String cls) {
        if (cls == null) {
            return "?";
        }
        int i = cls.lastIndexOf('.');
        return i < 0 ? cls : cls.substring(i + 1);
    }

    /** 超过目标上限时，丢掉最早拍的那个（BOOK 无序，取最旧的底片时间）。 */
    private static void evictOldest() {
        try {
            UUID oldest = null;
            long at = Long.MAX_VALUE;
            for (Map.Entry<UUID, Deque<Gen>> en : BOOK.entrySet()) {
                Deque<Gen> q = en.getValue();
                Gen g;
                synchronized (q) {
                    g = q.peekFirst();
                }
                if (g != null && g.at < at) {
                    at = g.at;
                    oldest = en.getKey();
                }
            }
            if (oldest != null) {
                BOOK.remove(oldest);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }
}
