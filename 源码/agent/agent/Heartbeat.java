package com.terminalbane.agent;

/**
 * 【第32轮修161】transformer 心跳哨兵：
 * 被 {@code retransformClasses(Heartbeat.class)} 时由 BaneTransformer 计数；
 * 用于检测“我方 transformer 是否仍在管道里”（被对手 removeTransformer 移除 / 重复注册）。
 */
public final class Heartbeat {

    private Heartbeat() {
    }

    /** 被 transform 计数的次数（每次 retransform 期望 +1）。 */
    public static volatile long beats = 0L;

    /** 最近一次命中的时间。 */
    public static volatile long lastBeatMs = 0L;

    /**
     * 【修434 · 停摆分层归因】最近一次"心跳自检"结果：
     * {@code -1}=尚未跑过；{@code 0}=正常（哨兵重转换命中了我们的 transformer）；
     * {@code 1}=未命中（transformer 被摘 / transform 体被清空 / 管道被改）—— 供 mod 侧区分
     * "线程被挂起/IO 卡"与"transformer 掉线"。
     */
    public static volatile int lastSelfTest = -1;

    /** 【修434】自检未命中的累计次数（= 疑似 transformer 掉线的次数）。 */
    public static final java.util.concurrent.atomic.AtomicLong selfMiss =
            new java.util.concurrent.atomic.AtomicLong();
}