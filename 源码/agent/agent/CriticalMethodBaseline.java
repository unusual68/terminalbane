package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修690 D4】**重点方法基线守护（先审计）**：对少数"对手最想改写"的宿主方法，
 * 记录首次见到的体签名；之后重转换时比对，变化只告警。
 *
 * <p>动机：参考实现 有 {@code MethodDefense.restore}；我们 {@link KeepAlive} 只还原 4 个 agent 类，
 * {@link SealVerify} 只核对"我们封过的对手类"；{@link ByteSelfProof} 只核对"jar 有同名类"的类。
 * **宿主方法被改**（例如 {@code LivingEntity.getHealth} 被加 RETURN 钩子）没有基线。
 *
 * <p>范围刻意很小（6 组方法），只做审计：
 * <ul>
 *   <li>{@code LivingEntity.getHealth/setHealth}</li>
 *   <li>{@code Entity.setRemoved/remove}</li>
 *   <li>{@code EventBus.post} 两个描述符</li>
 *   <li>{@code ServerPlayer.die}</li>
 * </ul>
 *
 * <p>只在 {@code classBeingRedefined != null} 时比对；首载只记基线。变化只告警，不还原
 * （{@code criticalMethodRestore} 默认 false，保留给下一轮验证后启用）。
 * 开关 {@link AgentConfig#criticalMethodBaseline}。
 */
public final class CriticalMethodBaseline {

    /** 基线捕获次数。 */
    public static final AtomicLong CAPTURED = new AtomicLong();
    /** 比对次数。 */
    public static final AtomicLong CHECKS = new AtomicLong();
    /** 漂移次数。 */
    public static final AtomicLong DRIFT = new AtomicLong();

    private static volatile boolean started;
    private static volatile boolean ENABLED = true;
    private static volatile boolean RESTORE = false;
    private static volatile String lastNote = "未测";
    private static final Map<String, Map<String, String>> BASELINE =
            new java.util.concurrent.ConcurrentHashMap<String, Map<String, String>>();
    private static final Map<String, String> TARGETS = new HashMap<String, String>();
    static {
        TARGETS.put("net/minecraft/world/entity/LivingEntity", "getHealth()F|setHealth(F)V");
        TARGETS.put("net/minecraft/world/entity/Entity",
                "setRemoved(Lnet/minecraft/world/entity/Entity$RemovalReason;)V|remove(Lnet/minecraft/world/entity/Entity$RemovalReason;)V");
        TARGETS.put("net/minecraftforge/eventbus/EventBus",
                "post(Lnet/minecraftforge/eventbus/api/Event;)Z|post(Lnet/minecraftforge/eventbus/api/Event;Lnet/minecraftforge/eventbus/api/IEventBusInvokeDispatcher;)Z");
        TARGETS.put("net/minecraft/server/level/ServerPlayer",
                "die(Lnet/minecraft/world/damagesource/DamageSource;)V");
    }

    private CriticalMethodBaseline() {
    }

    /** 启动（幂等）：注册**被动**捕获 transformer（不主动 retransform）。 */
    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (cfg != null) {
            ENABLED = cfg.criticalMethodBaseline;
            RESTORE = cfg.criticalMethodRestore;
        }
        if (started || inst == null || !ENABLED) {
            return;
        }
        started = true;
        // 【修690 自伤修正】不再主动 retransform 宿主类：LivingEntity/Entity/EventBus/ServerPlayer
        //   都有我方 mixin，主动重转换会重跑整条 transformer 链（Mixin 可能重新注入）——
        //   这正是"误伤自己"的高危点。改为**纯被动**：只在别人重转换时收到回调并比对；
        //   没有外部重转换就永远不触发，也不改任何字节。
        try {
            inst.addTransformer(TransformerProxy.wrap(new CriticalMethodBaseline()), true);
        } catch (Throwable ignored) {
            AgentLog.count("silent:CriticalMethodBaseline");
        }
    }

    /** transformer 入口：首载记基线；重转换比对。返回 null = 永不改字节。 */
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        try {
            if (!ENABLED || className == null || !TARGETS.containsKey(className) || classfileBuffer == null) {
                return null;
            }
            Map<String, String> all = InjectSweep.methodBodies(classfileBuffer);
            if (classBeingRedefined == null) {
                if (BASELINE.putIfAbsent(className, all) == null) {
                    CAPTURED.incrementAndGet();
                    AgentLog.info("[修690 方法基线] 捕获 " + className.replace('/', '.')
                            + " 的 " + targetBodies(all).size() + " 个重点方法");
                }
            } else {
                compare(className, all);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:CriticalMethodBaseline");
        }
        return null;
    }


    private static void compare(String className, Map<String, String> now) {
        Map<String, String> base = BASELINE.get(className);
        if (base == null) {
            return;
        }
        CHECKS.incrementAndGet();
        Map<String, String> b = targetBodies(base);
        Map<String, String> n = targetBodies(now);
        for (Map.Entry<String, String> en : b.entrySet()) {
            String cur = n.get(en.getKey());
            if (cur != null && !cur.equals(en.getValue())) {
                long k = DRIFT.incrementAndGet();
                lastNote = className.replace('/', '.') + "#" + en.getKey();
                AgentLog.warn("[修690 方法基线] 重点方法体变化（第 " + k + " 次）：" + lastNote
                        + "（只审计；RESTORE=" + RESTORE + "）");
                BASELINE.put(className, now); // 滚动基线，避免刷屏
                return;
            }
        }
    }

    private static Map<String, String> targetBodies(Map<String, String> all) {
        Map<String, String> out = new HashMap<String, String>();
        if (all == null) {
            return out;
        }
        for (Map.Entry<String, String> en : all.entrySet()) {
            String k = en.getKey();
            if (k.equals("getHealth()F") || k.equals("setHealth(F)V")
                    || k.equals("setRemoved(Lnet/minecraft/world/entity/Entity$RemovalReason;)V")
                    || k.equals("remove(Lnet/minecraft/world/entity/Entity$RemovalReason;)V")
                    || k.startsWith("post(Lnet/minecraftforge/eventbus/api/Event;")
                    || k.equals("die(Lnet/minecraft/world/damagesource/DamageSource;)V")) {
                out.put(k, en.getValue());
            }
        }
        return out;
    }

    /** 自证行片段。 */
    public static String summary() {
        return "方法基线=捕" + CAPTURED.get() + "/查" + CHECKS.get() + "/漂" + DRIFT.get()
                + (lastNote.equals("未测") ? "" : "（" + lastNote + "）");
    }

    /** 测试隔离用。 */
    public static void reset() {
        BASELINE.clear();
        CAPTURED.set(0L);
        CHECKS.set(0L);
        DRIFT.set(0L);
        lastNote = "未测";
    }
}
