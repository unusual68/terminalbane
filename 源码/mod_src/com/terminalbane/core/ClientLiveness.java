package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【2026-10-21 · 评审 P0-1】**客户端存活心跳**：只证明"客户端 tick 在跑"，不代表任何功能开启。
 *
 * <p>为什么要和 {@link ClientHalf} 分开：{@code clientHooks=false} 会跳过客户端功能注册
 * （这是有意的"最小影响"档），但旧版 {@link ChainMatrix} 把 {@code ClientHalf.ROUNDS}
 * 当成"客户端活着"的证据 ⇒ 配置一关，链矩阵就永久判"客户端链停摆"，每 5 秒刷一条、
 * 每 30 秒调一次 {@code BusGuard.resurrect()}。实机 12 分钟 88 条。
 *
 * <p>本类**不读配置、不做任何干预**，由 {@code ClientInit} 无条件注册一个
 * {@code ClientTickEvent.END} 监听器；专用服不会加载它（client-only 注册）。
 * 功能开关与存活判断分离后：心跳停了 = 真问题；心跳在跑但 clientHooks=false = 配置选择。
 */
public final class ClientLiveness {

    /** 客户端 tick 计数（每次 END 相位 +1）。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    private ClientLiveness() {
    }

    /** 由客户端 tick 调用（ClientInit 注册；不检查任何配置）。 */
    public static void tick() {
        ROUNDS.incrementAndGet();
    }

    /** 一行摘要（自检/链矩阵显示用）。 */
    public static String line() {
        return "客户端心跳=" + ROUNDS.get();
    }
}
