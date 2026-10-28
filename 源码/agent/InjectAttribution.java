package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修386 · 红队第十二轮 W41】注入归因台账（谁改的原版类？）。
 *
 * <p><b>为什么</b>：本局补课写的是「新扫到 0 个原版类，其中『真带第三方注入』候选 **17** 个，
 * 本轮 retransform 17（其中被改写 9）」——**只有数字，没有名字**。可红队推演已经证明：
 * 场上至少三方都在改原版（永爱 `ForeverTransformer`/`EntitySystem`族、super-steve、以及对手
 * `MadnessEntitiesFixTransformer` 甚至**专改其它 mod 的 `&lt;clinit&gt;`**）。
 * 没有名字 ⇒ 无法判断“这 17 个到底是谁改的”，也就无法定向反制。
 *
 * <p><b>刀法（只写不拦）</b>：补课每轮把**命中类名 + 注入者线索**追加到
 * {@code terminalbane-injection-attribution.log}（带轮次与时间戳）。注入者线索来自我们已有的
 * 结构判据（类名/常量池里出现的第三方包前缀）——本类只负责**留痕**，不做任何改写。
 */
public final class InjectAttribution {

    private static final String FILE = "terminalbane-injection-attribution.log";
    private static final AtomicLong ROWS = new AtomicLong();
    private static volatile String lastNote = "";

    /** 【修428】transformer 名单快照（我方/总数/历史最低/掉线次数）。 */
    private static final AtomicLong XF_CHECKS = new AtomicLong();
    private static final AtomicLong XF_LOST = new AtomicLong();
    /** 【修428b】名单读不到的次数（本环境已知缺陷：修273 名录也常年 0 个）。 */
    private static final AtomicLong XF_UNSURE = new AtomicLong();
    private static volatile int xfOurs = -1;
    private static volatile int xfTotal = -1;
    private static volatile int xfOursMin = Integer.MAX_VALUE;

    private InjectAttribution() {
    }

    /** 记一行（className=被注入的原版类；hint=注入者线索/第三方包名，可为空）。 */
    public static void note(long roundNo, String className, String hint) {
        try {
            long n = ROWS.incrementAndGet();
            lastNote = className;
            if (n > 4000L) {
                return; // 硬上限：绝不让台账本身把存储写爆
            }
            File f = StateDir.file(FILE);
            PrintWriter w = new PrintWriter(new FileWriter(f, true));
            try {
                w.println(new SimpleDateFormat("MM-dd HH:mm:ss").format(new Date())
                        + " | round=" + roundNo
                        + " | class=" + className
                        + (hint == null || hint.isEmpty() ? "" : " | 线索=" + hint));
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修428 · W41 扩展】把「我方 transformer 在 Instrumentation 名单里的数量」记进台账。
     * <p>判据结构性、不点名任何 mod：**我方 transformer 从名单里消失**这一事实本身就够定罪
     * （对手的 removeTransformer 会留下这个指纹）；连续出现时按节流告警。
     */
    public static void noteTransformerCount(Instrumentation inst) {
        try {
            int[] c = TransformerEvictor.count(inst);
            if (c == null || c.length < 2) {
                return;
            }
            xfTotal = c[0];
            xfOurs = c[1];
            if (c[1] < xfOursMin) {
                xfOursMin = c[1];
            }
            XF_CHECKS.incrementAndGet();
            // 【修428b】本环境的反射路径**读不到** transformer 名单（历史每局均 total=0）
            //   ⇒「总数=0」判「未定」，不告警（否则每局都误报「被摘除」）。
            //   只有「读到了名单（total>0）但我方不在其中」才是真信号。
            if (c[0] <= 0) {
                XF_UNSURE.incrementAndGet();
                return;
            }
            if (c[1] <= 0) {
                long k = XF_LOST.incrementAndGet();
                AgentLog.throttled("xf-lost",
                        "[修428 台账] 我方 transformer 已不在 Instrumentation 名单里（第 " + k
                                + " 次｜名单总数=" + c[0] + "）⇒ 疑被 removeTransformer 摘除");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修428】transformer 名单一行摘要（进 stats；mod 侧也反射读它）。 */
    public static String transformerLine() {
        if (xfOurs < 0 || xfTotal <= 0) {
            // 【修630】「未定」必须带**原因**（项目地图 R18：只知道未定 30 次、不知道抛什么，永远定不了因）。
            //   现在把 mTransformerList 的运行时形态一并打出来：
            //   null=字段名对不上 / java.lang.Object[]=读到了但没收 / 其它=形态不认识的类名。
            String shape = TransformerEvictor.listShape();
            return "transformer=未定（名单读不到⇒不装懂｜查 " + XF_CHECKS.get()
                    + " 次｜未定 " + XF_UNSURE.get() + " 次｜形态=" + (shape.isEmpty() ? "未采样" : shape) + "）";
        }
        return "transformer=我方" + xfOurs + "/共" + xfTotal + "（最低 " + xfOursMin
                + "｜查 " + XF_CHECKS.get() + " 次｜掉线 " + XF_LOST.get() + " 次）";
    }

    /** 摘要行（进 agent 统计）。 */
    public static String summaryLine() {
        try {
            long n = ROWS.get();
            if (n == 0L) {
                return "注入归因=0｜" + transformerLine();
            }
            return "注入归因=" + n + "行（最近：" + lastNote + "）｜" + transformerLine();
        } catch (Throwable t) {
            return "注入归因=?";
        }
    }
}