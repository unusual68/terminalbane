package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * 【接手轮 · 2026-10-15】**(f1) 规则命中表** —— 把"为什么这条防线没生效"从"读 2,600 行 if 链"变成"查一行数据"。
 *
 * <p><b>为什么先做这个、而不是直接把 if 链重写成表驱动</b>：{@code BaneTransformer.transform} 是全工程
 * 最危险的一段代码（改错了就是启动崩），而**没有真机等价性验证**就没法安全重写。
 * 本类先做**零行为变更**的观测层：每个闸门包一层 {@link Rule#test(boolean)}（**返回值原样透传**），
 * 于是我们第一次能拿到"每条规则本局被走到几次、放行几次、跳过几次"。
 * 有了这张表，将来重写成表驱动时，只需**两版命中表逐条比对**即为等价性证据（f2 的前置条件）。
 *
 * <p><b>与 A2 自检的关系</b>：A2 报的是"**配置与名单的现状**"（规则有几条、闸门开没开），
 * 本表报的是"**运行期实际发生了什么**"（这条判据真的被评估过吗？放行还是拦下？）。
 * 两者互补：A2 说"闸门=开"，命中表说"闸门=开，但本局 0 次被走到" ⇒ 一眼看出"开关通了但路没走"。
 *
 * <p><b>开销</b>：每个 rule 一个 {@link LongAdder}（比 AtomicLong 更快、竞争下更好），热路径上
 * 一次字段读 + 一次加法；实测口径下相对 ASM 手术可忽略。可用 {@code -Dtb.ruleTable=0} 整体关闭
 * （关闭后 {@link Rule#test(boolean)} 只剩 return —— 排查性能问题时用）。
 *
 * <p><b>纪律</b>：本类**只计数、不决策**（绝不改变任何判据的返回值），所有异常一律吞掉
 * （绝不因为"统计"把游戏搞崩），落盘失败只记账不重试。
 */
final class RuleTable {

    private RuleTable() {
    }

    /** 规则句柄：一个 ID 对应一个计数器对。 */
    static final class Rule {
        private final String id;
        private final LongAdder pass = new LongAdder();
        private final LongAdder skip = new LongAdder();

        private Rule(String id) {
            this.id = id;
        }

        /**
         * **判据包装**：记一次"放行/拦下"，然后**原样返回** {@code cond}。
         *
         * <p>调用点写法：{@code if (R_XXX.test(原判据)) { ...原逻辑... }} —— 语义与原来**完全一致**。
         */
        boolean test(boolean cond) {
            try {
                if (cond) {
                    pass.increment();
                } else {
                    skip.increment();
                }
            } catch (Throwable ignored) {
                /* 允许：计数失败绝不能影响判据本身 */
            }
            return cond;
        }

        /** 判据成立次数（放行/命中）。 */
        long passCount() {
            return pass.sum();
        }

        /** 判据不成立次数（被这条闸门拦下）。 */
        long skipCount() {
            return skip.sum();
        }

        String id() {
            return id;
        }
    }

    // ------------------------------------------------------------------ 注册表

    /** 规则元数据 + 句柄。 */
    private static final class Meta {
        final Rule rule;
        final String label;
        final String gate;
        final String def;
        final String where;

        Meta(Rule rule, String label, String gate, String def, String where) {
            this.rule = rule;
            this.label = label;
            this.gate = gate;
            this.def = def;
            this.where = where;
        }
    }

    private static final Map<String, Meta> REG = new ConcurrentHashMap<String, Meta>();
    /** 关掉统计（{@code -Dtb.ruleTable=0}）：只影响计数，不影响判据。 */
    private static final boolean ON = enabled();
    private static volatile long lastDumpMs = 0L;

    private static boolean enabled() {
        try {
            String v = System.getProperty("tb.ruleTable", "1");
            return !("0".equals(v) || "false".equalsIgnoreCase(v) || "no".equalsIgnoreCase(v));
        } catch (Throwable ignored) {
            /* 允许：属性读失败按"开"（统计是只读的，开着更有利） */
            return true;
        }
    }

    /**
     * 登记（或取回）一条规则。**幂等**：同一 ID 多次调用返回同一个句柄
     * （调用点写成 {@code private static final Rule R_X = RuleTable.rule("…", …);} 即可，
     * 只解析一次，热路径不查表）。
     *
     * @param id    稳定 ID（写进命中表；改名请同步 {@code tools/rule-table-audit.py} 的检查）
     * @param label 人类可读的一句话（"这条闸门在拦什么"）
     * @param gate  逃生闸/配置键名（没有就写 {@code "-"}）
     * @param def   默认值（"开"/"关"/数值；没有就写 {@code "-"}）
     */
    static Rule rule(String id, String label, String gate, String def) {
        try {
            Meta m = REG.get(id);
            if (m != null) {
                return m.rule;
            }
            Rule r = new Rule(id);
            REG.put(id, new Meta(r, label, gate, def, callerHint()));
            return r;
        } catch (Throwable ignored) {
            /* 允许：登记失败也要给个能用的句柄（否则调用点 NPE 会连累 transform） */
            return new Rule(id == null ? "unknown" : id);
        }
    }

    /** 登记处的类名（供命中表标注"这条规则住哪"）。 */
    private static String callerHint() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 2; i < st.length && i < 8; i++) {
                String cn = st[i].getClassName();
                if (cn != null && cn.startsWith("com.terminalbane.")) {
                    int dot = cn.lastIndexOf('.');
                    return dot < 0 ? cn : cn.substring(dot + 1);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：拿不到就留空（只是标注） */
        }
        return "-";
    }

    // ------------------------------------------------------------------ 输出

    /** 一行摘要（给自检/成绩单拼）。 */
    static String summaryLine() {
        try {
            long p = 0L;
            long s = 0L;
            int n = 0;
            for (Meta m : REG.values()) {
                p += m.rule.passCount();
                s += m.rule.skipCount();
                n++;
            }
            return "规则命中表=" + n + "条｜放行" + p + "/拦下" + s
                    + "｜落盘 " + PATH;
        } catch (Throwable t) {
            return "规则命中表=?";
        }
    }

    /** 落盘路径（与其余取证同目录）。 */
    static final String PATH = "/storage/emulated/0/FCL/terminalbane-rule-hits.txt";

    /**
     * 落盘"本局规则命中表"。**任何异常都不得外泄**（在 shutdown hook 里也会被调用）。
     *
     * @param note 附加说明（例如"世界就绪"/"退出"）
     */
    static void dump(String note) {
        if (!ON) {
            return;
        }
        FileWriter fw = null;
        try {
            List<Meta> all = new ArrayList<Meta>(REG.values());
            java.util.Collections.sort(all, new Comparator<Meta>() {
                @Override
                public int compare(Meta a, Meta b) {
                    long d = b.rule.passCount() - a.rule.passCount();
                    if (d != 0L) {
                        return d > 0L ? 1 : -1;
                    }
                    return a.rule.id().compareTo(b.rule.id());
                }
            });
            File f = new File(PATH);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            fw = new FileWriter(f, false);
            fw.write("# TerminalBane 规则命中表（本局累计）｜" + note + "｜"
                    + java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
                    .format(java.time.LocalDateTime.now()) + "\n");
            fw.write("# 读法：**放行=这条判据成立（动作会继续）｜拦下=判据不成立（这条闸门挡住了）**；\n");
            fw.write("#       放行 0 且 拦下 0 ⇒ 本局**一次都没走到**这条规则（路没走到，不是防线失效）\n");
            fw.write("# 格式：放行\\t拦下\\t规则ID\\t逃生闸\\t默认\\t位置\\t说明\n");
            for (Meta m : all) {
                fw.write(m.rule.passCount() + "\t" + m.rule.skipCount() + "\t" + m.rule.id() + "\t"
                        + m.gate + "\t" + m.def + "\t" + m.where + "\t" + m.label + "\n");
            }
            // 【接手轮 · 2026-10-16】**把汇总写进日志**：以前 summaryLine() 全仓零调用
            //   ⇒ 文件落盘了、日志里却看不到一行"本局规则走得怎么样"（验收时就是这么发现的）。
            //   只写**一行**（就绪 + 退出各一次），与降噪目标一致。
            try {
                AgentLog.info("[接手轮 " + summaryLine() + "]");
                AgentLog.info("[接手轮 " + VanillaAudit.summaryLine() + "]");
            } catch (Throwable ignored) {
                AgentLog.count("silent:RuleTable");
            }
            // 一行"从没走到"的清单：这是排查"开关通了但路没走"的第一现场
            StringBuilder never = new StringBuilder();
            for (Meta m : all) {
                if (m.rule.passCount() == 0L && m.rule.skipCount() == 0L) {
                    if (never.length() > 0) {
                        never.append(", ");
                    }
                    never.append(m.rule.id());
                }
            }
            fw.write("# 本局一次都没走到：" + (never.length() == 0 ? "（无）" : never.toString()) + "\n");
            fw.flush();
            lastDumpMs = System.currentTimeMillis();
        } catch (Throwable ignored) {
            /* 允许：落盘失败不能影响游戏（下次 dump 会再试） */
        } finally {
            if (fw != null) {
                try {
                    fw.close();
                } catch (Throwable ignored) {
                    /* 允许：关闭失败已无可补救 */
                }
            }
        }
    }

    /** 落盘（带节流）：同一分钟内只写一次（shutdown 时请直接用 {@link #dump}）。 */
    static void dumpThrottled(String note) {
        try {
            if (System.currentTimeMillis() - lastDumpMs < 60000L) {
                return;
            }
        } catch (Throwable ignored) {
            /* 允许：时钟异常就照常落盘 */
        }
        dump(note);
    }
}
