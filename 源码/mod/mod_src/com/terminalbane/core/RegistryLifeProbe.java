package com.terminalbane.core;

import com.terminalbane.core.ledger.ModuleIndex;
import com.terminalbane.core.ledger.Reflect;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261227 · 通用做法】**静态登记生命态探针**：在目标自身模块的静态登记表/工厂里，按通用 UUID 语义找到与
 * 目标对应的“生命态对象”（非 Entity，具备 alive/health/damage 等通用行为），用其自身生命入口压灭并从登记表撤下。
 *
 * <p>与 {@link AttachedStateProbe} 的关系：后者只沿目标实体的实例字段找；本类补的是“生命态只由模块自己的
 * 静态管理器（Map/Collection/工厂方法）按 UUID 持有、实体字段里没有引用”的常见结构。
 *
 * <p>判据全部通用、不含任何第三方包/类/字段/方法名：
 * <ul>
 *   <li>只读目标所在 jar 的 {@link ModuleIndex} 结构模型：静态容器（字段/无参方法返回 Map/Collection）与
 *       单参工厂（UUID/id 等），且类名或成员名带管理语义（manager/registry/store/anchor/state/...）；</li>
 *   <li>候选必须是“生命态形状”的非 Entity 对象：有 alive/isAlive/health 读法，且有 damage/hurt/setHealth/kill 写法之一；</li>
 *   <li>匹配优先用 UUID：目标自身 UUID、目标上名字带 owner/truth/target/master/source/bind 的 UUID 字段或方法，
 *       与候选自己的 UUID 字段/方法（id/getId/uuid/...）比对；候选唯一时以唯一性兜底；</li>
 *   <li>压灭走候选自己的生命入口：先清受击窗口字段（通用 hurtTime 语义），再有限次 damage/hurt（单次 50、
 *       最多 260 次，按 maxHealth 估算）；仍活时再试 setHealth(0) 与 kill()/remove()；</li>
 *   <li>撤登记：从找到候选的静态容器按对象身份摘除，并调用同 jar 管理类上带 UUID 参数的 unregister/remove*
 *       静态方法，以及目标类自身的 remove* 静态方法（仅 UUID 参数）；</li>
 *   <li>预算/节流/缓存固定（每目标 200ms 节流、结果缓存 400ms、每 jar 最多 24 个钩子、容器最多 256 元素），
 *       全部异常留痕并回退；客户端/真玩家/我方实体不处理。</li>
 * </ul>
 */
public final class RegistryLifeProbe {

    private static final AtomicLong SCANS = new AtomicLong();
    private static final AtomicLong FOUND = new AtomicLong();
    private static final AtomicLong KILLED = new AtomicLong();
    private static final AtomicLong UNLINKED = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();

    private static final int MAX_POOL = 256;
    private static final int MAX_HOOKS = 24;
    private static final int MAX_HITS = 260;
    private static final float HIT_DAMAGE = 50.0F;
    private static final long CACHE_MS = 400L;
    private static final long THROTTLE_MS = 200L;

    private static final String[] FRAMEWORK = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "net.minecraftforge.",
            "com.mojang.", "org.lwjgl.", "it.unimi.", "io.netty.", "com.google.", "org.apache.",
            "org.slf4j.", "org.objectweb.", "org.jetbrains.", "org.spongepowered.", "cpw.", "com.terminalbane."
    };
    private static final String[] MANAGER_WORDS = {
            "manager", "registry", "store", "storage", "holder", "index", "pool", "cache", "table", "ledger"
    };
    private static final String[] MEMBER_WORDS = {
            "entities", "entity", "anchors", "anchor", "instances", "instance", "states", "state",
            "truths", "truth", "live", "active", "all", "registry", "store", "storage", "pool", "holder"
    };
    private static final String[] OWNER_WORDS = {"owner", "truth", "target", "master", "source", "bind"};

    private static final Map<Class<?>, Boolean> LIFE_CLASS = new ConcurrentHashMap<Class<?>, Boolean>();
    private static final Map<String, Boolean> JAR_HAS = new ConcurrentHashMap<String, Boolean>();
    private static final Map<UUID, Cache> CACHE = new ConcurrentHashMap<UUID, Cache>();

    private RegistryLifeProbe() {
    }

    private static final class Cache {
        final WeakReference<Object> target;
        final Found found;
        final long at;

        Cache(Object target, Found found, long at) {
            this.target = new WeakReference<Object>(target);
            this.found = found;
            this.at = at;
        }
    }

    private static final class Found {
        final Object state;
        final String how;
        final List<Object> containers;

        Found(Object state, String how, List<Object> containers) {
            this.state = state;
            this.how = how == null ? "?" : how;
            this.containers = containers == null ? Collections.<Object>emptyList() : containers;
        }
    }

    // ------------------------------------------------------------------ 对外入口

    /** 该目标所在模块是否存在“静态登记生命态”结构（按 jar 缓存，纯只读）。 */
    public static boolean mightHave(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            ModuleIndex.JarModel m = ModuleIndex.ofClass(target.getClass());
            if (m == null) {
                return false;
            }
            Boolean b = JAR_HAS.get(m.dir);
            if (b == null) {
                boolean any = false;
                for (ModuleIndex.ClassModel cm : m.classes) {
                    if (cm == null || cm.ref == null) {
                        continue;
                    }
                    if (cm.landingMethods.isEmpty() && cm.floatFields.isEmpty()) {
                        continue;
                    }
                    if (lifeClass(cm.ref)) {
                        any = true;
                        break;
                    }
                }
                b = Boolean.valueOf(any);
                JAR_HAS.put(m.dir == null ? "?" : m.dir, b);
            }
            return b.booleanValue();
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.mightHave", t);
            return false;
        }
    }

    private static boolean mightHaveObject(Object target) {
        if (target == null) {
            return false;
        }
        try {
            Boolean b = JAR_HAS.get(jarKeyOf(target));
            if (b != null) {
                return b.booleanValue();
            }
            ModuleIndex.JarModel m = ModuleIndex.ofClass(target.getClass());
            if (m == null) {
                return false;
            }
            boolean any = false;
            for (ModuleIndex.ClassModel cm : m.classes) {
                if (cm == null || cm.ref == null) {
                    continue;
                }
                // 廉价预筛：没有任何生命写入/血量字段形状的类不必做 getMethods 全扫
                if (cm.landingMethods.isEmpty() && cm.floatFields.isEmpty()) {
                    continue;
                }
                if (lifeClass(cm.ref)) {
                    any = true;
                    break;
                }
            }
            JAR_HAS.put(jarKeyOf(target), Boolean.valueOf(any));
            return any;
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.mightHaveObject", t);
            return false;
        }
    }

    private static String jarKeyOf(Object target) {
        try {
            String j = ModuleIndex.jarOf(target.getClass());
            return j == null ? "?" : j;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 找到与目标对应的生命态对象（只读；找不到返回 null）。 */
    public static Object find(Entity target) {
        try {
            if (target == null) {
                return null;
            }
            Found f = locate(target);
            return f == null ? null : f.state;
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.find", t);
            return null;
        }
    }

    /** 目标是否还对应一个活着的登记生命态（没有返回 false）。 */
    public static boolean hasLive(Entity target) {
        try {
            Object s = find(target);
            return s != null && AttachedStateProbe.isAlive(s);
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.hasLive", t);
            return false;
        }
    }

    /** 目标自身“归属 UUID”（如 ownerId()/truthId()/targetId() 这类通用命名）；没有返回 null。 */
    public static UUID ownerIdOf(Object target) {
        try {
            List<UUID> ids = ownerUuids(target);
            return ids.isEmpty() ? null : ids.get(0);
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.ownerIdOf", t);
            return null;
        }
    }

    /**
     * 压灭目标对应的登记生命态并撤登记。返回 1 表示已死（或本来已死）并已尝试撤登记；0 表示没找到/没压灭。
     */
    public static int suppress(Entity target) {
        try {
            if (target == null || !(target instanceof LivingEntity) || target.level() == null
                    || target.level().isClientSide()) {
                return 0;
            }
            if (BaneCore.isRealPlayer(target) || ClassOrigin.isSelfClass(target.getClass())) {
                return 0;
            }
            UUID tid = target.getUUID();
            if (tid != null && !Suppressor.rateLimit("regLife:" + tid, THROTTLE_MS)) {
                return 0;
            }
            SCANS.incrementAndGet();
            Found f = locate(target);
            if (f == null) {
                return 0;
            }
            boolean wasAlive = AttachedStateProbe.isAlive(f.state);
            boolean dead = !wasAlive || killState(f.state, target);
            UUID key = stateIdentity(f.state);
            if (key == null) {
                key = ownerIdOf(target);
            }
            int unlinked = unlink(f, target, key);
            if (dead) {
                if (wasAlive) {
                    KILLED.incrementAndGet();
                }
            } else {
                FAILED.incrementAndGet();
            }
            GuardEvents.reportThrottled("regLifeHit:" + target.getClass().getName() + ":" + tid,
                    "[通用登记态] 静态管理器生命态 目标=" + target.getClass().getSimpleName()
                            + "｜依据=" + f.how + "｜生命态=" + f.state.getClass().getSimpleName()
                            + "｜压灭=" + dead + "｜撤登记=" + unlinked);
            return dead ? 1 : 0;
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.suppress", t);
            FAILED.incrementAndGet();
            return 0;
        }
    }

    /** 改血到指定正值：走生命态自己的 setHealth/setHp/setLife，读回一致才算成功。 */
    public static boolean setHealth(Entity target, float value) {
        try {
            if (target == null || !(target instanceof LivingEntity) || target.level() == null
                    || target.level().isClientSide() || BaneCore.isRealPlayer(target)) {
                return false;
            }
            Found f = locate(target);
            if (f == null) {
                return false;
            }
            boolean ok = false;
            for (Method m : f.state.getClass().getMethods()) {
                if (m.getParameterCount() != 1 || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                String n = m.getName().toLowerCase(Locale.ROOT);
                if (!n.equals("sethealth") && !n.equals("sethp") && !n.equals("setlife")) {
                    continue;
                }
                Class<?> pt = m.getParameterTypes()[0];
                Object arg = coerceNumber(pt, value);
                if (arg == null) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    m.invoke(f.state, arg);
                    ok = true;
                    break;
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.setHealth.invoke", t);
                }
            }
            if (ok) {
                Float back = readHealth(f.state);
                if (back != null && !Float.isNaN(back.floatValue())) {
                    ok = Math.abs(back.floatValue() - value) <= 0.5F;
                }
                GuardEvents.reportThrottled("regLifeSet:" + target.getUUID(),
                        "[通用登记态] 改血 → " + value + "｜生命态=" + f.state.getClass().getSimpleName()
                                + "｜读回=" + back + "｜成功=" + ok);
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.setHealth", t);
            return false;
        }
    }

    /** 自证行。 */
    public static String line() {
        return "登记态=扫" + SCANS.get() + "/命中" + FOUND.get() + "/灭" + KILLED.get()
                + "/撤" + UNLINKED.get() + "/败" + FAILED.get();
    }

    public static void reset() {
        CACHE.clear();
        SCANS.set(0L);
        FOUND.set(0L);
        KILLED.set(0L);
        UNLINKED.set(0L);
        FAILED.set(0L);
    }

    // ------------------------------------------------------------------ 结构判定

    private static boolean isFramework(Class<?> c) {
        try {
            String n = c == null ? "" : c.getName();
            for (String p : FRAMEWORK) {
                if (n.startsWith(p)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.isFramework", t);
        }
        return false;
    }

    /** 是否“生命态形状”：有 alive/health 读法，且有 damage/hurt/setHealth/kill 写法之一（按类缓存）。 */
    private static boolean lifeClass(Class<?> c) {
        if (c == null) {
            return false;
        }
        Boolean b = LIFE_CLASS.get(c);
        if (b != null) {
            return b.booleanValue();
        }
        boolean ok = false;
        try {
            if (!c.isInterface() && !c.isEnum() && !c.isAnnotation() && !Entity.class.isAssignableFrom(c)
                    && !isFramework(c)) {
                boolean read = false;
                boolean write = false;
                for (Method m : c.getMethods()) {
                    try {
                        int pc = m.getParameterCount();
                        Class<?> rt = m.getReturnType();
                        String n = m.getName().toLowerCase(Locale.ROOT);
                        if (pc == 0 && (rt == boolean.class || rt == Boolean.class)
                                && (n.equals("alive") || n.equals("isalive"))) {
                            read = true;
                        } else if (pc == 0 && Number.class.isAssignableFrom(box(rt))
                                && (n.equals("health") || n.equals("gethealth"))) {
                            read = true;
                        } else if ((n.equals("damage") || n.equals("hurt")) && hasNumericParam(m)) {
                            write = true;
                        } else if (pc == 1 && rawNumeric(m.getParameterTypes()[0])
                                && (n.equals("sethealth") || n.equals("sethp") || n.equals("setlife"))) {
                            write = true;
                        } else if (pc == 0 && (n.equals("kill") || n.equals("die") || n.equals("remove"))) {
                            write = true;
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("RegistryLifeProbe.lifeClass.method", t);
                    }
                }
                ok = read && write;
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.lifeClass", t);
        }
        LIFE_CLASS.put(c, Boolean.valueOf(ok));
        return ok;
    }

    private static boolean hookRelevant(ModuleIndex.ClassModel cm, ModuleIndex.Hook h) {
        try {
            String cn = cm == null || cm.name == null ? "" : cm.name.toLowerCase(Locale.ROOT);
            String mn = h == null || h.member == null ? "" : h.member.toLowerCase(Locale.ROOT);
            boolean managerish = containsAny(cn, MANAGER_WORDS);
            if (h.kind == 0 || h.kind == 1) {
                return managerish || containsAny(mn, MEMBER_WORDS);
            }
            return managerish;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ 定位

    private static Found locate(Object target) {
        if (target == null) {
            return null;
        }
        UUID tId = null;
        try {
            if (target instanceof Entity ent) {
                tId = ent.getUUID();
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.locate.uuid", t);
        }
        long now = System.nanoTime();
        if (tId != null) {
            Cache c = CACHE.get(tId);
            if (c != null) {
                Object ref = c.target.get();
                if (ref == target && c.found != null && (now - c.at) <= CACHE_MS * 1_000_000L
                        && AttachedStateProbe.isAlive(c.found.state)) {
                    return c.found;
                }
                CACHE.remove(tId, c);
            }
        }
        if (!mightHaveObject(target)) {
            return null;
        }
        ModuleIndex.JarModel m = ModuleIndex.ofClass(target.getClass());
        if (m == null) {
            return null;
        }
        Set<UUID> want = new LinkedHashSet<UUID>();
        if (tId != null) {
            want.add(tId);
        }
        try {
            List<UUID> extra = ownerUuids(target);
            if (extra != null) {
                want.addAll(extra);
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.locate.owner", t);
        }
        List<Object> pool = new ArrayList<Object>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        List<Object> containers = new ArrayList<Object>();
        int hooks = 0;
        for (ModuleIndex.ClassModel cm : m.classes) {
            if (cm == null || cm.ref == null || hooks >= MAX_HOOKS) {
                continue;
            }
            Class<?> c = cm.ref;
            if (!Reflect.allowed(c) || isFramework(c)) {
                continue;
            }
            for (ModuleIndex.Hook h : cm.hooks) {
                if (hooks >= MAX_HOOKS) {
                    break;
                }
                if (!hookRelevant(cm, h)) {
                    continue;
                }
                hooks++;
                try {
                    Object v = null;
                    if (h.kind == 0) {
                        v = Reflect.staticField(c, h.member);
                    } else if (h.kind == 1) {
                        v = Reflect.callStatic(c, h.member, null);
                    } else if (h.kind == 3) {
                        v = callFactory(c, h.member, want, target);
                    }
                    if (v == null) {
                        continue;
                    }
                    if (v instanceof Map<?, ?> || v instanceof Collection<?> || v instanceof Object[]) {
                        if (v instanceof Map<?, ?> || v instanceof Collection<?>) {
                            containers.add(v);
                        }
                        collect(v, pool, seen);
                    } else if (isLifeObject(v) && !containsIdentity(pool, v)) {
                        pool.add(v);
                    }
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.locate.hook", t);
                }
            }
        }
        Object match = null;
        String how = null;
        for (Object o : pool) {
            if (identityMatch(o, want)) {
                match = o;
                how = "uuid";
                break;
            }
        }
        if (match == null) {
            Object only = null;
            int n = 0;
            for (Object o : pool) {
                n++;
                only = o;
                if (n > 1) {
                    break;
                }
            }
            if (n == 1) {
                match = only;
                how = "unique";
            }
        }
        if (match == null) {
            return null;
        }
        Found f = new Found(match, how, containers);
        FOUND.incrementAndGet();
        if (tId != null) {
            if (CACHE.size() > 128) {
                CACHE.clear();
            }
            CACHE.put(tId, new Cache(target, f, now));
        }
        return f;
    }

    private static boolean containsIdentity(List<Object> list, Object o) {
        for (Object p : list) {
            if (p == o) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLifeObject(Object o) {
        try {
            if (o == null || o instanceof Entity || o instanceof CharSequence || o instanceof Number
                    || o instanceof Boolean || o instanceof Class<?> || o instanceof Enum<?>) {
                return false;
            }
            return lifeClass(o.getClass());
        } catch (Throwable t) {
            return false;
        }
    }

    private static void collect(Object v, List<Object> pool, Set<Object> seen) {
        try {
            if (v == null) {
                return;
            }
            if (v instanceof Map<?, ?> map) {
                int n = 0;
                for (Object o : map.values()) {
                    if (n++ >= MAX_POOL || pool.size() >= MAX_POOL) {
                        break;
                    }
                    if (isLifeObject(o) && !containsIdentity(pool, o)) {
                        pool.add(o);
                    }
                }
                return;
            }
            if (v instanceof Collection<?> col) {
                int n = 0;
                for (Object o : col) {
                    if (n++ >= MAX_POOL || pool.size() >= MAX_POOL) {
                        break;
                    }
                    if (isLifeObject(o) && !containsIdentity(pool, o)) {
                        pool.add(o);
                    }
                }
                return;
            }
            if (v instanceof Object[] arr) {
                int n = 0;
                for (Object o : arr) {
                    if (n++ >= MAX_POOL || pool.size() >= MAX_POOL) {
                        break;
                    }
                    if (isLifeObject(o) && !containsIdentity(pool, o)) {
                        pool.add(o);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.collect", t);
        }
    }

    /** 用归属 UUID 调单参静态工厂（如 get(UUID)）；参数类型匹配不上就跳过。 */
    private static Object callFactory(Class<?> c, String name, Set<UUID> want, Object target) {
        try {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != 1
                        || !Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Class<?> p = m.getParameterTypes()[0];
                List<Object> args = new ArrayList<Object>();
                if (p == UUID.class) {
                    args.addAll(want);
                } else if (p == int.class || p == Integer.class) {
                    args.add(Integer.valueOf(target instanceof Entity ent ? ent.getId() : -1));
                } else if (p == long.class || p == Long.class) {
                    args.add(Long.valueOf(target instanceof Entity ent ? ent.getId() : -1));
                } else if (p == String.class) {
                    for (UUID u : want) {
                        args.add(String.valueOf(u));
                    }
                    args.add(String.valueOf(target instanceof Entity ent ? ent.getId() : -1));
                } else if (p == Object.class) {
                    args.addAll(want);
                    args.add(target);
                } else if (Entity.class.isAssignableFrom(p)) {
                    if (!(target instanceof Entity)) {
                        continue;
                    }
                    args.add(target);
                }
                int tries = 0;
                for (Object a : args) {
                    if (tries++ >= 4) {
                        break;
                    }
                    try {
                        m.setAccessible(true);
                        Object r = m.invoke(null, a);
                        if (r != null) {
                            return r;
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("RegistryLifeProbe.callFactory.invoke", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.callFactory", t);
        }
        return null;
    }

    /** 目标上“归属 UUID”：名字带 owner/truth/target/master/source/bind 的 UUID 字段或无参方法。 */
    private static List<UUID> ownerUuids(Object target) {
        List<UUID> out = new ArrayList<UUID>();
        if (target == null) {
            return out;
        }
        try {
            for (Method m : target.getClass().getMethods()) {
                if (m.getParameterCount() != 0 || Modifier.isStatic(m.getModifiers())
                        || m.getReturnType() != UUID.class) {
                    continue;
                }
                String n = m.getName().toLowerCase(Locale.ROOT);
                if (!containsAny(n, OWNER_WORDS)) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    Object v = m.invoke(target);
                    if (v instanceof UUID u && !out.contains(u)) {
                        out.add(u);
                        if (out.size() >= 4) {
                            return out;
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.ownerMethod", t);
                }
            }
            for (Class<?> q = target.getClass(); q != null && q != Object.class; q = q.getSuperclass()) {
                if (isFramework(q)) {
                    continue;
                }
                for (Field f : q.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType() != UUID.class) {
                        continue;
                    }
                    String n = f.getName().toLowerCase(Locale.ROOT);
                    if (!containsAny(n, OWNER_WORDS)) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(target);
                        if (v instanceof UUID u && !out.contains(u)) {
                            out.add(u);
                            if (out.size() >= 4) {
                                return out;
                            }
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("RegistryLifeProbe.ownerField", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.ownerUuids", t);
        }
        return out;
    }

    /** 候选生命态自己的 UUID（id()/getId()/uuid()/字段 id/uuid）。 */
    private static UUID stateIdentity(Object state) {
        if (state == null) {
            return null;
        }
        try {
            for (Method m : state.getClass().getMethods()) {
                if (m.getParameterCount() != 0 || Modifier.isStatic(m.getModifiers())
                        || m.getReturnType() != UUID.class) {
                    continue;
                }
                String n = m.getName().toLowerCase(Locale.ROOT);
                if (!(n.equals("id") || n.equals("getid") || n.equals("uuid") || n.equals("getuuid")
                        || n.equals("identity") || n.equals("getidentity") || n.contains("owner"))) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    Object v = m.invoke(state);
                    if (v instanceof UUID u) {
                        return u;
                    }
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.stateIdentity.method", t);
                }
            }
            for (Class<?> q = state.getClass(); q != null && q != Object.class; q = q.getSuperclass()) {
                if (isFramework(q)) {
                    continue;
                }
                for (Field f : q.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType() != UUID.class) {
                        continue;
                    }
                    String n = f.getName().toLowerCase(Locale.ROOT);
                    if (!n.contains("id") && !n.contains("uuid") && !n.contains("owner")) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(state);
                        if (v instanceof UUID u) {
                            return u;
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("RegistryLifeProbe.stateIdentity.field", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.stateIdentity", t);
        }
        return null;
    }

    private static boolean identityMatch(Object o, Set<UUID> want) {
        if (o == null || want == null || want.isEmpty()) {
            return false;
        }
        try {
            UUID id = stateIdentity(o);
            if (id != null && want.contains(id)) {
                return true;
            }
            // 其它名字的 UUID 方法（如 getOwnerId）也认，但只读无参 UUID 方法。
            for (Method m : o.getClass().getMethods()) {
                if (m.getParameterCount() != 0 || Modifier.isStatic(m.getModifiers())
                        || m.getReturnType() != UUID.class) {
                    continue;
                }
                if ("id".equals(m.getName()) || "getId".equals(m.getName())) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    Object v = m.invoke(o);
                    if (v instanceof UUID u && want.contains(u)) {
                        return true;
                    }
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.identityMatch", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.identityMatch.outer", t);
        }
        return false;
    }

    // ------------------------------------------------------------------ 压灭

    private static boolean killState(Object state, Object target) {
        try {
            if (state == null) {
                return false;
            }
            if (!AttachedStateProbe.isAlive(state)) {
                return true;
            }
            float max = 1024.0F;
            Float mh = invokeNumber(state, "maxHealth");
            if (mh == null) {
                mh = invokeNumber(state, "getMaxHealth");
            }
            if (mh != null && Float.isFinite(mh.floatValue()) && mh.floatValue() >= 1.0F) {
                max = mh.floatValue();
            }
            int hits = (int) Math.ceil(max / HIT_DAMAGE) + 2;
            if (hits < 4) {
                hits = 4;
            }
            if (hits > MAX_HITS) {
                hits = MAX_HITS;
            }
            DamageSource src = sourceOf(target);
            int done = 0;
            for (int i = 0; i < hits; i++) {
                if (!AttachedStateProbe.isAlive(state)) {
                    break;
                }
                resetHurt(state);
                if (!invokeDamage(state, HIT_DAMAGE, src, target)) {
                    break;
                }
                done++;
            }
            if (AttachedStateProbe.isAlive(state)) {
                invokeZeroSetter(state);
            }
            if (AttachedStateProbe.isAlive(state)) {
                invokeNoArg(state, "kill");
            }
            if (AttachedStateProbe.isAlive(state)) {
                invokeNoArg(state, "remove");
            }
            boolean dead = !AttachedStateProbe.isAlive(state);
            Float hp = readHealth(state);
            GuardEvents.reportThrottled("regLifeKill:" + state.getClass().getName(),
                    "[通用登记态] 压灭生命态=" + state.getClass().getSimpleName()
                            + "｜max=" + max + "｜damage×" + done + "｜血=" + hp + "｜已死=" + dead);
            return dead;
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.killState", t);
            return false;
        }
    }

    private static DamageSource sourceOf(Object target) {
        try {
            if (target instanceof Entity ent && ent.level() != null) {
                return ent.level().damageSources().genericKill();
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.sourceOf", t);
        }
        return null;
    }

    /** 清受击窗口（通用 hurtTime 语义字段：候选自身或它的 visual/getVisual 返回对象里的 int）。 */
    private static void resetHurt(Object state) {
        try {
            if (state == null) {
                return;
            }
            zeroHurtFields(state);
            for (String n : new String[]{"visual", "getVisual", "visualState", "getVisualState"}) {
                Object vis = invokeNoArg(state, n);
                if (vis != null && vis != state) {
                    zeroHurtFields(vis);
                    break;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.resetHurt", t);
        }
    }

    private static void zeroHurtFields(Object holder) {
        try {
            for (Class<?> q = holder.getClass(); q != null && q != Object.class; q = q.getSuperclass()) {
                if (isFramework(q)) {
                    continue;
                }
                for (Field f : q.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if (f.getType() != int.class && f.getType() != Integer.class) {
                        continue;
                    }
                    String n = f.getName().toLowerCase(Locale.ROOT);
                    if (!n.contains("hurttime") && !n.equals("hurt")) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        f.setInt(holder, 0);
                    } catch (Throwable t) {
                        SilentWatch.count("RegistryLifeProbe.zeroHurt", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.zeroHurtFields", t);
        }
    }

    private static boolean invokeDamage(Object state, float amount, DamageSource src, Object target) {
        try {
            for (Method m : state.getClass().getMethods()) {
                String n = m.getName();
                if (!"damage".equals(n) && !"hurt".equals(n)) {
                    continue;
                }
                Class<?>[] ps = m.getParameterTypes();
                try {
                    if (ps.length == 2 && rawNumeric(ps[0]) && !rawNumeric(ps[1])) {
                        Object a = coerceNumber(ps[0], amount);
                        Object b = null;
                        if (ps[1].isInstance(src)) {
                            b = src;
                        } else if (ps[1].isInstance(target)) {
                            b = target;
                        } else if (ps[1] == Object.class) {
                            b = src;
                        }
                        if (a != null && b != null) {
                            m.setAccessible(true);
                            m.invoke(state, a, b);
                            return true;
                        }
                    } else if (ps.length == 1 && rawNumeric(ps[0])) {
                        Object a = coerceNumber(ps[0], amount);
                        if (a != null) {
                            m.setAccessible(true);
                            m.invoke(state, a);
                            return true;
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.invokeDamage", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.invokeDamage.outer", t);
        }
        return false;
    }

    private static void invokeZeroSetter(Object state) {
        try {
            for (Method m : state.getClass().getMethods()) {
                if (m.getParameterCount() != 1 || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                String n = m.getName().toLowerCase(Locale.ROOT);
                if (!n.equals("sethealth") && !n.equals("sethp") && !n.equals("setlife")) {
                    continue;
                }
                Object z = coerceNumber(m.getParameterTypes()[0], 0.0F);
                if (z == null) {
                    continue;
                }
                try {
                    m.setAccessible(true);
                    m.invoke(state, z);
                    return;
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.zeroSetter", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.invokeZeroSetter", t);
        }
    }

    private static Object invokeNoArg(Object o, String name) {
        try {
            for (Method m : o.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getName().equals(name)) {
                    m.setAccessible(true);
                    return m.invoke(o);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.invokeNoArg", t);
        }
        return null;
    }

    private static Float invokeNumber(Object o, String name) {
        try {
            Object v = invokeNoArg(o, name);
            if (v instanceof Number n) {
                return Float.valueOf(n.floatValue());
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.invokeNumber", t);
        }
        return null;
    }

    private static Float readHealth(Object state) {
        try {
            Float v = invokeNumber(state, "health");
            if (v == null) {
                v = invokeNumber(state, "getHealth");
            }
            return v;
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.readHealth", t);
            return null;
        }
    }

    // ------------------------------------------------------------------ 撤登记

    private static int unlink(Found f, Object target, UUID key) {
        int removed = 0;
        try {
            for (Object cont : f.containers) {
                if (cont instanceof Map<?, ?> map) {
                    try {
                        java.util.Iterator<?> it = map.entrySet().iterator();
                        while (it.hasNext()) {
                            Map.Entry<?, ?> e = (Map.Entry<?, ?>) it.next();
                            Object v = e.getValue();
                            if (v == f.state || v == target) {
                                it.remove();
                                removed++;
                            }
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("RegistryLifeProbe.unlink.map", t);
                    }
                } else if (cont instanceof Collection<?> col) {
                    try {
                        if (col.removeIf(x -> x == f.state || x == target)) {
                            removed++;
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("RegistryLifeProbe.unlink.col", t);
                    }
                }
            }
            if (key != null) {
                List<Method> calls = new ArrayList<Method>();
                List<Class<?>> owners = new ArrayList<Class<?>>();
                try {
                    ModuleIndex.JarModel m = ModuleIndex.ofClass(target.getClass());
                    if (m != null) {
                        for (ModuleIndex.ClassModel cm : m.classes) {
                            if (cm == null || cm.ref == null || isFramework(cm.ref)) {
                                continue;
                            }
                            String cn = cm.name == null ? "" : cm.name.toLowerCase(Locale.ROOT);
                            if (!containsAny(cn, MANAGER_WORDS)) {
                                continue;
                            }
                            collectUnlinkMethods(cm.ref, calls, owners, 8);
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.unlink.managers", t);
                }
                try {
                    collectUnlinkMethods(target.getClass(), calls, owners, 6);
                } catch (Throwable t) {
                    SilentWatch.count("RegistryLifeProbe.unlink.targetClass", t);
                }
                int calls2 = 0;
                for (int i = 0; i < calls.size() && calls2 < 12; i++) {
                    try {
                        calls.get(i).setAccessible(true);
                        calls.get(i).invoke(null, key);
                        calls2++;
                        removed++;
                    } catch (Throwable t) {
                        SilentWatch.count("RegistryLifeProbe.unlink.invoke", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.unlink", t);
        }
        if (removed > 0) {
            UNLINKED.addAndGet(removed);
        }
        return removed;
    }

    private static void collectUnlinkMethods(Class<?> c, List<Method> out, List<Class<?>> owners, int max) {
        try {
            int added = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (added >= max) {
                    break;
                }
                if (!Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 1
                        || m.getParameterTypes()[0] != UUID.class) {
                    continue;
                }
                String n = m.getName().toLowerCase(Locale.ROOT);
                if (!n.contains("unregister") && !n.contains("remove") && !n.contains("delete")
                        && !n.contains("erase") && !n.contains("drop") && !n.contains("unlink")) {
                    continue;
                }
                if (!out.contains(m)) {
                    out.add(m);
                    owners.add(c);
                    added++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.collectUnlinkMethods", t);
        }
    }

    // ------------------------------------------------------------------ 小工具

    private static boolean containsAny(String s, String[] words) {
        if (s == null || s.isEmpty() || words == null) {
            return false;
        }
        String low = s.toLowerCase(Locale.ROOT);
        for (String w : words) {
            if (w != null && !w.isEmpty() && low.contains(w)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasNumericParam(Method m) {
        try {
            for (Class<?> p : m.getParameterTypes()) {
                if (rawNumeric(p)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.hasNumericParam", t);
        }
        return false;
    }

    private static Class<?> box(Class<?> c) {
        if (c == null) {
            return Void.class;
        }
        if (!c.isPrimitive()) {
            return c;
        }
        if (c == float.class) {
            return Float.class;
        }
        if (c == double.class) {
            return Double.class;
        }
        if (c == int.class) {
            return Integer.class;
        }
        if (c == long.class) {
            return Long.class;
        }
        if (c == short.class) {
            return Short.class;
        }
        if (c == byte.class) {
            return Byte.class;
        }
        if (c == boolean.class) {
            return Boolean.class;
        }
        return c;
    }

    private static boolean rawNumeric(Class<?> c) {
        Class<?> b = box(c);
        return b == Float.class || b == Double.class || b == Integer.class || b == Long.class
                || b == Short.class || b == Byte.class;
    }

    private static Object coerceNumber(Class<?> type, float value) {
        try {
            Class<?> b = box(type);
            if (b == Float.class) {
                return Float.valueOf(value);
            }
            if (b == Double.class) {
                return Double.valueOf(value);
            }
            if (b == Integer.class) {
                return Integer.valueOf(Math.round(value));
            }
            if (b == Long.class) {
                return Long.valueOf(Math.round(value));
            }
            if (b == Short.class) {
                return Short.valueOf((short) Math.round(value));
            }
            if (b == Byte.class) {
                return Byte.valueOf((byte) Math.round(value));
            }
        } catch (Throwable t) {
            SilentWatch.count("RegistryLifeProbe.coerceNumber", t);
        }
        return null;
    }
}
