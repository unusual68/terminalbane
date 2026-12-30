package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 【20261221 · 加强计划 P0-2】**通用中和会话**（行为识别，不写死第三方类名）。
 *
 * <p>处决成功后按目标实际类/包建立会话：记录身份（UUID/运行时 id/类名/维度）、有效期、退出清理；
 * 识别“自愈/复活”行为（静态 alive/gone/spawn 标志、静态 LivingEntity→Float/实体血条缓存、
 * 自定义 EventBus、Tick/Render 相关源码监听器），在客户端 tick 持续压回并清理；
 * 任何被处决目标的客户端残影（渲染枚举/原始存储/血条）按身份从对象图摘除。
 *
 * <p>本类只做通用数据面处理，完全按目标实际行为与会话身份工作，不点名任何第三方类。
 * 总开关沿用 {@link BaneConfig#immortalCustody}。
 */
public final class NeutralizeSession {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    private static final long SESSION_TTL_MS = 300_000L;
    private static final long SCAN_INTERVAL_MS = 100L;
    private static final long NON_HEAL_SCAN_MS = 1000L;
    private static final long LISTENER_MS = 250L;   // 【20261222】自愈模块的 Tick/Render 监听摘除频率 1s → 250ms（会话级事件闸门）
    private static final long HEAL_MS = 100L;
    private static final int MAX_SESSIONS = 64;
    private static final int MAX_TARGETS = 32;

    private static final Map<String, Session> SESSIONS = new ConcurrentHashMap<String, Session>();
    private static volatile Object boundLevel;

    public static final AtomicLong SESSIONS_CREATED = new AtomicLong();
    public static final AtomicLong RESIDUES_DROPPED = new AtomicLong();
    public static final AtomicLong MAP_ENTRIES_CLEARED = new AtomicLong();
    public static final AtomicLong COLL_ENTRIES_CLEARED = new AtomicLong();
    public static final AtomicLong FLAGS_FORCED = new AtomicLong();
    public static final AtomicLong LISTENERS_PURGED = new AtomicLong();
    public static final AtomicLong BUS_RESTORES = new AtomicLong();
    public static final AtomicLong RECOVERIES = new AtomicLong();
    private static volatile String last = "-";

    private NeutralizeSession() {
    }

    /** 目标身份快照（规范化 UUID + 运行时 id + 显示名）。 */
    private static final class Target {
        final UUID uuid;
        final int id;
        final String name;

        Target(UUID uuid, int id, String name) {
            this.uuid = uuid;
            this.id = id;
            this.name = name == null ? "" : name;
        }
    }

    /** 一个静态/实例 Map 字段句柄（owner=null 表示静态字段）。 */
    private static final class MapHandle {
        final Object owner;
        final Field field;

        MapHandle(Object owner, Field field) {
            this.owner = owner;
            this.field = field;
        }
    }

    /** 【20261222 · 清引用】一个静态/实例 Collection（Set/List）字段句柄（owner=null 表示静态字段）。 */
    private static final class CollHandle {
        final Object owner;
        final Field field;

        CollHandle(Object owner, Field field) {
            this.owner = owner;
            this.field = field;
        }
    }

    /** 一个静态布尔/整数标志句柄与目标值。 */
    private static final class FlagHandle {
        final Field field;
        final boolean boolValue;
        final int intValue;

        FlagHandle(Field field, boolean boolValue, int intValue) {
            this.field = field;
            this.boolValue = boolValue;
            this.intValue = intValue;
        }
    }

    private static final class Session {
        final String className;
        final String nestedPrefix;
        final String rootPkg;
        volatile boolean selfHealing;
        /** 【20261222 · P0-2】由服务端快照建立的远端会话（不落盘、不参与快照回传）。 */
        volatile boolean remote;
        final long createdMs;
        long lastScanMs;
        long lastHealMs;
        long lastListenerMs;
        long lastSeenMs;
        /** 【20261222 · P0-3】最近一次“有动静”（残影摘除/标志压回/探针恢复/新标记）；扫描间隔据此退避。 */
        long lastActivityMs;
        boolean logged;
        final List<Target> targets = new ArrayList<Target>();
        final List<MapHandle> maps = new ArrayList<MapHandle>();
        final List<CollHandle> cols = new ArrayList<CollHandle>();
        final List<FlagHandle> flags = new ArrayList<FlagHandle>();
        /** 已打印过“标志压回”日志的字段名（每字段一次，供实机核对）。 */
        final Set<String> loggedFlags = ConcurrentHashMap.newKeySet();

        Session(String className, String rootPkg, boolean selfHealing, long now) {
            this.className = className;
            this.nestedPrefix = className + "$";
            this.rootPkg = rootPkg;
            this.selfHealing = selfHealing;
            this.createdMs = now;
            this.lastSeenMs = now;
            this.lastActivityMs = now;
        }
    }

    /** 【20261222 · P0-1b】自建总线类 → 上次推送 post 哑火时刻（30 秒去重/可重试）。 */
    private static final Map<String, Long> BUS_CUT_AT = new ConcurrentHashMap<String, Long>();

    public static String rootPackageOf(String className) {
        try {
            if (className == null || className.isEmpty()) {
                return "";
            }
            if (className.startsWith("net.minecraft.") || className.startsWith("net.minecraftforge.")
                    || className.startsWith("com.terminalbane.") || className.startsWith("java.")
                    || className.startsWith("javax.") || className.startsWith("jdk.")
                    || className.startsWith("sun.") || className.startsWith("org.slf4j.")
                    || className.startsWith("com.google.") || className.startsWith("it.unimi.")
                    || className.startsWith("org.apache.")) {
                return "";
            }
            int lastDot = className.lastIndexOf('.');
            if (lastDot <= 0) {
                return "";
            }
            String pkg = className.substring(0, lastDot);
            String[] p = pkg.split("\\.");
            if (p.length >= 3) {
                return p[0] + "." + p[1] + "." + p[2];
            }
            return pkg;
        } catch (Throwable t) {
            return "";
        }
    }

    // 只缓存类声明，不保留实体、世界或类加载器；传入的 root 仍逐层核对。
    private static final ClassValue<String> CLASS_ROOT = new ClassValue<>() {
        @Override protected String computeValue(Class<?> type) {
            return rootPackageOf(type.getName());
        }
    };

    static String classRoot(Class<?> type) {
        return CLASS_ROOT.get(type);
    }

    private static boolean inRoot(String name, String root) {
        return name != null && root != null && !root.isEmpty() && name.startsWith(root)
                && (name.length() == root.length() || name.charAt(root.length()) == '.');
    }

    private static boolean isMapCandidate(Field f) {
        return isMapCandidate(f, null);
    }

    private static boolean isMapCandidate(Field f, DeclarationScan scan) {
        try {
            if (f == null || !Map.class.isAssignableFrom(f.getType())) {
                return false;
            }
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.contains("listener") || n.contains("registry") || n.contains("codec")
                    || n.contains("mapper") || n.contains("translation") || n.contains("lang")
                    || n.contains("texture") || n.contains("model") || n.contains("sound")
                    || n.contains("config") || n.contains("lang")) {
                return false;
            }
            if (n.contains("health") || n.contains("hp") || n.contains("bar") || n.contains("boss")
                    || n.contains("entity") || n.contains("summon") || n.contains("target")
                    || n.contains("dead") || n.contains("spawn") || n.contains("defen")) {
                return true;
            }
            Type g = f.getGenericType();
            if (g instanceof ParameterizedType pt) {
                String args = Arrays.toString(pt.getActualTypeArguments());
                if (args.contains("LivingEntity") || args.contains("Float")
                        || args.contains("Number") || args.contains("Health")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            if (scan != null) scan.complete = false;
        }
        return false;
    }

    /**
     * 【20261222 · 清引用】Collection 字段是否像“按身份/UUID/名字留的记录”：
     * 名字含 entity/uuid/target/dead/ghost/health/bar/track/attack 等，或泛型是 UUID/Entity/LivingEntity。
     * 只删与本次会话目标匹配的条目（health/bar/boss 类自愈表才 clearAll）；绝不整表清攻击名单。
     */
    private static boolean isCollCandidate(Field f) {
        try {
            if (f == null || !Collection.class.isAssignableFrom(f.getType())) {
                return false;
            }
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.contains("listener") || n.contains("registry") || n.contains("codec")
                    || n.contains("mapper") || n.contains("translation") || n.contains("lang")
                    || n.contains("texture") || n.contains("model") || n.contains("sound")
                    || n.contains("config")) {
                return false;
            }
            if (n.contains("uuid") || n.contains("ghost") || n.contains("track")
                    || n.contains("dead") || n.contains("target") || n.contains("entity")
                    || n.contains("summon") || n.contains("spawn") || n.contains("health")
                    || n.contains("boss") || n.contains("bar") || n.contains("attack")
                    || n.contains("defen") || n.contains("kill")) {
                return true;
            }
            Type g = f.getGenericType();
            if (g instanceof ParameterizedType pt) {
                String args = Arrays.toString(pt.getActualTypeArguments());
                if (args.contains("UUID") || args.contains("LivingEntity") || args.contains("Entity")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isFlagField(Field f) {
        return isFlagField(f, null);
    }

    private static boolean isFlagField(Field f, DeclarationScan scan) {
        try {
            if (f == null || Modifier.isFinal(f.getModifiers())) {
                return false;
            }
            Class<?> t = f.getType();
            if (t != boolean.class && t != int.class && t != byte.class) {
                return false;
            }
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.contains("debug") || n.contains("log") || n.contains("config")
                    || n.contains("enabled")) {
                return false;
            }
            // 【20261224 误伤修正】旧判据把 spawn/exist/alive/active/present/dead/killed/removed
            // 这类“普通世界状态标志”也算自愈特征 ⇒ 普通 Boss 只要有个 gKilledAllServerEnemies
            // 之类静态布尔就被当自愈类，一放出就被自动收容/24h 灭绝（12-24 22:42 局 某内容模组 实锤）。
            // 现在只认**语义上明确是复活/自愈**的标志名；泛状态标志必须另有静态血表/复活方法才算。
            return n.contains("reviv") || n.contains("respawn") || n.contains("resurrect")
                    || n.contains("rebirth") || n.contains("reincarn") || n.contains("regenerat")
                    || n.contains("selfheal") || n.contains("self_heal") || n.contains("autoheal")
                    || n.contains("reanimate") || n.contains("defence") || n.contains("defense");
        } catch (Throwable ignored) {
            if (scan != null) scan.complete = false;
            return false;
        }
    }

    private static boolean flagBoolValue(Field f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return n.contains("dead") || n.contains("killed") || n.contains("removed");
    }

    private static int flagIntValue(Field f) {
        return flagBoolValue(f) ? 1 : 0;
    }

    // 仅复用本类声明的静态特征。字段、泛型或方法解析失败时仍检查其它成员，
    // 但不把本次不完整结果留给下次扫描（例如可选依赖延后加载）。
    private static final ClassValue<DeclarationScan> DECLARATIONS = new ClassValue<>() {
        @Override protected DeclarationScan computeValue(Class<?> type) {
            return new DeclarationScan(type);
        }
    };

    private static final class DeclarationScan {
        boolean complete = true;
        final boolean matches;

        DeclarationScan(Class<?> type) {
            matches = scan(type);
        }

        private boolean scan(Class<?> k) {
            Field[] fs;
            try {
                fs = k.getDeclaredFields();
            } catch (Throwable t) {
                complete = false;
                fs = new Field[0];
            }
            for (Field f : fs) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                if (isMapCandidate(f, this) || isFlagField(f, this)) {
                    return true;
                }
            }
            Method[] ms;
            try {
                ms = k.getDeclaredMethods();
            } catch (Throwable t) {
                complete = false;
                ms = new Method[0];
            }
            for (Method m : ms) {
                if (!Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                // 【20261224 误伤修正2】编译器为 lambda 生成的 synthetic 静态方法也在 getDeclaredMethods 里
                //   （某内容模组 的 findRevivedEnemy 会生成 static lambda$findRevivedEnemy$3 ⇒ 名字含 revive
                //   ⇒ 普通 Boss 又被判“自愈特征=true”自动收容/24h 灭绝）。只认源码里真实声明的静态方法。
                if (m.isSynthetic() || m.isBridge()) {
                    continue;
                }
                String mn = m.getName().toLowerCase(Locale.ROOT);
                if (mn.startsWith("lambda$")) {
                    continue;
                }
                if (mn.contains("defence") || mn.contains("defense") || mn.contains("respawn")
                        || mn.contains("revive") || mn.contains("resummon")
                        || mn.contains("reincarnate") || mn.contains("regenerate")) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 行为识别：不依赖任何第三方类名。 */
    public static boolean detectSelfHealing(Class<?> cls, String root) {
        try {
            if (cls == null || root == null || root.isEmpty()) {
                return false;
            }
            for (Class<?> k = cls; k != null && k != Object.class; k = k.getSuperclass()) {
                if (!inRoot(k.getName(), root)) {
                    continue;
                }
                DeclarationScan info = DECLARATIONS.get(k);
                if (!info.complete) {
                    DECLARATIONS.remove(k);
                }
                if (info.matches) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.detectSelfHealing", t);
        }
        return false;
    }

    /** 处决成功（ErasedState.mark 服务端线程）时建立/更新会话；幂等。 */
    public static void mark(Entity e) {
        try {
            if (e == null || !BaneConfig.immortalCustody) {
                return;
            }
            // 【20261222 · 建议 7.1】中和目标的身份锚点（读表被对手过滤时仍可按身份复核）。
            try {
                EntityAnchors.capture(e);
            } catch (Throwable ignored) {
            }
            if (e instanceof Player p) {
                try {
                    if (BaneCore.isRealPlayer(p)) {
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
            String cn = e.getClass().getName();
            String root = rootPackageOf(cn);
            if (root.isEmpty()) {
                return;
            }
            boolean sh = detectSelfHealing(e.getClass(), root);
            long now = TrustedClock.monoMillis();
            Session s = SESSIONS.get(cn);
            if (s == null) {
                if (SESSIONS.size() >= MAX_SESSIONS) {
                    evictOldest();
                }
                Session created = new Session(cn, root, sh, now);
                Session old = SESSIONS.putIfAbsent(cn, created);
                if (old != null) {
                    s = old;
                } else {
                    s = created;
                    SESSIONS_CREATED.incrementAndGet();
                    LOG.info("[TerminalBane] 【P0-2】新建中和会话：类={} 根包={} 自愈特征={}（行为识别，不点名）",
                            cn, root, sh);
                }
            }
            synchronized (s) {
                if (sh) {
                    s.selfHealing = true;
                }
                s.lastSeenMs = now;
                addTarget(s, e);
                if (s.selfHealing) {
                    collectStaticFields(e.getClass(), s, 0,
                            new java.util.HashSet<String>());
                    Object cur = BusGuard.currentBus();
                    if (cur != null && inRoot(cur.getClass().getName(), s.rootPkg)) {
                        observeBus(s, cur);
                    }
                    healCaches(s, 0L);
                    // 【20261222】收容成功即断源：加入链取证已经点名的第三方重建者不等“除链耗尽/5 次阈值”，
                    //   当场推给 agent 装方法级哑火（含同源复活动作，如每 tick 的 *Defence）。
                    try {
                        for (String carrier : LifeSourceTrace.carriersFor(cn)) {
                            KeepAliveSever.push(carrier, "收容成功即断源");
                        }
                    } catch (Throwable ignored) {
                    }
                    // 【20261222】会话级事件闸门：收容成功立刻摘一次该根包的 Tick/Render/GUI/Boss 监听（不等周期）。
                    try {
                        int pn = BusGuard.purgeListenersFrom(s.rootPkg, true);
                        if (pn > 0) {
                            LISTENERS_PURGED.addAndGet(pn);
                        }
                    } catch (Throwable ignored) {
                    }
                    // 【20261222 · P0-1b】当前总线若是该模块自建：把 总线类#post 推给 agent 做调用点+方法体哑火。
                    try {
                        Object cb = BusGuard.currentBus();
                        if (cb != null && inRoot(cb.getClass().getName(), s.rootPkg)) {
                            pushBusCut(cb.getClass().getName(), s.rootPkg);
                        }
                    } catch (Throwable ignored) {
                    }
                    // 【20261222 · P0-1c】核心字段写入者静态扫描（EVENT_BUS / 实体存储 / tick 表 / 渲染器表）。
                    try {
                        KeepAliveSever.requestFieldScan(s.rootPkg, KeepAliveSever.CORE_FIELD_SPECS, "收容成功");
                    } catch (Throwable ignored) {
                    }
                }
                if (!s.logged) {
                    s.logged = true;
                    LOG.info("[TerminalBane] 【P0-2】中和目标：类={} 自愈={} 目标数={} 静态表={} 静态标志={}",
                            cn, s.selfHealing, s.targets.size(), s.maps.size(), s.flags.size());
                }
            }
            if (s.selfHealing) {
                try {
                    BossBarPurge.noteDead(e);
                } catch (Throwable t) {
                    SilentWatch.note("NeutralizeSession.bar", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.mark", t);
        }
    }

    private static void evictOldest() {
        try {
            String oldest = null;
            long oldestMs = Long.MAX_VALUE;
            for (Map.Entry<String, Session> en : SESSIONS.entrySet()) {
                if (en.getValue() != null && en.getValue().createdMs < oldestMs) {
                    oldestMs = en.getValue().createdMs;
                    oldest = en.getKey();
                }
            }
            if (oldest != null) {
                SESSIONS.remove(oldest);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void addTarget(Session s, Entity e) {
        try {
            UUID u = Identity.canonical(e.getUUID());
            if (u == null) {
                return;
            }
            for (Target t : s.targets) {
                if (u.equals(t.uuid)) {
                    return;
                }
            }
            if (s.targets.size() >= MAX_TARGETS) {
                s.targets.remove(0);
            }
            String name = "";
            try {
                name = e.getName().getString();
            } catch (Throwable ignored) {
            }
            s.targets.add(new Target(u, e.getId(), name));
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.addTarget", t);
        }
    }

    private static void collectStaticFields(Class<?> cls, Session s, int depth, Set<String> visited) {
        try {
            if (cls == null || depth > 1) {
                return;
            }
            String cn = cls.getName();
            if (!inRoot(cn, s.rootPkg) || !visited.add(cn)) {
                return;
            }
            for (Class<?> k = cls; k != null && k != Object.class; k = k.getSuperclass()) {
                if (!inRoot(k.getName(), s.rootPkg)) {
                    continue;
                }
                Field[] fs;
                try {
                    fs = k.getDeclaredFields();
                } catch (Throwable t) {
                    continue;
                }
                for (Field f : fs) {
                    if (!Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        if (isMapCandidate(f)) {
                            addMap(s, null, f);
                        } else if (isCollCandidate(f)) {
                            addColl(s, null, f);
                        } else if (isFlagField(f)) {
                            boolean bv = flagBoolValue(f);
                            addFlag(s, f, bv, flagIntValue(f));
                        } else if (depth < 1 && !f.getType().isPrimitive()
                                && !f.getType().getName().startsWith("java.")
                                && !Map.class.isAssignableFrom(f.getType())
                                && !Collection.class.isAssignableFrom(f.getType())) {
                            Object v = f.get(null);
                            if (v != null && inRoot(v.getClass().getName(), s.rootPkg)) {
                                collectStaticFields(v.getClass(), s, depth + 1, visited);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.collectStaticFields", t);
        }
    }

    private static void observeBus(Session s, Object bus) {
        try {
            if (bus == null) {
                return;
            }
            Class<?> c = bus.getClass();
            if (!inRoot(c.getName(), s.rootPkg)) {
                return;
            }
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                if (!inRoot(k.getName(), s.rootPkg)) {
                    continue;
                }
                Field[] fs;
                try {
                    fs = k.getDeclaredFields();
                } catch (Throwable t) {
                    continue;
                }
                for (Field f : fs) {
                    try {
                        f.setAccessible(true);
                        boolean st = Modifier.isStatic(f.getModifiers());
                        if (isMapCandidate(f)) {
                            addMap(s, st ? null : bus, f);
                        } else if (isCollCandidate(f)) {
                            addColl(s, st ? null : bus, f);
                        } else if (isFlagField(f) && st) {
                            boolean bv = flagBoolValue(f);
                            addFlag(s, f, bv, flagIntValue(f));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.observeBus", t);
        }
    }

    private static void addMap(Session s, Object owner, Field f) {
        for (MapHandle h : s.maps) {
            if (h.field == f && h.owner == owner) {
                return;
            }
        }
        s.maps.add(new MapHandle(owner, f));
    }

    private static void addColl(Session s, Object owner, Field f) {
        for (CollHandle h : s.cols) {
            if (h.field == f && h.owner == owner) {
                return;
            }
        }
        s.cols.add(new CollHandle(owner, f));
    }

    private static void addFlag(Session s, Field f, boolean bv, int iv) {
        for (FlagHandle h : s.flags) {
            if (h.field == f) {
                return;
            }
        }
        s.flags.add(new FlagHandle(f, bv, iv));
    }

    private static void healCaches(Session s, long minIntervalMs) {
        try {
            long now = TrustedClock.monoMillis();
            if (minIntervalMs > 0L && now - s.lastHealMs < minIntervalMs) {
                return;
            }
            s.lastHealMs = now;
            for (MapHandle h : new ArrayList<MapHandle>(s.maps)) {
                try {
                    Object mv = h.field.get(h.owner);
                    if (!(mv instanceof Map<?, ?> m) || m.isEmpty()) {
                        continue;
                    }
                    String n = h.field.getName().toLowerCase(Locale.ROOT);
                    boolean clearAll = n.contains("health") || n.contains("hp") || n.contains("bar")
                            || n.contains("boss") || n.contains("summon") || n.contains("defen");
                    int removed = clearMap(m, s, clearAll);
                    if (removed > 0) {
                        MAP_ENTRIES_CLEARED.addAndGet(removed);
                        s.lastActivityMs = now;
                    }
                } catch (Throwable ignored) {
                }
            }
            // 【20261222 · 清引用】静态 Collection（Set/List）里按身份/UUID/名字留的记录同样摘除。
            for (CollHandle h : new ArrayList<CollHandle>(s.cols)) {
                try {
                    Object cv = h.field.get(h.owner);
                    if (!(cv instanceof Collection<?> c) || c.isEmpty()) {
                        continue;
                    }
                    String n = h.field.getName().toLowerCase(Locale.ROOT);
                    boolean clearAll = n.contains("health") || n.contains("hp") || n.contains("bar")
                            || n.contains("boss") || n.contains("summon") || n.contains("defen");
                    int removed = clearColl(c, s, clearAll);
                    if (removed > 0) {
                        COLL_ENTRIES_CLEARED.addAndGet(removed);
                        s.lastActivityMs = now;
                    }
                } catch (Throwable ignored) {
                }
            }
            forceFlags(s);
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.healCaches", t);
        }
    }

    /** 【20261222】把会话登记的自愈静态标志压回目标值（goneToWorld 等），首次压回每个字段记一条日志。 */
    private static void forceFlags(Session s) {
        if (s == null || s.flags.isEmpty()) {
            return;
        }
        for (FlagHandle h : new ArrayList<FlagHandle>(s.flags)) {
            try {
                Class<?> t = h.field.getType();
                boolean changed = false;
                if (t == boolean.class) {
                    if (h.field.getBoolean(null) != h.boolValue) {
                        h.field.setBoolean(null, h.boolValue);
                        changed = true;
                    }
                } else if (t == int.class) {
                    if (h.field.getInt(null) != h.intValue) {
                        h.field.setInt(null, h.intValue);
                        changed = true;
                    }
                } else if (t == byte.class) {
                    if (h.field.getByte(null) != (byte) h.intValue) {
                        h.field.setByte(null, (byte) h.intValue);
                        changed = true;
                    }
                }
                if (changed) {
                    FLAGS_FORCED.incrementAndGet();
                    s.lastActivityMs = TrustedClock.monoMillis();
                    if (s.loggedFlags.add(h.field.getDeclaringClass().getName() + '#' + h.field.getName())) {
                        LOG.info("[TerminalBane] 【P0-2】自愈静态标志已压回：{}#{}={}",
                                h.field.getDeclaringClass().getName(), h.field.getName(),
                                t == boolean.class ? String.valueOf(h.boolValue) : String.valueOf(h.intValue));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【20261223-4】清第三方类静态/实例容器里的缓存：第三方容器绝不调虚方法 clear/remove（13:13 同型）；
     *  JDK/fastutil 才直接 clear，第三方走 ObjectIdentityPurge 的安全就地删，计数只看 size 变化。 */
    private static int clearMap(Map<?, ?> m, Session s, boolean clearAll) {
        try {
            if (m == null) {
                return 0;
            }
            String cn = m.getClass().getName();
            boolean jdk = cn.startsWith("java.") || cn.startsWith("it.unimi.");
            int before = safeSize(m, -1);
            if (before < 0) {
                return 0;
            }
            if (clearAll) {
                if (jdk) {
                    try {
                        m.clear();
                    } catch (Throwable t) {
                        SilentWatch.note("NeutralizeSession.clearMap.clear", t);
                        return 0;
                    }
                } else {
                    if (before > 4096) {
                        return 0;   // 第三方大表不做全量清（防卡顿/防代理逐项拦截）
                    }
                    ObjectIdentityPurge.removeEntriesIfInPlace(m, (k, v) -> true);
                }
                return Math.max(0, before - safeSize(m, before));
            }
            if (before > 4096) {
                return 0;
            }
            ObjectIdentityPurge.removeEntriesIfInPlace(m,
                    (k, v) -> matchesObject(k, s) || matchesObject(v, s));
            return Math.max(0, before - safeSize(m, before));
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.clearMap", t);
        }
        return 0;
    }

    private static int safeSize(Map<?, ?> m, int def) {
        try {
            return m.size();
        } catch (Throwable t) {
            return def;
        }
    }

    private static int safeSize(Collection<?> c, int def) {
        try {
            return c.size();
        } catch (Throwable t) {
            return def;
        }
    }

    /** 【20261222 · 清引用】清 Collection 中与本次会话目标匹配的记录（只删命中项；selfHealing 的 health/bar 类表才整清）。 */
    private static int clearColl(Collection<?> c, Session s, boolean clearAll) {
        try {
            if (c == null) {
                return 0;
            }
            String cn = c.getClass().getName();
            boolean jdk = cn.startsWith("java.") || cn.startsWith("it.unimi.");
            int size = safeSize(c, -1);
            if (size < 0) {
                return 0;
            }
            if (clearAll) {
                if (jdk) {
                    try {
                        c.clear();
                    } catch (Throwable t) {
                        SilentWatch.note("NeutralizeSession.clearColl.clear", t);
                        return 0;
                    }
                } else {
                    if (size > 4096) {
                        return 0;
                    }
                    ObjectIdentityPurge.removeElementsIfInPlace(c, o -> true);
                }
                return Math.max(0, size - safeSize(c, size));
            }
            if (size > 4096) {
                return 0;   // 大集合不做逐项身份扫描（防卡顿）；只靠 clearAll 类型处理
            }
            ObjectIdentityPurge.removeElementsIfInPlace(c, o -> matchesObject(o, s));
            return Math.max(0, size - safeSize(c, size));
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.clearColl", t);
        }
        return 0;
    }

    private static boolean matchesObject(Object o, Session s) {
        try {
            if (o instanceof Entity e) {
                return matchesEntity(e, s);
            }
            if (o instanceof UUID u) {
                for (Target t : s.targets) {
                    if (u.equals(t.uuid)) {
                        return true;
                    }
                }
            }
            if (o instanceof String str && !str.isEmpty()) {
                for (Target t : s.targets) {
                    if (!t.name.isEmpty() && t.name.equals(str)) {
                        return true;
                    }
                }
                // 【20261222】只存类名的记录（攻击名单等）也认目标类名
                if (s.selfHealing && (str.equals(s.className) || str.startsWith(s.nestedPrefix))) {
                    return true;
                }
            }
            if (s.selfHealing && o != null) {
                String cn = o.getClass().getName();
                return cn.equals(s.className) || cn.startsWith(s.nestedPrefix);
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean matchesEntity(Entity e, Session s) {
        try {
            if (e == null) {
                return false;
            }
            String cn = e.getClass().getName();
            if (s.selfHealing && (cn.equals(s.className) || cn.startsWith(s.nestedPrefix))) {
                return true;
            }
            UUID u = Identity.canonical(e.getUUID());
            int id = -1;
            try {
                id = e.getId();
            } catch (Throwable ignored) {
            }
            for (Target t : s.targets) {
                if ((u != null && u.equals(t.uuid))
                        || (id >= 0 && id == t.id && cn.equals(s.className))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 客户端每 tick（EntityPurgeClient 调用）：观察总线/压回静态表、按身份深摘残影。 */
    public static void onClientTick(Level level) {
        try {
            if (!BaneConfig.immortalCustody) {
                if (!SESSIONS.isEmpty()) {
                    clearSessions();
                }
                return;
            }
            if (level == null) {
                if (!SESSIONS.isEmpty()) {
                    clearSessions();
                }
                boundLevel = null;
                return;
            }
            Object bl = boundLevel;
            if (bl == null) {
                boundLevel = level;
            } else if (bl != level) {
                clearSessions();
                boundLevel = level;
            }
            if (SESSIONS.isEmpty()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            Object cur = BusGuard.currentBus();
            boolean swapped = BusGuard.isBusSwapped();
            if (cur != null) {
                String curName = cur.getClass().getName();
                for (Session s : SESSIONS.values()) {
                    if (!inRoot(curName, s.rootPkg)) {
                        continue;
                    }
                    synchronized (s) {
                        if (!s.selfHealing) {
                            s.selfHealing = true;
                            LOG.info("[TerminalBane] 【P0-2】检测到模块自定义总线（行为特征）⇒ 会话升格自愈中和：{} 总线={}",
                                    s.className, curName);
                        }
                        s.lastActivityMs = now;
                        collectStaticFields(cur.getClass(), s, 0, new HashSet<String>());
                        observeBus(s, cur);
                    }
                    // 【20261222 · P0-1b】自建总线：把 总线类#post 送断源（调用点+方法体哑火）
                    try {
                        pushBusCut(curName, s.rootPkg);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (swapped) {
                boolean purged = false;
                for (Session s : SESSIONS.values()) {
                    if (s.selfHealing) {
                        try {
                            int n = BusGuard.purgeListenersFrom(s.rootPkg, false);
                            if (n > 0) {
                                LISTENERS_PURGED.addAndGet(n);
                                purged = true;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (BusGuard.restoreBusNow()) {
                    BUS_RESTORES.incrementAndGet();
                }
                if (purged) {
                    last = "摘自定义总线监听";
                }
                // 【20261222 · P0-1c】总线被换 ⇒ 扫活跃自愈根包里谁在写 EVENT_BUS（不靠方法名猜、不靠加入栈）
                try {
                    KeepAliveSever.scanFieldWritersAllRoots(
                            "net/minecraftforge/common/MinecraftForge#EVENT_BUS", "事件总线被换走");
                } catch (Throwable ignored) {
                }
            }
            for (Session s : SESSIONS.values()) {
                try {
                    if (now - s.createdMs > SESSION_TTL_MS) {
                        SESSIONS.remove(s.className, s);
                        continue;
                    }
                    synchronized (s) {
                        // 远端会话（P0-2 同步）只带类名/根包、没有目标 UUID ⇒ 按类宽处理，不因 targets 为空跳过。
                        if (s.targets.isEmpty() && !(s.remote && s.selfHealing)) {
                            continue;
                        }
                        // 【20261222】自愈静态标志（如 goneToWorld）每个客户端 tick 都压回：
                        //   对方可能在两次扫描之间（78ms 线程/构造函数）又把它置真，1 秒一次的频率压不住。
                        if (s.selfHealing) {
                            forceFlags(s);
                        }
                        if (s.selfHealing && now - s.lastListenerMs >= LISTENER_MS) {
                            s.lastListenerMs = now;
                            int n = BusGuard.purgeListenersFrom(s.rootPkg, true);
                            if (n > 0) {
                                LISTENERS_PURGED.addAndGet(n);
                                last = "摘模块 Tick/Render 监听=" + n;
                            }
                            healCaches(s, 0L);
                        }
                        // 【20261222 · P0-3】有动静 100ms 快扫；静默 >3s 降到 500ms、>10s 降到 1s（仍每 tick 压标志）。
                        long quiet = now - s.lastActivityMs;
                        long interval = !s.selfHealing ? NON_HEAL_SCAN_MS
                                : (quiet > 10_000L ? 1000L : (quiet > 3_000L ? 500L : SCAN_INTERVAL_MS));
                        if (now - s.lastScanMs < interval) {
                            continue;
                        }
                        s.lastScanMs = now;
                        boolean classWide = s.selfHealing;
                        Set<Entity> found = Collections.newSetFromMap(new java.util.IdentityHashMap<Entity, Boolean>());
                        if (classWide) {
                            found.addAll(ClientGhostDrop.findResidues(
                                    level, null, -1, s.className, s.rootPkg, true));
                        } else {
                            for (Target t : new ArrayList<Target>(s.targets)) {
                                found.addAll(ClientGhostDrop.findResidues(
                                        level, t.uuid, t.id, s.className, s.rootPkg, false));
                            }
                        }
                        if (!found.isEmpty()) {
                            int dropped = dropEntities(level, found, s, classWide);
                            if (dropped > 0) {
                                last = "残影再摘 " + dropped + "（" + s.className + "）";
                            }
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("NeutralizeSession.tickSession", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.onClientTick", t);
        }
    }

    private static int dropEntities(Level level, Collection<Entity> found, Session s, boolean classWide) {
        int dropped = 0;
        try {
            for (Entity e : new ArrayList<Entity>(found)) {
                if (e == null || e instanceof Player) {
                    continue;
                }
                try {
                    for (Entity part : PartGraph.expand(e)) {
                        if (part == null || part instanceof Player) {
                            continue;
                        }
                        if (ClientGhostDrop.drop(level, part)) {
                            dropped++;
                        }
                    }
                } catch (Throwable ignored) {
                }
                try {
                    if (classWide) {
                        BossBarPurge.noteDead(e);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (dropped > 0) {
                RESIDUES_DROPPED.addAndGet(dropped);
                s.lastActivityMs = TrustedClock.monoMillis();
                ActionLedger.record("neutralizeDrop",
                        "类=" + s.className + " 残影深摘=" + dropped + " 根包=" + s.rootPkg);
                LOG.info("[TerminalBane] 【P0-2】已处决目标残影再摘除 {} 个（类={} 根包={} 自愈={}）",
                        dropped, s.className, s.rootPkg, s.selfHealing);
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.dropEntities", t);
        }
        return dropped;
    }

    /** 客户端探针发现回挂时调用：按类/包自动再中和并深摘，返回摘除数。 */
    public static int recoverFromProbe(Level level, String className, String rootPkg,
                                       UUID uuid, int entityId, String name, boolean classWide) {
        try {
            if (!BaneConfig.immortalCustody || className == null || level == null) {
                return 0;
            }
            String root = rootPkg == null || rootPkg.isEmpty() ? rootPackageOf(className) : rootPkg;
            if (root.isEmpty()) {
                root = rootPackageOf(className);
            }
            if (root.isEmpty()) {
                return 0;
            }
            boolean sh = classWide;
            long now = TrustedClock.monoMillis();
            Session s = SESSIONS.get(className);
            if (s == null) {
                Session created = new Session(className, root, sh, now);
                Session old = SESSIONS.putIfAbsent(className, created);
                if (old != null) {
                    s = old;
                } else {
                    s = created;
                    SESSIONS_CREATED.incrementAndGet();
                }
            }
            synchronized (s) {
                if (sh) {
                    s.selfHealing = true;
                }
                s.lastSeenMs = now;
                if (uuid != null) {
                    boolean dup = false;
                    for (Target t : s.targets) {
                        if (uuid.equals(t.uuid)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        if (s.targets.size() >= MAX_TARGETS) {
                            s.targets.remove(0);
                        }
                        s.targets.add(new Target(uuid, entityId, name));
                    }
                }
                if (s.selfHealing) {
                    try {
                        Class<?> cls = Class.forName(className, false, NeutralizeSession.class.getClassLoader());
                        collectStaticFields(cls, s, 0, new HashSet<String>());
                        if (!s.selfHealing) {
                            s.selfHealing = detectSelfHealing(cls, root);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                Object cur = BusGuard.currentBus();
                if (cur != null && inRoot(cur.getClass().getName(), s.rootPkg)) {
                    observeBus(s, cur);
                }
                if (BusGuard.isBusSwapped()) {
                    if (BusGuard.restoreBusNow()) {
                        BUS_RESTORES.incrementAndGet();
                    }
                }
                if (s.selfHealing) {
                    int n = BusGuard.purgeListenersFrom(s.rootPkg, true);
                    if (n > 0) {
                        LISTENERS_PURGED.addAndGet(n);
                    }
                }
                healCaches(s, 0L);
                boolean wide = s.selfHealing;
                Set<Entity> found = Collections.newSetFromMap(new java.util.IdentityHashMap<Entity, Boolean>());
                if (wide) {
                    found.addAll(ClientGhostDrop.findResidues(level, null, -1, className, root, true));
                } else {
                    for (Target t : new ArrayList<Target>(s.targets)) {
                        found.addAll(ClientGhostDrop.findResidues(
                                level, t.uuid, t.id, className, root, false));
                    }
                }
                int dropped = dropEntities(level, found, s, wide);
                RECOVERIES.incrementAndGet();
                s.lastActivityMs = now;
                try {
                    if (s.selfHealing) {
                        ExtinctionStore.markSelfHealClass(className, "自愈回挂再中和");
                    }
                } catch (Throwable ignored) {
                }
                try {
                    KeepAliveSever.requestFieldScan(root, KeepAliveSever.CORE_FIELD_SPECS, "回挂再中和");
                } catch (Throwable ignored) {
                }
                last = "探针恢复 " + className + " 摘=" + dropped;
                LOG.info("[TerminalBane] 【P0-1】FAIL_CLIENT_RESURRECT 后自动再中和：类={} 根包={} 摘={} 恢复次数={}",
                        className, root, dropped, RECOVERIES.get());
                return dropped;
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.recoverFromProbe", t);
            return 0;
        }
    }

    /** 热路径快速判空。 */
    public static boolean quickEmpty() {
        return SESSIONS.isEmpty();
    }

    /** 渲染/HUD 统一判据：已建立中和会话的目标按身份或自愈类名隐藏。 */
    public static boolean shouldHide(Entity e) {
        try {
            if (e == null || SESSIONS.isEmpty() || !BaneConfig.immortalCustody) {
                return false;
            }
            String cn = e.getClass().getName();
            UUID u = null;
            try {
                u = Identity.canonical(e.getUUID());
            } catch (Throwable ignored) {
            }
            int id = -1;
            try {
                id = e.getId();
            } catch (Throwable ignored) {
            }
            for (Session s : SESSIONS.values()) {
                if (s.selfHealing && (cn.equals(s.className) || cn.startsWith(s.nestedPrefix))) {
                    return true;
                }
                if (!s.selfHealing && !s.className.equals(cn) && !cn.startsWith(s.nestedPrefix)) {
                    continue;
                }
                synchronized (s) {
                    for (Target t : s.targets) {
                        if ((u != null && u.equals(t.uuid))
                                || (id >= 0 && id == t.id && cn.equals(s.className))) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 该目标类是否处于“按类整我”状态（供客户端探针决定 classWide）。 */
    public static boolean isClassWide(String className) {
        try {
            if (className == null) {
                return false;
            }
            Session s = SESSIONS.get(className);
            return s != null && s.selfHealing;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void clearSessions() {
        try {
            SESSIONS.clear();
        } catch (Throwable ignored) {
        }
    }

    /** 【P0-1】探测静态缓存/标志里是否仍有该目标的残影（只读，不修改）。 */
    public static int probeStaticResidues(String className, java.util.UUID uuid, int entityId) {
        int hits = 0;
        try {
            if (className == null || SESSIONS.isEmpty()) {
                return 0;
            }
            Session s = SESSIONS.get(className);
            if (s == null) {
                return 0;
            }
            synchronized (s) {
                for (MapHandle h : new ArrayList<MapHandle>(s.maps)) {
                    try {
                        Object mv = h.field.get(h.owner);
                        if (!(mv instanceof Map<?, ?> m) || m.isEmpty()) {
                            continue;
                        }
                        boolean clearAll = false;
                        String n = h.field.getName().toLowerCase(Locale.ROOT);
                        if (n.contains("health") || n.contains("hp") || n.contains("bar")
                                || n.contains("boss") || n.contains("summon") || n.contains("defen")) {
                            // 只有自愈/已收容目标的缓存才视为残影
                            clearAll = s.selfHealing;
                        }
                        if (clearAll) {
                            hits += m.size();
                            continue;
                        }
                        for (Map.Entry<?, ?> en : m.entrySet()) {
                            if (en == null) {
                                continue;
                            }
                            if (matchesObject(en.getKey(), s) || matchesObject(en.getValue(), s)) {
                                hits++;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                // 【20261222 · 清引用】Collection 里的 UUID/实体/类名记录也计入静态残影
                for (CollHandle h : new ArrayList<CollHandle>(s.cols)) {
                    try {
                        Object cv = h.field.get(h.owner);
                        if (!(cv instanceof Collection<?> c) || c.isEmpty()) {
                            continue;
                        }
                        String n = h.field.getName().toLowerCase(Locale.ROOT);
                        boolean clearAll = s.selfHealing && (n.contains("health") || n.contains("hp")
                                || n.contains("bar") || n.contains("boss") || n.contains("summon") || n.contains("defen"));
                        if (clearAll) {
                            hits += c.size();
                            continue;
                        }
                        int lim = 0;
                        for (Object o : c) {
                            if (matchesObject(o, s)) {
                                hits++;
                            }
                            if (++lim >= 4096) {
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (FlagHandle h : new ArrayList<FlagHandle>(s.flags)) {
                    try {
                        Class<?> t = h.field.getType();
                        if (t == boolean.class && h.field.getBoolean(null) != h.boolValue) {
                            hits++;
                        } else if (t == int.class && h.field.getInt(null) != h.intValue) {
                            hits++;
                        } else if (t == byte.class && h.field.getByte(null) != (byte) h.intValue) {
                            hits++;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.probeStaticResidues", t);
        }
        return hits;
    }

    /** 【P0-3】服务端按身份/类找残影（重召唤时 UUID 可能变化，自愈类按类整我）。 */
    public static List<Entity> findServerResidues(Level level, String className, java.util.UUID uuid,
                                                  int entityId, boolean classWide) {
        List<Entity> out = new ArrayList<Entity>();
        try {
            if (!(level instanceof ServerLevel sl)) {
                return out;
            }
            // 【20261222 · 建议 7.1】多源并集：不依赖可被替换的 getAllEntities() 读面。
            java.util.List<Entity> pool = new ArrayList<Entity>();
            try {
                pool.addAll(EntityTablePurge.allEntities(sl));
            } catch (Throwable ignored) {
            }
            try {
                pool.addAll(StoragePurger.copyAll(sl.getAllEntities()));
            } catch (Throwable ignored) {
            }
            try {
                for (EntityAnchors.Anchor a : EntityAnchors.snapshot()) {
                    if (a != null && a.entity != null) {
                        try {
                            if (a.entity.level() == sl) {
                                pool.add(a.entity);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            java.util.Set<Entity> seen = java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<Entity, Boolean>());
            for (Entity e : pool) {
                if (e == null || e instanceof Player || !seen.add(e)) {
                    continue;
                }
                String cn = e.getClass().getName();
                if (classWide && className != null
                        && (cn.equals(className) || cn.startsWith(className + "$"))) {
                    out.add(e);
                    continue;
                }
                try {
                    UUID u = Identity.canonical(e.getUUID());
                    if (uuid != null && uuid.equals(u)) {
                        out.add(e);
                        continue;
                    }
                    if (entityId >= 0 && e.getId() == entityId
                            && (className == null || className.equals(cn))) {
                        out.add(e);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.findServerResidues", t);
        }
        return out;
    }

    /** 会话目标（按身份或自愈类）是否匹配该实体；供服务端收容/清扫复用。 */
    public static boolean isErasedEntity(Entity e) {
        try {
            if (e == null || SESSIONS.isEmpty()) {
                return false;
            }
            String cn = e.getClass().getName();
            UUID u = null;
            try {
                u = Identity.canonical(e.getUUID());
            } catch (Throwable ignored) {
            }
            int id = -1;
            try {
                id = e.getId();
            } catch (Throwable ignored) {
            }
            for (Session s : SESSIONS.values()) {
                if (s.selfHealing && (cn.equals(s.className) || cn.startsWith(s.nestedPrefix))) {
                    return true;
                }
                if (!s.className.equals(cn)) {
                    continue;
                }
                synchronized (s) {
                    for (Target t : s.targets) {
                        if ((u != null && u.equals(t.uuid))
                                || (id >= 0 && id == t.id && cn.equals(s.className))) {
                            return true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 【20261222 · P0-1b】把自建总线类的 {@code post} 推给 agent 哑火（调用点 + 方法体）；
     * 自愈模块的 Tick/Render 自愈与自绘血条都从这个入口进，掐掉它比每次被换后再写回更彻底。
     */
    private static void pushBusCut(String busClassName, String rootPkg) {
        try {
            if (busClassName == null || busClassName.isEmpty() || !inRoot(busClassName, rootPkg)) {
                return;
            }
            long now = TrustedClock.monoMillis();
            Long last = BUS_CUT_AT.get(busClassName);
            if (last != null && now - last.longValue() < 30_000L) {
                return;
            }
            if (BUS_CUT_AT.size() > 64) {
                BUS_CUT_AT.clear();
            }
            BUS_CUT_AT.put(busClassName, Long.valueOf(now));
            KeepAliveSever.push(busClassName + "#post", "自建总线自愈入口");
            LOG.info("[TerminalBane] 【P0-1】自建总线自愈入口 ⇒ 断源 post：{}（根包={}）", busClassName, rootPkg);
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.pushBusCut", t);
        }
    }

    /**
     * 【20261222 · P0-2】强证据确认自愈类：不死收容成功 / 延迟复核发现回挂时调用，
     * 把该类记入 24h 自愈类灭绝（内存 + 独立文件持久化；/tbk unban 清空）。
     * <p>为什么不在 mark() 里对每次 ERASED 都记：普通第三方生物只要类上有静态血条/生成标志
     * 就会被行为识别判成“自愈特征”，一次普通击杀就 24h 禁生太宽；只在收容/回挂证据确凿时升级。
     */
    public static void confirmSelfHealingClass(Entity e) {
        try {
            if (e == null) {
                return;
            }
            Session s = SESSIONS.get(e.getClass().getName());
            if (s == null || !s.selfHealing) {
                return;
            }
            ExtinctionStore.markSelfHealClass(e, "自愈收容");
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.confirmSelfHealingClass", t);
        }
    }

    /** 服务端会话级“事件闸门”：对活跃自愈根包周期摘除 Tick/Render/GUI/Boss 监听（250ms 节流）。 */
    private static volatile long lastServerPurgeMs = 0L;

    public static void purgeServerListeners() {
        try {
            if (SESSIONS.isEmpty()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastServerPurgeMs < 250L) {
                return;
            }
            lastServerPurgeMs = now;
            for (Session s : SESSIONS.values()) {
                if (s != null && s.selfHealing && !s.remote) {
                    BusGuard.purgeListenersFrom(s.rootPkg, true);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.purgeServerListeners", t);
        }
    }

    /** 【20261222 · P0-2】当前有活跃自愈会话的根包（去重）；供字段写入扫描等模块级动作使用。 */
    public static List<String> activeRoots() {
        List<String> out = new ArrayList<String>();
        try {
            for (Session s : SESSIONS.values()) {
                if (s != null && s.selfHealing && s.rootPkg != null && !s.rootPkg.isEmpty()
                        && !out.contains(s.rootPkg)) {
                    out.add(s.rootPkg);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.activeRoots", t);
        }
        return out;
    }

    /** 【20261222 · P0-2】服务端快照要下发的自愈会话行：{@code 类名|根包}（只发本地权威会话，远端镜像不回传）。 */
    public static List<String> snapshotSessions() {
        List<String> out = new ArrayList<String>();
        try {
            for (Session s : SESSIONS.values()) {
                if (s != null && s.selfHealing && !s.remote && s.className != null && s.rootPkg != null) {
                    out.add(s.className + "|" + s.rootPkg);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.snapshotSessions", t);
        }
        return out;
    }

    /**
     * 【20261222 · P0-2】客户端应用服务端同步来的中和会话（纯数据：类名|根包）：本地反射建会话、
     * 收静态标志/表、压回标志；不执行击杀。服务端已撤销的远端会话同步移除（本地击杀建的会话不动）。
     */
    public static void applyRemoteSessions(List<String> rows) {
        try {
            if (!BaneConfig.immortalCustody) {
                return;
            }
            long now = TrustedClock.monoMillis();
            Set<String> keep = new HashSet<String>();
            if (rows != null) {
                for (String row : rows) {
                    if (row == null) {
                        continue;
                    }
                    String[] parts = row.split("\\|");
                    if (parts.length < 2) {
                        continue;
                    }
                    String cn = parts[0].trim();
                    String root = parts[1].trim();
                    if (cn.isEmpty() || root.isEmpty() || !inRoot(cn, root)) {
                        continue;
                    }
                    keep.add(cn);
                    Session s = SESSIONS.get(cn);
                    if (s == null) {
                        if (SESSIONS.size() >= MAX_SESSIONS) {
                            evictOldest();
                        }
                        Session created = new Session(cn, root, true, now);
                        created.remote = true;
                        Session old = SESSIONS.putIfAbsent(cn, created);
                        if (old != null) {
                            s = old;
                        } else {
                            s = created;
                            SESSIONS_CREATED.incrementAndGet();
                            LOG.info("[TerminalBane] 【P0-2】远端中和会话：类={} 根包={}（服务端同步）", cn, root);
                        }
                    }
                    synchronized (s) {
                        s.selfHealing = true;
                        s.lastSeenMs = now;
                        s.lastActivityMs = now;
                        try {
                            Class<?> cls = Class.forName(cn, false, NeutralizeSession.class.getClassLoader());
                            collectStaticFields(cls, s, 0, new HashSet<String>());
                        } catch (Throwable ignored) {
                        }
                        Object cur = BusGuard.currentBus();
                        if (cur != null && inRoot(cur.getClass().getName(), s.rootPkg)) {
                            observeBus(s, cur);
                        }
                        forceFlags(s);
                    }
                }
            }
            for (Session s : new ArrayList<Session>(SESSIONS.values())) {
                if (s.remote && !keep.contains(s.className)) {
                    SESSIONS.remove(s.className, s);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NeutralizeSession.applyRemoteSessions", t);
        }
    }

    public static String line() {
        return "中和会话=" + SESSIONS.size() + "/建" + SESSIONS_CREATED.get()
                + "/残影清" + RESIDUES_DROPPED.get() + "/表清" + MAP_ENTRIES_CLEARED.get()
                + "/集合清" + COLL_ENTRIES_CLEARED.get()
                + "/标志" + FLAGS_FORCED.get() + "/监听" + LISTENERS_PURGED.get()
                + "/恢复" + RECOVERIES.get() + "/总线回写" + BUS_RESTORES.get()
                + "（" + last + "）";
    }
}
