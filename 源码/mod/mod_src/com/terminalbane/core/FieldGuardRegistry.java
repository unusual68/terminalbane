package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1090】**配置字段自动枚举**：替代两份手写守护清单。
 *
 * <h2>为什么</h2>
 * 12-03 实测：{@code BaneConfig} 共 355 个开关（304 boolean + 51 int），
 * {@link StaticFieldSentinel}（39）+ {@link FieldIsolation}（30）合并只命中 52 个，覆盖率 14.6%。
 * 最近四轮新增的 10 个击杀链开关（settlementTakeover / executionQueue / slotPinpoint /
 * itemIdentityMark / swordIdentityFix / distanceSpoof / attributeSuppress / aiDisarm /
 * sealOpponentHeal / sealOpponentRespawn）**一个都没守**——对手拨一下，手段静默失效。
 *
 * <p>本类反射枚举全部 {@code public static boolean}，剔除 UI/渲染/日志/玩家偏好类前缀，
 * 交给哨兵做**检测**（不直接回写，避免把玩家合法设置打回去；回写仍走哨兵的 critical 名单）。
 * 新增开关自动纳入，不再需要记得改两处数组。
 *
 * <p>int 只保留人工名单：阈值类字段（冷却/上限/距离）正常玩法就会变，自动守护只会刷日志。
 */
public final class FieldGuardRegistry {

    /** UI/渲染/日志/玩家偏好前缀：这些字段变化是正常操作，不纳入检测。 */
    private static final String[] SKIP_PREFIX = {
            "ui", "hud", "debug", "log", "show", "render", "color", "palette",
            "autoPage", "screenPurge", "particle", "sound", "font", "anim"
    };

    private static final String[] INTS = {"counterLevel", "damageMode"};

    private static volatile String[] CACHE;
    private static final AtomicLong BUILDS = new AtomicLong();

    private FieldGuardRegistry() {
    }

    /** 全部可自动检测的 boolean 键（稳定顺序）。 */
    public static String[] booleans() {
        String[] c = CACHE;
        if (c != null) {
            return c;
        }
        synchronized (FieldGuardRegistry.class) {
            if (CACHE != null) {
                return CACHE;
            }
            List<String> out = new ArrayList<String>();
            try {
                for (Field f : BaneConfig.class.getDeclaredFields()) {
                    int m = f.getModifiers();
                    if (!Modifier.isPublic(m) || !Modifier.isStatic(m) || Modifier.isFinal(m)) {
                        continue;
                    }
                    if (f.getType() != boolean.class) {
                        continue;
                    }
                    String n = f.getName();
                    if (userTunable(n)) {
                        continue;
                    }
                    out.add(n);
                }
            } catch (Throwable t) {
                SilentWatch.note("FieldGuardRegistry.booleans", t);
            }
            CACHE = out.toArray(new String[0]);
            BUILDS.incrementAndGet();
            return CACHE;
        }
    }

    /** int 只暴露人工名单。 */
    public static String[] ints() {
        return INTS.clone();
    }

    /** 玩家可调 / 纯展示字段：不纳入自动检测。 */
    public static boolean userTunable(String name) {
        if (name == null) {
            return true;
        }
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        for (String p : SKIP_PREFIX) {
            if (lower.startsWith(p)) {
                return true;
            }
        }
        // 明显的阈值/时长类（int 已排除，boolean 里少见；保留兜底）
        return lower.endsWith("ms") || lower.endsWith("sec") || lower.endsWith("ticks");
    }

    public static String line() {
        return "字段枚举=" + booleans().length + "键/构建" + BUILDS.get();
    }
}
