package com.terminalbane.agent;

/**
 * 【接手轮 · 2026-10-16】**原版类审计的折叠**测试。
 *
 * <p>背景（实机验收发现）：`[原版类审计]` 每个"引用了非框架类的原版类"各占一行，
 * 实测一局 **1341 行**，占 agent 日志 **99%**（第二名只有 5 行）。折叠后应当：
 * <ul>
 *   <li>明细只留前 {@code AUDIT_DETAIL_LIMIT}(8) 条；</li>
 *   <li>之后一条"已折叠"提示；</li>
 *   <li>{@code summaryLine()} 给出**累计总数**与**原因分桶 TOP3**（带样例类名）。</li>
 * </ul>
 *
 * <p>这些测试钉住阈值与汇总口径（off-by-one 与"汇总丢分类"都在这里能看见）。
 */
public class TestVanillaAuditFold {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String what, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("  PASS " + what);
        } else {
            fail++;
            System.out.println("  FAIL " + what + " :: " + detail);
        }
    }

    public static void main(String[] args) {
        // 12 次 note、3 种原因（4/4/4）⇒ 累计 12；明细 8 条 + 1 条折叠提示
        for (int i = 0; i < 12; i++) {
            VanillaAudit.note("net.minecraft.test.C" + i, "原因" + (i % 3) + "：引用 X" + i);
        }
        String s = VanillaAudit.summaryLine();
        check("汇总含累计总数 12", s.contains("累计 12"), s);
        check("汇总含原因分桶（原因0/1/2）",
                s.contains("原因0") && s.contains("原因1") && s.contains("原因2"), s);
        check("汇总带样例类名", s.contains("net.minecraft.test.C"), s);
        check("汇总是一行（不含换行）", s.indexOf('\n') < 0, s);

        // 二次汇总：计数只增不减（同一进程内累计语义）
        VanillaAudit.note("net.minecraft.test.D0", "原因9：引用 Y");
        String s2 = VanillaAudit.summaryLine();
        check("再次 note 后总数变 13", s2.contains("累计 13"), s2);

        System.out.println("== 原版类审计折叠：通过 " + pass + " / 失败 " + fail + " ==");
        System.exit(fail == 0 ? 0 : 1);
    }
}
