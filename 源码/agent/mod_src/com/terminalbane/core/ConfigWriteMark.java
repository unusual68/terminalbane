package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1090】**配置自写标记**（写纪元轻量版）。
 *
 * <h2>要解决什么</h2>
 * {@link FieldIsolation} / {@link StaticFieldSentinel} 过去无法区分
 * 「用户经控制台/菜单改了开关」和「对手反射改回来了」。因为分不清，默认只能"只告警不回写"，
 * 于是对手把 {@code executionQueue} 拨成 false 时我们只会在日志里记一条，功能已经静默失效。
 *
 * <p>本类给每一次**我方主动写配置**打一个时间戳 + 记下写入后的值：
 * <ul>
 *   <li>控制台/桥/UI 改开关后调 {@link #note(String)}；</li>
 *   <li>回溯类在比对前查 {@link #recent(String)}（默认 5 秒宽限）——
 *       命中就重拍基线，不当成外部改写；</li>
 *   <li>{@link #recentValue(String)} 给出"我们刚写进去的值"，供回写时作为目标值。</li>
 * </ul>
 *
 * <p>这不是完整的写纪元（那需要把所有写入点收敛到一个 funnel，工程量大得多），
 * 但足以消掉「用户一改就被回溯打回去」的误伤，让回写可以安全地默认打开。
 */
public final class ConfigWriteMark {

    /** 宽限窗口：用户操作后 5 秒内的字段变化视为我方写入。 */
    private static final long GRACE_MS = 5000L;

    private static final Map<String, Long> AT = new ConcurrentHashMap<String, Long>();
    private static final Map<String, Object> VAL = new ConcurrentHashMap<String, Object>();
    private static final AtomicLong NOTES = new AtomicLong();

    private ConfigWriteMark() {
    }

    /** 标记「这个键刚被我们自己写过」，值从 BaneConfig 现场读。 */
    public static void note(String key) {
        note(key, read(key));
    }

    /** 标记「这个键刚被我们自己写成 value」。 */
    public static void note(String key, Object value) {
        if (key == null) {
            return;
        }
        try {
            AT.put(key, Long.valueOf(TrustedClock.monoMillis()));
            if (value != null) {
                VAL.put(key, value);
            }
            NOTES.incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许：标记失败只影响误伤判定，不影响主链 */
        }
    }

    /** 宽限窗口内被我们写过？ */
    public static boolean recent(String key) {
        try {
            Long t = AT.get(key);
            return t != null && TrustedClock.monoMillis() - t.longValue() < GRACE_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 宽限窗口内我们写进去的值（没有就 null）。 */
    public static Object recentValue(String key) {
        return recent(key) ? VAL.get(key) : null;
    }

    /** 读取 BaneConfig 当前值（boolean/int/String 三类）。 */
    private static Object read(String key) {
        try {
            Field f = BaneConfig.class.getField(key);
            Class<?> t = f.getType();
            if (t == boolean.class) {
                return Boolean.valueOf(f.getBoolean(null));
            }
            if (t == int.class) {
                return Integer.valueOf(f.getInt(null));
            }
            if (t == long.class) {
                return Long.valueOf(f.getLong(null));
            }
            if (t == String.class) {
                return f.get(null);
            }
        } catch (Throwable ignored) {
            /* 允许：字段不存在就只记时间戳 */
        }
        return null;
    }

    public static String line() {
        return "配置自写=" + NOTES.get() + "/宽限" + (GRACE_MS / 1000L) + "s";
    }
}
