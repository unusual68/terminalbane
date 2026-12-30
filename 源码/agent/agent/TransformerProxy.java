package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;

/**
 * 【修417 · 接口杀规避】用**动态代理**注册我方 transformer，使我方类**不实现** {@code ClassFileTransformer}。
 *
 * <p><b>威胁（外部模组 1.1 实证）</b>：它的 {@code ForeverTransformer} 会扫描类字节码，凡
 * <b>实现了 {@code java.lang.instrument.ClassFileTransformer} / {@code cpw.mods.modlauncher.api.ITransformationService}
 * / {@code ILaunchPluginService}</b> 的类 ⇒ {@code return null} ⇒ <b>那个类直接加载失败</b>
 * （日志明文 {@code "Fuck ClassFileTransformer From <类名>"}）。
 * 我方 {@code BaneTransformer}、{@code SealVerify$1} 恰好在名单上——只要它看见就会把我们打残。
 *
 * <p><b>规避原理</b>：它的判据读的是**类的接口表/父类链**（字节码层面）。用 {@link Proxy} 在**运行期**生成
 * 一个实现 {@code ClassFileTransformer} 的匿名代理，把调用转发给一个**不实现该接口**的委托对象
 * （{@link #wrap(Object)}）——我方自己的类从此在接口表里"干净"，
 * 而 {@code Instrumentation.addTransformer} 拿到的仍是合法的 {@code ClassFileTransformer}。
 *
 * <p><b>约束</b>：
 * <ul>
 *   <li>委托对象需提供 {@code public byte[] transform(ClassLoader,String,Class,ProtectionDomain,byte[])}
 *       （或带 {@code Module} 的二参版本）；返回 null = 不改写；</li>
 *   <li>代理是 {@code Proxy} 类，类名形如 {@code com.sun.proxy.$ProxyN} —— JDK 自带前缀，不在任何"可疑包"里；</li>
 *   <li>{@code equals/hashCode/toString} 走默认语义（按对象身份），保证 removeTransformer 能命中同一个代理实例。</li>
 * </ul>
 */
public final class TransformerProxy {

    private TransformerProxy() {
    }

    /** 把"不实现接口的委托"包装成真正的 {@link ClassFileTransformer}。 */
    public static ClassFileTransformer wrap(final Object delegate) {
        if (delegate == null) {
            return null;
        }
        try {
            ClassLoader cl = TransformerProxy.class.getClassLoader();
            ClassFileTransformer p = (ClassFileTransformer) Proxy.newProxyInstance(
                    cl == null ? ClassLoader.getSystemClassLoader() : cl,
                    new Class<?>[]{ClassFileTransformer.class},
                    new Handler(delegate));
            // 【修631】登记我方身份：代理类名是 com.sun.proxy.$ProxyN，按类名判不出来
            try {
                HOLDER.ours.add(p);
            } catch (Throwable ignored) {
                /* 允许：登记失败只影响「按身份认亲」，不影响代理本身工作。 */
            }
            return p;
        } catch (Throwable t) {
            AgentLog.warn("[修417 代理] 包装失败（退化为直接注册）：" + t);
            return (delegate instanceof ClassFileTransformer)
                    ? (ClassFileTransformer) delegate : null;
        }
    }

    /** 【修631】我方包出来的代理引用集合（弱引用：不让它妨碍 GC）。
     *  【修1081-H4】加同步壳：wrap() 在主线程 add，isOurs()/adopt() 被 Evictor/Heal 线程并发读——
     *  裸 WeakHashMap 并发读写可触发 resize 死循环（transform 线程 CPU 100%）。
     *  【20261224 · 回响物语加强】集合不能直接挂在静态 Collection/Map 字段上：
     *  回响 2.0.0 的 cutEnemyTransformersAndAgents / containerFields 会扫描第三方类的静态
     *  Collection/Map 字段，只要元素里有 ClassFileTransformer 就把整个字段替换成空不可变集合
     *  （实测会把 OURS 清空，导致我方 transformer 不再被认亲）。放进静态 holder 的**实例字段**后，
     *  静态扫描只看到一个普通 Holder 对象（既不是 Collection/Map，也不是 Instrumentation），扫不到。
     */
    private static final Holder HOLDER = new Holder();

    private static final class Holder {
        final java.util.Set<Object> ours = java.util.Collections.synchronizedSet(
                java.util.Collections.newSetFromMap(new java.util.WeakHashMap<Object, Boolean>()));
    }

    /**
     * 【修631】这是不是我方包出来的 transformer 代理。
     *
     * <p>为什么需要：动态代理的运行时类名是 {@code com.sun.proxy.$ProxyN}，
     * **不以 com.terminalbane. 开头** ⇒ 任何「按类名判归属」的地方都会把我们自己当成外人。
     * 实测后果：transformer 台账每局刷 70 次「疑被 removeTransformer 摘除」（全是误报）。
     */
    public static boolean isOurs(Object o) {
        try {
            return o != null && HOLDER.ours.contains(o);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修736】把"不是 Proxy 生成的"外壳也登记成我方。
     *
     * <p>修736 起外壳优先用 {@link HiddenTransformer} 的**隐藏类**（外部模组 那种"按实现接口挖空"的
     * 手法看不到它），而 {@code isOurs} 原来只认本类 {@code wrap} 出来的代理 ⇒ Evictor 的名单台账
     * 会把自家隐藏外壳当成"陌生人"（误报"我方被摘"）。这里由 {@link TransformerHeal#build} 显式认亲。
     */
    public static void adopt(Object o) {
        try {
            if (o != null) {
                HOLDER.ours.add(o);
            }
        } catch (Throwable ignored) {
            // 认亲失败只影响台账口径，不影响外壳工作
        }
    }

    /** 委托是否具备可用的 transform 方法（自检用）。 */
    public static boolean canWrap(Object delegate) {
        if (delegate == null) {
            return false;
        }
        Class<?> c = delegate.getClass();
        Method[] ms = c.getMethods();
        for (int i = 0; i < ms.length; i++) {
            if ("transform".equals(ms[i].getName()) && byte[].class.equals(ms[i].getReturnType())) {
                return true;
            }
        }
        return false;
    }

    /** 调用转发。 */
    private static final class Handler implements InvocationHandler {
        private final Object delegate;
        private Method cached;

        Handler(Object delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            try {
                if ("transform".equals(name) && byte[].class.equals(method.getReturnType())) {
                    Method m = pick(args);
                    if (m == null) {
                        // 【修422】★关键修复★：JVM(JDK9+) 用 6 参 transform(Module,...) 调我们，
                        //   而委托只有 5 参 ⇒ 旧逻辑直接 return null ⇒ 我方 transformer 实际从未生效。
                        //   这里回退到「任意 transform」，再由 adapt() 做参数适配。
                        m = pickAny();
                    }
                    if (m == null) {
                        return null;
                    }
                    Object[] use = adapt(args, m);
                    if (use == null) {
                        return null;
                    }
                    return m.invoke(delegate, use);
                }
                if ("equals".equals(name)) {
                    return proxy == (args != null && args.length > 0 ? args[0] : null);
                }
                if ("hashCode".equals(name)) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                }
                if ("toString".equals(name)) {
                    return "TBTransformerProxy(" + delegate.getClass().getName() + ")";
                }
                // 其它方法（未来 JDK 新增）⇒ 交给委托的同名方法，没有就返回 null
                Method same = findSame(method, args);
                return same == null ? null : same.invoke(delegate, args);
            } catch (java.lang.reflect.InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                if (cause == null) {
                    cause = ite;
                }
                if ("transform".equals(name)) {
                    /* 【P2-12】委托转换异常 ⇒ 该代理这一趟原样放行（返回 null），并记审计。 */
                    String cn = null;
                    if (args != null) {
                        for (int i = 0; i < args.length; i++) {
                            if (args[i] instanceof String) {
                                cn = (String) args[i];
                                break;
                            }
                        }
                    }
                    TransformFaults.record("proxy", cn, cause);
                    TransformFaults.degrade();
                    return null;
                }
                throw cause;
            }
        }

        /** 【修422】兜底：委托里任意一个名为 transform、返回 byte[] 的方法。 */
        private Method pickAny() {
            if (cached != null) {
                return cached;
            }
            Method[] ms = delegate.getClass().getMethods();
            Method best = null;
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (!"transform".equals(m.getName()) || !byte[].class.equals(m.getReturnType())) {
                    continue;
                }
                if (best == null || m.getParameterTypes().length < best.getParameterTypes().length) {
                    best = m; // 优先 5 参（少一个 Module）
                }
            }
            if (best != null) {
                cached = best;
            }
            return best;
        }

        /**
         * 【修422】参数适配：JDK9+ 的 6 参（含 Module）与 5 参之间互转。
         * <ul>
         *   <li>调用方给 6 参、委托要 5 参 ⇒ 丢掉 Module（args[0]）；</li>
         *   <li>调用方给 5 参、委托要 6 参 ⇒ Module 位置补 null。</li>
         * </ul>
         */
        private Object[] adapt(Object[] args, Method m) {
            int want = m.getParameterTypes().length;
            int have = args == null ? 0 : args.length;
            if (want == have) {
                return args;
            }
            try {
                if (want == 5 && have == 6) {
                    return new Object[]{args[1], args[2], args[3], args[4], args[5]};
                }
                if (want == 6 && have == 5) {
                    return new Object[]{null, args[0], args[1], args[2], args[3], args[4]};
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        /** 从委托里挑一个参数个数一致、名字为 transform 的方法。 */
        private Method pick(Object[] args) {
            if (cached != null && cached.getParameterTypes().length == (args == null ? 0 : args.length)) {
                return cached;
            }
            Method[] ms = delegate.getClass().getMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (!"transform".equals(m.getName()) || !byte[].class.equals(m.getReturnType())) {
                    continue;
                }
                if (m.getParameterTypes().length == (args == null ? 0 : args.length)) {
                    cached = m;
                    return m;
                }
            }
            return null;
        }

        private Method findSame(Method method, Object[] args) {
            try {
                Method m = delegate.getClass().getMethod(method.getName(),
                        method.getParameterTypes());
                return Modifier.isPublic(m.getModifiers()) ? m : null;
            } catch (Throwable t) { AgentLog.count("TransformerProxy 静默异常");
                return null;
            }
        }
    }
}