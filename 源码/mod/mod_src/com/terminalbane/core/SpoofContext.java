package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1088】**距离污染上下文**：只在"点名对手自己的 tick 内"生效的线程局部标记。
 *
 * <p>动机：对手判断"能不能打到我方"靠 {@code distanceToSqr(Entity)}。只要在它自己的 tick 里
 * 让这个值变大，它的近战/远程/追击判定就全部落空——而渲染、同步、我方自己的判定走的是
 * 别的线程/别的上下文，完全不受影响。
 *
 * <p>做法：{@link EntityTickGateMixin} 在每个实体 tick 的 HEAD 先 {@link #exit()}，
 * 再对点名对手 {@link #enter(Entity)}；{@code distanceToSqr} 的 mixin 只在
 * {@link #opponent()} 非空、且一方是它、另一方是玩家时放大距离。
 *
 * <p>为什么用 ThreadLocal 而不是全局字段：服务端是单线程 tick，但客户端渲染线程、网络线程
 * 也会调用距离方法；全局字段会误伤渲染/同步。ThreadLocal 把影响面锁死在"对手 tick 这一小段"。
 *
 * <p>边界：对手若在异步线程做距离判定，本手段无效（观测面会显示 0）；这是能力边界，不是故障。
 */
public final class SpoofContext {

    private static final ThreadLocal<Entity> OPPONENT = new ThreadLocal<Entity>();
    private static final AtomicLong SPOOFED = new AtomicLong();
    private static final AtomicLong ENTERED = new AtomicLong();

    private SpoofContext() {
    }

    /** 进入某个对手的 tick 上下文。 */
    public static void enter(Entity e) {
        if (e == null) {
            OPPONENT.remove();
            return;
        }
        OPPONENT.set(e);
        ENTERED.incrementAndGet();
    }

    /** 清空上下文（每个实体 tick 开始/结束都调，防止泄漏）。 */
    public static void exit() {
        OPPONENT.remove();
    }

    /** 当前线程是否在某个对手的 tick 内；是则返回它。 */
    public static Entity opponent() {
        return OPPONENT.get();
    }

    /** 距离被污染一次（自证）。 */
    public static void noteSpoof() {
        SPOOFED.incrementAndGet();
    }

    /** 一行摘要（桥/体检页用）。 */
    public static String summary() {
        return "距离污染=" + SPOOFED.get() + "次/进入" + ENTERED.get() + "次";
    }
}
