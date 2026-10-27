package com.terminalbane.client;

import java.lang.reflect.Method;

/**
 * 【CR88n · 2026-10-27】档位块清理回归：切档位不再往配置文件里堆重复键。
 *
 * <h3>为什么要有这个测试</h3>
 * 实机事故（10-27 自检 ⑰ 抓到）：设备上 {@code terminalbane-agent.properties} 里
 * {@code safeMode} 出现 **7 次**（第 320/325/336/349/361/374/386 行），
 * 因为 {@code Presets.writeAgentKeys} 每切一次档位就**只追加**一整套键、旧块从不清理。
 * 后果：Java Properties 后写覆盖先写 ⇒ 前 6 块是噪声；用户手改很容易改到早先那块 ⇒「改了却无效」。
 *
 * <h3>测什么</h3>
 * <ol>
 *   <li>多块档位块 + 手写键混排 ⇒ 档位块**全删**、手写键**一个不少**；</li>
 *   <li>清理后**不再有**重复键；</li>
 *   <li>最后一块没有结尾空行（真实文件的常见形态）也能删掉；</li>
 *   <li>幂等：对已清理的文本再跑一次，结果不变。</li>
 * </ol>
 */
public class TestPresetBlocks {

    public static void main(String[] args) throws Exception {
        Method strip = Class.forName("com.terminalbane.client.Presets")
                .getDeclaredMethod("stripPresetBlocks", String.class);
        strip.setAccessible(true);

        String input = "# 头注释（手写，必须保留）\n"
                + "enabled=true\n"
                + "safeMode=false\n"
                + "\n"
                + "# ==== 档位 conservative（由 mod 界面写入 2026-10-26 21:19）====\n"
                + "safeMode=false\n"
                + "behaviorSeal=false\n"
                + "fingerprintSeal=false\n"
                + "\n"
                + "# ==== 档位 standard（由 mod 界面写入 2026-10-26 21:20）====\n"
                + "safeMode=false\n"
                + "behaviorSeal=true\n"
                + "fingerprintSeal=true\n"
                + "\n"
                + "# 中间的手写键（必须保留）\n"
                + "opponentTokens=FantasyBoundary\n"
                + "\n"
                + "# ==== 档位 aggressive（由 mod 界面写入 2026-10-26 21:20）====\n"
                + "safeMode=false\n"
                + "behaviorSeal=true\n"
                + "onlyDrillScope=false\n";

        String out = (String) strip.invoke(null, input);

        boolean noPresetHead = !out.contains("# ==== 档位 ");
        boolean keepHeader = out.contains("# 头注释（手写，必须保留）");
        boolean keepEnabled = out.contains("enabled=true");
        boolean keepMidHand = out.contains("opponentTokens=FantasyBoundary");
        boolean keepSafeModeLine = out.contains("safeMode=false");

        // 重复键检查（只数非注释行的 key=）
        java.util.Map<String, Integer> seen = new java.util.HashMap<String, Integer>();
        for (String ln : out.split("\n")) {
            String t = ln.trim();
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            int e = t.indexOf('=');
            if (e > 0) {
                String k = t.substring(0, e).trim();
                seen.put(k, seen.containsKey(k) ? seen.get(k) + 1 : 1);
            }
        }
        java.util.List<String> dups = new java.util.ArrayList<String>();
        for (java.util.Map.Entry<String, Integer> en : seen.entrySet()) {
            if (en.getValue() > 1) {
                dups.add(en.getKey() + "x" + en.getValue());
            }
        }

        String again = (String) strip.invoke(null, out);
        boolean idempotent = again.equals(out);

        System.out.println("档位块已清=" + noPresetHead
                + " 头注释保留=" + keepHeader
                + " enabled保留=" + keepEnabled
                + " 中间手写保留=" + keepMidHand
                + " 原始safeMode保留=" + keepSafeModeLine
                + " 重复键=" + (dups.isEmpty() ? "无" : dups)
                + " 幂等=" + idempotent);

        if (!noPresetHead || !keepHeader || !keepEnabled || !keepMidHand || !keepSafeModeLine
                || !dups.isEmpty() || !idempotent) {
            System.out.println("FAIL: 档位块清理不正确");
            System.out.println("--- 清理后 ---");
            System.out.println(out);
            System.exit(1);
        }
        System.out.println("PASS: 档位块清理（旧块全删 / 手写键不动 / 无重复键 / 幂等）");
    }
}
