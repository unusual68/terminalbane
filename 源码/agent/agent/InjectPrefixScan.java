package com.terminalbane.agent;

import java.io.File;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【修626-O · 2026-10-11】**注入前缀自动提取**——把"封对手 Mixin 注入"从"靠人抄前缀"升级为"自动认前缀"。
 *
 * <p><b>要治的问题</b>：外部模组把取消逻辑**注入到原版类**（{@code LivingEntity#m_6469_} 等），注入的
 * handler 方法名统一是 {@code foreign$xxx}。我们今天的做法是**人工把 {@code foreign$*} 写进配置**——
 * 对手下次换个前缀（换个 mixin 前缀/换个 mod）就失效。
 *
 * <p><b>本类的做法（不猜、只认证据）</b>：注入的 handler 在**对手自己的 jar** 里就是同名方法
 * （Mixin 把它整段搬进目标类），所以直接扫**点名目标**的 jar：统计所有 {@code <前缀>$<名字>} 形态的
 * 方法名，取出现次数 ≥ {@link #MIN_HITS} 的前缀 ⇒ 生成 {@code 前缀$*} 规则加进 {@code sealMethods}。
 * 之后既有的"前缀封印"（{@link BytecodeEditor}）会在**原版类**里把这些 handler 全部封成"返回默认值"
 * ⇒ 取消逻辑失效（{@code hurt/die/remove/setHealth} 恢复原版语义）。
 *
 * <p><b>为什么安全</b>：①只扫 {@code drillCovers} 认可的点名 jar；②前缀必须在该 jar 里出现 ≥3 次；
 * ③屏蔽 JDK/编译器合成前缀（{@code lambda}/{@code access}/{@code $values}/{@code val$}/{@code this$}…）
 * 与我方前缀（{@code terminalbane}）。
 */
final class InjectPrefixScan {

    /** 前缀至少出现这么多次才算"注入前缀"（滤掉偶发噪声）。 */
    private static final int MIN_HITS = 3;
    /** 单个 jar 上限（超大包不扫）。 */
    private static final long MAX_JAR = 64L * 1024 * 1024;
    /** 屏蔽：JDK/编译器合成 + 我方前缀。 */
    private static final String[] DENY = {
            "lambda", "access", "values", "deserializeLambda", "SWITCH_TABLE", "val", "this", "terminalbane",
            "handler", "mixinextras", "redirect", "wrap", "synthetic"
    };

    private InjectPrefixScan() {
    }

    static void startOnce(final AgentConfig cfg) {
        // 【修626-AC · 性能】默认**不扫**：反向点名（InjectReverse）会在宿主类上现学现用，
        //   启动期扫全部点名 jar 是重复劳动，且与类加载抢 CPU（实机：进游戏很慢）。
        try {
            if (cfg == null || !cfg.startupPrefixScan) {
                AgentLog.info("[修626-AC 注入前缀] 启动期扫 jar 已关闭（默认）——反向点名按需生效");
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(30000L);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    try {
                        scan(cfg);
                    } catch (Throwable t2) {
                        AgentLog.warn("[修626-O 注入前缀] 扫描失败：" + t2);
                    }
                }
            }, "terminalbane-injectprefix");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    private static void scan(AgentConfig cfg) {
        String mods = cfg == null || cfg.modsDir == null || cfg.modsDir.length() == 0
                ? "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods" : cfg.modsDir;
        File dir = new File(mods);
        File[] jars = dir.listFiles();
        AgentLog.info("[修626-O 注入前缀] 开始扫描点名 jar（目录=" + mods + "，条目="
                + (jars == null ? -1 : jars.length) + "）");
        if (jars == null) {
            return;
        }
        int scanned = 0;
        int added = 0;
        for (int i = 0; i < jars.length; i++) {
            File j = jars[i];
            if (j == null || !j.isFile() || !j.getName().toLowerCase(Locale.ROOT).endsWith(".jar")
                    || j.length() > MAX_JAR) {
                continue;
            }
            try {
                Map<String, Integer> counts = prefixesOf(j, cfg);
                if (counts.isEmpty()) {
                    continue;
                }
                scanned++;
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, Integer> e : counts.entrySet()) {
                    if (e.getValue().intValue() < MIN_HITS) {
                        continue;
                    }
                    String rule = e.getKey() + "$*";
                    if (!cfg.sealMethods.contains(rule)) {
                        cfg.sealMethods.add(rule);
                        added++;
                        if (sb.length() < 200) {
                            sb.append(rule).append("(").append(e.getValue()).append(") ");
                        }
                    }
                }
                if (sb.length() > 0) {
                    AgentLog.warn("[修626-O 注入前缀] 从 " + j.getName() + " 提取到注入前缀 ⇒ 已加入封印："
                            + sb.toString().trim());
                    ActionLedger.record("injectPrefix", j.getName() + " ⇒ " + sb.toString().trim());
                }
            } catch (Throwable ignored) {
            }
        }
        AgentLog.info("[修626-O 注入前缀] 完成：扫描点名 jar " + scanned + " 个，新增封印规则 " + added
                + " 条（sealMethods 共 " + cfg.sealMethods.size() + "）");
    }

    /** 一个 jar 里所有 {@code 前缀$xxx} 形态的方法名前缀计数（只统计点名目标的 jar）。 */
    private static Map<String, Integer> prefixesOf(File jar, AgentConfig cfg) throws Exception {
        return prefixesOf(jar, cfg, false);
    }

    /** @param mixinOnly true = 只扫名字里带 mixin 的条目（注入 handler 只在那里）。 */
    private static Map<String, Integer> prefixesOf(File jar, AgentConfig cfg, boolean mixinOnly) throws Exception {
        Map<String, Integer> out = new HashMap<String, Integer>();
        ZipFile zf = new ZipFile(jar);
        boolean drill = false;
        try {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String n = ze.getName();
                if (n.endsWith(".class") && cfg.drillCovers(n.substring(0, n.length() - 6).replace('/', '.'))) {
                    drill = true;
                    break;
                }
            }
            if (!drill) {
                return out;
            }
            en = zf.entries();
            int seen626 = 0;
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String n = ze.getName();
                if (!n.endsWith(".class")) {
                    continue;
                }
                if (mixinOnly && n.toLowerCase(java.util.Locale.ROOT).indexOf("mixin") < 0) {
                    continue;
                }
                if (!mixinOnly && ++seen626 > 400) {
                    break;   // 退化扫描也限量
                }
                try {
                    final byte[] b = readAll(zf.getInputStream(ze));
                    new ClassReader(b).accept(new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                            int d = name.indexOf('$');
                            if (d > 1) {
                                String p = name.substring(0, d);
                                if (!denied(p)) {
                                    Integer c = out.get(p);
                                    out.put(p, Integer.valueOf(c == null ? 1 : c.intValue() + 1));
                                }
                            }
                            return null;
                        }
                    }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                } catch (Throwable ignored) {
                }
            }
        } finally {
            try {
                zf.close();
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 【修626-AC · 性能】**前缀 → 所属 jar 的一次性索引**。
     *  <p>为什么必须索引：反向点名要对"每个类里发现的候选前缀"反查归属，原先每次都**把点名 jar 全扫一遍**
     *  ⇒ 单类 ≈5 ms（实机表现：进游戏 ~10 分钟）。现在改成**启动后建一次索引**（只扫各 jar 里名字带
     *  {@code mixin} 的条目 —— 注入 handler 只住在那里），之后 O(1) 查表。 */
    private static final java.util.Map<String, String> PREFIX_INDEX =
            new java.util.concurrent.ConcurrentHashMap<String, String>();
    private static volatile boolean INDEX_BUILT = false;
    private static final Object INDEX_LOCK = new Object();
    /** 【修1050】审查 P1-14：后台建索引只启动一次。 */
    private static volatile boolean INDEX_STARTED = false;

    /** 建一次索引（幂等、加锁、串行）。 */
    /** 【修1050】审查 P1-14：索引只建一次的后台触发（幂等）。 */
    private static void startIndexAsync(final AgentConfig cfg) {
        try {
            if (INDEX_STARTED) {
                return;
            }
            synchronized (INDEX_LOCK) {
                if (INDEX_STARTED) {
                    return;
                }
                INDEX_STARTED = true;
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        buildIndexOnce(cfg);
                    }
                }, "tb-prefix-index");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                t.start();
                AgentLog.info("[修1050 前缀索引] 已在后台线程构建（构建完成前 ownerOf 只记账不判定归属）");
            }
        } catch (Throwable ignored) {
        }
    }

    static void buildIndexOnce(AgentConfig cfg) {
        if (INDEX_BUILT) {
            return;
        }
        synchronized (INDEX_LOCK) {
            if (INDEX_BUILT) {
                return;
            }
            long t0 = System.currentTimeMillis();
            int jars = 0;
            int entries = 0;
            try {
                File dir = new File(cfg == null || cfg.modsDir == null || cfg.modsDir.length() == 0
                        ? "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods" : cfg.modsDir);
                File[] all = dir.listFiles();
                if (all != null) {
                    for (int i = 0; i < all.length; i++) {
                        File j = all[i];
                        if (j == null || !j.isFile() || !j.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")
                                || j.length() > MAX_JAR) {
                            continue;
                        }
                        try {
                            Map<String, Integer> m = prefixesOf(j, cfg, true);
                            if (m.isEmpty()) {
                                continue;
                            }
                            jars++;
                            for (String pre : m.keySet()) {
                                if (pre != null && pre.length() >= 2) {
                                    PREFIX_INDEX.put(pre, j.getName());
                                    entries++;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            INDEX_BUILT = true;
            AgentLog.info("[修626-AC 前缀索引] 建索引完成：扫描 " + jars + " 个点名 jar（只扫 mixin 条目）"
                    + "，登记前缀 " + entries + " 条，用时 " + (System.currentTimeMillis() - t0) + " ms");
        }
    }

    /** 【修626-AT · 3+8】把**所有** jar 的类名交给 mod（不限点名）——含 Forge/加载器 jar 里
     *  {@code net/minecraftforge/}/{@code cpw/mods/}/{@code org/spongepowered/} 的类
     *  ⇒ 治"把状态寄存在我们平时不碰的框架/加载器类里"。只看条目名、不解析字节，结果缓存。 */
    private static volatile java.util.List<String> ALL_NAMES = null;

    static java.util.List<String> allClassNames(AgentConfig cfg, int limit) {
        try {
            if (ALL_NAMES != null) {
                return ALL_NAMES;
            }
            java.util.List<String> out = new java.util.ArrayList<String>();
            String mods = cfg == null || cfg.modsDir == null || cfg.modsDir.length() == 0
                    ? "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods" : cfg.modsDir;
            scanJarDir(new java.io.File(mods), null, out, limit);
            // 框架/加载器 jar：只取我们"平时不碰"的那些前缀（风险最高、也最可能被寄存状态）
            java.io.File libs = new java.io.File(mods).getParentFile();
            if (libs != null) {
                scanJarDir(new java.io.File(libs, "libraries"),
                        new String[]{"net/minecraftforge/", "cpw/mods/", "org/spongepowered/",
                                "net/minecraft/", "com/mojang/"},
                        out, limit);
            }
            ALL_NAMES = out;
            AgentLog.info("[修626-AT 静态根·全量] 类名清单已备：" + out.size() + " 个（含框架/加载器 jar）");
            return out;
        } catch (Throwable t) {
            return new java.util.ArrayList<String>();
        }
    }

    /** 递归扫 jar 目录，收集条目里的类名（可按前缀过滤；只看名字）。 */
    private static void scanJarDir(java.io.File dir, String[] prefixes, java.util.List<String> out, int limit) {
        try {
            if (dir == null || !dir.isDirectory() || out.size() >= limit) {
                return;
            }
            java.io.File[] fs = dir.listFiles();
            if (fs == null) {
                return;
            }
            for (int i = 0; i < fs.length && out.size() < limit; i++) {
                java.io.File f = fs[i];
                if (f == null) {
                    continue;
                }
                if (f.isDirectory()) {
                    scanJarDir(f, prefixes, out, limit);
                    continue;
                }
                if (!f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".jar") || f.length() > MAX_JAR) {
                    continue;
                }
                try {
                    java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f);
                    try {
                        java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                        while (en.hasMoreElements() && out.size() < limit) {
                            String n = en.nextElement().getName();
                            if (!n.endsWith(".class")) {
                                continue;
                            }
                            String slash = n.substring(0, n.length() - 6);
                            if (prefixes != null) {
                                boolean ok = false;
                                for (int k = 0; k < prefixes.length; k++) {
                                    if (slash.startsWith(prefixes[k])) {
                                        ok = true;
                                        break;
                                    }
                                }
                                if (!ok) {
                                    continue;
                                }
                            }
                            out.add(slash);
                        }
                    } finally {
                        zf.close();
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修626-AS · C】点名 jar 里的类名清单（只读条目名，缓存）。 */
    private static volatile java.util.List<String> DRILL_NAMES = null;

    static java.util.List<String> drillClassNames(AgentConfig cfg, int limit) {
        try {
            if (DRILL_NAMES != null) {
                return DRILL_NAMES;
            }
            java.util.List<String> out = new java.util.ArrayList<String>();
            java.io.File dir = new java.io.File(cfg == null || cfg.modsDir == null || cfg.modsDir.length() == 0
                    ? "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods" : cfg.modsDir);
            java.io.File[] jars = dir.listFiles();
            if (jars != null) {
                for (int i = 0; i < jars.length && out.size() < limit; i++) {
                    java.io.File j = jars[i];
                    if (j == null || !j.isFile() || !j.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")
                            || j.length() > MAX_JAR) {
                        continue;
                    }
                    try {
                        java.util.zip.ZipFile zf = new java.util.zip.ZipFile(j);
                        try {
                            java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                            boolean drill = false;
                            java.util.List<String> names = new java.util.ArrayList<String>();
                            while (en.hasMoreElements() && names.size() < limit) {
                                String n = en.nextElement().getName();
                                if (!n.endsWith(".class")) {
                                    continue;
                                }
                                String slash = n.substring(0, n.length() - 6);
                                if (cfg != null && cfg.drillCovers(slash.replace('/', '.'))) {
                                    drill = true;
                                }
                                names.add(slash);
                            }
                            if (drill) {
                                out.addAll(names);
                            }
                        } finally {
                            zf.close();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            DRILL_NAMES = out;
            AgentLog.info("[修626-AS C 静态根] 点名类名清单已备：" + out.size() + " 个");
            return out;
        } catch (Throwable t) {
            return new java.util.ArrayList<String>();
        }
    }

    /** 【修626-AA 反向点名】这个前缀属于哪个**点名 jar**（返回 jar 文件名；没有则 null）。
     *  <p>用途：宿主类字节里冒出 {@code foreign$xxx} 这种注入 handler 时，用它反查"是谁注入的"
     *  ⇒ 只需前缀已在某个**点名对手**的 jar 里出现，就当场把这个前缀加进封印规则（见 InjectReverse）。 */
    static String ownerOf(AgentConfig cfg, String prefix) {
        try {
            if (cfg == null || prefix == null || prefix.length() < 2) {
                return null;
            }
            String cached = InjectReverse.cachedOwner(prefix);
            if (cached != null) {
                return cached.isEmpty() ? null : cached;
            }
            // 【修626-AC · 性能】走一次性索引（原来是每次全扫 jar ⇒ 单类 5 ms）
            // 【修1050】审查 P1-14：**索引构建移到后台线程**。
            //   旧实现在 transform 线程上同步遍历 mods/ 下所有 jar、解压、ASM 解析（数百 MB）
            //   ⇒ 类加载被卡住，这是"进游戏很慢"的直接原因之一。
            //   现在：首次命中只**触发**构建，本轮返回 null（"只记账不学"，InjectReverse 不会记错归属）。
            if (!INDEX_BUILT) {
                startIndexAsync(cfg);
                return null;
            }
            String owner = PREFIX_INDEX.get(prefix);
            InjectReverse.rememberOwner(prefix, owner == null ? "" : owner);
            return owner;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean denied(String prefix) {
        String p = prefix.toLowerCase(Locale.ROOT);
        for (int i = 0; i < DENY.length; i++) {
            if (p.equals(DENY[i])) {
                return true;
            }
        }
        return false;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
