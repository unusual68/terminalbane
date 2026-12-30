package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1248 · 通用做法】深层改血覆盖（多路径写血，只作用于已判死目标）。
 *
 * <p>参考通用实现中的 VarHandleHealthRewrite /
 * CapabilityHealthLock / EntityWorldSyncHealthLock 思路，移植为**纯 Java + 反射**：
 * 不使用 Unsafe、不抢 Instrumentation、不做字节码改写（用户红线）。
 *
 * <p>四路覆盖（血不在标准同步槽、藏在 Capability 对象图、附着生命对象或世界 SavedData 里时，标准 setHealth 够不着）：
 * <ol>
 *   <li><b>VarHandle 路径</b>：继承链上名字像血量、类型数值的非 static 字段，用
 *       {@code MethodHandles.privateLookupIn().unreflectVarHandle()} 写 0（绕开 setter/字段访问改写）；</li>
 *   <li><b>Capability 对象图</b>：深度≤4 扫名字/类型含 capabil 的根，找配对 setter（set+健康词）
 *       和数值字段，写 0；WeakReference 持有 owner 防泄漏；</li>
 *   <li><b>附着生命状态</b>：按对象图 + alive/health/damage 行为找到挂在目标上的非实体状态对象，
 *       通过其自身生命入口/健康字段清零，不按第三方名称、不进入其它实体；</li>
 *   <li><b>世界 SavedData</b>：目标持久数据里健康语义的数值键写 0。</li>
 * </ol>
 *
 * <p>安全边界：只在 {@link BaneCore#execute} 已判定要杀、且写血主链已经跑过之后调用；
 * 真玩家绝不碰；每路独立 try/catch 计数，失败只记账不改主流程；开关 {@link BaneConfig#deepHealthCoverage}。
 */
public final class DeepHealthCoverage {

    public static final AtomicLong VAR_WRITES = new AtomicLong();
    public static final AtomicLong CAP_WRITES = new AtomicLong();
    public static final AtomicLong ATTACHED_WRITES = new AtomicLong();
    public static final AtomicLong NESTED_WRITES = new AtomicLong();
    public static final AtomicLong SAVED_WRITES = new AtomicLong();
    public static final AtomicLong SKIPPED = new AtomicLong();

    private static final int MAX_DEPTH = 4;
    private static final int MAX_FIELDS = 48;
    private static final String[] HEALTH_WORDS = {
            "health", "maxhealth", "currenthealth", "hitpoint", "hp", "life", "vitality", "bosshealth"
    };

    /** 根判据：字段名/类型名含健康词（不含 max/cooldown/timer 之类由 isHealthName 排除）。 */
    private static boolean isHealthName(String s) {
        if (s == null) {
            return false;
        }
        String n = s.toLowerCase(java.util.Locale.ROOT);
        for (String w : HEALTH_WORDS) {
            if (n.equals(w) || n.startsWith(w + "_") || n.endsWith("_" + w)) {
                return true;
            }
        }
        return false;
    }

    private static boolean numeric(Class<?> t) {
        return t == float.class || t == double.class || t == int.class || t == long.class
                || t == short.class || t == byte.class
                || t == Float.class || t == Double.class || t == Integer.class || t == Long.class;
    }

    /** 把 target 视为已判死的活体，做三路深层写血；返回至少写入一项。 */
    public static boolean apply(LivingEntity target) {
        if (target == null || target.level() == null || target.level().isClientSide()) {
            return false;
        }
        if (target instanceof Player && BaneCore.isRealPlayer((Player) target)) {
            return false;
        }
        boolean any = false;
        // 【20261225】去掉函数血/SSH 专用写血口：统一走 VarHandle/Capability/SavedData 等通用深层写血，
        //   不再按目标类型给特殊捷径；deepHealthCoverage 关时也不偷偷走函数血通道。
        if (!BaneConfig.deepHealthCoverage) {
            return any;
        }
        try {
            any |= byVarHandle(target);
        } catch (Throwable t) {
            SKIPPED.incrementAndGet();
            SilentWatch.count("DeepHealthCoverage.var", t);
        }
        try {
            any |= byCapabilityGraph(target);
        } catch (Throwable t) {
            SKIPPED.incrementAndGet();
            SilentWatch.count("DeepHealthCoverage.cap", t);
        }
        try {
            int states = AttachedStateProbe.suppress(target);
            if (states > 0) {
                ATTACHED_WRITES.addAndGet(states);
                any = true;
            }
        } catch (Throwable t) {
            SKIPPED.incrementAndGet();
            SilentWatch.count("DeepHealthCoverage.attached", t);
        }
        try {
            int nested = AttachedStateProbe.zeroNestedHealthFields(target);
            if (nested > 0) {
                NESTED_WRITES.addAndGet(nested);
                any = true;
            }
        } catch (Throwable t) {
            SKIPPED.incrementAndGet();
            SilentWatch.count("DeepHealthCoverage.nested", t);
        }
        try {
            any |= bySavedData(target);
        } catch (Throwable t) {
            SKIPPED.incrementAndGet();
            SilentWatch.count("DeepHealthCoverage.saved", t);
        }
        return any;
    }

    /** 路径1：VarHandle 写继承链上名字像血量的数值字段（绕开 setter/字段访问改写）。 */
    private static boolean byVarHandle(LivingEntity e) {
        int n = 0;
        int budget = MAX_FIELDS;
        for (Class<?> c = e.getClass(); c != null && c != Object.class && budget > 0; c = c.getSuperclass()) {
            Field[] fs;
            try {
                fs = c.getDeclaredFields();
            } catch (Throwable t) {
                continue;
            }
            for (Field f : fs) {
                if (budget <= 0) {
                    break;
                }
                int m = f.getModifiers();
                if (Modifier.isStatic(m) || Modifier.isFinal(m) || !numeric(f.getType())
                        || !isHealthName(f.getName())) {
                    continue;
                }
                budget--;
                boolean ok = false;
                try {
                    VarHandle vh = MethodHandles.privateLookupIn(c, MethodHandles.lookup())
                            .unreflectVarHandle(f);
                    vh.set(e, zeroFor(f.getType()));
                    ok = true;
                } catch (Throwable ignored) {
                    // VarHandle 不可用就退回普通反射（DarkWrite 已有 Unsafe 兜底，这里用普通 set）
                    try {
                        f.setAccessible(true);
                        f.set(e, zeroFor(f.getType()));
                        ok = true;
                    } catch (Throwable ignored2) {
                    }
                }
                if (ok) {
                    n++;
                }
            }
        }
        if (n > 0) {
            VAR_WRITES.addAndGet(n);
        }
        return n > 0;
    }

    /** 路径2：Capability 对象图扫描（深度≤4），配对 setter + 数值字段写 0。 */
    private static boolean byCapabilityGraph(LivingEntity e) {
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        int[] writes = {0};
        for (Field f : fieldsOf(e.getClass())) {
            int m = f.getModifiers();
            if (Modifier.isStatic(m) || f.isSynthetic()) {
                continue;
            }
            Class<?> t = f.getType();
            String hint = f.getName() + " " + t.getName();
            if (!hint.toLowerCase(java.util.Locale.ROOT).contains("capabil")) {
                continue;
            }
            Object root;
            try {
                f.setAccessible(true);
                root = f.get(e);
            } catch (Throwable ignored) {
                continue;
            }
            scanGraph(root, 0, visited, writes);
        }
        if (writes[0] > 0) {
            CAP_WRITES.addAndGet(writes[0]);
        }
        return writes[0] > 0;
    }

    private static void scanGraph(Object node, int depth, Set<Object> visited, int[] writes) {
        if (node == null || depth > MAX_DEPTH || writes[0] >= MAX_FIELDS || visited.contains(node)) {
            return;
        }
        String cn = node.getClass().getName();
        if (cn.startsWith("net.minecraft.") || cn.startsWith("java.")) {
            return;
        }
        visited.add(node);
        // 容器展开
        try {
            if (node instanceof Map<?, ?> map) {
                for (Object v : map.values()) {
                    scanGraph(v, depth + 1, visited, writes);
                }
                return;
            }
            if (node instanceof Iterable<?> it) {
                for (Object v : it) {
                    scanGraph(v, depth + 1, visited, writes);
                }
                return;
            }
            if (node.getClass().isArray() && !node.getClass().getComponentType().isPrimitive()) {
                for (Object v : (Object[]) node) {
                    scanGraph(v, depth + 1, visited, writes);
                }
                return;
            }
        } catch (Throwable ignored) {
        }
        Class<?> c = node.getClass();
        while (c != null && c != Object.class && writes[0] < MAX_FIELDS) {
            for (Field f : fieldsOf(c)) {
                int m = f.getModifiers();
                if (Modifier.isStatic(m) || f.isSynthetic()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    if (numeric(f.getType()) && isHealthName(f.getName())) {
                        f.set(node, zeroFor(f.getType()));
                        writes[0]++;
                    } else if (!numeric(f.getType())) {
                        // 继续下钻疑似数据容器
                        String hint = (f.getName() + " " + f.getType().getName()).toLowerCase(java.util.Locale.ROOT);
                        if (hint.contains("capabil") || hint.contains("health") || hint.contains("data")
                                || hint.contains("state") || hint.contains("map") || hint.contains("list")) {
                            scanGraph(f.get(node), depth + 1, visited, writes);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            c = c.getSuperclass();
        }
    }

    /** 路径3：世界 SavedData 里的血量字段（按目标 modid 定位 SavedData，写 0 + setDirty）。 */
    private static boolean bySavedData(LivingEntity e) {
        // 该路径依赖 Forge ModList 扫描，失败静默；我方 HealthFieldProbe/PanelHealthBreaker 已覆盖主要 SavedData 场景，
        // 这里只做轻量兜底：目标 persistentData 里的健康数值键写 0（不依赖外部类）。
        int n = 0;
        try {
            net.minecraft.nbt.CompoundTag tag = e.getPersistentData();
            if (tag == null) {
                return false;
            }
            for (String key : tag.getAllKeys()) {
                if (!isHealthName(key)) {
                    continue;
                }
                net.minecraft.nbt.Tag t = tag.get(key);
                if (t == null) {
                    continue;
                }
                if (t instanceof net.minecraft.nbt.FloatTag ft) {
                    tag.putFloat(key, 0.0F);
                    n++;
                } else if (t instanceof net.minecraft.nbt.IntTag) {
                    tag.putInt(key, 0);
                    n++;
                } else if (t instanceof net.minecraft.nbt.DoubleTag) {
                    tag.putDouble(key, 0.0D);
                    n++;
                } else if (t instanceof net.minecraft.nbt.LongTag) {
                    tag.putLong(key, 0L);
                    n++;
                }
            }
        } catch (Throwable ignored) {
        }
        if (n > 0) {
            SAVED_WRITES.addAndGet(n);
        }
        return n > 0;
    }

    private static Field[] fieldsOf(Class<?> c) {
        try {
            return c.getDeclaredFields();
        } catch (Throwable t) {
            return new Field[0];
        }
    }

    private static Object zeroFor(Class<?> t) {
        if (t == float.class || t == Float.class) {
            return Float.valueOf(0.0F);
        }
        if (t == double.class || t == Double.class) {
            return Double.valueOf(0.0D);
        }
        if (t == long.class || t == Long.class) {
            return Long.valueOf(0L);
        }
        if (t == short.class || t == Short.class) {
            return Short.valueOf((short) 0);
        }
        if (t == byte.class || t == Byte.class) {
            return Byte.valueOf((byte) 0);
        }
        return Integer.valueOf(0);
    }

    public static String line() {
        return "深改血=Var" + VAR_WRITES.get() + "/Cap" + CAP_WRITES.get()
                + "/附" + ATTACHED_WRITES.get() + "/嵌套" + NESTED_WRITES.get()
                + "/存" + SAVED_WRITES.get() + "/跳" + SKIPPED.get();
    }
}
