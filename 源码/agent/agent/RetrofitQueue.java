package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR86a · 2026-10-24】**补课队列**（从 TBAgent 里拆出来的第二块）。
 *
 * <p><b>这里只放"队列"本身</b>：登记 / 去重 / 上限 / 取批 / 自证。
 * **不做任何 retransform** —— 真正动手仍在 {@code TBAgent.retrofitClassesByNames0}。
 * 这样拆的理由：改队列策略（上限、批次、优先序）时不用碰 3200 行的 TBAgent，
 * 也不用担心误碰 transformer 那条链。
 *
 * <p><b>两条实机教训原文保留在这里</b>：
 * <ul>
 *   <li>【修607 · 帧率止血】实测 13:09:34~37 一次 drain flush 42 项 = 11 批 back-to-back retransform
 *       ⇒ 服务端落后 2 秒。所以：**单次上限 + 两次补课最小间隔 + 批间让路**；</li>
 *   <li>【审查 P1-2】原来"普通队列空就直接 return"⇒ **优先队列（对手类）永远不被消费**。
 *       现在取批时两个队列都看，且优先队列先取。</li>
 * </ul>
 */
final class RetrofitQueue {

    /** 装模期被暂缓的 retransform 请求（斜杠类名；去重）。 */
    private static final Set<String> DEFERRED =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    /**
     * 【红队加固③】**对手类优先队列**。
     *
     * <p>为什么需要：普通补课队列**永远清不完**（实机 余 27 → 19 → 35 → 35），每轮只补 8 个、6 秒一轮，
     * 而对手的代理/守护/渲染类如果排在队尾，就可能整局都没被重看过一遍。
     */
    private static final Set<String> PRIORITY =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    /** 普通暂缓队列的积压上限（防无限增长把内存和启动时间拖坏）。 */
    private static final int DEFERRED_MAX = 400;
    /** 优先队列上限（别让对手刷爆内存）。 */
    private static final int PRIORITY_MAX = 128;

    /** 【修608】单次最多取几个（16 → 8：单轮波更小）。 */
    static final int DRAIN_MAX_PER_CALL = 8;
    /** 【修608】两次补课的最小间隔（8s → 6s：配合"每轮都跑"尽快清余量）。 */
    static final long DRAIN_MIN_GAP_MS = 6000L;

    private static volatile long lastDrainMs = 0L;
    private static final AtomicLong DROPPED = new AtomicLong();

    private RetrofitQueue() {
    }

    /** 对手类入**优先**队列。 */
    static void deferPriority(List<String> names) {
        try {
            if (names == null) {
                return;
            }
            for (int i = 0; i < names.size(); i++) {
                String n = names.get(i);
                if (n != null && !n.isEmpty() && PRIORITY.size() < PRIORITY_MAX) {
                    PRIORITY.add(n);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RetrofitQueue");
        }
    }

    /** 把请求登记进暂缓队列（去重、有上限；超限丢弃并计数 —— 自证里看得见）。 */
    static void defer(List<String> names) {
        try {
            if (names == null) {
                return;
            }
            for (int i = 0; i < names.size(); i++) {
                String n = names.get(i);
                if (n == null || n.isEmpty()) {
                    continue;
                }
                if (DEFERRED.size() < DEFERRED_MAX) {
                    DEFERRED.add(n);
                } else {
                    DROPPED.incrementAndGet();
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RetrofitQueue");
        }
    }

    static boolean isEmpty() {
        return DEFERRED.isEmpty() && PRIORITY.isEmpty();
    }

    static int deferredSize() {
        return DEFERRED.size();
    }

    static long dropped() {
        return DROPPED.get();
    }

    /** 限频：距上次取批不足 {@link #DRAIN_MIN_GAP_MS} ⇒ true（调用方直接返回 0）。 */
    static boolean throttle() {
        return TrustedClock.monoMillis() - lastDrainMs < DRAIN_MIN_GAP_MS;
    }

    /**
     * 取一批（优先队列先取；两个都看 —— 治"优先队列永不消费"）。
     *
     * @return 空列表 = 没东西可取
     */
    static List<String> takeBatch() {
        List<String> batch = new ArrayList<String>(DRAIN_MAX_PER_CALL);
        try {
            Iterator<String> pit = PRIORITY.iterator();
            while (pit.hasNext() && batch.size() < DRAIN_MAX_PER_CALL) {
                batch.add(pit.next());
                pit.remove();
            }
            Iterator<String> it = DEFERRED.iterator();
            while (it.hasNext() && batch.size() < DRAIN_MAX_PER_CALL) {
                batch.add(it.next());
                it.remove();
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RetrofitQueue");
        }
        if (!batch.isEmpty()) {
            lastDrainMs = TrustedClock.monoMillis();
        }
        return batch;
    }

    /**
     * 【CR87c】过滤掉「AppClassLoader 下的第三方 mod 类」：这些类不 retransform。
     * <p>实机 19:03 局：LateSweep 把 com/example/othermod/api/javassist/*、examplemod/…、
     * ExternalModEntity$1 送进来，Forge 重建事件 handler 时按 AppClassLoader 解析同 jar 的兄弟类失败
     * ⇒ 14 条 Could not find parent + 14 条 An error occurred building event handler。
     * <p>只做减法：不改字节、不触发加载；这些类首载期仍走正常 transform 管线。
     */
    static List<Class<?>> retransformable(List<Class<?>> batch) {
        List<Class<?>> out = new ArrayList<Class<?>>(batch == null ? 0 : batch.size());
        int skipped = 0;
        try {
            if (batch != null) {
                for (int i = 0; i < batch.size(); i++) {
                    Class<?> c = batch.get(i);
                    // 【修638】改用统一闸门：原来只判 isAppLoaderThirdParty（按包名前缀），
                    //   漏掉了"包名在白名单里、但父类解析不到"的类
                    //   （实证：net/minecraftforge/common/ForgeConfigSpec$LongValue
                    //    解析父类 ConfigValue 失败 ⇒ Could not find parent）。
                    if (!LoadedIndex.retransformAllowed(c)) {
                        skipped++;
                        continue;
                    }
                    out.add(c);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RetrofitQueue");
        }
        if (skipped > 0) {
            AgentLog.throttled("cr87c-apploader", "[CR87c AppLoader] 本次跳过 " + skipped
                    + " 个第三方类（不 retransform：Forge 事件重建按 AppClassLoader 解析不到同 jar 父类）");
        }
        return out;
    }

    /** 自证行。 */
    static String line() {
        return "补课队列=普通" + DEFERRED.size() + "/优先" + PRIORITY.size()
                + "/丢弃" + DROPPED.get();
    }
}
