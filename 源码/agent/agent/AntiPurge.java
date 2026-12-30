package com.terminalbane.agent;

import java.io.File;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修457 · 配置防改 + 存在感自证（agent 侧）】。
 *
 * <p>背景：新对手「外部模组」有**三路正面攻击**（解析实证）：
 * <ol>
 *   <li>{@code 外部清理器.purgeTransformerManager} + {@code 外部启动拦截器.eatOnce} +
 *       {@code 外部看门狗.purgeForeignTransformers} ⇒ **摘我们的 transformer**；</li>
 *   <li>{@code 外部配置破坏器.sabotage()} ⇒ **改我们的配置文件**；</li>
 *   <li>{@code 外部加载清理器.excludeThirdPartyMods()/detachThirdPartyServiceJars()} ⇒ **把我们从加载体系里抹掉**。</li>
 * </ol>
 *
 * <p>本类负责 ② 与 ③（①在心跳里补强）：
 * <ul>
 *   <li><b>配置防改</b>：`terminalbane-agent.properties` 启动后快照 md5；每 30s 比对；被改 ⇒ 备份证据
 *       （`.tampered-<ts>`）后**写回我们的副本**；</li>
 *   <li><b>存在感自证</b>：每 30s 检查「我方 mod 类是否还在已加载类里」「我方 jar 是否还在 mods 目录」，
 *       任何一项缺失 ⇒ 台账（点名“疑被 exclude/detach”），并在类缺失但 jar 在时尝试触发加载。</li>
 * </ul>
 * 纪律：只动我们自己的文件/类；所有动作 try/catch，绝不因对手动作而中断主链。
 */
public final class AntiPurge {

    /** 配置被改并回写的次数。 */
    public static final AtomicLong CFG_FIXED = new AtomicLong();
    /** 存在感缺失次数（类丢 / jar 丢）。 */
    public static final AtomicLong PRESENCE_MISS = new AtomicLong();

    private static final long TICK_MS = 30000L;
    private static volatile boolean started = false;

    private static byte[] cfgSnapshot;
    /** 【修620】「合法写通道」（界面/ mod 桥）采信次数。 */
    private static final java.util.concurrent.atomic.AtomicLong CFG_LEGIT =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修620】合法写窗（毫秒）：与 GuardDog 同口径（15s 覆盖 UI 双写→落盘→热重载全链）。 */
    private static final long LEGIT_WINDOW_MS = 60000L; // 【修716】15s→60s：覆盖“写文件→热重载→读回”全程
    private static String cfgMd5 = "";
    private static String cfgPath = "";
    private static volatile long lastCfgCheck = 0L;
    private static volatile long lastPresenceCheck = 0L;

    private AntiPurge() {
    }

    /** 启动（由 TBAgent 在 transformer 注册后调用）。 */
    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        // 【修626-CS43】开关：antiPurge=false ⇒ 整个配置防改守卫不启动
        //   （允许运行中直接改 terminalbane-agent.properties 并生效；做 A/B 时用）
        try {
            if (cfg != null && !cfg.antiPurge) {
                AgentLog.warn("[修457] antiPurge=false ⇒ 配置防改守卫**不启动**（允许运行中直接改配置并生效）");
                return;
            }
        } catch (Throwable ignored) {
            /* 允许：取不到开关时按旧行为（启动守卫） */
        }
        if (started) {
            return;
        }
        started = true;
        try {
            cfgPath = AgentConfig.DEFAULT_CONFIG;
            snapshotCfg();
        } catch (Throwable ignored) {
        }
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(TICK_MS);
                        } catch (InterruptedException ie) {
                            return;
                        }
                        try {
                            configTick();
                        } catch (Throwable ignored) {
                        }
                        try {
                            presenceTick(inst);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "terminalbane-antipure");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[配置/存在守卫] 配置防改 + 存在感自证 已接线（每 30s）");
        } catch (Throwable t) {
            ErrWatch.report("antiPurgeStart", t);
        }
    }

    // ---------------------------------------------------------------- ② 配置防改
    public static void noteSelfWrite() {
        try {
            snapshotCfg();
        } catch (Throwable ignored) {
        }
    }

    private static void snapshotCfg() {
        try {
            File f = new File(cfgPath.isEmpty() ? AgentConfig.DEFAULT_CONFIG : cfgPath);
            if (!f.isFile()) {
                return;
            }
            cfgSnapshot = Files.readAllBytes(f.toPath());
            cfgMd5 = md5(cfgSnapshot);
        } catch (Throwable ignored) {
        }
    }

    private static void configTick() {
        long now = TrustedClock.monoMillis();
        if (now - lastCfgCheck < TICK_MS - 1000L) {
            return;
        }
        lastCfgCheck = now;
        if (cfgSnapshot == null) {
            snapshotCfg();
            return;
        }
        File f = new File(cfgPath);
        if (!f.isFile()) {
            AgentLog.warn("[修457 配置守卫] 配置文件不见了：" + cfgPath + " ⇒ 已写回副本");
            restoreCfg(f);
            return;
        }
        byte[] cur;
        try {
            cur = Files.readAllBytes(f.toPath());
        } catch (Throwable t) {
            return;
        }
        String curMd5 = md5(cur);
        if (!curMd5.equals(cfgMd5)) {
            // 【修620】★合法写通道优先★：界面（AgentBridge.setBool/setString → markLoadActivity）
            //   与配置热重载都会在 15 秒内留下活动痕迹 —— 那是**我们自己人**改的，必须采信：
            //   重拍快照（把新内容当基线）并放行；不再写成 tampered、不再回滚。
            //   实机事故（2026-10-04 02:10~02:12）：界面改 agent 开关后每 30s 被本守卫“写回旧副本”，
            //   用户看到的就是“点了保存没保存”。
            try {
                if (now - AgentConfig.lastLoadActivityMs() < LEGIT_WINDOW_MS) {
                    cfgSnapshot = cur;
                    cfgMd5 = curMd5;
                    CFG_LEGIT.incrementAndGet();
                    AgentLog.info("[修620 配置守卫] 采信界面/桥的合法改动（重拍快照，累计 "
                            + CFG_LEGIT.get() + " 次；不再写回旧副本）");
                    return;
                }
            } catch (Throwable ignored) {
            }
            try {
                File bak = new File(cfgPath + ".tampered-" + now);
                Files.write(bak.toPath(), cur);
                AgentLog.warn("[修457 配置守卫] terminalbane-agent.properties 被外部改写（md5 " + curMd5
                        + " ≠ " + cfgMd5 + "）⇒ 证据已存 " + bak.getName() + "，正在写回我们的副本");
            } catch (Throwable ignored) {
            }
            restoreCfg(f);
            CFG_FIXED.incrementAndGet();
        }
    }

    private static void restoreCfg(File f) {
        try {
            Files.write(f.toPath(), cfgSnapshot);
            AgentLog.info("[修457 配置守卫] 已写回 terminalbane-agent.properties（累计 " + CFG_FIXED.get() + " 次）");
        } catch (Throwable t) {
            ErrWatch.report("antiPurgeCfgRestore", t);
        }
    }

    // ---------------------------------------------------------------- ③ 存在感自证
    private static void presenceTick(Instrumentation inst) {
        long now = TrustedClock.monoMillis();
        if (now - lastPresenceCheck < TICK_MS - 1000L) {
            return;
        }
        lastPresenceCheck = now;
        boolean modClassSeen = false;
        boolean agentClassSeen = false;
        try {
            Class<?>[] all = inst == null ? null : inst.getAllLoadedClasses();
            if (all != null) {
                for (int i = 0; i < all.length; i++) {
                    Class<?> c = all[i];
                    if (c == null) {
                        continue;
                    }
                    String n = c.getName();
                    if (n == null) {
                        continue;
                    }
                    if ("com.terminalbane.core.BaneCore".equals(n)) {
                        modClassSeen = true;
                    } else if (n.startsWith("com.terminalbane.agent.")) {
                        agentClassSeen = true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        String jarState = jarState();
        if (!modClassSeen || !agentClassSeen || !"ok".equals(jarState)) {
            PRESENCE_MISS.incrementAndGet();
            AgentLog.warn("[修457 存在感] 我方存在感缺失：mod类=" + modClassSeen + "｜agent类=" + agentClassSeen
                    + "｜jar=" + jarState + "｜累计 " + PRESENCE_MISS.get() + " 次"
                    + "（疑被外部模组从加载体系摘走）");
            if (!modClassSeen) {
                try {
                    Class.forName("com.terminalbane.core.BaneCore", false, AntiPurge.class.getClassLoader());
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 我方 jar 在 mods / agent 位置是否还在。 */
    private static String jarState() {
        try {
            // 【修1044】mod jar 可能带构建标签（terminalbane-1.0.0-fixed.jar）⇒ 不能只探一个死名字，
            //   否则"我方 jar 还在"会被报成"modJar缺"（防清除自检假红）。
            File modJar = findModJar();
            File agentJar = new File("/storage/emulated/0/FCL/terminalbane-agent.jar");
            boolean a = agentJar.isFile();
            boolean m = modJar.isFile();
            if (a && m) {
                return "ok";
            }
            return (m ? "" : "modJar缺") + (a ? "" : (m ? "agentJar缺" : "｜agentJar缺"));
        } catch (Throwable t) {
            return "未知";
        }
    }

    /** 【修1044】**按内容找**我方 mod jar：先试标准名，再扫 mods 下 terminalbane-*.jar（容忍 -fixed/-dev 等标签）。 */
    static File findModJar() {
        File dir = new File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods");
        File exact = new File(dir, "terminalbane-1.0.0.jar");
        try {
            if (exact.isFile()) {
                return exact;
            }
            File[] fs = dir.listFiles();
            if (fs != null) {
                File best = null;
                for (int i = 0; i < fs.length; i++) {
                    File f = fs[i];
                    if (f == null || !f.isFile()) {
                        continue;
                    }
                    String n = f.getName();
                    if (!n.startsWith("terminalbane-") || !n.endsWith(".jar")) {
                        continue;
                    }
                    if (n.endsWith(".jar.disabled") || n.indexOf(".bak") >= 0) {
                        continue;
                    }
                    // 多个同前缀时优先"最新修改"的那个（= 用户刚装上的）
                    if (best == null || f.lastModified() > best.lastModified()) {
                        best = f;
                    }
                }
                if (best != null) {
                    return best;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：扫描失败退回精确路径，行为与旧版一致 */
        }
        return exact;
    }

    private static String md5(byte[] b) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(b);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 一行状态（供 stats）。 */
    public static String line() {
        return "配置防改=" + CFG_FIXED.get() + "｜存在感缺=" + PRESENCE_MISS.get();
    }
}