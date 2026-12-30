package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1010 · D5】误杀率 A/B 台：把"关掉一个闸看会不会回归"从口头变成一条命令。
 *
 * <p>用法：`/tbk ab <键名> off` 开窗 → 玩一会儿 → `/tbk ab status` 看**六个硬指标**的增量 →
 * `/tbk ab <键名> on` 收窗。窗口与增量写进 `ActionLedger`，供下一局对照。
 *
 * <p>只翻 `BaneConfig` 里的 **public static boolean**（反射写）；翻不动就直说，不猜。
 * 指标只读，不参与决策。
 */
public final class AbHarness {

    private static volatile String key;
    private static volatile boolean off;
    private static volatile long sinceMs;
    private static volatile long[] base;
    private static final AtomicLong WINDOWS = new AtomicLong();

    private AbHarness() {
    }

    /** 翻转一个布尔键；返回人话结果。 */
    public static synchronized String toggle(String name, boolean on) {
        try {
            java.lang.reflect.Field f = BaneConfig.class.getField(name);
            if (f.getType() != boolean.class && f.getType() != Boolean.class) {
                return "不是布尔键：" + name;
            }
            f.setBoolean(null, on);
            if (!on) {
                key = name;
                off = true;
                sinceMs = TrustedClock.monoMillis();
                base = snap();
                WINDOWS.incrementAndGet();
                ActionLedger.record("ab", "开窗 " + name + "=off｜基线=" + fmt(base));
                return "已关 " + name + "（开窗；用 /tbk ab status 看增量）";
            }
            String result;
            if (key != null && key.equals(name) && base != null) {
                long[] now = snap();
                result = "收窗 " + name + "：Δ" + delta(base, now);
                ActionLedger.record("ab", "收窗 " + name + "｜Δ" + delta(base, now));
                key = null;
                off = false;
                base = null;
            } else {
                result = "已开 " + name + "（没有对应窗口）";
            }
            return result;
        } catch (NoSuchFieldException e) {
            return "没有这个键：" + name;
        } catch (Throwable t) {
            SilentWatch.note("AbHarness.toggle", t);
            return "翻转失败：" + t;
        }
    }

    /** 当前窗口状态 + 与基线的增量。 */
    public static String status() {
        try {
            if (key == null || base == null) {
                return "A/B：没有开着的窗口（累计 " + WINDOWS.get() + " 次）";
            }
            long[] now = snap();
            long sec = (TrustedClock.monoMillis() - sinceMs) / 1000L;
            return "A/B：" + key + "=off 已 " + sec + "s｜Δ" + delta(base, now);
        } catch (Throwable t) {
            return "A/B：读取失败 " + t;
        }
    }

    /** 六个硬指标：追杀名单、移除包、死亡物品闸、写准入拦/放、双端对账。 */
    private static long[] snap() {
        try {
            return new long[]{BaneCore.pursuitSize(), RemovalPacket.SENT.get(), DeathItemGuard.BLOCKED.get(),
                    AccessAcl.OURS_BLOCKED.get() + AccessAcl.MC_BLOCKED.get(), AccessAcl.PASSED.get(),
                    GuardPulse.DUAL_FIX.get()};
        } catch (Throwable t) {
            return new long[]{-1, -1, -1, -1, -1, -1};
        }
    }

    private static String delta(long[] a, long[] b) {
        StringBuilder sb = new StringBuilder();
        String[] names = {"追杀", "移除包", "死亡物闸", "写拦", "写放", "双端修"};
        for (int i = 0; i < names.length && i < a.length && i < b.length; i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(names[i]).append(b[i] - a[i] >= 0 ? "+" : "").append(b[i] - a[i]);
        }
        return sb.toString();
    }

    private static String fmt(long[] a) {
        return delta(new long[a.length], a);
    }

    public static String line() {
        return "A/B窗口=" + WINDOWS.get();
    }
}
