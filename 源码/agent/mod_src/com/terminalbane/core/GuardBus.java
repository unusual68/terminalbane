package com.terminalbane.core;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 【车B-1】**统一注册入口**：所有事件监听从这里进总线。
 *
 * <p>要治的病：注册点散落在 TerminalBaneMod 各处，参数（优先级 / 是否收已取消）靠手写，
 * 注册失败只写一条台账，界面照常显示“已加载”。现在：
 * <ul>
 *   <li>{@link #register(Object)}：统一兜住异常，失败进 {@link BootHealth} 与台账；</li>
 *   <li>{@link #on(EventPriority, boolean, Consumer)}：lambda 监听也必须显式声明优先级与
 *       receiveCanceled，不再出现“裸 addListener 默认优先级”；</li>
 *   <li>{@link #on(EventPriority, boolean, Class, Consumer)}：显式事件类的 lambda 注册
 *       （重挂时不依赖泛型反推，SwordEventIntercept 用）；</li>
 *   <li>{@link #ensureAllRegistered()}【20261224】：按登记表逐项核对真总线的 listeners 表，
 *       被第三方摘掉的监听器当场按原参数补回（类/实例/lambda 均覆盖）；</li>
 *   <li>{@link #summary()}：注册成功/失败计数，供自检行读取。</li>
 * </ul>
 * <p>为什么需要 ensure：实机 某内容模组 等模组会反射清空我们的事件监听（修322 只补了硬编码名单里的类，
 * SwordEventIntercept 这类 lambda 监听从未被补回）。登记表只在内存里、不持有第三方对象，
 * 本模组自己的类/实例/lambda 生命周期与 mod 同龄；表有界（注册次数有限）。
 */
public final class GuardBus {

    /** 一条注册记录：target 既是 EventBus listeners 表的 key，也是重挂参数。 */
    private static final class Binding {
        final Object target;
        /** 显式事件类（仅有 Class 重载的 lambda）；null 表示 register 类/实例或按 Consumer 泛型重挂。 */
        final Class<?> eventType;
        final EventPriority priority;
        final boolean receiveCanceled;
        final boolean lambda;

        Binding(Object target, Class<?> eventType, EventPriority priority, boolean receiveCanceled, boolean lambda) {
            this.target = target;
            this.eventType = eventType;
            this.priority = priority;
            this.receiveCanceled = receiveCanceled;
            this.lambda = lambda;
        }
    }

    /** 登记表（写：启动/热重载；读：BusGuard 校验线程）。 */
    private static final List<Binding> BINDINGS = new CopyOnWriteArrayList<Binding>();

    private static final AtomicInteger OK = new AtomicInteger(0);
    private static final AtomicInteger FAIL = new AtomicInteger(0);
    /** 【20261224】ensureAllRegistered 补回的监听次数。 */
    private static final AtomicLong REVIVED = new AtomicLong();

    private GuardBus() {
    }

    /** 注册一个监听器对象/Class；异常不外抛，失败可观测。 */
    public static void register(Object target) {
        try {
            MinecraftForge.EVENT_BUS.register(target);
            OK.incrementAndGet();
            remember(new Binding(target, null, null, false, false));
        } catch (Throwable t) {
            FAIL.incrementAndGet();
            BootHealth.fail(target, t);
            try {
                ActionLedger.record("regFallback", "注册失败：" + target);
            } catch (Throwable ignored) {
                /* 允许：台账写失败不能影响 mod 装载 */
            }
            try {
                com.mojang.logging.LogUtils.getLogger().error(
                        "[TerminalBane] [GuardBus] 注册 " + target + " 失败（已跳过该监听器）：" + t, t);
            } catch (Throwable ignored) {
                /* 允许：日志器自身失败时仍不能让注册异常外抛 */
            }
        }
    }

    /** 注册 lambda 监听：强制显式优先级 + receiveCanceled（事件类由 EventBus 按 Consumer 泛型反推）。 */
    public static <T extends Event> void on(EventPriority priority, boolean receiveCanceled,
                                            Consumer<T> handler) {
        try {
            MinecraftForge.EVENT_BUS.addListener(priority, receiveCanceled, handler);
            OK.incrementAndGet();
            remember(new Binding(handler, null, priority, receiveCanceled, true));
        } catch (Throwable t) {
            failLambda("lambda", t);
        }
    }

    /**
     * 【20261224】显式事件类的 lambda 注册：重挂时不需要泛型反推（方法引用/类型擦除也可靠）。
     */
    public static <T extends Event> void on(EventPriority priority, boolean receiveCanceled,
                                            Class<T> eventType, Consumer<T> handler) {
        try {
            MinecraftForge.EVENT_BUS.addListener(priority, receiveCanceled, eventType, handler);
            OK.incrementAndGet();
            remember(new Binding(handler, eventType, priority, receiveCanceled, true));
        } catch (Throwable t) {
            failLambda("lambda:" + (eventType == null ? "?" : eventType.getName()), t);
        }
    }

    private static void failLambda(String what, Throwable t) {
        FAIL.incrementAndGet();
        BootHealth.fail(what, t);
        try {
            ActionLedger.record("regFallback", what + " 注册失败：" + t);
        } catch (Throwable ignored) {
            /* 允许：台账写失败不能影响 lambda 注册流程 */
        }
    }

    private static void remember(Binding b) {
        try {
            if (b == null || b.target == null) {
                return;
            }
            for (Binding x : BINDINGS) {
                if (x != null && x.target == b.target) {
                    return; // 同一监听对象只记一次（不重复补挂）
                }
            }
            BINDINGS.add(b);
        } catch (Throwable t) {
            SilentWatch.note("GuardBus.remember", t);
        }
    }

    /**
     * 【20261224】核对并补回：对登记表里每一条，读真总线 listeners 表；key 缺失或对应列表为空
     * ⇒ 按原参数重新注册（类/实例用 register，lambda 用 addListener；显式事件类的用 4 参重载）。
     *
     * <p>总线当前被换走时先尝试写回真总线；写不回去就不往假总线上堆监听（避免白做）。
     * 读不到 listeners 表（Forge 实现变了）⇒ 本轮不动，防止无脑重复注册。
     * 与 {@link BusGuard} 的校验共用 BusGuard.class 锁，避免两条自愈链同时补出两份。
     *
     * @return 本次补回的监听器数量
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static int ensureAllRegistered() {
        int restored = 0;
        synchronized (BusGuard.class) {
            try {
                if (BINDINGS.isEmpty()) {
                    return 0;
                }
                Object healthy = BusGuard.healthyBus();
                Object current = MinecraftForge.EVENT_BUS;
                if (healthy != null && current != healthy) {
                    BusGuard.restoreBusNow();
                    current = MinecraftForge.EVENT_BUS;
                }
                if (healthy != null && current != healthy) {
                    return 0; // 总线仍是假：等下一轮，别把监听挂到假总线上
                }
                if (!(current instanceof IEventBus bus)) {
                    return 0;
                }
                Map<?, ?> map = BusGuard.listenersOf(healthy != null ? healthy : current);
                if (map == null) {
                    return 0; // 读不到表：不盲重注册
                }
                for (Binding b : BINDINGS) {
                    try {
                        if (b == null || b.target == null || present(map, b.target)) {
                            continue;
                        }
                        if (b.lambda) {
                            // 擦除后的泛型签名：显式事件类走 4 参重载（与首次注册同一 API），否则按 Consumer 泛型。
                            Consumer<Event> consumer = (Consumer<Event>) b.target;
                            if (b.eventType != null) {
                                @SuppressWarnings("unchecked")
                                Class<Event> eventType = (Class<Event>) b.eventType;
                                bus.addListener(b.priority, b.receiveCanceled, eventType, consumer);
                            } else {
                                bus.addListener(b.priority, b.receiveCanceled, consumer);
                            }
                        } else {
                            bus.register(b.target);
                        }
                        restored++;
                        GuardEvents.reportThrottled("guardBusRevive:" + b.target,
                                "[GuardBus 保活] 监听被摘后补回：" + describe(b)
                                        + "（第 " + (REVIVED.get() + 1) + " 次）");
                    } catch (Throwable t) {
                        SilentWatch.note("GuardBus.ensureOne", t);
                    }
                }
                if (restored > 0) {
                    long total = REVIVED.addAndGet(restored);
                    GuardEvents.reportThrottled("guardBusReviveSum",
                            "[GuardBus 保活] 本轮补回被摘监听 " + restored + " 个（累计 " + total + " 个）");
                }
            } catch (Throwable t) {
                SilentWatch.note("GuardBus.ensureAllRegistered", t);
            }
        }
        return restored;
    }

    /** listeners 表里该 key 是否仍在册且至少有一个监听条目。 */
    private static boolean present(Map<?, ?> map, Object key) {
        try {
            Object v = map.get(key);
            if (v instanceof List<?> l) {
                return !l.isEmpty();
            }
            if (v != null) {
                return true;
            }
            // 某些实现 key 可能是包装对象：按身份再扫一次（只对身份键，不依赖 equals）
            for (Map.Entry<?, ?> en : map.entrySet()) {
                if (en != null && en.getKey() == key) {
                    Object vv = en.getValue();
                    return !(vv instanceof List<?> l2) || !l2.isEmpty();
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("GuardBus.present", t);
        }
        return false;
    }

    private static String describe(Binding b) {
        try {
            if (b.lambda) {
                return (b.eventType == null ? "lambda" : b.eventType.getSimpleName()) + "/" + b.target.getClass().getName();
            }
            return String.valueOf(b.target);
        } catch (Throwable t) {
            return "?";
        }
    }

    public static String summary() {
        return "GuardBus=成" + OK.get() + "/败" + FAIL.get() + "/补回" + REVIVED.get();
    }
}
