package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 【20261224 · 根据回响物语加强】Mixin 引擎盾。
 *
 * <p><b>要治的病</b>：回响物语 2.0.0 的 agent 在 {@code MixinApplicatorStandard.applyMixin} 头部按
 * Mixin 类名前缀白名单直接跳过第三方 Mixin（{@code guardMixinEngine}），并可用 {@code mixinstrip}
 * 中和 Mixin 引擎类；结果是对手的 Mixin 在“被应用之前”就失效，自己的 Mixin 却正常。该行为发生在
 * Java 层 CFT 链里，单靠“事后清 handler$”或“封锁对方方法名”都打不到。
 *
 * <p><b>做法（通用、无 mod 名单）</b>：把 Mixin 引擎的关键类（Applicator/Transformer/Processor/
 * MixinInfo/MixinEnvironment/Proxy/InjectionInfo/InjectionNodes/Injector 等及其内部类）的
 * **原始 jar 字节**作为基线，在 agent 启动时用 native CFLH 的 pin 表提前钉住；之后无论谁（Java agent
 * 或 coremod）在 CFT 链里改写这些类，原生回调都会把字节顶回原版。若 native 桥不可用，退化为
 * 变换期从 jar/资源读取原版字节并直接返回（只能在我们排最后时生效，日志会写明）。
 *
 * <p>为什么这不算“作弊”：它不针对任何具体模组，也不改任何游戏逻辑；只是把 Mixin 引擎恢复成
 * 上游原版，让所有合法 Mixin（包括内容 mod）按原规则被应用。与“把第三方 Mixin 全禁掉”相反，
 * 本盾保护的是 Mixin 机制的完整性。
 *
 * <p>开关：{@code -Dtb.mixinEngineShield=0} 可关闭；默认开。
 */
public final class MixinEngineShield {

    /** 默认开；-Dtb.mixinEngineShield=0 可关。 */
    private static final boolean ENABLED =
            !"0".equals(System.getProperty("tb.mixinEngineShield", "1"));

    /**
     * 【20261224 实机崩溃修复】启动器/平台 javaagent（cacio / MioLibPatcher / authlib-injector 等）会在
     * 首载期对 Mixin 引擎类做**必要补丁**（FCL/Android 兼容）。本盾若把它们“还原成上游 jar 原版”，
     * 会与其它已补丁的 Mixin 类不配套 ⇒ Mixin 准备阶段核心模块解析错乱 / 类字节损坏。
     * 因此：检测到除本 agent 以外还有 javaagent 时，不预钉、不还原 Mixin 引擎（让平台补丁生效）；
     * 只有本 agent 单独运行时才启用原版钉住。用 {@code -Dtb.mixinEngineShield=1} 可强制在同类环境启用。
     */
    private static final int JAVAAGENT_COUNT = countJavaAgents();
    private static final boolean FORCE_SHIELD =
            "1".equals(System.getProperty("tb.mixinEngineShield", "0"));
    private static final boolean FOREIGN_JAVAAGENT = JAVAAGENT_COUNT > 1 && !FORCE_SHIELD;

    private static int countJavaAgents() {
        try {
            List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
            int n = 0;
            for (int i = 0; i < args.size(); i++) {
                String a = args.get(i);
                if (a != null && a.startsWith("-javaagent:")) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 保护前缀（Mixin 0.8.x 的真实类名；前缀会连同 $内部类一起保护）。 */
    private static final String[] PREFIXES = {
            "org/spongepowered/asm/mixin/transformer/MixinApplicator",
            "org/spongepowered/asm/mixin/transformer/MixinTransformer",
            "org/spongepowered/asm/mixin/transformer/MixinProcessor",
            "org/spongepowered/asm/mixin/transformer/MixinInfo",
            // 【20261226 · 学 某外部实现 的 Mixin 配置面自保】MixinConfig 是全局配置对象/processor 两张表的元素类；
            //   对手可从 Mixins.getConfigs() 或 processor.configs/pendingConfigs 摘掉 terminalbane.mixins.json，
            //   也可能改写 MixinConfig 让 getName()/getClasses() 对己方配置返回假值。这里把 MixinConfig 也纳入
            //   原版基线保护（只保证类字节是上游原版，不删除/不改写任何人的配置；配置级保活由 MixinConfigGuard 负责）。
            //   兼容边界：沿用本类现有 FOREIGN_JAVAAGENT 逻辑——检测到其它 javaagent（启动器/平台补丁）时整盾跳过，
            //   不预钉/不还原，避免覆盖 FCL/Android 的必要补丁；仅在本 agent 单独运行或 -Dtb.mixinEngineShield=1 时生效。
            "org/spongepowered/asm/mixin/transformer/MixinConfig",
            "org/spongepowered/asm/mixin/MixinEnvironment",
            "org/spongepowered/asm/mixin/transformer/Proxy",
            "org/spongepowered/asm/service/modlauncher/MixinServiceModLauncher",
            "org/spongepowered/asm/mixin/injection/code/Injector",
            "org/spongepowered/asm/mixin/injection/struct/InjectionInfo",
            "org/spongepowered/asm/mixin/injection/struct/InjectionNodes",
            "org/spongepowered/asm/mixin/throwables/MixinReloadException"
    };

    private static final String PROBE = "org/spongepowered/asm/mixin/transformer/MixinApplicatorStandard.class";

    /** 原始字节基线（键=内部名，如 org/spongepowered/...）。 */
    private static final Map<String, byte[]> ORIGINALS = new ConcurrentHashMap<String, byte[]>();
    private static final Set<String> MISS_LOGGED = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final Set<String> PINNED = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private static final AtomicLong RESTORED = new AtomicLong();
    private static final AtomicLong PINNED_COUNT = new AtomicLong();
    private static volatile boolean prepinTried = false;
    private static volatile String jarSource = "未找到";
    private static volatile String preLog = "未执行";

    private MixinEngineShield() {
    }

    public static boolean enabled() {
        return ENABLED;
    }

    public static String summary() {
        return "Mixin引擎盾=" + (ENABLED ? "开" : "关")
                + "｜基线=" + ORIGINALS.size()
                + "｜钉=" + PINNED_COUNT.get()
                + "｜还原=" + RESTORED.get()
                + "｜" + preLog
                + "｜来源=" + jarSource;
    }

    /** 是否属于要保护的 Mixin 引擎类（内部名，以 / 分隔）。 */
    public static boolean protects(String internalName) {
        if (internalName == null || internalName.isEmpty()) {
            return false;
        }
        for (int i = 0; i < PREFIXES.length; i++) {
            if (internalName.startsWith(PREFIXES[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * 启动早期预钉：从 Mixin jar 里读原始字节，交给 native CFLH 钉住。
     * 必须在 Mixin 引擎类加载前调用（TBAgent.premain 阶段）。
     */
    public static void prePin(AgentConfig cfg) {
        if (!ENABLED || prepinTried) {
            return;
        }
        if (cfg != null && !cfg.enabled) {
            preLog = "agent disabled（不预钉）";
            return;
        }
        if (FOREIGN_JAVAAGENT) {
            prepinTried = true;
            preLog = "检测到其它 javaagent×" + JAVAAGENT_COUNT + " ⇒ 跳过 Mixin 预钉/还原（保留启动器/平台必要补丁；-Dtb.mixinEngineShield=1 可强制）";
            AgentLog.info("[Mixin引擎盾] " + preLog);
            return;
        }
        prepinTried = true;
        try {
            // 幂等；TBAgent 已在附近调用过。若 native 不可用，仍缓存基线为变换期还原用。
            NativeBridge.ensureLoaded();
            File jar = findMixinJar(cfg);
            if (jar != null) {
                jarSource = jar.getAbsolutePath();
                readJar(jar);
            } else {
                jarSource = "未找到（可由 -Dtb.mixinJar 指定）";
            }
            int pinned = ensurePinned();
            preLog = "预钉=" + pinned + "/" + ORIGINALS.size() + "｜native=" + (NativeBridge.loaded() ? "on" : "off");
            AgentLog.info("[Mixin引擎盾] " + (ENABLED ? "启用" : "关闭")
                    + "｜基线 " + ORIGINALS.size() + " 类｜" + preLog + "｜来源=" + jarSource
                    + (NativeBridge.loaded() ? "" : "（native 不可用：仅变换期还原，无法保证抢在对手后手）"));
        } catch (Throwable t) {
            preLog = "预钉异常：" + t;
            AgentLog.info("[Mixin引擎盾] 预钉异常（继续走变换期还原）：" + t);
        }
    }

    /**
     * 变换期入口：对 Mixin 引擎关键类，若当前字节不是原版，直接返回原版字节并再钉一次。
     * 返回 null = 不是受保护类 / 本盾关闭；返回非 null = 使用这份字节。
     */
    public static byte[] guard(ClassLoader loader, String className, byte[] current, Class<?> classBeingRedefined) {
        if (!ENABLED || FOREIGN_JAVAAGENT || className == null || current == null || !protects(className)) {
            return null;
        }
        byte[] original = originals(className, loader);
        if (original == null) {
            if (MISS_LOGGED.add(className)) {
                AgentLog.info("[Mixin引擎盾] 缺少原版基线，放行（无法判定是否被改）：" + className);
            }
            return null;
        }
        if (NativeBridge.loaded()) {
            // 必须在 native 回调前再钉一次：本方法与 Java Instrumentation CFT 链同序；native 回调排在其后。
            try {
                if (NativeBridge.pin(className, original, false)) {
                    if (PINNED.add(className)) {
                        PINNED_COUNT.incrementAndGet();
                    }
                }
            } catch (Throwable ignored) {
                /* native 钉失败不影响变换期还原 */
            }
        }
        if (!Arrays.equals(original, current)) {
            long n = RESTORED.incrementAndGet();
            if (n <= 20 || n % 50 == 0) {
                AgentLog.warn("[Mixin引擎盾] 已还原被改写的 Mixin 引擎类：" + className
                        + "（原版 " + original.length + "B / 当前 " + current.length + "B；累计=" + n
                        + (classBeingRedefined != null ? "；重转换" : "；首载") + "）");
            }
            return original;
        }
        return current;
    }

    /** 重新推送所有已缓存基线的 pin（用于 native 被 unpinAll 后、或周期顶回）。返回本次钉数。 */
    public static int ensurePinned() {
        if (!ENABLED || FOREIGN_JAVAAGENT || !NativeBridge.loaded()) {
            return 0;
        }
        int n = 0;
        try {
            for (Map.Entry<String, byte[]> e : ORIGINALS.entrySet()) {
                try {
                    if (NativeBridge.pin(e.getKey(), e.getValue(), false)) {
                        if (PINNED.add(e.getKey())) {
                            PINNED_COUNT.incrementAndGet();
                        }
                        n++;
                    }
                } catch (Throwable ignored) {
                    /* 单个类失败不影响其他 */
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 可选：给统计/自证行读。 */
    public static String line() {
        return summary();
    }

    // ------------------------------------------------------------------ 基线装载

    private static byte[] originals(String className, ClassLoader loader) {
        byte[] b = ORIGINALS.get(className);
        if (b != null) {
            return b;
        }
        byte[] read = readResource(loader, className);
        if (read != null && read.length >= 16) {
            ORIGINALS.put(className, read);
            return read;
        }
        // 最后再扫一次 Mixin jar（有些类不是从当前 loader 的 resource 暴露的）
        try {
            File jar = findMixinJar(null);
            if (jar != null) {
                readJar(jar);
                b = ORIGINALS.get(className);
                if (b != null) {
                    return b;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static byte[] readResource(ClassLoader loader, String className) {
        String res = className + ".class";
        InputStream in = null;
        try {
            if (loader != null) {
                in = loader.getResourceAsStream(res);
            }
            if (in == null) {
                ClassLoader cl = MixinEngineShield.class.getClassLoader();
                if (cl != null) {
                    in = cl.getResourceAsStream(res);
                }
            }
            if (in == null) {
                in = ClassLoader.getSystemResourceAsStream(res);
            }
            if (in == null) {
                return null;
            }
            return readAll(in);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void readJar(File jar) {
        JarFile jf = null;
        try {
            jf = new JarFile(jar);
            Enumeration<JarEntry> en = jf.entries();
            while (en.hasMoreElements()) {
                JarEntry je = en.nextElement();
                if (je == null || je.isDirectory()) {
                    continue;
                }
                String n = je.getName();
                if (!n.endsWith(".class")) {
                    continue;
                }
                String internal = n.substring(0, n.length() - 6);
                if (!protects(internal) || ORIGINALS.containsKey(internal)) {
                    continue;
                }
                InputStream in = null;
                try {
                    in = jf.getInputStream(je);
                    byte[] b = readAll(in);
                    if (b != null && b.length >= 16) {
                        ORIGINALS.put(internal, b);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (in != null) {
                        try {
                            in.close();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (jf != null) {
                try {
                    jf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static byte[] readAll(InputStream in) {
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 查找 Mixin jar

    private static File findMixinJar(AgentConfig cfg) {
        String prop = System.getProperty("tb.mixinJar", "").trim();
        if (prop.length() > 0) {
            File f = new File(prop);
            if (f.isFile() && containsProbe(f)) {
                return f;
            }
        }
        LinkedHashSet<File> candidates = new LinkedHashSet<File>();
        // 1) 从 cfg.modsDir（.../versions/<ver>/mods）一路向上找 libraries/org/spongepowered/mixin
        if (cfg != null && cfg.modsDir != null && cfg.modsDir.trim().length() > 0) {
            collectUp(new File(cfg.modsDir.trim()), candidates);
        }
        // 2) user.dir 一路向上（FCL 通常是 versions/<ver>，.minecraft/libraries 在上层）
        try {
            collectUp(new File(System.getProperty("user.dir", ".")).getAbsoluteFile(), candidates);
        } catch (Throwable ignored) {
        }
        // 3) ~/.minecraft/libraries
        try {
            addMixinRoot(new File(new File(System.getProperty("user.home", ".")), ".minecraft"), candidates);
        } catch (Throwable ignored) {
        }
        // 4) java.class.path 里的 jar
        try {
            String cp = System.getProperty("java.class.path", "");
            String[] parts = cp.split(java.util.regex.Pattern.quote(File.pathSeparator));
            for (int i = 0; i < parts.length; i++) {
                String s = parts[i];
                if (s == null || !s.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    continue;
                }
                File f = new File(s);
                if (f.isFile()) {
                    candidates.add(f);
                }
            }
        } catch (Throwable ignored) {
        }
        for (File f : candidates) {
            if (f != null && f.isFile() && containsProbe(f)) {
                return f;
            }
        }
        return null;
    }

    private static void collectUp(File start, Set<File> out) {
        try {
            File cur = start;
            for (int i = 0; i < 7 && cur != null; i++, cur = cur.getParentFile()) {
                addMixinRoot(cur, out);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void addMixinRoot(File base, Set<File> out) {
        try {
            if (base == null) {
                return;
            }
            File root = new File(base, "libraries/org/spongepowered/mixin");
            if (!root.isDirectory()) {
                root = new File(base, ".minecraft/libraries/org/spongepowered/mixin");
            }
            if (root.isDirectory()) {
                collectJars(root, out, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectJars(File dir, Set<File> out, int depth) {
        try {
            if (dir == null || depth > 3) {
                return;
            }
            File[] kids = dir.listFiles();
            if (kids == null) {
                return;
            }
            // 先收集文件，再递归子目录（文件名排序保证稳定）
            Arrays.sort(kids, new java.util.Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    String x = a == null ? "" : a.getName();
                    String y = b == null ? "" : b.getName();
                    return y.compareTo(x);
                }
            });
            for (int i = 0; i < kids.length; i++) {
                File k = kids[i];
                if (k == null) {
                    continue;
                }
                if (k.isFile() && k.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    out.add(k);
                } else if (k.isDirectory() && depth < 3) {
                    collectJars(k, out, depth + 1);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean containsProbe(File jar) {
        if (jar == null || !jar.isFile()) {
            return false;
        }
        JarFile jf = null;
        try {
            jf = new JarFile(jar);
            return jf.getEntry(PROBE) != null;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (jf != null) {
                try {
                    jf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
