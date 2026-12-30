package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/**
 * 【修1284】**重转换桥**：隐藏类外壳收不到 {@code retransformClasses} 的回调。
 *
 * <p>本机 JDK 17 实测（含首载与重转换）：把一个隐藏类实例用
 * {@code Instrumentation.addTransformer(hiddenShell, true)} 注册后，JVM **一次都不会调用**
 * 它的 {@code transform}；而普通类实例能正常收到首载与重转换回调。项目里
 * {@link TransformerHeal#build} 优先用隐藏类外壳，于是：
 * <ul>
 *   <li>首载：游戏内日志仍能看到封印（外壳可用/或代理兜底）；</li>
 *   <li>重转换：{@code retransformClasses} 返回成功，但外壳与 {@code Heartbeat} 都没被回调
 *       ⇒ 日志里每 60s 的「CFLH 通道无响应」「补课空转」「修1277 retransform=0」全部由此而来。</li>
 * </ul>
 *
 * <p>本类是**普通类**桥接器，只在隐藏类外壳生效时额外注册（见 TBAgent 注册处）：
 * <ul>
 *   <li>{@code classBeingRedefined != null}：重转换回调 → 转发给当前 {@link BaneTransformer}；</li>
 *   <li>{@code classBeingRedefined == null}：首载回调 → 同样转发；隐藏外壳若也收到同一回调，
 *       由 {@link BaneTransformer#transform} 入口的“双通道去重”只处理首份。旧实现在 shellCalls&gt;0 时
 *       直接 return ⇒ 主外壳被摘/被移出名录的窗口里首载完全没人管（该类漏封印/漏闸）。</li>
 * </ul>
 *
 * <p>任何异常都吞掉并返回 null（不改字节 = 与没装一致）；不在这里做 IO / 不触发类加载。
 */
public final class RetransformBridge implements ClassFileTransformer {

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        try {
            // 【20261224】不再按 shellCalls>0 跳过首载：主外壳可能已被移出名录/重复注册去重后暂时缺席，
            //   此时由本桥接管首载；两侧都收到回调时用“首份处理完后的出口标记”去重（见下）。
            BaneTransformer t = TBAgent.TRANSFORMER;
            if (t == null) {
                return null;
            }
            // 主外壳刚处理完同一（类, classBeingRedefined）⇒ 本桥是同一轮 retransform 的第二份转发，跳过。
            if (shellJustHandledMain(className, classBeingRedefined)) {
                BaneTransformer.DEDUP_FORWARDS.incrementAndGet();
                return null;
            }
            HiddenTransformer.noteBridgeCall();
            byte[] out = t.transform(loader, className, classBeingRedefined, protectionDomain, classfileBuffer);
            noteBridgeExit(className, classBeingRedefined);
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---------- 【20261224 双通道去重】出口标记（首份处理完后立即记；第二份 30ms 内到即跳过） ----------
    /** 首份处理耗时可达数百 ms，不能在“入口时间”上做窗口；改为“出口后 30ms”。quickHeal 首检与
     *  verifySentinel 两次独立 retransform 间隔 ≥50ms（sleep 50ms），不会被误吞。 */
    private static final long PAIR_WINDOW_NS = 30_000_000L;

    private static final class Mark {
        String name;
        Object cbr;
        long ns;
    }

    private static final ThreadLocal<Mark> LAST_SHELL = new ThreadLocal<Mark>();
    private static final ThreadLocal<Mark> LAST_BRIDGE = new ThreadLocal<Mark>();

    /** 由主隐藏外壳在**成功转发完**后调用（仅当 delegate == TBAgent.TRANSFORMER）。 */
    static void noteShellExit(String className, Class<?> classBeingRedefined) {
        if (className == null) {
            return;
        }
        Mark m = LAST_SHELL.get();
        if (m == null) {
            m = new Mark();
            LAST_SHELL.set(m);
        }
        m.name = className;
        m.cbr = classBeingRedefined;
        m.ns = System.nanoTime();
    }

    /** 桥入口：主外壳是否刚处理完同一回调（30ms 内）。 */
    static boolean shellJustHandledMain(String className, Class<?> classBeingRedefined) {
        Mark m = LAST_SHELL.get();
        if (m == null || className == null || !className.equals(m.name) || m.cbr != classBeingRedefined) {
            return false;
        }
        long dt = System.nanoTime() - m.ns;
        return dt >= 0L && dt < PAIR_WINDOW_NS;
    }

    /** 桥成功转发完后记录出口标记（供主外壳后到时跳过，处理“桥排在主外壳之前”的顺序）。 */
    private static void noteBridgeExit(String className, Class<?> classBeingRedefined) {
        if (className == null) {
            return;
        }
        Mark m = LAST_BRIDGE.get();
        if (m == null) {
            m = new Mark();
            LAST_BRIDGE.set(m);
        }
        m.name = className;
        m.cbr = classBeingRedefined;
        m.ns = System.nanoTime();
    }

    /** 主隐藏外壳入口：桥是否刚处理完同一回调（30ms 内）；是则主外壳不必再转发。 */
    static boolean bridgeJustHandledMain(String className, Class<?> classBeingRedefined) {
        Mark m = LAST_BRIDGE.get();
        if (m == null || className == null || !className.equals(m.name) || m.cbr != classBeingRedefined) {
            return false;
        }
        long dt = System.nanoTime() - m.ns;
        return dt >= 0L && dt < PAIR_WINDOW_NS;
    }
}
