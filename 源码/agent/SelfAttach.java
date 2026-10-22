package com.terminalbane.agent;

import java.io.File;
import java.security.CodeSource;

/**
 * 【第32轮修291 · 取长补短⑤】自用动态加载 agent（能力装、**默认关**）。
 * <p>
 * 手段背景：对手有两条动态加载 agent 的路 —— ①动态生成临时 agent.jar → attach → loadAgent；
 * ②Unsafe & IMPL_LOOKUP 造 native agent 指针、自造 Instrumentation impl。
 * 我方此前只**拦**（HookBridge165 句柄面 + loadAgent 调用点哑火 + 伪仪器封印），自己不用。
 * <p>
 * 本类把「自己也能再挂一次」的能力装上：用 JDK 的 attach API 把**本 agent jar** 再 loadAgent 到
 * 当前 JVM（用途：运行期热更新/自愈通道；默认关闭，避免在不支持 attach 的运行时引发噪音）。
 * <p>
 * 诚实边界：默认 {@code selfAttach=false} ⇒ 不执行；即使打开，若当前 JVM 没有 attach 提供者
 * （Android/FCL 的部分运行时）会抛异常并被捕获、只留一条日志（绝不因此影响启动）。
 */
public final class SelfAttach {

    /** 【#7 · 2026-10-22】本进程是否已经试过（attach 能力是**进程级事实**，失败重试没有意义）。 */
    private static volatile boolean TRIED;
    /** 结论（成功/不可用原因）：只留一条，供自检行读。 */
    private static volatile String VERDICT = null;

    /** 自检行用：本进程的 attach 结论。 */
    public static String verdict() {
        return VERDICT == null ? "未尝试" : VERDICT;
    }

    public static void install(AgentConfig cfg) {
        // 【#7】只试一次：实机每局都会打一条「未执行/不可用：ClassNotFoundException VirtualMachine」
        //   （Android/FCL 运行时没有 attach 提供者）。这是**环境事实**，不是每轮可恢复的错误 ⇒
        //   第二次起直接返回，别再白试、别再白刷日志。
        if (TRIED) {
            return;
        }
        try {
            if (cfg == null || !cfg.selfAttach) {
                VERDICT = "关闭（selfAttach=false）";
                return;
            }
            String pid = pid();
            String jar = ownJar();
            AgentLog.info("[修291 自attach] 尝试 attach 自身：pid=" + pid + " jar=" + jar);
            Class<?> vmC = Class.forName("com.sun.tools.attach.VirtualMachine");
            Object vm = vmC.getMethod("attach", String.class).invoke(null, pid);
            try {
                vmC.getMethod("loadAgent", String.class).invoke(vm, jar);
                VERDICT = "成功（再挂通道已打通）";
                AgentLog.info("[修291 自attach] loadAgent 成功（再挂通道已打通）");
            } finally {
                try {
                    vmC.getMethod("detach").invoke(vm);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            VERDICT = "不可用（本进程不再重试）：" + t;
            AgentLog.info("[修291 自attach] 未执行/不可用：" + t + " ⇒ 本进程不再重试（attach 能力是进程级事实）");
        } finally {
            TRIED = true;
        }
    }

    private static String pid() {
        try {
            String n = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
            int a = n.indexOf('@');
            return a > 0 ? n.substring(0, a) : n;
        } catch (Throwable t) {
            return "-1";
        }
    }

    private static String ownJar() {
        try {
            CodeSource cs = SelfAttach.class.getProtectionDomain().getCodeSource();
            return cs != null && cs.getLocation() != null
                    ? new File(cs.getLocation().toURI()).getPath() : "?";
        } catch (Throwable t) {
            return "?";
        }
    }

    private SelfAttach() {
    }
}