package com.terminalbane.core;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

/** One readable snapshot of the mod, Mixin, agent, and async-work capabilities. */
public final class RuntimeCapabilityMatrix {
    public enum State { AVAILABLE, DEGRADED, DISABLED, FAILED, UNKNOWN }
    private static volatile Snapshot cached;
    private static volatile long sampledAt;

    private RuntimeCapabilityMatrix() { }

    public static Snapshot snapshot() {
        long now = TrustedClock.monoMillis();
        Snapshot value = cached;
        if (value != null && now - sampledAt < 1_000L) return value;
        synchronized (RuntimeCapabilityMatrix.class) {
            if (cached == null || now - sampledAt >= 1_000L) {
                cached = sample(now);
                sampledAt = now;
            }
            return cached;
        }
    }

    public static String line() { return snapshot().toString(); }

    private static Snapshot sample(long now) {
        ModeSession.reconcile();
        Map<String, State> states = new LinkedHashMap<>();
        Map<String, String> details = new LinkedHashMap<>();
        states.put("mod", State.AVAILABLE);
        boolean paused = ModeGate.noIntervention();
        states.put("mode", paused ? State.DISABLED : State.AVAILABLE);
        states.put("attack", !paused && BaneConfig.combatMaster ? State.AVAILABLE : State.DISABLED);
        states.put("defense", !paused && BaneConfig.defenseEnabled
                ? (DefensePolicy.allowsRecoveryWrites() ? State.AVAILABLE : State.DEGRADED) : State.DISABLED);
        details.put("mode", ModeSession.line());
        try {
            details.put("mixin", MixinGate.summary());
            states.put("mixin", State.AVAILABLE);
        } catch (Throwable t) {
            states.put("mixin", State.UNKNOWN);
            details.put("mixin", "unavailable");
        }
        try {
            details.put("agent", agentSnapshot());
            String agent = details.get("agent");
            states.put("agent", agent.startsWith("agent=AVAILABLE") ? State.AVAILABLE :
                    agent.startsWith("agent=UNKNOWN") ? State.UNKNOWN :
                    agent.startsWith("agent=FAILED") ? State.FAILED : State.DEGRADED);
        } catch (Throwable t) {
            states.put("agent", State.UNKNOWN);
            details.put("agent", "agent=UNKNOWN");
        }
        SyncSnapshot sync = clientSyncSnapshot();
        details.put("clientSync", sync.detail);
        states.put("clientSync", sync.state);
        details.put("jobs", "active=" + ModeSession.activeCount() + ", epoch=" + ModeSession.epoch());
        return new Snapshot(now, states, details);
    }

    private static SyncSnapshot clientSyncSnapshot() {
        try {
            Class<?> clientQueue = Class.forName("com.terminalbane.client.PendingClientDrops", false,
                    RuntimeCapabilityMatrix.class.getClassLoader());
            int pending = ((Number) clientQueue.getMethod("size").invoke(null)).intValue();
            long ack = ((Number) clientQueue.getMethod("acknowledged").invoke(null)).longValue();
            long failed = ((Number) clientQueue.getMethod("failed").invoke(null)).longValue();
            long rejected = ((Number) clientQueue.getMethod("rejected").invoke(null)).longValue();
            State state = pending == 0 ? State.AVAILABLE : State.DEGRADED;
            return new SyncSnapshot(state, "pending=" + pending + " ack=" + ack + " fail=" + failed + " reject=" + rejected);
        } catch (ClassNotFoundException serverSide) {
            return new SyncSnapshot(State.DISABLED, "not-applicable");
        } catch (Throwable t) {
            return new SyncSnapshot(State.FAILED, "failed=" + t.getClass().getSimpleName());
        }
    }

    private static String agentSnapshot() {
        try {
            Class<?> agent = Class.forName("com.terminalbane.agent.TBAgent", false, ClassLoader.getSystemClassLoader());
            String audit = "";
            try {
                Object value;
                try {
                    // 【修1029】AUDIT 已收私有：优先走带调用者校验的只读视图 auditLine()
                    value = agent.getMethod("auditLine").invoke(null);
                } catch (NoSuchMethodException olderAgent) {
                    value = agent.getField("AUDIT").get(null);
                }
                audit = value == null ? "" : String.valueOf(value);
            } catch (Throwable ignored) { /* 读取审计字段失败时保留空审计摘要，能力状态仍由后续探针给出。 */ }
            String jvmti = "unknown";
            try {
                Class<?> probe = Class.forName("com.terminalbane.agent.JvmtiProbe", false, ClassLoader.getSystemClassLoader());
                jvmti = String.valueOf(probe.getMethod("line").invoke(null));
            } catch (Throwable ignored) { /* 读取审计字段失败时保留空审计摘要，能力状态仍由后续探针给出。 */ }
            Object inst = null;
            try {
                Method access = agent.getDeclaredMethod("instRef");
                access.setAccessible(true);
                inst = access.invoke(null);
            } catch (Throwable ignored) { /* 读取审计字段失败时保留空审计摘要，能力状态仍由后续探针给出。 */ }
            String a2 = "unknown";
            try {
                Class<?> transformer = Class.forName("com.terminalbane.agent.BaneTransformer", false, ClassLoader.getSystemClassLoader());
                a2 = String.valueOf(transformer.getMethod("defenseSelfCheck").invoke(null));
            } catch (Throwable ignored) { /* 读取审计字段失败时保留空审计摘要，能力状态仍由后续探针给出。 */ }
            if (inst == null) return "agent=DEGRADED(inst=null) audit=" + trim(audit) + " jvmti=" + trim(jvmti) + " A2=" + trim(a2);
            Class<?> instrumentation = Class.forName("java.lang.instrument.Instrumentation");
            boolean retransform = Boolean.TRUE.equals(instrumentation.getMethod("isRetransformClassesSupported").invoke(inst));
            boolean redefine = Boolean.TRUE.equals(instrumentation.getMethod("isRedefineClassesSupported").invoke(inst));
            return "agent=AVAILABLE(retransform=" + retransform + ",redefine=" + redefine
                    + ") audit=" + trim(audit) + " jvmti=" + trim(jvmti) + " A2=" + trim(a2);
        } catch (ClassNotFoundException absent) {
            return "agent=DISABLED";
        } catch (Throwable t) {
            return "agent=FAILED(" + t.getClass().getSimpleName() + ")";
        }
    }

    private static String trim(String value) {
        if (value == null) return "";
        String oneLine = value.replace('\n', ' ').replace('\r', ' ').trim();
        return oneLine.length() <= 180 ? oneLine : oneLine.substring(0, 177) + "...";
    }

    private static final class SyncSnapshot {
        final State state;
        final String detail;
        SyncSnapshot(State state, String detail) { this.state = state; this.detail = detail; }
    }

    public static final class Snapshot {
        private final long sampledAt;
        private final Map<String, State> states;
        private final Map<String, String> details;
        Snapshot(long sampledAt, Map<String, State> states, Map<String, String> details) {
            this.sampledAt = sampledAt;
            this.states = Map.copyOf(states);
            this.details = Map.copyOf(details);
        }
        public long sampledAt() { return sampledAt; }
        public State state(String capability) { return states.getOrDefault(capability, State.UNKNOWN); }
        public Map<String, State> states() { return states; }
        public Map<String, String> details() { return details; }
        public String diagnosticsLine() {
            return details.get("agent") + "｜sync: " + details.get("clientSync")
                    + "｜" + details.get("jobs");
        }
        @Override public String toString() {
            return "能力 攻击=" + state("attack") + " 防御=" + state("defense")
                    + "｜" + details.get("mode") + "｜Mixin: " + details.get("mixin")
                    + "｜agent: " + state("agent") + " sync: " + state("clientSync");
        }
    }
}
