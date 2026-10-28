package tbtest;

import com.terminalbane.agent.Integrity;
import java.util.zip.*;

/**
 * 【修632 离线回归】agent 侧自我基线必须用**语义等价**，不能用字节逐字比对。
 *
 * <p>病根：修629 只把 mod 侧 selfBaseline 换成语义等价，agent 侧 BanePipeline:341
 * 仍在用 Integrity.sameAsJar（字节逐字）⇒ agent 自己的类每局仍被误判 1~2 次，
 * 实测 selfBaselineFixes 从 3 降到 2 就卡住不动了。
 *
 * <p>本测试用**真实 agent jar** 验证：
 * <ol>
 *   <li>jar 里每个类与自身语义等价（不能自相矛盾）；</li>
 *   <li>同一类的不同字节副本语义等价（副本是真实会遇到的形态）；</li>
 *   <li>结构指纹对全部类都能解析（不出现 null）；</li>
 *   <li>真差异必须被判出（不能为了不误报而永远返回 true）。</li>
 * </ol>
 */
public final class TestAgentSelfBaseline {

    public static void main(String[] args) throws Exception {
        String jar = System.getProperty("tb.agent.jar", "/root/dshamc/out/terminalbane-agent.jar");
        java.io.File f = new java.io.File(jar);
        if (!f.isFile()) {
            throw new IllegalStateException("找不到 agent jar：" + jar);
        }
        int n = 0;
        ZipFile z = new ZipFile(f);
        try {
            java.util.Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (!e.getName().endsWith(".class")) {
                    continue;
                }
                byte[] b = z.getInputStream(e).readAllBytes();
                n++;
                // 1) 自反
                if (!Integrity.semanticallySame(b, b)) {
                    throw new AssertionError("自反失败：" + e.getName());
                }
                // 2) 副本等价
                if (!Integrity.semanticallySame(b, b.clone())) {
                    throw new AssertionError("副本被判不等价：" + e.getName());
                }
                // 3) 指纹必须能解析（null = 解析失败，会让判据永远放行）
                if (Integrity.structureOf(b) == null) {
                    throw new AssertionError("结构指纹解析失败：" + e.getName());
                }
            }
        } finally {
            z.close();
        }

        if (n < 100) {
            throw new AssertionError("只扫到 " + n + " 个类，jar 可能不完整");
        }

        // 4) 真差异必须判出：拿两个不同的类比，必须不等价
        ZipFile z2 = new ZipFile(f);
        byte[] a;
        byte[] c;
        try {
            a = z2.getInputStream(z2.getEntry("com/terminalbane/agent/Integrity.class")).readAllBytes();
            c = z2.getInputStream(z2.getEntry("com/terminalbane/agent/AgentLog.class")).readAllBytes();
        } finally {
            z2.close();
        }
        if (Integrity.semanticallySame(a, c)) {
            throw new AssertionError("两个不同的类被判等价（判据失效，真攻击会漏过）");
        }

        System.out.println("PASS TestAgentSelfBaseline：agent jar " + n + " 个类语义自洽，真差异可判出");
    }
}
