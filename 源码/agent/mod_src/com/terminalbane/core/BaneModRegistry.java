package com.terminalbane.core;

import java.util.Locale;

/**
 * 通用判定工具（第31轮修9 · **去针对化**）。
 * <p>
 * 这里**不再保存任何 mod 名单**（历史版本里那张"10 个对手"的表已删除）。
 * 现在只回答一个问题：**这次操作是不是「第三方 mod」发起的** —— 不看名字，只看来源。
 * <ul>
 *   <li>{@link #fromThirdParty(StackTraceElement[])}：调用栈里出现非原版/Forge/JDK/框架的帧 → 第三方；</li>
 *   <li>{@link #isVanillaOrFramework(String)}：白名单（原版 / Forge / Mixin / JDK / Netty / LWJGL / Gson / 我们自己）。</li>
 * </ul>
 */
public final class BaneModRegistry {

    private BaneModRegistry() {
    }

    /**
     * 【通用】调用栈是否来自「第三方 mod」——不看名字，只看来源。
     * <p>
     * ⚠️ 第31轮修30：**不能再扫整个栈**。实测（FCL/MioLib 启动器）客户端主循环走的是 {@code mio.*}
     * 运行时桥，因此**原版自己的走路栈**长这样：
     * {@code Entity.setPos ← Entity.move(原版) ← LivingEntity.travel ← LocalPlayer.aiStep ← … ← mio.*}
     * ——整个栈里必然有非原版帧，于是"传送守护"把**玩家自己的走路**也 cancel 掉了
     * ⇒ {@code Entity.setPos} 直接 return、位置永不更新 ⇒ 「站着走不动」（此前的"动不了"就是这个）。
     * <p>
     * 现在的判据（只看**近端**、并且**原版位移驱动一律放行**）：
     * <ol>
     *   <li>跳过我们自己的帧；</li>
     *   <li>从直接调用者开始看**最多 8 帧**；</li>
     *   <li>遇到原版的位移驱动方法（{@code move/travel/moveTo/…}）→ **放行**（这是游戏自己在走/飞/下落）；</li>
     *   <li>遇到第三方类 → 判定为第三方（拦）；</li>
     *   <li>8 帧内全是原版/框架 → 放行。</li>
     * </ol>
     */
    /**
     * 【第32轮修157】“未净化”的调用栈快照（防对手“堆栈净化 / 伪装”）：
     * 某些对手（如对手模组 栈回溯拦截器）会改写 {@code Throwable.getStackTrace()}
     * 把它的帧伪装掉 —— 这里 new Throwable()（原生 fillInStackTrace）后
     * <b>直接反射读 stackTrace 字段</b>（绕开被改写的方法）；反射不可用则回退 getStackTrace()。
     */
    /**
     * 【修1220】★栈判据不依赖任何可被 hook 的 API★
     *
     * <p>静态逆向实证：对手 StackTraceInterceptTransformer 会改写
     * {@code Throwable.getStackTrace} / {@code Thread.getStackTrace} /
     * {@code StackWalker.walk} / {@code Thread.getAllStackTraces} 四条路来隐藏它的帧。
     * 因此"调用点指纹"绝不能取自 StackWalker（取了等于把校验键交给对手）；
     * 而"用抓到的栈核对缓存"又要先抓栈，缓存等于白做还会返回旧栈。
     * <p>结论：安全判据每次都走 {@link #grabRawStack()} 的**未净化直读**，
     * 不做 TTL 缓存复用。宁可多付一次抓栈开销，也不把判据建立在可被覆写的数据源上。
     */
    public static StackTraceElement[] snapshotStack() {
        try {
            return grabRawStack();
        } catch (Throwable t) {
            SilentWatch.note("BaneModRegistry.snapshotStack", t);
            return new StackTraceElement[0];
        }
    }

    /** 真正的抓栈（原 snapshotStack 实现，直读未净化栈）。 */
    private static StackTraceElement[] grabRawStack() {
        try {
            Throwable t = new Throwable();
            // 【第32轮修160】先触发懒填充：OpenJDK 的 stackTrace 字段是“用到才算”的（未触发前=空数组）；
            // 返回值可能被对手（对手模组 栈回溯拦截器 等）净化 —— 丢弃不用。
            try {
                t.getStackTrace();
            } catch (Throwable ignored) {
            }
            StackTraceElement[] raw = readRawStack(t);
            if (raw != null && raw.length > 0) {
                return raw;
            }
            // 两条直读路都不可用时的兜底（可能被对手净化 —— 只在直读全部失败时才会走到）
            return t.getStackTrace();
        } catch (Throwable ignored) {
            return new StackTraceElement[0];
        }
    }
    /**
     * 【第32轮修160】读“未净化”的 stackTrace 字段。
     * <p>① sun.misc.Unsafe 直读：不依赖 {@code --add-opens}/模块开放（游戏启动参数里只有 util.jar / lang.invoke 的 open，没有 java.lang）；
     * <p>②反射直读：环境碰巧有 open 时也走这边。返回 null = 两条路都不可用。
     */
    public static StackTraceElement[] readRawStack(Throwable t) {
        if (t == null) {
            return null;
        }
        // ① Unsafe（纯反射；编译期不引用 sun.misc，保持 --release8 兼容）
        try {
            Object u = UnsafeHolder.U;
            java.lang.reflect.Method g = UnsafeHolder.GET_OBJECT;
            if (u != null && g != null && UnsafeHolder.OFF >= 0L) {
                Object v = g.invoke(u, t, Long.valueOf(UnsafeHolder.OFF));
                if (v instanceof StackTraceElement[]) {
                    return (StackTraceElement[]) v;
                }
            }
        } catch (Throwable ignored) {
        }
        // ② 反射
        try {
            java.lang.reflect.Field f = Throwable.class.getDeclaredField("stackTrace");
            f.setAccessible(true);
            Object v = f.get(t);
            if (v instanceof StackTraceElement[]) {
                return (StackTraceElement[]) v;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
    /** 【第32轮修160】Unsafe 句柄（懒初始化一次；失败 → 自动降级）。 */
    static final class UnsafeHolder {
        static final Object U;
        static final java.lang.reflect.Method GET_OBJECT;
        static final long OFF;
        static {
            Object u = null;
            java.lang.reflect.Method g = null;
            long off = -1L;
            // 【修416】与 UnsafeKit 同一纪律：两个名字都只做**字符串反射**（不写直接调用点），
            //   且优先 jdk.internal.misc（JDK9+ 就在 java.base 里）。
            String[] cands = {"jdk.internal.misc.Unsafe", "sun.misc.Unsafe"};
            for (int i = 0; i < cands.length && u == null; i++) {
                try {
                    Class<?> uc = Class.forName(cands[i], false, UnsafeHolder.class.getClassLoader());
                    java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                    uf.setAccessible(true);
                    Object cand = uf.get(null);
                    if (cand == null) {
                        continue;
                    }
                    u = cand;
                    java.lang.reflect.Method ofm = uc.getMethod("objectFieldOffset",
                            java.lang.reflect.Field.class);
                    off = ((Number) ofm.invoke(u, Throwable.class.getDeclaredField("stackTrace")))
                            .longValue();
                    g = uc.getMethod("getObject", Object.class, long.class);
                } catch (Throwable ignored) {
                    u = null;
                }
            }
            U = u;
            GET_OBJECT = g;
            OFF = off;
        }
    }
    public static boolean fromThirdParty(StackTraceElement[] stack) {
        if (stack == null || stack.length == 0) {
            return false;
        }
        // 【修662】盟友帧按"可信中间层"跳过，但只跳过该帧，不因深层栈里出现盟友就放行整次调用：
        //   后者会让任何攻击者只要在栈里夹一帧友军就绕过防线。判定必须基于近端真实调用者。
        try {
            int i = 0;
            while (i < stack.length) {
                StackTraceElement f = stack[i];
                if (f == null) {
                    i++;
                    continue;
                }
                String c = f.getClassName();
                if (c == null || c.startsWith("java.lang.Thread")) {
                    i++;
                    continue;
                }
                if (AllyMods.isAlly(c)) {
                    i++;
                    continue;   // 【修662】直接调用者若是盟友，跳过它；仍继续检查更深层的真实第三方帧
                }
                if (c.startsWith("com.terminalbane.")) {
                    // 【第32轮修160】自己人放行；但“霸占我命名空间”的冒牌货（注册表=mods）→ 从这里开始当对手
                    Boolean om = moddedOrNull(normalize(c));
                    if (om != null && om.booleanValue()) {
                        break;
                    }
                    i++;
                    continue;
                }
                break;
            }
            int checked = 0;
            for (int j = i; j < stack.length && checked < 8; j++, checked++) {
                StackTraceElement f = stack[j];
                if (f == null) {
                    continue;
                }
                String c = f.getClassName();
                String m = f.getMethodName();
                if (c == null) {
                    continue;
                }
                if (c.startsWith("com.terminalbane.")) {
                    Boolean om = moddedOrNull(normalize(c));
                    if (om != null && om.booleanValue()) {
                        return true;
                    }
                    continue;
                }
                // 【修662】只跳过当前盟友调用帧，不对更深层栈作全局放行；否则恶意调用链可夹一帧友军绕过防线。
                if (AllyMods.isAlly(c)) {
                    continue;
                }
                // 【第32轮修160】“原版命名空间”不再免死：命中 mods 注册表（含藏进 net.minecraft.* 的）→ 按第三方拦
                Boolean modded = moddedOrNull(normalize(c));
                if (modded != null && modded.booleanValue()) {
                    return true;
                }
                if (!isVanillaOrFramework(c)) {
                    return true;
                }
                // 真·原版在驱动位移（走路/飞行/下落/传送落地）→ 放行（冒名 move 的对手上面已被拦掉）
                if (isMovementDriver(m)) {
                    return false;
                }
            }
            return false;
        } catch (Throwable t) {
            return false; // 判定失败 → 一律放行（宁可漏拦，不可误伤位移）
        }
    }
    // ---------------- 【第32轮修160】modded 类注册表（反“原版命名空间旁路”） ----------------
    private static volatile java.lang.reflect.Method ORACLE;
    private static volatile long ORACLE_NEXT_TRY;
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> ORACLE_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    /** 问 agent：这个类是不是从 mods 目录装载的（含“躲进原版命名空间”的对手）。null = 问不到（按老判据）。 */
    private static Boolean moddedOrNull(String dotLower) {
        if (dotLower == null) {
            return null;
        }
        Boolean c = ORACLE_CACHE.get(dotLower);
        if (c != null) {
            return c;
        }
        try {
            java.lang.reflect.Method m = ORACLE;
            long now = System.currentTimeMillis();
            if (m == null) {
                if (now < ORACLE_NEXT_TRY) {
                    return null;
                }
                try {
                    Class<?> bt = Class.forName("com.terminalbane.agent.BaneTransformer", false,
                            ClassLoader.getSystemClassLoader());
                    m = bt.getMethod("isModdedClass", String.class);
                    ORACLE = m;
                } catch (Throwable t) {
                    ORACLE_NEXT_TRY = now + 60000L;
                    return null;
                }
            }
            Object r = m.invoke(null, dotLower);
            if (r instanceof Boolean) {
                Boolean bb = (Boolean) r;
                if (ORACLE_CACHE.size() < 20000) {
                    ORACLE_CACHE.put(dotLower, bb);
                }
                return bb;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
    /** 【修30】原版的"位移驱动"方法名（SEL/被混淆名都列）。 */
    public static boolean isMovementDriver(String method) {
        if (method == null) {
            return false;
        }
        return "move".equals(method) || "m_6478_".equals(method)
                || "travel".equals(method) || "m_7023_".equals(method)
                || "m_21074_".equals(method)
                || "moveTo".equals(method) || "m_7678_".equals(method)
                || "push".equals(method) || "m_5997_".equals(method)
                || "lerpMotion".equals(method) || "m_6001_".equals(method);
    }

    /** 【通用】是否属于「原版 / Forge / JDK / 框架 / 我们」（= 非第三方）。 */
    public static boolean isVanillaOrFramework(String className) {
        if (className == null) {
            return true;
        }
        String c = normalize(className);
        // 【修662】盟友 mod：用户点名"别拦它" ⇒ 与"原版/框架"同等对待（所有来源判据一起放行）。
        //   放在最前面是刻意的：盟友的类可能藏在任何命名空间下，按名字前缀判断永远会有漏网。
        if (AllyMods.isAlly(c)) {
            return true;
        }
        return c.startsWith("net.minecraft.")
                || c.startsWith("net.minecraftforge.")
                || c.startsWith("com.mojang.")
                || c.startsWith("cpw.mods.")
                || c.startsWith("org.spongepowered.")
                || c.startsWith("java.")
                || c.startsWith("javax.")
                || c.startsWith("jdk.")
                || c.startsWith("sun.")
                || c.startsWith("com.sun.")
                || c.startsWith("com.google.")
                || c.startsWith("org.slf4j.")
                || c.startsWith("org.apache.")
                || c.startsWith("it.unimi.")
                || c.startsWith("io.netty.")
                || c.startsWith("org.lwjgl.")
                || c.startsWith("org.jetbrains.")
                || c.startsWith("kotlin.")
                || c.startsWith("com.terminalbane.");
    }

    /** 【修626-CS27】归一化结果缓存（有界）。为什么需要：{@link #fromThirdParty} 会**对栈里每一帧**调本方法，
     *  原实现每次都 `replace('/','.') + toLowerCase()` ⇒ 每次抓栈产生几十个临时 String。
     *  帧热点实证（2026-10-13 09:36 窗口）：`BaneModRegistry#normalize ← StringLatin1#toLowerCase` 占服务端 4.0%。 */
    private static final java.util.Map<String, String> NORM_CACHE = new java.util.concurrent.ConcurrentHashMap<String, String>();
    private static final int NORM_MAX = 8192;

    /** 前缀判定用的小写斜杠形式（兼容点号）。 */
    public static String normalize(String className) {
        if (className == null) {
            return "";
        }
        if (isAlreadyNormalized(className)) {
            return className;   // 零分配快路径：已是"小写 + 无斜杠"（绝大多数 SRG/原版类名）
        }
        String hit = NORM_CACHE.get(className);
        if (hit != null) {
            return hit;
        }
        String out = className.replace('/', '.').toLowerCase(Locale.ROOT);
        if (NORM_CACHE.size() > NORM_MAX) {
            NORM_CACHE.clear();   // 有界：类名域有限，超限直接清空（避免无界增长）
        }
        NORM_CACHE.put(className, out);
        return out;
    }

    /** 是否已经满足归一化形态（点号 + 全小写），无需分配。 */
    private static boolean isAlreadyNormalized(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '/') {
                return false;
            }
            if (ch >= 'A' && ch <= 'Z') {
                return false;
            }
        }
        return true;
    }
}