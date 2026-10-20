package com.terminalbane.agent;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修428 · 取长补短】ModLauncher 管道夺权核对（独立一节，W5/W1 同族）。
 *
 * <p>动机（逆向实锤）：对手（pig2mod 2.8.2 的 {@code MyLib2.killOtherXform}）会把
 * {@code cpw.mods.modlauncher.Launcher.INSTANCE.launchPlugins} <b>整个字段替换成它自己的
 * {@code MyLaunchPluginHandler}</b> ⇒ 等于**接管 launch plugin 列表**（谁在里面、以什么顺序被调用，
 * 从此不由 ModLauncher 说了算）—— 这一手会同时压缩别人的插件可见面与管道顺序（我们 W5/W1 两个窗口）。
 *
 * <p>判据（结构性、**不点名任何 mod**）：首轮成功读到就记「实现类名基线」；之后每轮比对 ——
 * <b>实现类变了</b>这一事实本身就是夺权（谁换的不重要）。读不到（ModLauncher 未起 / 模块系统挡住反射）
 * ⇒ 只记「未定」，不装懂、不误报。
 *
 * <p>节制：内部 15 秒节流；只在 <b>变化瞬间</b>打一条 WARN，之后把基线滚到新值（不刷屏）。
 */
public final class LaunchPipeGuard {

    /** 实现类被替换的次数。 */
    public static final AtomicLong HIJACK = new AtomicLong();
    /** 成功比对的次数。 */
    public static final AtomicLong CHECKS = new AtomicLong();

    private static volatile String baseline;
    private static volatile String current = "未测";
    private static volatile long lastMs;

    private LaunchPipeGuard() {
    }

    /** 心跳线程每轮调用（内部 15 秒节流）。 */
    public static void check() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 15_000L) {
                return;
            }
            lastMs = now;
            String nowName = readImplName();
            if (nowName == null) {
                current = "未定（读不到）";
                return; // 读不到不装懂
            }
            CHECKS.incrementAndGet();
            current = nowName;
            if (baseline == null) {
                baseline = nowName;
                AgentLog.info("[修428 管道] launchPlugins 实现类基线 = " + nowName);
                return;
            }
            if (!baseline.equals(nowName)) {
                long k = HIJACK.incrementAndGet();
                AgentLog.warn("[修428 管道] launchPlugins 实现类被替换：" + baseline + " → " + nowName
                        + "（第 " + k + " 次）⇒ 疑有第三方接管了 launch plugin 列表");
                baseline = nowName; // 滚动基线：只在变化瞬间告警
            }
        } catch (Throwable ignored) {
        }
    }

    /** 反射读当前 launchPlugins 实例的实现类名（读不到 ⇒ null）。 */
    private static String readImplName() {
        try {
            Class<?> launcher = Class.forName("cpw.mods.modlauncher.Launcher");
            Field instF = launcher.getDeclaredField("INSTANCE");
            instF.setAccessible(true);
            Object inst = instF.get(null);
            if (inst == null) {
                return null;
            }
            Field lp = launcher.getDeclaredField("launchPlugins");
            lp.setAccessible(true);
            Object v = lp.get(inst);
            return v == null ? null : v.getClass().getName();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 一行摘要（进 agent 统计；mod 侧也反射读它）。 */
    public static String summary() {
        return "管道[launchPlugins=" + current + " 查 " + CHECKS.get() + " 次｜被换 " + HIJACK.get() + " 次"
                + (baseline == null ? "" : "｜基线：" + baseline) + "]";
    }
}