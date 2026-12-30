package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * 【修428 · 取长补短】ModLauncher 管道夺权核对（独立一节，W5/W1 同族）。
 *
 * <p>动机（逆向实锤）：对手（某内容模组 2.8.2 的 {@code MyLib2.killOtherXform}）会把
 * {@code cpw.mods.modlauncher.Launcher.INSTANCE.launchPlugins} <b>整个字段替换成它自己的
 * {@code MyLaunchPluginHandler}</b> ⇒ 等于**接管 launch plugin 列表**（谁在里面、以什么顺序被调用，
 * 从此不由 ModLauncher 说了算）—— 这一手会同时压缩别人的插件可见面与管道顺序（我们 W5/W1 两个窗口）。
 *
 * <p>判据（结构性、**不点名任何 mod**）：首轮成功读到就记「实现类名基线」；之后每轮比对 ——
 * <b>实现类变了</b>这一事实本身就是夺权（谁换的不重要）。读不到（ModLauncher 未起 / 模块系统挡住反射）
 * ⇒ 只记「未定」，不装懂、不误报。
 *
 * <p>节制：内部 15 秒节流；只在 <b>变化瞬间</b>打一条 WARN，之后把基线滚到新值（不刷屏）。
 */
public final class LaunchPipeGuard {

    /** 实现类被替换的次数。 */
    public static final AtomicLong HIJACK = new AtomicLong();
    /** 成功比对的次数。 */
    public static final AtomicLong CHECKS = new AtomicLong();

    private static volatile String baseline;
    private static volatile String current = "未测";
    private static volatile long lastMs;

    /** 【修690 D2】TCL 方法体自证。 */
    public static final AtomicLong BODY_CHECKS = new AtomicLong();
    public static final AtomicLong BODY_CHANGED = new AtomicLong();
    public static final AtomicLong PROP_FUNCS = new AtomicLong();
    /** 【20261224】Instrumentation 句柄改由 AtomicReference 承载（避免被按字段类型扫描的对手替换）。 */
    private static final java.util.concurrent.atomic.AtomicReference<Instrumentation> INST_REF =
            new java.util.concurrent.atomic.AtomicReference<Instrumentation>();
    private static volatile boolean BODY_AUDIT = true;
    private static volatile String bodyBaseline;
    private static volatile String bodyCurrent = "未测";
    private static volatile long lastBodyMs;
    private static final String TCL_SLASH = "cpw/mods/modlauncher/TransformingClassLoader";
    private static final String TARGET_KEY = "maybeTransformClassBytes([BLjava/lang/String;Ljava/lang/String;)[B";

    private LaunchPipeGuard() {
    }

    /** 【修690 D2】启动时注入 Instrumentation 与开关（幂等）。 */
    public static void start(Instrumentation inst, AgentConfig cfg) {
        if (inst != null) {
            INST_REF.set(inst);
        }
        if (cfg != null) {
            BODY_AUDIT = cfg.launchPipeBodyAudit;
        }
    }

    /** 心跳线程每轮调用（内部 15 秒节流）。 */
    public static void check() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 15_000L) {
                return;
            }
            lastMs = now;
            String nowName = readImplName();
            if (nowName == null) {
                current = "未定（读不到）";
                return; // 读不到不装懂
            }
            CHECKS.incrementAndGet();
            current = nowName;
            if (baseline == null) {
                baseline = nowName;
                AgentLog.info("[修428 管道] launchPlugins 实现类基线 = " + nowName);
                return;
            }
            if (!baseline.equals(nowName)) {
                long k = HIJACK.incrementAndGet();
                AgentLog.warn("[修428 管道] launchPlugins 实现类被替换：" + baseline + " → " + nowName
                        + "（第 " + k + " 次）⇒ 疑有第三方接管了 launch plugin 列表");
                baseline = nowName; // 滚动基线：只在变化瞬间告警
            }
            // 【性能】900s：TCL 重转换会走整条 transformer 链；审计不需要 5 分钟一次。
            if (BODY_AUDIT && now - lastBodyMs >= 900_000L) {
                lastBodyMs = now;
                checkMethodBody();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修690 D2】TCL {@code maybeTransformClassBytes} 方法体自证。
     *
     * <p>对手（外部模组 6.0.0 的 {@code 外部模组DefineHook}）会读 TCL 字节、给
     * {@code maybeTransformClassBytes} 的每个 return 前插桥，再 retransform/redefine 写回。
     * 这条链不换字段、不改类名，{@link #check()} 的 {@code launchPlugins} 检查完全看不见。
     *
     * <p>这里只读：从 loader 资源取基线，60 秒一次用捕获 transformer 读运行期字节，
     * 比 {@link InjectSweep#methodBodies(byte[])} 里该方法的体签名。变化只告警，不改装载器。
     */
    private static void checkMethodBody() {
        Instrumentation inst = INST_REF.get();
        if (inst == null) {
            bodyCurrent = "未定（无 Instrumentation）";
            return;
        }
        try {
            if (!BootQuiet.done() || !TBAgent.gameReadyConfirmed()) {
                bodyCurrent = "未定（未就绪）";
                return;
            }
            Class<?> tcl = LoadedIndex.bySlashName(inst, TCL_SLASH);
            if (tcl == null) {
                bodyCurrent = "未定（TCL 未加载）";
                return;
            }
            if (!inst.isModifiableClass(tcl)) {
                bodyCurrent = "未定（TCL 不可重定义）";
                return;
            }
            if (bodyBaseline == null) {
                bodyBaseline = bodyOf(resourceBytes(tcl));
            }
            Map<String, byte[]> got = new HashMap<String, byte[]>();
            ClassFileTransformer cap = TransformerProxy.wrap(new SealVerify.Capture(TCL_SLASH, got));
            if (!LoadedIndex.retransformAllowed(tcl)) {
                bodyCurrent = "跳过（重转换闸）";
                return;
            }
            boolean added = false;
            try {
                inst.addTransformer(cap, true);
                added = true;
                inst.retransformClasses(tcl);
            } finally {
                if (added) {
                    try {
                        inst.removeTransformer(cap);
                    } catch (Throwable ignored) {
                        /* 允许：移除失败不影响本次 */
                    }
                }
            }
            String cur = bodyOf(got.get(TCL_SLASH));
            if (cur == null) {
                bodyCurrent = "未定（读不到运行期字节）";
                return;
            }
            BODY_CHECKS.incrementAndGet();
            bodyCurrent = cur;
            if (bodyBaseline != null && !bodyBaseline.equals(cur)) {
                long n = BODY_CHANGED.incrementAndGet();
                AgentLog.warn("[修690 管道方法体] TCL.maybeTransformClassBytes 体签名变化（第 " + n
                        + " 次）⇒ 疑有第三方在 defineClass 前织入（基线 " + shortHash(bodyBaseline)
                        + " → 现 " + shortHash(cur) + "）");
                bodyBaseline = cur; // 滚动基线：只在变化瞬间告警
            }
            scanPropertyFunctions();
        } catch (Throwable t) {
            bodyCurrent = "未定（" + t.getClass().getSimpleName() + "）";
            AgentLog.count("silent:LaunchPipeBody");
        }
    }

    private static byte[] resourceBytes(Class<?> tcl) {
        try (java.io.InputStream in = tcl.getResourceAsStream("/" + TCL_SLASH + ".class")) {
            if (in == null) {
                return null;
            }
            // 构建 target 可能是 Java 8，不能用 InputStream.readAllBytes（9+）。
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String bodyOf(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        try {
            return InjectSweep.methodBodies(bytes).get(TARGET_KEY);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String shortHash(String s) {
        return s == null ? "null" : (s.length() <= 16 ? s : s.substring(0, 16));
    }

    /** 正常属性不会存 Function/MethodHandle；命中就是"桥"的红旗。 */
    private static void scanPropertyFunctions() {
        try {
            java.util.Properties p = System.getProperties();
            for (String k : p.stringPropertyNames()) {
                Object v = p.get(k);
                if (v instanceof Function || v instanceof java.lang.invoke.MethodHandle) {
                    long n = PROP_FUNCS.incrementAndGet();
                    if (n <= 5L) {
                        AgentLog.warn("[修690 管道属性] 系统属性存函数对象：" + k + " = " + v.getClass().getName());
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：属性扫描失败不影响主链 */
        }
    }

    /** 反射读当前 launchPlugins 实例的实现类名（读不到 ⇒ null）。 */
    private static String readImplName() {
        try {
            Class<?> launcher = Class.forName("cpw.mods.modlauncher.Launcher");
            Field instF = launcher.getDeclaredField("INSTANCE");
            instF.setAccessible(true);
            Object inst = instF.get(null);
            if (inst == null) {
                return null;
            }
            Field lp = launcher.getDeclaredField("launchPlugins");
            lp.setAccessible(true);
            Object v = lp.get(inst);
            return v == null ? null : v.getClass().getName();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 一行摘要（进 agent 统计；mod 侧也反射读它）。 */
    public static String summary() {
        return "管道[launchPlugins=" + current + " 查 " + CHECKS.get() + " 次｜被换 " + HIJACK.get() + " 次"
                + (baseline == null ? "" : "｜基线：" + baseline)
                + "｜方法体=" + bodyCurrent + "/变" + BODY_CHANGED.get() + "/属性函数" + PROP_FUNCS.get() + "]";
    }
}