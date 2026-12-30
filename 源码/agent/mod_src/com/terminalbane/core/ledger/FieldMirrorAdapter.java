package com.terminalbane.core.ledger;

import java.lang.reflect.Field;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修914】**字段镜像适配器**：写"实体自己身上的血量字段"。
 *
 * <p>有些目标有独立的"当前血量"字段（血条读它），只写 `LivingEntity.setHealth` 不写该字段，
 * 下一 tick 会被刷回去。
 *
 * <p>做法（通用结构判据，不点名模组/字段）：沿继承链找**实例**`float/Number` 字段，名字命中
 * 常见血量语义 {@code (?i).*(hp|health|life|blood).*} 就一起写；
 * 写后若 1 tick 内被刷回，自动升级 `ForcedZero`（持续压，默认 60 秒）。
 */
public final class FieldMirrorAdapter implements LedgerAdapter {

    /**
     * 【修923】血量字段名判据（**排除上限/历史值**）。
     *
     * <p>血案：旧判据 `.*(hp|health|...).*` 会把 `maxHealth`、`lastHealth`、`healthLimit`
     * 一并命中；"改血"模式写 1 点时会把 `maxHealth` 写成 1（甚至 0）⇒ 目标当场异常/暴毙。
     * 现在：先排除 `max/limit/base/last/prev/old/start/orig`，再要求命中 hp/health/life/blood。
     */
    private static final java.util.regex.Pattern HP_DENY =
            java.util.regex.Pattern.compile("(?i).*(max|limit|base|last|prev|previous|old|start|orig|init|cap).*");
    private static final java.util.regex.Pattern HP_NAME =
            java.util.regex.Pattern.compile("(?i).*(hp|health|life|blood).*");

    /** 这个名字能不能当"当前血量字段"写。 */
    public static boolean isHealthField(String name) {
        if (name == null) {
            return false;
        }
        return HP_NAME.matcher(name).matches() && !HP_DENY.matcher(name).matches();
    }
    private static final java.util.Map<UUID, float[]> LAST_WRITE =
            new java.util.concurrent.ConcurrentHashMap<UUID, float[]>();
    private static final java.util.concurrent.atomic.AtomicLong MIRRORED =
            new java.util.concurrent.atomic.AtomicLong();

    @Override
    public String name() {
        return "field-mirror";
    }

    @Override
    public int priority() {
        return 40;   // 最后兜底
    }

    /** 每类只算一次（普通原版怪没有血量字段 ⇒ 不抢主链）。 */
    private static final java.util.Map<Class<?>, Boolean> HAS_FIELD =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, Boolean>();

    @Override
    public boolean applies(Entity target) {
        try {
            if (!LedgerRegistry.mayTouch(target)) {
                return false;
            }
            Class<?> c = target.getClass();
            Boolean v = HAS_FIELD.get(c);
            if (v == null) {
                v = Boolean.valueOf(hasHpField(c));
                HAS_FIELD.put(c, v);
            }
            return v.booleanValue();
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean writeHealth(Entity target, float value, Player actor) {
        boolean ok = writeOwnFields(target, Math.max(0.0F, value), 60_000L);
        if (ok) {
            MIRRORED.incrementAndGet();
        }
        return ok;
    }

    @Override
    public boolean kill(Entity target, Player actor) {
        boolean ok = writeOwnFields(target, 0.0F, 3_000L);
        try {
            target.setRemoved(Entity.RemovalReason.DISCARDED);
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return ok;
    }

    /**
     * 写实体自身的血量：原版 `LivingEntity.setHealth` + 所有命中命名的 `float` 字段。
     *
     * @param pinMs >0 时若读回被刷回，自动 `ForcedZero.pin(target, value, pinMs)`
     */
    public static boolean writeOwnFields(Entity target, float value, long pinMs) {
        boolean ok = false;
        boolean fieldVerified = false;
        try {
            float before = -1.0F;
            if (target instanceof LivingEntity le) {
                before = le.getHealth();
                try {
                    le.setHealth(value);
                    // 【修959】不把“没抛异常”当成功：立刻读回，跟随才算。
                    ok = Math.abs(le.getHealth() - value) <= 0.5F;
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                if (!Reflect.allowed(c)) {
                    continue;
                }
                for (Field f : c.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> t = f.getType();
                    if (t != float.class && t != Float.class && t != double.class && t != Double.class) {
                        continue;
                    }
                    if (!isHealthField(f.getName())) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        // 【修935】double 字段必须用 setDouble（setFloat 会抛 IllegalArgumentException 被吞掉）
                        if (t == double.class || t == Double.class) {
                            f.setDouble(target, value);
                        } else {
                            f.setFloat(target, value);
                        }
                        // 【修959】字段写后读回；只有读回跟随才算命中。
                        try {
                            double read = (t == double.class || t == Double.class)
                                    ? f.getDouble(target) : f.getFloat(target);
                            if (Math.abs(read - value) <= 0.01D) {
                                fieldVerified = true;
                            }
                        } catch (Throwable ignored) {
                            /* 单个字段读回失败 */
                        }
                    } catch (Throwable ignored) {
                        /* 单个字段失败继续 */
                    }
                }
            }
            // 读回校验：写进去又被刷回 ⇒ 升级持续压
            if (target instanceof LivingEntity le2 && pinMs > 0L) {
                float now = le2.getHealth();
                float prev = LAST_WRITE.containsKey(target.getUUID())
                        ? LAST_WRITE.get(target.getUUID())[0] : before;
                LAST_WRITE.put(target.getUUID(), new float[]{value});
                if (Math.abs(now - value) > 0.5F && Math.abs(now - prev) < 0.5F) {
                    com.terminalbane.core.ForcedZero.pin(target, value, pinMs);
                    com.terminalbane.core.GuardEvents.reportThrottled("ledgerPin:" + target.getUUID(),
                            "[修914 适配] field-mirror 写入被回满（" + value + "→" + now
                                    + "）⇒ 已升级持续压 " + pinMs + "ms");
                }
            }
            // 【修959】字段读回也算成功（有些实体的 getHealth 被架空，但字段真的写进去了）。
            ok = ok || fieldVerified;
            if (!ok && pinMs > 0L) {
                com.terminalbane.core.GuardEvents.reportThrottled("fieldMirrorNotFollow:" + target.getUUID(),
                        "[修959 字段镜像] 写后读回未跟随 ⇒ 不报成功，仅保留持续压/起钉");
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("FieldMirrorAdapter.writeOwnFields", t);
        }
        return ok;
    }

    private static boolean hasHpField(Class<?> c) {
        try {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                if (!Reflect.allowed(k)) {
                    continue;
                }
                for (Field f : k.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if ((f.getType() == float.class || f.getType() == Float.class)
                            && isHealthField(f.getName())) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return false;
    }

    public static String line() {
        return "字段镜像=写" + MIRRORED.get();
    }
}
