package com.terminalbane.agent;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR85z · 2026-10-24】**隔离校验副本登记表**（治「我们自己造了一个假的类加载器，然后把它当成真的」）。
 *
 * <p><b>要治的病（实机定因，不是推演）</b>：{@code PreSealVerify} 每校验一次改写后的字节，就
 * {@code new ClassLoader(parent){ defineClass(...) }} 定义一份**副本**，用完既不回收也不登记。
 * 这些副本会永久留在 {@code Instrumentation.getAllLoadedClasses()} 里，于是：
 * <ol>
 *   <li>{@code hits.get(0).getClassLoader()} 可能拿到**副本的加载器**；
 *       当它的 parent 是 AppClassLoader（{@code loader == null} 分支）时，把它设成 TCCL 就等于
 *       把 Forge 的事件父类解析指向 AppClassLoader ⇒ 每局 14 条
 *       「Could not find parent … / An error occurred building event handler」；
 *       实机铁证：{@code [断链·补课] … TCCL=com.terminalbane.agent.PreSealVerify$1}；</li>
 *   <li>{@code retransformClasses(副本)} 是**语义上无效**的（那个副本没人用），
 *       白白触发一次 Forge 的事件类重建；</li>
 *   <li>{@code GAME_LOADER}（"游戏类加载器"）若从副本身上问出来，整套"按名字摸游戏类"都会错。</li>
 * </ol>
 *
 * <p><b>做法</b>：定义副本的加载器一律登记；所有"按名字在已加载类里挑类"的地方，
 * 挑之前先问一句 {@link #isCopy(Class)}。这是**只做减法**的过滤器：它只会把"我们自己造的假货"
 * 排除掉，绝不会让任何真类变得不可见。
 *
 * <p><b>为什么用 WeakHashMap</b>：键是加载器；副本类自己持有加载器的强引用，所以只要副本还活着，
 * 登记就不会被回收（正是我们要的）；万一某个加载器真的没人用了，条目自动消失，不会泄漏。
 */
final class IsolationCopies {

    /** 已登记的隔离校验加载器（弱键：加载器没了，条目自然消失）。 */
    private static final Map<ClassLoader, Boolean> LOADERS =
            new java.util.WeakHashMap<ClassLoader, Boolean>();
    // WeakHashMap 的读也会清理失效键，所有访问均在同一把锁下。首次登记前无需争锁。
    private static volatile boolean mayHaveCopies;

    /** 登记过的加载器个数（自证：0 表示本轮还没做过隔离校验）。 */
    public static final AtomicLong REGISTERED = new AtomicLong();
    /** 被本表挡下的"副本类"次数（含 retransform 选择、加载器识别）。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    /** 最近一次挡下的类名（自证用）。 */
    private static volatile String lastSkipped = "无";
    /** 【CR85z】最近一次隔离校验的加载器 + 副本类（离线测试与自检要读）。 */
    private static volatile ClassLoader lastLoader;
    private static volatile Class<?> lastCopy;

    private IsolationCopies() {
    }

    /** 登记一个隔离校验加载器（{@link PreSealVerify} 建完就调）。 */
    static void register(ClassLoader loader) {
        try {
            if (loader == null) {
                return;
            }
            synchronized (LOADERS) {
                boolean added = LOADERS.put(loader, Boolean.TRUE) == null;
                mayHaveCopies = true;
                if (added) REGISTERED.incrementAndGet();
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:IsolationCopies");
        }
    }

    /** 记下"这一份副本是谁"（只为自证/测试，不参与判定）。 */
    static void note(ClassLoader loader, Class<?> copy) {
        lastLoader = loader;
        lastCopy = copy;
    }

    /** 这个加载器是隔离校验器吗？ */
    static boolean isCopyLoader(ClassLoader loader) {
        try {
            if (loader == null || !mayHaveCopies) return false;
            synchronized (LOADERS) {
                if (LOADERS.isEmpty()) {
                    mayHaveCopies = false;
                    return false;
                }
                return LOADERS.containsKey(loader);
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 这个类是「我方隔离校验副本」吗？
     * <p>判定只看**定义它的加载器**：副本一定由登记过的匿名加载器定义，真类不会。
     */
    static boolean isCopy(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            ClassLoader l;
            try {
                l = c.getClassLoader();
            } catch (Throwable ignored) {
                return false;
            }
            if (!isCopyLoader(l)) {
                return false;
            }
            SKIPPED.incrementAndGet();
            lastSkipped = c.getName() + "（隔离校验副本，加载器=" + l.getClass().getName() + "）";
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 自证行。 */
    static String line() {
        return "隔离副本=登记" + REGISTERED.get() + "个加载器/挡下" + SKIPPED.get() + "次"
                + "｜最近=" + lastSkipped;
    }

    // ── 仅供离线测试/自检读取（生产不依赖） ──

    static ClassLoader lastLoaderForTest() {
        return lastLoader;
    }

    static Class<?> lastCopyForTest() {
        return lastCopy;
    }

    /** 【测试用】清空登记（同一 JVM 里跑多组用例时用）。 */
    static void resetForTest() {
        synchronized (LOADERS) {
            LOADERS.clear();
            mayHaveCopies = false;
        }
        REGISTERED.set(0L);
        SKIPPED.set(0L);
        lastSkipped = "无";
        lastLoader = null;
        lastCopy = null;
    }
}
