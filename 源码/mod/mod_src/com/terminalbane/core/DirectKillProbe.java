package com.terminalbane.core;

import net.minecraft.server.level.ServerPlayer;

/**
 * 【修899 · 车C/B2】**直杀探测**（"谁把护体目标直接从世界摘了"）。
 *
 * <p>需求背景：对手模组用 {@code 外部收尾 / killPlayer} 这类**直杀 API**，
 * 不经过 {@code hurt/die}，所以我们既看不到伤害、也收不到死亡事件（19:49 那局靶子被静默移除，
 * 日志里一条"死亡"都没有）。我们已经在 agent 侧给这两个方法注入闸门（修696d/修697），
 * 但覆盖面只到这两个方法名。
 *
 * <p>本车先做**探测**（不改拦截语义，零风险）：每 tick 检查在线玩家的 `removalReason`，
 * 一旦从"无"变成有值，就抓一次调用栈并落台账 —— 这样"还有哪些 API 能绕过我们的伤害链"
 * 会自己暴露出来，下一车再按这份名单补闸门。
 */
public final class DirectKillProbe {

    private static final java.util.Set<String> SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.concurrent.atomic.AtomicLong DETECTED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private DirectKillProbe() {
    }

    /** 由 PlayerAnchor.tick 每 tick 调（成本 = 一次字段读）。 */
    public static void check(ServerPlayer sp) {
        try {
            if (sp == null || sp.level() == null || sp.level().isClientSide()) {
                return;
            }
            Object reason = PlayerAnchor.removalReasonOf(sp);
            if (reason == null) {
                return;
            }
            // 我们自己正在移除（/tbk fake clear 等）不算
            if (FakeHolderSpawner.removing()) {
                return;
            }
            // 【修1219】同一实例只报一次；重生后的新 ServerPlayer 是新实例，仍要报（uuid+身份）
            String key = sp.getUUID() + "@" + System.identityHashCode(sp);
            if (!SEEN.add(key)) {
                return;
            }
            DETECTED.incrementAndGet();
            last = sp.getName().getString() + " reason=" + reason;
            StringBuilder sb = new StringBuilder();
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 0; i < st.length && i < 10; i++) {
                sb.append(" ← ").append(st[i].getClassName()).append('.').append(st[i].getMethodName());
            }
            try {
                ActionLedger.cause("修899 直杀探测", "未知来源", sp.getName().getString()
                        + " 被置移除态 reason=" + reason + sb);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            GuardEvents.reportThrottled("directKillProbe:" + sp.getUUID(),
                    "[修899 直杀探测] " + sp.getName().getString() + " 被直接置移除态（reason=" + reason
                            + "）｜栈：" + sb);
        } catch (Throwable t) {
            SilentWatch.note("DirectKillProbe.check", t);
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "直杀探测=" + DETECTED.get() + "（末次 " + last + "）";
    }
}
