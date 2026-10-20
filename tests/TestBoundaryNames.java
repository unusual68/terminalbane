package com.terminalbane.core;

/** 【接手轮 · 2026-10-17】反境界纯判据测试（离线可跑：本类不依赖 Minecraft）。 */
public class TestBoundaryNames {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String what, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS " + what);
        } else {
            fail++;
            System.out.println("  FAIL " + what);
        }
    }

    public static void main(String[] args) {
        // 代理容器：必须精确到他们的包（宽判会误伤原版容器 ⇒ 把整个世界换掉）
        check("认得他们的代理容器", BoundaryNames.isTheirProxy("net.minecraft.FantasyBoundary.util.proxy.ProxyInt2ObjectMap"));
        check("大小写不敏感", BoundaryNames.isTheirProxy("net.minecraft.fantasyboundary.util.proxy.ProxySet"));
        check("★不误伤原版实体表★", !BoundaryNames.isTheirProxy("net.minecraft.world.level.entity.EntityLookup"));
        check("不误伤 fastutil 容器", !BoundaryNames.isTheirProxy("it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap"));
        check("前缀相近但不同包不算", !BoundaryNames.isTheirProxy("net.minecraft.FantasyBoundary.util.YukariList"));
        check("null/空串安全", !BoundaryNames.isTheirProxy(null) && !BoundaryNames.isTheirProxy(""));

        // 他们的类名特征（用于"命中即拆支柱"/看门狗）
        check("认得他们的实体", BoundaryNames.isTheirClass("net.minecraft.FantasyBoundary.entity.yukari.Yukari"));
        check("大小写不敏感", BoundaryNames.isTheirClass("net.minecraft.fantasyboundary.entity.Yukari"));
        check("★不误伤原版类★", !BoundaryNames.isTheirClass("net.minecraft.world.entity.Entity")
                && !BoundaryNames.isTheirClass("net.minecraft.world.entity.LivingEntity"));
        check("类名判据 null/空串安全", !BoundaryNames.isTheirClass(null) && !BoundaryNames.isTheirClass(""));

        // 守护线程名：连字符可有可无
        check("Yukari-Guardian-1", BoundaryNames.isGuardianThreadName("Yukari-Guardian-1"));
        check("YukariGuardian（无连字符）", BoundaryNames.isGuardianThreadName("YukariGuardian"));
        check("小写 yukari-guardian", BoundaryNames.isGuardianThreadName("yukari-guardian"));
        check("下划线写法", BoundaryNames.isGuardianThreadName("Yukari_Guardian_2"));
        check("★不误伤普通线程★", !BoundaryNames.isGuardianThreadName("Render thread")
                && !BoundaryNames.isGuardianThreadName("Signal Dispatcher")
                && !BoundaryNames.isGuardianThreadName("Worker-Main-1"));
        check("null/空串安全", !BoundaryNames.isGuardianThreadName(null) && !BoundaryNames.isGuardianThreadName(""));

        System.out.println("== 反境界纯判据：通过 " + pass + " / 失败 " + fail + " ==");
        System.exit(fail == 0 ? 0 : 1);
    }
}
