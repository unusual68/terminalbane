package com.terminalbane.core;

import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.io.File;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 【20261225 · 通用“外壳型 Boss”适配】不点名任何模组 / 包 / 类 / 存档路径。
 *
 * <p><b>识别的结构（全部来自运行时对象图与字段类型，不看名字）：</b>
 * <ol>
 *   <li>一个第三方 {@link Entity}（非原版 / 非我方 / 非玩家）持有<b>非 Entity 类型</b>的控制器对象字段
 *       （沿父类向上找，到原版基类为止）；</li>
 *   <li>该控制器对象<b>自身或父类</b>声明了 {@code ServerBossEvent}（或子类）类型的字段
 *       —— 说明它是“Boss 控制器”，而不是普通数据对象；</li>
 *   <li>某个<b>与控制器/代理同包</b>（先同包，找不到再逐级父包最多 2 层）的已加载类，其
 *       {@code static} 的 {@code Collection}/{@code List}/{@code Set}/{@code Map} 字段里，
 *       用<b>对象身份（==）</b>装着该控制器。</li>
 * </ol>
 * 三条同时满足才判为“外壳型 Boss 的代理实体”。找不到静态集合就保守返回 false，避免误伤正常实体。
 *
 * <p><b>为什么不能走常规实体处理：</b>这类 Boss 的“真身”是静态集合里的普通 Java 对象（没有血量），
 * 画面由渲染事件每帧从集合现造一个假实体来画；实体表里的代理只是壳（常见覆写：受伤取消、血量取最大值、
 * 移除无效）。只改代理的血/只把代理从实体表摘掉，会出现“屏幕上还在、实体表里没有、控制器不再重建代理”的
 * 幽灵态。唯一可靠的击杀开关是把控制器从静态集合里移除，并同步隐藏 Boss 血条、按对象身份摘掉代理。
 *
 * <p><b>移除方式：</b>静态集合可能是重写过 remove/clear/removeIf 的门禁子类，直接调会被静默拒绝；
 * 因此只对 {@code java.util.ArrayList} 系使用 {@link UnsafeKit#removeWhereFromArrayList} 直接改内部
 * elementData/size/modCount（绕开所有被覆写的方法）。集合不是 ArrayList 或手术失败时只记录并跳过，
 * 绝不退化为调用可能被覆写的 remove/clear。
 *
 * <p><b>发现来源与缓存：</b>已加载类名来自我方 agent 的只读快照接口（反射调用，不点名目标模组）；
 * 取不到时回退按控制器类的 CodeSource（jar）枚举同包类名。每类发现结果有界缓存（正结果常驻、
 * 负结果限时重试），避免每次扫描都枚举类。
 *
 * <p><b>触发时机：</b>不做启动/定时清扫，只在 {@link SwordSweep#sweepNow}（挥剑）与
 * {@link MassKill}（全维度/范围/类型等清除）里按需调用。
 */
public final class ShellBossCustody {

    /** 我方 agent 的只读已加载类名快照（不点名目标模组；仅用于缩小候选类范围）。 */
    private static final String AGENT_CLASS = "com.terminalbane.agent.TBAgent";
    private static final String AGENT_SNAPSHOT_METHOD = "loadedClassNamesSnapshot";

    private static final int CACHE_LIMIT = 256;
    private static final int SUB_CACHE_LIMIT = 512;
    /** 看到“候选控制器字段”但没找到静态集合：15 秒后可重试（可能类/集合稍后才加载）。 */
    private static final long NEG_TTL_MS = 15_000L;
    /** 连候选对象都没有：60 秒后重试即可。 */
    private static final long NO_CANDIDATE_TTL_MS = 60_000L;
    /** 已加载类名快照本地缓存时间。 */
    private static final long NAMES_TTL_MS = 1_000L;
    /** 无正缓存时，挥剑路径发现代理的扫描节流。 */
    private static final long DISCOVERY_SCAN_THROTTLE_MS = 400L;

    /** 非第三方类前缀（原版/Forge/我方/JDK/常用库）。 */
    private static final String[] PLATFORM_PREFIXES = {
            "net.minecraft.", "net.minecraftforge.", "com.terminalbane.", "java.", "javax.", "jdk.",
            "sun.", "com.sun.", "cpw.mods.", "org.spongepowered.", "com.mojang.", "io.netty.",
            "it.unimi.", "org.lwjgl.", "org.apache.", "com.google.", "org.slf4j.", "kotlin.", "scala."
    };

    /** 代理类 → 发现结果（有界；正/负都缓存，负结果按 TTL 重试）。 */
    private static final Map<Class<?>, Discovery> PROXY_CACHE = new ConcurrentHashMap<Class<?>, Discovery>();
    private static final Map<Class<?>, List<Field>> BOSS_FIELDS_CACHE = new ConcurrentHashMap<Class<?>, List<Field>>();
    private static final Map<Class<?>, List<Field>> ENTITY_FIELDS_CACHE = new ConcurrentHashMap<Class<?>, List<Field>>();
    private static final Map<Class<?>, PosAccessor> POS_CACHE = new ConcurrentHashMap<Class<?>, PosAccessor>();

    private static volatile boolean agentProbeDone = false;
    private static volatile Method agentSnapshotMethod;
    private static volatile List<String> namesCache;
    private static volatile long namesStamp;
    private static volatile long lastDiscoveryScanMs;

    private ShellBossCustody() {
    }

    // ================= 对外 API =================

    /**
     * 是否“外壳型 Boss”的代理实体（代理持有 Boss 控制器字段，且控制器被同包静态集合持有）。
     * <p>非第三方类/玩家直接 false；第三方类按 Class 缓存，未命中时做一次结构发现。
     */
    public static boolean isShellProxy(Entity e) {
        if (e == null) {
            return false;
        }
        try {
            Class<?> c = e.getClass();
            if (!isThirdPartyClass(c) || e instanceof Player) {
                return false;
            }
            long now = System.currentTimeMillis();
            Discovery d = PROXY_CACHE.get(c);
            if (d != null) {
                if (d.positive()) {
                    d.noteProxy(e);
                    return true;
                }
                if (now - d.stamp < d.retryMs) {
                    return false;
                }
            }
            d = discover(c, e);
            putBounded(PROXY_CACHE, c, d);
            return d.positive();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 清除本维度发现到的全部外壳控制器：从静态集合移除控制器（ArrayList 内部手术）、隐藏 Boss 血条、
     * 按对象身份摘掉对应代理。静态集合为空/没有发现时返回 0。
     *
     * @return 实际清掉的控制器数量
     */
    public static int clearAll(ServerLevel level) {
        try {
            if (level == null) {
                return 0;
            }
            // 全维度触发较稀疏：总是扫一遍当前维度的实体来发现/刷新代理，并拿到代理清单用于摘除。
            List<Entity> scanned = scanLevelProxies(level);
            List<Discovery> positives = positiveDiscoveries();
            if (positives.isEmpty() && scanned.isEmpty()) {
                return 0;
            }
            return clearControllers(level, null, scanned, positives, "全维度清除");
        } catch (Throwable t) {
            SilentWatch.count("ShellBossCustody.clearAll", t);
            return 0;
        }
    }

    /**
     * 挥剑触发：在玩家附近（距离 + 水平夹角，口径同扇形判定）找控制器并清掉。
     * <p>控制器坐标通过反射读取（getX/getY/getZ、Vec3 字段 pos / getPos、或 x/y/z 字段），
     * 绝不调用会被“受保护玩家参数”拦截的 distanceTo 类方法。即使当前世界没有代理实体，
     * 只要缓存集合里的控制器位置命中，也一样能清。
     *
     * @return 实际清掉的控制器数量（0 = 未命中/失败）
     */
    public static int trySwingKill(ServerPlayer player, double range, double halfAngleDeg) {
        try {
            if (player == null || !(range > 0.0D)) {
                return 0;
            }
            if (!(player.level() instanceof ServerLevel) || player.level().isClientSide()) {
                return 0;
            }
            ServerLevel level = (ServerLevel) player.level();
            // 挥剑路径也刷新“当前世界代理”（有节流，避免每刀全量扫）；拿到代理清单后
            // 即使缓存为空也能立刻发现结构，缓存已有则用于同步摘掉本轮仍存活的代理。
            List<Entity> scanned = null;
            long scanNow = System.currentTimeMillis();
            if (scanNow - lastDiscoveryScanMs >= DISCOVERY_SCAN_THROTTLE_MS) {
                lastDiscoveryScanMs = scanNow;
                scanned = scanLevelProxies(level);
            }
            List<Discovery> positives = positiveDiscoveries();
            if (positives.isEmpty()) {
                return 0;
            }
            double r = Math.min(2048.0D, range);
            double ang = Math.max(0.0D, Math.min(180.0D, halfAngleDeg));
            Vec3 ppos = player.position();
            double yaw = Math.toRadians(player.getYRot());
            double fx = -Math.sin(yaw);
            double fz = Math.cos(yaw);
            double minDot = Math.cos(Math.toRadians(ang));
            double r2 = r * r;

            IdentityHashMap<Object, Boolean> matched = new IdentityHashMap<Object, Boolean>();
            IdentityHashMap<Object, Boolean> controllers = collectControllerInstances(positives);
            for (Object c : controllers.keySet()) {
                Vec3 wp = controllerPos(c);
                if (wp == null) {
                    continue;
                }
                double dx = wp.x - ppos.x;
                double dy = wp.y - ppos.y;
                double dz = wp.z - ppos.z;
                if (dx * dx + dy * dy + dz * dz > r2) {
                    continue;
                }
                double horiz = Math.sqrt(dx * dx + dz * dz);
                if (horiz > 1.0E-6D) {
                    double dot = (dx * fx + dz * fz) / horiz;
                    if (dot + 1.0E-12D < minDot) {
                        continue;
                    }
                }
                matched.put(c, Boolean.TRUE);
            }
            if (matched.isEmpty()) {
                return 0;
            }
            return clearControllers(level, matched, scanned, positives, "挥剑");
        } catch (Throwable t) {
            SilentWatch.count("ShellBossCustody.trySwingKill", t);
            return 0;
        }
    }

    // ================= 结构发现 =================

    private static Discovery discover(Class<?> proxyClass, Entity instance) {
        long now = System.currentTimeMillis();
        try {
            boolean sawCandidate = false;
            for (Field f : instanceFieldsUpToPlatform(proxyClass)) {
                if (f.getType().isPrimitive()) {
                    continue;
                }
                Object val;
                try {
                    f.setAccessible(true);
                    val = instance == null ? null : f.get(instance);
                } catch (Throwable ignored) {
                    continue;
                }
                if (val == null || val instanceof Entity) {
                    continue;
                }
                Class<?> cc = val.getClass();
                if (!isThirdPartyClass(cc)) {
                    continue;
                }
                sawCandidate = true;
                List<Field> barFields = bossEventFields(cc);
                if (barFields.isEmpty()) {
                    continue; // 不是“Boss 控制器”
                }
                List<Holder> holders = findHolders(cc, val, proxyClass);
                if (holders.isEmpty()) {
                    continue; // 没有静态集合持有它 ⇒ 保守不认
                }
                Discovery d = new Discovery(proxyClass, cc, f, barFields, entityRefFields(cc),
                        holders, now, 0L);
                d.noteProxy(instance);
                return d;
            }
            long retry = sawCandidate ? NEG_TTL_MS : NO_CANDIDATE_TTL_MS;
            return new Discovery(proxyClass, null, null, null, null, null, now, retry);
        } catch (Throwable t) {
            SilentWatch.count("ShellBossCustody.discover", t);
            return new Discovery(proxyClass, null, null, null, null, null, now, NEG_TTL_MS);
        }
    }

    /** 在控制器/代理的同包及其父包（最多 2 层）里找“static 集合字段装着控制器”的类。 */
    private static List<Holder> findHolders(Class<?> controllerClass, Object controllerObj, Class<?> proxyClass) {
        List<String> packages = searchPackages(controllerClass, proxyClass);
        if (packages.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> allNames = loadedClassNames();
        ClassLoader loader = loaderFor(proxyClass, controllerClass);
        String controllerName = controllerClass.getName();
        String proxyName = proxyClass.getName();
        for (String pkg : packages) {
            List<String> names = allNames;
            if (names == null || names.isEmpty() || !containsPackage(names, pkg)) {
                List<String> jarNames = jarClassNames(controllerClass, pkg);
                if (jarNames != null && !jarNames.isEmpty()) {
                    names = jarNames;
                }
            }
            if (names == null || names.isEmpty()) {
                continue;
            }
            List<Holder> found = new ArrayList<Holder>();
            for (String cn : names) {
                if (cn == null || !packageOf(cn).equals(pkg)) {
                    continue;
                }
                if (cn.equals(controllerName) || cn.equals(proxyName)) {
                    continue;
                }
                Class<?> c;
                try {
                    c = Class.forName(cn, false, loader);
                } catch (Throwable ignored) {
                    continue;
                }
                Field[] fields;
                try {
                    fields = c.getDeclaredFields();
                } catch (Throwable ignored) {
                    continue;
                }
                for (Field f : fields) {
                    if (!Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (!(Collection.class.isAssignableFrom(ft) || Map.class.isAssignableFrom(ft))) {
                        continue;
                    }
                    Object value;
                    try {
                        f.setAccessible(true);
                        value = f.get(null);
                    } catch (Throwable ignored) {
                        continue;
                    }
                    if (value == null || !containsIdentity(value, controllerObj)) {
                        continue;
                    }
                    if (!hasHolder(found, value)) {
                        found.add(new Holder(c, f, value));
                    }
                }
            }
            if (!found.isEmpty()) {
                return found;
            }
        }
        return Collections.emptyList();
    }

    private static List<String> searchPackages(Class<?> controllerClass, Class<?> proxyClass) {
        List<String> out = new ArrayList<String>(6);
        String c = packageOf(controllerClass.getName());
        String p = proxyClass == null ? "" : packageOf(proxyClass.getName());
        addPackage(out, c);
        addPackage(out, p);
        for (int depth = 1; depth <= 2; depth++) {
            c = parentPackage(c);
            p = parentPackage(p);
            addPackage(out, c);
            addPackage(out, p);
        }
        return out;
    }

    private static void addPackage(List<String> out, String pkg) {
        if (pkg != null && !pkg.isEmpty() && !out.contains(pkg)) {
            out.add(pkg);
        }
    }

    private static String parentPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        int i = pkg.lastIndexOf('.');
        return i > 0 ? pkg.substring(0, i) : null;
    }

    private static boolean containsPackage(List<String> names, String pkg) {
        try {
            for (String n : names) {
                if (n != null && packageOf(n).equals(pkg)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String packageOf(String className) {
        if (className == null) {
            return "";
        }
        int i = className.lastIndexOf('.');
        return i > 0 ? className.substring(0, i) : "";
    }

    private static ClassLoader loaderFor(Class<?> proxyClass, Class<?> controllerClass) {
        ClassLoader cl = proxyClass == null ? null : proxyClass.getClassLoader();
        if (cl == null) {
            cl = controllerClass == null ? null : controllerClass.getClassLoader();
        }
        if (cl == null) {
            cl = ShellBossCustody.class.getClassLoader();
        }
        return cl;
    }

    /**
     * 我方 agent 暴露的只读已加载类名快照；拿不到（旧 agent/未加载）返回 null，由调用方回退 jar 枚举。
     */
    private static List<String> loadedClassNames() {
        long now = System.currentTimeMillis();
        List<String> cached = namesCache;
        if (cached != null && now - namesStamp < NAMES_TTL_MS) {
            return cached;
        }
        Method m = agentSnapshotMethod();
        if (m == null) {
            return null;
        }
        try {
            Object r = m.invoke(null);
            if (r instanceof List<?>) {
                List<?> raw = (List<?>) r;
                List<String> out = new ArrayList<String>(raw.size());
                for (Object o : raw) {
                    if (o instanceof String) {
                        out.add((String) o);
                    }
                }
                namesCache = out;
                namesStamp = now;
                return out;
            }
        } catch (Throwable t) {
            SilentWatch.count("ShellBossCustody.agentNames", t);
        }
        return null;
    }

    private static Method agentSnapshotMethod() {
        if (agentProbeDone) {
            return agentSnapshotMethod;
        }
        synchronized (ShellBossCustody.class) {
            if (agentProbeDone) {
                return agentSnapshotMethod;
            }
            try {
                ClassLoader[] loaders = new ClassLoader[]{
                        ClassLoader.getSystemClassLoader(), ShellBossCustody.class.getClassLoader(),
                        Thread.currentThread().getContextClassLoader()};
                for (ClassLoader cl : loaders) {
                    if (cl == null) {
                        continue;
                    }
                    try {
                        Class<?> ac = Class.forName(AGENT_CLASS, false, cl);
                        Method m = ac.getMethod(AGENT_SNAPSHOT_METHOD);
                        if (m != null) {
                            agentSnapshotMethod = m;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("ShellBossCustody.agentProbe", t);
            }
            agentProbeDone = true;
        }
        return agentSnapshotMethod;
    }

    /** 可选回退：从控制器类 CodeSource 的 jar 里枚举指定包下的类名（不初始化）。 */
    private static List<String> jarClassNames(Class<?> anchor, String pkg) {
        try {
            if (anchor == null || pkg == null || pkg.isEmpty() || anchor.getProtectionDomain() == null
                    || anchor.getProtectionDomain().getCodeSource() == null) {
                return null;
            }
            URL url = anchor.getProtectionDomain().getCodeSource().getLocation();
            if (url == null) {
                return null;
            }
            String s = url.toString();
            int fi = s.indexOf("file:");
            if (fi >= 0) {
                s = s.substring(fi + 5);
            } else if (s.startsWith("union:")) {
                s = s.substring(6);
            }
            int ji = s.indexOf(".jar");
            if (ji < 0) {
                return null;
            }
            s = s.substring(0, ji + 4);
            s = URLDecoder.decode(s, StandardCharsets.UTF_8.name());
            File f = new File(s);
            if (!f.isFile()) {
                return null;
            }
            String prefix = pkg.replace('.', '/') + "/";
            List<String> out = new ArrayList<String>();
            JarFile jf = new JarFile(f);
            try {
                Enumeration<JarEntry> en = jf.entries();
                while (en.hasMoreElements()) {
                    JarEntry je = en.nextElement();
                    String n = je == null ? null : je.getName();
                    if (n == null || !n.startsWith(prefix) || !n.endsWith(".class")) {
                        continue;
                    }
                    String rest = n.substring(prefix.length());
                    if (rest.indexOf('/') >= 0) {
                        continue;
                    }
                    out.add(n.substring(0, n.length() - 6).replace('/', '.'));
                }
            } finally {
                try {
                    jf.close();
                } catch (Throwable ignored) {
                }
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    // ================= 击杀/清理核心 =================

    /** 集合快照 → 收集所有“控制器实例”（按集合对应的控制器类判断）。 */
    private static IdentityHashMap<Object, Boolean> collectControllerInstances(List<Discovery> positives) {
        IdentityHashMap<Object, Boolean> out = new IdentityHashMap<Object, Boolean>();
        IdentityHashMap<Object, Holder> holders = new IdentityHashMap<Object, Holder>();
        IdentityHashMap<Object, IdentityHashMap<Class<?>, Boolean>> holderClasses =
                new IdentityHashMap<Object, IdentityHashMap<Class<?>, Boolean>>();
        collectHolders(positives, holders, holderClasses);
        for (Holder h : holders.values()) {
            IdentityHashMap<Class<?>, Boolean> classes = holderClasses.get(h.collection);
            for (Object el : snapshotCollection(h.collection)) {
                if (isControllerInstance(el, classes)) {
                    out.put(el, Boolean.TRUE);
                }
            }
        }
        return out;
    }

    private static void collectHolders(List<Discovery> positives, IdentityHashMap<Object, Holder> holders,
                                       IdentityHashMap<Object, IdentityHashMap<Class<?>, Boolean>> holderClasses) {
        for (Discovery d : positives) {
            if (d == null || !d.positive()) {
                continue;
            }
            for (Holder h : d.holders) {
                if (h == null || h.collection == null) {
                    continue;
                }
                holders.put(h.collection, h);
                IdentityHashMap<Class<?>, Boolean> m = holderClasses.get(h.collection);
                if (m == null) {
                    m = new IdentityHashMap<Class<?>, Boolean>();
                    holderClasses.put(h.collection, m);
                }
                if (d.controllerClass != null) {
                    m.put(d.controllerClass, Boolean.TRUE);
                }
            }
        }
    }

    /**
     * 清除控制器。
     *
     * @param matched 非空=只清这些控制器（身份集合）；null=清集合里全部控制器
     * @param scanned 本次/之前扫描到的代理清单（可为 null）
     * @param positives 正发现列表
     */
    private static int clearControllers(ServerLevel level, IdentityHashMap<Object, Boolean> matched,
                                        List<Entity> scanned, List<Discovery> positives, String trigger) {
        if (level == null || positives == null || positives.isEmpty()) {
            return 0;
        }
        IdentityHashMap<Object, Holder> holderMap = new IdentityHashMap<Object, Holder>();
        IdentityHashMap<Object, IdentityHashMap<Class<?>, Boolean>> holderClasses =
                new IdentityHashMap<Object, IdentityHashMap<Class<?>, Boolean>>();
        collectHolders(positives, holderMap, holderClasses);
        if (holderMap.isEmpty()) {
            return 0;
        }
        // 初始快照：集合里所有“控制器”实例
        IdentityHashMap<Object, Boolean> initial = new IdentityHashMap<Object, Boolean>();
        for (Holder h : holderMap.values()) {
            IdentityHashMap<Class<?>, Boolean> classes = holderClasses.get(h.collection);
            for (Object el : snapshotCollection(h.collection)) {
                if (isControllerInstance(el, classes)) {
                    initial.put(el, Boolean.TRUE);
                }
            }
        }
        if (initial.isEmpty()) {
            return 0;
        }
        if (matched != null) {
            boolean present = false;
            for (Object m : matched.keySet()) {
                if (initial.containsKey(m)) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                return 0;
            }
        }
        // 移除：只对 ArrayList 系做内部数组手术；非 ArrayList/失败只记录跳过
        int skippedHolders = 0;
        for (Holder h : holderMap.values()) {
            IdentityHashMap<Class<?>, Boolean> classes = holderClasses.get(h.collection);
            if (!containsAnyTarget(h.collection, initial, matched)) {
                continue;
            }
            if (!(h.collection instanceof ArrayList)) {
                skippedHolders++;
                GuardEvents.reportThrottled("shellBossSkipHolder:" + safeClassName(h.ownerClass) + "#" + h.field.getName(),
                        "[外壳Boss] 静态集合不是 ArrayList，跳过移除（不调用可能被覆写的 remove/clear）："
                                + safeClassName(h.ownerClass) + "#" + h.field.getName());
                continue;
            }
            if (matched == null) {
                UnsafeKit.removeWhereFromArrayList(h.collection, new java.util.function.Predicate<Object>() {
                    @Override
                    public boolean test(Object o) {
                        return isControllerInstance(o, classes);
                    }
                });
            } else {
                final IdentityHashMap<Object, Boolean> want = matched;
                UnsafeKit.removeWhereFromArrayList(h.collection, new java.util.function.Predicate<Object>() {
                    @Override
                    public boolean test(Object o) {
                        return o != null && want.containsKey(o);
                    }
                });
                if (containsAnyTarget(h.collection, initial, matched)) {
                    // 子集移除不完整：允许清空该集合里全部同类控制器（该集合已确认含命中目标）
                    UnsafeKit.removeWhereFromArrayList(h.collection, new java.util.function.Predicate<Object>() {
                        @Override
                        public boolean test(Object o) {
                            return isControllerInstance(o, classes);
                        }
                    });
                }
            }
            if (containsAnyTarget(h.collection, initial, matched)) {
                skippedHolders++;
            }
        }
        // 实际清掉的控制器 = 初始控制器中已不在任何集合里的
        IdentityHashMap<Object, Boolean> cleared = new IdentityHashMap<Object, Boolean>();
        for (Object c : initial.keySet()) {
            boolean stillThere = false;
            for (Object col : holderMap.keySet()) {
                if (containsIdentity(col, c)) {
                    stillThere = true;
                    break;
                }
            }
            if (!stillThere) {
                cleared.put(c, Boolean.TRUE);
            }
        }
        int clearedN = cleared.size();
        if (clearedN <= 0) {
            GuardEvents.reportThrottled("shellBossNone:" + trigger,
                    "[外壳Boss] 未清掉任何控制器（集合移除失败或被跳过）｜触发=" + trigger);
            return 0;
        }
        // 关 Boss 血条
        int barTotal = 0;
        int barOk = 0;
        for (Object c : cleared.keySet()) {
            barTotal++;
            if (hideBossBars(c)) {
                barOk++;
            }
        }
        // 按对象身份摘代理：代理来自 本次扫描 + 控制器持有的 Entity 字段 + 最近见到的代理弱引用
        IdentityHashMap<Entity, Boolean> candidates = new IdentityHashMap<Entity, Boolean>();
        if (scanned != null) {
            for (Entity e : scanned) {
                if (e != null) {
                    candidates.put(e, Boolean.TRUE);
                }
            }
        }
        for (Object c : cleared.keySet()) {
            for (Field f : entityRefFields(c.getClass())) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(c);
                    if (v instanceof Entity) {
                        candidates.put((Entity) v, Boolean.TRUE);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        for (Discovery d : positives) {
            if (d == null) {
                continue;
            }
            Entity p = d.lastProxy();
            if (p != null) {
                candidates.put(p, Boolean.TRUE);
            }
        }
        IdentityHashMap<Entity, Boolean> purged = new IdentityHashMap<Entity, Boolean>();
        for (Entity p : candidates.keySet()) {
            try {
                Discovery dp = PROXY_CACHE.get(p.getClass());
                if (dp == null || !dp.positive()) {
                    if (!isShellProxy(p)) {
                        continue;
                    }
                    dp = PROXY_CACHE.get(p.getClass());
                }
                if (dp == null || !dp.positive() || dp.controllerField == null) {
                    continue;
                }
                Object pc;
                try {
                    dp.controllerField.setAccessible(true);
                    pc = dp.controllerField.get(p);
                } catch (Throwable ignored) {
                    pc = null;
                }
                boolean hit = (pc != null && cleared.containsKey(pc))
                        || (matched == null && pc == null);
                if (!hit) {
                    continue;
                }
                try {
                    UnsafeKit.setObjectField(p, dp.controllerField, null);
                } catch (Throwable ignored) {
                }
                if (purgeProxyEntity(level, p)) {
                    purged.put(p, Boolean.TRUE);
                }
            } catch (Throwable ignored) {
            }
        }
        StringBuilder after = new StringBuilder();
        int idx = 0;
        for (Holder h : holderMap.values()) {
            if (idx++ > 0) {
                after.append('/');
            }
            after.append(collectionSize(h.collection));
        }
        StringBuilder msg = new StringBuilder();
        msg.append("[外壳Boss] 已清控制器 ").append(clearedN)
                .append("（集合 size→").append(after)
                .append("、代理 ").append(purged.size())
                .append("、bossbar ").append(barTotal > 0 && barOk >= barTotal ? "off" : "部分未关(" + (barTotal - barOk) + ")")
                .append("）｜触发=").append(trigger);
        if (skippedHolders > 0) {
            msg.append("｜跳过集合=").append(skippedHolders);
        }
        GuardEvents.report(msg.toString());
        ActionLedger.record("shellBoss", "清控制器=" + clearedN + "｜集合→" + after + "｜代理=" + purged.size()
                + "｜bossbar=" + barOk + "/" + barTotal + "｜触发=" + trigger);
        return clearedN;
    }

    private static boolean containsAnyTarget(Object container, IdentityHashMap<Object, Boolean> initial,
                                             IdentityHashMap<Object, Boolean> matched) {
        if (container == null || initial == null) {
            return false;
        }
        for (Object el : snapshotCollection(container)) {
            if (!initial.containsKey(el)) {
                continue;
            }
            if (matched == null || matched.containsKey(el)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isControllerInstance(Object o, IdentityHashMap<Class<?>, Boolean> classes) {
        if (o == null) {
            return false;
        }
        try {
            if (classes != null) {
                for (Class<?> c : classes.keySet()) {
                    if (c != null && c.isInstance(o)) {
                        return true;
                    }
                }
            }
            return !bossEventFields(o.getClass()).isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    // ================= 清理辅助 =================

    private static boolean hideBossBars(Object controller) {
        if (controller == null) {
            return false;
        }
        boolean ok = false;
        for (Field f : bossEventFields(controller.getClass())) {
            try {
                f.setAccessible(true);
                Object bar = f.get(controller);
                if (bar != null && hideBossBar(bar)) {
                    ok = true;
                }
            } catch (Throwable ignored) {
            }
        }
        return ok;
    }

    private static boolean hideBossBar(Object bar) {
        if (bar == null) {
            return false;
        }
        boolean ok = false;
        try {
            Method vis = findMethod(bar.getClass(), new String[]{"m_8321_", "setVisible"}, boolean.class, void.class);
            if (vis != null) {
                vis.setAccessible(true);
                vis.invoke(bar, Boolean.FALSE);
                ok = true;
            }
        } catch (Throwable ignored) {
        }
        try {
            Method all = findMethod(bar.getClass(), new String[]{"m_7706_", "removeAllPlayers"}, null, void.class);
            if (all != null) {
                all.setAccessible(true);
                all.invoke(bar);
                ok = true;
            }
        } catch (Throwable ignored) {
        }
        // 兜底：逐个摘观众（getPlayers/m_8324_ + removePlayer/m_6539_）
        try {
            Method getter = findMethod(bar.getClass(), new String[]{"m_8324_", "getPlayers"}, null, Collection.class);
            if (getter == null) {
                for (Method m : bar.getClass().getMethods()) {
                    if (m.getParameterCount() == 0 && Collection.class.isAssignableFrom(m.getReturnType())) {
                        String n = m.getName().toLowerCase(Locale.ROOT);
                        if (n.contains("player") || n.contains("m_8324_")) {
                            getter = m;
                            break;
                        }
                    }
                }
            }
            if (getter != null) {
                getter.setAccessible(true);
                Object ps = getter.invoke(bar);
                if (ps instanceof Collection<?>) {
                    List<Object> snap = new ArrayList<Object>((Collection<?>) ps);
                    Method rm = findMethod(bar.getClass(), new String[]{"m_6539_", "removePlayer"}, ServerPlayer.class, void.class);
                    if (rm != null) {
                        rm.setAccessible(true);
                        for (Object p : snap) {
                            if (p instanceof ServerPlayer) {
                                try {
                                    rm.invoke(bar, p);
                                    ok = true;
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return ok;
    }

    /** 摘掉一个外壳代理实体：摘实体表 + 标记移除；不依赖它可能被覆写/重贴的 hurt/remove。 */
    private static boolean purgeProxyEntity(ServerLevel level, Entity p) {
        if (level == null || p == null) {
            return false;
        }
        boolean ok = false;
        try {
            if (EntityTablePurge.clean(level, p)) {
                ok = true;
            }
        } catch (Throwable t) {
            SilentWatch.note("ShellBossCustody.cleanProxy", t);
        }
        try {
            if (StoragePurger.purge(level, p)) {
                ok = true;
            }
        } catch (Throwable t) {
            SilentWatch.note("ShellBossCustody.purgeProxy", t);
        }
        try {
            if (StoragePurger.purgeForced(level, p)) {
                ok = true;
            }
        } catch (Throwable t) {
            SilentWatch.note("ShellBossCustody.purgeForcedProxy", t);
        }
        try {
            p.setRemoved(Entity.RemovalReason.DISCARDED);
        } catch (Throwable ignored) {
        }
        try {
            p.discard();
        } catch (Throwable ignored) {
        }
        try {
            if (p.isRemoved() || !EntityTablePurge.enumerated(level, p)) {
                ok = true;
            }
        } catch (Throwable ignored) {
        }
        return ok;
    }

    // ================= 发现/扫描辅助 =================

    private static List<Entity> scanLevelProxies(ServerLevel level) {
        List<Entity> out = new ArrayList<Entity>();
        if (level == null) {
            return out;
        }
        boolean ok = false;
        try {
            Iterable<Entity> it = level.getAllEntities();
            if (it != null) {
                for (Entity e : it) {
                    if (isShellProxy(e)) {
                        out.add(e);
                    }
                }
            }
            ok = true;
        } catch (Throwable t) {
            SilentWatch.note("ShellBossCustody.scanLevel", t);
        }
        if (ok) {
            return out;
        }
        try {
            List<Entity> all = EntityTablePurge.allEntities(level);
            if (all != null) {
                for (Entity e : all) {
                    if (isShellProxy(e)) {
                        out.add(e);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ShellBossCustody.scanLevelFallback", t);
        }
        return out;
    }

    private static List<Discovery> positiveDiscoveries() {
        List<Discovery> out = new ArrayList<Discovery>();
        try {
            for (Discovery d : PROXY_CACHE.values()) {
                if (d != null && d.positive()) {
                    out.add(d);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static boolean hasPositiveDiscovery() {
        try {
            for (Discovery d : PROXY_CACHE.values()) {
                if (d != null && d.positive()) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 集合元素快照（读路径；不调用 remove/clear/removeIf）。 */
    private static List<Object> snapshotCollection(Object container) {
        List<Object> out = new ArrayList<Object>();
        if (container == null) {
            return out;
        }
        try {
            if (container instanceof Map<?, ?>) {
                Collection<?> vs = ((Map<?, ?>) container).values();
                if (vs != null) {
                    for (Object o : vs) {
                        out.add(o);
                    }
                }
                return out;
            }
            if (container instanceof ArrayList<?>) {
                ArrayList<?> l = (ArrayList<?>) container;
                int n = listSize(l);
                for (int i = 0; i < n; i++) {
                    out.add(l.get(i));
                }
                return out;
            }
            if (container instanceof Collection<?>) {
                for (Object o : (Collection<?>) container) {
                    out.add(o);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int collectionSize(Object container) {
        if (container == null) {
            return -1;
        }
        try {
            if (container instanceof ArrayList<?>) {
                return listSize(container);
            }
            if (container instanceof Collection<?>) {
                return ((Collection<?>) container).size();
            }
            if (container instanceof Map<?, ?>) {
                return ((Map<?, ?>) container).size();
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static int listSize(Object list) {
        try {
            int n = UnsafeKit.trueListSize(list);
            if (n >= 0) {
                return n;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (list instanceof Collection<?>) {
                return ((Collection<?>) list).size();
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static boolean containsIdentity(Object container, Object target) {
        if (container == null || target == null) {
            return false;
        }
        try {
            if (container instanceof Map<?, ?>) {
                for (Object v : ((Map<?, ?>) container).values()) {
                    if (v == target) {
                        return true;
                    }
                    if (v instanceof Collection<?> && containsIdentity(v, target)) {
                        return true;
                    }
                }
                return false;
            }
            if (container instanceof ArrayList<?>) {
                ArrayList<?> l = (ArrayList<?>) container;
                int n = listSize(l);
                for (int i = 0; i < n; i++) {
                    if (l.get(i) == target) {
                        return true;
                    }
                }
                return false;
            }
            if (container instanceof Collection<?>) {
                for (Object o : (Collection<?>) container) {
                    if (o == target) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean hasHolder(List<Holder> holders, Object collection) {
        for (Holder h : holders) {
            if (h != null && h.collection == collection) {
                return true;
            }
        }
        return false;
    }

    // ================= 反射工具 =================

    /** 代理/控制器类自身的实例字段（沿父类向上，遇到非第三方平台基类即停）。 */
    private static List<Field> instanceFieldsUpToPlatform(Class<?> c) {
        List<Field> out = new ArrayList<Field>();
        if (c == null) {
            return out;
        }
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            if (!isThirdPartyClass(k)) {
                break;
            }
            try {
                for (Field f : k.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers())) {
                        out.add(f);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static boolean isThirdPartyClass(Class<?> c) {
        if (c == null) {
            return false;
        }
        String n = c.getName();
        if (n == null) {
            return false;
        }
        for (String p : PLATFORM_PREFIXES) {
            if (n.startsWith(p)) {
                return false;
            }
        }
        return true;
    }

    private static List<Field> bossEventFields(Class<?> controllerClass) {
        List<Field> cached = BOSS_FIELDS_CACHE.get(controllerClass);
        if (cached != null) {
            return cached;
        }
        List<Field> out = new ArrayList<Field>();
        try {
            for (Field f : instanceFieldsUpToPlatform(controllerClass)) {
                if (ServerBossEvent.class.isAssignableFrom(f.getType())) {
                    out.add(f);
                }
            }
        } catch (Throwable ignored) {
        }
        if (BOSS_FIELDS_CACHE.size() > SUB_CACHE_LIMIT) {
            BOSS_FIELDS_CACHE.clear();
        }
        BOSS_FIELDS_CACHE.put(controllerClass, out);
        return out;
    }

    private static List<Field> entityRefFields(Class<?> controllerClass) {
        List<Field> cached = ENTITY_FIELDS_CACHE.get(controllerClass);
        if (cached != null) {
            return cached;
        }
        List<Field> out = new ArrayList<Field>();
        try {
            for (Field f : instanceFieldsUpToPlatform(controllerClass)) {
                if (Entity.class.isAssignableFrom(f.getType())) {
                    out.add(f);
                }
            }
        } catch (Throwable ignored) {
        }
        if (ENTITY_FIELDS_CACHE.size() > SUB_CACHE_LIMIT) {
            ENTITY_FIELDS_CACHE.clear();
        }
        ENTITY_FIELDS_CACHE.put(controllerClass, out);
        return out;
    }

    private static void putBounded(Map<Class<?>, Discovery> map, Class<?> key, Discovery value) {
        if (map.size() > CACHE_LIMIT) {
            map.clear();
        }
        map.put(key, value);
    }

    private static String safeClassName(Class<?> c) {
        return c == null ? "?" : c.getName();
    }

    private static Vec3 controllerPos(Object controller) {
        if (controller == null) {
            return null;
        }
        PosAccessor pa = posAccessor(controller.getClass());
        if (pa == null || pa == PosAccessor.NONE) {
            return null;
        }
        if (pa.getX != null && pa.getY != null && pa.getZ != null) {
            try {
                return new Vec3(num(pa.getX.invoke(controller)), num(pa.getY.invoke(controller)),
                        num(pa.getZ.invoke(controller)));
            } catch (Throwable ignored) {
            }
        }
        if (pa.getPos != null) {
            try {
                Object v = pa.getPos.invoke(controller);
                if (v instanceof Vec3) {
                    return (Vec3) v;
                }
            } catch (Throwable ignored) {
            }
        }
        if (pa.pos != null) {
            try {
                Object v = pa.pos.get(controller);
                if (v instanceof Vec3) {
                    return (Vec3) v;
                }
            } catch (Throwable ignored) {
            }
        }
        if (pa.fx != null && pa.fy != null && pa.fz != null) {
            try {
                return new Vec3(num(pa.fx.get(controller)), num(pa.fy.get(controller)), num(pa.fz.get(controller)));
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static PosAccessor posAccessor(Class<?> controllerClass) {
        PosAccessor cached = POS_CACHE.get(controllerClass);
        if (cached != null) {
            return cached;
        }
        PosAccessor pa = new PosAccessor();
        try {
            pa.getX = findNumericGetter(controllerClass, "getX");
            pa.getY = findNumericGetter(controllerClass, "getY");
            pa.getZ = findNumericGetter(controllerClass, "getZ");
            pa.getPos = findVecGetter(controllerClass, "getPos");
            for (Field f : instanceFieldsUpToPlatform(controllerClass)) {
                String n = f.getName();
                if ("pos".equals(n) && Vec3.class.isAssignableFrom(f.getType())) {
                    pa.pos = f;
                } else if ("x".equals(n) && isNumericType(f.getType()) && pa.fx == null) {
                    pa.fx = f;
                } else if ("y".equals(n) && isNumericType(f.getType()) && pa.fy == null) {
                    pa.fy = f;
                } else if ("z".equals(n) && isNumericType(f.getType()) && pa.fz == null) {
                    pa.fz = f;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ShellBossCustody.posAccessor", t);
        }
        boolean any = pa.getX != null || pa.getY != null || pa.getZ != null
                || pa.getPos != null || pa.pos != null || (pa.fx != null && pa.fy != null && pa.fz != null);
        PosAccessor result = any ? pa : PosAccessor.NONE;
        if (POS_CACHE.size() > SUB_CACHE_LIMIT) {
            POS_CACHE.clear();
        }
        POS_CACHE.put(controllerClass, result);
        return result;
    }

    private static Method findNumericGetter(Class<?> c, String name) {
        try {
            Method m = c.getMethod(name);
            if (m.getParameterCount() == 0 && isNumericType(m.getReturnType())) {
                m.setAccessible(true);
                return m;
            }
        } catch (Throwable ignored) {
        }
        for (Class<?> k = c; k != null && isThirdPartyClass(k); k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name);
                if (m.getParameterCount() == 0 && isNumericType(m.getReturnType())) {
                    m.setAccessible(true);
                    return m;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method findVecGetter(Class<?> c, String name) {
        try {
            Method m = c.getMethod(name);
            if (m.getParameterCount() == 0 && Vec3.class.isAssignableFrom(m.getReturnType())) {
                m.setAccessible(true);
                return m;
            }
        } catch (Throwable ignored) {
        }
        for (Class<?> k = c; k != null && isThirdPartyClass(k); k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name);
                if (m.getParameterCount() == 0 && Vec3.class.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    return m;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean isNumericType(Class<?> t) {
        return t == double.class || t == float.class || t == int.class || t == long.class
                || t == short.class || t == byte.class
                || Number.class.isAssignableFrom(t);
    }

    private static double num(Object v) {
        if (v instanceof Number) {
            return ((Number) v).doubleValue();
        }
        return Double.NaN;
    }

    private static Method findMethod(Class<?> c, String[] names, Class<?> argType, Class<?> retType) {
        if (c == null || names == null) {
            return null;
        }
        try {
            for (Method m : c.getMethods()) {
                if (retType != null && m.getReturnType() != retType) {
                    continue;
                }
                if (argType == null) {
                    if (m.getParameterCount() != 0) {
                        continue;
                    }
                } else {
                    if (m.getParameterCount() != 1 || !argType.isAssignableFrom(m.getParameterTypes()[0])) {
                        continue;
                    }
                }
                String n = m.getName();
                for (String want : names) {
                    if (want.equals(n)) {
                        return m;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ================= 数据结构 =================

    /** 静态集合字段的持有信息。 */
    private static final class Holder {
        final Class<?> ownerClass;
        final Field field;
        final Object collection;

        Holder(Class<?> ownerClass, Field field, Object collection) {
            this.ownerClass = ownerClass;
            this.field = field;
            this.collection = collection;
        }
    }

    /** 一个代理类的结构发现结果；controllerField == null 或 holders 空表示负结果。 */
    private static final class Discovery {
        final Class<?> proxyClass;
        final Class<?> controllerClass;
        final Field controllerField;
        final List<Field> bossBarFields;
        final List<Field> controllerEntityFields;
        final List<Holder> holders;
        final long stamp;
        final long retryMs;
        volatile WeakReference<Entity> lastProxyRef;

        Discovery(Class<?> proxyClass, Class<?> controllerClass, Field controllerField,
                  List<Field> bossBarFields, List<Field> controllerEntityFields, List<Holder> holders,
                  long stamp, long retryMs) {
            this.proxyClass = proxyClass;
            this.controllerClass = controllerClass;
            this.controllerField = controllerField;
            this.bossBarFields = bossBarFields;
            this.controllerEntityFields = controllerEntityFields;
            this.holders = holders;
            this.stamp = stamp;
            this.retryMs = retryMs;
        }

        boolean positive() {
            return proxyClass != null && controllerClass != null && controllerField != null
                    && holders != null && !holders.isEmpty();
        }

        void noteProxy(Entity e) {
            if (e != null) {
                lastProxyRef = new WeakReference<Entity>(e);
            }
        }

        Entity lastProxy() {
            try {
                WeakReference<Entity> r = lastProxyRef;
                return r == null ? null : r.get();
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /** 控制器坐标访问器的惰性解析结果。 */
    private static final class PosAccessor {
        static final PosAccessor NONE = new PosAccessor();
        Method getX;
        Method getY;
        Method getZ;
        Method getPos;
        Field pos;
        Field fx;
        Field fy;
        Field fz;
    }
}
