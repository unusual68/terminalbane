package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 【20261225 · 隐藏类自救核心】可见 starter：
 * <ol>
 *   <li>从 agent jar 的加密载荷（{@code com/terminalbane/enc/e*.enc}）里按 idx 解密、按类名找出
 *       {@code HiddenSelfCore} 的密文（调试包 {@code TB_PLAIN_PAYLOAD=1} 时回退读明文资源）；</li>
 *   <li>用 {@code Lookup.defineHiddenClass}（反射调用，--release 8 编译）定义成隐藏类；</li>
 *   <li>反射 {@code init(inst, critical, capture)}、反射实例化 Runnable、起低优先级 daemon 线程
 *       （线程名故意不用 tb-/terminalbane 前缀，避免被按名扫杀）；</li>
 *   <li>保留 hiddenClass / 实例 / 线程的强引用；{@link #start} 幂等、全程吞异常。</li>
 * </ol>
 *
 * <p>本类是普通可见类（用于拿同包 Lookup 与加载资源）；真正的监控/自愈逻辑全在隐藏类
 * {@code HiddenSelfCore} 里，且它在 jar 里只以密文存在（e4.enc，不在 {@link EncPayload#install()} 的
 * 正常定义列表里 —— 绝不能被普通 defineClass 定义，否则暴露成可见类）。
 */
public final class HiddenSelfGuard {

    /** 与 agent/build/enc_payload.py、EncPayload.java 相同的 KEY/算法（只用于解开载荷找类）。 */
    private static final byte[] KEY = {
            (byte) 0x5D, (byte) 0xA3, (byte) 0x17, (byte) 0xE9,
            (byte) 0x6B, (byte) 0x2F, (byte) 0xC4, (byte) 0x8E,
            (byte) 0x39, (byte) 0xF1, (byte) 0x74, (byte) 0xA8,
            (byte) 0x0E, (byte) 0xB6, (byte) 0xD2, (byte) 0x4C
    };

    /** 载荷里要匹配的类名（常量池 ASCII）。 */
    private static final String NEEDLE = "com/terminalbane/agent/HiddenSelfCore";

    private static volatile boolean attempted = false;
    private static volatile boolean started = false;
    private static volatile Class<?> hiddenClass;
    private static volatile Object hiddenInstance;
    private static volatile Thread hiddenThread;
    private static volatile String lastNote = "未启动";
    private static volatile Method summaryMethod;
    private static volatile Method checkMethod;
    private static volatile Method monitoredMethod;

    private HiddenSelfGuard() {
    }

    /**
     * 启动隐藏自救核心（幂等；任何失败都返回 false，不影响 agent）。
     *
     * @param inst     Instrumentation（必须支持 retransform）
     * @param critical 需要每轮核对/重挂的关键 CFT（主外壳、重转换桥、血闸；null 项忽略）
     * @param capture  捕获 CFT（{@link HiddenSelfCapture}；必须在主外壳之前注册好，缺失则尝试补挂）
     * @return true = 隐藏类已定义且后台线程已启动
     */
    public static synchronized boolean start(Instrumentation inst, ClassFileTransformer[] critical,
                                             ClassFileTransformer capture) {
        if (attempted) {
            return started;
        }
        attempted = true;
        try {
            String off = System.getProperty("tb.hiddenSelf");
            if (off != null && ("0".equals(off) || "false".equalsIgnoreCase(off))) {
                lastNote = "已禁用(-Dtb.hiddenSelf=0)";
                AgentLog.info("[隐藏类·自救核心] " + lastNote);
                return false;
            }
            if (inst == null) {
                lastNote = "Instrumentation=null";
                return false;
            }
            if (!inst.isRetransformClassesSupported()) {
                lastNote = "JVM 不支持 retransform";
                return false;
            }
            if (capture == null) {
                lastNote = "捕获 CFT=null";
                AgentLog.warn("[隐藏类·自救核心] 启动跳过：" + lastNote);
                return false;
            }
            // 捕获 CFT 缺失时兜底补挂（TBAgent 正常路径会先于主外壳注册好）。
            try {
                if (!TransformerEvictor.contains(inst, capture)) {
                    inst.addTransformer(capture, true);
                    AgentLog.info("[隐藏类·自救核心] 捕获 CFT 启动时补挂（正常路径应由 TBAgent 先于主外壳注册）");
                }
            } catch (Throwable t) {
                lastNote = "捕获 CFT 注册失败";
                AgentLog.warn("[隐藏类·自救核心] 启动失败（捕获 CFT 注册失败）：" + t);
                return false;
            }
            byte[] bytes = findPayload();
            if (bytes == null) {
                lastNote = "未找到 HiddenSelfCore 密文/明文载荷";
                AgentLog.warn("[隐藏类·自救核心] 启动跳过：" + lastNote);
                return false;
            }
            Class<?> hc = defineHidden(bytes);
            if (hc == null) {
                lastNote = "defineHiddenClass 失败（JVM 不支持或载荷非法）";
                AgentLog.warn("[隐藏类·自救核心] 启动跳过：" + lastNote);
                return false;
            }
            if (!isHidden(hc)) {
                lastNote = "定义后 isHidden=false（不稳定，放弃）";
                AgentLog.warn("[隐藏类·自救核心] 启动跳过：" + lastNote);
                return false;
            }
            Method init = hc.getDeclaredMethod("init", Instrumentation.class,
                    ClassFileTransformer[].class, ClassFileTransformer.class);
            init.setAccessible(true);
            init.invoke(null, new Object[]{inst, critical, capture});
            Constructor<?> ctor = hc.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object instance = ctor.newInstance();
            if (!(instance instanceof Runnable)) {
                lastNote = "实例不是 Runnable";
                AgentLog.warn("[隐藏类·自救核心] 启动跳过：" + lastNote);
                return false;
            }
            summaryMethod = hc.getDeclaredMethod("summary");
            summaryMethod.setAccessible(true);
            checkMethod = hc.getDeclaredMethod("checkNow");
            checkMethod.setAccessible(true);
            monitoredMethod = hc.getDeclaredMethod("monitoredNames");
            monitoredMethod.setAccessible(true);
            Thread t = new Thread((Runnable) instance, threadName());
            t.setDaemon(true);
            try {
                t.setPriority(Thread.MIN_PRIORITY);
            } catch (Throwable ignored) {
                // 允许：优先级设置失败不影响启动
            }
            hiddenClass = hc;
            hiddenInstance = instance;
            hiddenThread = t;
            t.start();
            started = true;
            lastNote = "已启动";
            AgentLog.info("[隐藏类·自救核心] 已启动：隐藏类=" + hc.getName()
                    + "（isHidden=true；Class.forName 按名查不到）｜线程=" + t.getName()
                    + "（daemon/低优先级）｜关键CFT=" + countCritical(critical) + " 个 + 捕获 CFT");
            return true;
        } catch (Throwable t) {
            Throwable cause = unwrap(t);
            lastNote = "启动异常：" + cause.getClass().getSimpleName();
            AgentLog.warn("[隐藏类·自救核心] 启动失败（不影响 agent）：" + cause);
            return false;
        }
    }

    /** 强制立即跑一轮（测试/诊断用；生产由隐藏线程每约 20s 自动跑）。 */
    public static boolean checkNow() {
        Method m = checkMethod;
        if (m == null) {
            return false;
        }
        try {
            Object r = m.invoke(null);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            return false;
        }
    }

    /** stats 行用的一行摘要（隐藏核心未启动时安全返回原因）。 */
    public static String summary() {
        try {
            if (!started) {
                return "未启动(" + lastNote + ")";
            }
            Method m = summaryMethod;
            if (m == null) {
                return "线程=" + (threadAlive() ? "活" : "停") + "｜核心未就绪";
            }
            Object r = m.invoke(null);
            return "线程=" + (threadAlive() ? "活" : "停")
                    + " 隐藏=" + (isHiddenNow() ? "是" : "否")
                    + "｜" + String.valueOf(r);
        } catch (Throwable t) {
            return "读取失败:" + t.getClass().getSimpleName();
        }
    }

    /** 当前已监控类名（逗号分隔；未启动/失败返回空串；测试与诊断用）。 */
    public static String monitoredNames() {
        Method m = monitoredMethod;
        if (m == null) {
            return "";
        }
        try {
            Object r = m.invoke(null);
            return r == null ? "" : String.valueOf(r);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 隐藏类的实际名字（形如 pkg.Cls/0x…；未启动返回空串）。 */
    public static String hiddenName() {
        Class<?> c = hiddenClass;
        return c == null ? "" : c.getName();
    }

    /** 隐藏类当前是否仍被 JVM 标记为 hidden。 */
    public static boolean isHiddenNow() {
        Class<?> c = hiddenClass;
        return c != null && isHidden(c);
    }

    /** 隐藏核心线程是否活着。 */
    public static boolean threadAlive() {
        Thread t = hiddenThread;
        return t != null && t.isAlive();
    }

    // ── 载荷查找 / 解密 ─────────────────────────────────────────────────────

    /**
     * 扫 e0.enc..e31.enc：按 idx 解密，校验 CAFEBABE，按类名 ASCII 匹配 HiddenSelfCore；
     * 都找不到时回退明文资源（仅 TB_PLAIN_PAYLOAD=1 调试包会有）。
     */
    private static byte[] findPayload() {
        for (int idx = 0; idx < 32; idx++) {
            try {
                byte[] enc = resourceBytes("/com/terminalbane/enc/e" + idx + ".enc");
                if (enc == null || enc.length < 32) {
                    continue;
                }
                byte[] dec = decrypt(enc, idx);
                if (!isClass(dec)) {
                    continue;
                }
                if (indexOf(dec, NEEDLE) >= 0) {
                    AgentLog.detail("hiddenSelf", "[隐藏类·自救核心] 载荷=e" + idx + ".enc（解密后 " + dec.length + " B）");
                    return dec;
                }
            } catch (Throwable ignored) {
                // 允许：单个载荷坏了继续扫下一个
            }
        }
        try {
            byte[] plain = resourceBytes("/com/terminalbane/agent/HiddenSelfCore.class");
            if (isClass(plain)) {
                AgentLog.detail("hiddenSelf", "[隐藏类·自救核心] 载荷=明文资源（调试包）");
                return plain;
            }
        } catch (Throwable ignored) {
            // 允许
        }
        return null;
    }

    private static byte[] decrypt(byte[] enc, int idx) {
        byte[] out = new byte[enc.length];
        int mask = (idx * 0x3B + 0xA5) & 0xFF;
        for (int i = 0; i < enc.length; i++) {
            out[i] = (byte) (enc[i] ^ KEY[(i + idx * 7) % KEY.length] ^ mask);
        }
        return out;
    }

    private static byte[] resourceBytes(String path) {
        InputStream in = null;
        try {
            in = HiddenSelfGuard.class.getResourceAsStream(path);
            if (in == null) {
                ClassLoader cl = HiddenSelfGuard.class.getClassLoader();
                if (cl != null) {
                    in = cl.getResourceAsStream(path.startsWith("/") ? path.substring(1) : path);
                }
            }
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 16 * 1024 * 1024) {
                    return null;
                }
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    // 允许
                }
            }
        }
    }

    private static boolean isClass(byte[] b) {
        return b != null && b.length >= 8
                && (b[0] & 0xFF) == 0xCA && (b[1] & 0xFF) == 0xFE
                && (b[2] & 0xFF) == 0xBA && (b[3] & 0xFF) == 0xBE;
    }

    private static int indexOf(byte[] hay, String ascii) {
        try {
            byte[] nd = ascii.getBytes("UTF-8");
            if (hay == null || nd.length == 0 || hay.length < nd.length) {
                return -1;
            }
            outer:
            for (int i = 0; i + nd.length <= hay.length; i++) {
                for (int j = 0; j < nd.length; j++) {
                    if (hay[i + j] != nd[j]) {
                        continue outer;
                    }
                }
                return i;
            }
        } catch (Throwable ignored) {
            // 允许
        }
        return -1;
    }

    // ── 定义隐藏类 ─────────────────────────────────────────────────────────

    private static Class<?> defineHidden(byte[] bytes) {
        try {
            Method def = findDefineHiddenClass();
            if (def == null) {
                return null;
            }
            Class<?> optType = def.getParameterTypes()[2].getComponentType();
            Object options = Array.newInstance(optType, 0);
            Object lookup = def.invoke(MethodHandles.lookup(), new Object[]{bytes, Boolean.TRUE, options});
            if (lookup == null) {
                return null;
            }
            Object hc = lookup.getClass().getMethod("lookupClass").invoke(lookup);
            return hc instanceof Class ? (Class<?>) hc : null;
        } catch (Throwable t) {
            AgentLog.detail("hiddenSelf", "[隐藏类·自救核心] defineHiddenClass 异常：" + unwrap(t));
            return null;
        }
    }

    /** 反射找 {@code Lookup.defineHiddenClass(byte[], boolean, ClassOption[])}（--release 8 编译期无此 API）。 */
    private static Method findDefineHiddenClass() {
        try {
            Method[] ms = MethodHandles.Lookup.class.getMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (!"defineHiddenClass".equals(m.getName())) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && p[0] == byte[].class && p[1] == boolean.class && p[2].isArray()) {
                    return m;
                }
            }
        } catch (Throwable ignored) {
            // 反射被限制 ⇒ 视为不可用
        }
        return null;
    }

    private static boolean isHidden(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            Method m = Class.class.getMethod("isHidden");
            return Boolean.TRUE.equals(m.invoke(c));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int countCritical(ClassFileTransformer[] critical) {
        int n = 0;
        if (critical != null) {
            for (int i = 0; i < critical.length; i++) {
                if (critical[i] != null) {
                    n++;
                }
            }
        }
        return n;
    }

    /** 低调线程名：不用 tb-/terminalbane 前缀（避免被按名扫线程的对手优先清杀）。 */
    private static String threadName() {
        long n = System.nanoTime();
        int a = 1 + (int) ((n >>> 3) & 7L);
        int b = 0x100 + (int) ((n >>> 11) & 0xFFFL);
        return "pool-" + a + "-thread-" + Integer.toHexString(b);
    }

    private static Throwable unwrap(Throwable t) {
        if (t instanceof InvocationTargetException && ((InvocationTargetException) t).getCause() != null) {
            return ((InvocationTargetException) t).getCause();
        }
        return t == null ? new RuntimeException("null") : t;
    }
}
