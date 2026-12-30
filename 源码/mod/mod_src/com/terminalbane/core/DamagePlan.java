package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修899 · 车B/A2】**改血路径选择器**。
 *
 * <p>问题：`execute` 里改血/处决是**固定串跑**——不管目标是原版僵尸还是"自己覆写了
 * getHealth()/isDeadOrDying()"的对手实体，都跑同一串手段。19:xx 那局的 `[修854 覆写探测]` 已经证明：
 * 对手模组的 `ExternalEntity/ExternalEntity/ExternalEntity`、外部生物模组 的 `BossEntity`、连我方 `AnnihilationBeast`
 * 都自己声明了这些方法 ⇒ 基类插桩对它们**一行都不执行**，串跑的前半段纯属白花时间。
 *
 * <p>本类只做三件事（不新增伤害手段）：
 * <ol>
 *   <li>**探测**目标覆写了哪些关键方法（反射 {@code getDeclaredMethod}，每类只探一次，结果缓存）；</li>
 *   <li>给出**建议路径**：读被覆写 ⇒ 别指望"读血判断"，直接走字段/属性/直杀；死亡判定被覆写 ⇒ 直杀优先；</li>
 *   <li>把结论写进 {@link ActionLedger} 与 {@link AttackRetry}（难杀表/总攻判定会读它）。</li>
 * </ol>
 *
 * <p>下一阶段（未在本车做）：把 execute 里那串固定调用改成按 {@link Plan} 顺序执行。
 */
public final class DamagePlan {

    /** 建议路径（位标志，可组合）。 */
    public static final int FIELD = 1;      // 字段直写（HealthTakeover/TrueHealth）
    public static final int ATTR = 2;       // 属性归零（MAX_HEALTH）
    public static final int SYNC = 4;       // 同步数据改写（SynchedEntityData）
    public static final int HURT = 8;       // 走 hurt（有真实伤害反馈）
    public static final int DIRECT = 16;    // 直杀/强摘（不走血量）

    /** 探测结果：哪几个关键方法被 LivingEntity 之下的活类覆写（附声明类证据）。 */
    public static final class Plan {
        public final boolean overridesHealth;
        public final boolean overridesDeath;
        public final boolean overridesMax;
        public final int mask;
        /** 【20261223】活方法 getMethod().getDeclaringClass()：只有 LivingEntity 之下才算覆写。 */
        public final Class<?> healthOwner;
        public final Class<?> deathOwner;
        public final Class<?> maxOwner;

        Plan(boolean health, boolean death, boolean max, int mask,
             Class<?> healthOwner, Class<?> deathOwner, Class<?> maxOwner) {
            this.overridesHealth = health;
            this.overridesDeath = death;
            this.overridesMax = max;
            this.mask = mask;
            this.healthOwner = healthOwner;
            this.deathOwner = deathOwner;
            this.maxOwner = maxOwner;
        }

        public String text() {
            return (overridesHealth ? "读血覆写" : "读血原版") + "@" + ownerText(healthOwner)
                    + "/" + (overridesDeath ? "判死覆写" : "判死原版") + "@" + ownerText(deathOwner)
                    + "/" + (overridesMax ? "上限覆写" : "上限原版") + "@" + ownerText(maxOwner);
        }

        public String pathText() {
            StringBuilder sb = new StringBuilder();
            if ((mask & FIELD) != 0) sb.append("字段,");
            if ((mask & ATTR) != 0) sb.append("属性,");
            if ((mask & SYNC) != 0) sb.append("同步,");
            if ((mask & HURT) != 0) sb.append("hurt,");
            if ((mask & DIRECT) != 0) sb.append("直杀,");
            if (sb.length() == 0) sb.append("原版");
            sb.setLength(sb.length() - 1);
            return sb.toString();
        }
    }

    private static final java.util.Map<String, Plan> CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Plan>();
    private static final java.util.concurrent.atomic.AtomicLong PLANNED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private DamagePlan() {
    }

    /**
     * 【20261223】给目标算一份计划。
     *
     * <p>旧实现 {@code declares()} 一直走到 Object，而 getHealth/isDeadOrDying/getMaxHealth 本就声明在
     * {@link LivingEntity} ⇒ 对所有 LivingEntity 恒判"读血覆写/判死覆写/上限覆写"；且 CACHE 永不过期，
     * 剥完覆写仍报覆写。现在改为：
     * <ul>
     *   <li>用 {@code getMethod(名).getDeclaringClass()} 取<b>活方法</b>的声明类（SRG/开发名双查）；</li>
     *   <li>只有声明类在 LivingEntity <b>之下</b>（目标类或其父类，直到 LivingEntity 之前）才算覆写；</li>
     *   <li>每次调用都现探声明类，声明类变了就重建计划（外部 redefine/剥覆写/还原都能立刻看到）。</li>
     * </ul>
     */
    public static Plan of(Entity target) {
        try {
            if (target == null) {
                return new Plan(false, false, false, HURT | DIRECT, null, null, null);
            }
            Class<?> c = target.getClass();
            Class<?> ho = ownerOf(c, "m_21223_", "getHealth", float.class);        // getHealth
            Class<?> dO = ownerOf(c, "m_21224_", "isDeadOrDying", boolean.class); // isDeadOrDying
            Class<?> mo = ownerOf(c, "m_21233_", "getMaxHealth", float.class);    // getMaxHealth
            String cls = c.getName();
            Plan old = CACHE.get(cls);
            if (old != null && old.healthOwner == ho && old.deathOwner == dO && old.maxOwner == mo) {
                return old;
            }
            boolean health = isOverride(ho);
            boolean death = isOverride(dO);
            boolean max = isOverride(mo);
            int mask = 0;
            // 读血/上限被覆写 ⇒ "读到的数"不可信，必须走字段/属性
            if (health || max) {
                mask |= FIELD | ATTR | SYNC;
            }
            // 判死被覆写 ⇒ 血量归零也不一定死，直杀优先
            if (death) {
                mask |= DIRECT;
            }
            if (mask == 0) {
                mask = HURT | FIELD;
            }
            Plan p = new Plan(health, death, max, mask, ho, dO, mo);
            CACHE.put(cls, p);
            PLANNED.incrementAndGet();
            last = shortName(cls) + " ⇒ " + p.text();
            return p;
        } catch (Throwable t) {
            SilentWatch.note("DamagePlan.of", t);
            return new Plan(false, false, false, HURT | DIRECT, null, null, null);
        }
    }

    /** 【20261223】剥覆写/重转换后清掉该类的计划缓存（下一次 of 现探活方法）。 */
    public static void invalidate(Class<?> c) {
        if (c != null) {
            CACHE.remove(c.getName());
        }
    }

    /** 处决前调用：算计划 + 记台账（同类别只记一次，避免刷屏）。 */
    public static Plan begin(Entity target, String where) {
        Plan p = of(target);
        try {
            if (target instanceof LivingEntity) {
                ActionLedger.record("修899 改血计划",
                        (where == null ? "-" : where) + "｜" + shortName(target.getClass().getName())
                                + "｜" + p.text() + "｜建议=" + p.pathText());
            }
            GuardEvents.reportThrottled("damagePlan:" + target.getClass().getName(),
                    "[修899 改血计划] " + shortName(target.getClass().getName())
                            + "｜" + p.text() + " ⇒ 建议走 " + p.pathText()
                            + "｜活方法 getHealth@" + ownerText(p.healthOwner)
                            + " isDeadOrDying@" + ownerText(p.deathOwner)
                            + " getMaxHealth@" + ownerText(p.maxOwner));
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return p;
    }

    /** 目标是否是"读血被覆写"的硬目标（给 AttackRetry 判定用）。 */
    public static boolean hardRead(Entity target) {
        try {
            Plan p = of(target);
            return p.overridesHealth || p.overridesMax || p.overridesDeath;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【20261223】活方法声明类：{@code c.getMethod(SRG 或开发名)} 返回最具体覆写；只在 getMethod 前查
     * LivingEntity 会被子类覆写遮蔽，所以直接在目标类上查。找不到返回 null。
     */
    private static Class<?> ownerOf(Class<?> c, String srg, String official, Class<?> ret) {
        try {
            for (String n : new String[]{srg, official}) {
                try {
                    // 【20261224】改走 ReflectCacheKiller：对手把 Class.reflectionData 的 publicMethods
                    //   清成空数组时 c.getMethod 会退化到父类声明（真相探针曾误报 某实体模组 getHealth@LivingEntity）。
                    java.lang.reflect.Method m = ReflectCacheKiller.publicMethod(c, n);
                    if (m != null && (ret == null || m.getReturnType() == ret)) {
                        return m.getDeclaringClass();
                    }
                } catch (Throwable ignored) {
                    /* 换下一个名字 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("DamagePlan.ownerOf", t);
        }
        return null;
    }

    /** 声明类是否在 LivingEntity 之下（目标类/其父类）；LivingEntity 及更上的 Entity/Object 都是原版声明。 */
    private static boolean isOverride(Class<?> owner) {
        return owner != null && !owner.isAssignableFrom(LivingEntity.class);
    }

    private static String ownerText(Class<?> owner) {
        return owner == null ? "未找到" : owner.getName();
    }

    private static String shortName(String cls) {
        int i = cls.lastIndexOf('.');
        return i > 0 ? cls.substring(i + 1) : cls;
    }

    /** 自证行片段。 */
    public static String line() {
        return "改血计划=" + CACHE.size() + "类/末次 " + last;
    }
}
