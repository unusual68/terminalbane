package com.terminalbane.agent;
import java.security.*;
import java.security.cert.Certificate;
/** 【修626-BC】回归：① 永不触碰名单必须挡住 NightConfig（本次崩溃元凶）；② 正常封印不能被误伤。 */
public class TestNeverTouch {
    public static void main(String[] a) throws Exception {
        String srgJar = a[0];
        byte[] cow = TestWardSealHelper.read(srgJar, "net/minecraft/world/entity/animal/Cow.class");
        byte[] injected = TestWardSealHelper.addHandler(cow);      // 注入 yukari$xxx handler
        ProtectionDomain pd = new ProtectionDomain(
                new CodeSource(new java.net.URL("file:///data/app/base.apk"), (Certificate[]) null), null);

        // ── A：元凶类（NightConfig）⇒ 期望"一个字节都不改"
        AgentConfig cfgA = new AgentConfig(); cfgA.enabled = true; cfgA.sealMethods.add("yukari$*");
        NeverTouch.load(cfgA);
        byte[] outA = new BaneTransformer(cfgA).transform(null,
                "com/electronwill/nightconfig/core/file/WriteAsyncFileConfig", null, pd, injected);
        java.util.List<String> sealedA = BytecodeEditor.takeSealed626();

        // ── B：对照（原版 Cow）⇒ 期望照常封印
        AgentConfig cfgB = new AgentConfig(); cfgB.enabled = true; cfgB.sealMethods.add("yukari$*");
        NeverTouch.load(cfgB);
        byte[] outB = new BaneTransformer(cfgB).transform(null,
                "net/minecraft/world/entity/animal/Cow", null, pd, injected);
        java.util.List<String> sealedB = BytecodeEditor.takeSealed626();

        System.out.println("A 铁律挡下 NightConfig（期望 true）：" + (outA == null) + "，封印记录=" + sealedA);
        System.out.println("B 对照 Cow 仍被封印（期望 true）：" + (outB != null && outB != injected) + "，封印记录=" + sealedB);
        boolean pass = outA == null && outB != null && outB != injected;
        System.out.println(pass ? "== 回归通过 ==" : "== 回归失败 ==");
    }
}
