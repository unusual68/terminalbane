package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;

/** 【接手轮 · 2026-10-17】钉死"前缀键名"：agent **只读 `extraPrefixes`**。
 *  事故：把 `prefixes=yukari,FantasyBoundary` 写进配置 ⇒ 本局日志 `前缀数=0` ⇒ 整两轮白改。 */
public class TestExtraPrefixesKey {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String what, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("  PASS " + what); }
        else { fail++; System.out.println("  FAIL " + what + " :: " + detail); }
    }

    public static void main(String[] args) throws Exception {
        // ① 正确键：extraPrefixes
        File good = File.createTempFile("tb-cfg-good", ".properties");
        good.deleteOnExit();
        try (FileWriter w = new FileWriter(good)) {
            w.write("enabled=true\nextraPrefixes=yukari,FantasyBoundary\n");
        }
        AgentConfig c1 = AgentConfig.load(good.getAbsolutePath());
        check("extraPrefixes 能被解析成 2 个前缀",
                c1.prefixes.contains("yukari") && c1.prefixes.contains("FantasyBoundary"),
                "prefixes=" + c1.prefixes);

        // ② 反面对照：错误键 prefixes= ⇒ 解析不到（这正是 2026-10-17 那两轮白改的原因）
        File bad = File.createTempFile("tb-cfg-bad", ".properties");
        bad.deleteOnExit();
        try (FileWriter w = new FileWriter(bad)) {
            w.write("enabled=true\nprefixes=yukari,FantasyBoundary\n");
        }
        AgentConfig c2 = AgentConfig.load(bad.getAbsolutePath());
        check("★反面对照★：只写 prefixes= 不会被解析（键名写错就静默无效）",
                !c2.prefixes.contains("FantasyBoundary"),
                "prefixes=" + c2.prefixes);

        System.out.println("== 前缀键名：通过 " + pass + " / 失败 " + fail + " ==");
        System.exit(fail == 0 ? 0 : 1);
    }
}
