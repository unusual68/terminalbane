package com.terminalbane.core;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1003】反射 / Unsafe 写准入闸（学对手模组 2.6 的 {@code SafeReflection/SafeMethodHandle + AccessRules}，
 * 但我方判据不靠栈）。
 *
 * <p>对手那套（2.6 反编译实证）是：{@code UnsafeTransformer} 把**所有第三方类**里对
 * {@code sun.misc.Unsafe} / 反射的调用点改写成走 {@code SafeReflection/SafeMethodHandle}，
 * 再由 {@code AccessRules + BlockStrategy} 决定"放 / 静默返回默认值"。我们收下这个形状，
 * 换成对自己更硬的三条：
 * <ol>
 *   <li><b>判据看目标，不看调用者</b>：写的是不是 {@code com.terminalbane.*} / {@code net.minecraft*} 的对象，
 *       由目标类名决定。对手的 {@code 栈回溯拦截器} 能把 {@code com.example.mod.*} 的帧替换成
 *       上一个干净帧，但它改不了"我正在往谁身上写"。</li>
 *   <li><b>两级力度</b>：写我方状态（{@code com.terminalbane.*}）= <b>默认就拦</b>（没有第三方有理由写我们）；
 *       写 MC/Forge 对象 = <b>默认只留证</b>（{@link #enforceMc} 打开才拦），避免一上来把整局打崩。</li>
 *   <li><b>留证压过归因</b>：拦下时记"目标类+字段/偏移+值类型"，栈只当参考（对手能洗栈）。</li>
 * </ol>
 *
 * <p>调用点由 agent 的 {@code callFixes} 规则改写到本类（{@code @third#...=com/terminalbane/core/AccessAcl|...}），
 * 只作用于**第三方类**（原版/Forge/JDK/我方都不改写），所以本类自己读写不受影响。
 *
 * <p>写通道一律"先判后做"：放行时原样调用原来的 {@code Field.set}/{@code Unsafe.putXxx}，
 * 拦截时**跳过这次写**并计数——不抛异常（对手的 try/catch 会把异常吞掉，拦不住下次）。
 */
public final class AccessAcl {

    /** 写我方状态被拦下的次数。 */
    public static final AtomicLong OURS_BLOCKED = new AtomicLong();
    /** 写 MC/Forge 对象被拦下的次数（仅 enforceMc=true 时增长）。 */
    public static final AtomicLong MC_BLOCKED = new AtomicLong();
    /** 只留证、没拦的次数（MC 对象 + enforceMc=false）。 */
    public static final AtomicLong MC_WATCHED = new AtomicLong();
    /** 放行的次数（对方写自己的对象）。 */
    public static final AtomicLong PASSED = new AtomicLong();
    /** 钩子内部异常次数。 */
    public static final AtomicLong ERRORS = new AtomicLong();
    /** 因"调用方换人"被挡、靠 trySetAccessible 补回来的次数。 */
    public static final AtomicLong ACCESS_REPAIRED = new AtomicLong();

    /** 是否对 MC/Forge 目标真拦（默认 false：先留证）。 */
    private static volatile boolean enforceMc = false;
    /** 最近一次拦截/留证的摘要（状态行用）。 */
    private static volatile String last = "-";

    private static final AtomicLong LOG_BUDGET = new AtomicLong(12);
    /** 【修1030·G3】首调自证闩：final 容器（对手 FieldModificationManager 只回滚 static 非 final 字段）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean FIRST_FIELD_SET =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicBoolean FIRST_SET_ACCESSIBLE =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 【修1030·G3】null receiver 命中次数（与"钩子自身异常 ERRORS"分开，见 line()）。 */
    private static final AtomicLong NULL_RECV = new AtomicLong();

    private AccessAcl() {
    }

    public static void setEnforceMc(boolean v) {
        enforceMc = v;
    }

    public static boolean enforceMc() {
        // 配置键（BaneConfig.accessAclEnforceMc）说了算；setEnforceMc 只给单测/临时切换用。
        boolean cfg = false;
        try {
            cfg = BaneConfig.accessAclEnforceMc;
        } catch (Throwable ignored) {
            /* 允许：配置类初始化失败的场景下退回本类开关 */
        }
        return enforceMc || cfg;
    }

    // ================= 判据 =================

    /** 【修1010 · D1】判据统一收到 {@link Admission}：本类只保留"写通道"和力度/留证。 */
    public static boolean isOurs(String className) {
        return Admission.isOurs(className);
    }

    /** {@code net.minecraft*} / {@code net.minecraftforge.*} = 游戏本体（默认只留证）。 */
    public static boolean isGame(String className) {
        return Admission.isGame(className);
    }

    /**
     * 写判定：0 = 放行，1 = 拦（我方状态），2 = 拦（MC，enforceMc 下），3 = 只留证（MC）。
     *
     * <p>纯字符串判据 ⇒ 可以离线单测（见 {@code tests/TestAccessAcl.java}）。
     */
    public static int decide(String targetClass) {
        return Admission.decide(Admission.Gate.FIELD_STORE, targetClass);
    }

    // ================= Field 通道 =================

    /** {@code Field.set(Object,Object)} 的调用点重定向（receiver 作为第一参数）。 */
    public static void fieldSet(Field field, Object target, Object value) {
        try {
            if (field == null) {
                return;
            }
            String owner = target != null ? target.getClass().getName()
                    : field.getDeclaringClass().getName();
            if (FIRST_FIELD_SET.compareAndSet(false, true)) {
                // 【修1030·G3】首调自证：实机 5 分钟内就能确认"写准入到底有没有被调用"，
                //   而不是等 5 分钟零判定告警（LaunchFingerprint 阈值本车同时降到 60s）。
                String targetKind = target == null ? "null(static/field)" : "obj";
                String judge = dName(decide(owner));
                try {
                    GuardEvents.reportThrottled("aclFirstFieldSet",
                            "[修1030 写准入] 首调 Field.set：target=" + targetKind
                                    + "｜owner=" + owner + "#" + field.getName() + "｜判=" + judge);
                    ActionLedger.record("aclFirstCall", "Field.set target=" + targetKind + " owner=" + owner);
                } catch (Throwable ignored) { /* 允许：自证失败不影响写通道 */ }
            }
            int d = decide(owner);
            if (d == 1 || d == 2) {
                long n = d == 1 ? OURS_BLOCKED.incrementAndGet() : MC_BLOCKED.incrementAndGet();
                note("Field.set 拦下 " + owner + "#" + field.getName() + " ← " + typeOf(value) + "（第" + n + "次）");
                return;
            }
            if (d == 3) {
                MC_WATCHED.incrementAndGet();
                note("Field.set 留证 " + owner + "#" + field.getName());
            }
            // 访问检查换人了：原来 checkAccess 看的是**调用方**（第三方类自己），现在看 AccessAcl。
            // 同一个包内的"合法包级访问"在这里会变 IllegalAccessException ⇒ 先按原样写，
            // 真被挡再 trySetAccessible 重试一次（对手本来就能自己 setAccessible，所以不多给能力）。
            try {
                field.set(target, value);
            } catch (IllegalAccessException iae) {
                if (!field.trySetAccessible()) {
                    throw iae;
                }
                field.set(target, value);
                ACCESS_REPAIRED.incrementAndGet();
            }
            PASSED.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.fieldSet", t);
        }
    }

    /**
     * {@code Field.setAccessible(boolean)}：不拦（拦了连读都做不成），只统计"对我们开私有"。
     *
     * <p>【修1030·G3】null receiver 不再进 {@code ERRORS}：11-29 实机 `latest.log:750`
     * 第三方 `CoreHelp.<clinit>` 传 null 调 setAccessible，被旧实现 catch 成"钩子内部异常"⇒
     * 既改变调用方语义（原调用会抛 NPE），又让"写准入异常 N"虚高、掩盖判据是否在跑。
     * 现在：显式 null 分支**重抛 NPE**（与原调用语义等价），单独计 {@link #NULL_RECV} 并在
     * {@link #line()} 可见；首调无论胜负都打一行自证（receiver/target 类别）。
     */
    public static void setAccessible(AccessibleObject obj, boolean flag) {
        if (obj == null) {
            NULL_RECV.incrementAndGet();
            if (FIRST_SET_ACCESSIBLE.compareAndSet(false, true)) {
                try {
                    GuardEvents.reportThrottled("aclFirstSetAccessible",
                            "[修1030 写准入] 首调 setAccessible：receiver=null（重抛 NPE，不计 ERRORS）");
                    ActionLedger.record("aclNullReceiver", "setAccessible receiver=null");
                } catch (Throwable ignored) { /* 允许：自证失败不影响重抛 */ }
            }
            throw new NullPointerException("AccessAcl.setAccessible: receiver is null");
        }
        if (FIRST_SET_ACCESSIBLE.compareAndSet(false, true)) {
            String target = obj instanceof Field f
                    ? ("field " + f.getDeclaringClass().getName() + "#" + f.getName())
                    : obj.getClass().getName();
            String kind = obj instanceof Field f2 ? dName(decide(f2.getDeclaringClass().getName())) : "n/a";
            try {
                GuardEvents.reportThrottled("aclFirstSetAccessible",
                        "[修1030 写准入] 首调 setAccessible：" + target + "｜flag=" + flag + "｜判=" + kind);
                ActionLedger.record("aclFirstCall", "setAccessible " + target);
            } catch (Throwable ignored) { /* 允许：自证失败不影响读通道 */ }
        }
        try {
            if (flag && obj instanceof Field f) {
                String owner = f.getDeclaringClass().getName();
                if (isOurs(owner)) {
                    note("setAccessible 我方字段 " + owner + "#" + f.getName());
                }
            }
            obj.setAccessible(flag);
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.setAccessible", t);
        }
    }

    /** 【修1030】判据数字 → 人话（首调自证行用）。 */
    private static String dName(int d) {
        if (d == 1) return "拦我方";
        if (d == 2) return "拦MC";
        if (d == 3) return "留证MC";
        return "放行第三方";
    }


    // ================= Field 基本类型写（【修1004】补口：对手用 setInt 写血量比 Unsafe 更常见） =================

    /** 统一判定 + 计数 + 留证；true = 允许落笔。 */
    private static boolean fieldGo(Field field, Object target, String op) {
        try {
            if (field == null) {
                return false;
            }
            String owner = target != null ? target.getClass().getName()
                    : field.getDeclaringClass().getName();
            int d = decide(owner);
            if (d == 1 || d == 2) {
                long n = d == 1 ? OURS_BLOCKED.incrementAndGet() : MC_BLOCKED.incrementAndGet();
                note(op + " 拦下 " + owner + "#" + field.getName() + "（第" + n + "次）");
                return false;
            }
            if (d == 3) {
                MC_WATCHED.incrementAndGet();
                note(op + " 留证 " + owner + "#" + field.getName());
            }
            return true;
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.fieldGo", t);
            return false;
        }
    }

    public static void fieldSetInt(Field field, Object target, int value) {
        try {
            if (!fieldGo(field, target, "Field.setInt")) {
                return;
            }
            try {
                field.setInt(target, value);
            } catch (IllegalAccessException iae) {
                if (!field.trySetAccessible()) {
                    throw iae;
                }
                field.setInt(target, value);
                ACCESS_REPAIRED.incrementAndGet();
            }
            PASSED.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.fieldSetInt", t);
        }
    }

    public static void fieldSetLong(Field field, Object target, long value) {
        try {
            if (!fieldGo(field, target, "Field.setLong")) {
                return;
            }
            try {
                field.setLong(target, value);
            } catch (IllegalAccessException iae) {
                if (!field.trySetAccessible()) {
                    throw iae;
                }
                field.setLong(target, value);
                ACCESS_REPAIRED.incrementAndGet();
            }
            PASSED.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.fieldSetLong", t);
        }
    }

    public static void fieldSetFloat(Field field, Object target, float value) {
        try {
            if (!fieldGo(field, target, "Field.setFloat")) {
                return;
            }
            try {
                field.setFloat(target, value);
            } catch (IllegalAccessException iae) {
                if (!field.trySetAccessible()) {
                    throw iae;
                }
                field.setFloat(target, value);
                ACCESS_REPAIRED.incrementAndGet();
            }
            PASSED.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.fieldSetFloat", t);
        }
    }

    public static void fieldSetDouble(Field field, Object target, double value) {
        try {
            if (!fieldGo(field, target, "Field.setDouble")) {
                return;
            }
            try {
                field.setDouble(target, value);
            } catch (IllegalAccessException iae) {
                if (!field.trySetAccessible()) {
                    throw iae;
                }
                field.setDouble(target, value);
                ACCESS_REPAIRED.incrementAndGet();
            }
            PASSED.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.fieldSetDouble", t);
        }
    }

    public static void fieldSetBoolean(Field field, Object target, boolean value) {
        try {
            if (!fieldGo(field, target, "Field.setBoolean")) {
                return;
            }
            try {
                field.setBoolean(target, value);
            } catch (IllegalAccessException iae) {
                if (!field.trySetAccessible()) {
                    throw iae;
                }
                field.setBoolean(target, value);
                ACCESS_REPAIRED.incrementAndGet();
            }
            PASSED.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.fieldSetBoolean", t);
        }
    }

    // ================= Unsafe 通道（sun.misc，jdk.unsupported 已导出） =================

    public static void putObject(Object unsafe, Object base, long offset, Object value) {
        if (guardUnsafe(base, offset, "putObject", typeOf(value))) {
            return;
        }
        invoke(unsafe, "putObject", new Class<?>[]{Object.class, long.class, Object.class}, base, offset, value);
    }

    public static void putObjectVolatile(Object unsafe, Object base, long offset, Object value) {
        if (guardUnsafe(base, offset, "putObjectVolatile", typeOf(value))) {
            return;
        }
        invoke(unsafe, "putObjectVolatile", new Class<?>[]{Object.class, long.class, Object.class}, base, offset, value);
    }

    public static void putInt(Object unsafe, Object base, long offset, int value) {
        if (guardUnsafe(base, offset, "putInt", "int=" + value)) {
            return;
        }
        invoke(unsafe, "putInt", new Class<?>[]{Object.class, long.class, int.class}, base, offset, value);
    }

    public static void putIntVolatile(Object unsafe, Object base, long offset, int value) {
        if (guardUnsafe(base, offset, "putIntVolatile", "int=" + value)) {
            return;
        }
        invoke(unsafe, "putIntVolatile", new Class<?>[]{Object.class, long.class, int.class}, base, offset, value);
    }

    public static void putLong(Object unsafe, Object base, long offset, long value) {
        if (guardUnsafe(base, offset, "putLong", "long=" + value)) {
            return;
        }
        invoke(unsafe, "putLong", new Class<?>[]{Object.class, long.class, long.class}, base, offset, value);
    }

    public static void putLongVolatile(Object unsafe, Object base, long offset, long value) {
        if (guardUnsafe(base, offset, "putLongVolatile", "long=" + value)) {
            return;
        }
        invoke(unsafe, "putLongVolatile", new Class<?>[]{Object.class, long.class, long.class}, base, offset, value);
    }

    public static void putFloat(Object unsafe, Object base, long offset, float value) {
        if (guardUnsafe(base, offset, "putFloat", "float=" + value)) {
            return;
        }
        invoke(unsafe, "putFloat", new Class<?>[]{Object.class, long.class, float.class}, base, offset, value);
    }

    public static void putDouble(Object unsafe, Object base, long offset, double value) {
        if (guardUnsafe(base, offset, "putDouble", "double=" + value)) {
            return;
        }
        invoke(unsafe, "putDouble", new Class<?>[]{Object.class, long.class, double.class}, base, offset, value);
    }

    public static void putBoolean(Object unsafe, Object base, long offset, boolean value) {
        if (guardUnsafe(base, offset, "putBoolean", "boolean=" + value)) {
            return;
        }
        invoke(unsafe, "putBoolean", new Class<?>[]{Object.class, long.class, boolean.class}, base, offset, value);
    }

    /** true = 已拦下（跳过这次写）。 */
    private static boolean guardUnsafe(Object base, long offset, String op, String valueDesc) {
        try {
            if (base == null) {
                return false;   // 静态字段（base=类对象或 null）：不在这里判，交给 Field 通道
            }
            String owner = base.getClass().getName();
            int d = decide(owner);
            if (d == 1 || d == 2) {
                long n = d == 1 ? OURS_BLOCKED.incrementAndGet() : MC_BLOCKED.incrementAndGet();
                note("Unsafe." + op + " 拦下 " + owner + "@" + offset + " ← " + valueDesc + "（第" + n + "次）");
                return true;
            }
            if (d == 3) {
                MC_WATCHED.incrementAndGet();
                note("Unsafe." + op + " 留证 " + owner + "@" + offset + " ← " + valueDesc);
            }
            return false;
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.guardUnsafe", t);
            return false;
        }
    }

    private static void invoke(Object unsafe, String name, Class<?>[] sig, Object... args) {
        try {
            // 【修1011 性能】热路径不再拼 "name+Arrays.toString(sig)" 当 key（每次一个字符串 + 一个 lambda）；
            //   Unsafe 的方法名唯一 ⇒ 直接拿 name 当 key，命中就是一次 CHM.get。
            Method m = CACHE.get(name);
            if (m == null) {
                try {
                    m = unsafe.getClass().getMethod(name, sig);
                    m.setAccessible(true);
                    CACHE.put(name, m);
                } catch (Throwable t) {
                    ERRORS.incrementAndGet();
                    SilentWatch.note("AccessAcl.invoke:lookup:" + name, t);
                    return;
                }
            }
            m.invoke(unsafe, args);
            PASSED.incrementAndGet();
        } catch (Throwable t) {
            ERRORS.incrementAndGet();
            SilentWatch.note("AccessAcl.invoke:" + name, t);
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Method> CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static String typeOf(Object v) {
        if (v == null) {
            return "null";
        }
        try {
            return v.getClass().getName();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /** 留证（前 12 条进游戏日志，其余只进 ActionLedger 计数）。 */
    private static void note(String what) {
        last = what;
        try {
            if (LOG_BUDGET.getAndDecrement() > 0) {
                GuardEvents.reportThrottled("acl:" + what, "§5[元设定权柄] §c【修1003 写准入】" + what);
            }
            ActionLedger.record("accessAcl", what);
        } catch (Throwable t) {
            SilentWatch.note("AccessAcl.note", t);
        }
    }

    /** 自证行片段（进 /tb state 与摘要）。 */
    public static String line() {
        return "写准入=拦我方" + OURS_BLOCKED.get() + "/拦MC" + MC_BLOCKED.get()
                + "/只留证" + MC_WATCHED.get() + "/放行" + PASSED.get()
                + "/补访问" + ACCESS_REPAIRED.get() + "/异常" + ERRORS.get()
                + "/空receiver" + NULL_RECV.get()
                + "/enforceMc=" + (enforceMc() ? "开" : "关")
                + "/最近=" + last;
    }

    /** 测试隔离用。 */
    public static void reset() {
        OURS_BLOCKED.set(0L);
        MC_BLOCKED.set(0L);
        MC_WATCHED.set(0L);
        PASSED.set(0L);
        ERRORS.set(0L);
        LOG_BUDGET.set(12L);
        last = "-";
    }
}
