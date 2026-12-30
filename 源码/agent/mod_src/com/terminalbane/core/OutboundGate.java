package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DW · 修590】<b>出包对偶闸</b>（V3-1）——抓「同 JVM 伪造的 Serverbound 包」（客户端→服务端方向）。
 *
 * <p>判据：包类名以「Serverbound」开头 ＋ 栈里第三方（同 45DE 口径）⇒ 审计（2s 节流）。
 * <b>只审计不拒</b>（拦截出向包会破坏协议同步——宁可只记）。自证行 {@code 出包闸=审N}；
 * 开关 {@code outboundGate}（默认 true）。
 */
public final class OutboundGate {

    public static final AtomicLong OUT = new AtomicLong();

    private OutboundGate() {
    }

    public static String line() {
        return "出包闸=审" + OUT.get();
    }

    /** 由 ClientOutboundGateMixin 调用（Connection.send HEAD）。 */
    public static void check(Object packet) {
        try {
            if (!BaneConfig.outboundGate || packet == null) {
                return;
            }
            String cn = packet.getClass().getName();
            if (!cn.contains("Serverbound")) {
                return;
            }
            if (!TracePoint.sample("obg:" + cn, 2000L)) {
                return;
            }
            if (!BaneModRegistry.fromThirdParty(BaneModRegistry.snapshotStack())) {
                return;
            }
            OUT.incrementAndGet();
            String w = TracePoint.writerOf();
            GuardEvents.reportThrottled("obg:" + cn,
                    "[车45DW 出包闸] 进程内伪造的 Serverbound 包：" + cn + "｜来源=" + w);
            try {
                SuspectsFile.note("出包闸", cn, SuspectsFile.rootOf(w));
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }
}