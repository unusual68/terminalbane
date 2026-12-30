package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225 · 隐藏类自救核心】被隐藏核心用来"抓运行期字节"的普通捕获 CFT。
 *
 * <p><b>为什么是普通类</b>：本机 JDK17 实测隐藏类实例注册为 {@code ClassFileTransformer} 后
 * 收不到回调（见 {@link RetransformBridge} / {@link HiddenTransformer}）⇒ 捕获器必须是普通类。
 *
 * <p><b>顺序</b>：TBAgent 在注册主外壳**之前**注册本类（premain）。JVMTI 的 CFT 按注册顺序回调：
 * 只有排在主外壳/重转换桥/血闸之前，才能看到"被 redefine 进去的原始字节"，
 * 不被主外壳的自我基线还原/自保护返回的基线盖掉（否则隐藏核心永远只能看到基线，无法发现篡改）。
 *
 * <p><b>纪律</b>：{@code transform} 只在 {@link ThreadLocal} 里做等值比较与引用赋值，
 * 不做 IO、不触发类加载、不打印日志、永远返回 null（不改字节）。非捕获窗口的类加载只多一次
 * ThreadLocal.get()，零副作用。
 */
public final class HiddenSelfCapture implements ClassFileTransformer {

    /** 当前线程（隐藏核心自己调 retransformClasses 的线程）期待的类内部名（斜杠）。 */
    private static final ThreadLocal<String> EXPECTED = new ThreadLocal<String>();
    /** 抓到的原始 classfileBuffer（仅引用，不做拷贝）。 */
    private static final ThreadLocal<byte[]> CAPTURED = new ThreadLocal<byte[]>();

    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();

    public HiddenSelfCapture() {
    }

    /** 隐藏核心：开始期待捕获某个类（斜杠内部名）。 */
    public static void setExpected(String slashName) {
        try {
            EXPECTED.set(slashName);
            CAPTURED.remove();
        } catch (Throwable ignored) {
            // 允许：ThreadLocal 异常时 capture 返回 null，调用方只会计"捕获失败"，不影响主流程
        }
    }

    /**
     * 取走本次捕获结果并清空期待（幂等）。捕获失败返回 null。
     * <p>retransformClasses 是同步的（回调在调用线程内完成），通常 retransform 返回后直接 take 即可。
     */
    public static byte[] take() {
        try {
            byte[] b = CAPTURED.get();
            CAPTURED.remove();
            EXPECTED.remove();
            return b;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 等待捕获结果（为"公开 setExpected/await/take"接口保留；同一线程同步回调通常无需等待）。 */
    public static byte[] await(long timeoutMs) {
        long end = System.nanoTime() + (timeoutMs > 0 ? timeoutMs : 0L) * 1000000L;
        try {
            for (;;) {
                byte[] b = CAPTURED.get();
                if (b != null || System.nanoTime() >= end) {
                    return take();
                }
                try {
                    Thread.sleep(1L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return take();
                }
            }
        } catch (Throwable ignored) {
            return take();
        }
    }

    /** 清空本线程的期待/结果（异常兜底；不影响别的线程）。 */
    public static void clear() {
        try {
            EXPECTED.remove();
            CAPTURED.remove();
        } catch (Throwable ignored) {
            // 允许
        }
    }

    /** 命中次数（仅捕获窗口内的命中）。 */
    public static long hits() {
        return HITS.get();
    }

    /** 期待命中但拿到 null 的次数。 */
    public static long misses() {
        return MISSES.get();
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        try {
            String want = EXPECTED.get();
            if (want == null || className == null || classBeingRedefined == null) {
                return null;
            }
            if (!want.equals(className)) {
                return null;
            }
            if (classfileBuffer == null) {
                MISSES.incrementAndGet();
                return null;
            }
            // 必须 clone：JVMTI 把同一个 byte[] 依次交给链上的 CFT，后面的 transformer 可能原地改写它；
            // 只存引用会在 retransform 结束后读到"被后续 transformer 改过"的字节，把观测基线带偏。
            // 只在捕获窗口（每轮 ≤18 次）拷贝，热路径不拷贝。
            CAPTURED.set(classfileBuffer.clone());
            HITS.incrementAndGet();
        } catch (Throwable ignored) {
            // 铁律：捕获器绝不向调用方抛异常
        }
        return null;
    }
}
