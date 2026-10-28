package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;

/**
 * 【修273 主攻】transformer 拔除器：把第三方已注册的 ClassFileTransformer 从 JVM
 * transformer 名录**物理拔除**（公开 API removeTransformer + 名录反射兜底），并留证全量名录。
 *
 * <p>根因链（修273 实锤）：修267 sealClasses 封印 InfiniteLoopInterceptor **从未生效**
 * ——封印列表被 callFixOnlyView 轻量视图静默丢弃（坑 23），它照常 "Registered transformer"
 * 开工，把我方 InventoryGuard 直行化截断（485→381，截的是运行期注入方法 m_172993_）。
 * 修234 仪器面封锁只拦「再注册」调用点，拦不住**存量注册**——这里补的就是存量清退。
 *
 * <p>名录面：JDK InstrumentationImpl 的 mTransformerManager / mRetransfomableTransformerManager
 * 两张 TransformerManager（各自 mTransformerList）。反射权限三兜底：redefineModule 开包 →
 * setAccessible → Unsafe 字段读（哪条走通都留证）。
 *
 * <p>拔除白名单点名（宁漏勿错）：com.wzz / forever_love / power. / JavaMonitor /
 * InfiniteLoopInterceptor；我方 com.terminalbane 与 Forge/Mixin 一律不动。
 */
public final class TransformerEvictor {

    /** 跨轮累计拔除数：心跳复查看它涨没涨=对方有没有偷偷再注册。 */
    public static volatile int evicted;

    /** 名录留证只在首轮全量打（防刷屏）。 */
    private static volatile boolean loggedRoster;

    /** 开包留证只打一次。 */
    private static volatile boolean openLogged;

    private TransformerEvictor() {
    }

    /** 敌建判据（白名单点名，宁漏勿错）：我方 com.terminalbane 永不拔。 */
    private static boolean isEnemy(String cn) {
        if (cn == null || cn.startsWith("com.terminalbane")) {
            return false;
        }
        return cn.startsWith("com.wzz") || cn.contains("forever_love")
                || cn.startsWith("power.") || cn.contains("JavaMonitor")
                || cn.contains("InfiniteLoopInterceptor");
    }

    /**
     * 枚举已注册 transformer 并拔除敌建。
     *
     * @param quiet true=只在真拔到时留证（心跳复查防刷屏）；false=全量名录留证（启动）
     */
    /**
     * 【修428】统计 Instrumentation 里的 transformer 名单：返回 {@code {total, ours}}
     * （{@code ours} = 实现类名以 {@code com.terminalbane.} 开头）。
     * <p>为什么要有它：对手能 {@code removeTransformer} 把我们从名单里摘掉 —— 但「transformer 还在不在名单里」
     * 以前**没有可视面**（只有心跳 delta==0 才能间接猜到）。这里把它变成结构判据，交给 W41 台账。
     */

    /** 【修630】最近一次见到的 mTransformerList 运行时形态（诊断用；空=没见到）。 */
    private static volatile String lastShape = "";

    /** 【修630】诊断：mTransformerList 到底是什么形态（供台账/自证行）。 */
    public static String listShape() {
        return lastShape;
    }

    /**
     * 【修630】★根因修复★ 把一张 TransformerManager 里的条目收进 entries。
     *
     * <p>病根：`mTransformerList` 在 HotSpot/ART 上是 **TransformerInfo[] 数组**，不是 Collection。
     * 旧代码四处都只写 `if (list instanceof Collection)` ⇒ 永远收不到东西 ⇒
     * `count()` 恒返回 {0,0} ⇒ 台账常年「transformer=未定（名单读不到）」
     * （项目地图 R18 挂了两周的那个盲区就是这个）。
     *
     * <p>实测（JDK 17 / sun.instrument.TransformerManager）：
     * <pre>
     *   TransformerInfo[] mTransformerList;
     *   boolean mIsRetransformable;
     * </pre>
     * 现在两种形态都吃，并且**读到了但形态不认识时留证**（不再静默成「未定」）。
     */
    private static void collectInfos(Object mgr, java.util.List<Object> entries) {
        try {
            Object list = readField(mgr.getClass(), mgr, "mTransformerList");
            if (list == null) {
                list = readField(mgr.getClass(), mgr, "mTransformerSet");
            }
            if (list == null) {
                lastShape = "null";
                return;
            }
            lastShape = list.getClass().getName();
            if (list instanceof java.util.Collection) {
                entries.addAll((java.util.Collection<Object>) list);
            } else if (list instanceof Object[]) {
                Object[] arr = (Object[]) list;
                for (int k = 0; k < arr.length; k++) {
                    if (arr[k] != null) {
                        entries.add(arr[k]);
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：读 JDK 内部字段失败（模块未开包 / 字段名跨版本变化）时保持 entries 原样，
               由调用方按 total=0 判「未定」并在台账里带出 listShape 诊断，不在这里抛。 */
        }
    }


    /**
     * 【修631】★这是不是「我方的 transformer」★
     *
     * <p>病根：我方注册进 Instrumentation 的**不是** BaneTransformer 本身，而是
     * {@link TransformerProxy} 用 {@code Proxy.newProxyInstance} 包出来的**动态代理**
     * （修417 为了绕开永爱 ForeverTransformer 的「实现接口即拒载」）。
     * 动态代理的运行时类名是 {@code com.sun.proxy.$ProxyN} / {@code jdk.proxyN.$ProxyM}，
     * **永远不以 com.terminalbane. 开头** ⇒ 旧判据恒判「我方不在名单里」
     * ⇒ 台账刷「疑被 removeTransformer 摘除」（实测一局刷 70 次），全是误报。
     *
     * <p>现在三条判据（任一命中即算我方）：
     * <ol>
     *   <li>类名以 {@code com.terminalbane.} 开头（直接注册的情形）；</li>
     *   <li>是 {@link java.lang.reflect.Proxy} 且其 InvocationHandler 是我们包的（代理形态）；</li>
     *   <li>与当前登记的 TRANSFORMER_PROXY / TRANSFORMER 引用相等（身份兜底，最可靠）。</li>
     * </ol>
     */
    static boolean isOurs(Object t) {
        if (t == null) {
            return false;
        }
        try {
            if (t.getClass().getName().startsWith("com.terminalbane.")) {
                return true;
            }
            // 身份兜底：直接问 TransformerProxy「这是不是我包出来的」
            if (TransformerProxy.isOurs(t)) {
                return true;
            }
            if (java.lang.reflect.Proxy.isProxyClass(t.getClass())) {
                Object h = java.lang.reflect.Proxy.getInvocationHandler(t);
                if (h != null && h.getClass().getName().startsWith("com.terminalbane.")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：代理内省失败时按「不是我方」处理，只会少计不会误报「被摘除」。 */
        }
        return false;
    }

    public static int[] count(Instrumentation inst) {
        int total = 0;
        int ours = 0;
        if (inst == null) {
            return new int[]{0, 0};
        }
        try {
            java.util.List<Object> entries = new java.util.ArrayList<Object>();
            String[] mgrNames = {"mTransformerManager", "mRetransfomableTransformerManager",
                    "mRetransformableTransformerManager", "mRetransformerManager"};
            for (int i = 0; i < mgrNames.length; i++) {
                Object mgr = readField(inst.getClass(), inst, mgrNames[i]);
                if (mgr == null) {
                    continue;
                }
                collectInfos(mgr, entries);
            }
            for (Object info : entries) {
                Object t = readField(info.getClass(), info, "mTransformer");
                if (t == null) {
                    t = readField(info.getClass(), info, "mRawTransformer");
                }
                if (t == null) {
                    continue;
                }
                total++;
                if (isOurs(t)) {
                    ours++;
                }
            }
        } catch (Throwable ignored) {
        }
        return new int[]{total, ours};
    }

    public static void evictAll(Instrumentation inst, boolean quiet) {
        if (inst == null) {
            return;
        }
        // 【修469 · 车6 · 启动期静默】就绪前不拔任何 transformer：启动极早期拔它的变压器
        // = 与它的 premain agent 在启动链上互斗的最可疑点之一 ⇒ 整体推迟到游戏就绪之后。
        if (BootQuiet.enabled && !BootQuiet.done()) {
            return;
        }
        try {
            java.util.List<Object> entries = new java.util.ArrayList<Object>();
            String[] mgrNames = {"mTransformerManager", "mRetransfomableTransformerManager",
                    "mRetransformableTransformerManager", "mRetransformerManager"};
            for (int i = 0; i < mgrNames.length; i++) {
                Object mgr = readField(inst.getClass(), inst, mgrNames[i]);
                if (mgr == null) {
                    continue;
                }
                collectInfos(mgr, entries);
            }
            int enemySeen = 0;
            int idx = 0;
            for (Object info : entries) {
                Object t = readField(info.getClass(), info, "mTransformer");
                if (t == null) {
                    t = readField(info.getClass(), info, "mRawTransformer");
                }
                String cn = t == null ? "?" : t.getClass().getName();
                idx++;
                if (!loggedRoster && !quiet) {
                    AgentLog.info("[修273 变压器名录] #" + idx + " " + cn);
                }
                if (!(t instanceof ClassFileTransformer) || !isEnemy(cn)) {
                    continue;
                }
                enemySeen++;
                boolean ok = false;
                try {
                    ok = inst.removeTransformer((ClassFileTransformer) t);
                } catch (Throwable ignored) {
                }
                evicted++;
                AgentLog.warn("[修273 拔除] " + cn + " removeTransformer=" + ok
                        + (ok ? " ⇒ 已从 JVM 名录物理拔除（直行化元凶下岗）" : "（公开 API 失手——它仍可能干活，看名录行）"));
            }
            if (!quiet) {
                loggedRoster = true;
                AgentLog.info("[修273 变压器名录] 共 " + idx + " 个已注册，敌建 " + enemySeen + " 个已拔除");
            } else if (enemySeen > 0) {
                AgentLog.warn("[修273 拔除] 心跳复查又拔除敌建 ×" + enemySeen + "（对方试图偷偷再注册）");
            }
        } catch (Throwable t) {
            AgentLog.warn("[修273 拔除] 枚举失败：" + t);
        }
    }

    /** 【修337-W5】顺序自愈计数（可视面 / 日志用）。 */
    public static volatile int orderFixes;
    /** 【修337-W5】最近一次顺序异常描述。 */
    public static volatile String lastOrderNote = "";

    /** 【修337-W5 · 管道顺序战】确保我方 transformer 在 JVM 管道**末位**。
     *
     *  <p>红队推演 W5（铁证）：{@code Instrumentation.addTransformer} 是**追加到末尾**，且 retransform 时
     *  所有 transformer 按**注册顺序**依次调用 ⇒ 对手只要在我方之后注册，就能「看到我方改写的结果再改回去」，
     *  或在我方封印过的类上重新注入（我方那一轮已经跑完）。原来的 {@link #evictAll} 只看「谁是敌人」，
     *  完全不看「顺序」⇒ 这一面敞开。
     *
     *  <p>刀法：枚举名录 → 若我方**后面还有人**（且不是 Forge/Mixin/JDK）⇒
     *  ①点名告警 ②{@code removeTransformer(我方)} + {@code addTransformer(我方,true)}（自动排到末尾）③计数。
     */
    /** 【修480】把当前已注册的 transformer 名录按顺序拼成串（带“我方”标记），用于定位链尾写手。 */
    public static String roster(Instrumentation inst) {
        if (inst == null) {
            return "(inst=null)";
        }
        try {
            java.util.List<Object> entries = new java.util.ArrayList<Object>();
            String[] mgrNames = {"mTransformerManager", "mRetransfomableTransformerManager",
                    "mRetransformableTransformerManager", "mRetransformerManager"};
            for (int i = 0; i < mgrNames.length; i++) {
                Object mgr = readField(inst.getClass(), inst, mgrNames[i]);
                if (mgr == null) {
                    continue;
                }
                collectInfos(mgr, entries);
            }
            StringBuilder sb = new StringBuilder();
            sb.append("n=").append(entries.size()).append(" |");
            int idx = 0;
            for (Object info : entries) {
                Object t = readField(info.getClass(), info, "mTransformer");
                if (t == null) {
                    t = readField(info.getClass(), info, "mRawTransformer");
                }
                String cn = t == null ? "?" : t.getClass().getName();
                sb.append(' ').append(idx++).append(':').append(cn);
                if (cn.startsWith("com.terminalbane.")) {
                    sb.append("[我方]");
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "(roster 失败:" + t + ")";
        }
    }

    public static void ensureLast(Instrumentation inst, java.lang.instrument.ClassFileTransformer ours) {
        if (inst == null || ours == null) {
            return;
        }
        // 【修469 · 车6 · 启动期静默】就绪前不重排管道：启动极早期 remove+add 我方 transformer
        // 会打乱对手 agent 刚建立的管道顺序 ⇒ 一律推迟到游戏就绪之后。
        if (BootQuiet.enabled && !BootQuiet.done()) {
            return;
        }
        try {
            java.util.List<Object> entries = new java.util.ArrayList<Object>();
            String[] mgrNames = {"mTransformerManager", "mRetransfomableTransformerManager",
                    "mRetransformableTransformerManager", "mRetransformerManager"};
            for (int i = 0; i < mgrNames.length; i++) {
                Object mgr = readField(inst.getClass(), inst, mgrNames[i]);
                if (mgr == null) {
                    continue;
                }
                collectInfos(mgr, entries);
            }
            if (entries.isEmpty()) {
                return;
            }
            int ourIdx = -1;
            java.util.List<String> after = new java.util.ArrayList<String>();
            for (int i = 0; i < entries.size(); i++) {
                Object info = entries.get(i);
                Object t = readField(info.getClass(), info, "mTransformer");
                if (t == null) {
                    t = readField(info.getClass(), info, "mRawTransformer");
                }
                if (t == ours) {
                    ourIdx = i;
                    after.clear();
                    continue;
                }
                if (ourIdx < 0) {
                    continue; // 只看「我方之后」
                }
                String cn = t == null ? "?" : t.getClass().getName();
                if (isFramework(cn)) {
                    continue; // Forge / Mixin / JDK / 我方其它：不算
                }
                after.add(cn);
            }
            if (ourIdx < 0) {
                lastOrderNote = "我方不在名录（疑被移除）";
                return;
            }
            if (after.isEmpty()) {
                return; // 我方已在末位 ✓
            }
            orderFixes++;
            lastOrderNote = "我方之后有 " + after.size() + " 个：" + after;
            AgentLog.warn("[修337-W5 顺序战] 我方 transformer 之后还有 " + after.size()
                    + " 个 transformer " + after + " ⇒ 它们能看到我方改写结果并改回去（后手覆盖）。正在重新注册到末位…");
            boolean ok = false;
            try {
                inst.removeTransformer(ours);
                inst.addTransformer(ours, true);
                ok = true;
            } catch (Throwable t) {
                AgentLog.warn("[修337-W5 顺序战] 重新注册失败：" + t);
            }
            AgentLog.warn("[修337-W5 顺序战] 重新注册=" + ok
                    + (ok ? " ⇒ 我方已回到管道末位（第 " + orderFixes + " 次）" : "（失败，下一轮心跳继续尝试）"));
        } catch (Throwable t) {
            AgentLog.warn("[修337-W5 顺序战] 检查失败：" + t);
        }
    }

    /** 框架 / 我方 / JDK 的 transformer（顺序检查时忽略）。 */
    private static boolean isFramework(String cn) {
        if (cn == null) {
            return true;
        }
        return cn.startsWith("com.terminalbane") || cn.startsWith("net.minecraftforge")
                || cn.startsWith("org.spongepowered") || cn.contains("mixin") || cn.contains("Mixin")
                || cn.startsWith("cpw.") || cn.startsWith("java.") || cn.startsWith("jdk.")
                || cn.startsWith("sun.") || cn.startsWith("com.mojang");
    }

    /** 反射读实例字段（private 也读）：setAccessible → redefineModule 开包再试 → Unsafe 兜底。 */
    private static Object readField(Class<?> cls, Object obj, String name) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            java.lang.reflect.Field f = null;
            try {
                f = c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                continue;
            }
            try {
                f.setAccessible(true);
                return f.get(obj);
            } catch (Throwable first) {
                openInstrumentModule(obj);
                try {
                    f.setAccessible(true);
                    return f.get(obj);
                } catch (Throwable ignored) {
                }
                try {
                    Class<?> uc = Class.forName("sun.misc.Unsafe");
                    java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                    uf.setAccessible(true);
                    Object u = uf.get(null);
                    long off = ((Long) uc.getMethod("objectFieldOffset", java.lang.reflect.Field.class)
                            .invoke(u, f)).longValue();
                    return uc.getMethod("getObject", Object.class, long.class).invoke(u, obj, off);
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    /** redefineModule 把 java.instrument 的 impl 包开给我方（Instrumentation 天然有此权限）。
     *  【坑24】--release 8 无 java.lang.Module API ⇒ 全反射实现（编译期零依赖）。 */
    @SuppressWarnings("unchecked")
    private static void openInstrumentModule(Object instObj) {
        try {
            java.lang.reflect.Method getModule = Class.class.getMethod("getModule");
            Object target = getModule.invoke(instObj.getClass());
            Object ours = getModule.invoke(TransformerEvictor.class);
            java.util.Set<String> pkgs = (java.util.Set<String>) target.getClass()
                    .getMethod("getPackages").invoke(target);
            java.util.Map<String, java.util.Set<Object>> opens =
                    new java.util.HashMap<String, java.util.Set<Object>>();
            for (String p : pkgs) {
                // 【修508 · 车45D】老坑：原来只开 `java.lang.instrument` —— 而实现类
                //   `sun.instrument.InstrumentationImpl` / `sun.instrument.TransformerManager`
                //   都在 **sun.instrument** 包里 ⇒ setAccessible 一直被拒 ⇒ 名录恒 n=0（修480 的老悬案）。
                //   这里把该模块下与 instrument 相关的包全开给我方。
                if (p.startsWith("java.lang.instrument") || p.startsWith("sun.instrument")) {
                    opens.put(p, java.util.Collections.singleton(ours));
                }
            }
            if (!opens.isEmpty()) {
                java.lang.reflect.Method rm = null;
                for (java.lang.reflect.Method m : Instrumentation.class.getMethods()) {
                    if ("redefineModule".equals(m.getName())) {
                        rm = m;
                        break;
                    }
                }
                if (rm != null) {
                    rm.invoke((Instrumentation) instObj, target,
                            java.util.Collections.emptySet(), java.util.Collections.emptyMap(),
                            opens, java.util.Collections.emptySet(), java.util.Collections.emptyMap());
                    if (!openLogged) {
                        openLogged = true;
                        AgentLog.info("[修273 开包] redefineModule 把 java.instrument 的包开给我方（读 transformer 名录用）");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
