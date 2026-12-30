package com.terminalbane.core;

import java.util.Set;

/**
 * 【20261227 · C-C】外部命令护栏离线自测（纯函数矩阵；不启动游戏、不写台账）。
 *
 * <p>覆盖：根命令解析、根名单解析（默认/自定义/分隔符/去重）、放行源匹配（源名/实体名/大小写/空）、
 * 纯判定 decide 的组合矩阵（开关/玩家源/非玩家源/无保护玩家/名单/放行）、以及 evaluate 对
 * BaneConfig 三个键的读取联动。不调用 recordBlocked（会写事件日志/动作台账）。
 */
public final class CommandGuardSelfTest {

    private static int pass;
    private static int fail;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("PASS " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static void eq(String name, Object actual, Object expected) {
        boolean ok = (actual == null) ? (expected == null) : actual.equals(expected);
        check(name + " [got=" + actual + " expected=" + expected + "]", ok);
    }

    private static void setRoots(String roots, String allow) {
        BaneConfig.externalCommandRoots = roots;
        BaneConfig.externalCommandGuardAllow = allow;
    }

    public static void main(String[] args) {
        rootMatrix();
        rootsMatrix();
        allowMatrix();
        decideMatrix();
        configMatrix();
        smokeMatrix();
        System.out.println("PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void rootMatrix() {
        System.out.println("── rootOf ──");
        eq("root:slash", ExternalCommandGuard.rootOf("/give @p minecraft:diamond 1"), "give");
        eq("root:space-slash-ns", ExternalCommandGuard.rootOf("  /minecraft:give @p x"), "give");
        eq("root:uppercase", ExternalCommandGuard.rootOf("GIVE"), "give");
        eq("root:multi-slash", ExternalCommandGuard.rootOf("///kill @e"), "kill");
        eq("root:custom-ns", ExternalCommandGuard.rootOf("custom:Clear @a"), "clear");
        eq("root:plain-say", ExternalCommandGuard.rootOf("say hello"), "say");
        eq("root:empty", ExternalCommandGuard.rootOf(""), "");
        eq("root:null", ExternalCommandGuard.rootOf(null), "");
        eq("root:only-slash", ExternalCommandGuard.rootOf("   /   "), "");
        eq("root:tab", ExternalCommandGuard.rootOf("\tclear @a"), "clear");
        eq("root:no-args", ExternalCommandGuard.rootOf("/give"), "give");
        eq("root:ns-only-no-space", ExternalCommandGuard.rootOf("minecraft:kill"), "kill");
        eq("root:other-ns", ExternalCommandGuard.rootOf("/terminalbane:something x"), "something");
        eq("root:bare-kill", ExternalCommandGuard.rootOf("kill"), "kill");
        eq("root:trailing-spaces", ExternalCommandGuard.rootOf("  /give   "), "give");
    }

    private static void rootsMatrix() {
        System.out.println("── parseRoots ──");
        Set<String> def = ExternalCommandGuard.parseRoots(null);
        check("roots:null-default", def.contains("clear") && def.contains("give") && def.contains("kill") && def.size() == 3);
        eq("roots:null-default-size", def.size(), 3);
        eq("roots:blank-default", ExternalCommandGuard.parseRoots("   ").size(), 3);
        eq("roots:default-empty-literals", ExternalCommandGuard.parseRoots(" , ; ").size(), 3);
        eq("roots:single", ExternalCommandGuard.parseRoots("give").toString(), "[give]");
        eq("roots:semicolon-space", ExternalCommandGuard.parseRoots("clear;give kill").toString(), "[clear, give, kill]");
        eq("roots:ns-upper-slash", ExternalCommandGuard.parseRoots("minecraft:Give, /kill ; CLEAR").toString(), "[give, kill, clear]");
        eq("roots:dedupe", ExternalCommandGuard.parseRoots("tp,give,Give").toString(), "[tp, give]");
        eq("roots:fullwidth", ExternalCommandGuard.parseRoots("clear，give；kill").toString(), "[clear, give, kill]");
        eq("roots:custom-replaces-default", ExternalCommandGuard.parseRoots("data").toString(), "[data]");
        Set<String> a = ExternalCommandGuard.parseRoots(null);
        a.add("x");
        check("roots:fresh-copy-default", !ExternalCommandGuard.parseRoots(null).contains("x"));
        eq("roots:default-const", ExternalCommandGuard.DEFAULT_ROOTS, "clear,give,kill");
    }

    private static void allowMatrix() {
        System.out.println("── allowListed ──");
        check("allow:null", !ExternalCommandGuard.allowListed(null, "Server", null));
        check("allow:empty", !ExternalCommandGuard.allowListed("", "Server", null));
        check("allow:blank", !ExternalCommandGuard.allowListed(" , ", "Server", null));
        check("allow:source-name", ExternalCommandGuard.allowListed("Server", "Server", null));
        check("allow:case-insensitive", ExternalCommandGuard.allowListed("server", "Server", null));
        check("allow:substring", ExternalCommandGuard.allowListed("Server", "MyServerBot", null));
        check("allow:entity-name", ExternalCommandGuard.allowListed("CommandBlock", "Server", "CommandBlock"));
        check("allow:comma-list", ExternalCommandGuard.allowListed("Server, Custom", "Custom", null));
        check("allow:semicolon-list", ExternalCommandGuard.allowListed("Server;Custom", "Custom", null));
        check("allow:entity-second-token", ExternalCommandGuard.allowListed("Server, Custom", "Remote", "Custom"));
        check("allow:no-match", !ExternalCommandGuard.allowListed("Server", "Console", null));
        check("allow:no-names", !ExternalCommandGuard.allowListed("Server", "", null));
        check("allow:entity-only-null-source", ExternalCommandGuard.allowListed("Bot", null, "BotEntity"));
        check("allow:null-names", !ExternalCommandGuard.allowListed("Bot", null, null));
        check("allow:multiword-substring", ExternalCommandGuard.allowListed("Command Block", "Server", "My Command Block"));
    }

    private static void decideMatrix() {
        System.out.println("── decide ──");
        // 默认配置（root=clear,give,kill，无放行）+ 控制台 + 受保护在线
        eq("decide:give-console-protected", ExternalCommandGuard.decide("/give @p diamond", null, "", true, false, "Server", null, true), "give");
        eq("decide:clear-console-protected", ExternalCommandGuard.decide("/clear @p", null, "", true, false, "Server", null, true), "clear");
        eq("decide:kill-console-protected", ExternalCommandGuard.decide("/kill @p", null, "", true, false, "Server", null, true), "kill");
        eq("decide:switch-off", ExternalCommandGuard.decide("/give @p diamond", null, "", false, false, "Server", null, true), null);
        eq("decide:player-source", ExternalCommandGuard.decide("/give @p diamond", null, "", true, true, "Steve", null, true), null);
        eq("decide:no-protected", ExternalCommandGuard.decide("/give @p diamond", null, "", true, false, "Server", null, false), null);
        eq("decide:root-not-listed", ExternalCommandGuard.decide("/tp @p 0 0 0", null, "", true, false, "Server", null, true), null);
        eq("decide:say", ExternalCommandGuard.decide("/say hi", null, "", true, false, "Server", null, true), null);
        eq("decide:custom-root-hit", ExternalCommandGuard.decide("/tp @p 0 0 0", "tp", "", true, false, "Server", null, true), "tp");
        eq("decide:custom-root-other", ExternalCommandGuard.decide("/give @p x", "tp", "", true, false, "Server", null, true), null);
        eq("decide:allow-source-name", ExternalCommandGuard.decide("/give @p x", null, "Server", true, false, "Server", null, true), null);
        eq("decide:allow-entity-name", ExternalCommandGuard.decide("/give @p x", null, "Bot", true, false, "CommandBlock", "Bot", true), null);
        eq("decide:allow-not-match", ExternalCommandGuard.decide("/give @p x", null, "Proxy", true, false, "Server", null, true), "give");
        eq("decide:non-player-entity", ExternalCommandGuard.decide("/give @p x", null, "", true, false, "Minecart", "CommandBlockMinecart", true), "give");
        eq("decide:empty-raw", ExternalCommandGuard.decide("", null, "", true, false, "Server", null, true), null);
        eq("decide:null-raw", ExternalCommandGuard.decide(null, null, "", true, false, "Server", null, true), null);
        eq("decide:slash-only", ExternalCommandGuard.decide("/", null, "", true, false, "Server", null, true), null);
        eq("decide:namespaced-raw", ExternalCommandGuard.decide("/minecraft:give @p x", null, "", true, false, "Server", null, true), "give");
        eq("decide:upper-raw", ExternalCommandGuard.decide("  /GIVE @p x", null, "", true, false, "Server", null, true), "give");
        eq("decide:custom-roots-semicolon", ExternalCommandGuard.decide("/clear @a", "clear;give kill", "", true, false, "Server", null, true), "clear");
        eq("decide:all-off", ExternalCommandGuard.decide("/give @p x", null, "Server", false, false, "Server", null, true), null);
    }

    private static void configMatrix() {
        System.out.println("── evaluate/BaneConfig ──");
        boolean oldGuard = BaneConfig.externalCommandGuard;
        String oldRoots = BaneConfig.externalCommandRoots;
        String oldAllow = BaneConfig.externalCommandGuardAllow;
        try {
            BaneConfig.externalCommandGuard = true;
            setRoots("clear,give,kill", "");
            eq("cfg:default-give", ExternalCommandGuard.evaluate("/give @p x", false, "Server", null, true), "give");
            eq("cfg:default-player", ExternalCommandGuard.evaluate("/give @p x", true, "Steve", null, true), null);
            eq("cfg:default-no-protected", ExternalCommandGuard.evaluate("/give @p x", false, "Server", null, false), null);
            eq("cfg:default-tp-not-listed", ExternalCommandGuard.evaluate("/tp @p 0 0 0", false, "Server", null, true), null);

            setRoots("tp", "");
            eq("cfg:roots-tp-hit", ExternalCommandGuard.evaluate("/tp @p 0 0 0", false, "Server", null, true), "tp");
            eq("cfg:roots-tp-give-off", ExternalCommandGuard.evaluate("/give @p x", false, "Server", null, true), null);

            setRoots("", "");
            eq("cfg:roots-empty-default-give", ExternalCommandGuard.evaluate("/give @p x", false, "Server", null, true), "give");
            eq("cfg:roots-empty-default-tp", ExternalCommandGuard.evaluate("/tp @p", false, "Server", null, true), null);

            setRoots("clear,give,kill", "Server");
            eq("cfg:allow-source", ExternalCommandGuard.evaluate("/give @p x", false, "Server", null, true), null);
            eq("cfg:allow-source-other", ExternalCommandGuard.evaluate("/give @p x", false, "CommandBlock", null, true), "give");
            eq("cfg:allow-entity", ExternalCommandGuard.evaluate("/give @p x", false, "Server", "Bot", true), null);

            BaneConfig.externalCommandGuard = false;
            eq("cfg:switch-off", ExternalCommandGuard.evaluate("/give @p x", false, "CommandBlock", null, true), null);
        } finally {
            BaneConfig.externalCommandGuard = oldGuard;
            BaneConfig.externalCommandRoots = oldRoots;
            BaneConfig.externalCommandGuardAllow = oldAllow;
        }
    }

    private static void smokeMatrix() {
        System.out.println("── smoke ──");
        check("smoke:shouldBlock-null-source", !ExternalCommandGuard.shouldBlock(null, "/give @p x"));
        check("smoke:blockedRoot-null-source", ExternalCommandGuard.blockedRoot(null, "/give @p x") == null);
        check("smoke:line-shape", ExternalCommandGuard.line().startsWith("外部命令护栏=命中"));
        check("smoke:line-zero", ExternalCommandGuard.line().contains("命中0/拦0"));
        eq("smoke:alerts-zero", ExternalCommandGuard.guardAlerts(), 0L);
        eq("smoke:blocked-zero", ExternalCommandGuard.guardBlocked(), 0L);
        eq("smoke:last-reason-empty", ExternalCommandGuard.lastReason(), "");
        check("smoke:anyProtectedOnline-null-server", !ExternalCommandGuard.anyProtectedOnline(null));
    }
}
