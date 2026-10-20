package com.terminalbane.agent;

import java.lang.reflect.Method;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.security.cert.Certificate;

/** 【修626-CS7】诊断：一个 `/mods/` 里的第三方类到底被哪一道门挡在"线程面"之外。 */
public class TestThreadGate {

    public static void main(String[] args) throws Exception {
        BootQuiet.markReady("offline-test");
        String cls = args[2];
        AgentConfig cfg = AgentConfig.load(args[0]);
        cfg.enabled = true;
        ClassLoader app = TestThreadGate.class.getClassLoader();
        ProtectionDomain pd = new ProtectionDomain(new CodeSource(
                new java.net.URL("file:///storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods/x.jar"),
                (Certificate[]) null), null, app, null);

        System.out.println("threadBlock=" + cfg.threadBlock + " threadMark=" + cfg.threadMark
                + " resolveGate=" + cfg.resolveGate + " bridgePrecheck=" + cfg.bridgePrecheck);
        System.out.println("InterventionPolicy.decide = " + InterventionPolicy.decide(cfg, cls, pd).act
                + "｜原因=" + InterventionPolicy.decide(cfg, cls, pd).why);
        System.out.println("isFrameworkClass = " + CallFix.isFrameworkClass(cls)
                + "｜drillCovers = " + cfg.drillCovers(cls));
        System.out.println("HookBridge 可见(app 加载器) = " + (app.getResource("com/terminalbane/core/HookBridge.class") != null)
                + "｜Hooks 可见 = " + (app.getResource("com/terminalbane/agent/Hooks.class") != null));

        BaneTransformer bt = new BaneTransformer(cfg);
        for (String m : new String[]{"codeSourceText", "isLibraryPackage", "hookVisible"}) {
            try {
                Method mm = null;
                for (Method cand : BaneTransformer.class.getDeclaredMethods()) {
                    if (cand.getName().equals(m)) {
                        mm = cand;
                        break;
                    }
                }
                mm.setAccessible(true);
                Object r;
                if (m.equals("codeSourceText")) {
                    r = mm.invoke(bt, pd);
                } else if (m.equals("hookVisible")) {
                    r = mm.invoke(bt, app);
                } else {
                    r = mm.invoke(bt, cls.toLowerCase(java.util.Locale.ROOT));
                }
                System.out.println(m + " = " + r);
            } catch (Throwable t) {
                System.out.println(m + " = <反射失败：" + t + ">");
            }
        }

        byte[] in = TestWardSealHelper.read(args[1], cls + ".class");
        byte[] out = bt.transform(null, cls, null, pd, in);
        System.out.println("transform ⇒ " + (out == null ? "null（未改写）" : out.length + "B（已改写）"));
        System.out.println("takeSealed626 = " + BytecodeEditor.takeSealed626());
        System.out.println(BytecodeEditor.callFixSummary());
        // 旁路：直接调编辑器，绕开 BaneTransformer 的前置闸，看规则本身命中不命中
        AgentConfig v = cfg.threadOnlyView();
        byte[] out2 = BytecodeEditor.process(in, v, cls, true, v.callFixes, app);
        System.out.println("直接 process(threadOnlyView, hooks=true) ⇒ "
                + (out2 == null ? "null（规则没命中）" : out2.length + "B（命中并改写）"));
        if (out2 != null) {
            java.nio.file.Files.write(java.nio.file.Path.of("/tmp/threadgate_out.class"), out2);
        }
        System.out.println(BytecodeEditor.takeSealed626());
    }
}
