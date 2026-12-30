package com.terminalbane.agent;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Properties;

/**
 * 【修459 · 取长补短之二：总档位 / 降级矩阵（通用做法的八开关体系）】。
 *
 * <p>对手的 {@code GuardTransformer} 用**一组总开关**（allreturn / wrapall / mixinstrip / reflectstrip /
 * threadint / totalint / megaint / cutagent）把"力度"收拢成几个可切换的档；我们此前是**几十个散开关**，
 * 战场上想"一键变强硬/一键锁死"几乎做不到。
 *
 * <p>档位（写在 {@code terminalbane-agent.properties} 的 {@code counterLevel}）：
 * <ul>
 *   <li>{@code 0} 观测：只记账，不出手（诊断用）；</li>
 *   <li>{@code 1} 常规：按各自开关走；</li>
 *   <li>{@code 2} 强硬（<b>默认</b>）：允许中性化"第三方 transformer"（见 {@link Neutralizer}）；</li>
 *   <li>{@code 3} 锁死：启动即**立刻**全量中性化一次，并把巡检周期缩短（更强硬）。</li>
 * </ul>
 * 纪律：本类只读配置、只提供判据；具体动作由各链自己按 {@link #atLeast(int)} 决定。
 */
public final class CounterLevel {

    public static final int OBSERVE = 0;
    public static final int NORMAL = 1;
    public static final int HARD = 2;
    public static final int LOCK = 3;

    private static volatile int level = -1;

    private CounterLevel() {
    }

    /** 当前档位（首次调用时从 agent 配置读）。 */
    public static int level() {
        if (level < 0) {
            load();
        }
        return level;
    }

    /** 重新读配置（配置改了就调它）。 */
    public static void refresh() {
        level = -1;
        load();
    }

    private static synchronized void load() {
        int v = HARD;
        try {
            // 【20261224】测试/临时覆盖：-Dtb.counterLevel=2。默认仍读 agent 属性文件，
            //   不改变实机语义（启动参数只有用户/测试才能设）。
            String ov = System.getProperty("tb.counterLevel");
            if (ov != null && ov.trim().length() > 0) {
                v = Integer.parseInt(ov.trim());
            } else {
                File f = new File(AgentConfig.DEFAULT_CONFIG);
                if (f.isFile()) {
                    Properties p = new Properties();
                    InputStream in = new FileInputStream(f);
                    try {
                        p.load(in);
                    } finally {
                        in.close();
                    }
                    String s = p.getProperty("counterLevel");
                    if (s != null) {
                        v = Integer.parseInt(s.trim());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (v < OBSERVE || v > LOCK) {
            v = HARD;
        }
        level = v;
        AgentLog.info("[修459 总档位] counterLevel=" + v + "（" + nameOf(v) + "）"
                + "｜中性化=" + (v >= HARD) + "｜立即全量中性化=" + (v >= LOCK));
    }

    public static boolean atLeast(int n) {
        return level() >= n;
    }

    public static String nameOf(int v) {
        switch (v) {
            case OBSERVE:
                return "观测";
            case NORMAL:
                return "常规";
            case LOCK:
                return "锁死";
            case HARD:
            default:
                return "强硬";
        }
    }

    public static String name() {
        return nameOf(level());
    }

    /** 自证行片段。 */
    public static String line() {
        return "总档位=" + name() + "(" + level() + ")";
    }
}