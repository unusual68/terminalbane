package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】深度栈采样探针（只读观测）。
 *
 * <p>目标：在不启用全 JVM MethodEntry（那会让每个方法调用都进 JVMTI 回调，且本项目有
 * native 重定义崩溃史）的前提下，给“复活/死亡/渲染/血量”关键方法做低成本入口观测：
 * 每 30 秒抓一次全部线程栈（最多 32 帧），只统计**第三方模组类**里的关键方法命中，
 * 汇总 top 到 agent 日志。
 *
 * <p>关注方法：onRemovedFromWorld / addFreshEntity / addEntityWithoutEvent / revive /
 * tickDeath / setHealth / getHealth / isDeadOrDying / shouldRender / die / remove。
 * 只帮助定位（例如哪个第三方生命周期/复活方法被谁调用），不改变任何行为；方法名使用通用生命周期语义词，
 * 不针对具体第三方实现。
 */
public final class DeepStackProbe {

    private static volatile boolean started;
    private static final AtomicLong ROUNDS = new AtomicLong();
    private static final AtomicLong FRAMES = new AtomicLong();
    private static final AtomicLong SAMPLED_HITS = new AtomicLong();
    private static final Map<String, AtomicLong> HITS = new ConcurrentHashMap<String, AtomicLong>();
    private static final int MAX_KEYS = 96;

    private static final String[] WATCH = {
            "onRemovedFromWorld", "addFreshEntity", "addEntityWithoutEvent", "revive",
            "resurrect", "tickDeath", "setHealth", "getHealth", "isDeadOrDying", "shouldRender", "die", "remove"
    };

    private static final String[] SKIP = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "com.mojang.", "net.minecraft.",
            "net.minecraftforge.", "cpw.mods.", "org.spongepowered.", "com.terminalbane.",
            "io.netty.", "it.unimi.", "org.lwjgl.", "com.google.", "org.apache.", "org.slf4j.",
            "org.jetbrains.", "org.objectweb.", "org.joml."
    };

    private DeepStackProbe() {
    }

    public static void start() {
        if (started) {
            return;
        }
        started = true;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "tb-deep-stack-probe");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[20261225 深度栈采样] 已启动（30s 一轮；只统计第三方关键方法，不改行为）");
        } catch (Throwable t) {
            AgentLog.count("silent:DeepStackProbe.start");
        }
    }

    private static void loop() {
        while (true) {
            try {
                Thread.sleep(30000L);
                if (!TBAgent.gameReadyConfirmed()) {
                    continue;
                }
                sampleOnce();
            } catch (InterruptedException ie) {
                return;
            } catch (Throwable t) {
                AgentLog.count("silent:DeepStackProbe.loop");
            }
        }
    }

    private static void sampleOnce() {
        try {
            Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
            int scanned = 0;
            int hitsThisRound = 0;
            for (Map.Entry<Thread, StackTraceElement[]> en : all.entrySet()) {
                Thread th = en.getKey();
                if (th == null || th == Thread.currentThread()) {
                    continue;
                }
                StackTraceElement[] st = en.getValue();
                if (st == null || st.length == 0) {
                    continue;
                }
                int n = Math.min(st.length, 32);
                for (int i = 0; i < n; i++) {
                    StackTraceElement f = st[i];
                    if (f == null) {
                        continue;
                    }
                    String cls = f.getClassName();
                    if (skip(cls)) {
                        continue;
                    }
                    String m = f.getMethodName();
                    if (!watched(m)) {
                        continue;
                    }
                    scanned++;
                    hitsThisRound++;
                    String key = cls + "#" + m;
                    AtomicLong c = HITS.get(key);
                    if (c == null) {
                        if (HITS.size() >= MAX_KEYS) {
                            continue;
                        }
                        c = HITS.computeIfAbsent(key, k -> new AtomicLong());
                    }
                    c.incrementAndGet();
                }
            }
            ROUNDS.incrementAndGet();
            FRAMES.addAndGet(scanned);
            SAMPLED_HITS.addAndGet(hitsThisRound);
            if (hitsThisRound <= 0 && HITS.isEmpty()) {
                return;
            }
            List<Map.Entry<String, AtomicLong>> list = new ArrayList<Map.Entry<String, AtomicLong>>(HITS.entrySet());
            list.sort(new Comparator<Map.Entry<String, AtomicLong>>() {
                @Override
                public int compare(Map.Entry<String, AtomicLong> a, Map.Entry<String, AtomicLong> b) {
                    return Long.compare(b.getValue().get(), a.getValue().get());
                }
            });
            StringBuilder sb = new StringBuilder();
            sb.append("[20261225 深度栈采样] 轮=").append(ROUNDS.get())
                    .append("｜累计帧=").append(FRAMES.get()).append("/命中=").append(SAMPLED_HITS.get())
                    .append("｜本轮命中=").append(hitsThisRound).append("｜TOP=");
            int lim = Math.min(8, list.size());
            for (int i = 0; i < lim; i++) {
                if (i > 0) {
                    sb.append("，");
                }
                sb.append(list.get(i).getKey()).append("×").append(list.get(i).getValue().get());
            }
            AgentLog.info(sb.toString());
        } catch (Throwable t) {
            AgentLog.count("silent:DeepStackProbe.sample");
        }
    }

    private static boolean watched(String m) {
        if (m == null) {
            return false;
        }
        for (int i = 0; i < WATCH.length; i++) {
            if (WATCH[i].equals(m)) {
                return true;
            }
        }
        return false;
    }

    private static boolean skip(String cls) {
        if (cls == null) {
            return true;
        }
        for (int i = 0; i < SKIP.length; i++) {
            if (cls.startsWith(SKIP[i])) {
                return true;
            }
        }
        return false;
    }

    public static String line() {
        return "深度栈采样=轮" + ROUNDS.get() + "/帧" + FRAMES.get() + "/命中" + SAMPLED_HITS.get();
    }
}
