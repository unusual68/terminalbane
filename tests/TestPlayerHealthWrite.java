package com.terminalbane.core;

/**
 * 【CR85e】HMB 写血「方向性放行」的纯离线测试（不依赖 MC / 不碰取证目录）。
 *
 * <p>钉住的语义（评审要求）：{@code hmbAttackCompat} 只买到<b>往上写血量</b>这一种权限；
 * 伪装成 HMB 的类写 {@code setHealth(0)} 必须被拦 —— 这条以前是"包名前缀对得上就全放"。
 */
public final class TestPlayerHealthWrite {

    private static int ok;
    private static int fail;

    private TestPlayerHealthWrite() {
    }

    private static void check(String name, boolean cond) {
        if (cond) {
            ok++;
        } else {
            fail++;
            System.out.println("  ❌ " + name);
        }
    }

    private static boolean allow(boolean compat, String caller, float cur, float req) {
        return PlayerHealthWrite.decide(compat, caller, cur, req)
                == PlayerHealthWrite.Verdict.ALLOW;
    }

    public static void main(String[] args) {
        // ① 兼容关：HMB 也不放（与原行为一致：兼容开关是唯一入口）
        check("compat=false 时 HMB 抬血也不放", !allow(false, "com.hnhn.hmb.Sword", 10f, 20f));

        // ② 兼容开 + HMB 抬血 ⇒ 放行（对手的"效果/回血"要看得到）
        check("HMB 抬血放行", allow(true, "com.hnhn.hmb.Sword#hit", 10f, 20f));
        check("HMB 持平放行", allow(true, "com.hnhn.hmb.Sword#hit", 20f, 20f));

        // ③ 兼容开 + HMB 往下写 ⇒ 拦（这是伤害/处决，必须走原版 hurt 链）
        check("HMB 写 0 被拦（伪装类秒杀）", !allow(true, "com.hnhn.hmb.evil.Kill", 20f, 0f));
        check("HMB 往下写被拦", !allow(true, "com.hnhn.hmb.Sword", 20f, 19.999f));

        // ④ 非 HMB 命名空间：抬血也拦（"它家"不沾光）
        check("第三方非 HMB 抬血被拦", !allow(true, "com.example.Cheat", 10f, 99f));

        // ⑤ 调用者未知：拦（不因为"说不清"就放行）
        check("caller=null 被拦", !allow(true, null, 10f, 20f));
        check("caller 空串被拦", !allow(true, "", 10f, 20f));

        // ⑥ 坏值：NaN/Inf 一律拦；当前值已坏时允许写成合法值（那是修，不是杀）
        check("NaN 被拦", !allow(true, "com.hnhn.hmb.X", 20f, Float.NaN));
        check("+Inf 被拦", !allow(true, "com.hnhn.hmb.X", 20f, Float.POSITIVE_INFINITY));
        check("当前 NaN + 合法值放行", allow(true, "com.hnhn.hmb.X", Float.NaN, 20f));

        // ⑦ 前缀是"命名空间"不是"子串"：com.hnhn.hmbX 不算
        check("前缀必须是 com.hnhn.hmb.", !allow(true, "com.hnhn.hmbX.Evil", 10f, 20f));

        // ⑧ 归因文本可读（台账/告警直接用）
        String d = PlayerHealthWrite.describe(PlayerHealthWrite.Verdict.BLOCK,
                "com.hnhn.hmb.evil.Kill", 20f, 0f);
        check("归因文本含拦截与调用者", d.contains("拦截") && d.contains("com.hnhn.hmb.evil.Kill"));

        System.out.println(fail == 0
                ? "== HMB 写血方向性放行：通过（" + ok + " 项）=="
                : "== HMB 写血方向性放行：失败 " + fail + " 项 ==");
        if (fail != 0) {
            System.exit(1);
        }
    }
}
