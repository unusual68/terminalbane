package com.terminalbane.agent;

/**
 * 【审查修复 P1-03b】agent 初始化状态机。
 *
 * <p>原实现用“三字段非空”判幂等：非原子；上一版加了 CAS，但失败不回滚 ⇒ 异常后本进程永久“已初始化”。
 * 这里用 RUNNING/DONE/STAGE 三件套：
 * <ul>
 *   <li>RUNNING：CAS 抢锁，防并发重复注册；</li>
 *   <li>DONE：只有 {@link TBAgent#startInternal} 正常返回才置位；</li>
 *   <li>STAGE：失败时记录停在哪一步，便于二次 attach 重试与日志定因。</li>
 * </ul>
 */
public final class AgentBoot {

    private static final java.util.concurrent.atomic.AtomicBoolean RUNNING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile boolean done = false;
    private static volatile int stage = 0;

    private AgentBoot() {
    }

    public static void start(String args, java.lang.instrument.Instrumentation inst) {
        if (done) {
            AgentLog.info("[审查修复 P1-03b] 已初始化完成 ⇒ 跳过");
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            AgentLog.info("[审查修复 P1-03b] 另一线程正在初始化 ⇒ 跳过");
            return;
        }
        try {
            TBAgent.startInternal(args, inst);
            stage = 5;
            done = true;
            // 【修1120】启动完成后核对一次"JVM 参数到底生效没有"：12-12 局整局的 -Xmx / -Xlog:gc*
            //   全被当成程序参数丢掉（日志里那句 Completely ignored arguments 就是它），
            //   于是没有 gc.log、堆上限也是默认值 —— 复盘时反复怀疑"是不是 GC 的锅"。
            //   代码改不了启动器配置，但可以让程序每次自己说清楚。
            try {
                JvmArgsAudit.report();
            } catch (Throwable ignored) {
                /* 允许：审计失败不影响启动 */
            }
            // 【修768】APK 对接的旁路：状态快照 / 命令文件 / 告警文件（只读写文件，不碰类定义）。
            try {
                AgentSidecar.start();
            } catch (Throwable ignored) {
                /* 允许：sidecar 起不来不影响 agent 主流程 */
            }
        } catch (Throwable t) {
            AgentLog.error("[审查修复 P1-03b] 初始化失败 @stage=" + stage
                    + "（RUNNING 已释放，可再次 attach 重试；已注册的 transformer 不回滚）", t);
        } finally {
            RUNNING.set(false);
        }
    }

    /** 阶段打点（1 启动 / 2 配置就绪 / 3 注册 transformer / 4 守卫就绪 / 5 完成）。 */
    public static void stage(int n) {
        stage = n;
    }

    /** 自证行片段。 */
    public static String initState() {
        return "initStage=" + stage + " done=" + done;
    }
}
