package com.terminalbane.agent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 【修1293】**native JVMTI 桥（agent 侧）** —— 借鉴通用做法 的
 * {@code JLTN + 外部 native 桥.dll}，但只做**只读观测**，不改任何字节。
 *
 * <p><b>为什么需要它</b>（纯 Java 做不到的三件事）：
 * <ol>
 *   <li>Java 的 {@code Instrumentation.addTransformer} 能被对手 {@code removeTransformer} 摘掉；
 *       原生 {@code ClassFileLoadHook} 不会（它挂在 jvmtiEnv 上）；</li>
 *   <li>隐藏类（{@code Lookup.defineHiddenClass}）的字节 Java 侧拿不到 —— 12-17 局日志里
 *       shenqi 一分钟造 576 个隐藏 lambda，我们连"它长什么样"都看不到；</li>
 *   <li>需要一个**不经过 Java 反射/Instrumentation** 的独立心跳，用来区分
 *       "Java transformer 被摘"和"整个 JVMTI 通道被废"。</li>
 * </ol>
 *
 * <p><b>安全边界（为什么它不会把游戏搞崩）</b>：
 * <ul>
 *   <li>.so 不改字节：回调里 {@code new_class_data} 恒 NULL，只观测；</li>
 *   <li>回调里**不调任何 JNI**（不做 FindClass/Call*），只写静态环形缓冲 ⇒ 没有类加载重入；</li>
 *   <li>.so 不依赖 libc（编译用 {@code -nostdlib -fno-builtin -mno-outline-atomics}），
 *       没有 DT_NEEDED，既能被 FCL 的 bionic 加载，也能被容器 JDK 加载；</li>
 *   <li>加载失败（Android 拒绝、文件不可读、JVMTI 能力加不上）一律 catch ⇒ 功能关闭，游戏照常。</li>
 * </ul>
 *
 * <p><b>落地位置</b>：.so 打进 agent jar 根（{@code /terminalbane-jvmti-aarch64.so}），
 * 运行期释放到私有目录（{@link StateDir}，Android 的 /sdcard 是 noexec，不能直接 dlopen），
 * 再 {@code System.load}。加载成功与否、回调次数、抓到多少隐藏类，都进 stats 文件。
 */
public final class NativeBridge {

    /**
     * 【修1293】加密载荷密钥（与 native/encrypt_so.py 顶部 KEY 一致）。
     * <p>把 .so 以 XOR 载荷打进 jar：对手 {@code unzip -p ... | strings} 看不到 JNI 符号名。
     * 这不是密码学，只是"提高阅读成本"；真正防篡改靠下面的 ELF magic 校验 + 长度校验。
     */
    private static final int[] KEY = {
            0x3B, 0x91, 0x6E, 0xC4, 0x27, 0xDA, 0x58, 0xF3,
            0x0C, 0x76, 0xB5, 0x4A, 0xE9, 0x13, 0x8D, 0x62};

    /** 抓到的类最多落盘多少个（防对手一分钟几百个类把盘写爆）。 */
    private static final int DUMP_MAX = 200;
    private static final int NAME_MAX = 192;
    private static final int DATA_MAX = 2048;
    private static final int TAIL_MAX = 32;
    private static final int META_LEN = 4;
    /** 【修1295】已钉类名 → 内容哈希（同内容不重复交给 native，省分配）。 */
    private static final java.util.Map<String, Integer> PIN_HASH =
            new java.util.concurrent.ConcurrentHashMap<String, Integer>();

    private static volatile boolean tried;
    private static volatile boolean loaded;
    private static volatile String detail = "未尝试";
    private static volatile long lastIdx;
    private static volatile int dumped;
    private static volatile int dropped;
    private static volatile boolean drainStarted;
    /** 【修1296】native 能力自检结果（通用做法JLTN 的 funcfixSelfTest：加载成功 ≠ 能力可用）。 */
    private static volatile String selfTest = "未跑";
    /** 【修1297】最近一次原生钩子存活探测结果。 */
    private static volatile String lastProbe = "未跑";
    /** 【P2-10/P2-12】native 看门/邮箱/jar 自证/隐藏类重传状态。 */
    private static volatile String jarProof = "未跑";
    private static volatile boolean proofStarted;
    private static volatile long hiddenRTried;
    private static volatile long hiddenROk;
    private static volatile long hiddenRFail;
    private static volatile long lastRepush;
    private static final java.util.Map<String, byte[]> PIN_BYTES =
            new java.util.concurrent.ConcurrentHashMap<String, byte[]>();
    /** 【修1297】首载探针类的序号（每次定义一枚全新的、名字不重复的类走 CFLH）。 */
    private static final java.util.concurrent.atomic.AtomicInteger PROBE_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 【修1294】已落盘的类名（retransform 会让同一个类重复上报，去重后才轮得到别的类）。 */
    private static final java.util.Set<String> DUMPED_NAMES =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    private NativeBridge() {
    }

    // ------------------------------------------------------------------ native

    private static native int nativeReady();

    private static native long nativeHookCalls();

    private static native long nativeHiddenSeen();

    private static native long nativeWatchedSeen();

    private static native long nativeSeq();

    private static native int nativeCaps();

    private static native int nativeReadRecord(long idx, byte[] nameOut, byte[] dataOut,
                                              byte[] tailOut, int[] meta);

    private static native int nativePin(byte[] name, byte[] bytes);

    private static native int nativeUnpin(byte[] name);

    private static native int nativeUnpinAll();

    private static native int nativePinned();

    private static native int nativePinHits();

    private static native int nativeRedefCalls();

    private static native int nativeRearm();

    private static native int nativeDisable();

    private static native int nativeRearms();

    private static native int nativeMailboxSend(int cmd, int arg);

    private static native long nativeMailboxSent();

    private static native long nativeMailboxDone();

    private static native long nativeWatchTicks();

    private static native int nativeWatchRearms();

    private static native int nativeWatchFails();

    private static native int nativeWatchStarted();

    private static native long nativeFileHash(byte[] path);

    /** 【20261225】清隐藏类 {@code Klass::_access_flags} 的 JVM_ACC_IS_HIDDEN_CLASS 位（仅位为 1 才清，返回 1）。 */
    private static native int nativeUnhideClass(Class<?> target);

    /** 【20261225】只读探针：返回目标 Class 的 _access_flags（失败/null 返回 -1）。 */
    private static native long nativeClassFlagsRead(Class<?> target);

    // ------------------------------------------------------------------ 加载

    /** 幂等加载；失败只记 detail，不影响任何 Java 侧功能。 */
    public static synchronized boolean ensureLoaded() {
        if (tried) {
            return loaded;
        }
        tried = true;
        try {
            File so = locateSo();
            if (so == null) {
                detail = "找不到 .so（jar 资源缺失且无外部文件）";
                return false;
            }
            System.load(so.getAbsolutePath());
            int ready = nativeReady();
            loaded = ready == 1;
            detail = loaded
                    ? ("ok｜caps=" + nativeCaps())
                    : "JNI_OnLoad 成功但 JVMTI 未就绪（能力加不上/SetEventCallbacks 失败）";
            if (loaded) {
                selfTest = selfTest();
                startDrain();
                startWatchProof();
            }
            return loaded;
        } catch (Throwable t) {
            loaded = false;
            detail = t.getClass().getSimpleName() + "：" + t.getMessage();
            try {
                AgentLog.info("[修1293 native] 加载失败（功能关闭，纯 Java 路径不变）：" + detail);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return false;
        }
    }

    /** 优先用 {@code -Dtb.native.so=…}（离线/调试），否则从 jar 释放到私有目录。 */
    private static File locateSo() {
        try {
            String override = System.getProperty("tb.native.so", "").trim();
            if (!override.isEmpty()) {
                File f = new File(override);
                return f.isFile() ? f : null;
            }
            InputStream in = NativeBridge.class.getResourceAsStream("/terminalbane-jvmti-aarch64.enc");
            if (in == null) {
                return null;
            }
            try {
                byte[] enc = readAll(in);
                byte[] so = decode(enc);
                // 载荷校验：必须是 ELF（解错密钥/被截断立刻拒绝，绝不让 dlopen 去猜）
                if (so.length < 4096 || (so[0] & 0xFF) != 0x7F || so[1] != 'E' || so[2] != 'L' || so[3] != 'F') {
                    detail = "载荷解密后不是 ELF（长度=" + so.length + "）";
                    return null;
                }
                File dir = StateDir.dir();
                File out = new File(dir, "libtbjvmti-" + System.getProperty("os.arch", "?") + ".so");
                if (!out.isFile() || out.length() != so.length) {
                    File tmp = new File(out.getAbsolutePath() + ".tmp");
                    OutputStream os = new FileOutputStream(tmp);
                    try {
                        os.write(so);
                    } finally {
                        try {
                            os.close();
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                    }
                    if (!tmp.renameTo(out)) {
                        // rename 失败（跨文件系统/已存在）就直接用 tmp
                        return tmp.isFile() ? tmp : null;
                    }
                }
                out.setReadable(true, false);
                out.setExecutable(true, false);
                return out;
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
        } catch (Throwable t) {
            detail = "释放 .so 失败：" + t;
            return null;
        }
    }

    /** 解密载荷（XOR，与 encrypt_so.py 同源）。 */
    private static byte[] decode(byte[] enc) {
        byte[] out = new byte[enc.length];
        for (int i = 0; i < enc.length; i++) {
            out[i] = (byte) (enc[i] ^ KEY[i % KEY.length]);
        }
        return out;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(96 * 1024);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static void copy(InputStream in, OutputStream os) throws Exception {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            os.write(buf, 0, n);
        }
    }

    // ------------------------------------------------------------------ 消费隐藏类字节

    /** 起一个低优先级线程：每 2 秒把新记录落盘（有上限，绝不无限写）。 */
    private static void startDrain() {
        if (drainStarted) {
            return;
        }
        drainStarted = true;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    drainLoop();
                }
            }, "tb-native-hidden-drain");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        } catch (Throwable t) {
            AgentLog.count("silent:NativeBridge.drain");
        }
    }

    private static void drainLoop() {
        byte[] name = new byte[NAME_MAX];
        byte[] data = new byte[DATA_MAX];
        byte[] tail = new byte[TAIL_MAX];
        int[] meta = new int[META_LEN];
        File outDir = new File(StateDir.dir(), "native-dump");
        while (true) {
            try {
                Thread.sleep(2000L);
                if (!loaded) {
                    continue;
                }
                long seq = nativeSeq();
                long from = lastIdx;
                if (seq < from) {
                    from = seq;   // 计数器回绕/重置
                }
                // 一次最多处理 32 条，防止把磁盘/主线程拖住
                int budget = 32;
                while (from < seq && budget-- > 0) {
                    int ok = nativeReadRecord(from, name, data, tail, meta);
                    if (ok == 1 && meta[2] > 0) {
                        if (dumped < DUMP_MAX) {
                            try {
                                if (!outDir.isDirectory()) {
                                    outDir.mkdirs();
                                }
                                String cn = new String(name, 0, meta[2], "UTF-8")
                                        .replace('/', '_').replace('\\', '_');
                                int slash = cn.indexOf("_0x");
                                if (slash > 0) {
                                    cn = cn.substring(0, slash);
                                }
                                if (cn.length() > 80) {
                                    cn = cn.substring(cn.length() - 80);
                                }
                                // 【修1294】同一个类被 retransform 会重复上报：只落第一次，别把 200 个名额耗在重复类上
                                //   （12-17 19:3x 局：命中 465、落盘 200、丢 265 —— 基本都是重复上报）。
                                if (DUMPED_NAMES.contains(cn)) {
                                    dropped++;
                                    from++;
                                    continue;
                                }
                                File f = new File(outDir, cn + "@" + from + ".class");
                                FileOutputStream os = new FileOutputStream(f);
                                try {
                                    int len = Math.min(meta[0], data.length);
                                    os.write(data, 0, len);
                                    os.write(tail, 0, Math.min(meta[1], tail.length));
                                } finally {
                                    try {
                                        os.close();
                                    } catch (Throwable ignored) {
                                        /* 允许 */
                                    }
                                }
                                DUMPED_NAMES.add(cn);
                                dumped++;
                            } catch (Throwable t) {
                                dropped++;
                            }
                        } else {
                            dropped++;
                        }
                    }
                    from++;
                }
                lastIdx = from;
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable t) {
                AgentLog.count("silent:NativeBridge.loop");
            }
        }
    }

    // ------------------------------------------------------------------ 自证

    /**
     * 【修1296】native 能力自检（通用做法JLTN 的 {@code funcfixSelfTest}）：**加载成功 ≠ 能力可用**。
     * <p>跑一遍 pin → pinned=1 → unpin → pinned=0 的往返；用假类名（不会和真类冲突）。
     * 任何一步不对就记 FAIL 并带原因，stats 里能直接看到。
     */
    public static String selfTest() {
        try {
            if (!loaded) {
                return "跳过（未加载）";
            }
            byte[] probe = new byte[64];
            for (int i = 0; i < probe.length; i++) {
                probe[i] = (byte) (0xCA ^ i);
            }
            byte[] name = "__tb_selftest__/Probe".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            int before = nativePinned();
            if (nativePin(name, probe) != 1) {
                return "FAIL：pin 返回 0";
            }
            int afterPin = nativePinned();
            if (afterPin != before + 1) {
                return "FAIL：pinned " + before + "→" + afterPin + "（期望 +1）";
            }
            if (nativeUnpin(name) != 1) {
                return "FAIL：unpin 返回 0";
            }
            int afterUnpin = nativePinned();
            if (afterUnpin != before) {
                return "FAIL：unpin 后 pinned=" + afterUnpin + "（期望 " + before + "）";
            }
            return "ok（回调=" + nativeHookCalls() + "/重定义=" + nativeRedefCalls() + "）";
        } catch (Throwable t) {
            return "FAIL：" + t.getClass().getSimpleName() + "：" + t.getMessage();
        }
    }

    /**
     * 【修1297】**原生钩子存活探测 + 自愈**（通用做法`restoreClassHook` 那一路的自恢复思路）。
     *
     * <p>对手如果有 JVMTI 权限，可以 `SetEventNotificationMode(DISABLE, CFLH)` 把我们的原生钩子关掉
     * （比 Java 层的 removeTransformer 更彻底）。这里用"哨兵类 retransform 看回调计数有没有涨"来判活：
     * 但实测 native 环境没有 can_retransform_classes，Java 的 retransform **不会**给它送 CFLH，
     * 所以"retransform 后没涨"不能判死；改走 defineClass 定义**全新探针类**的首载路径验活。
     * 真没涨才 {@link #rearm()} 重武装，并再用一枚新探针验证，绝不凭 rearm 返回 1 报成功。
     */
    public static String probe() {
        if (!loaded) {
            lastProbe = "未加载";
            return lastProbe;
        }
        try {
            long before = nativeHookCalls();
            Class<?> sentinel = null;
            try {
                sentinel = Class.forName("com.terminalbane.agent.Heartbeat", false, NativeBridge.class.getClassLoader());
            } catch (Throwable ignored) {
                /* 哨兵类不在就退化成"只看计数是否增长" */
            }
            java.lang.instrument.Instrumentation in = TBAgent.instRef();
            if (sentinel != null && in != null) {
                try {
                    in.retransformClasses(sentinel);
                } catch (Throwable ignored) {
                    /* 允许：retransform 失败不影响下面的首载探测 */
                }
            }
            long after = nativeHookCalls();
            if (after > before) {
                lastProbe = "ok(+" + (after - before) + ")";
                return lastProbe;
            }
            // 【修1297】retransform 没有 native 回调 ≠ 通道死：改由新类首载路径验活。
            long fBefore = nativeHookCalls();
            boolean fresh = defineFreshProbe();
            long fAfter = nativeHookCalls();
            if (!fresh) {
                lastProbe = "无法验证（首载探针类定义失败，且 retransform 无 native 事件）";
                return lastProbe;
            }
            if (fAfter > fBefore) {
                lastProbe = "ok(首载+" + (fAfter - fBefore) + "；retransform 无 native 事件)";
                return lastProbe;
            }
            // 首载也没涨 ⇒ 通道可能真被 DISABLE；重武装后再用一枚新探针验证。
            boolean ok = nativeRearm() == 1;
            long aBefore = nativeHookCalls();
            boolean fresh2 = defineFreshProbe();
            long aAfter = nativeHookCalls();
            if (fresh2 && aAfter > aBefore) {
                lastProbe = "已重武装并验证(首载+" + (aAfter - aBefore) + "，累计重武装=" + nativeRearms() + ")";
                AgentLog.warn("[修1297 native 自愈] " + lastProbe);
                return lastProbe;
            }
            if (!fresh2) {
                lastProbe = "重武装后无法验证（首载探针类定义失败）";
                AgentLog.warn("[修1297 native 自愈] " + lastProbe);
                return lastProbe;
            }
            lastProbe = ok
                    ? ("重武装完成但首载仍无回调（回调 " + aBefore + "→" + aAfter + "，累计重武装=" + nativeRearms() + "）")
                    : "重武装失败（钩子可能被彻底摘除）";
            try {
                AgentLog.warn("[修1297 native 自愈] " + lastProbe);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return lastProbe;
        } catch (Throwable t) {
            lastProbe = "探测异常：" + t.getClass().getSimpleName();
            return lastProbe;
        }
    }

    /**
     * 【修1297】定义一枚全新的探针类，走"首次加载"路径验证 native CFLH 是否真的在收事件。
     * <p>用 ASM 生成最小类（只有默认构造器），经 {@code Lookup.defineClass} 反射定义
     * （agent 以 --release 8 编译，Java 9+ 才有该方法；没有则返回 false，调用方诚实报"无法验证"）。
     */
    private static boolean defineFreshProbe() {
        try {
            int n = PROBE_SEQ.incrementAndGet();
            String name = "com/terminalbane/agent/TbProbe" + n;
            org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
            cw.visit(org.objectweb.asm.Opcodes.V1_8,
                    org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_SUPER,
                    name, null, "java/lang/Object", null);
            org.objectweb.asm.MethodVisitor ctor = cw.visitMethod(
                    org.objectweb.asm.Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
            ctor.visitCode();
            ctor.visitVarInsn(org.objectweb.asm.Opcodes.ALOAD, 0);
            ctor.visitMethodInsn(org.objectweb.asm.Opcodes.INVOKESPECIAL,
                    "java/lang/Object", "<init>", "()V", false);
            ctor.visitInsn(org.objectweb.asm.Opcodes.RETURN);
            ctor.visitMaxs(1, 1);
            ctor.visitEnd();
            cw.visitEnd();
            byte[] bytes = cw.toByteArray();
            java.lang.invoke.MethodHandles.Lookup lk = java.lang.invoke.MethodHandles.lookup();
            java.lang.reflect.Method def = null;
            java.lang.reflect.Method[] ms = java.lang.invoke.MethodHandles.Lookup.class.getMethods();
            for (int i = 0; i < ms.length; i++) {
                Class<?>[] ps = ms[i].getParameterTypes();
                if ("defineClass".equals(ms[i].getName()) && ps.length == 1 && ps[0] == byte[].class) {
                    def = ms[i];
                    break;
                }
            }
            if (def == null) {
                return false;
            }
            def.invoke(lk, new Object[]{bytes});
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1297】重新武装（SetEventCallbacks + ENABLE CFLH）。 */
    public static boolean rearm() {
        try {
            return loaded && nativeRearm() == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1297】累计重武装次数。 */
    public static int rearms() {
        try {
            return loaded ? nativeRearms() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 一行状态（stats 用）。 */
    public static String status() {
        try {
            if (!tried) {
                return "未尝试";
            }
            if (!loaded) {
                return "✗ " + detail;
            }
            return "✓ 回调=" + nativeHookCalls()
                    + "｜隐藏类=" + nativeHiddenSeen()
                    + "｜落盘=" + dumped + (dropped > 0 ? "/丢" + dropped : "")
                    + "｜钉=" + nativePinned() + "/命中=" + nativePinHits() + "/重定义=" + nativeRedefCalls()
                    + "｜自检=" + selfTest
                    + "｜探测=" + lastProbe + "｜重武装=" + nativeRearms()
                    + "｜看门=" + (nativeWatchStarted() == 1 ? "生" : "未") + "/" + nativeWatchTicks()
                    + "/自武装=" + nativeWatchRearms() + "/失=" + nativeWatchFails()
                    + "｜邮箱=" + nativeMailboxSent() + "/" + nativeMailboxDone()
                    + "｜jar自证=" + jarProof
                    + "｜隐藏重传=" + hiddenRTried + "/" + hiddenROk + "/" + hiddenRFail
                    + "｜" + detail;
        } catch (Throwable t) {
            return "?（" + t.getClass().getSimpleName() + "）";
        }
    }

    /** 原生 CFLH 的回调次数（0 = 通道没挂上）。 */
    public static long hookCalls() {
        try {
            return loaded ? nativeHookCalls() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 抓到的隐藏类个数（JDK17 的 defineHiddenClass 不走 CFLH，通常是 0）。 */
    public static long hiddenSeen() {
        try {
            return loaded ? nativeHiddenSeen() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /**
     * 【修1295】**native 钉住**：把"我们封好的字节"交给原生 CFLH 保管；之后任何 retransform/重定义
     * 命中同名类，native 直接换回这份字节 —— 即使对手把 Java transformer 摘了也顶得回去。
     * （借鉴通用做法 的 JLTN.restoreClassHook / scheduleStartupRestore，但只钉我们主动封的类。）
     *
     * @return true = 已钉（或内容没变）
     */
    public static boolean pin(String slashName, byte[] bytes) {
        return pin(slashName, bytes, true);
    }

    /**
     * 【20261224 · Mixin 引擎盾】静默钉住（批量预钉 63 个 Mixin 引擎类时避免 63 行 [修1295] 日志）。
     * 调用方负责汇总日志；native 行为与 {@link #pin(String, byte[])} 完全一致。
     */
    public static boolean pin(String slashName, byte[] bytes, boolean log) {
        if (!loaded || slashName == null || bytes == null || bytes.length < 16) {
            return false;
        }
        try {
            int h = bytes.length * 31 + java.util.Arrays.hashCode(bytes);
            Integer prev = PIN_HASH.get(slashName);
            if (prev != null && prev.intValue() == h) {
                return true;
            }
            if (nativePin(slashName.getBytes(java.nio.charset.StandardCharsets.UTF_8), bytes) == 1) {
                PIN_HASH.put(slashName, Integer.valueOf(h));
                PIN_BYTES.put(slashName, bytes);
                // 【修1295】钉住留痕：旧实现静默成功（stats 钉=10，日志却没有任何 [修1295] 记录）。
                if (log) {
                    try {
                        AgentLog.info("[修1295 native 钉住] 已钉住 " + slashName + "（" + bytes.length
                                + " 字节｜当前钉=" + pinned() + "）");
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
                return true;
            }
        } catch (Throwable t) {
            AgentLog.count("silent:NativeBridge.pin");
        }
        return false;
    }

    /** 【修1295】撤销单个钉住（用户把某个类从目标名单里撤掉时调用）。 */
    public static boolean unpin(String slashName) {
        if (!loaded || slashName == null) {
            return false;
        }
        try {
            PIN_HASH.remove(slashName);
            PIN_BYTES.remove(slashName);
            return nativeUnpin(slashName.getBytes(java.nio.charset.StandardCharsets.UTF_8)) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 撤销全部钉住（清空目标名单时调用：否则 native 会把旧封印一直顶回去）。 */
    public static int unpinAll() {
        try {
            int n = loaded ? nativeUnpinAll() : 0;
            PIN_HASH.clear();
            PIN_BYTES.clear();
            if (n > 0) {
                AgentLog.info("[修1295 native 钉住] 已撤销 " + n + " 个类");
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 当前钉住数量。 */
    public static int pinned() {
        try {
            return loaded ? nativePinned() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** native 顶回次数（>0 = 真的挡住过对手的重定义）。 */
    public static int pinHits() {
        try {
            return loaded ? nativePinHits() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 【修1295】native 看到的"retransform/重定义"回调次数。
     * <p>用途：和 Java 侧"transformer 没被回调"对照 —— native 看到 N 次重定义而 Java 一次没被调，
     * 就能**定死**是 Java transformer 被摘，而不是"根本没发生重定义"。
     */
    public static int redefCalls() {
        try {
            return loaded ? nativeRedefCalls() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 命中关注前缀（对手命名空间）的类个数。 */
    public static long watchedSeen() {
        try {
            return loaded ? nativeWatchedSeen() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 是否已成功挂上原生钩子。 */
    public static boolean loaded() {
        return loaded && tried;
    }

    /**
     * 【20261225】清目标隐藏类的隐藏位（native 侧只动 _access_flags 的隐藏位）。
     * native 未加载/失败/目标为空时安全返回 0，不抛。
     */
    public static int unhideClass(Class<?> target) {
        try {
            if (target == null) {
                return 0;
            }
            if (!loaded) {
                try {
                    ensureLoaded();
                } catch (Throwable ignored) {
                }
            }
            if (!loaded) {
                return 0;
            }
            return nativeUnhideClass(target);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 【20261225】只读探针（自检用）：返回目标 Class 的 _access_flags；不可用返回 -1。 */
    public static long classFlagsRead(Class<?> target) {
        try {
            if (target == null) {
                return -1L;
            }
            if (!loaded) {
                try {
                    ensureLoaded();
                } catch (Throwable ignored) {
                }
            }
            if (!loaded) {
                return -1L;
            }
            return nativeClassFlagsRead(target);
        } catch (Throwable t) {
            return -1L;
        }
    }

    // ------------------------------------------------------------ 【P2-10】二期

    /** 投递一条邮箱命令：1=PING / 2=REARM / 3=UNPIN_ALL。 */
    public static boolean mailboxSend(int cmd, int arg) {
        try {
            return loaded && nativeMailboxSend(cmd, arg) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【P2-10】每轮心跳：投 PING，并在每 5 分钟向 native 重推一次全部钉住字节（周期顶回）。 */
    public static void heartbeat() {
        try {
            if (!loaded) {
                return;
            }
            mailboxSend(1, 0);
            long now = System.currentTimeMillis();
            if (now - lastRepush >= 300000L) {
                lastRepush = now;
                int n = repushPins();
                if (n > 0) {
                    AgentLog.info("[P2-10 周期顶回] 已重推 " + n + " 个钉住类（native 钉=" + pinned()
                            + "｜命中=" + pinHits() + "）");
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:NativeBridge.loop");
        }
    }

    /** 把内存里保存的钉住字节全部再交给 native 一次（nativePin 同内容会直接复用，不重复分配）。 */
    public static int repushPins() {
        if (!loaded) {
            return 0;
        }
        int n = 0;
        try {
            for (java.util.Map.Entry<String, byte[]> en : PIN_BYTES.entrySet()) {
                String name = en.getKey();
                byte[] b = en.getValue();
                if (name == null || b == null) {
                    continue;
                }
                try {
                    if (nativePin(name.getBytes(java.nio.charset.StandardCharsets.UTF_8), b) == 1) {
                        n++;
                    }
                } catch (Throwable ignored) {
                    /* 单个失败不影响其余 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return n;
    }

    /** 【P2-10】原生看门线程 + jar 自证启动。 */
    private static void startWatchProof() {
        if (proofStarted) {
            return;
        }
        proofStarted = true;
        try {
            mailboxSend(1, 0);
        } catch (Throwable ignored) {
            /* 允许 */
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        jarProof = computeJarProof();
                    } catch (Throwable th) {
                        jarProof = "异常:" + th.getClass().getSimpleName();
                    }
                    try {
                        Thread.sleep(300000L);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }
        }, "tb-native-proof");
        t.setDaemon(true);
        try {
            t.start();
        } catch (Throwable ignored) {
            /* 允许：线程起不来只少一行自证 */
        }
    }

    /** 【P2-10】native 读 jar 自证：Java 先算 FNV-1a 64，再让 native 用原始 syscall 读同一文件比对。 */
    private static String computeJarProof() {
        try {
            java.security.CodeSource cs = NativeBridge.class.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return "无CodeSource";
            }
            File f;
            try {
                f = new File(cs.getLocation().toURI());
            } catch (Throwable t) {
                f = new File(cs.getLocation().getPath());
            }
            if (f == null || !f.isFile()) {
                return "非jar路径(" + (f == null ? "null" : f.getName()) + ")";
            }
            long len = f.length();
            if (len <= 0 || len > 64L * 1024 * 1024) {
                return "长度异常(" + len + ")";
            }
            long h = 0xCBF29CE484222325L;
            InputStream in = new FileInputStream(f);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    for (int i = 0; i < n; i++) {
                        h ^= (buf[i] & 0xFFL);
                        h *= 1099511628211L;
                    }
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            byte[] path = f.getAbsolutePath().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            long nh = nativeFileHash(path);
            if (nh == h) {
                return "OK(" + len + "B/" + Long.toHexString(h) + ")";
            }
            if (nh < 0) {
                return "native读失败(" + nh + ")";
            }
            return "不一致(java=" + Long.toHexString(h) + ",native=" + Long.toHexString(nh) + ")";
        } catch (Throwable t) {
            return "异常:" + t.getClass().getSimpleName();
        }
    }

    /** 【P2-10】隐藏类 retransform 尝试（只碰我方 /0x 隐藏类；JDK17 不支持时记拒，不影响游戏）。 */
    public static int retransformHiddenOurs(java.lang.instrument.Instrumentation inst, int max) {
        if (inst == null || max <= 0) {
            return 0;
        }
        try {
            Class<?>[] all = inst.getAllLoadedClasses();
            if (all == null) {
                return 0;
            }
            java.util.List<Class<?>> pick = new java.util.ArrayList<Class<?>>();
            for (int i = 0; i < all.length && pick.size() < max; i++) {
                Class<?> c = all[i];
                if (c == null) {
                    continue;
                }
                String n = c.getName();
                if (n == null || n.indexOf("/0x") < 0) {
                    continue;
                }
                if (n.indexOf("terminalbane") < 0) {
                    continue;
                }
                try {
                    if (inst.isModifiableClass(c)) {
                        pick.add(c);
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            if (pick.isEmpty()) {
                return 0;
            }
            hiddenRTried += pick.size();
            try {
                inst.retransformClasses(pick.toArray(new Class<?>[0]));
                hiddenROk += pick.size();
                AgentLog.info("[P2-10 隐藏类重传] 成功 " + pick.size() + " 个");
                return pick.size();
            } catch (Throwable t) {
                hiddenRFail += pick.size();
                AgentLog.throttled("hiddenRT", "[P2-10 隐藏类重传] 失败(" + t.getClass().getSimpleName()
                        + ")：JDK17 对隐藏类不支持 redefine/retransform，已记审计");
                return 0;
            }
        } catch (Throwable t) {
            return 0;
        }
    }
}
