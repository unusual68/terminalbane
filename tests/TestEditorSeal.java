package com.terminalbane.agent;

/** 隔离测试：直接调 BytecodeEditor.process（跳过 transformer 的各种闸），看前缀封印在编辑器层是否生效。 */
public class TestEditorSeal {
    public static void main(String[] args) throws Exception {
        byte[] injected = TestWardSealHelper.injectedLivingEntity(args[0]);
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.sealMethods.add("yukari$*");
        AgentConfig view = cfg.callFixOnlyView();
        System.out.println("轻量视图 sealMethods = " + view.sealMethods);
        java.util.List<CallFix> fixes = cfg.selectFixes("net/minecraft/world/entity/livingentity", injected);
        byte[] out = BytecodeEditor.process(injected, view, "net/minecraft/world/entity/LivingEntity", true, fixes, null);
        System.out.println("editor 返回 = " + (out == null ? "null" : out.length + " 字节"));
        System.out.println("前缀封印记录 = " + BytecodeEditor.takeSealed626());
        byte[] target = (out == null) ? injected : out;
        System.out.println("handler 方法体 = " + TestWardSealHelper.bodyOf(target, "yukari$preventHurt"));
    }
}
