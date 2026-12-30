package com.terminalbane.core;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261227 · 通用做法】**附着生命状态探针**：不按第三方名称，按对象图与公开行为寻找
 * 挂在可见实体上的非实体生命状态对象。
 *
 * <p>有些实现把存活/血量放在另一个对象里（可见实体只是一个壳）。本类只依赖通用结构：
 * <ul>
 *   <li>沿目标实体的实例字段（含 Map/Iterable/数组，深度最多 2）寻找候选对象；</li>
 *   <li>候选必须同时具备<b>生命读法</b>（{@code alive()/isAlive()/health()/getHealth()} 之一）
 *       与<b>可写入口</b>（{@code damage/hurt(float, DamageSource)}、{@code damage(float)} 或 {@code setHealth(float)} 之一）；</li>
 *   <li>通过候选自己的生命读法复核结果；仍活着时，有限次用候选的写入入口尝试，并兜底清零其自身
 *       健康语义数值字段（不触碰实体自身的血量字段逻辑）。</li>
 * </ul>
 *
 * <p>纪律：
 * <ul>
 *   <li>不包含任何第三方包名/类名/方法名/字段名；方法名只用通用的 alive/health/damage/hurt/set 语义；</li>
 *   <li>不进入其它实体或玩家（候选为 {@link Entity} 直接跳过）；不处理客户端、真实玩家；</li>
 *   <li>只读扫描 + 有限次数调用，预算固定（96 字段、深度 2、每候选最多 64 次伤害尝试），异常全部计数后回退；</li>
 *   <li>只在已判定的处决/验尸链中调用；探测失败不影响原有处决链。</li>
 * </ul>
 */
public final class AttachedStateProbe {

    public static final AtomicLong SCANS = new AtomicLong();
    public static final AtomicLong CANDIDATES = new AtomicLong();
    public static final AtomicLong HITS = new AtomicLong();
    public static final AtomicLong DAMAGE_CALLS = new AtomicLong();
    public static final AtomicLong FIELD_WRITES = new AtomicLong();
    public static final AtomicLong NESTED_WRITES = new AtomicLong();
    public static final AtomicLong FAILED = new AtomicLong();

    private static final int MAX_DEPTH = 2;
    private static final int MAX_FIELDS = 96;
    private static final int MAX_COLLECTION = 16;
    private static final int MAX_CANDIDATES = 4;
    private static final int MAX_HITS = 64;
    private static final float MAX_DAMAGE = 1_000_000.0F;

    private static final Map<Class<?>, Field[]> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, Api> API_CACHE = new ConcurrentHashMap<>();
    private static final Api NO_API = new Api();

    private static final String[] SKIP_PKGS = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "net.minecraftforge.",
            "com.mojang.", "org.lwjgl.", "it.unimi.", "io.netty.", "com.google.", "org.apache.",
            "org.slf4j.", "org.objectweb.", "org.jetbrains.", "org.spongepowered.", "cpw.", "com.terminalbane."
    };

    private static final String[] HEALTH_WORDS = {
            "health", "hp", "life", "vital", "vitality", "hitpoint", "hitpoints", "blood"
    };
    private static final String[] HEALTH_SKIP = {
            "max", "regen", "timer", "time", "tick", "ticks", "cooldown", "scale", "speed",
            "damage", "resist", "resistance", "absorption", "armor", "food", "exp", "level",
            "id", "uuid", "age", "x", "y", "z", "yaw", "pitch", "dist", "distance",
            "last", "base", "limit", "cap", "current", "sync"
    };

    private AttachedStateProbe() {
    }

    /** 一次候选对象的方法表（按类缓存）。 */
    private static final class Api {
        Method alive;
        Method dead;
        Method health;
        Method setter;
        final List<Action> actions = new ArrayList<>();

        boolean valid() {
            return (alive != null || dead != null || health != null)
                    && (setter != null || !actions.isEmpty());
        }
    }

    /** 一个可调用的生命写入入口。 */
    private static final class Action {
        final Method method;
        final int kind;              // 0: (num), 1: (num, ctx), 2: (ctx, num)
        final Class<?> numType;
        final Class<?> ctxType;

        Action(Method method, int kind, Class<?> numType, Class<?> ctxType) {
            this.method = method;
            this.kind = kind;
            this.numType = numType;
            this.ctxType = ctxType;
        }
    }

    private static final class Node {
        final Object value;
        final int depth;

        Node(Object value, int depth) {
            this.value = value;
            this.depth = depth;
        }
    }

    // ------------------------------------------------------------------ 对外入口

    /** 找到第一个符合行为形状的附着生命对象；没有返回 null。只读。 */
    public static Object find(LivingEntity target) {
        try {
            if (!canProbe(target)) {
                return null;
            }
            List<Object> found = collectCandidates(target);
            return found.isEmpty() ? null : found.get(0);
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.find", t);
            return null;
        }
    }

    /** 真实目标是否仍被一个附着状态判定为“活着”（没有状态时返回 false）。 */
    public static boolean hasLiveAttachedState(LivingEntity target) {
        Object state = find(target);
        return state != null && isAlive(state);
    }

    /** 判断一个附着状态对象是否仍活着；读法失败时按“仍活着”失败闭合（true）。 */
    public static boolean isAlive(Object state) {
        if (state == null) {
            return false;
        }
        try {
            Api api = apiOf(state.getClass());
            if (api == null) {
                return true;
            }
            Boolean alive = invokeBool(api.alive, state);
            if (alive != null && !alive.booleanValue()) {
                return false;
            }
            Boolean dead = invokeBool(api.dead, state);
            if (dead != null && dead.booleanValue()) {
                return false;
            }
            Float hp = invokeHealth(api.health, state);
            if (hp != null && !Float.isNaN(hp)) {
                return hp.floatValue() > 0.0F;
            }
            return alive == null || alive.booleanValue();
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.isAlive", t);
            return true;
        }
    }

    /**
     * 从一个附着生命状态对象读取通用身份（只认 UUID 语义：无参 getUUID/uuid/id/getId/getOwnerId/ownerId
     * 方法或 UUID 类型字段；不认具体第三方类名/字段名）。失败返回 null。
     */
    public static java.util.UUID identityOf(Object state) {
        if (state == null) {
            return null;
        }
        try {
            String[] methodNames = {"getUUID", "uuid", "getId", "id", "getOwnerId", "ownerId"};
            for (String mn : methodNames) {
                for (Class<?> q = state.getClass(); q != null && q != Object.class; q = q.getSuperclass()) {
                    try {
                        Method m = q.getDeclaredMethod(mn);
                        if (m.getParameterCount() != 0 || Modifier.isStatic(m.getModifiers())) {
                            continue;
                        }
                        m.setAccessible(true);
                        Object v = m.invoke(state);
                        java.util.UUID u = toUuid(v);
                        if (u != null) {
                            return u;
                        }
                    } catch (NoSuchMethodException ignored) {
                        /* 继续找下一个名字/父类 */
                    } catch (Throwable t) {
                        SilentWatch.count("AttachedStateProbe.identityMethod", t);
                    }
                }
            }
            for (Class<?> q = state.getClass(); q != null && q != Object.class; q = q.getSuperclass()) {
                for (Field f : q.getDeclaredFields()) {
                    try {
                        if (Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        String fn = f.getName().toLowerCase(Locale.ROOT);
                        if (!fn.equals("uuid") && !fn.equals("id") && !fn.equals("ownerid")) {
                            continue;
                        }
                        f.setAccessible(true);
                        java.util.UUID u = toUuid(f.get(state));
                        if (u != null) {
                            return u;
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("AttachedStateProbe.identityField", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.identity", t);
        }
        return null;
    }

    private static java.util.UUID toUuid(Object value) {
        if (value instanceof java.util.UUID u) {
            return u;
        }
        if (value instanceof String s && s.length() >= 32 && s.length() <= 40) {
            try {
                return java.util.UUID.fromString(s.trim());
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    /** 目标实体附着状态的通用身份（无附着状态或无 UUID 语义时返回 null）。 */
    public static java.util.UUID attachedIdentityOf(LivingEntity target) {
        try {
            if (!canProbe(target)) {
                return null;
            }
            Object state = find(target);
            return state == null ? null : identityOf(state);
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.attachedIdentityOf", t);
            return null;
        }
    }

    /**
     * 对已判死目标附着状态尝试清零/击杀。
     *
     * @return 成功压灭的附着状态数量（0 = 没找到或没能确认死亡）
     */
    public static int suppress(LivingEntity target) {
        try {
            if (!canProbe(target)) {
                return 0;
            }
            SCANS.incrementAndGet();
            DamageSource source = resolveSource(target);
            int hit = suppressHolder(target, source, target);
            if (hit <= 0) {
                // 【20261227 · 通用做法】实例字段里找不到时，再看目标自身模块的静态登记表/工厂里有没有对应生命态。
                try {
                    hit = RegistryLifeProbe.suppress(target);
                } catch (Throwable t) {
                    SilentWatch.count("AttachedStateProbe.registryLife", t);
                }
            }
            return hit;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.suppress", t);
            FAILED.incrementAndGet();
            return 0;
        }
    }

    /**
     * 通用嵌套图写血：遍历目标实体的非静态字段（含容器，深度≤3），把非实体对象里健康语义的数值字段写 0。
     * 不要求对方有 alive/damage 方法，也不依赖任何字段/类名品牌；不进入其它实体/玩家或 MC/JDK/自身对象。
     *
     * @return 实际写入的字段数
     */
    public static int zeroNestedHealthFields(LivingEntity target) {
        try {
            if (!canProbe(target)) {
                return 0;
            }
            int writes = zeroNestedInHolder(target);
            if (writes > 0) {
                NESTED_WRITES.addAndGet(writes);
                GuardEvents.reportThrottled("nestedHealth:" + target.getUUID(),
                        "[通用附态·嵌套图] 已清零 " + writes + " 个健康语义字段");
            }
            return writes;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.zeroNested", t);
            return 0;
        }
    }

    public static String line() {
        return "附态=扫" + SCANS.get() + "/候" + CANDIDATES.get() + "/灭" + HITS.get()
                + "/呼" + DAMAGE_CALLS.get() + "/写" + FIELD_WRITES.get()
                + "/嵌套" + NESTED_WRITES.get() + "/败" + FAILED.get();
    }

    // ------------------------------------------------------------------ 内部

    /** 测试/内部入口：从一个普通持有者对象开始扫描并压制候选，不依赖目标实体类型。 */
    static int suppressHolder(Object holder, DamageSource source, Entity context) {
        try {
            if (holder == null) {
                return 0;
            }
            List<Object> candidates = collectCandidates(holder);
            for (Object state : candidates) {
                CANDIDATES.incrementAndGet();
                if (suppressState(state, source, context)) {
                    HITS.incrementAndGet();
                    return 1;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.suppressHolder", t);
            FAILED.incrementAndGet();
        }
        return 0;
    }

    static Object findInHolder(Object holder) {
        try {
            List<Object> found = collectCandidates(holder);
            return found.isEmpty() ? null : found.get(0);
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.findInHolder", t);
            return null;
        }
    }

    private static boolean canProbe(LivingEntity target) {
        try {
            if (target == null) {
                return false;
            }
            try {
                if (target.level() != null && target.level().isClientSide()) {
                    return false;
                }
            } catch (Throwable t) {
                SilentWatch.count("AttachedStateProbe.level", t);
                return false;
            }
            if (target instanceof Player p && BaneCore.isRealPlayer(p)) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.canProbe", t);
            return false;
        }
    }

    private static DamageSource resolveSource(LivingEntity target) {
        try {
            DamageSource own = DeathCard.source(target);
            if (own != null) {
                return own;
            }
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.sourceOwn", t);
        }
        try {
            return target.damageSources().genericKill();
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.sourceVanilla", t);
            return null;
        }
    }

    private static boolean suppressState(Object state, DamageSource source, Entity context) {
        try {
            Api api = apiOf(state.getClass());
            if (api == null || !isAlive(state)) {
                return false;
            }
            boolean touched = false;
            // 1) 若存在 setHealth/setHp/setLife 语义的写入器，先直接置 0 并读回。
            if (api.setter != null) {
                Object zero = coerceNumber(0.0F, api.setter.getParameterTypes()[0]);
                if (zero != null) {
                    try {
                        api.setter.invoke(state, zero);
                        touched = true;
                    } catch (Throwable t) {
                        SilentWatch.count("AttachedStateProbe.setter", t);
                    }
                }
            }
            if (touched && !isAlive(state)) {
                return true;
            }
            // 2) 通过候选自己的 damage/hurt 入口有限次尝试（按当前血量自适应伤害，保留上限）。
            for (Action action : api.actions) {
                boolean invokable = false;
                for (int i = 0; i < MAX_HITS; i++) {
                    if (!isAlive(state)) {
                        break;
                    }
                    float hp = readHealth(state);
                    float amount = (Float.isFinite(hp) && hp > 0.0F)
                            ? Math.min(MAX_DAMAGE, Math.max(1.0F, hp + 1.0F)) : 50.0F;
                    try {
                        if (!invokeAction(action, state, source, context, amount)) {
                            break;
                        }
                        invokable = true;
                        touched = true;
                        DAMAGE_CALLS.incrementAndGet();
                    } catch (Throwable t) {
                        SilentWatch.count("AttachedStateProbe.action", t);
                        break;
                    }
                }
                if (invokable && !isAlive(state)) {
                    break;
                }
            }
            if (isAlive(state)) {
                // 3) 兜底：清零候选自身对象图中健康语义的数值字段。
                int writes = zeroHealthFields(state);
                if (writes > 0) {
                    FIELD_WRITES.addAndGet(writes);
                    touched = true;
                }
            }
            boolean dead = !isAlive(state);
            if (dead && touched) {
                GuardEvents.reportThrottled("attachedState:" + state.getClass().getName(),
                        "[通用附态] 已通过附着对象自身生命入口压灭 " + state.getClass().getSimpleName()
                                + "｜伤害调用=" + DAMAGE_CALLS.get());
                return true;
            }
            return dead;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.suppressState", t);
            FAILED.incrementAndGet();
            return false;
        }
    }

    /** 从一个持有者对象开始 BFS 收集候选（不把根自身当候选；根是实体/普通对象均可）。 */
    private static List<Object> collectCandidates(Object holder) {
        List<Object> out = new ArrayList<>();
        if (holder == null) {
            return out;
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        Deque<Node> queue = new ArrayDeque<>();
        queue.add(new Node(holder, 0));
        int[] budget = {MAX_FIELDS};
        while (!queue.isEmpty() && out.size() < MAX_CANDIDATES && budget[0] > 0) {
            Node node = queue.removeFirst();
            Object value = node.value;
            if (value == null || !seen.add(value)) {
                continue;
            }
            if (isContainer(value)) {
                expandContainer(value, node.depth + 1, queue, seen, budget);
                continue;
            }
            if (node.depth > 0) {
                if (shouldSkipObject(value)) {
                    continue;
                }
                if (isCandidate(value)) {
                    out.add(value);
                    continue;
                }
            }
            if (node.depth >= MAX_DEPTH) {
                continue;
            }
            for (Field f : fieldsOf(value.getClass())) {
                if (budget[0]-- <= 0) {
                    break;
                }
                try {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (ft.isPrimitive() || ft == String.class || ft == Class.class
                            || Enum.class.isAssignableFrom(ft)) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object child = f.get(value);
                    if (child == null || child == holder || child == value) {
                        continue;
                    }
                    if (child instanceof Entity || child instanceof Class || child instanceof Thread
                            || child instanceof ClassLoader || child instanceof String) {
                        continue;
                    }
                    if (!isContainer(child) && shouldSkipObject(child)) {
                        continue;
                    }
                    queue.add(new Node(child, node.depth + 1));
                } catch (Throwable t) {
                    SilentWatch.count("AttachedStateProbe.field", t);
                }
            }
        }
        return out;
    }

    private static void expandContainer(Object container, int depth, Deque<Node> queue,
                                        Set<Object> seen, int[] budget) {
        try {
            Iterable<?> values = null;
            if (container instanceof Map<?, ?> map) {
                values = map.values();
            } else if (container instanceof Iterable<?> it) {
                values = it;
            } else if (container instanceof java.util.Optional<?> opt) {
                values = opt.isPresent() ? java.util.Collections.singletonList(opt.get()) : java.util.Collections.emptyList();
            } else if (container instanceof java.lang.ref.Reference<?> ref) {
                Object refValue = ref.get();
                values = refValue == null ? java.util.Collections.emptyList() : java.util.Collections.singletonList(refValue);
            } else if (container.getClass().isArray() && !container.getClass().getComponentType().isPrimitive()) {
                Object[] arr = (Object[]) container;
                values = java.util.Arrays.asList(arr);
            }
            if (values == null) {
                return;
            }
            int n = 0;
            for (Object v : values) {
                if (n++ >= MAX_COLLECTION || budget[0]-- <= 0) {
                    break;
                }
                if (v == null || v instanceof Entity || v instanceof Class || v instanceof Thread
                        || v instanceof ClassLoader || v instanceof String) {
                    continue;
                }
                if (!isContainer(v) && shouldSkipObject(v)) {
                    continue;
                }
                queue.add(new Node(v, depth));
            }
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.container", t);
        }
    }

    private static boolean isContainer(Object value) {
        return value instanceof Map<?, ?> || value instanceof Iterable<?>
                || value instanceof java.util.Optional<?> || value instanceof java.lang.ref.Reference<?>
                || (value.getClass().isArray() && !value.getClass().getComponentType().isPrimitive());
    }

    private static boolean shouldSkipObject(Object value) {
        try {
            if (value == null || value instanceof Entity || value instanceof Class<?>
                    || value instanceof Thread || value instanceof ClassLoader || value instanceof Enum<?>) {
                return true;
            }
            String n = value.getClass().getName();
            for (String p : SKIP_PKGS) {
                if (n.startsWith(p)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.shouldSkip", t);
            return true;
        }
    }

    private static boolean isCandidate(Object value) {
        try {
            if (value == null || shouldSkipObject(value)) {
                return false;
            }
            return apiOf(value.getClass()) != null;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.isCandidate", t);
            return false;
        }
    }

    private static Api apiOf(Class<?> cls) {
        if (cls == null) {
            return null;
        }
        Api cached = API_CACHE.get(cls);
        if (cached != null) {
            return cached == NO_API ? null : cached;
        }
        Api built = buildApi(cls);
        API_CACHE.put(cls, built == null ? NO_API : built);
        return built;
    }

    private static Api buildApi(Class<?> cls) {
        try {
            Api api = new Api();
            List<Method> methods = new ArrayList<>();
            Set<String> seen = new java.util.HashSet<>();
            // 全部继承链的声明方法 + 公开方法（包括接口默认实现），去重。
            Class<?> q = cls;
            int guard = 0;
            while (q != null && q != Object.class && guard++ < 16) {
                try {
                    for (Method m : q.getDeclaredMethods()) {
                        addMethod(methods, seen, m);
                    }
                } catch (Throwable t) {
                    SilentWatch.count("AttachedStateProbe.apiDeclared", t);
                }
                q = q.getSuperclass();
            }
            try {
                for (Method m : cls.getMethods()) {
                    addMethod(methods, seen, m);
                }
            } catch (Throwable t) {
                SilentWatch.count("AttachedStateProbe.apiPublic", t);
            }
            for (Method m : methods) {
                try {
                    int pc = m.getParameterCount();
                    Class<?> rt = m.getReturnType();
                    String n = m.getName().toLowerCase(Locale.ROOT);
                    boolean staticM = Modifier.isStatic(m.getModifiers());
                    if (staticM) {
                        continue;
                    }
                    if (pc == 0 && (rt == boolean.class || rt == Boolean.class)) {
                        if (n.equals("isalive") || n.equals("alive")) {
                            if (api.alive == null || n.equals("isalive")) {
                                m.setAccessible(true);
                                api.alive = m;
                            }
                        } else if (n.equals("isdead") || n.equals("isdeadordying") || n.equals("dead")) {
                            if (api.dead == null || n.equals("isdeadordying")) {
                                m.setAccessible(true);
                                api.dead = m;
                            }
                        }
                    } else if (pc == 0 && Number.class.isAssignableFrom(box(rt))) {
                        if (n.equals("gethealth") || n.equals("health") || n.equals("gethealthvalue")
                                || n.equals("currenthealth") || n.equals("getcurrenthealth")
                                || n.equals("currenthp") || n.equals("gethp")
                                || n.equals("getlife") || n.equals("hp")) {
                            if (api.health == null || n.equals("gethealth") || n.equals("health")) {
                                m.setAccessible(true);
                                api.health = m;
                            }
                        }
                    } else if (pc == 1 && rawNumeric(m.getParameterTypes()[0])
                            && (n.equals("sethealth") || n.equals("sethp") || n.equals("setlife"))) {
                        if (api.setter == null || n.equals("sethealth")) {
                            m.setAccessible(true);
                            api.setter = m;
                        }
                    } else if (n.equals("damage") || n.equals("hurt")) {
                        Action act = actionOf(m);
                        if (act != null && api.actions.size() < 4) {
                            api.actions.add(act);
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.count("AttachedStateProbe.apiMethod", t);
                }
            }
            return api.valid() ? api : null;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.buildApi", t);
            return null;
        }
    }

    private static void addMethod(List<Method> out, Set<String> seen, Method m) {
        try {
            StringBuilder key = new StringBuilder(m.getName());
            for (Class<?> p : m.getParameterTypes()) {
                key.append('|').append(p.getName());
            }
            if (seen.add(key.toString())) {
                out.add(m);
            }
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.addMethod", t);
        }
    }

    private static Action actionOf(Method m) {
        try {
            Class<?>[] ps = m.getParameterTypes();
            if (ps.length == 1 && rawNumeric(ps[0])) {
                m.setAccessible(true);
                return new Action(m, 0, ps[0], null);
            }
            if (ps.length == 2) {
                if (rawNumeric(ps[0]) && !rawNumeric(ps[1]) && isContextType(ps[1])) {
                    m.setAccessible(true);
                    return new Action(m, 1, ps[0], ps[1]);
                }
                if (isContextType(ps[0]) && rawNumeric(ps[1]) && !rawNumeric(ps[0])) {
                    m.setAccessible(true);
                    return new Action(m, 2, ps[1], ps[0]);
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.actionOf", t);
        }
        return null;
    }

    private static boolean isContextType(Class<?> t) {
        // 上下文参数可以是 DamageSource/Entity/其子类型，也可以是能够接收 target/source 的通用超类型（如 Object）。
        // 真正调用前还会用 ctxType.isInstance(...) 复核，放不进去就跳过该 action。
        return t != null && !t.isPrimitive() && t != String.class && !Number.class.isAssignableFrom(box(t));
    }

    private static boolean rawNumeric(Class<?> t) {
        Class<?> b = box(t);
        return b == Float.class || b == Double.class || b == Integer.class || b == Long.class
                || b == Short.class || b == Byte.class;
    }

    private static Class<?> box(Class<?> t) {
        if (t == null || !t.isPrimitive()) {
            return t;
        }
        if (t == float.class) return Float.class;
        if (t == double.class) return Double.class;
        if (t == int.class) return Integer.class;
        if (t == long.class) return Long.class;
        if (t == short.class) return Short.class;
        if (t == byte.class) return Byte.class;
        if (t == boolean.class) return Boolean.class;
        return t;
    }

    private static Object coerceNumber(float value, Class<?> type) {
        if (type == null) {
            return null;
        }
        if (type == float.class || type == Float.class) return Float.valueOf(value);
        if (type == double.class || type == Double.class) return Double.valueOf((double) value);
        if (type == int.class || type == Integer.class) return Integer.valueOf((int) value);
        if (type == long.class || type == Long.class) return Long.valueOf((long) value);
        if (type == short.class || type == Short.class) return Short.valueOf((short) value);
        if (type == byte.class || type == Byte.class) return Byte.valueOf((byte) value);
        return null;
    }

    private static boolean invokeAction(Action a, Object state, DamageSource source,
                                        Entity context, float amount) throws Exception {
        Object num = coerceNumber(amount, a.numType);
        if (num == null) {
            return false;
        }
        if (a.kind == 0) {
            a.method.invoke(state, num);
            return true;
        }
        Object ctx = null;
        if (a.ctxType != null) {
            if (source != null && a.ctxType.isInstance(source)) {
                ctx = source;
            } else if (context != null && a.ctxType.isInstance(context)) {
                ctx = context;
            }
        }
        if (ctx == null) {
            return false;
        }
        if (a.kind == 1) {
            a.method.invoke(state, num, ctx);
        } else {
            a.method.invoke(state, ctx, num);
        }
        return true;
    }

    private static Boolean invokeBool(Method m, Object state) {
        if (m == null) {
            return null;
        }
        try {
            Object r = m.invoke(state);
            return r instanceof Boolean b ? b : null;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.bool", t);
            return null;
        }
    }

    private static Float invokeHealth(Method m, Object state) {
        if (m == null) {
            return null;
        }
        try {
            Object r = m.invoke(state);
            return r instanceof Number n ? Float.valueOf(n.floatValue()) : null;
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.health", t);
            return null;
        }
    }

    private static float readHealth(Object state) {
        try {
            Api api = apiOf(state.getClass());
            Float f = api == null ? null : invokeHealth(api.health, state);
            return f == null ? Float.NaN : f.floatValue();
        } catch (Throwable t) {
            SilentWatch.count("AttachedStateProbe.readHealth", t);
            return Float.NaN;
        }
    }

    private static int zeroHealthFields(Object root) {
        int writes = 0;
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        Deque<Node> queue = new ArrayDeque<>();
        queue.add(new Node(root, 0));
        int budget = 48;
        while (!queue.isEmpty() && budget > 0) {
            Node node = queue.removeFirst();
            Object value = node.value;
            if (value == null || value instanceof Entity || !seen.add(value) || shouldSkipObject(value)) {
                continue;
            }
            for (Field f : fieldsOf(value.getClass())) {
                if (budget-- <= 0) {
                    break;
                }
                try {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (rawNumeric(ft) && isHealthFieldName(f.getName())) {
                        f.setAccessible(true);
                        Object zero = zeroFor(ft);
                        if (zero != null) {
                            f.set(value, zero);
                            writes++;
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.count("AttachedStateProbe.zeroField", t);
                }
            }
            if (node.depth >= 1) {
                continue;
            }
            for (Field f : fieldsOf(value.getClass())) {
                if (budget-- <= 0) {
                    break;
                }
                try {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (ft.isPrimitive() || ft == String.class || ft == Class.class) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object child = f.get(value);
                    if (child == null || child instanceof Entity || child instanceof Class<?>
                            || child instanceof Thread || child instanceof ClassLoader) {
                        continue;
                    }
                    if (!isContainer(child) && shouldSkipObject(child)) {
                        continue;
                    }
                    if (!isContainer(child)) {
                        queue.add(new Node(child, node.depth + 1));
                    }
                } catch (Throwable t) {
                    SilentWatch.count("AttachedStateProbe.zeroChild", t);
                }
            }
        }
        return writes;
    }

    static int zeroNestedInHolder(Object holder) {
        int writes = 0;
        if (holder == null) {
            return 0;
        }
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        Deque<Node> queue = new ArrayDeque<>();
        queue.add(new Node(holder, 0));
        int budget = 128;
        while (!queue.isEmpty() && budget > 0 && writes < 32) {
            Node node = queue.removeFirst();
            Object value = node.value;
            if (value == null || !seen.add(value)) {
                continue;
            }
            if (isContainer(value)) {
                expandContainer(value, node.depth + 1, queue, seen, new int[]{budget});
                continue;
            }
            if (node.depth > 0) {
                if (shouldSkipObject(value)) {
                    continue;
                }
                for (Field f : fieldsOf(value.getClass())) {
                    if (budget-- <= 0) {
                        break;
                    }
                    try {
                        if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                            continue;
                        }
                        Class<?> ft = f.getType();
                        if (rawNumeric(ft) && isHealthFieldName(f.getName())) {
                            f.setAccessible(true);
                            Object zero = zeroFor(ft);
                            if (zero != null) {
                                f.set(value, zero);
                                writes++;
                            }
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("AttachedStateProbe.nestedWrite", t);
                    }
                }
            }
            if (node.depth >= 3) {
                continue;
            }
            for (Field f : fieldsOf(value.getClass())) {
                if (budget-- <= 0) {
                    break;
                }
                try {
                    if (Modifier.isStatic(f.getModifiers()) || f.isSynthetic()) {
                        continue;
                    }
                    Class<?> ft = f.getType();
                    if (ft.isPrimitive() || ft == String.class || ft == Class.class
                            || Enum.class.isAssignableFrom(ft)) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object child = f.get(value);
                    if (child == null || child == value || child instanceof Entity
                            || child instanceof Class<?> || child instanceof Thread
                            || child instanceof ClassLoader || child instanceof String) {
                        continue;
                    }
                    if (!isContainer(child) && shouldSkipObject(child)) {
                        continue;
                    }
                    queue.add(new Node(child, node.depth + 1));
                } catch (Throwable t) {
                    SilentWatch.count("AttachedStateProbe.nestedChild", t);
                }
            }
        }
        return writes;
    }

    private static Field[] fieldsOf(Class<?> cls) {
        return FIELD_CACHE.computeIfAbsent(cls, k -> {
            try {
                List<Field> all = new ArrayList<>();
                Class<?> q = k;
                int guard = 0;
                while (q != null && q != Object.class && guard++ < 16) {
                    try {
                        for (Field f : q.getDeclaredFields()) {
                            int m = f.getModifiers();
                            if (!Modifier.isStatic(m) && !f.isSynthetic()) {
                                all.add(f);
                            }
                        }
                    } catch (Throwable t) {
                        SilentWatch.count("AttachedStateProbe.fields", t);
                    }
                    q = q.getSuperclass();
                }
                return all.toArray(new Field[0]);
            } catch (Throwable t) {
                SilentWatch.count("AttachedStateProbe.fieldsCache", t);
                return new Field[0];
            }
        });
    }

    private static boolean isHealthFieldName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        String n = name.toLowerCase(Locale.ROOT);
        String[] parts = n.split("[^a-z0-9]+");
        boolean health = false;
        for (String p : parts) {
            for (String skip : HEALTH_SKIP) {
                if (p.equals(skip)) {
                    return false;
                }
            }
            for (String w : HEALTH_WORDS) {
                if (p.equals(w) || p.startsWith(w) || p.endsWith(w)) {
                    health = true;
                }
            }
        }
        if (health) {
            return true;
        }
        // 驼峰/下划线混合：maxHealth 已由 HEALTH_SKIP 的 max 排除；再按子串兜底。
        return (n.contains("health") || n.contains("hitpoint") || n.contains("vitality") || n.contains("blood"))
                && !n.contains("max") && !n.contains("regen") && !n.contains("absorption")
                && !n.contains("heal") && !n.contains("timer") && !n.contains("cooldown");
    }

    private static Object zeroFor(Class<?> t) {
        if (t == float.class || t == Float.class) return Float.valueOf(0.0F);
        if (t == double.class || t == Double.class) return Double.valueOf(0.0D);
        if (t == long.class || t == Long.class) return Long.valueOf(0L);
        if (t == short.class || t == Short.class) return Short.valueOf((short) 0);
        if (t == byte.class || t == Byte.class) return Byte.valueOf((byte) 0);
        if (t == int.class || t == Integer.class) return Integer.valueOf(0);
        return null;
    }
}
