package com.terminalbane.core.ledger;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.entity.Entity;

/**
 * 【修914】**结构索引**：按"实体所在 jar 目录"一次性扫描，建立**行为形状**索引。
 *
 * <p>扫描口径（全部与模组名无关）：
 * <ul>
 *   <li>静态字段 / 无参静态方法的返回类型是 {@code Set/Collection/Map} ⇒ 可能是守卫集合或追踪表；</li>
 *   <li>静态方法支持 {@code get(UUID/String/int/long/Object)} 或无参 {@code all()} 且返回引用 ⇒ 可能是真值工厂；</li>
 *   <li>类里出现 {@code float} 字段且名字像血量 ⇒ 字段镜像候选；</li>
 *   <li>类里出现 {@code damage/setHealth/kill/hurt/remove} ⇒ 落点候选。</li>
 * </ul>
 *
 * <p>成本纪律：每个**目录**只扫一次（≤12 jar、≤600 类、耗时目标 ≤40ms），热路径只查缓存。
 * 类一律 {@code Class.forName(name, false, loader)} 加载（**不初始化**，避免触发目标静态块）。
 */
public final class ModuleIndex {

    /** 一个静态钩子（集合/映射/工厂）。 */
    public static final class Hook {
        public final String ownerClass;
        public final String member;
        public final int kind;      // 0=静态字段集合 1=静态方法集合 2=无参工厂 3=单参工厂
        public final Class<?> rawType;
        /** 集合/映射的元素（或键）类型；null = 未知（**未知时不写**，防止把 UUID 写进 Set&lt;Integer&gt; 崩掉对方）。 */
        public final Class<?> elemType;

        Hook(String ownerClass, String member, int kind, Class<?> rawType, Class<?> elemType) {
            this.ownerClass = ownerClass;
            this.member = member;
            this.kind = kind;
            this.rawType = rawType;
            this.elemType = elemType;
        }
    }

    /** 一个类的结构画像。 */
    public static final class ClassModel {
        public final String name;
        public final boolean hidden;
        public final Class<?> ref;
        public final List<Hook> hooks = new ArrayList<Hook>();
        public final List<String> floatFields = new ArrayList<String>();
        public final List<String> landingMethods = new ArrayList<String>();

        ClassModel(String name, boolean hidden, Class<?> ref) {
            this.name = name;
            this.hidden = hidden;
            this.ref = ref;
        }
    }

    /** 一个目录的索引结果。 */
    public static final class JarModel {
        public final String dir;
        public final List<ClassModel> classes = new ArrayList<ClassModel>();

        JarModel(String dir) {
            this.dir = dir;
        }

        public boolean hasHooks() {
            for (ClassModel c : classes) {
                if (!c.hooks.isEmpty()) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 【修935】索引粒度 = **单个 jar**（旧实现按目录，导致 mods/ 下所有模组混成一个模型）。 */
    private static final Map<String, JarModel> BY_JAR =
            new java.util.concurrent.ConcurrentHashMap<String, JarModel>();
    /** 【修1218】后台预索引：实体刚加入世界时就把它的 jar 在后台线程索引好，
     * 避免玩家第一次砍它时在服务端线程同步加载一整个模组 jar（实机 某状态模组 166 类约 2 秒）。 */
    private static final Map<String, java.util.concurrent.FutureTask<JarModel>> WARMING =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.FutureTask<JarModel>>();

    private ModuleIndex() {
    }

    /** 【修1218】实体一进世界就在后台预索引它所在 jar；已索引/正在索引则直接返回。 */
    public static void prewarmAsync(Entity target) {
        if (target != null) {
            prewarmAsync(target.getClass());
        }
    }

    public static void prewarmAsync(Class<?> c) {
        try {
            if (c == null || isFrameworkClass(c)) {
                return;
            }
            String jar = jarOf(c);
            if (jar == null || BY_JAR.containsKey(jar) || WARMING.containsKey(jar)) {
                return;
            }
            final ClassLoader cl = c.getClassLoader();
            final String jarPath = jar;
            final Class<?> entityClass = c;
            java.util.concurrent.FutureTask<JarModel> task =
                    new java.util.concurrent.FutureTask<JarModel>(() -> {
                        long t0 = System.nanoTime();
                        JarModel m = scan(jarPath, cl);
                        BY_JAR.putIfAbsent(jarPath, m);
                        com.terminalbane.core.GuardEvents.reportThrottled("moduleWarmDone:" + jarPath,
                                "[修1218 结构预索引] 后台完成｜jar=" + new java.io.File(jarPath).getName()
                                        + "｜类=" + m.classes.size()
                                        + "｜耗时=" + (System.nanoTime() - t0) / 1_000_000L + "ms");
                        return m;
                    });
            if (WARMING.putIfAbsent(jarPath, task) != null) {
                return;
            }
            com.terminalbane.core.GuardEvents.reportThrottled("moduleWarmStart:" + jarPath,
                    "[修1218 结构预索引] 后台开始｜jar=" + new java.io.File(jarPath).getName()
                            + "｜实体类=" + entityClass.getSimpleName());
            Thread t = new Thread(task, "TB-ModuleIndex-Warm");
            t.setDaemon(true);
            t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
            t.start();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ModuleIndex.prewarmAsync", t);
        }
    }

    /** 取该实体所在目录的索引（首次调用会对该目录做一次扫描）。 */
    public static JarModel of(Entity target) {
        return target == null ? null : ofClass(target.getClass());
    }

    /** 【修1105】原版/Forge/JDK 类所在 jar 不可能有对手的镜像钩子 —— 跳过整 jar 扫描。
     *  实机：对 Zombie 调 {@link #of(Entity)} ⇒ client-srg.jar 1500 类反射索引 ≈4.6s 服务端停摆。 */
    private static boolean isFrameworkClass(Class<?> c) {
        String n = c == null ? "" : c.getName();
        return n.startsWith("net.minecraft.") || n.startsWith("net.minecraftforge.")
                || n.startsWith("com.mojang.") || n.startsWith("java.") || n.startsWith("jdk.")
                || n.startsWith("sun.") || n.startsWith("cpw.mods.") || n.startsWith("org.lwjgl.")
                || n.startsWith("io.netty.") || n.startsWith("it.unimi.");
    }

    /** 【修935】按**类所在 jar** 取模型（每个 jar 独立索引，互不污染）。 */
    public static JarModel ofClass(Class<?> c) {
        if (c == null || isFrameworkClass(c)) {
            return null;
        }
        String jar = jarOf(c);
        if (jar == null) {
            return null;
        }
        JarModel m = BY_JAR.get(jar);
        if (m != null) {
            return m;
        }
        // 【修1218】后台预索引已在进行 ⇒ 等它完成，不重复扫一遍。实体进世界到被攻击
        // 通常间隔数秒，预索引完成后这里直接命中缓存，服务端线程无需再付类加载成本。
        long askNanos = System.nanoTime();
        java.util.concurrent.FutureTask<JarModel> warm = WARMING.get(jar);
        if (warm != null) {
            try {
                m = warm.get();
            } catch (Throwable ignored) {
                m = null;
            }
            long waitMs = (System.nanoTime() - askNanos) / 1_000_000L;
            if (waitMs >= 20L) {
                com.terminalbane.core.GuardEvents.reportThrottled("moduleWait:" + jar,
                        "[修1218 索引等待] 主线程等待后台预索引=" + waitMs + "ms｜jar="
                                + new java.io.File(jar).getName());
            }
            if (m != null) {
                BY_JAR.putIfAbsent(jar, m);
                return m;
            }
        }
        long scan0 = System.nanoTime();
        m = scan(jar, c.getClassLoader());
        long scanMs = (System.nanoTime() - scan0) / 1_000_000L;
        BY_JAR.put(jar, m);
        if (scanMs >= 8L) {
            com.terminalbane.core.GuardEvents.reportThrottled("moduleSyncScan:" + jar,
                    "[修1218 结构索引] 前台同步扫描（预索引未命中）｜jar="
                            + new java.io.File(jar).getName() + "｜耗时=" + scanMs + "ms");
        }
        return m;
    }

    /** 【修1218】从已预索引模型里直接取某包下的类引用（后台线程已加载完毕，主线程零扫描/零类加载）。 */
    public static java.util.List<Class<?>> cachedClassesInPackage(Class<?> anchor, String pkg) {
        try {
            if (anchor == null || pkg == null || pkg.isEmpty()) {
                return null;
            }
            String jar = jarOf(anchor);
            JarModel m = jar == null ? null : BY_JAR.get(jar);
            if (m == null) {
                return null;
            }
            String prefix = pkg + ".";
            java.util.List<Class<?>> out = new java.util.ArrayList<Class<?>>();
            for (ClassModel cm : m.classes) {
                if (cm.ref == null || cm.name == null || cm.hidden) {
                    continue;
                }
                if (!cm.name.startsWith(prefix)) {
                    continue;
                }
                if (cm.name.indexOf('.', prefix.length()) >= 0 || cm.name.indexOf('$') >= 0) {
                    continue;
                }
                out.add(cm.ref);
            }
            return out.isEmpty() ? null : out;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【修935】类所在的 jar 文件路径（不是目录！）。
     *
     * <p>【修947】★FML 的 CodeSource 不是普通 file: URL★ —— securejarhandler 给的是
     * {@code union:/…/xxx.jar%23129!/}（release 后缀 {@code #129} + {@code !/} 结尾）。
     * 旧实现 {@code new File(URI.create("file:" + getPath()))} 得到的是
     * {@code …/xxx.jar#129!} 这种**不存在的路径**，于是 {@link #scan} 的 `f.isFile()`
     * 直接 false ⇒ **每个 jar 的索引永远是空的** ⇒ id-form-setter / id-table /
     * kernel-clamp 等结构适配器全部恒 {@code n}，而日志里连一行 `[修935 结构索引]` 都没有。
     * 实测：FML 的 union URL 带有 `#版本!` 后缀，必须归一成真实文件路径。
     */
    public static String jarOf(Class<?> c) {
        try {
            if (c == null) {
                return null;
            }
            java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            return resolvePath(cs.getLocation().toString());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【修947】原始 CodeSource → 真实路径（热路径缓存，避免每刀都拼字符串）。 */
    private static final Map<String, String> RESOLVED = new java.util.concurrent.ConcurrentHashMap<String, String>();

    /** 【修947】把 FML/URL 形式的 CodeSource 归一成真实文件路径（并留证：原始 → 解析）。 */
    /** 【修999】把 %XX（UTF-8）还原；'+' 保持原样（路径里合法）。 */
    private static String percentDecode(String s) {
        try {
            if (s == null || s.indexOf('%') < 0) {
                return s;
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(s.length());
            for (int i = 0; i < s.length(); ) {
                char c = s.charAt(i);
                if (c == '%' && i + 2 < s.length()) {
                    int hi = Character.digit(s.charAt(i + 1), 16);
                    int lo = Character.digit(s.charAt(i + 2), 16);
                    if (hi >= 0 && lo >= 0) {
                        out.write((hi << 4) + lo);
                        i += 3;
                        continue;
                    }
                }
                out.write(String.valueOf(c).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                i++;
            }
            return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return s;
        }
    }

    static String resolvePath(String raw) {
        String cached = RESOLVED.get(raw);
        if (cached != null) {
            return cached;
        }
        String s = String.valueOf(raw);
        // union:/…（FML securejarhandler）、jar:file:/…、file:/…
        if (s.startsWith("union:")) {
            s = s.substring("union:".length());
        } else if (s.startsWith("jar:")) {
            s = s.substring("jar:".length());
        }
        if (s.startsWith("file:")) {
            s = s.substring("file:".length());
        }
        int bang = s.indexOf('!');
        if (bang >= 0) {
            s = s.substring(0, bang);
        }
        // 【修999】完整百分号解码（UTF-8），但不动 '+'：实机 NoSuchFileException 的元凶是
        //   外部模组 的 jar 名里方括号被编码成 %5B/%5D 后没解码，路径找不到 ⇒ 适配器整条降级。
        s = percentDecode(s);
        // securejarhandler 的 release 后缀：#129 / #129!
        s = s.replaceAll("#[0-9]+!?$", "");
        s = s.replaceAll("!+$", "");
        java.io.File f = new java.io.File(s);
        String resolved;
        if (f.isFile()) {
            resolved = f.getAbsolutePath();
        } else {
            // 兜底：路径仍带尾巴 ⇒ 逐级向上找第一个真实文件
            java.io.File p = f;
            while (p != null && !p.isFile()) {
                p = p.getParentFile();
            }
            resolved = p != null ? p.getAbsolutePath() : f.getAbsolutePath();
        }
        boolean ok = new java.io.File(resolved).isFile();
        RESOLVED.put(raw, resolved);
        com.terminalbane.core.GuardEvents.reportThrottled("jarPath:" + raw,
                "[修947 结构索引] 路径归一｜原始=" + raw + "｜解析=" + resolved + "｜存在=" + (ok ? "是" : "否"));
        return resolved;
    }

    /** 按类取所在目录（供"是不是我自己"判定用）。 */
    public static String dirOf(Class<?> c, Object ignored) {
        try {
            String jar = jarOf(c);
            if (jar == null) {
                return null;
            }
            java.io.File f = new java.io.File(jar);
            return f.isDirectory() ? f.getAbsolutePath()
                    : (f.getParentFile() == null ? null : f.getParentFile().getAbsolutePath());
        } catch (Throwable t) {
            return null;
        }
    }

    public static String dirOf(Entity e) {
        try {
            return e == null ? null : dirOf(e.getClass(), null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static JarModel scan(String jarPath, ClassLoader cl) {
        JarModel model = new JarModel(jarPath);
        long scanStart = System.nanoTime();
        long loadNanos = 0L;
        long inspectNanos = 0L;
        try {
            java.io.File f = new java.io.File(jarPath);
            if (!f.isFile()) {
                // 【修947】旧实现在这里**静默 return 空模型** ⇒ 所有结构适配器恒 n 且无日志。
                com.terminalbane.core.GuardEvents.reportThrottled("moduleIndexFail:" + jarPath,
                        "[修947 结构索引] ❌ 不是文件，索引为空｜path=" + jarPath);
                return model;
            }
            try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f)) {
                // 【修944】★两遍扫描：关键字类优先★
                //   大型模组 jar 的类数可能超过上限；按通用语义（manager/registry/store 等）优先索引，
                //   避免关键状态类因 zip 顺序被截断。
                java.util.List<String> paths = new java.util.ArrayList<String>();
                java.util.Enumeration<? extends java.util.zip.ZipEntry> en0 = zf.entries();
                while (en0.hasMoreElements()) {
                    String p0 = en0.nextElement().getName();
                    if (p0.endsWith(".class") && !p0.contains("$")) {
                        paths.add(p0);
                    }
                }
                paths.sort((a, b) -> Integer.compare(score(a), score(b)) * -1);
                java.util.Enumeration<? extends java.util.zip.ZipEntry> en =
                        java.util.Collections.enumeration(java.util.Collections.emptyList());
                for (String path : paths) {
                    if (model.classes.size() >= 1500) {
                        break;
                    }
                    Class<?> c;
                    long load0 = System.nanoTime();
                    try {
                        c = Class.forName(path.substring(0, path.length() - 6).replace('/', '.'),
                                false, cl);
                    } catch (Throwable ignored) {
                        loadNanos += System.nanoTime() - load0;
                        continue;
                    }
                    loadNanos += System.nanoTime() - load0;
                    long inspect0 = System.nanoTime();
                    ClassModel cm = inspect(c);
                    inspectNanos += System.nanoTime() - inspect0;
                    if (cm != null) {
                        model.classes.add(cm);
                    }
                }
            }
            long totalMs = (System.nanoTime() - scanStart) / 1_000_000L;
            com.terminalbane.core.GuardEvents.reportThrottled("moduleIndex:" + jarPath,
                    "[修935 结构索引] " + f.getName() + " ⇒ 类=" + model.classes.size()
                            + "｜带钩子=" + (model.hasHooks() ? "是" : "否")
                            + "｜耗时=" + totalMs + "ms(加载=" + loadNanos / 1_000_000L
                            + "ms/检查=" + inspectNanos / 1_000_000L + "ms)");
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("ModuleIndex.scan", t);
        }
        return model;
    }

    /** 【修944】类名"像管理器/注册表/内核/状态存储"的优先索引（通用结构，不点名第三方）。 */
    private static int score(String path) {
        String p = path.toLowerCase(java.util.Locale.ROOT);
        int sc = 0;
        if (p.contains("manager") || p.contains("registry")
                || p.contains("store") || p.contains("kernel") || p.contains("core")
                || p.contains("anchor") || p.contains("capacit")) {
            sc += 10;
        }
        if (p.contains("entity")) {
            sc += 3;
        }
        return sc;
    }

    private static ClassModel inspect(Class<?> c) {
        try {
            ClassModel cm = new ClassModel(c.getName(), c.isHidden(), c);
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> t = f.getType();
                if (Set.class.isAssignableFrom(t) || Collection.class.isAssignableFrom(t)
                        || Map.class.isAssignableFrom(t)) {
                    cm.hooks.add(new Hook(c.getName(), f.getName(), 0, t, elemOf(f.getGenericType())));
                    continue;
                }
                if (t == float.class || t == Float.class) {
                    cm.floatFields.add(f.getName());
                }
            }
            for (Method m : c.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Class<?> rt = m.getReturnType();
                boolean coll = Set.class.isAssignableFrom(rt) || Collection.class.isAssignableFrom(rt)
                        || Map.class.isAssignableFrom(rt);
                if (coll && m.getParameterCount() == 0) {
                    cm.hooks.add(new Hook(c.getName(), m.getName(), 1, rt, elemOf(m.getGenericReturnType())));
                    continue;
                }
                if (m.getParameterCount() == 0 && rt != void.class && !rt.isPrimitive()) {
                    cm.hooks.add(new Hook(c.getName(), m.getName(), 2, rt, null));
                } else if (m.getParameterCount() == 1 && rt != void.class && !rt.isPrimitive()) {
                    Class<?> p = m.getParameterTypes()[0];
                    if (p == java.util.UUID.class || p == int.class || p == Integer.class
                            || p == long.class || p == Long.class || p == String.class
                            || p == Object.class || Entity.class.isAssignableFrom(p)) {
                        cm.hooks.add(new Hook(c.getName(), m.getName(), 3, rt, null));
                    }
                }
            }
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers()) && (f.getType() == float.class || f.getType() == Float.class)) {
                    cm.floatFields.add(f.getName());
                }
            }
            for (Method m : c.getDeclaredMethods()) {
                String n = m.getName();
                if (n.startsWith("setHealth") || n.startsWith("damage") || n.startsWith("kill")
                        || n.startsWith("hurt") || n.equals("remove") || n.startsWith("m_21153_")
                        || n.startsWith("m_6469_") || n.startsWith("m_6074_") || n.startsWith("m_142687_")) {
                    cm.landingMethods.add(n + "/" + m.getParameterCount());
                }
            }
            return cm;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从泛型类型里取"元素/键类型"：Set&lt;T&gt;/Collection&lt;T&gt; 取 T，Map&lt;K,V&gt; 取 K；取不到返回 null。 */
    private static Class<?> elemOf(java.lang.reflect.Type t) {
        try {
            if (t instanceof java.lang.reflect.ParameterizedType pt && pt.getActualTypeArguments().length > 0) {
                java.lang.reflect.Type a = pt.getActualTypeArguments()[0];
                if (a instanceof Class<?> c) {
                    return c;
                }
                if (a instanceof java.lang.reflect.ParameterizedType p2
                        && p2.getRawType() instanceof Class<?> raw) {
                    return raw;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return null;
    }

    /** 【修934】已索引的目录清单（守方扫描用）。 */
    public static java.util.Set<String> jars() {
        return new java.util.LinkedHashSet<String>(BY_JAR.keySet());
    }

    /** 【修934】按目录取已有模型（没有就返回 null，不触发扫描）。 */
    public static JarModel modelOf(String jar) {
        return jar == null ? null : BY_JAR.get(jar);
    }

    /** 【修934】主动索引一个目录（守方扫描首次运行用）。 */
    public static JarModel modelOfJarDir(String jar, ClassLoader cl) {
        if (jar == null) {
            return null;
        }
        JarModel m = BY_JAR.get(jar);
        if (m != null) {
            return m;
        }
        m = scan(jar, cl);
        BY_JAR.put(jar, m);
        return m;
    }

    public static void clear() {
        BY_JAR.clear();
        WARMING.clear();
    }

    public static String line() {
        int hooks = 0;
        for (JarModel m : BY_JAR.values()) {
            for (ClassModel c : m.classes) {
                hooks += c.hooks.size();
            }
        }
        return "结构索引=jar" + BY_JAR.size() + "/钩子" + hooks;
    }
}
