package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修735】**属性写守卫**：把敌人对「我方实体最大生命值」的直写按在方法入口。
 *
 * <h2>为什么（2026-11-17 12:48 局实证）</h2>
 * 本局用 `外部测试配置`（外部模组）打归零兽，服务端账本连续 50 分钟都是 `血=0.0`，
 * 而我们自己的 `restoreVitals` 明明每 tick 都在跑（`[修734] 血 0.0→0.0`）。
 * 反编译第三方帮助类可见它在攻击链里
 * `LivingEntity.getAttribute(MAX_HEALTH).setBaseValue(0.0)` —— 最大生命值变 0 后，
 * 原版 `setHealth(2048)` 会被 `clamp(0, getMaxHealth())` 重新夹回 0，回血永远无效。
 *
 * <p>做法：只登记**我方实体**的 MAX_HEALTH `AttributeInstance`（按对象身份），
 * 在该实例的 `setBaseValue` 入口拦掉“非有限 / 低于下限”的写入；我方修复动作
 * （{@link Reentry} 作用域）照常放行。另提供 {@link #ensureFloor} 做存量修复：
 * 移除 MAX_HEALTH 上的第三方 modifier（负向叠加同样能把有效上限打到 0），把 base 写回下限。
 *
 * <p>边界：只登记 MAX_HEALTH 这一条属性；不碰护甲/移速等其它属性（那些有各自的白名单）。
 */
public final class AttributeWard {

    /** 被登记守卫的 MAX_HEALTH 实例（按对象身份；实例被整体替换时下次 protect 会重新登记）。 */
    private static final Set<AttributeInstance> GUARDED =
            Collections.newSetFromMap(new IdentityHashMap<AttributeInstance, Boolean>());
    private static final int MAX_GUARDED = 128;

    /** 拦下的非法 base 写入次数。 */
    public static final AtomicLong BLOCKED = new AtomicLong();
    /** 存量修复（清 modifier / 写回 base）次数。 */
    public static final AtomicLong REPAIRED = new AtomicLong();
    /** 读/写失败次数。 */
    public static final AtomicLong FAILED = new AtomicLong();

    private static final java.util.Map<Integer, Long> LAST_LOG =
            new java.util.concurrent.ConcurrentHashMap<Integer, Long>();
    private static volatile String last = "-";

    private AttributeWard() {
    }

    /** 把某个实体的 MAX_HEALTH 实例纳入守卫（每 tick 都可调，幂等）。 */
    public static void protect(LivingEntity e) {
        try {
            if (e == null) {
                return;
            }
            AttributeInstance ai = e.getAttribute(Attributes.MAX_HEALTH);
            if (ai == null) {
                return;
            }
            synchronized (GUARDED) {
                if (GUARDED.size() > MAX_GUARDED && !GUARDED.contains(ai)) {
                    GUARDED.clear();
                }
                GUARDED.add(ai);
            }
        } catch (Throwable t) {
            SilentWatch.note("AttributeWard.protect", t);
        }
    }

    /**
     * 混入入口调用：这次 `setBaseValue` 要不要拦。
     *
     * @return true ⇒ 取消这次写入
     */
    public static boolean blocked(Object instance, double value) {
        try {
            if (!(instance instanceof AttributeInstance ai)) {
                return false;
            }
            synchronized (GUARDED) {
                if (!GUARDED.contains(ai)) {
                    return false;
                }
            }
            // 判据抽到 WriteFloor（纯逻辑，可做离线真值表）：
            //   我方修复/初始化写值放行；合法范围（含把上限调高）放行；只拦 NaN/Inf/低于下限。
            if (!WriteFloor.blockBaseWrite(true, Reentry.inside(), value)) {
                return false;
            }
            long n = BLOCKED.incrementAndGet();
            last = "base=" + value;
            noteThrottled("attrWard:" + System.identityHashCode(ai),
                    "[修735 属性守] 拦下第三方把我方实体 MAX_HEALTH 的 base 写成 " + value
                            + "（有效上限会被打到 0，随后 setHealth 全部被 clamp 成 0）｜累计 " + n + " 次");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("AttributeWard.blocked", t);
            return false;
        }
    }

    /**
     * 存量修复：清掉 MAX_HEALTH 上的第三方 modifier，并把 base 写到至少 floor。
     *
     * @return true = 修复后 getMaxHealth() > 0
     */
    public static boolean ensureFloor(LivingEntity e, double floor) {
        try {
            if (e == null) {
                return false;
            }
            protect(e);
            AttributeInstance ai = e.getAttribute(Attributes.MAX_HEALTH);
            if (ai == null) {
                FAILED.incrementAndGet();
                return false;
            }
            boolean changed = false;
            // 负向 modifier 一样能把有效上限打到 0：全部摘掉（我方实体不需要生命加成）。
            for (AttributeModifier m : new ArrayList<AttributeModifier>(ai.getModifiers())) {
                try {
                    ai.removeModifier(m);
                    changed = true;
                } catch (Throwable t) {
                    SilentWatch.note("AttributeWard.removeModifier", t);
                }
            }
            double base = ai.getBaseValue();
            if (!Double.isFinite(base) || base < floor) {
                Reentry.enter();
                try {
                    ai.setBaseValue(floor);
                } finally {
                    Reentry.exit();
                }
                changed = true;
            }
            double eff = e.getMaxHealth();
            if (!(eff > 0.0D)) {
                // 连 setBaseValue 都被对方掐了：直接写字段（只写这一个 double）。
                if (forceBase(ai, floor)) {
                    changed = true;
                }
            }
            boolean ok = e.getMaxHealth() > 0.0D;
            if (changed && ok) {
                REPAIRED.incrementAndGet();
                last = "base=" + ai.getBaseValue() + "/eff=" + e.getMaxHealth();
                noteThrottled("attrWardFix:" + e.getId(),
                        "[修735 属性守] 我方实体 MAX_HEALTH 被写坏 ⇒ 已清 modifier 并写回 base=" + floor
                                + "（有效上限 " + e.getMaxHealth() + "）｜累计 " + REPAIRED.get() + " 次");
            }
            if (!ok) {
                FAILED.incrementAndGet();
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("AttributeWard.ensureFloor", t);
            FAILED.incrementAndGet();
            return false;
        }
    }

    /** 直接写 baseValue 字段（官方名 / SRG 双候选）。 */
    private static boolean forceBase(AttributeInstance ai, double value) {
        try {
            for (Class<?> c = ai.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (String n : new String[]{"baseValue", "f_22092_"}) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        f.setDouble(ai, value);
                        return Math.abs(ai.getBaseValue() - value) < 0.001D;
                    } catch (NoSuchFieldException ignored) {
                        /* 换下一个候选名/上一层 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("AttributeWard.forceBase", t);
        }
        FAILED.incrementAndGet();
        return false;
    }

    private static void noteThrottled(String key, String msg) {
        try {
            long now = TrustedClock.monoMillis();
            Long lastMs = LAST_LOG.get(Integer.valueOf(key.hashCode()));
            if (lastMs != null && now - lastMs.longValue() < 5000L) {
                return;
            }
            if (LAST_LOG.size() > 256) {
                LAST_LOG.clear();
            }
            LAST_LOG.put(Integer.valueOf(key.hashCode()), Long.valueOf(now));
            GuardEvents.reportThrottled(key, msg);
        } catch (Throwable t) {
            SilentWatch.note("AttributeWard.note", t);
        }
    }

    /** 自证行。 */
    public static String line() {
        return "属性守=拦" + BLOCKED.get() + "/修" + REPAIRED.get() + "/失" + FAILED.get()
                + ("-".equals(last) ? "" : "（" + last + "）");
    }
}
