package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修354-W21 · 客户端/服务端状态一致性对账】（红队第七轮 W21）
 *
 * <p>推演结论：我方包层已有 {@code PacketGuardMixin} / {@code CustomPayloadAuditMixin} / {@code PosTraceMixin} /
 * {@code KickGuardMixin} ＋ 双端对账（修263），但那些对账是**背包维度**的；
 * **「玩家状态」没人对账** —— 血量 / 饥饿 / 是否旁观，一旦客户端显示与服务端事实不一致，
 * 玩家会看到"血条假的、剑打不动"，而现场**一行日志都没有**。
 *
 * <p>刀法（客观判据）：单机时每 2 秒比对**客户端玩家**与**服务端玩家**的
 * 血量（容差 0.5）／饥饿等级／是否旁观；不一致 ⇒ 告警（含两侧数值，便于定位是谁在改）。
 *
 * <p>实现纪律：**全反射**取 Minecraft / 玩家（core 类会被服务端侧加载，直接引用客户端类有风险）；
 * 拿不到上下文（专用服务器 / 未进世界）⇒ 静默返回。
 */
public final class StateProbe {

    private static final AtomicLong MISMATCH = new AtomicLong();
    private static final double TOL = 0.5D;
    private static volatile long lastMs = 0L;
    private static volatile String lastNote = "";

    private StateProbe() {
    }

    /** 客户端每 tick 调用（内部 2 秒节流）。 */
    /** 【车45DX · 修591】StateProbeClient#tick 句柄缓存（成功即缓存；失败重试）。 */
    private static volatile java.lang.reflect.Method SPC_TICK;

    public static void tickClient() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 2000L) {
                return;
            }
            lastMs = now;
            // 【修374】★这里原来用「反射 + 字符串方法名」取 Minecraft.getInstance()/player/getSingleplayerServer…★
            //   但运行时是 **SRG 命名**（m_91087_ 这类），字符串不会被重映射 ⇒ 每次必抛 NoSuchMethodException
            //   ⇒ W21 状态对账**一次都没工作过**（实机铁证：静默异常=9、守卫异常热点=StateProbe.tick×9）。
            //   修法：读状态这件事搬到 `client/StateProbeClient`（那里用编译期直接调用，会被 Forge 正确重映射）；
            //   本类（core，可能被服务端侧加载）**不得符号引用 client 包**（铁律）⇒ 反射调**我方自己的**客户端类。
            // 【车45DX · 修591】句柄缓存（原来每 2s 一次 forName+getMethod）
            java.lang.reflect.Method m = SPC_TICK;
            if (m == null) {
                Class<?> c = Class.forName("com.terminalbane.client.StateProbeClient", false,
                        StateProbe.class.getClassLoader());
                m = c.getMethod("tick");
                SPC_TICK = m;
            }
            m.invoke(null);
        } catch (Throwable t) {
            SilentWatch.note("StateProbe.tick", t);
        }
    }

    /** 【修374】供客户端侧（{@code client/StateProbeClient}）报告不一致 —— 计数器与上报逻辑仍留在 core。 */
    public static void report(String what) {
        note(what);
    }

    /**
     * 【修398】救命窗口豁免（**不报不一致**，只记账）。
     *
     * <p>为什么要它：本局实机（世界 123）出现了「血量不一致：客户端=20.0 / 服务端=0.0」，
     * 定因是**我方服务端「免死救命」逻辑**（`BaneGuard.onPlayerTick`：`health<=0 ⇒ setHealth(max)`）
     * 与这条 2 秒采样的**时序竞态** —— 服务端血被打到 0 的**那一瞬间**被采样到，
     * 而同 tick 的救命逻辑还没来得及拉回；客户端因为一直是满血（服务端每次拉回都发 SetHealth 包）
     * ⇒ 看起来像"状态包被篡改"，其实是我方设计的一部分。
     * 这类瞬态**不该报警**，否则真信号会被狼来了淹没。
     */
    public static void exempt(String why) {
        try {
            EXEMPT.incrementAndGet();
            lastExempt = why;
        } catch (Throwable t) {
            SilentWatch.note("StateProbe.exempt", t);
        }
    }

    private static final AtomicLong EXEMPT = new AtomicLong();
    private static volatile String lastExempt = "";

    private static void note(String what) {
        try {
            long n = MISMATCH.incrementAndGet();
            lastNote = what;
            GuardEvents.reportThrottled("stateprobe",
                    "[修354-W21 状态对账] " + what + "（第 " + n + " 次）⇒ 疑状态包被篡改 / 不同步");
        } catch (Throwable t) {
            SilentWatch.note("StateProbe.note", t);
        }
    }

    /** 不一致累计次数。 */
    public static long mismatches() {
        return MISMATCH.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = MISMATCH.get();
            long ex = EXEMPT.get();
            if (n == 0L) {
                if (ex > 0L) {
                    return "状态对账=0（救命窗口豁免 " + ex + " 次，最近：" + lastExempt + "）";
                }
                return "状态对账=0";
            }
            return "状态不一致=" + n + "（豁免" + ex + "，最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "状态对账=?";
        }
    }
}