package com.terminalbane.agent;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AQ · 2026-10-11】**D：封印前静态校验**（治"接触即同归于尽"）。
 *
 * <p><b>要治的病</b>：对手最阴的一招是"**你一碰我，游戏就崩**"——历史实证（2026-10-11 02:32）
 * 对方的合成类 `__EntityPurge_onBlockBreakDig_BreakEvent` 让 JVM 抛 `VerifyError` 直接把游戏带走。
 * 我们此前的"退让"只是**自愿**退让（豁免/就绪闸），并不能阻止崩。
 *
 * <p><b>做法</b>：**改完字节先验证，再交出去**——把改写后的字节用一个**隔离类加载器**
 * `defineClass` 一次（**只定义、不初始化**，所以不会跑 `&lt;clinit&gt;`、不产生副作用）。
 * JVM 的**校验阶段**会在这里跑：过得了 ⇒ 照旧改写；过不了 ⇒ **当场放弃封印**（返回原字节），
 * 记一笔"封印被校验否决" ⇒ **游戏不会崩**，并改用**容器摘除 / 语义击杀**那条线处理它。
 *
 * <p>判失败一次的类会进"不可封"名单，之后**不再反复尝试**（省 CPU、也不再刷日志）。
 * 开关 {@code preSealVerify}（默认开）；台账 tag {@code verifyVeto}。
 */
final class PreSealVerify {

    public static final AtomicLong CHECKED = new AtomicLong();
    public static final AtomicLong VETOED = new AtomicLong();
    // ── 【CR85e · roadmap 4.3】时间/规模预算：校验是"整类逐方法强制解析"，
    //   一个超大类（或一堆自引用）会把加载线程拖住；预算到了就**放弃剩余校验并放行**
    //   （宁可漏验一个方法，也不让一次类加载卡住游戏），但必须记账，别变成"静默不验"。
    private static final long BUDGET_MS = 20L;
    private static final int MAX_METHODS = 2000;
    public static final AtomicLong BUDGET_SKIPPED = new AtomicLong();
    public static final AtomicLong METHODS_CAPPED = new AtomicLong();
    /** 校验过不了 ⇒ 不再尝试封印的类。 */
    private static final Set<String> UNSEALABLE = ConcurrentHashMap.newKeySet();
    private static volatile String lastNote = "无";

    private PreSealVerify() {
    }

    /** 这个类已知"封了会崩"。 */
    static boolean unsealable(String slash) {
        return slash != null && UNSEALABLE.contains(slash);
    }

    /**
     * 校验"改写后的字节"能不能被 JVM 接受。
     *
     * @return true = 可以用（或本功能关闭）；false = 必须放弃这次改写（否则可能崩游戏）
     */
    static boolean ok(AgentConfig cfg, ClassLoader loader, String slash, byte[] modified) {
        try {
            if (cfg == null || !cfg.preSealVerify || modified == null || slash == null) {
                return true;
            }
            if (UNSEALABLE.contains(slash)) {
                return false;
            }
            CHECKED.incrementAndGet();
            final String binName = slash.replace('/', '.');
            ClassLoader iso = new ClassLoader(loader == null ? PreSealVerify.class.getClassLoader() : loader) {
                @SuppressWarnings("unused")
                Class<?> define(String n, byte[] b) {
                    return defineClass(n, b, 0, b.length);
                }
            };
            // 【CR85z · 2026-10-24】★登记这个加载器是"我方造的副本"★。
            //   不登记就会重演实机那个坑：副本永久留在 getAllLoadedClasses() 里，
            //   被"按名字找类"的代码当成真的 ⇒ TCCL 被设成副本的加载器（parent=AppClassLoader）
            //   ⇒ 每局 14 条「Could not find parent …」。见 IsolationCopies 的类注释。
            IsolationCopies.register(iso);
            Class<?> cls;
            try {
                java.lang.reflect.Method m = iso.getClass().getDeclaredMethod("define", String.class, byte[].class);
                m.setAccessible(true);
                cls = (Class<?>) m.invoke(iso, binName, modified);
                IsolationCopies.note(iso, cls);
            } catch (java.lang.reflect.InvocationTargetException ite) {
                return judge(slash, ite.getCause() == null ? ite : ite.getCause());
            } catch (Throwable t) {
                return true;
            }
            // ★ JVM 校验是惰性的：defineClass 只做格式检查 ⇒ 强制链接（解析成员）才会跑校验。
            try {
                java.lang.reflect.Method[] ms = cls.getDeclaredMethods();
                int cap = ms.length > MAX_METHODS ? MAX_METHODS : ms.length;
                if (ms.length > MAX_METHODS) {
                    METHODS_CAPPED.incrementAndGet();
                }
                long t0 = System.nanoTime();
                for (int i = 0; i < cap; i++) {
                    // 每 16 个方法看一次表（nanoTime 便宜，但没必要每次都调）
                    if ((i & 15) == 0 && i > 0 && (System.nanoTime() - t0) / 1_000_000L >= BUDGET_MS) {
                        BUDGET_SKIPPED.incrementAndGet();
                        lastNote = slash.replace('/', '.') + "（预算跳过：>" + BUDGET_MS + "ms）";
                        return true; // 预算用尽 ⇒ 放行（保加载线程），已记账
                    }
                    java.lang.reflect.Method m2 = ms[i];
                    try {
                        // 用**精确签名**做一次成员解析 —— 实测这一步才会真正触发 JVM 校验
                        java.lang.invoke.MethodType mt = java.lang.invoke.MethodType.methodType(
                                m2.getReturnType(), m2.getParameterTypes());
                        if (java.lang.reflect.Modifier.isStatic(m2.getModifiers())) {
                            java.lang.invoke.MethodHandles.publicLookup().findStatic(cls, m2.getName(), mt);
                        } else {
                            java.lang.invoke.MethodHandles.publicLookup().findVirtual(cls, m2.getName(), mt);
                        }
                        // 【2026-10-21 · 评审 P1-1】★不再 break★：
                        //   JVM 校验按方法惰性触发；只解析第一个方法 = 后面的坏方法能漏过去。
                        //   这里逐个强制解析；只有“真·字节错误”才 veto，依赖解析失败继续。
                    } catch (Throwable t1) {
                        Throwable bad = firstBytecodeError(t1);
                        if (bad != null) {
                            return judge(slash, bad);
                        }
                    }
                }
            } catch (Throwable t) {
                // ★ 关键：VerifyError 可能从 getDeclaredMethods / 反射这一步就抛出来 ⇒ 这层也不能吞
                Throwable bad = firstBytecodeError(t);
                if (bad != null) {
                    return judge(slash, bad);
                }
            }
            return true;
        } catch (Throwable t) {
            Throwable bad = firstBytecodeError(t);
            return bad == null || judge(slash, bad);
        }
    }

    /** 沿 cause 链找"真·字节错误"（校验/格式类）；找不到返回 null（= 不是我们的错）。 */
    private static Throwable firstBytecodeError(Throwable t) {
        try {
            Throwable c = t;
            for (int i = 0; i < 8 && c != null; i++) {
                String n = c.getClass().getName();
                // 【审查 P1-9】`IncompatibleClassChangeError`（IllegalAccessError/NoSuchMethodError 等）
                //   **不能**当"字节错误"：隔离校验器以真实父加载器为 parent，自引用会解析到旧类 ⇒ 误报。
                //   只有 JVM 的格式/校验错误才否决。
                if (n.endsWith("VerifyError") || n.endsWith("ClassFormatError")
                        || n.endsWith("UnsupportedClassVersionError") || n.endsWith("GenericSignatureFormatError")) {
                    return c;
                }
                c = c.getCause();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 记一次否决并返回 false。 */
    private static boolean judge(String slash, Throwable cause) {
        try {
            Throwable bad = firstBytecodeError(cause);
            if (bad == null) {
                // 不是字节问题（多半是依赖解析不到）⇒ **不否决**（否则会误伤一堆正常的类）
                return true;
            }
            // 【审查 P1-9】黑名单必须**有界**：原来一次误判 = 本局永久禁封，且只增不减。
            if (UNSEALABLE.size() > 256) {
                java.util.Iterator<String> it = UNSEALABLE.iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            UNSEALABLE.add(slash);
            long n = VETOED.incrementAndGet();
            lastNote = slash.replace('/', '.') + "（" + bad.getClass().getSimpleName() + "）";
            AgentLog.warn("[修626-AQ 封印前校验] " + slash.replace('/', '.')
                    + " 封印后的字节**过不了 JVM 校验**（" + bad.getClass().getSimpleName() + ": "
                    + String.valueOf(bad.getMessage()).replace('\n', ' ') + "）"
                    + "⇒ **放弃封印（保游戏）**，改用容器摘除/语义击杀（第 " + n + " 个）");
            ActionLedger.record("verifyVeto", slash.replace('/', '.')
                    + "｜封印被校验否决（保游戏）｜" + bad.getClass().getSimpleName());
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 【修1050】审查 P1-13：**首载结构自检**（不 defineClass，纯字节解析）。
     *
     * <p>为什么需要：{@link #ok} 只在 {@code classBeingRedefined != null} 时跑（首次定义期间做隔离
     * defineClass 会触发 "duplicate class definition" 崩启动）。而**绝大多数封印发生在首载** ⇒
     * 坏字节直接进 defineClass ⇒ {@code VerifyError} 崩，且没有回退。
     *
     * <p>这里只做"结构自洽"：魔数 / 常量池 tag 与长度 / 成员表 / 属性表 能否严格走完。
     * 成本是 O(文件长度) 的一次线性扫描（无分配、无类加载），足够挡住"改写把 CP 或方法表写坏"这类事故。
     */
    static boolean structureSane(byte[] b) {
        try {
            if (b == null || b.length < 24) {
                return false;
            }
            if ((b[0] & 0xFF) != 0xCA || (b[1] & 0xFF) != 0xFE
                    || (b[2] & 0xFF) != 0xBA || (b[3] & 0xFF) != 0xBE) {
                return false;
            }
            int p = 8;
            int cpCount = u2s(b, p);
            p += 2;
            if (cpCount <= 1 || cpCount > 65535) {
                return false;
            }
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p] & 0xFF;
                p++;
                switch (tag) {
                    case 1: {                       // Utf8
                        int len = u2s(b, p);
                        p += 2 + len;
                        break;
                    }
                    case 3: case 4:                 // Integer / Float
                    case 9: case 10: case 11: case 12:  // refs / NameAndType
                    case 17: case 18:               // Dynamic / InvokeDynamic
                        p += 4;
                        break;
                    case 5: case 6:                 // Long / Double（占两个槽）
                        p += 8;
                        i++;
                        break;
                    case 7: case 8: case 16: case 19: case 20:   // Class/String/MethodType/Module/Package
                        p += 2;
                        break;
                    case 15:                        // MethodHandle
                        p += 3;
                        break;
                    default:
                        return false;
                }
                if (p < 0 || p > b.length) {
                    return false;
                }
            }
            p += 6;                              // access_flags / this_class / super_class
            int ifCount = u2s(b, p);
            p += 2 + ifCount * 2;
            p = skipMembers(b, p);               // fields
            p = skipMembers(b, p);               // methods
            if (p < 0) {
                return false;
            }
            int aCount = u2s(b, p);
            p += 2;
            for (int i = 0; i < aCount; i++) {
                p += 2;                          // name_index
                int len = u4s(b, p);
                p += 4 + len;
                if (p < 0 || p > b.length) {
                    return false;
                }
            }
            return p == b.length;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 跳过 fields/methods 表（每项 6 字节 + 属性表）。返回新位置；越界返回 -1。 */
    private static int skipMembers(byte[] b, int p) {
        try {
            int n = u2s(b, p);
            p += 2;
            for (int i = 0; i < n; i++) {
                p += 6;
                int ac = u2s(b, p);
                p += 2;
                for (int k = 0; k < ac; k++) {
                    p += 2;
                    int len = u4s(b, p);
                    p += 4 + len;
                    if (p < 0 || p > b.length) {
                        return -1;
                    }
                }
            }
            return p;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int u2s(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    private static int u4s(byte[] b, int i) {
        return ((b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16) | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    static String summary() {
        return "封印前校验=否决" + VETOED.get() + "/查" + CHECKED.get()
                + "（预算跳过=" + BUDGET_SKIPPED.get() + " 方法上限截断=" + METHODS_CAPPED.get()
                + "，最近：" + lastNote + "）";
    }
}
