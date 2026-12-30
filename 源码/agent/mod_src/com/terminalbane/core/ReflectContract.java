package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修385 · 红队第十二轮 W37】反射/Unsafe 被拦归因（契约自检）。
 *
 * <p><b>为什么必须做（解剖铁证）</b>：对手模组的 {@code UnsafeTransformer} 把拦截名单直接写在字符串里——
 * {@code Class.forName}／{@code Constructor.newInstance}／{@code Field.get|set}／
 * {@code Lookup.findClass|findConstructor|findSpecial|unreflect|unreflectConstructor}／
 * {@code Method.invoke}／{@code MethodHandle.invokeWithArguments}／{@code Unsafe.*}／
 * {@code ReplaceKlass}／{@code agentmain}。
 * 这正是我方**反射直调（SRG 名）与 Unsafe 直写**的主通道（修374/376 那条铁律的对手面）。
 *
 * <p><b>最阴的地方</b>：这类拦截**不抛异常**（把方法改成恒返默认值/直接 return），
 * 于是我方现象是「调用成功、结果是 null/0/false」⇒ 排障时只会看到“莫名失效”，
 * 归不到“被拦”。所以判据必须是**契约式**：调完立刻校验一个**必然成立的哨兵量**，
 * 不成立即记「疑被第三方拦截」。
 *
 * <p>诚实边界：本类只**归因**，不做反制（反制需要 red team 再推演）；命中数会进 6 行自检。
 */
public final class ReflectContract {

    private static final AtomicLong FAILS = new AtomicLong();
    private static volatile String lastNote = "";

    private ReflectContract() {
    }

    /** 契约①：某次反射读取必须**非 null**（null 是「恒返默认值」拦截的最典型表现）。 */
    public static boolean nonNull(Object got, String what) {
        if (got != null) {
            return true;
        }
        fail(what + " 返 null");
        return false;
    }

    /** 契约②：计数/枚举型反射结果必须 **> 0**（=0 常见于“被改成空实现”）。 */
    public static boolean positive(int got, String what) {
        if (got > 0) {
            return true;
        }
        fail(what + " 返 " + got + "（≤0：疑被改成空实现/默认值）");
        return false;
    }

    /** 契约③：动作型反射必须**看到状态变化**（调用前后取值不同，否则判“调用被吞”）。 */
    public static boolean changed(Object before, Object after, String what) {
        boolean same = (before == null ? after == null : before.equals(after));
        if (!same) {
            return true;
        }
        fail(what + " 调用前后无变化（疑调用被吞/被拦）");
        return false;
    }

    private static void fail(String what) {
        try {
            long n = FAILS.incrementAndGet();
            lastNote = what;
            GuardEvents.reportThrottled("refl385:" + what,
                    "[修385-W37 反射契约] " + what + "（第 " + n + " 次）⇒ 疑第三方拦截（不抛异常型："
                            + "把调用改成恒返默认值）；排障时勿只按“我方 bug”方向查");
        } catch (Throwable t) {
            SilentWatch.note("ReflectContract.fail", t);
        }
    }

    /** 失败计数。 */
    public static long fails() {
        return FAILS.get();
    }

    /** 一行摘要（自检行用）。 */
    public static String summary() {
        try {
            long n = FAILS.get();
            if (n == 0L) {
                return "反射契约=0";
            }
            return "反射契约=失败" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "反射契约=?";
        }
    }
}