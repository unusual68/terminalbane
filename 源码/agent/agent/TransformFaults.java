package com.terminalbane.agent;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【P2-12】转换器故障逐个降级 + 审计。
 *
 * <p>单个类的 transform 抛出异常时：该类**原样放行**（返回 null），其余类照常处理；
 * 同时把 stage / 类名 / 异常类型记入有界审计表，并在 stats 的 {@code transformFault=} 行输出。
 * 这样对手制造"某类必崩"的字节只能躲掉自己那个类，不能把我们整条管线拖死。
 */
public final class TransformFaults {

    private static final long MAX_KEYS = 64;
    private static final int LAST_MAX = 6;
    private static final AtomicLong TOTAL = new AtomicLong();
    private static final AtomicLong DEGRADED = new AtomicLong();
    private static final ConcurrentHashMap<String, Integer> BY_KEY =
            new ConcurrentHashMap<String, Integer>();
    private static final java.util.concurrent.ConcurrentLinkedDeque<String> LAST =
            new java.util.concurrent.ConcurrentLinkedDeque<String>();

    private TransformFaults() {
    }

    /** 记录一次故障并返回"降级放行"（调用方直接 return null）。 */
    public static void record(String stage, String className, Throwable t) {
        try {
            long n = TOTAL.incrementAndGet();
            String cn = className == null ? "?" : className.replace('/', '.');
            String st = stage == null ? "?" : stage;
            String ty = t == null ? "?" : t.getClass().getSimpleName();
            String key = st + ":" + cn + ":" + ty;
            if (BY_KEY.size() < MAX_KEYS || BY_KEY.containsKey(key)) {
                Integer old = BY_KEY.get(key);
                BY_KEY.put(key, Integer.valueOf(old == null ? 1 : old.intValue() + 1));
            }
            if (n <= 20L || (n % 50L) == 0L) {
                try {
                    AgentLog.warn("[P2-12 转换降级] stage=" + st + " 类=" + cn + " 异常=" + ty
                            + "（累计 " + n + " 次，该类原样放行）");
                } catch (Throwable ignored) {
                    /* 允许：日志失败不影响降级 */
                }
            }
            LAST.addFirst(st + "/" + cn + "/" + ty);
            while (LAST.size() > LAST_MAX) {
                LAST.pollLast();
            }
        } catch (Throwable ignored) {
            /* 审计本身绝不抛 */
        }
    }

    /** 标识某类已被降级放行（用于 stats 计数；每次降级调用一次）。 */
    public static void degrade() {
        DEGRADED.incrementAndGet();
    }

    public static long total() {
        return TOTAL.get();
    }

    public static long degraded() {
        return DEGRADED.get();
    }

    public static String line() {
        try {
            long t = TOTAL.get();
            if (t == 0L) {
                return "无故障（降级=0）";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("共").append(t).append("次｜降级=").append(DEGRADED.get()).append("｜");
            int i = 0;
            for (String k : LAST) {
                if (i++ > 0) {
                    sb.append(' ');
                }
                sb.append(k);
            }
            return sb.toString();
        } catch (Throwable th) {
            return "?";
        }
    }
}
