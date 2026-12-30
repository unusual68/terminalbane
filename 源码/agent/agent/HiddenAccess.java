package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】隐藏类（{@code Lookup.defineHiddenClass} / {@code defineClass0} 产物）**可改写基础设施**。
 *
 * <p><b>为什么需要</b>：JDK17 的 JVMTI 拒绝 retransform 隐藏类
 * （{@code VM_RedefineClasses::is_modifiable_class} 检查 {@code InstanceKlass::is_hidden()}），
 * 而且隐藏类**首载不走 CFLH**（{@code KlassFactory::create_from_stream} 里 {@code if (!cl_info.is_hidden())}
 * 才触发 check_class_file_load_hook）。所以对手（如 某实体模组）用隐藏类包实体时，
 * structuralTargets / 全返回 / 剥覆写都打不到它。
 *
 * <p><b>路线</b>：native 侧清 {@code Klass::_access_flags} 的 {@code JVM_ACC_IS_HIDDEN_CLASS}(0x04000000) 位
 * ⇒ {@code Class.isHidden()} 立刻 false、{@code Instrumentation.isModifiableClass} 变 true
 * ⇒ 走标准 {@code retransformClasses}（CFLH 回调 name 形如 {@code pkg/Cls+0x…}，
 * {@code Class.getName()} 形如 {@code pkg.Cls/0x…} 或重转换后 {@code pkg.Cls+0x…}）。
 *
 * <p><b>名字归一化</b>：所有判据（structuralTargets / sealClasses / sealTargets / AllReturnAuto / 台账）
 * 一律按**基类名**（{@code pkg/Cls} 或 {@code pkg.Cls}）匹配；{@code /0x}、{@code +0x}、{@code .0x}
 * 三种后缀都认。基类名不参与 native 钉住（避免隐藏类字节被钉到同名真类上）。
 *
 * <p>全部方法吞异常；native 未加载/失败时安全降级（unhide 返回 false，不抛）。
 */
final class HiddenAccess {

    private static final AtomicLong NORMALIZED = new AtomicLong();
    private static final AtomicLong UNHIDE_TRIED = new AtomicLong();
    private static final AtomicLong UNHIDE_OK = new AtomicLong();
    private static final AtomicLong UNHIDE_FAIL = new AtomicLong();
    private static final AtomicLong RETRANSFORM_OK = new AtomicLong();
    private static final AtomicLong RETRANSFORM_FAIL = new AtomicLong();
    private static final AtomicLong PD_FALLBACK = new AtomicLong();
    /** 【20261227 P0】生成隐藏类（JDK lambda / __ 包装器）被硬守卫拒绝的次数。 */
    private static final AtomicLong LAMBDA_SKIP = new AtomicLong();

    /** Java 8 无 Class.isHidden() 时的降级记录（JDK17 走反射，不依赖此表）。 */
    private static final Set<Class<?>> UNHIDDEN =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Class<?>, Boolean>()));

    private static volatile Method isHiddenMethod;
    private static volatile boolean isHiddenLooked;

    /** 隐藏类重转换上下文（BaneTransformer 入口设置）：避免把隐藏类字节记进同名真类的基线/封印台账。 */
    private static final ThreadLocal<int[]> HIDDEN_CTX = new ThreadLocal<int[]>();

    /** 【20261225】同一隐藏类双通道 CFLH 去重：WeakHashMap 按 Class 身份记最近一次 (原隐藏名+配置签名) 与时间。 */
    private static final java.util.Map<Class<?>, String> LAST_HIDDEN_KEY =
            Collections.synchronizedMap(new WeakHashMap<Class<?>, String>());
    private static final java.util.Map<Class<?>, long[]> LAST_HIDDEN_AT =
            Collections.synchronizedMap(new WeakHashMap<Class<?>, long[]>());
    private static final AtomicLong DEDUP_SKIPPED = new AtomicLong();

    private HiddenAccess() {
    }

    // ------------------------------------------------------------------ 名字归一化

    /** 是否是隐藏类形态名字（斜杠 CFLH 名 {@code pkg/Cls+0x…}、Class.getName {@code pkg.Cls/0x…}/{@code +0x…}）。 */
    static boolean isHiddenName(String name) {
        try {
            return name != null && hiddenSuffixAt(name) > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 去掉隐藏后缀（保留点号/斜杠原样）；非隐藏名原样返回。 */
    static String stripHiddenSuffix(String name) {
        try {
            int i = hiddenSuffixAt(name);
            return i > 0 ? name.substring(0, i) : name;
        } catch (Throwable t) {
            return name;
        }
    }

    /** 隐藏后缀位置（{@code /0x} / {@code +0x} / {@code .0x} 最早出现处）；没有返回 -1。 */
    private static int hiddenSuffixAt(String name) {
        if (name == null) {
            return -1;
        }
        int best = -1;
        int i = name.indexOf("/0x");
        if (i > 0) {
            best = i;
        }
        int j = name.indexOf("+0x");
        if (j > 0 && (best < 0 || j < best)) {
            best = j;
        }
        int k = name.indexOf(".0x");
        if (k > 0 && (best < 0 || k < best)) {
            best = k;
        }
        return best;
    }

    /**
     * 归一化为**基类斜杠名**：{@code pkg.Cls/0x…} / {@code pkg/Cls+0x…} ⇒ {@code pkg/Cls}。
     * 非隐藏名：点号转斜杠（与普通类内部名一致）。
     */
    static String toSlashBase(String name) {
        try {
            if (name == null) {
                return null;
            }
            int i = hiddenSuffixAt(name);
            String base = i > 0 ? name.substring(0, i) : name;
            return base.replace('.', '/');
        } catch (Throwable t) {
            return name;
        }
    }

    /** 归一化为**基类点号名**（{@code Class.getName()} 形态）：{@code pkg.Cls/0x…} ⇒ {@code pkg.Cls}。 */
    static String toDotBase(String name) {
        try {
            if (name == null) {
                return null;
            }
            int i = hiddenSuffixAt(name);
            String base = i > 0 ? name.substring(0, i) : name;
            return base.replace('/', '.');
        } catch (Throwable t) {
            return name;
        }
    }

    /**
     * 隐藏的生成类（lambda 代理 / {@code __X_} 包装器）：全部返回禁止碰，也不在自动全返回里扫。
     * <p>【20261227 P0】扩到隐藏 lambda 的常见命名形态：{@code $$Lambda}/{@code $$Lambda$}/{@code $Lambda$}
     * （大小写不敏感）。这些类一旦被 unhide+retransform，隐藏 lambda 的符号解析会失效 ⇒
     * {@code NoClassDefFoundError: …$$Lambda$…+0x…}（20:33 服务端崩溃实机）。
     */
    static boolean isGeneratedHidden(String slashBase) {
        try {
            if (slashBase == null) {
                return true;
            }
            String low = slashBase.toLowerCase(java.util.Locale.ROOT);
            // JDK lambda 代理：pkg.Cls$$Lambda$123（含 $$Lambda / $$Lambda$ / $$lambda$ 等形态）
            if (low.contains("$$lambda")) {
                return true;
            }
            // 其它 JVM/框架生成的 lambda 包装命名：pkg.Cls$Lambda$1 等
            if (low.contains("$lambda$")) {
                return true;
            }
            int s = slashBase.lastIndexOf('/');
            String simple = s < 0 ? slashBase : slashBase.substring(s + 1);
            return simple.startsWith("__");
        } catch (Throwable t) {
            return true;
        }
    }

    // ------------------------------------------------------------------ 实际隐藏判定

    /**
     * 这个 Class **现在**是否仍是隐藏类：JDK15+ 用反射 {@code Class.isHidden()}（最准）；
     * 老 JDK 没有该方法时退回"名字像隐藏 + 未被我们解锁过"。
     *
     * <p>注意与 {@link LoadedIndex#isHiddenClass(Class)} 的区别：后者是**名字判据**（历史命名），
     * 重转换后名字仍带 {@code /0x}/{@code +0x}，但隐藏位已被清 ⇒ 可以 retransform。
     */
    static boolean isHiddenNow(Class<?> c) {
        if (c == null) {
            return false;
        }
        try {
            Method m = isHiddenMethod();
            if (m != null) {
                Object r = m.invoke(c);
                return Boolean.TRUE.equals(r);
            }
        } catch (Throwable ignored) {
            /* 反射失败 ⇒ 走名字降级 */
        }
        String n;
        try {
            n = c.getName();
        } catch (Throwable t) {
            return false;
        }
        if (!isHiddenName(n)) {
            return false;
        }
        try {
            return !UNHIDDEN.contains(c);
        } catch (Throwable t) {
            return true;
        }
    }

    private static Method isHiddenMethod() {
        if (isHiddenLooked) {
            return isHiddenMethod;
        }
        synchronized (HiddenAccess.class) {
            if (!isHiddenLooked) {
                try {
                    Method m = Class.class.getMethod("isHidden");
                    isHiddenMethod = m;
                } catch (Throwable ignored) {
                    isHiddenMethod = null;
                }
                isHiddenLooked = true;
            }
        }
        return isHiddenMethod;
    }

    // ------------------------------------------------------------------ native 解锁 + 重转换

    /**
     * 清隐藏位（幂等）。返回 true = 该类现在已不是隐藏类（本来就不是 / 本次清零成功）。
     * native 未加载/失败时返回 false，不抛。
     */
    static boolean unhide(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            String n = c.getName();
            if (!isHiddenName(n)) {
                return false;   // 不是隐藏类名：不碰
            }
            // 【20261227 P0】生成隐藏类（JDK lambda / __ 包装器）硬守卫：**绝不清隐藏位**。
            //   实测 Unhide 后隐藏 lambda 的符号解析失效 ⇒ NoClassDefFoundError（20:33 服务端崩溃）。
            //   这是最后一道闸：不管调用方来自哪个 list / 哪条路径，都不解锁、不重转换。
            if (isGeneratedHidden(toSlashBase(n))) {
                LAMBDA_SKIP.incrementAndGet();
                AgentLog.throttled("hiddenLambdaSkip:" + n,
                        "[隐藏类解锁] 拒绝生成隐藏类（lambda/__ 包装器）：" + n
                                + " ⇒ 不解锁、不重转换（Unhide 后符号解析会失效）");
                return false;
            }
            if (!isHiddenNow(c)) {
                try {
                    UNHIDDEN.add(c);
                } catch (Throwable ignored) {
                }
                return true;
            }
            UNHIDE_TRIED.incrementAndGet();
            int r = 0;
            try {
                r = NativeBridge.unhideClass(c);
            } catch (Throwable t) {
                r = 0;
            }
            boolean nowHidden = isHiddenNow(c);
            if (!nowHidden) {
                try {
                    UNHIDDEN.add(c);
                } catch (Throwable ignored) {
                }
                UNHIDE_OK.incrementAndGet();
                AgentLog.throttled("hiddenUnhide:" + n, "[隐藏类解锁] " + n
                        + " ⇒ 已清隐藏位（nativeUnhideClass=" + r + "；isHidden 现为 false，可 retransform）");
                return true;
            }
            UNHIDE_FAIL.incrementAndGet();
            AgentLog.throttled("hiddenUnhideFail:" + n, "[隐藏类解锁] " + n
                    + " 解锁失败（nativeUnhideClass=" + r + "，isHidden 仍为 true；不是 agent 崩溃，跳过该隐藏类）");
            return false;
        } catch (Throwable t) {
            UNHIDE_FAIL.incrementAndGet();
            return false;
        }
    }

    /**
     * 先 native 清隐藏位，再检查可修改性并 retransform（自动规避隐藏类 JVMTI 拒绝）。
     * 异常全部接住并计数/节流日志，不崩。
     */
    static boolean unhideAndRetransform(Class<?> c, String why) {
        Instrumentation inst = null;
        try {
            inst = TBAgent.instRef();
        } catch (Throwable ignored) {
        }
        return unhideAndRetransform(c, inst, why);
    }

    static boolean unhideAndRetransform(Class<?> c, Instrumentation inst, String why) {
        if (c == null || inst == null) {
            return false;
        }
        // 【20261225】与 TBAgent 的 runAllReturnAuto/sealEmergencyRewrite/retrofitClassesByNames0 共用同一把锁：
        //   隐藏类的 unhide+retransform 不能与批量重转换并发（本机 harness 实测并发隐藏类重转换会触发
        //   glibc "double free or corruption" 崩溃）。锁是可重入的，同一线程内调用无死锁。
        synchronized (TBAgent.class) {
            return unhideAndRetransformLocked(c, inst, why);
        }
    }

    private static boolean unhideAndRetransformLocked(Class<?> c, Instrumentation inst, String why) {
        String name = "?";
        try {
            name = c.getName();
            // 【20261227 P0】生成隐藏类硬守卫（第二层）：不 unhide、不 retransform、不动 isHidden。
            if (isGeneratedHidden(toSlashBase(name))) {
                LAMBDA_SKIP.incrementAndGet();
                AgentLog.throttled("hiddenLambdaRtSkip:" + name,
                        "[隐藏类解锁] 拒绝生成隐藏类（lambda/__ 包装器）的 retransform：" + name
                                + "（why=" + why + "；Unhide 后符号解析会失效）");
                return false;
            }
            if (!unhide(c)) {
                AgentLog.throttled("hiddenRtSkip:" + name, "[隐藏类解锁] 跳过 retransform：" + name
                        + "（unhide 失败/不是隐藏类；why=" + why + "）");
                return false;
            }
            boolean mod = false;
            try {
                mod = inst.isModifiableClass(c);
            } catch (Throwable t) {
                mod = false;
            }
            if (!mod) {
                RETRANSFORM_FAIL.incrementAndGet();
                AgentLog.throttled("hiddenRtNotMod:" + name, "[隐藏类解锁] " + name
                        + " 解锁后 isModifiableClass 仍为 false（why=" + why + "）");
                return false;
            }
            if (!LoadedIndex.retransformAllowed(c)) {
                RETRANSFORM_FAIL.incrementAndGet();
                AgentLog.throttled("hiddenRtGate:" + name, "[隐藏类解锁] " + name
                        + " 解锁后被 LoadedIndex.retransformAllowed 拒绝（AppLoader 第三方/父类不可解析；why="
                        + why + "）");
                return false;
            }
            BaneTransformer.enterSelfTransform();
            try {
                inst.retransformClasses(c);
            } finally {
                BaneTransformer.exitSelfTransform();
            }
            RETRANSFORM_OK.incrementAndGet();
            AgentLog.throttled("hiddenRtOk:" + name, "[隐藏类解锁] 已 unhide+retransform：" + name
                    + "（why=" + why + "）");
            return true;
        } catch (Throwable t) {
            RETRANSFORM_FAIL.incrementAndGet();
            AgentLog.throttled("hiddenRtFail:" + name, "[隐藏类解锁] retransform 失败：" + name
                    + " ⇒ " + t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage())
                    + "（why=" + why + "；不循环重试）");
            return false;
        }
    }

    // ------------------------------------------------------------------ 来源回退

    private static ProtectionDomain safePd(Class<?> c) {
        try {
            return c == null ? null : c.getProtectionDomain();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 有效 ProtectionDomain：隐藏类自己的 CodeSource 可能为空/缺失 ⇒ 回退父类链 + 接口链
     * （与 ClassOrigin.fromMods 的 /mods 判据配合，让隐藏副本继承宿主模组来源）。
     * 仅在 primary/own 都拿不到 codeSource 时才走回退；不影响正常类。
     */
    static ProtectionDomain effectivePd(ProtectionDomain primary, Class<?> c) {
        try {
            if (primary != null && !ClassOrigin.codeSource(primary).isEmpty()) {
                return primary;
            }
            ProtectionDomain first = primary;
            if (c != null) {
                ProtectionDomain own = safePd(c);
                if (own != null) {
                    if (!ClassOrigin.codeSource(own).isEmpty()) {
                        return own;
                    }
                    if (first == null) {
                        first = own;
                    }
                }
                ProtectionDomain fb = chainPd(c);
                if (fb != null) {
                    PD_FALLBACK.incrementAndGet();
                    return fb;
                }
            }
            return first;
        } catch (Throwable t) {
            return primary;
        }
    }

    /** 沿父类链（上限 12 层）+ 每层直接接口找第一个带 codeSource 的 PD。只读，不触发类加载。 */
    private static ProtectionDomain chainPd(Class<?> c) {
        try {
            Class<?> k = c == null ? null : c.getSuperclass();
            for (int d = 0; k != null && d < 12; d++) {
                ProtectionDomain pd = safePd(k);
                if (pd != null && !ClassOrigin.codeSource(pd).isEmpty()) {
                    return pd;
                }
                ProtectionDomain ip = interfacePd(k, 0);
                if (ip != null) {
                    return ip;
                }
                k = k.getSuperclass();
            }
            return interfacePd(c, 0);
        } catch (Throwable t) {
            return null;
        }
    }

    private static ProtectionDomain interfacePd(Class<?> c, int depth) {
        if (c == null || depth > 4) {
            return null;
        }
        try {
            Class<?>[] itfs = c.getInterfaces();
            for (int i = 0; itfs != null && i < itfs.length; i++) {
                Class<?> it = itfs[i];
                ProtectionDomain pd = safePd(it);
                if (pd != null && !ClassOrigin.codeSource(pd).isEmpty()) {
                    return pd;
                }
                ProtectionDomain ip = interfacePd(it, depth + 1);
                if (ip != null) {
                    return ip;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 【20261225】隐藏类双通道 CFLH 去重：主隐藏外壳与 RetransformBridge 会在同一轮 retransform 里
     * 先后回调同一个 (原隐藏名, Class)。普通类有 30ms 出口窗口；隐藏类处理较重/顺序可变时窗口会错过，
     * 同一隐藏类被连续两次送进 BytecodeEditor（本机实测可触发 JVM "double free or corruption" 崩溃）。
     * 这里按 Class 身份 + 原隐藏名 + 配置签名（allReturnAuto/structuralTargets 摘要）在 500ms 内去重；
     * 配置变化（开/关全返回、增删结构目标）签名不同 ⇒ 不会被误吞。
     */
    static boolean hiddenDuplicate(String origName, Class<?> cbr, String sig) {
        try {
            if (origName == null || cbr == null) {
                return false;
            }
            String key = origName + "|" + (sig == null ? "" : sig);
            long now = System.nanoTime();
            synchronized (LAST_HIDDEN_KEY) {
                long[] at = LAST_HIDDEN_AT.get(cbr);
                String prev = LAST_HIDDEN_KEY.get(cbr);
                if (at != null && prev != null && prev.equals(key) && now - at[0] < 500000000L) {
                    DEDUP_SKIPPED.incrementAndGet();
                    return true;
                }
                LAST_HIDDEN_KEY.put(cbr, key);
                if (at == null) {
                    at = new long[]{0L};
                    LAST_HIDDEN_AT.put(cbr, at);
                }
                at[0] = now;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    // ------------------------------------------------------------------ 隐藏类重转换上下文

    static void enterHiddenTransform(String origName) {
        try {
            int[] d = HIDDEN_CTX.get();
            if (d == null) {
                d = new int[]{0};
                HIDDEN_CTX.set(d);
            }
            d[0]++;
            if (d[0] == 1) {
                NORMALIZED.incrementAndGet();
                if (origName != null) {
                    AgentLog.throttled("hiddenNorm:" + origName, "[隐藏类·可改] 重转换回调 name="
                            + origName + " ⇒ 归一化基类=" + toSlashBase(origName));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static void exitHiddenTransform() {
        try {
            int[] d = HIDDEN_CTX.get();
            if (d == null) {
                return;
            }
            d[0]--;
            if (d[0] <= 0) {
                HIDDEN_CTX.remove();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 当前线程是否正在处理隐藏类的重转换（用于跳过基线/封印台账/钉住，避免污染同名真类）。 */
    static boolean inHiddenTransform() {
        try {
            int[] d = HIDDEN_CTX.get();
            return d != null && d[0] > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 一行自证（stats 用）。 */
    static String summaryLine() {
        return "归一化=" + NORMALIZED.get()
                + "/解锁尝试=" + UNHIDE_TRIED.get() + "/成功=" + UNHIDE_OK.get() + "/失败=" + UNHIDE_FAIL.get()
                + "/重转换成功=" + RETRANSFORM_OK.get() + "/失败=" + RETRANSFORM_FAIL.get()
                + "/生成隐藏类跳过=" + LAMBDA_SKIP.get()
                + "/PD回退=" + PD_FALLBACK.get();
    }
}
