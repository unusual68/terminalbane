package com.terminalbane.agent;

/**
 * 离线核对：用设备当前配置装载后，`cfg.callFixes` 里到底有哪些规则（按家族分组打印）。
 * 用途：回答"文件护卫 / 线程池守卫 / 仪器面封锁 / 远程装载 / 类定义封锁 / 能拦则拦 / 军火库哑火"是否真的进了规则表，
 *       以及它们分别由哪个键控制。
 */
public class TestRuleDump {

    private static final String[][] FAMILIES = {
            {"文件护卫", "java/nio/file/Files"},
            {"线程池守卫", "Executors"},
            {"线程池守卫(ForkJoin)", "ForkJoinPool"},
            {"仪器面封锁", "Instrumentation"},
            {"远程装载", "URLClassLoader"},
            {"类定义封锁", "defineClass"},
            {"能拦则拦(MH/隐藏类)", "MethodHandles"},
            {"军火库哑火", "WzzNative"},
            {"命令解锁", "CommandEvent"},
            {"白闪抑制", "ScreenFlash"},
    };

    public static void main(String[] args) throws Exception {
        String tmp = System.getProperty("tb.ledgerDir", "/tmp/tb-state");
        System.setProperty("tb.ledgerDir", tmp);
        System.setProperty("tb.stateDir", System.getProperty("tb.stateDir", tmp));
        new java.io.File(tmp).mkdirs();
        AgentConfig cfg = AgentConfig.load(args[0]);
        System.out.println("callFixes 总数 = " + cfg.callFixes.size());
        System.out.println("interfereRules = " + cfg.interfereRules + "｜reflectGuard=" + cfg.reflectGuard
                + "｜fileGuard=" + cfg.fileGuard + "｜instrGuard=" + cfg.instrGuard
                + "｜defineGuard=" + cfg.defineGuard + "｜poolGuard=" + cfg.poolGuard);
        for (String[] fam : FAMILIES) {
            int n = 0;
            StringBuilder sample = new StringBuilder();
            for (CallFix fx : cfg.callFixes) {
                String all = (fx.ownerPattern + "|" + fx.methodPattern + "|" + fx.descPattern + "|" + fx.newOwner)
                        .toLowerCase(java.util.Locale.ROOT);
                if (all.contains(fam[1].toLowerCase(java.util.Locale.ROOT))) {
                    n++;
                    if (sample.length() < 300) {
                        sample.append('[').append(fx.ownerPattern).append('#').append(fx.methodPattern)
                                .append(fx.neuter ? " →哑火" : (" →" + fx.newOwner + "." + fx.newMethod)).append("] ");
                    }
                }
            }
            System.out.printf("%-22s 规则数=%-4d %s%n", fam[0], n, n == 0 ? "（未注册 ⇒ 该块没生效）" : sample);
        }
    }
}
