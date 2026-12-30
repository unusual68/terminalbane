package com.terminalbane.core;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225 · 隐藏哨兵】mod 侧「隐藏类保护」第一层：运行时 ASM 生成 + 随机类名 + 隐藏定义的回调/看门狗。
 *
 * <p><b>它是什么</b>：一个仍由可见类（本类）在启动时通过 {@link MethodHandles.Lookup#defineHiddenClass}
 * 定义的隐藏 {@link Runnable}（类名形如 {@code com/terminalbane/core/TbGs<8位hex>}，定义后内部名带
 * {@code /0x…} 后缀）。隐藏类：
 * <ul>
 *   <li>不可按名查找（{@code Class.forName("com.terminalbane.core.TbGs<hex>")} 找不到）；</li>
 *   <li>不经 CFLH / 不由 Mixin 处理；标准 JVMTI 不可重转换（agent 侧另有 native 解锁能力，属另一层）；</li>
 *   <li>字节里嵌随机 nonce（LDC 常量 + public static final long NONCE），{@code proof(long)} 用 nonce
 *       做混合证明，{@code run()} 每 ~1s 把同一个 nonce 交给 {@link HiddenSentinelBridge#beat(long)}；</li>
 *   <li>由独立 daemon 线程（低调通用名 {@code pool-<n>-thread-1}、最低优先级）驱动，不依赖 Forge 事件、
 *       不在可见类里暴露 {@code @SubscribeEvent}，因此即使事件链被剥/被全返回，它仍能驱动 GuardTicker。</li>
 * </ul>
 *
 * <p><b>分工</b>：本类只做「隐藏回调 + 隐藏 nonce/证明 + 独立驱动」；真正的守护逻辑仍在可见的
 * {@link GuardTicker} 等类里（由隐藏线程在心跳停摆时通过 {@link HiddenSentinelBridge} 反射调用
 * {@code GuardTicker.tickFromAgent()}）。agent 侧的隐藏自救核心（HiddenSelfCore/HiddenSelfGuard）
 * 负责重挂 transformer；两者互不替代、互不依赖。
 *
 * <p><b>启动</b>：{@link #startOnce()} 幂等，由 TerminalBaneMod 构造函数调用；客户端/服务端同一 JVM 只跑一次。
 * 失败只留痕（SilentWatch）不抛，不影响 mod 启动。{@link #line()} 供 GuardPulse 6/6 拼接，只读计数，
 * 隐藏 proof 最多每 30s 做一次。
 *
 * <p><b>已知限制</b>：隐藏类的静态字段/方法是公开可反射的（能拿到 Class 引用即可调用），所以它不是
 * 密码学意义上的保密，只在「按名扫描 / 标准 JDK 工具 / 只认类名的冷路径」上提高门槛；若对手拿到
 * {@code HiddenSentinel} 的 Class 并反射读 {@code hiddenClass}，仍可调用 proof/run。对抗这类攻击靠
 * agent 侧 native 解锁/重转换与各层计数器，不靠本类单独兜底。
 */
public final class HiddenSentinel {

    private static final String PKG_INTERNAL = "com/terminalbane/core";
    private static final String CLASS_PREFIX = "TbGs";
    /** 隐藏类字节里 run()/proof() 引用的可见桥（与生成类同包）。 */
    private static final String BRIDGE_INTERNAL = "com/terminalbane/core/HiddenSentinelBridge";
    /** 隐藏线程心跳间隔（也是 GuardTicker 独立驱动的检查周期，桥内另有 1000ms 节流）。 */
    private static final long SLEEP_MS = 1000L;
    /** proof 混合乘数（64 位黄金比例常数；starter 与隐藏字节用同一个公式）。 */
    private static final long MIX_MULT = 0x9E3779B97F4A7C15L;
    /** line() 中重新做 hidden proof 的最小间隔（避免热路径频繁反射）。 */
    private static final long PROOF_RECHECK_MS = 30_000L;
    /** 心跳龄超过它就在自证行标记「停滞」（隐藏线程还活着但 beat 不涨 ⇒ 疑桥被全返回/被改）。 */
    private static final long STALL_MS = 5_000L;

    private static final SecureRandom RNG = new SecureRandom();
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final Object LOCK = new Object();
    private static final Set<String> USED_NAMES = Collections.synchronizedSet(new HashSet<String>());
    private static final AtomicLong FALLBACK_SEQ = new AtomicLong();

    private static volatile long nonce;
    private static volatile long expectedProof;
    private static volatile Class<?> hiddenClass;
    private static volatile Object instance;
    private static volatile Thread thread;
    private static volatile Method proofMethod;
    private static volatile String internalName = "";
    private static volatile String displayName = "";
    private static volatile boolean hiddenFlag;
    private static volatile boolean failed;
    private static volatile String failReason = "";
    private static volatile long proofOkAt;
    private static volatile boolean proofOk;
    private static volatile boolean proofChecked;

    private HiddenSentinel() {
    }

    /**
     * 幂等启动：ASM 生成随机名隐藏 Runnable → 定义隐藏类 → 反射实例化 → 先写 nonce 再起 daemon 线程。
     * 任何失败只留痕（SilentWatch + failed 标记），不抛、不重试（下一次调用直接 return）。
     */
    public static void startOnce() {
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        try {
            start0();
        } catch (Throwable t) {
            failed = true;
            failReason = t.getClass().getSimpleName();
            SilentWatch.note("hiddenSentinel#start", t);
        }
    }

    private static void start0() throws Exception {
        final long n = nextNonce();
        final String internal = nextInternalName();
        final byte[] bytes = generateClassBytes(internal, n);

        // 反射调用 JDK15+ 的 Lookup.defineHiddenClass(byte[], boolean, ClassOption...)。
        // options 用空数组：默认弱隐藏（不登记为 STRONG），我们自己在可见类里保留强引用。
        final MethodHandles.Lookup lookup = MethodHandles.lookup();
        final Class<?> optionCls = Class.forName("java.lang.invoke.MethodHandles$Lookup$ClassOption");
        final Object options = Array.newInstance(optionCls, 0);
        final Method define = MethodHandles.Lookup.class.getMethod(
                "defineHiddenClass", byte[].class, boolean.class, options.getClass());
        final Object hiddenLookup = define.invoke(lookup, bytes, Boolean.TRUE, options);
        final Class<?> hc = (Class<?>) hiddenLookup.getClass().getMethod("lookupClass").invoke(hiddenLookup);
        final Method pm = hc.getMethod("proof", long.class);

        final Constructor<?> ctor = hc.getDeclaredConstructor();
        try {
            ctor.setAccessible(true);
        } catch (Throwable ignored) {
            // 允许：未命名模块 + public 构造器，不 setAccessible 也可实例化；失败就走默认可见性
        }
        final Object inst = ctor.newInstance();

        boolean hidden = false;
        try {
            hidden = Boolean.TRUE.equals(Class.class.getMethod("isHidden").invoke(hc));
        } catch (Throwable t) {
            SilentWatch.count("hiddenSentinel#isHidden", t);
        }

        // 隐藏线程：低调通用名（pool-<n>-thread-1，与常见线程池同形；ThirdPartyThreadWatch 也把它当常见名）、
        // 最低优先级、daemon；不伪装 Reference Handler/Finalizer 等关键线程。
        final Thread t = new Thread((Runnable) inst, nextThreadName());
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.setContextClassLoader(HiddenSentinel.class.getClassLoader());

        nonce = n;
        expectedProof = mixProof(n, n);
        hiddenClass = hc;
        instance = inst;
        proofMethod = pm;
        internalName = internal;
        displayName = String.valueOf(hc.getName());
        hiddenFlag = hidden;
        proofChecked = false;
        // 先武装桥的 nonce，再起线程（beat 里 nonce 对不上会记 MISMATCH 且不驱动）。
        HiddenSentinelBridge.setNonce(n);
        thread = t;
        t.start();
        proofOk(); // 首次隐藏证明并缓存（之后 line() 每 30s 复核一次）
        try {
            org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                    "[TerminalBane] 隐藏哨兵已启动：隐藏类={} isHidden={} 线程={} daemon={} 优先级={} proof={}",
                    displayName, hidden, t.getName(), t.isDaemon(), t.getPriority(),
                    proofOk ? "OK" : "NO");
        } catch (Throwable logFail) {
            SilentWatch.count("hiddenSentinel#log", logFail);
        }
    }

    // ------------------------------------------------------------------ 字节码生成（ASM）

    /**
     * 内存生成隐藏类字节（包内可见，便于 /tmp 独立测试直接调用；生产路径 start0 用的就是它）。
     *
     * <p>类：{@code public final class <internalName> implements Runnable}（V1_8），成员：
     * <ul>
     *   <li>{@code public static final long NONCE = <nonce>}（ConstantValue，只作隐藏 nonce 锚点）；</li>
     *   <li>{@code <init>()V}：调 Object.&lt;init&gt;；</li>
     *   <li>{@code public static long proof(long challenge)}：
     *       {@code ((challenge ^ NONCE) * 0x9E3779B97F4A7C15L) ^ NONCE}（LDC 常量计算，不读静态字段）；</li>
     *   <li>{@code public void run()}：{@code while (true) { try { Thread.sleep(1000L);
     *       HiddenSentinelBridge.beat(NONCE); } catch (InterruptedException e) { return; }
     *       catch (Throwable t) { /* 继续 *&#47; } }}（LDC 常量传 nonce）。</li>
     * </ul>
     * 用 {@code ClassWriter.COMPUTE_FRAMES} 自动生成栈图；自定义 {@code getCommonSuperClass} 返回
     * {@code java/lang/Object}，避免 ASM 为了合并类型去加载类（生成期不碰 MC/Forge 类）。
     */
    static byte[] generateClassBytes(String internalName, long nonce) {
        final long n = nonce;
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
            @Override
            protected String getCommonSuperClass(String type1, String type2) {
                // 本类只有 Object/Throwable/InterruptedException 的栈合并；返回 Object 足够且不加载类。
                return "java/lang/Object";
            }
        };
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
                internalName, null, "java/lang/Object", new String[]{"java/lang/Runnable"});

        // public static final long NONCE = <nonce>  (ConstantValue；run/proof 不读它，只用 LDC 常量)
        FieldVisitor fv = cw.visitField(
                Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_STATIC, "NONCE", "J", null, Long.valueOf(n));
        fv.visitEnd();

        // <init>()V
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        // public static long proof(long challenge): ((challenge ^ N) * MIX) ^ N
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "proof", "(J)J", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.LLOAD, 0);
        mv.visitLdcInsn(Long.valueOf(n));
        mv.visitInsn(Opcodes.LXOR);
        mv.visitLdcInsn(Long.valueOf(MIX_MULT));
        mv.visitInsn(Opcodes.LMUL);
        mv.visitLdcInsn(Long.valueOf(n));
        mv.visitInsn(Opcodes.LXOR);
        mv.visitInsn(Opcodes.LRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        // public void run(): 死循环 sleep(1000) + beat(N); InterruptedException ⇒ return；其它 Throwable 继续
        mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        mv.visitCode();
        Label loop = new Label();
        Label tryStart = new Label();
        Label tryEnd = new Label();
        Label catchInterrupted = new Label();
        Label catchThrowable = new Label();
        mv.visitLabel(loop);
        mv.visitLabel(tryStart);
        mv.visitLdcInsn(Long.valueOf(SLEEP_MS));
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Thread", "sleep", "(J)V", false);
        mv.visitLdcInsn(Long.valueOf(n));
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, BRIDGE_INTERNAL, "beat", "(J)V", false);
        mv.visitLabel(tryEnd);
        mv.visitJumpInsn(Opcodes.GOTO, loop);
        mv.visitLabel(catchInterrupted);
        mv.visitInsn(Opcodes.POP); // 丢掉异常对象
        mv.visitInsn(Opcodes.RETURN);
        mv.visitLabel(catchThrowable);
        mv.visitInsn(Opcodes.POP);
        mv.visitJumpInsn(Opcodes.GOTO, loop);
        mv.visitTryCatchBlock(tryStart, tryEnd, catchInterrupted, "java/lang/InterruptedException");
        mv.visitTryCatchBlock(tryStart, tryEnd, catchThrowable, "java/lang/Throwable");
        mv.visitMaxs(0, 0);
        mv.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    /** 与隐藏字节里的 proof 完全相同的混合公式（starter 用它对账）。包内可见便于测试。 */
    static long mixProof(long challenge, long nonce) {
        return ((challenge ^ nonce) * MIX_MULT) ^ nonce;
    }

    /** 随机内部名：com/terminalbane/core/TbGs<8位hex>；同 JVM 内保证不重复（base 名去重）。 */
    static String nextInternalName() {
        for (int i = 0; i < 32; i++) {
            String base = CLASS_PREFIX + String.format(Locale.ROOT, "%08x", RNG.nextInt());
            if (USED_NAMES.add(base)) {
                return PKG_INTERNAL + "/" + base;
            }
        }
        // 理论兜底（32 次 32 位随机碰撞几乎不可能）：用 nanoTime + 序号保证唯一
        String base;
        do {
            base = CLASS_PREFIX + Long.toHexString((System.nanoTime() ^ (FALLBACK_SEQ.incrementAndGet() * MIX_MULT))
                    & 0xffffffffL);
        } while (!USED_NAMES.add(base));
        return PKG_INTERNAL + "/" + base;
    }

    /** 随机 nonce（非 0；0 被桥保留为「未武装」）。 */
    static long nextNonce() {
        long n;
        do {
            n = RNG.nextLong();
        } while (n == 0L);
        return n;
    }

    private static String nextThreadName() {
        return "pool-" + (2 + RNG.nextInt(8)) + "-thread-1";
    }

    // ------------------------------------------------------------------ 证明 / 自证

    /**
     * 反射调用隐藏类的 {@code proof(nonce)} 并与 starter 预期值比对（缓存 Method；失败返回 false、不抛）。
     * 成功/失败都会更新缓存与时间戳（line() 据此每 30s 复核一次）。
     */
    public static boolean proofOk() {
        synchronized (LOCK) {
            try {
                boolean ok = computeProofOk();
                proofOk = ok;
                proofChecked = true;
                proofOkAt = TrustedClock.monoMillis();
                return ok;
            } catch (Throwable t) {
                SilentWatch.count("hiddenSentinel#proof", t);
                return false;
            }
        }
    }

    private static boolean computeProofOk() {
        try {
            Method pm = proofMethod;
            long n = nonce;
            if (pm == null || n == 0L) {
                return false;
            }
            Object r = pm.invoke(null, Long.valueOf(n));
            return r instanceof Long && ((Long) r).longValue() == expectedProof;
        } catch (Throwable t) {
            SilentWatch.count("hiddenSentinel#proofInvoke", t);
            return false;
        }
    }

    /** 供 GuardPulse 6/6 一行拼接：只读计数；proof 最多每 30s 复核一次；任何异常降级为一行文本。 */
    public static String line() {
        try {
            long now = TrustedClock.monoMillis();
            String state;
            if (!STARTED.get()) {
                state = "未启";
            } else if (failed) {
                state = "失败";
            } else if (!isRunning()) {
                state = "停止";
            } else {
                long lb = HiddenSentinelBridge.lastBeatMs();
                state = lb > 0L && now - lb > STALL_MS ? "停滞" : "运行";
            }
            if (STARTED.get() && !failed && hiddenClass != null
                    && (!proofChecked || now - proofOkAt >= PROOF_RECHECK_MS)) {
                proofOk();
            }
            String cls = displayName;
            if (cls == null || cls.isEmpty()) {
                cls = "无";
            }
            return "隐藏哨兵=" + state
                    + "/" + HiddenSentinelBridge.summary()
                    + "/证明" + (proofChecked ? (proofOk ? "OK" : "NO") : "待验")
                    + "/isHidden=" + hiddenFlag
                    + "｜隐藏类=" + cls
                    + (failed && failReason != null && !failReason.isEmpty() ? "｜失败=" + failReason : "");
        } catch (Throwable t) {
            SilentWatch.count("hiddenSentinel#line", t);
            return "隐藏哨兵=line失败";
        }
    }

    private static boolean isRunning() {
        Thread t = thread;
        return t != null && t.isAlive();
    }

    // ------------------------------------------------------------------ 包内可见的只读状态（测试/诊断用）

    static long nonceValue() {
        return nonce;
    }

    static long expectedProofValue() {
        return expectedProof;
    }

    static Class<?> hiddenClassRef() {
        return hiddenClass;
    }

    static Object instanceRef() {
        return instance;
    }

    static Thread threadRef() {
        return thread;
    }

    static String internalNameRef() {
        return internalName;
    }

    static boolean failedRef() {
        return failed;
    }
}
