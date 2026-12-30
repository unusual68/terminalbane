package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修747 · 某状态模组 可学点/崩溃前置探针】在实体"进实体管理器"之前先摸一次 {@code position()}。
 *
 * <p>2026-11-19 16:13 实机崩溃：第三方终端 的 {@code 第三方终端实体.position()} 首次触发
 * {@code BadVec3.<clinit>} ⇒ 静态初始化 NPE ⇒ {@code NoClassDefFoundError}；
 * 崩溃点在 {@code ServerEntity} 构造里，已经晚于所有加入事件，任何"拒绝生成"的闸都来不及。
 *
 * <p>本类把 {@code position()} 提前到加入闸的 HEAD：一旦它抛 {@code Throwable}（含 Error），
 * 就拒绝这次加入并记一次账，让坏实体留在世界外，服务器 tick 继续。
 *
 * <p>纪律：只读 getter；每个实体只多一次调用；同一类只详细打一条日志；绝不抛。
 */
public final class EntityAddProbe {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    public static final AtomicLong PROBED = new AtomicLong();
    public static final AtomicLong POSITION_FAIL = new AtomicLong();
    private static final Set<String> SEEN_BAD = ConcurrentHashMap.newKeySet();

    private EntityAddProbe() {
    }

    /** true = 可以继续加入；false = position() 已经炸过，调用方必须拒绝这次加入。 */
    public static boolean positionOk(Entity e, String gate) {
        if (e == null) {
            return true;
        }
        PROBED.incrementAndGet();
        try {
            e.position();
            return true;
        } catch (Throwable t) {
            POSITION_FAIL.incrementAndGet();
            try {
                String cls = e.getClass().getName();
                if (SEEN_BAD.size() < 64 && SEEN_BAD.add(cls)) {
                    LOG.warn("[TerminalBane] 【实体加入前置探针】{} 的 position() 在加入前已抛异常（闸={}）"
                                    + "⇒ 拒绝加入，避免 ServerEntity 构造把服务端 tick 打崩", cls, gate, t);
                }
            } catch (Throwable ignored) {
                /* 允许：日志失败不能影响拒绝 */
            }
            return false;
        }
    }

    public static String line() {
        return "加入探针=摸" + PROBED.get() + "/拒" + POSITION_FAIL.get();
    }
}
