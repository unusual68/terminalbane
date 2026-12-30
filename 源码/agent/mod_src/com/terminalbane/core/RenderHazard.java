package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修998】渲染危险类名单（停摆自愈）：当某个第三方 **Renderer** 把渲染线程卡住时，
 * 把它记成"一定时间内不要调用它"——渲染事件层直接取消该实体的渲染，避免再次卡死。
 *
 * <p>来源（2026-11-28 15:0x 实机）：某个第三方渲染器把 Render thread 卡住 59~86 秒，
 * 服务端 tick 跟着停 ⇒ 处决链根本没机会跑。现只保留运行时栈采样登记，不再维护定向类名名单。
 *
 * <p>纪律：只按**渲染器类名**取消渲染，不碰实体状态、不打断任何线程；5 分钟自动过期。
 */
public final class RenderHazard {

    private static final long TTL_MS = 5L * 60L * 1000L;
    private static final Map<String, Long> HAZ = new ConcurrentHashMap<String, Long>();
    private static final AtomicLong MARKED = new AtomicLong();
    private static final AtomicLong HIT = new AtomicLong();

    private RenderHazard() {
    }

    /** 标记一个渲染器类名（全限定类名）。 */
    public static void mark(String rendererClass) {
        try {
            if (rendererClass == null || rendererClass.isEmpty()) {
                return;
            }
            HAZ.put(rendererClass, Long.valueOf(TrustedClock.monoMillis() + TTL_MS));
            MARKED.incrementAndGet();
            GuardEvents.reportThrottled("renderHazard998:" + rendererClass,
                    "[修998 渲染危险类] 已登记 " + rendererClass + "（5 分钟内取消它的实体渲染）");
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    public static boolean isHazard(Object renderer) {
        try {
            return renderer != null && isHazard(renderer.getClass().getName());
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isHazard(String cls) {
        try {
            if (cls == null || cls.isEmpty()) {
                return false;
            }
            Long until = HAZ.get(cls);
            if (until == null) {
                return false;
            }
            if (TrustedClock.monoMillis() > until.longValue()) {
                HAZ.remove(cls);
                return false;
            }
            HIT.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 从所有线程栈里挑"第三方渲染器"登记（看门狗停摆时调用）。
     * 只认类名里带 Renderer 的第三方案件；纯名字判定，不加载任何类。
     *
     * @return 本次新登记的数量
     */
    public static int markFromThreads() {
        int n = 0;
        try {
            // 【修1285】★只在渲染线程上、只看栈顶 16 帧★
            //   实机事故：停摆时扫**所有线程**（含 优化模组 的 Chunk Render Task Executor）的栈，
            //   里面任何带 "Renderer" 的类都被记成"渲染危险" ⇒ 一次停摆登记 22 个，
            //   第三方渲染器就这样被判 5 分钟"不许渲染"（用户：放出来没有渲染）。
            //   真正卡住渲染的是 Render thread 自己栈上的帧，其它线程的 Renderer 只是正常干活。
            for (Map.Entry<Thread, StackTraceElement[]> en : ThreadStackSampler.capture(96, 24).entrySet()) {
                StackTraceElement[] st = en.getValue();
                if (st == null) {
                    continue;
                }
                String tn = en.getKey() == null ? null : en.getKey().getName();
                if (tn == null || !tn.startsWith("Render thread")) {
                    continue;
                }
                // 【修1100】★洗栈不再"整份丢弃"★
                //   12-03 局实证：Render thread 栈里有相邻 `Matrix4f#rotate`（正常递归），
                //   被 StackGlass.looksSanitized 判成"被净化" ⇒ 整个栈被跳过 ⇒
                //   某个第三方渲染器的帧永远登记不上（修999：登记 17 个/命中 0）。
                //   修1004 的"洗栈"只说明栈不可全信，不代表里面没有真帧：
                //   仍然扫 Renderer 帧；一个真帧都没扫到，才登记合成条目留证。
                boolean sanitized = StackGlass.looksSanitized(st);
                boolean markedReal = false;
                int depth = 0;
                for (StackTraceElement f : st) {
                    if (++depth > 16) {
                        break; // 只看栈顶 16 帧：再往下是通用调用链，不代表它卡在这里
                    }
                    if (f == null) {
                        continue;
                    }
                    String cn = f.getClassName();
                    if (cn == null || !cn.contains("Renderer")) {
                        continue;
                    }
                    if (isFramework(cn) || isHazard(cn)) {
                        continue;
                    }
                    mark(cn);
                    n++;
                    markedReal = true;
                }
                if (sanitized && !markedReal) {
                    mark("（隐藏渲染器·栈被净化）");
                    n++;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return n;
    }

    private static boolean isFramework(String cn) {
        return cn.startsWith("net.minecraft") || cn.startsWith("net.minecraftforge")
                || cn.startsWith("com.mojang") || cn.startsWith("com.terminalbane")
                || cn.startsWith("org.lwjgl") || cn.startsWith("java.") || cn.startsWith("jdk.")
                || cn.startsWith("sun.") || cn.startsWith("cpw.");
    }

    public static String line() {
        return "渲染危险类=" + MARKED.get() + "/命中" + HIT.get() + "（在册" + HAZ.size() + "）";
    }
}
