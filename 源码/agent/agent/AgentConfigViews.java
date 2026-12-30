package com.terminalbane.agent;

/**
 * 【CR85g · roadmap 4.1】{@code AgentConfig} 的**视图与对练靶范围判定**这一块。
 *
 * <p>搬的是：三者只读视图（外来守卫/线程/调用点修复）、对练靶范围（{@code drillCovers*}）、
 * mixin 守卫范围与命中判定。视图缓存也一起搬，避免"两份缓存各说各话"。
 */
final class AgentConfigViews {

    private AgentConfigViews() {
    }

    private static volatile AgentConfig FOREIGN_GUARD_VIEW;
    private static volatile boolean FOREIGN_GUARD_WRITE;
    private static volatile boolean FOREIGN_GUARD_READ;
    private static volatile AgentConfig VIEW_SRC_THREAD;
    private static volatile AgentConfig VIEW_SRC_CALLFIX;
    private static volatile AgentConfig VIEW_THREAD;
    private static volatile AgentConfig VIEW_CALLFIX;

static String drillScopeCsv(AgentConfig self) {
        String s = self.mixinGuardDrillMods == null ? "" : self.mixinGuardDrillMods.trim();
        if (s.length() > 0) {
            return s;
        }
        try {
            return DrillTargets.modidCsv();
        } catch (Throwable t) {
            return "";
        }
    }

static boolean drillCovers(AgentConfig self, String dotOrSlash) {
        if (!self.onlyDrillScope) {
            // 【修626-CS45 · 2026-10-13 事故修正】★安全轨★：放宽 scope **只对第三方生效**，
            //   原版宿主（net.minecraft.*）仍必须显式点名。
            //   事故（本次）：把 self.onlyDrillScope 关成 false 后，前缀封印对所有类生效 ⇒ agent 去改写
            //   net.minecraft.world.entity.LivingEntity 的字节 ⇒ 与 Mixin/Forge 的类定义撞车 ⇒
            //   `LinkageError: loader 'TRANSFORMER' attempted duplicate abstract class definition`，启动即崩。
            if (isVanillaHost(dotOrSlash)) {
                return false;
            }
            return true; // 旧行为（对第三方）
        }
        if (dotOrSlash == null || dotOrSlash.length() == 0) {
            return false;
        }
        try {
            return DrillTargets.isDrill(dotOrSlash);
        } catch (Throwable t) {
            return false;
        }
    }

/** Pure, counter-free scope query for optional transform diagnostics. */
static boolean auditScope(AgentConfig self, String slashOrDot, boolean vanillaWatch) {
        if (vanillaWatch) return true;
        if (self == null || slashOrDot == null) return false;
        return NameMatch.isNamedClass(self, slashOrDot)
                || NameMatch.isNamedTargetClass(self, slashOrDot)
                || DrillTargets.matches(slashOrDot);
    }

static boolean isExplicitlyNamed(AgentConfig self, String slashOrDot) {
        // 【审查 P1-5】唯一判据（点/斜互认、`*` 前缀、`#方法`、大小写、短词忽略、无反向 contains）
        return NameMatch.isNamedClass(self, slashOrDot);
    }

static boolean isVanillaHost(String dotOrSlash) {
        if (dotOrSlash == null) {
            return false;
        }
        String n = dotOrSlash.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
        return n.startsWith("net.minecraft.") || n.startsWith("com.mojang.") || n.startsWith("net.minecraftforge.");
    }

private static boolean bytesLookVanilla(byte[] b) {
        try {
            if (b == null || b.length == 0) {
                return true;
            }
            // 【修915】不再点名厂商：只看"字节里是否只含框架常量"
            return AgentNames.bytesLookVanilla(b);
        } catch (Throwable ignored) {
            return true;   // 允许：判不出来时按"原版"处理（最保守）
        }
    }

static boolean drillCoversBytes(AgentConfig self, byte[] b) {
        if (!self.onlyDrillScope && !bytesLookVanilla(b)) {
            // 【修626-CS45】同上安全轨：字节判据**不因为放宽 scope 而对原版宿主放行**
            return true;
        }
        if (b == null) {
            return false;
        }
        String csv = drillScopeCsv(self);
        if (csv.length() == 0) {
            return false;
        }
        for (String t : csv.split(",")) {
            String tok = t.trim();
            if (tok.length() < 4) {
                continue;
            }
            // 【修1081-M15】needle 同步小写化：haystack 侧逐字节小写了，needle 原样保留——
            //   点名范围里含大写字母的条目（如 SomeMod$*）永远匹配不到 ⇒ 判据静默失效。
            byte[] p = tok.toLowerCase(java.util.Locale.ROOT)
                    .getBytes(java.nio.charset.Charset.forName("UTF-8"));
            int lim = b.length - p.length;
            outer:
            for (int i = 0; i <= lim; i++) {
                for (int j = 0; j < p.length; j++) {
                    byte c = b[i + j];
                    // 大小写不敏感（ASCII）
                    if (c >= 'A' && c <= 'Z') {
                        c = (byte) (c + 32);
                    }
                    if (c != p[j]) {
                        continue outer;
                    }
                }
                return true;
            }
        }
        return false;
    }

static String mixinGuardScopeCsv(AgentConfig self) {
        if (self.globalMixinStrip) {
            return null; // 【20261223】全局 Mixin 抹除：忽略点名范围（并走全量 handler 调用点哑火）
        }
        if (!self.mixinGuardOnlyDrill) {
            return null; // 显式关掉点名范围 ⇒ 旧行为
        }
        String s = self.mixinGuardDrillMods == null ? "" : self.mixinGuardDrillMods.trim();
        if (s.length() > 0) {
            return s;
        }
        try {
            return DrillTargets.modidCsv();
        } catch (Throwable t) {
            return "";
        }
    }

static boolean mixinGuardHit(AgentConfig self, String handlerName) {
        String s = mixinGuardScopeCsv(self);
        if (s == null) {
            return true; // 旧行为
        }
        if (s.length() == 0) {
            return false; // 名单为空 ⇒ 不动手
        }
        return CallFix.handlerMatchesCsv(handlerName, s);
    }

public static AgentConfig foreignGuardView(AgentConfig self) {
        // 【接手轮 · 复核 P2-5】本视图是**常量**（只设两个开关，其余全字段默认）⇒ 直接单例缓存。
        //   ⚠️ 只读约定：调用方（BytecodeEditor.process）不得修改它。
        // 【CR88c 评审修复】必须把 self 的字段读写闸复制进来：否则用户关掉 fieldWriteGuard/fieldReadGuard，
        //   生成类路径仍用默认 true ⇒ 开关“关了却无效”。
        boolean write = self == null || self.fieldWriteGuard;
        boolean read = self == null || self.fieldReadGuard;
        AgentConfig cached = FOREIGN_GUARD_VIEW;
        if (cached != null && FOREIGN_GUARD_WRITE == write && FOREIGN_GUARD_READ == read) {
            return cached;
        }
        AgentConfig v = new AgentConfig();
        v.enabled = true;
        v.sealForeignNames = true;
        v.fieldWriteGuard = write;
        v.fieldReadGuard = read;
        FOREIGN_GUARD_WRITE = write;
        FOREIGN_GUARD_READ = read;
        FOREIGN_GUARD_VIEW = v;
        return v;
    }

    /** 【修652】批准增删后撤掉按实例缓存，不能让原版轻量路径继续读旧规则。 */
    static synchronized void invalidate(AgentConfig self) {
        if (VIEW_SRC_THREAD == self) {
            VIEW_SRC_THREAD = null;
            VIEW_THREAD = null;
        }
        if (VIEW_SRC_CALLFIX == self) {
            VIEW_SRC_CALLFIX = null;
            VIEW_CALLFIX = null;
        }
    }

static synchronized AgentConfig threadOnlyView(AgentConfig self) {
        if (VIEW_SRC_THREAD == self && VIEW_THREAD != null) {
            return VIEW_THREAD;
        }
        AgentConfig v = new AgentConfig();
        v.enabled = true;
        v.exitGuard = false;
        v.threadBlock = self.threadBlock;
        v.threadMark = self.threadMark;
        v.strictBlock = false;
        v.resolveGate = self.resolveGate;
        v.verbose = self.verbose;
        v.quietRewriteLogs = self.quietRewriteLogs;
        v.fieldWriteGuard = self.fieldWriteGuard; // 【CR88b · A2】轻量视图也要守住字段写闸
        v.fieldReadGuard = self.fieldReadGuard;   // 【CR88c · A1】轻量视图也要守住字段读闸
        v.injectSweep = self.injectSweep;
        v.injectSweepIntervalMs = self.injectSweepIntervalMs;
        v.nativeAudit = self.nativeAudit;
        v.nativeAuditIntervalMs = self.nativeAuditIntervalMs;
        v.nativeAuditModsScan = self.nativeAuditModsScan;
        v.nativeAuditAllow = self.nativeAuditAllow;
        v.logFile = self.logFile;
        v.dumpDir = self.dumpDir;
        v.callFixes.addAll(self.callFixes);
        v.dumpClasses.addAll(self.dumpClasses);
        // 【修626-P · 2026-10-11】★关键修复★把**前缀式**封印规则（例如 `foreign$*`）也带进轻量视图。
        //   为什么必须带：对手的取消逻辑是用 Mixin 注入**原版类**的（实证：`foreign$preventHurt` 住在
        //   net/minecraft/world/entity/LivingEntity），而原版类走的正是这条轻量路径 ——
        //   不带 ⇒ 轻量视图 self.sealMethods 恒为空 ⇒ 封印全部空转（这就是"没杀死八云云紫"的真因）。
        //   只带 `尾部*` 的条目、不带精确名，保持"不误封原版类里同名方法"的原意。
        try {
            for (String s626p : self.sealMethods) {
                if (s626p != null && s626p.endsWith("*")) {
                    v.sealMethods.add(s626p);
                }
            }
        } catch (Throwable ignored) {
        }
        v.mixinGuard = self.mixinGuard;
        v.globalMixinStrip = self.globalMixinStrip;
        v.mixinSeal = self.mixinSeal;
        v.mixinGuardAllow = self.mixinGuardAllow;
        v.mixinGuardOnlyDrill = self.mixinGuardOnlyDrill;
        v.mixinGuardDrillMods = self.mixinGuardDrillMods;
        v.onlyDrillScope = self.onlyDrillScope;
        v.readyFlagFile = self.readyFlagFile;
        v.watchSettleMs = self.watchSettleMs;
        v.watchIntervalMs = self.watchIntervalMs;
        v.indexTtlMs = self.indexTtlMs;
        v.autoWrapLog = self.autoWrapLog;
        VIEW_THREAD = v;               // 【接手轮 · 复核 P2-5】缓存（只读视图）
        VIEW_SRC_THREAD = self;        // 依据实例：load() 换新实例 ⇒ 自动失效
        // 【审查 P1-4】★策略/名单/闸门字段必须按原值复制★：这两个视图会被用来处理"原版类"，
        //   原来它们没复制这些字段 ⇒ `self.sealClasses` 点名不生效、`self.vanillaHostSeal`/归属校验失真、
        //   学到的 `self.structuralTargets` 在轻量路径上**完全不生效**（"全返回=0 条"的一个来源）。
        v.vanillaHostSeal = self.vanillaHostSeal;
        v.mixinSealNeedsAttribution = self.mixinSealNeedsAttribution;
        v.mixinSeal = self.mixinSeal;
        v.mixinGuard = self.mixinGuard;
        v.allReturnStructural = self.allReturnStructural;
        v.allReturnStructuralExplicit = self.allReturnStructuralExplicit;
        v.allReturnAuto = self.allReturnAuto;
        // 【20261224 · 回响对等】5 个 Java 层拦截开关必须在轻量视图里按原值复制（否则原版/框架路径用默认 true 无视用户开关）
        v.echoClinitCatch = self.echoClinitCatch;
        v.echoFmlSink = self.echoFmlSink;
        v.echoModelFallback = self.echoModelFallback;
        v.echoFieldProtect = self.echoFieldProtect;
        v.echoLoopGuard = self.echoLoopGuard;
        v.learnOpponentJars = self.learnOpponentJars;
        v.opponentJarAllReturn = self.opponentJarAllReturn;
        // 【CR88h】这两个视图会被用来处理"原版类"；原来它们一个都没复制下面 5 个默认 true 的开关 ⇒
        // 用户关掉 bridgeGuards/bridgePrecheck/pseudoInstrSeal/modTickSeal/restorerSeal 后，
        // 原版类路径仍按 true 改写（"关了却无效"，与 A-3 同族）。
        v.bridgeGuards = self.bridgeGuards;
        v.bridgePrecheck = self.bridgePrecheck;
        v.pseudoInstrSeal = self.pseudoInstrSeal;
        v.modTickSeal = self.modTickSeal;
        v.restorerSeal = self.restorerSeal;
        v.sealClasses.clear();
        v.sealClasses.addAll(self.sealClasses);
        v.sealTargets.clear();
        v.sealTargets.addAll(self.sealTargets);
        v.sealMethods.clear();
        v.sealMethods.addAll(self.sealMethods);
        v.structuralTargets.clear();
        v.structuralTargets.addAll(self.structuralTargets);
        v.refSealOpponents = self.refSealOpponents;
        return v;
    }

static synchronized AgentConfig callFixOnlyView(AgentConfig self) {
        if (VIEW_SRC_CALLFIX == self && VIEW_CALLFIX != null) {
            return VIEW_CALLFIX;       // 【接手轮 · 复核 P2-5】同上（按实例缓存、只读）
        }
        AgentConfig v = new AgentConfig();
        v.enabled = true;
        v.exitGuard = false;
        v.threadBlock = false;
        v.threadMark = false;
        v.techMaster = false;
        v.strictBlock = false;
        v.resolveGate = self.resolveGate;
        v.verbose = self.verbose;
        v.quietRewriteLogs = self.quietRewriteLogs;
        v.fieldWriteGuard = self.fieldWriteGuard; // 【CR88b · A2】轻量视图也要守住字段写闸
        v.fieldReadGuard = self.fieldReadGuard;   // 【CR88c · A1】轻量视图也要守住字段读闸
        v.injectSweep = self.injectSweep;
        v.injectSweepIntervalMs = self.injectSweepIntervalMs;
        v.nativeAudit = self.nativeAudit;
        v.nativeAuditIntervalMs = self.nativeAuditIntervalMs;
        v.nativeAuditModsScan = self.nativeAuditModsScan;
        v.nativeAuditAllow = self.nativeAuditAllow;
        v.logFile = self.logFile;
        v.dumpDir = self.dumpDir;
        v.callFixes.addAll(self.callFixes);
        v.dumpClasses.addAll(self.dumpClasses);
        // 【修626-P · 2026-10-11】★关键修复★把**前缀式**封印规则（例如 `foreign$*`）也带进轻量视图。
        //   为什么必须带：对手的取消逻辑是用 Mixin 注入**原版类**的（实证：`foreign$preventHurt` 住在
        //   net/minecraft/world/entity/LivingEntity），而原版类走的正是这条轻量路径 ——
        //   不带 ⇒ 轻量视图 self.sealMethods 恒为空 ⇒ 封印全部空转（这就是"没杀死八云云紫"的真因）。
        //   只带 `尾部*` 的条目、不带精确名，保持"不误封原版类里同名方法"的原意。
        try {
            for (String s626p : self.sealMethods) {
                if (s626p != null && s626p.endsWith("*")) {
                    v.sealMethods.add(s626p);
                }
            }
        } catch (Throwable ignored) {
        }
        // 第31轮修55：Mixin 拦截/封印属于“通用安全项”，**轻量视图也要保留**
        //（她的 handler 住在原版类里，而原版类走的正是这条轻量路径）
        v.mixinGuard = self.mixinGuard;
        v.globalMixinStrip = self.globalMixinStrip;
        v.mixinSeal = self.mixinSeal;
        v.mixinGuardAllow = self.mixinGuardAllow;
        // 【车45CL ·修566】点名范围也要进轻量视图（原版类走的正是这条路径）
        v.mixinGuardOnlyDrill = self.mixinGuardOnlyDrill;
        v.mixinGuardDrillMods = self.mixinGuardDrillMods;
        // 【车45CO ·修568】攻击面机制的通用点名范围也进轻量视图（原版类走这条路径）
        v.onlyDrillScope = self.onlyDrillScope;
        v.readyFlagFile = self.readyFlagFile;
        v.watchSettleMs = self.watchSettleMs;
        v.watchIntervalMs = self.watchIntervalMs;
        v.indexTtlMs = self.indexTtlMs;
        v.autoWrapLog = self.autoWrapLog;
        // 【审查 P1-4】★策略/名单/闸门字段必须按原值复制★：这两个视图会被用来处理"原版类"，
        //   原来它们没复制这些字段 ⇒ `self.sealClasses` 点名不生效、`self.vanillaHostSeal`/归属校验失真、
        //   学到的 `self.structuralTargets` 在轻量路径上**完全不生效**（"全返回=0 条"的一个来源）。
        v.vanillaHostSeal = self.vanillaHostSeal;
        v.mixinSealNeedsAttribution = self.mixinSealNeedsAttribution;
        v.mixinSeal = self.mixinSeal;
        v.mixinGuard = self.mixinGuard;
        v.allReturnStructural = self.allReturnStructural;
        v.allReturnStructuralExplicit = self.allReturnStructuralExplicit;
        v.allReturnAuto = self.allReturnAuto;
        // 【20261224 · 回响对等】5 个 Java 层拦截开关必须在轻量视图里按原值复制（否则原版/框架路径用默认 true 无视用户开关）
        v.echoClinitCatch = self.echoClinitCatch;
        v.echoFmlSink = self.echoFmlSink;
        v.echoModelFallback = self.echoModelFallback;
        v.echoFieldProtect = self.echoFieldProtect;
        v.echoLoopGuard = self.echoLoopGuard;
        v.learnOpponentJars = self.learnOpponentJars;
        v.opponentJarAllReturn = self.opponentJarAllReturn;
        // 【CR88h】这两个视图会被用来处理"原版类"；原来它们一个都没复制下面 5 个默认 true 的开关 ⇒
        // 用户关掉 bridgeGuards/bridgePrecheck/pseudoInstrSeal/modTickSeal/restorerSeal 后，
        // 原版类路径仍按 true 改写（"关了却无效"，与 A-3 同族）。
        v.bridgeGuards = self.bridgeGuards;
        v.bridgePrecheck = self.bridgePrecheck;
        v.pseudoInstrSeal = self.pseudoInstrSeal;
        v.modTickSeal = self.modTickSeal;
        v.restorerSeal = self.restorerSeal;
        v.sealClasses.clear();
        v.sealClasses.addAll(self.sealClasses);
        v.sealTargets.clear();
        v.sealTargets.addAll(self.sealTargets);
        v.sealMethods.clear();
        v.sealMethods.addAll(self.sealMethods);
        v.structuralTargets.clear();
        v.structuralTargets.addAll(self.structuralTargets);
        v.refSealOpponents = self.refSealOpponents;
        VIEW_CALLFIX = v;              // 【审查 P1-7】与 thread 视图分开缓存
        VIEW_SRC_CALLFIX = self;
        return v;
    }
}
