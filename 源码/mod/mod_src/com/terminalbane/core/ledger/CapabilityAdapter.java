package com.terminalbane.core.ledger;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修937】**Capability 适配器**：覆盖 Forge 1.20.1 里最"合法"的隐藏血量位置。
 *
 * <p>外部审计指出的漏点（成立）：四个既有适配器覆盖"静态集合 / 静态真值表 / 静态钳制表 / 实体字段"，
 * **没有一个写 Capability**。而 `AttachCapabilitiesEvent → ICapabilityProvider` 正是模组放
 * "自定义血量/真值"最正统的位置。
 *
 * <p>做法（与模组无关）：
 * <ol>
 *   <li>目标本身是 {@code ICapabilityProvider}（或声明了 {@code getCapability}）⇒ 认定它挂载了附加数据；</li>
 *   <li>沿它的**实例字段**下探一层（跳过静态/原版/我方），找两种东西：
 *     <ul>
 *       <li>带 {@code setHealth(float)} / {@code damage(float, DamageSource)} / {@code hurt(...)} 的对象 ⇒ 直接落点；</li>
 *     <li>名字像血量的 {@code float/double} 字段 ⇒ 直接改数值。</li>
 *     </ul>
 *   </li>
 *   <li>写后读回不一致 ⇒ 记 `[修937 capability] 写入被回滚`，交给上层升级链。</li>
 * </ol>
 */
public final class CapabilityAdapter implements LedgerAdapter {

    private static final java.util.concurrent.atomic.AtomicLong HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    @Override
    public String name() {
        return "capability";
    }

    @Override
    public int priority() {
        // 【修946】CapabilityProvider 是 Forge 实体的通用接口；必须晚于 id-form/id-table，
        //   防止它把 GreenSilverfish 的 HEALTH_LOCK 伪装成"写入成功"。
        return 35;
    }

    @Override
    public boolean applies(Entity target) {
        try {
            return LedgerRegistry.mayTouch(target) && provider(target) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean writeHealth(Entity target, float value, Player actor) {
        return act(target, Math.max(0.0F, value), false);
    }

    @Override
    public boolean kill(Entity target, Player actor) {
        boolean ok = act(target, 0.0F, true);
        if (ok) {
            try {
                target.setRemoved(Entity.RemovalReason.DISCARDED);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        return ok;
    }

    /** 找 provider：目标本身带 attach 数据（Forge）或声明 getCapability。 */
    private static Object provider(Entity target) {
        try {
            if (target == null) {
                return null;
            }
            for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                if (c.getName().startsWith("net.minecraft.") || c.getName().startsWith("com.terminalbane.")) {
                    continue;
                }
                for (Method m : c.getDeclaredMethods()) {
                    if ("getCapability".equals(m.getName())) {
                        return target;
                    }
                }
            }
            // Forge 的 ICapabilityProvider 接口（用类名判定，避免编译期依赖 Forge 版本差异）
            for (Class<?> i : target.getClass().getInterfaces()) {
                if ("net.minecraftforge.common.capabilities.ICapabilityProvider".equals(i.getName())) {
                    return target;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return null;
    }

    private static boolean act(Entity target, float value, boolean kill) {
        try {
            Object prov = provider(target);
            if (prov == null) {
                return false;
            }
            boolean any = false;
            // ① provider 自身 + 一层字段
            any |= sweepObject(prov, value, kill, 0, target);
            if (any) {
                HITS.incrementAndGet();
                last = target.getClass().getSimpleName() + "→" + value;
                com.terminalbane.core.GuardEvents.reportThrottled("capW:" + target.getUUID(),
                        "[修937 capability] 已写附加数据｜" + last);
            }
            return any;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("CapabilityAdapter.act", t);
            return false;
        }
    }

    /** 读取常见血量 getter，用于判断 setter 是否真的生效。 */
    private static Float readHealth(Object o) {
        for (String n : new String[]{"getHealth", "health", "currentHealth", "value"}) {
            try {
                java.lang.reflect.Method m = o.getClass().getMethod(n);
                Object v = m.invoke(o);
                if (v instanceof Number num) {
                    return Float.valueOf(num.floatValue());
                }
            } catch (Throwable ignored) {
                /* 换下一个 */
            }
        }
        return null;
    }

    /** 对一个对象做：写血量字段 / 调 setHealth·damage；depth=0 时再下探一层字段。 */
    private static boolean sweepObject(Object o, float value, boolean kill, int depth, Entity target) {
        if (o == null) {
            return false;
        }
        boolean any = false;
        // 落点：setHealth / damage / hurt
        if (kill || value >= 0.0F) {
            try {
                Float before = readHealth(o);
                o.getClass().getMethod("setHealth", float.class).invoke(o, Float.valueOf(value));
                Float after = readHealth(o);
                // 【修946】setter 调用本身不代表成功；HEALTH_LOCK 会无声 return。
                //   只有读回接近目标值，或确实发生可观测变化，才把适配器判为命中。
                if (after != null && (Math.abs(after.floatValue() - value) < 0.51F
                        || (before != null && Math.abs(after.floatValue() - before.floatValue()) > 0.01F))) {
                    any = true;
                }
            } catch (Throwable ignored) {
                /* 没有这个方法/写入被锁 */
            }
        }
        if (kill) {
            for (String n : new String[]{"damage", "hurt"}) {
                try {
                    o.getClass().getMethod(n, float.class,
                                    net.minecraft.world.damagesource.DamageSource.class)
                            .invoke(o, Float.valueOf(Float.MAX_VALUE),
                                    target.level().damageSources().genericKill());
                    any = true;
                    break;
                } catch (Throwable ignored) {
                    /* 换下一个 */
                }
            }
        }
        // 字段
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String cn = c.getName();
            if (cn.startsWith("java.") || cn.startsWith("net.minecraft.")
                    || cn.startsWith("com.terminalbane.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                try {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> t = f.getType();
                    boolean numeric = t == float.class || t == Float.class
                            || t == double.class || t == Double.class;
                    String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                    boolean hpName = FieldMirrorAdapter.isHealthField(n);
                    if (numeric && hpName) {
                        f.setAccessible(true);
                        if (t == double.class || t == Double.class) {
                            f.setDouble(o, value);
                        } else {
                            f.setFloat(o, value);
                        }
                        any = true;
                        continue;
                    }
                    if (depth >= 1 || numeric || t.isPrimitive()) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object inner = f.get(o);
                    if (inner != null && !(inner instanceof CharSequence) && !(inner instanceof Number)
                            && !(inner instanceof java.util.Collection)
                            && !(inner instanceof java.util.Map)) {
                        any |= sweepObject(inner, value, kill, depth + 1, target);
                    }
                } catch (Throwable ignored) {
                    /* 单个字段失败继续 */
                }
            }
        }
        return any;
    }

    public static String line() {
        return "capability=" + HITS.get() + "（末次 " + last + "）";
    }
}
