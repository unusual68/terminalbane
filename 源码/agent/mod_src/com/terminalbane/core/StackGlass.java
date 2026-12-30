package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1004】**洗栈识别**（对面 2.6 的 `栈回溯拦截器` 反制）。
 *
 * <p>第三方净化器会把第三方类与隐藏类（`.../0x...`）的帧**替换成"上一个干净帧"**，
 * 兜底帧是伪造的 `net.minecraft.server.MinecraftServer.run`。我们能看到的只剩：
 * <ul>
 *   <li><b>连续重帧</b>：同一 class#method#file 在相邻位置出现两次（替换留下的指纹）；</li>
 *   <li><b>隐藏类帧</b>：类名带 `/0x` 或 `<Unknown>`（defineHiddenClass 的产物）。</li>
 * </ul>
 *
 * <p>用途很窄：**只用来标记"这份栈不可信"**，绝不用来做"是谁"的判据
 * （判据看目标对象，见 {@link AccessAcl}）。{@code /tb} 状态与日志会带 `洗栈=N`。
 */
public final class StackGlass {

    /** 判定为"被净化过"的次数。 */
    public static final AtomicLong SANITIZED = new AtomicLong();
    /** 见过隐藏类帧的次数。 */
    public static final AtomicLong HIDDEN_FRAMES = new AtomicLong();

    private StackGlass() {
    }

    /** true = 这份栈有被净化/隐藏的指纹（只代表"不可信"，不代表"有罪"）。 */
    public static boolean looksSanitized(StackTraceElement[] st) {
        try {
            if (st == null || st.length < 2) {
                return false;
            }
            for (int i = 1; i < st.length; i++) {
                StackTraceElement a = st[i - 1];
                StackTraceElement b = st[i];
                if (a == null || b == null) {
                    continue;
                }
                if (a.getClassName().equals(b.getClassName())
                        && a.getMethodName().equals(b.getMethodName())
                        && a.getLineNumber() == b.getLineNumber()) {
                    SANITIZED.incrementAndGet();
                    return true;
                }
                String cn = b.getClassName();
                if (cn != null && (cn.contains("/0x") || cn.startsWith("<Unknown>"))) {
                    SANITIZED.incrementAndGet();
                    HIDDEN_FRAMES.incrementAndGet();
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("StackGlass.looksSanitized", t);
            return false;
        }
    }

    /** 归因尾巴：可疑就加一句，让日志一眼看出"这份栈被洗过"。 */
    public static String suffix(StackTraceElement[] st) {
        try {
            return looksSanitized(st) ? "（栈可疑：疑似被净化）" : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String line() {
        return "洗栈=" + SANITIZED.get() + "/隐藏帧" + HIDDEN_FRAMES.get();
    }
}
