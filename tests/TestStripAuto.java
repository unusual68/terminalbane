package com.terminalbane.agent;

/** 【修626-AB】离线验证：不写类名，仅靠"点名 jar + 继承原版实体"自动点名并剥覆写。 */
public class TestStripAuto {
    public static void main(String[] args) throws Exception {
        String cls = "net/minecraft/FantasyBoundary/entity/yukari/Yukari";
        byte[] in = TestWardSealHelper.read(args[0], cls + ".class");
        AgentConfig cfg = new AgentConfig();
        cfg.enabled = true;
        cfg.stripOverrides.clear();            // ★ 故意清空显式点名
        System.out.println("显式点名（应为空）=" + cfg.stripOverrides + "｜自动点名=" + cfg.stripOverridesAuto);
        System.out.println("wanted(自动)=" + OverrideStripper.wanted(cfg, cls, in));
        byte[] out = OverrideStripper.strip(cls, in);
        System.out.println("剥离结果=" + (out == null ? "null（没动）" : out.length + "B"));
    }
}
