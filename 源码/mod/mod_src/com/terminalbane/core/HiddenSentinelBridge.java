package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225 · 隐藏哨兵】隐藏类的**可见桥**：隐藏 Runnable 的 run() 只调用本类的 {@link #beat(long)}。
 *
 * <p><b>设计约束（为什么桥是可见类、驱动却用反射）</b>：
 * <ul>
 *   <li>隐藏类在内存里由 ASM 生成、随机类名、{@code Lookup.defineHiddenClass} 定义；
 *       它不能按名查找、不走 CFLH/Mixin、标准 JVMTI 不可重转换。本类只是它打印心跳/证明的**出口**，
 *       不承载保护逻辑（逻辑仍在可见的 GuardTicker 等类里）。</li>
 *   <li>本类在 mod 构造期（TerminalBaneMod 构造函数 ⇒ HiddenSentinel.startOnce）就可能被隐藏线程调用
 *       （第一次 beat 在 1 秒后）。此时世界/服务端往往还没建好，<b>绝不能在验证期就加载
 *       GuardTicker / MinecraftServer</b>（会提前触发 Minecraft 类加载）。因此这里不写
 *       {@code import net.minecraft...}/不直接引用 GuardTicker：一律用反射，且<b>只有
 *       {@code ServerLifecycleHooks.getCurrentServer() != null} 之后</b>才去解析 GuardTicker。</li>
 *   <li>驱动条件：服务端存在 + GuardTicker.lastTickMs &gt; 0 + 心跳已停 &gt; 1500ms ⇒
 *       反射调用 GuardTicker.tickFromAgent()（它自己把 tick 调度到服务端线程 execute）。每 ~1s
 *       最多检查/驱动一次（本类内部再节流 1000ms），不跟正常的每 tick 驱动抢跑，
 *       也不会在 tick 正常滚动的世界里反复触发。</li>
 *   <li>所有异常全部吞掉并计数（不抛回隐藏线程——隐藏线程若被异常打死就失去独立驱动能力）。</li>
 * </ul>
 *
 * <p>nonce：{@link HiddenSentinel} 在定义隐藏类成功、起线程之前写入；隐藏类字节里用 LDC 常量
 * 把同一个 nonce 传给 {@code beat(long)}。对不上 ⇒ MISMATCH++ 且不记心跳、不驱动（防冒充/防别的
 * 隐藏类误打）。nonce 为 0 表示尚未武装，一律拒绝。
 */
public final class HiddenSentinelBridge {

    /** 隐藏类 run() 里 LDC 的 nonce 必须等于它；由 HiddenSentinel 在起线程前写入（0=未武装）。 */
    private static volatile long expectedNonce = 0L;

    /** 通过 nonce 校验的心跳次数（证明隐藏线程确实在跑）。 */
    public static final AtomicLong BEATS = new AtomicLong();
    /** 隐藏线程在 GuardTicker 心跳停摆时发起的兜底驱动次数。 */
    public static final AtomicLong DRIVES = new AtomicLong();
    /** nonce 不匹配的调用次数（不是隐藏类打的 / 被冒充）。 */
    public static final AtomicLong MISMATCH = new AtomicLong();
    /** 桥内部异常计数（全部被吞，不抛给隐藏线程）。 */
    public static final AtomicLong ERRORS = new AtomicLong();

    private static volatile long lastBeatMs;
    private static volatile long lastDriveMs;
    private static volatile long lastDriveCheckMs;

    /** 反射解析失败（类不存在/结构不符）后不再每秒重试：旧环境/夹具里静默跳过。 */
    private static volatile boolean serverHooksMissing;
    private static volatile boolean tickerMissing;
    private static volatile long lastTickerProbeMs;
    private static volatile Method getCurrentServer;
    private static volatile Field lastTickField;
    private static volatile Method tickFromAgent;

    private static final String SERVER_HOOKS = "net.minecraftforge.server.ServerLifecycleHooks";
    private static final String GUARD_TICKER = "com.terminalbane.core.GuardTicker";
    /** 驱动检查节流：每 1000ms 至多检查一次（隐藏线程本来就 ~1s 一次 beat）。 */
    private static final long DRIVE_CHECK_MS = 1000L;
    /** GuardTicker 心跳超过这个年龄才算停摆（正常每 tick 刷新，GC 抖动 <1.5s 不误触）。 */
    private static final long STALL_MS = 1500L;

    private HiddenSentinelBridge() {
    }

    /** 由 HiddenSentinel 写入 nonce（0=未武装，拒绝一切 beat）。 */
    public static void setNonce(long nonce) {
        expectedNonce = nonce;
    }

    /** 最近一次通过校验的心跳时刻（TrustedClock 单调毫秒；0=从未）。 */
    public static long lastBeatMs() {
        return lastBeatMs;
    }

    /** 最近一次兜底驱动时刻（TrustedClock 单调毫秒；0=从未）。 */
    public static long lastDriveMs() {
        return lastDriveMs;
    }

    /**
     * 隐藏类 run() 的唯一入口（每轮 sleep 1000ms 后调用一次）。
     * <p>先校验 nonce；通过后记心跳，再按需独立驱动 GuardTicker。任何异常都不外抛。
     */
    public static void beat(long nonce) {
        try {
            long expected = expectedNonce;
            if (expected == 0L || nonce != expected) {
                MISMATCH.incrementAndGet();
                return;
            }
            long now = TrustedClock.monoMillis();
            BEATS.incrementAndGet();
            lastBeatMs = now;
            maybeDrive(now);
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.count("hiddenSentinelBridge#beat", t);
        }
    }

    /**
     * 供 HiddenSentinel.line() 拼接的摘要：纯计数读取，不做反射、不做证明（line 只读计数）。
     * 形如 {@code 心跳12/龄0s/驱动0}；有异常时追加 {@code /错nonceN}、{@code /桥异常N}。
     */
    public static String summary() {
        try {
            long now = TrustedClock.monoMillis();
            long lb = lastBeatMs;
            long age = lb <= 0L ? -1L : Math.max(0L, now - lb);
            long mismatch = MISMATCH.get();
            long errors = ERRORS.get();
            return "心跳" + BEATS.get()
                    + "/龄" + (age < 0L ? "无" : ((age / 1000L) + "s"))
                    + "/驱动" + DRIVES.get()
                    + (mismatch > 0L ? "/错nonce" + mismatch : "")
                    + (errors > 0L ? "/桥异常" + errors : "");
        } catch (Throwable t) {
            return "桥摘要不可用";
        }
    }

    // ------------------------------------------------------------------ 独立驱动 GuardTicker

    /** 每 ~1s 检查一次：服务端在 + GuardTicker 心跳已停 >1.5s ⇒ 兜底驱动一次。全部反射。 */
    private static void maybeDrive(long now) {
        if (now - lastDriveCheckMs < DRIVE_CHECK_MS) {
            return;
        }
        lastDriveCheckMs = now;
        try {
            Object server = currentServer();
            if (server == null) {
                return; // 还没进世界：不碰 GuardTicker（不提前加载 MC/Forge 世界类）
            }
            if (!ensureTicker()) {
                return;
            }
            long last = lastTickField.getLong(null);
            if (last <= 0L || now - last <= STALL_MS) {
                return; // 未进世界 / GuardTicker 正在正常每 tick 刷新：不抢跑
            }
            tickFromAgent.invoke(null);
            lastDriveMs = now;
            DRIVES.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.count("hiddenSentinelBridge#drive", t);
        }
    }

    /** 反射读 Forge 的 ServerLifecycleHooks.getCurrentServer()（不初始化/不加载 MC 类，除非服务端已建）。 */
    private static synchronized Object currentServer() {
        if (serverHooksMissing) {
            return null;
        }
        try {
            Method m = getCurrentServer;
            if (m == null) {
                Class<?> c = Class.forName(SERVER_HOOKS, false, HiddenSentinelBridge.class.getClassLoader());
                m = c.getMethod("getCurrentServer");
                getCurrentServer = m;
            }
            return m.invoke(null);
        } catch (ClassNotFoundException e) {
            serverHooksMissing = true; // 夹具/裁剪环境没有 Forge 钩子：静默跳过
            return null;
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.count("hiddenSentinelBridge#server", t);
            return null;
        }
    }

    /**
     * 解析 GuardTicker 的字段/方法并缓存。**只在服务端已经存在之后调用**（见 maybeDrive）。
     * 结构不符/类缺失 ⇒ 标记 tickerMissing，不再重试。
     */
    private static synchronized boolean ensureTicker() {
        if (tickFromAgent != null && lastTickField != null) {
            return true;
        }
        if (tickerMissing) {
            return false;
        }
        long now = TrustedClock.monoMillis();
        if (lastTickerProbeMs != 0L && now - lastTickerProbeMs < 60_000L) {
            return false; // 非结构错误的失败：60s 内不反复 Class.forName 重试
        }
        lastTickerProbeMs = now;
        try {
            Class<?> c = Class.forName(GUARD_TICKER, true, HiddenSentinelBridge.class.getClassLoader());
            Field f = c.getField("lastTickMs");
            Method m = c.getMethod("tickFromAgent");
            lastTickField = f;
            tickFromAgent = m;
            return true;
        } catch (ClassNotFoundException e) {
            tickerMissing = true; // 夹具/裁剪环境没有 GuardTicker：静默跳过
            return false;
        } catch (NoSuchFieldException e) {
            tickerMissing = true; // mod 结构不符：不每秒重试
            ERRORS.incrementAndGet();
            SilentWatch.count("hiddenSentinelBridge#probeTicker", e);
            return false;
        } catch (NoSuchMethodException e) {
            tickerMissing = true;
            ERRORS.incrementAndGet();
            SilentWatch.count("hiddenSentinelBridge#probeTicker", e);
            return false;
        } catch (Throwable t) {
            // 其它错误（如 GuardTicker 类初始化失败）不永久禁用：60s 节流后重试
            ERRORS.incrementAndGet();
            SilentWatch.count("hiddenSentinelBridge#probeTicker", t);
            return false;
        }
    }
}
