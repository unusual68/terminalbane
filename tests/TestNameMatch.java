package com.terminalbane.agent;

/**
 * 【审查 P1-5】"点名"判据真值表。
 *
 * <p>这五个写法以前在五处判据里结论各不相同；本测试钉住**唯一语义**：
 * 点/斜互认、大小写不敏感、`*` 前缀、`#方法`、短词忽略、**无反向 contains**。
 */
public final class TestNameMatch {

    private static int pass;
    private static int fail;

    private static void check(String what, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("  ✗ " + what);
        }
    }

    private static AgentConfig cfg(String... classes) {
        AgentConfig c = new AgentConfig();
        for (String s : classes) {
            c.sealClasses.add(s);
        }
        return c;
    }

    public static void main(String[] a) {
        // ① 点号条目必须命中斜杠类名（旧 matchesSealConfig 在这里是 false）
        check("点号条目命中斜杠类名",
                NameMatch.isNamedClass(cfg("net.minecraft.world.entity.LivingEntity"),
                        "net/minecraft/world/entity/LivingEntity"));
        // ② 斜杠条目同义
        check("斜杠条目命中",
                NameMatch.isNamedClass(cfg("net/minecraft/world/entity/LivingEntity"),
                        "net/minecraft/world/entity/LivingEntity"));
        // ③ 大小写不敏感
        check("大小写不敏感",
                NameMatch.isNamedClass(cfg("NET/MINECRAFT/WORLD/ENTITY/LIVINGENTITY"),
                        "net/minecraft/world/entity/LivingEntity"));
        // ④ `*` 前缀
        check("星号前缀命中", NameMatch.isNamedClass(cfg("com/foo/*"), "com/foo/Bar"));
        check("星号前缀不误伤", !NameMatch.isNamedClass(cfg("com/foo/*"), "com/fooBar/Baz"));
        // ⑤ `#方法` 在类级匹配时剥掉
        check("条目带 #方法 仍能类级命中",
                NameMatch.isNamedClass(cfg("com/foo/Bar#m_1_"), "com/foo/Bar"));
        // ⑥ 短词忽略
        check("短词忽略（<3）", !NameMatch.isNamedClass(cfg("ab"), "com/ab/Bar"));
        // ⑦ **无反向 contains**：只点名子类不得放行父类
        check("无反向 contains（子类条目不放行父类）",
                !NameMatch.isNamedClass(cfg("com/foo/Bar$Inner"), "com/foo/Bar"));
        // ⑧ 方法级：类+方法都要对
        AgentConfig t = new AgentConfig();
        t.sealTargets.add("com/foo/Bar#m_1_");
        check("方法级命中", NameMatch.isNamedMethod(t, "com/foo/Bar", "m_1_"));
        check("方法名不符不命中", !NameMatch.isNamedMethod(t, "com/foo/Bar", "m_2_"));
        check("类不符不命中", !NameMatch.isNamedMethod(t, "com/foo/Baz", "m_1_"));
        // ⑨ 类级点名同时满足方法级
        check("类级点名满足方法级",
                NameMatch.isNamedMethod(cfg("com/foo/Bar"), "com/foo/Bar", "anything"));
        // ⑩ 空值安全
        check("null 安全", !NameMatch.isNamedClass((AgentConfig) null, "com/foo/Bar")
                && !NameMatch.isNamedClass(cfg(), null)
                && !NameMatch.isNamedMethod((AgentConfig) null, "com/foo/Bar", "x"));

        System.out.println("== 点名判据真值表：通过 " + pass + " / 失败 " + fail + " ==");
        if (fail > 0) {
            System.out.println("❌ 点名判据不一致（五处判据必须共用 NameMatch）");
            System.exit(1);
        }
    }
}
