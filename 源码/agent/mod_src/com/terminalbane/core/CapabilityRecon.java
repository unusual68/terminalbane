package com.terminalbane.core;

import com.mojang.logging.LogUtils;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1091】**Capability 侦察**（只读，不写）。
 *
 * <h2>为什么先侦察</h2>
 * Forge 的 {@code AttachCapabilitiesEvent → ICapabilityProvider} 把「护盾值 / 复活次数 /
 * 阶段 / 自定义能量」挂在实体身上，但**不在实体字段里**——字段回溯的反射遍历
 * （{@code getDeclaredFields}）永远看不到它们。{@link com.terminalbane.core.ledger.CapabilityAdapter}
 * 只做到「认定它挂了附加数据」，没有看清里面是什么。
 *
 * <p>而 capability 的结构完全由 mod 决定：直接反射写数值字段，遇到 final/record/
 * 不可变包装就会崩端。所以这一轮只做**侦察**：把「哪个对手类挂了哪些 provider、
 * provider 里有哪些数值字段」写进日志，跑一局拿到真实结构，下一轮再做白名单清零。
 *
 * <h2>识别方式</h2>
 * 沿实体类继承链找 {@code Map} 类型、字段名含 {@code capab} 的字段
 * （Forge 的 {@code CapabilityProvider.capabilities}）；对 map 的每个值尝试
 * {@code LazyOptional.orElse(null)} 解开，记录解出来的实现类与数值字段名。
 * 每种实体类只记一次，上限 {@link #MAX_KINDS} 条。
 */
public final class CapabilityRecon {

    private static final Logger LOG = LogUtils.getLogger();
    private static final int MAX_KINDS = 64;
    private static final int MAX_FIELDS = 10;

    private static final Map<String, String> SEEN = new ConcurrentHashMap<String, String>();
    private static final AtomicLong KINDS = new AtomicLong();
    private static final AtomicLong FIELDS = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();

    private CapabilityRecon() {
    }

    /** 对单个目标做一次侦察（每种类只做一次，开销一次性）。 */
    public static void recon(Entity e) {
        if (!BaneConfig.capabilityRecon || e == null) {
            return;
        }
        String type = e.getClass().getName();
        if (SEEN.containsKey(type)) {
            return;
        }
        try {
            String desc = describe(e);
            if (desc == null) {
                desc = "（无 capability map 字段）";
            }
            if (SEEN.size() >= MAX_KINDS) {
                return;
            }
            String prev = SEEN.putIfAbsent(type, desc);
            if (prev == null) {
                KINDS.incrementAndGet();
                LOG.info("[修1091 Cap侦察] {} → {}", type, desc);
            }
        } catch (Throwable t) {
            FAILED.incrementAndGet();
            SilentWatch.count("CapabilityRecon.recon", t);
        }
    }

    /** 找出 capability map，解开每个 LazyOptional，拼成一行描述。 */
    private static String describe(Entity e) {
        Map<?, ?> map = capabilityMap(e);
        if (map == null || map.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(256);
        int shown = 0;
        for (Object v : new ArrayList<Object>(map.values())) {
            if (shown >= 4) {
                sb.append(" …");
                break;
            }
            Object cap = unwrap(v);
            if (cap == null) {
                continue;
            }
            if (shown > 0) {
                sb.append(" ｜ ");
            }
            sb.append(cap.getClass().getName());
            String fields = numericFields(cap);
            if (!fields.isEmpty()) {
                sb.append('{').append(fields).append('}');
            }
            shown++;
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    /** 沿继承链找 Map 类型、名字含 capab 的字段。 */
    private static Map<?, ?> capabilityMap(Entity e) {
        Class<?> c = e.getClass();
        while (c != null && c != Object.class) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (!Map.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                if (!n.contains("capab")) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(e);
                    if (v instanceof Map<?, ?> m) {
                        return m;
                    }
                } catch (Throwable ignored) {
                    /* 继续找 */
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /** LazyOptional → 实例；不是 LazyOptional 就原样返回。 */
    private static Object unwrap(Object v) {
        if (v == null) {
            return null;
        }
        String cn = v.getClass().getName();
        if (!cn.contains("LazyOptional")) {
            return v;
        }
        try {
            Method m = v.getClass().getMethod("orElse", Object.class);
            Object out = m.invoke(v, new Object[]{null});
            return out == v ? null : out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 收集数值/布尔字段名（不读值，避免触发自定义 getter）。 */
    private static String numericFields(Object cap) {
        StringBuilder sb = new StringBuilder(96);
        int n = 0;
        Class<?> c = cap.getClass();
        while (c != null && c != Object.class && n < MAX_FIELDS) {
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> t = f.getType();
                if (t != int.class && t != long.class && t != float.class
                        && t != double.class && t != boolean.class && t != short.class) {
                    continue;
                }
                if (n >= MAX_FIELDS) {
                    break;
                }
                if (n > 0) {
                    sb.append(',');
                }
                sb.append(f.getName());
                n++;
                FIELDS.incrementAndGet();
            }
            c = c.getSuperclass();
        }
        return sb.toString();
    }

    /** 一行摘要。 */
    public static String summary() {
        return "Cap侦察=" + KINDS.get() + "类/" + FIELDS.get() + "字段";
    }

    /** 侦察到的明细（给桥的 /tb/state 用，可有可无）。 */
    public static String detail() {
        if (SEEN.isEmpty()) {
            return "-";
        }
        List<String> out = new ArrayList<String>();
        for (Map.Entry<String, String> en : SEEN.entrySet()) {
            if (out.size() >= 5) {
                break;
            }
            out.add(en.getKey() + "=" + en.getValue());
        }
        return String.join(" ｜ ", out);
    }
}
