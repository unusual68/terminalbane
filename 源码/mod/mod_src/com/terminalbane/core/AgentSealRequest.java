package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;

import net.minecraft.world.entity.Entity;

/**
 * 【修927】**按需重定义封印**（即"主动 retransform 对手类"）。
 *
 * <p>原理：agent 早已在系统类加载器里（`-javaagent`），并提供了
 * {@code TBAgent.retrofitClassesByNames(List<String>)}（行为追封用的同一入口）。
 * 本类通过反射请求 agent 立刻对某个外部模组的类做一次 **retransform**：
 * 把其中 `void`/`boolean` 方法替换成默认返回 ⇒ 对方的判定逻辑当场变哑。
 *
 * <p>与 agent 的 `allReturnStructural`（加载期白名单）互补：那个管"以后加载的类"，
 * 本类管"**已经加载、正在坑我们的类**"。
 *
 * <p>失败处理：反射拿不到 agent（如未挂 agent）⇒ 返回 false 并留日志；不抛给调用方。
 */
public final class AgentSealRequest {

    private static volatile Object agentClass;
    private static volatile java.lang.reflect.Method retrofit;
    private static volatile boolean tried;
    private static final java.util.concurrent.atomic.AtomicLong DONE =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";
    /** 【修1097】连续"请求送达但返回 0"的次数。 */
    private static final java.util.concurrent.atomic.AtomicInteger CONSEC_ZERO =
            new java.util.concurrent.atomic.AtomicInteger();
    /** 【修1097】判死后的冷却截止（毫秒）。 */
    private static volatile long COOLDOWN_UNTIL;
    private static volatile long LAST_DEAD_LOG;
    private static final int ZERO_LIMIT = 6;
    /**
     * 【修1120】判死计数的**去重锚**：上一次"返回 ≤0"的类名。
     *
     * <p>12-12 局的教训：`外部实体/0x…` 是 **JVMTI 隐藏类**，`retransformClasses` 对它
     * 必定抛异常（JVMTI 规范明令禁止改写隐藏类）⇒ agent 返回 0。旧版把"同一个类失败 6 次"
     * 当成"agent 通道死了 6 次"，于是整场按需改写被锁。
     * 现在：**同一类重复失败只算一次**；只有 6 个**不同**类都失败，才算通道真死。
     */
    private static volatile String LAST_FAIL_CLASS = "";
    /** 【修1120】单类连续失败多少次后隔离（不再请求它，避免每次都是全局 STW）。 */
    private static final int CLASS_FAIL_LIMIT = 3;
    /** 【修1120】单类隔离时长：5 分钟后允许重试（治"失败其实只是当时类正在加载"）。 */
    private static final long CLASS_COOLDOWN_MS = 300_000L;
    /** 【修1120】类名 → 隔离截止（毫秒）。上限由 {@link #CLASS_FAIL_LIMIT} 的语义天然约束。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> CLASS_COOLDOWN =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    /** 【修1120】类名 → 连续失败次数。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> CLASS_FAILS =
            new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    /**
     * 【修1119】按需改写判死的**统一冷却**：60 秒。
     *
     * <p><b>为什么要统一</b>：修1102 只把"agent 自己判死（{@code RtHealth.dead}）"那条冷却
     * 从 30 分钟缩到 60 秒，但本类还有**另一条**判死路径——{@code seal()} 里本地统计
     * "retransform 返回 ≤0 连续 {@link #ZERO_LIMIT} 次"，它仍用 5 分钟（旧 {@code DEAD_COOLDOWN_MS}）。
     * 而 12-12 局的根因恰恰是后者（"请求送达但返回 0，根本没执行"），
     * ⇒ 修1102 没打到主因，整场按需改写照样哑火。现在两条路径共用同一个常量。
     */
    private static final long ON_DEMAND_COOLDOWN_MS = 60_000L;
    /** @deprecated 旧名保留，语义已并入 {@link #ON_DEMAND_COOLDOWN_MS}（原值 5 分钟）。 */
    private static final long DEAD_COOLDOWN_MS = ON_DEMAND_COOLDOWN_MS;
    /**
     * 【修1102】agent 已判死时的冷却：默认 60 秒（原 30 分钟），可经 config 调。
     *
     * <p>【修1102 定因】12-12 局实证：agent 的 {@code RtHealth} 把"retransform 返回=0/回调0"
     * （请求根本没执行）误计为"空转"，连续 4 次就判死；mod 随后锁 30 分钟 ⇒
     * 整场战斗所有按需改写哑火，**超级史蒂夫杀不死**。省 STW 让位于"必须打死目标"：
     * 冷却缩到 60 秒，且 addShort 有危难目标时由 {@link #agentRtDead} 提前解锁。
     */
    private static final long RT_DEAD_COOLDOWN_MS = ON_DEMAND_COOLDOWN_MS;
    /** 【修1099】agent 通道健康态缓存：null=未探测。 */
    private static volatile Boolean RT_DEAD;
    private static volatile long RT_CHECK_AT;
    private static final long RT_CHECK_MS = 30_000L;
    private static volatile long LAST_RT_DEAD_LOG;

    private AgentSealRequest() {
    }

    /**
     * 【修1099】问 agent 的运行期通道是否已判死（{@code RtHealth.dead()}）。
     *
     * <p>为什么由 mod 主动问、而不是等 agent 推：agent 判死后自己只会每 1 分钟做一次恢复探测，
     * 但 mod 的 {@code seal()/redefine()} 是按需触发的——不拦它，每分钟还会白叫 6 次
     * 全局 STW。这里 30 秒缓存一次反射结果，成本可忽略。
     *
     * <p>读不到 {@code RtHealth}（旧 agent）⇒ 当作健康，保持原有行为，不会把旧版锁死。
     */
    private static boolean agentRtDead(long nowMs) {
        if (RT_DEAD != null && nowMs - RT_CHECK_AT < RT_CHECK_MS) {
            return RT_DEAD.booleanValue();
        }
        RT_CHECK_AT = nowMs;
        boolean dead = false;
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.RtHealth", false,
                    ClassLoader.getSystemClassLoader());
            java.lang.reflect.Method m = c.getDeclaredMethod("dead");
            m.setAccessible(true);
            Object v = m.invoke(null);
            dead = v instanceof Boolean b && b.booleanValue();
        } catch (NoSuchMethodException | ClassNotFoundException missing) {
            // 【修1119】版本不匹配是**配置错误**，不是"健康"：旧 agent 没有 RtHealth.dead()。
            //   旧写法把这条和所有异常一起吞成 dead=false，等于把"版本没配套"伪装成"通道正常"。
            GuardEvents.reportThrottled("agentSealVerMismatch",
                    "[修1119 版本不匹配] agent 侧找不到 RtHealth.dead() ⇒ 装的可能是旧 agent jar"
                            + "（本 mod 要求 agent 含修1097+）；现按健康处理，但按需改写可能整场不生效");
            dead = false;
        } catch (Throwable ignored) {
            // 未挂 agent / 反射被拦：维持原逻辑（不能因为读不到就锁死）
            dead = false;
        }
        boolean was = RT_DEAD != null && RT_DEAD.booleanValue();
        RT_DEAD = Boolean.valueOf(dead);
        if (dead && !was) {
            COOLDOWN_UNTIL = Math.max(COOLDOWN_UNTIL, nowMs + RT_DEAD_COOLDOWN_MS);
            LAST_RT_DEAD_LOG = nowMs;
            TerminalBaneMod.LOGGER.warn("[修1102 按需改写短冷却] agent 已判死运行期改写（RtHealth.dead）"
                    + " ⇒ 仅 60 秒内不再请求 retransform/redefine（原 30 分钟会锁死整场战斗，已缩短）");
            GuardEvents.reportThrottled("agentSealRtDead",
                    "[修1102 按需改写短冷却] agent 已判死运行期改写 ⇒ 60 秒后重试（不再锁 30 分钟）");
        } else if (!dead && was) {
            // agent 自己探测到恢复 ⇒ 立刻解除冷却，不要让它白等 30 分钟
            COOLDOWN_UNTIL = 0L;
            TerminalBaneMod.LOGGER.info("[修1099 按需改写恢复] agent 报告运行期通道恢复 ⇒ 解除长冷却");
            GuardEvents.reportThrottled("agentSealRtAlive",
                    "[修1099 按需改写恢复] agent 运行期通道恢复 ⇒ 已解除长冷却");
        }
        return dead;
    }

    /**
     * 【修1100】供其它守护查询：agent 运行期改写通道是否已判死。
     * <p>用同一份 30 秒缓存，不额外反射；读不到 agent（旧版/未挂）⇒ false（保持旧行为）。
     */
    public static boolean rtDeadNow() {
        try {
            return agentRtDead(TrustedClock.monoMillis());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean resolve() {
        if (tried) {
            return retrofit != null;
        }
        tried = true;
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                    ClassLoader.getSystemClassLoader());
            agentClass = c;
            retrofit = c.getMethod("retrofitClassesByNames", java.util.List.class);
        } catch (Throwable t) {
            SilentWatch.note("AgentSealRequest.resolve", t);
            retrofit = null;
        }
        return retrofit != null;
    }

    /**
     * 【修1120】隐藏类闸：JVMTI 明令禁止对**隐藏类**（{@code Lookup.defineHiddenClass} 定义，
     * 名字形如 {@code pkg.Cls/0x0000000800d9c000}）做 retransform/redefine，
     * 请求必定抛异常 ⇒ agent 返回 0。
     *
     * <p>旧行为：把这个 0 记进"连续未生效"，6 次就判死整条通道（12-12 局实证）。
     * 现在：识别出来直接跳过，**不计入判死**，只留一条可定位的日志。
     *
     * @return true = 已判定为隐藏类（调用方应立即 return false）
     */
    private static boolean skipIfHidden(Class<?> cls) {
        String raw = cls == null ? null : cls.getName();
        if (!ClassMatch.isHidden(raw)) {
            return false;
        }
        String canon = ClassMatch.canonical(raw);
        GuardEvents.reportThrottled("sealHidden:" + canon,
                "[修1120 隐藏类] " + canon + " 是 JVMTI 隐藏类（" + raw + "）⇒ **运行期无法改写**"
                        + "（JVMTI 禁止 retransform 隐藏类）；已跳过，且不计入通道判死。"
                        + "对策：加载期封印 / 封父类 / 直接写字段接管");
        return true;
    }

    /** 【修1120】该类是否处于"连续失败"隔离期。 */
    private static boolean classCooling(String cls, long nowMs) {
        try {
            Long until = CLASS_COOLDOWN.get(cls);
            if (until == null) {
                return false;
            }
            if (nowMs < until.longValue()) {
                return true;
            }
            CLASS_COOLDOWN.remove(cls);
            CLASS_FAILS.remove(cls);
        } catch (Throwable ignored) {
            /* 允许：隔离表异常时按"不隔离"处理 */
        }
        return false;
    }

    /**
     * 【修1120】记一次"该类改不动"。
     *
     * @return 判死计数应当累加到的值（**同一类重复失败不重复计数**）
     */
    private static int noteClassFailure(String cls, long nowMs) {
        int c;
        if (cls.equals(LAST_FAIL_CLASS)) {
            c = CONSEC_ZERO.get();
        } else {
            LAST_FAIL_CLASS = cls;
            c = CONSEC_ZERO.incrementAndGet();
        }
        try {
            Integer f = CLASS_FAILS.merge(cls, Integer.valueOf(1),
                    (a, b) -> Integer.valueOf(a.intValue() + b.intValue()));
            int n = f == null ? 1 : f.intValue();
            if (n >= CLASS_FAIL_LIMIT) {
                CLASS_COOLDOWN.put(cls, Long.valueOf(nowMs + CLASS_COOLDOWN_MS));
                CLASS_FAILS.remove(cls);
                GuardEvents.reportThrottled("sealClassCool:" + cls,
                        "[修1120 按类隔离] " + cls + " 连续 " + n + " 次改写未生效 ⇒ 该类 "
                                + (CLASS_COOLDOWN_MS / 1000L) + " 秒内不再请求（不再拖累整条通道）");
            }
        } catch (Throwable ignored) {
            /* 允许：隔离表只是优化，失败不影响主流程 */
        }
        return c;
    }

    /** 【修1120】该类改写成功 ⇒ 清掉失败计数与去重锚。 */
    private static void noteClassOk(String cls) {
        CLASS_FAILS.remove(cls);
        CLASS_COOLDOWN.remove(cls);
        LAST_FAIL_CLASS = "";
    }

    /** 请求 agent 立刻 seal 这个类（返回是否**真正生效**，不再"送达即成功"）。 */
    public static boolean seal(Entity target) {
        try {
            if (target == null || !BaneConfig.onDemandSeal) {
                return false;
            }
            // 【修1120】隐藏类先挡：这是 12-12 局整场哑火的真正起点，必须在任何计数之前拦下
            if (skipIfHidden(target.getClass())) {
                return false;
            }
            String slash = target.getClass().getName().replace('.', '/');
            if (slash.startsWith("net/minecraft/") || slash.startsWith("com/terminalbane/")) {
                return false;
            }
            long nowMs = TrustedClock.monoMillis();
            // 【修1099】先看 agent 自己的结论：它说通道死了，就不要再敲门（每次都是全局 STW）
            if (agentRtDead(nowMs)) {
                if (nowMs - LAST_RT_DEAD_LOG > 300_000L) {
                    LAST_RT_DEAD_LOG = nowMs;
                    // 【修1119】冷却已是秒级，旧版按分钟取整会恒显示 0 分钟
                    GuardEvents.reportThrottled("agentSealCool",
                            "[修1099 按需改写冷却] agent 已判死运行期改写 ⇒ 不再请求，剩余 "
                                    + Math.max(0L, (COOLDOWN_UNTIL - nowMs) / 1000L) + "s");
                }
                return false;
            }
            if (nowMs < COOLDOWN_UNTIL) {
                if (nowMs - LAST_DEAD_LOG > 60_000L) {
                    LAST_DEAD_LOG = nowMs;
                    GuardEvents.reportThrottled("agentSealCool",
                            "[修1097 按需改写冷却] 运行期 retransform 连续未生效 ⇒ 暂停请求，"
                                    + "还需 " + ((COOLDOWN_UNTIL - nowMs) / 1000L) + "s（类加载期封印仍有效）");
                }
                return false;
            }
            if (!resolve()) {
                return false;
            }
            String cls = slash.replace('/', '.');
            // 【修1120】按类隔离：这一类已经连错 3 次 ⇒ 5 分钟内不再敲门（每次都带全局 STW）
            if (classCooling(cls, nowMs)) {
                return false;
            }
            Object r = retrofit.invoke(null, java.util.List.of(slash));
            int n = r instanceof Integer i ? i.intValue() : -1;
            if (n <= 0) {
                // 【修1097】★不再假绿★：12-03 局 `[修928] 返回=0` 被当成"已请求"计入成功，
                //   实际整局没有一个字节被改。返回 0 = 这次改写没生效，必须如实返回 false。
                // 【修1120】但"没生效"≠"通道死了"：同一个类重复失败只算一次，
                //   否则一个改不动的隐藏类就能把整条通道判死（12-12 局就是这么哑火的）。
                int c = noteClassFailure(cls, nowMs);
                last = cls + "(retransform=" + n + "，未生效)";
                if (c >= ZERO_LIMIT) {
                    CONSEC_ZERO.set(0);
                    LAST_FAIL_CLASS = "";
                    // 【修1119】这条是 12-12 局的主因路径（返回 0 = 请求没执行），
                    //   冷却必须和 agent 判死那条一致，否则修1102 等于没修。
                    COOLDOWN_UNTIL = nowMs + ON_DEMAND_COOLDOWN_MS;
                    LAST_DEAD_LOG = nowMs;
                    TerminalBaneMod.LOGGER.warn("[修1097 按需改写判死] {} 个**不同**类 retransform 返回 <=0 "
                            + "⇒ 判定 agent 运行期改写不可用；暂停按需封印 {} 秒（类加载期封印仍有效）。"
                            + "末次类={}", Integer.valueOf(ZERO_LIMIT),
                            Long.valueOf(ON_DEMAND_COOLDOWN_MS / 1000L), cls);
                    GuardEvents.reportThrottled("agentSealDead",
                            "[修1097 按需改写判死] agent 运行期 retransform 连续未生效 ⇒ 已暂停按需封印 "
                                    + (ON_DEMAND_COOLDOWN_MS / 1000L) + " 秒");
                }
                GuardEvents.reportThrottled("agentSeal:" + slash,
                        "[修927 按需重定义] 请求已送达但**未生效**｜类=" + cls
                                + "｜返回=" + n + "｜不同类失败=" + c);
                return false;
            }
            CONSEC_ZERO.set(0);
            COOLDOWN_UNTIL = 0L;
            noteClassOk(cls);
            DONE.incrementAndGet();
            last = slash.replace('/', '.') + "(retransform=" + n + ")";
            GuardEvents.reportThrottled("agentSeal:" + slash,
                    "[修927 按需重定义] 已请求 agent retransform｜类=" + slash.replace('/', '.')
                            + "｜返回=" + n);
            try {
                ActionLedger.cause("修927 按需重定义", "retransform", slash.replace('/', '.'));
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("AgentSealRequest.seal", t);
            return false;
        }
    }

    /** 【修928】请求 agent **物理重定义**（redefineClasses，比 retransform 更硬）。 */
    public static boolean redefine(Entity target) {
        try {
            if (target == null || !BaneConfig.onDemandRedefine) {
                return false;
            }
            // 【修1120】隐藏类不可 redefine（与 retransform 同理），且不能计入判死
            if (skipIfHidden(target.getClass())) {
                return false;
            }
            String slash = target.getClass().getName().replace('.', '/');
            if (slash.startsWith("net/minecraft/") || slash.startsWith("com/terminalbane/")) {
                return false;
            }
            long nowMs = TrustedClock.monoMillis();
            if (agentRtDead(nowMs)) {
                return false; // 【修1099】agent 已判死运行期改写，别再触发 STW
            }
            if (nowMs < COOLDOWN_UNTIL) {
                return false; // 【修1097】判死冷却期内不再请求（与 seal 共用同一个闸）
            }
            java.lang.reflect.Method m = resolveRedefine();
            if (m == null) {
                return false;
            }
            String cls = slash.replace('/', '.');
            if (classCooling(cls, nowMs)) {
                return false; // 【修1120】同一类连错 3 次 ⇒ 5 分钟内不再敲门
            }
            Object r = m.invoke(null, java.util.List.of(slash));
            int n = r instanceof Integer i ? i.intValue() : -1;
            if (n <= 0) {
                int c = noteClassFailure(cls, nowMs); // 【修1120】同一类重复失败只算一次
                last = cls + "(redefine=" + n + "，未生效)";
                if (c >= ZERO_LIMIT) {
                    CONSEC_ZERO.set(0);
                    LAST_FAIL_CLASS = "";
                    // 【修1119】与 seal() 同一冷却（原来这里也是 5 分钟，改一处漏一处）
                    COOLDOWN_UNTIL = nowMs + ON_DEMAND_COOLDOWN_MS;
                    LAST_DEAD_LOG = nowMs;
                    TerminalBaneMod.LOGGER.warn("[修1097 按需改写判死] {} 个**不同**类 redefine 返回 <=0 "
                            + "⇒ 暂停按需封印 {} 秒", Integer.valueOf(ZERO_LIMIT),
                            Long.valueOf(ON_DEMAND_COOLDOWN_MS / 1000L));
                }
                GuardEvents.reportThrottled("agentRedefine:" + slash,
                        "[修928 按需物理重定义] 请求已送达但**未生效**｜类=" + cls
                                + "｜返回=" + n + "｜不同类失败=" + c);
                return false;
            }
            CONSEC_ZERO.set(0);
            COOLDOWN_UNTIL = 0L;
            noteClassOk(cls);
            DONE.incrementAndGet();
            last = slash.replace('/', '.') + "(redefine=" + n + ")";
            GuardEvents.reportThrottled("agentRedefine:" + slash,
                    "[修928 按需物理重定义] 已请求 agent redefine｜类=" + slash.replace('/', '.')
                            + "｜返回=" + n);
            return n > 0;
        } catch (Throwable t) {
            SilentWatch.note("AgentSealRequest.redefine", t);
            return false;
        }
    }

    private static volatile java.lang.reflect.Method redefine;
    private static volatile boolean redefineTried;

    private static java.lang.reflect.Method resolveRedefine() {
        if (redefineTried) {
            return redefine;
        }
        redefineTried = true;
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                    ClassLoader.getSystemClassLoader());
            redefine = c.getMethod("redefineSealClasses", java.util.List.class);
        } catch (Throwable t) {
            SilentWatch.note("AgentSealRequest.resolveRedefine", t);
            redefine = null;
        }
        return redefine;
    }

    /** 【修937】请求 agent 清除第三方缓存住的 Unsafe 引用。 */
    public static boolean clearUnsafeCaches() {
        try {
            java.lang.reflect.Method m;
            synchronized (AgentSealRequest.class) {
                if (UNSAFE_CLEAR == null && !unsafeTried) {
                    unsafeTried = true;
                    try {
                        Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                                ClassLoader.getSystemClassLoader());
                        UNSAFE_CLEAR = c.getMethod("clearUnsafeCaches");
                    } catch (Throwable t) {
                        UNSAFE_CLEAR = null;
                    }
                }
                m = UNSAFE_CLEAR;
            }
            if (m == null) {
                return false;
            }
            Object r = m.invoke(null);
            int n = r instanceof Integer i ? i.intValue() : -1;
            GuardEvents.reportThrottled("unsafeClear",
                    "[修937 Unsafe 缓存清除] 已请求 agent 清理｜清除字段数=" + n);
            return n > 0;
        } catch (Throwable t) {
            SilentWatch.note("AgentSealRequest.clearUnsafeCaches", t);
            return false;
        }
    }

    private static volatile java.lang.reflect.Method UNSAFE_CLEAR;
    private static volatile boolean unsafeTried;

    /**
     * 【修1277】精确封印 {@code 类#方法}（通用精确目标用）。
     * <p>与 与全类默认返回的区别：这里封的是**方法级**目标，不是"全类默认返回"——
     * 保活类里 {@code killEntity} 这类我们还要用的方法必须留着，整类封会把收尾也封掉。
     */
    public static boolean sealTargets(java.util.List<String> targets) {
        if (targets == null || targets.isEmpty()) {
            return false;
        }
        try {
            java.lang.reflect.Method m = sealTargetsMethod();
            if (m == null) {
                return false;
            }
            Object r = m.invoke(null, targets);
            return (r instanceof Integer i) && i.intValue() >= 0;
        } catch (Throwable t) {
            SilentWatch.note("AgentSealRequest.sealTargets", t);
            return false;
        }
    }

    private static java.lang.reflect.Method SEAL_TARGETS;

    private static java.lang.reflect.Method sealTargetsMethod() {
        if (SEAL_TARGETS != null) {
            return SEAL_TARGETS;
        }
        synchronized (AgentSealRequest.class) {
            if (SEAL_TARGETS == null) {
                try {
                    Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", false,
                            ClassLoader.getSystemClassLoader());
                    SEAL_TARGETS = c.getMethod("sealTargetsNow", java.util.List.class);
                } catch (Throwable t) {
                    SEAL_TARGETS = null;
                }
            }
            return SEAL_TARGETS;
        }
    }

    public static String line() {
        return "按需重定义=请求" + DONE.get() + "（末次 " + last + "）"
                + (RT_DEAD != null && RT_DEAD.booleanValue() ? "/agent通道=已判死" : "");
    }
}
