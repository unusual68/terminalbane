package com.terminalbane.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.Reader;
import java.util.Properties;

/**
 * 【CR85h · roadmap 4.1】{@code BaneConfig} 的**读写实现**（从 2065 行的大类里搬出来）。
 *
 * <p>搬的是 {@code load()} / {@code save()} 与它们的私有读值工具（{@code readBool/readDouble/readInt/readEnum}）。
 * 字段（300+ 个配置键）与对外 API 仍在 {@link BaneConfig} —— 字段是兼容面，审计脚本按它数键。
 *
 * <p>行为零 diff：搬的是方法体；{@code BaneConfig.load()/save()} 保留同名薄委托。
 */
public final class BaneConfigIO {

    private BaneConfigIO() {
    }

    // ------------------------------------------------------------------ 配置界面 baseline 冲突检测（20261226）
    // 目标：配置界面打开时拍"已知键→值"基线；保存前若磁盘上这些键已不是基线值，拒绝静默覆盖（保留磁盘值并 WARN）。
    // 边界：只在 BaneConfigScreen 打开期间（beginUiBaseline..endUiBaseline）生效；其它路径的普通保存保持原行为。

    private static volatile Properties UI_BASE;
    private static volatile String LAST_UI_CONFLICT = "";

    /** 配置界面打开时调用：拍磁盘当前键值基线（读不到时按空基线处理，后续由冲突检测保守拒绝）。 */
    public static synchronized void beginUiBaseline() {
        LAST_UI_CONFLICT = "";
        UI_BASE = readDiskSnapshot(BaneConfig.file());
    }

    /** 配置界面关闭时调用：结束 UI 编辑会话（之后的普通保存恢复原行为）。 */
    public static synchronized void endUiBaseline() {
        UI_BASE = null;
    }

    /** 最近一次 UI 保存冲突说明（无冲突为空串；界面据此提示用户）。 */
    public static String lastUiConflict() {
        String s = LAST_UI_CONFLICT;
        return s == null ? "" : s;
    }

    private static Properties readDiskSnapshot(File file) {
        Properties p = new Properties();
        if (file == null || !file.isFile()) {
            return p;
        }
        try (java.io.Reader in = new java.io.InputStreamReader(
                new FileInputStream(file), java.nio.charset.StandardCharsets.UTF_8)) {
            p.load(in);
        } catch (Throwable t) {
            SilentWatch.note("BaneConfigIO.readDiskSnapshot", t);
        }
        return p;
    }

    private static void refreshUiBaseline(Properties written) {
        try {
            Properties copy = new Properties();
            if (written != null) {
                copy.putAll(written);
            }
            UI_BASE = copy;
            LAST_UI_CONFLICT = "";
        } catch (Throwable t) {
            SilentWatch.note("BaneConfigIO.refreshUiBaseline", t);
        }
    }

    /**
     * 对比基线/磁盘/本次待写值：磁盘上某键已偏离基线且本次要写的值又不等于磁盘值 ⇒ 冲突。
     * 返回冲突数；检测本身异常返回 -1（调用方拒绝保存，保守保留磁盘）。
     */
    private static int uiBaselineConflicts(Properties base, Properties ours, File file) {
        try {
            Properties disk = readDiskSnapshot(file);
            StringBuilder keys = new StringBuilder();
            int n = 0;
            for (String k : new java.util.ArrayList<String>(ours.stringPropertyNames())) {
                String mine = ours.getProperty(k);
                String b = base == null ? null : base.getProperty(k);
                String d = disk.getProperty(k);
                if (eqStr(d, b)) {
                    continue; // 磁盘未偏离基线
                }
                if (eqStr(mine, d)) {
                    continue; // 磁盘的新值与本次写入一致（无覆盖风险）
                }
                n++;
                if (keys.length() < 360) {
                    if (keys.length() > 0) {
                        keys.append(", ");
                    }
                    keys.append(k).append("(打开时=").append(shortVal(b))
                            .append(", 磁盘=").append(shortVal(d))
                            .append(", 本次=").append(shortVal(mine)).append(')');
                }
            }
            if (n > 0) {
                LAST_UI_CONFLICT = n + " 项：" + keys;
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [配置冲突] 配置界面打开后磁盘上 {} 个键被外部改动，本次保存已拒绝（保留磁盘值，稍后重开配置页再改）：{}",
                        Integer.valueOf(n), keys);
                return n;
            }
            LAST_UI_CONFLICT = "";
            return 0;
        } catch (Throwable t) {
            SilentWatch.note("BaneConfigIO.uiBaselineConflicts", t);
            LAST_UI_CONFLICT = "冲突检测异常：" + t.getClass().getSimpleName();
            org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                    "[TerminalBane] [配置冲突] 冲突检测异常，本次保存已拒绝（保留磁盘值）：{}", t.toString());
            return -1;
        }
    }

    private static boolean eqStr(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static String shortVal(String v) {
        if (v == null) {
            return "<无>";
        }
        String s = v.replace('\n', ' ').replace('\r', ' ');
        return s.length() <= 28 ? s : (s.substring(0, 28) + "…");
    }

public static void load() {
        Properties properties = new Properties();
        File file = BaneConfig.file();
        if (file.isFile()) {
            try (java.io.Reader in = new java.io.InputStreamReader(
                    new FileInputStream(file), java.nio.charset.StandardCharsets.UTF_8)) {
                properties.load(in);
            } catch (Throwable ignored) {
            }
        }
        int loadedVersion = readInt(properties, "configVersion", 0);
        BaneConfig.configVersion = loadedVersion;
        // 【车45CS ·修570】★逃生闸必须先读（readGuardBool 要用它）——以前只用 getProperty 现读，save() 不写它 ⇒ 每次启动被冲掉
        BaneConfig.clientHooks = readBool(properties, "clientHooks", BaneConfig.clientHooks); // 【车45CF ·修565】
        BaneConfig.commandWindowIsolation = readBool(properties, "commandWindowIsolation", BaneConfig.commandWindowIsolation); // 【2026-12-18】
        BaneConfig.bytecodeGuardEnabled = readBool(properties, "bytecodeGuardEnabled", BaneConfig.bytecodeGuardEnabled);
        BaneConfig.threadIntercept = readBool(properties, "threadIntercept", BaneConfig.threadIntercept);
        BaneConfig.tcclGuard = readBool(properties, "tcclGuard", BaneConfig.tcclGuard);
        BaneConfig.watchdog = readBool(properties, "watchdog", BaneConfig.watchdog);
        BaneConfig.guardPulseReport = readBool(properties, "guardPulseReport", BaneConfig.guardPulseReport); // 【车45BJ ·修554】防线自证播报
        BaneConfig.techScan = readBool(properties, "techScan", BaneConfig.techScan);
        BaneConfig.clientObjectGuard = readBool(properties, "clientObjectGuard", BaneConfig.clientObjectGuard);
        BaneConfig.breakCustomDefense = readBool(properties, "breakCustomDefense", BaneConfig.breakCustomDefense);
        BaneConfig.muteWitherSounds = readBool(properties, "muteWitherSounds", BaneConfig.muteWitherSounds); // 【第32轮修202】
        BaneConfig.respawnLock = readBool(properties, "respawnLock", BaneConfig.respawnLock); // 【第32轮修204】
        BaneConfig.storeSentinel = BaneConfig.readGuardBool(properties, "storeSentinel"); // 【第32轮修214】
        BaneConfig.storePersist = BaneConfig.readGuardBool(properties, "storePersist"); // 【第32轮修214】
        BaneConfig.storeObserve = BaneConfig.readGuardBool(properties, "storeObserve"); // 【第32轮修214】
        BaneConfig.lifeSourceTrace = BaneConfig.readGuardBool(properties, "lifeSourceTrace"); // 【第32轮修216】
        BaneConfig.idlePatrol = BaneConfig.readGuardBool(properties, "idlePatrol"); // 【第32轮修217】
        BaneConfig.refSweep = BaneConfig.readGuardBool(properties, "refSweep"); // 【第32轮修218】
        BaneConfig.resourceSentry = BaneConfig.readGuardBool(properties, "resourceSentry"); // 【第32轮修218】
        BaneConfig.nativeDeny = BaneConfig.readGuardBool(properties, "nativeDeny"); // 【第32轮修219】
        BaneConfig.counterLevel = readInt(properties, "counterLevel", BaneConfig.counterLevel); // 【修459】总档位
        BaneConfig.kickGuard = readBool(properties, "kickGuard", BaneConfig.kickGuard);
        BaneConfig.invGuard = readBool(properties, "invGuard", BaneConfig.invGuard);
        BaneConfig.fixWorldTables = readBool(properties, "fixWorldTables", BaneConfig.fixWorldTables);
        BaneConfig.blockBusSwap = readBool(properties, "blockBusSwap", BaneConfig.blockBusSwap);
        BaneConfig.gameruleGuard = readBool(properties, "gameruleGuard", BaneConfig.gameruleGuard);
        BaneConfig.attrGuard = readBool(properties, "attrGuard", BaneConfig.attrGuard);
        BaneConfig.teleportGuard = readBool(properties, "teleportGuard", BaneConfig.teleportGuard);
        BaneConfig.blockGuard = readBool(properties, "blockGuard", BaneConfig.blockGuard);
        BaneConfig.restoreClasses = readBool(properties, "restoreClasses", BaneConfig.restoreClasses);
        BaneConfig.klassGuard = readBool(properties, "klassGuard", BaneConfig.klassGuard);
        BaneConfig.klassGuardRestore = readBool(properties, "klassGuardRestore", BaneConfig.klassGuardRestore);
        BaneConfig.fieldRollback = readBool(properties, "fieldRollback", BaneConfig.fieldRollback);
        BaneConfig.entityListGuard = readBool(properties, "entityListGuard", BaneConfig.entityListGuard);
        BaneConfig.positionGuard = readBool(properties, "positionGuard", BaneConfig.positionGuard);
        BaneConfig.attackOtherEntities = readBool(properties, "attackOtherEntities", BaneConfig.attackOtherEntities);
        BaneConfig.clearOrbs = readBool(properties, "clearOrbs", BaneConfig.clearOrbs);
        BaneConfig.attackBlockEntities = readBool(properties, "attackBlockEntities", BaneConfig.attackBlockEntities);
        BaneConfig.blockParticles = readBool(properties, "blockParticles", BaneConfig.blockParticles);
        BaneConfig.swordGuard = readBool(properties, "swordGuard", BaneConfig.swordGuard);
        BaneConfig.packetGuard = readBool(properties, "packetGuard", BaneConfig.packetGuard);
        BaneConfig.purgeForeignEntities = readBool(properties, "purgeForeignEntities", BaneConfig.purgeForeignEntities);
        BaneConfig.purgeForeignBlocks = readBool(properties, "purgeForeignBlocks", BaneConfig.purgeForeignBlocks);
        BaneConfig.fieldPurge = readBool(properties, "fieldPurge", BaneConfig.fieldPurge);
        BaneConfig.slotRollback = readBool(properties, "slotRollback", BaneConfig.slotRollback);
        BaneConfig.voidDescent = readBool(properties, "voidDescent", BaneConfig.voidDescent);
        BaneConfig.killNotify = readBool(properties, "killNotify", BaneConfig.killNotify);
        BaneConfig.voidPlatformFix = readBool(properties, "voidPlatformFix", BaneConfig.voidPlatformFix);
        BaneConfig.voidPlatformRadius = readInt(properties, "voidPlatformRadius", BaneConfig.voidPlatformRadius);
        BaneConfig.moveDiag = readBool(properties, "moveDiag", BaneConfig.moveDiag);
        BaneConfig.voidRescue = readBool(properties, "voidRescue", BaneConfig.voidRescue);
        BaneConfig.voidNoRescue = readBool(properties, "voidNoRescue", BaneConfig.voidNoRescue); // 【修1143】禁止虚空拉回总闸
        BaneConfig.swordFlight = readBool(properties, "swordFlight", BaneConfig.swordFlight); // 【修1145】持剑可飞行
        // 【审查P1-1】补 14 个"可写不可存"字段的 load（原来桥能拨、界面会变，但重启全回默认）
        BaneConfig.settlementTakeover = readBool(properties, "settlementTakeover", BaneConfig.settlementTakeover);
        BaneConfig.terminalReplay = readBool(properties, "terminalReplay", BaneConfig.terminalReplay);
        BaneConfig.swordIdentitySeize = readBool(properties, "swordIdentitySeize", BaneConfig.swordIdentitySeize);
        BaneConfig.executionQueue = readBool(properties, "executionQueue", BaneConfig.executionQueue);
        BaneConfig.executionTxn = readBool(properties, "executionTxn", BaneConfig.executionTxn);
        BaneConfig.executionTxnTtlMs = readInt(properties, "executionTxnTtlMs", BaneConfig.executionTxnTtlMs);
        BaneConfig.threadInterrupt = readBool(properties, "threadInterrupt", BaneConfig.threadInterrupt);
        BaneConfig.screenPurgeFrameClear = readBool(properties, "screenPurgeFrameClear", BaneConfig.screenPurgeFrameClear);
        BaneConfig.annihilateHostileOnly = readBool(properties, "annihilateHostileOnly", BaneConfig.annihilateHostileOnly);
        BaneConfig.annihilateMaxPerPulse = readInt(properties, "annihilateMaxPerPulse", BaneConfig.annihilateMaxPerPulse);
        BaneConfig.annihilateOwnerTimeoutSec = readInt(properties, "annihilateOwnerTimeoutSec", BaneConfig.annihilateOwnerTimeoutSec);
        BaneConfig.purgeModBlacklist = properties.getProperty("purgeModBlacklist", BaneConfig.purgeModBlacklist);
        BaneConfig.sealOpponentHeal = readBool(properties, "sealOpponentHeal", BaneConfig.sealOpponentHeal);
        BaneConfig.sealOpponentRespawn = readBool(properties, "sealOpponentRespawn", BaneConfig.sealOpponentRespawn);
        BaneConfig.slotPinpoint = readBool(properties, "slotPinpoint", BaneConfig.slotPinpoint);
        BaneConfig.bridgeTokenLegacyMirror = readBool(properties, "bridgeTokenLegacyMirror", BaneConfig.bridgeTokenLegacyMirror);
        BaneConfig.posTrace = readBool(properties, "posTrace", BaneConfig.posTrace);
        BaneConfig.fixPlayerBox = readBool(properties, "fixPlayerBox", BaneConfig.fixPlayerBox);
        BaneConfig.fixPlayerPos = readBool(properties, "fixPlayerPos", BaneConfig.fixPlayerPos);
        // 【修1110】玩家漏 tick 补跑 / 卡死取证
        BaneConfig.tickKeepalive = readBool(properties, "tickKeepalive", BaneConfig.tickKeepalive);
        BaneConfig.tickForensics = readBool(properties, "tickForensics", BaneConfig.tickForensics);
        BaneConfig.chainKill = readBool(properties, "chainKill", BaneConfig.chainKill);
        BaneConfig.chainRange = readDouble(properties, "chainRange", BaneConfig.chainRange);
        BaneConfig.slayLightning = readBool(properties, "slayLightning", BaneConfig.slayLightning);
        // 【修310】击杀闪电降量（概率 / 时间节流）
        BaneConfig.slayLightningPercent = readInt(properties, "slayLightningPercent", BaneConfig.slayLightningPercent);
        BaneConfig.slayLightningMinMs = readInt(properties, "slayLightningMinMs", BaneConfig.slayLightningMinMs);
        // 【修447】击杀闪电「对手模组形态」/ 对手模组式收尾
        BaneConfig.slayLightningBurst = readBool(properties, "slayLightningBurst",
                BaneConfig.slayLightningBurst);
        BaneConfig.slayLightningBurstCount = readInt(properties, "slayLightningBurstCount", BaneConfig.slayLightningBurstCount);
        BaneConfig.slayLightningSamePoint = readBool(properties, "slayLightningSamePoint", BaneConfig.slayLightningSamePoint);
        BaneConfig.killFinishHoldMs = readLong(properties, "killFinishHoldMs", BaneConfig.killFinishHoldMs);
        BaneConfig.killFinishTypeSweep = readBool(properties, "killFinishTypeSweep", BaneConfig.killFinishTypeSweep);
        BaneConfig.syncedDataCompat = readBool(properties, "syncedDataCompat", BaneConfig.syncedDataCompat);
        BaneConfig.safeSlay = readBool(properties, "safeSlay", BaneConfig.safeSlay);
        BaneConfig.lifesteal = readBool(properties, "lifesteal", BaneConfig.lifesteal);
        BaneConfig.reachBonus = readDouble(properties, "reachBonus", BaneConfig.reachBonus);
        BaneConfig.speedBonus = readDouble(properties, "speedBonus", BaneConfig.speedBonus);
        BaneConfig.sweepLimit = (int) readDouble(properties, "sweepLimit", BaneConfig.sweepLimit);
        BaneConfig.zeroCooldown = readBool(properties, "zeroCooldown", BaneConfig.zeroCooldown);
        BaneConfig.typeHunt = readBool(properties, "typeHunt", BaneConfig.typeHunt);
        BaneConfig.typeHuntRadius = readDouble(properties, "typeHuntRadius", BaneConfig.typeHuntRadius);
        BaneConfig.reflectSlay = readBool(properties, "reflectSlay", BaneConfig.reflectSlay);
        BaneConfig.hungerFree = readBool(properties, "hungerFree", BaneConfig.hungerFree);
        BaneConfig.lockTime = readBool(properties, "lockTime", BaneConfig.lockTime);
        BaneConfig.lockWeather = readBool(properties, "lockWeather", BaneConfig.lockWeather);
        BaneConfig.noMobSpawn = readBool(properties, "noMobSpawn", BaneConfig.noMobSpawn);
        // 【接手轮 2026-10-16】补回的 10 个「MC 系统」真开关（字段->文件 一一对应，见 save 段）
        BaneConfig.sysKeepInventory = readBool(properties, "sysKeepInventory", BaneConfig.sysKeepInventory);
        BaneConfig.sysNoMobGriefing = readBool(properties, "sysNoMobGriefing", BaneConfig.sysNoMobGriefing);
        BaneConfig.sysAllowSpawn = readBool(properties, "sysAllowSpawn", BaneConfig.sysAllowSpawn);
        BaneConfig.sysNoFallDamage = readBool(properties, "sysNoFallDamage", BaneConfig.sysNoFallDamage);
        BaneConfig.sysNoRegen = readBool(properties, "sysNoRegen", BaneConfig.sysNoRegen);
        BaneConfig.sysNoFireTick = readBool(properties, "sysNoFireTick", BaneConfig.sysNoFireTick);
        BaneConfig.sysNoInsomnia = readBool(properties, "sysNoInsomnia", BaneConfig.sysNoInsomnia);
        BaneConfig.sysImmediateRespawn = readBool(properties, "sysImmediateRespawn", BaneConfig.sysImmediateRespawn);
        BaneConfig.sysNoMobLoot = readBool(properties, "sysNoMobLoot", BaneConfig.sysNoMobLoot);
        BaneConfig.sysNoVinesSpread = readBool(properties, "sysNoVinesSpread", BaneConfig.sysNoVinesSpread);
        BaneConfig.hitParticles = readBool(properties, "hitParticles", BaneConfig.hitParticles);
        BaneConfig.critParticles = readBool(properties, "critParticles", BaneConfig.critParticles);
        BaneConfig.lightningColor = readEnum(properties, "lightningColor", BaneConfig.LightningColor.class, BaneConfig.lightningColor);
        BaneConfig.attackFakePlayers = readBool(properties, "attackFakePlayers", BaneConfig.attackFakePlayers);
        // 【修918】攻击面开关
        BaneConfig.attackRealPlayers = readBool(properties, "attackRealPlayers", BaneConfig.attackRealPlayers);
        BaneConfig.attackOwnEntities = readBool(properties, "attackOwnEntities", BaneConfig.attackOwnEntities);
        BaneConfig.allReturnAutoTargets = readBool(properties, "allReturnAutoTargets",
                BaneConfig.allReturnAutoTargets);
        BaneConfig.classDowngrade = readBool(properties, "classDowngrade", BaneConfig.classDowngrade);
        BaneConfig.classTwinSwap = readBool(properties, "classTwinSwap", BaneConfig.classTwinSwap);
        BaneConfig.onDemandSeal = readBool(properties, "onDemandSeal", BaneConfig.onDemandSeal);
        BaneConfig.onDemandRedefine = readBool(properties, "onDemandRedefine", BaneConfig.onDemandRedefine);
        BaneConfig.heapHunt = readBool(properties, "heapHunt", BaneConfig.heapHunt);
        BaneConfig.swordStallAfterSwitchMs = readInt(properties, "swordStallAfterSwitchMs",
                BaneConfig.swordStallAfterSwitchMs);
        BaneConfig.stallMatchAttackRange = readBool(properties, "stallMatchAttackRange",
                BaneConfig.stallMatchAttackRange);
        BaneConfig.renderAudit = readBool(properties, "renderAudit", BaneConfig.renderAudit); // 【修242 a6】
        BaneConfig.renderAuditKill = readBool(properties, "renderAuditKill", BaneConfig.renderAuditKill); // 【修242 a6】
        BaneConfig.rendererMute = readBool(properties, "rendererMute", BaneConfig.rendererMute); // 【修303】在案类型渲染器哑火
        BaneConfig.suppressKill = readBool(properties, "suppressKill", BaneConfig.suppressKill);
        BaneConfig.suppressSeconds = readInt(properties, "suppressSeconds", BaneConfig.suppressSeconds);
        BaneConfig.threadChop = readBool(properties, "threadChop", BaneConfig.threadChop); // 【车45AV · 修543】默认关＝只记账不打断
        BaneConfig.forceSpawnRescue = readBool(properties, "forceSpawnRescue", BaneConfig.forceSpawnRescue); // 【车45AV · 修544】默认关＝停用强制生成通道
        BaneConfig.suppressUntilGone = readBool(properties, "suppressUntilGone", BaneConfig.suppressUntilGone);
        BaneConfig.retaliateLadder = readBool(properties, "retaliateLadder", BaneConfig.retaliateLadder);
        BaneConfig.typeConsecrate = readBool(properties, "typeConsecrate", BaneConfig.typeConsecrate); // 【第32轮修83/84】
        BaneConfig.typeAutoBan = readBool(properties, "typeAutoBan", BaneConfig.typeAutoBan); // 【修622】
        BaneConfig.typeSweepSeconds = readInt(properties, "typeSweepSeconds", BaneConfig.typeSweepSeconds); // 【修622】
        BaneConfig.trackHeal = readBool(properties, "trackHeal", BaneConfig.trackHeal); // 【修623】
        BaneConfig.freezeChop = readBool(properties, "freezeChop", BaneConfig.freezeChop); // 【修624】
        BaneConfig.pickupHeal = readBool(properties, "pickupHeal", BaneConfig.pickupHeal); // 【修625】
        BaneConfig.semanticKill = readBool(properties, "semanticKill", BaneConfig.semanticKill); // 【第32轮修85】
        BaneConfig.stubbornScrub = readBool(properties, "stubbornScrub", BaneConfig.stubbornScrub); // 【第32轮修90】
        BaneConfig.haloPickup = readBool(properties, "haloPickup", BaneConfig.haloPickup);
        BaneConfig.noDeathPenalty = readBool(properties, "noDeathPenalty", BaneConfig.noDeathPenalty);
        BaneConfig.chunkHeartbeat = readBool(properties, "chunkHeartbeat", BaneConfig.chunkHeartbeat);
        BaneConfig.swordEnchants = readBool(properties, "swordEnchants", BaneConfig.swordEnchants);
        BaneConfig.swordTierDamage = readDouble(properties, "swordTierDamage", BaneConfig.swordTierDamage); // 【P3】
        // 【第32轮修83】
        BaneConfig.swordKeepEnchants = readBool(properties, "swordKeepEnchants", BaneConfig.swordKeepEnchants);
        BaneConfig.swordGlint = readBool(properties, "swordGlint", BaneConfig.swordGlint);
        BaneConfig.unbreakableSword = readBool(properties, "unbreakableSword", BaneConfig.unbreakableSword);
        BaneConfig.swordOmniTool = readBool(properties, "swordOmniTool", BaneConfig.swordOmniTool); // 【第32轮修101】
        BaneConfig.swordOverflowAttributes = readBool(properties, "swordOverflowAttributes", BaneConfig.swordOverflowAttributes); // 【学第三方模组】溢出属性
        BaneConfig.swordDropGuard = readBool(properties, "swordDropGuard", BaneConfig.swordDropGuard); // 【第32轮修101】
        BaneConfig.swordArrowReflect = readBool(properties, "swordArrowReflect", BaneConfig.swordArrowReflect); // 【第32轮修101】
        BaneConfig.swordLockOn = readBool(properties, "swordLockOn", BaneConfig.swordLockOn); // 【第32轮修102】
        BaneConfig.swordJumpGuard = readBool(properties, "swordJumpGuard", BaneConfig.swordJumpGuard); // 【第32轮修102】
        BaneConfig.swordForceDrop = readBool(properties, "swordForceDrop", BaneConfig.swordForceDrop); // 【第32轮修102】
        BaneConfig.swordBeamFx = readBool(properties, "swordBeamFx", BaneConfig.swordBeamFx); // 【第32轮修104】
        BaneConfig.swordDropMultiplier = readInt(properties, "swordDropMultiplier", BaneConfig.swordDropMultiplier); // 【第32轮修104】
        BaneConfig.swordDigPickup = readBool(properties, "swordDigPickup", BaneConfig.swordDigPickup); // 【第32轮修104】
        BaneConfig.ghostRenderHide = readBool(properties, "ghostRenderHide", BaneConfig.ghostRenderHide); // 【第32轮修105】
        BaneConfig.clientCopyWatch = readBool(properties, "clientCopyWatch", BaneConfig.clientCopyWatch); // 【修621】
        BaneConfig.scrubCustomData = readBool(properties, "scrubCustomData", BaneConfig.scrubCustomData); // 【第32轮修105】
        BaneConfig.swordShardFx = readBool(properties, "swordShardFx", BaneConfig.swordShardFx); // 【第32轮修106】
        BaneConfig.swordGuardOrb = readBool(properties, "swordGuardOrb", BaneConfig.swordGuardOrb); // 【第32轮修106】
        BaneConfig.swordBloodSentinel = readBool(properties, "swordBloodSentinel", BaneConfig.swordBloodSentinel); // 【第32轮修107】
        BaneConfig.swordStall = readBool(properties, "swordStall", BaneConfig.swordStall); // 【第32轮修114】
        BaneConfig.swordStallVisualFreeze = readBool(properties, "swordStallVisualFreeze",
                BaneConfig.swordStallVisualFreeze); // 【修960】
        BaneConfig.swordStallRadius = readDouble(properties, "swordStallRadius", BaneConfig.swordStallRadius); // 【第32轮修114】
        BaneConfig.swordStallSeconds = readDouble(properties, "swordStallSeconds", BaneConfig.swordStallSeconds); // 【第32轮修114】
        BaneConfig.swordRightClickAll = readBool(properties, "swordRightClickAll", BaneConfig.swordRightClickAll); // 【654d】右键全维度清除
        BaneConfig.swordReleaseCrossDimension = readBool(properties, "swordReleaseCrossDimension", BaneConfig.swordReleaseCrossDimension); // 【20261222 · 建议7.6】
        BaneConfig.swordReleaseMaxTargets = readInt(properties, "swordReleaseMaxTargets", BaneConfig.swordReleaseMaxTargets);
        BaneConfig.swordReleaseClearItems = readBool(properties, "swordReleaseClearItems", BaneConfig.swordReleaseClearItems);
        BaneConfig.swordReleaseClearBlockEntities = readBool(properties, "swordReleaseClearBlockEntities", BaneConfig.swordReleaseClearBlockEntities);
        BaneConfig.swordRightClickPower = readInt(properties, "swordRightClickPower", BaneConfig.swordRightClickPower); // 【654e】0=普通/1=强
        BaneConfig.swordParry = readBool(properties, "swordParry", BaneConfig.swordParry); // 【第32轮修135】
        BaneConfig.swordParryFreezeSeconds = readDouble(properties, "swordParryFreezeSeconds", BaneConfig.swordParryFreezeSeconds); // 【第32轮修135】
        BaneConfig.swordParryJustSeconds = readDouble(properties, "swordParryJustSeconds", BaneConfig.swordParryJustSeconds); // 【第32轮修135】
        BaneConfig.swordParryRiposte = readBool(properties, "swordParryRiposte", BaneConfig.swordParryRiposte);
        BaneConfig.swordBlockAnim = readBool(properties, "swordBlockAnim", BaneConfig.swordBlockAnim); // 【第32轮修171】
        BaneConfig.swordParryPulse = readBool(properties, "swordParryPulse", BaneConfig.swordParryPulse); // 【第32轮修183】
        BaneConfig.swordRefill = readBool(properties, "swordRefill", BaneConfig.swordRefill); // 【第32轮修188】
        BaneConfig.swordPressBack = readBool(properties, "swordPressBack", BaneConfig.swordPressBack); // 【学第三方模组+funny】按回去
        BaneConfig.buffAura = readBool(properties, "buffAura", BaneConfig.buffAura);
        BaneConfig.fancyUi = readBool(properties, "fancyUi", BaneConfig.fancyUi);
        BaneConfig.vanillaUi = readBool(properties, "vanillaUi", BaneConfig.vanillaUi); // 【第32轮修93】
        BaneConfig.wanyueUi = readBool(properties, "wanyueUi", BaneConfig.wanyueUi); // 【修647】婉月皮肤
        // 修653：仅完整旧默认迁移；自定义、部分配置和坏值均不推断成默认。
        // 【修653b】迁移逻辑内联在 core：core 静态引用 client.ui.UiPalette 属分层倒挂，
        //   那个 UI 类一旦引入 Minecraft 符号，专用服加载配置就会 NoClassDefFoundError。
        boolean uiPaletteMigrated = migrateLegacyUiPalette(properties);
        // 【修651】界面配色（十进制 ARGB）
        BaneConfig.uiPanelColor = readInt(properties, "uiPanelColor", BaneConfig.uiPanelColor); // 【修651】界面配色
        BaneConfig.uiPanelBorderColor = readInt(properties, "uiPanelBorderColor", BaneConfig.uiPanelBorderColor); // 【修651】界面配色
        BaneConfig.uiTextColor = readInt(properties, "uiTextColor", BaneConfig.uiTextColor); // 【修651】界面配色
        BaneConfig.uiTextDimColor = readInt(properties, "uiTextDimColor", BaneConfig.uiTextDimColor); // 【修651】界面配色
        BaneConfig.uiTextMutedColor = readInt(properties, "uiTextMutedColor", BaneConfig.uiTextMutedColor); // 【修651】界面配色
        BaneConfig.uiAccentColor = readInt(properties, "uiAccentColor", BaneConfig.uiAccentColor); // 【修651】界面配色
        BaneConfig.uiTabSelectedColor = readInt(properties, "uiTabSelectedColor", BaneConfig.uiTabSelectedColor); // 【修651】界面配色
        BaneConfig.uiTabHoverColor = readInt(properties, "uiTabHoverColor", BaneConfig.uiTabHoverColor); // 【修651】界面配色
        BaneConfig.uiTrackColor = readInt(properties, "uiTrackColor", BaneConfig.uiTrackColor); // 【修651】界面配色
        BaneConfig.uiKnobColor = readInt(properties, "uiKnobColor", BaneConfig.uiKnobColor); // 【修651】界面配色
        BaneConfig.uiSearchColor = readInt(properties, "uiSearchColor", BaneConfig.uiSearchColor); // 【修651】界面配色
        BaneConfig.wanyueTextScale = readInt(properties, "wanyueTextScale", BaneConfig.wanyueTextScale); // 【修649】文字放大
        BaneConfig.uiSmooth = readBool(properties, "uiSmooth", BaneConfig.uiSmooth); // 【第32轮修86】
        BaneConfig.fancySword = readBool(properties, "fancySword", BaneConfig.fancySword);
        BaneConfig.hudRescue = readBool(properties, "hudRescue", BaneConfig.hudRescue); // 【修264】
        BaneConfig.shaderLazyLoad = readBool(properties, "shaderLazyLoad", BaneConfig.shaderLazyLoad); // 【修247】
        BaneConfig.swordLightning = readBool(properties, "swordLightning", BaneConfig.swordLightning);
        BaneConfig.swordSpace = readBool(properties, "swordSpace", BaneConfig.swordSpace);
        BaneConfig.swordHoverArc = readBool(properties, "swordHoverArc", BaneConfig.swordHoverArc);
        BaneConfig.tooltipCosmic = readBool(properties, "tooltipCosmic", BaneConfig.tooltipCosmic);
        BaneConfig.hitLightning = readBool(properties, "hitLightning", BaneConfig.hitLightning);
        BaneConfig.hitLightningVisualOnly = readBool(properties, "hitLightningVisualOnly", BaneConfig.hitLightningVisualOnly);
        BaneConfig.hitLightningCount = readInt(properties, "hitLightningCount", BaneConfig.hitLightningCount);
        BaneConfig.hitLightningUseType = readInt(properties, "hitLightningUseType", BaneConfig.hitLightningUseType);
        BaneConfig.hitLightningFlashes = readInt(properties, "hitLightningFlashes", BaneConfig.hitLightningFlashes); // 【第32轮修136】
        BaneConfig.leftClickKill = readBool(properties, "leftClickKill", BaneConfig.leftClickKill);
        // 【20261224】旧配置兼容：HEALTH_ONLY / HEALTH_PIN 统一读成 HEALTH_CHANGE；未知值保持原值。
        try {
            BaneConfig.LeftClickMode parsedLcm = BaneConfig.LeftClickMode.parse(properties.getProperty("leftClickMode"));
            if (parsedLcm != null) {
                BaneConfig.leftClickMode = parsedLcm;
            }
        } catch (Throwable ignored) {
            /* 允许：旧配置枚举解析失败回退原值 */
        }
        BaneConfig.healthTakeover = readBool(properties, "healthTakeover", BaneConfig.healthTakeover);
        // 【CR86a】一局一行 vs 上一局（写 FCL/terminalbane-digest.txt）；默认开，只为"能对账"。
        BaneConfig.sessionDigest = readBool(properties, "sessionDigest", BaneConfig.sessionDigest);
        BaneConfig.combatMaster = readBool(properties, "combatMaster", BaneConfig.combatMaster);
        BaneConfig.allReturnEnabled = readBool(properties, "allReturnEnabled", BaneConfig.allReturnEnabled); // 【修402】
        // 【20261223】回响物语对等开关
        BaneConfig.swordStallFreezePlayers = readBool(properties, "swordStallFreezePlayers", BaneConfig.swordStallFreezePlayers);
        BaneConfig.swordStallWholeDimension = readBool(properties, "swordStallWholeDimension", BaneConfig.swordStallWholeDimension);
        BaneConfig.echoSoftShell = readBool(properties, "echoSoftShell", BaneConfig.echoSoftShell);
        BaneConfig.echoGlobalMixinStrip = readBool(properties, "echoGlobalMixinStrip", BaneConfig.echoGlobalMixinStrip);
        BaneConfig.echoGlobalEventGate = readBool(properties, "echoGlobalEventGate", BaneConfig.echoGlobalEventGate);
        BaneConfig.echoGlobalCallStrip = readBool(properties, "echoGlobalCallStrip", BaneConfig.echoGlobalCallStrip);
        BaneConfig.scrubEntityBooleans = readBool(properties, "scrubEntityBooleans", BaneConfig.scrubEntityBooleans);
        BaneConfig.echoDatapackNullGuard = readBool(properties, "echoDatapackNullGuard", BaneConfig.echoDatapackNullGuard);
        // 【20261224 · task-11】完整回响式拦截 5 开关（默认 true；旧配置缺键时保持默认）
        BaneConfig.echoClinitCatch = readBool(properties, "echoClinitCatch", BaneConfig.echoClinitCatch);
        BaneConfig.echoFmlSink = readBool(properties, "echoFmlSink", BaneConfig.echoFmlSink);
        BaneConfig.echoModelFallback = readBool(properties, "echoModelFallback", BaneConfig.echoModelFallback);
        BaneConfig.echoFieldProtect = readBool(properties, "echoFieldProtect", BaneConfig.echoFieldProtect);
        BaneConfig.echoLoopGuard = readBool(properties, "echoLoopGuard", BaneConfig.echoLoopGuard);
        // 【修966】★去掉"读完之后强制归位为关"★
        //   修423 当年是为了不让人一进游戏就"误开"全返回；代价是**配置/APK/G 键三方全是假开关**：
        //   写 true、点绿、按 G，下一次 load 一律变回 false ⇒ 实测现象是"开了没反应"，且没有任何日志。
        //   现在改为**以配置文件为唯一真源**：默认值仍是 false（BaneConfig.allReturnEnabled=false），
        //   但只要文件里写着 true（或运行期 toggle 后再 save），重启后就是 true。
        //   要重新实现"进游戏强制关"：把下面一行取消注释即可，别再散落到别处。
        try {
            BaneConfig.allReturnLevel = Integer.parseInt(properties.getProperty("allReturnLevel",
                    Integer.toString(BaneConfig.allReturnLevel)).trim());
        } catch (Throwable ignored) {
        }
        BaneConfig.allReturnControllerEnabled = readBool(properties, "allReturnControllerEnabled",
                BaneConfig.allReturnControllerEnabled); // 【修710】全返回控制器
        BaneConfig.allReturnControllerEntityFallback = readBool(properties, "allReturnControllerEntityFallback",
                BaneConfig.allReturnControllerEntityFallback); // 【修711】控制器左键实体回落处决
        // 【新增 · 2026-12-13 / 加强版】背包死亡物品
        BaneConfig.deathTickItemEnabled = readBool(properties, "deathTickItemEnabled",
                BaneConfig.deathTickItemEnabled);
        BaneConfig.deathTickItemPeriodMs = readLong(properties, "deathTickItemPeriodMs",
                BaneConfig.deathTickItemPeriodMs);
        BaneConfig.deathTickItemNoDrop = readBool(properties, "deathTickItemNoDrop",
                BaneConfig.deathTickItemNoDrop);
        BaneConfig.allReturnEntityExperiment = readBool(properties, "allReturnEntityExperiment",
                BaneConfig.allReturnEntityExperiment); // 【修712·实验】实体全返回实验（默认关，高危）
        BaneConfig.allReturnStructuralTargeting = readBool(properties, "allReturnStructuralTargeting",
                BaneConfig.allReturnStructuralTargeting); // 【修713】控制器左键登记结构全返回（默认开）
        BaneConfig.leftClickHitAny = readBool(properties, "leftClickHitAny", BaneConfig.leftClickHitAny); // 【第32轮修139】
        BaneConfig.swordStallClearFx = readBool(properties, "swordStallClearFx", BaneConfig.swordStallClearFx); // 【第32轮修139】
        BaneConfig.swordYaHoldPurge = readBool(properties, "swordYaHoldPurge", BaneConfig.swordYaHoldPurge); // 【第32轮修146】
        BaneConfig.swordYaHoldPurgeLimit = readInt(properties, "swordYaHoldPurgeLimit", BaneConfig.swordYaHoldPurgeLimit); // 【第32轮修146】
        BaneConfig.swordYaHoldClearFx = readBool(properties, "swordYaHoldClearFx", BaneConfig.swordYaHoldClearFx); // 【第32轮修146】
        BaneConfig.swordSwingBroadcast = readBool(properties, "swordSwingBroadcast", BaneConfig.swordSwingBroadcast); // 【第32轮修146】
        BaneConfig.swordSwingBroadcastRange = readDouble(properties, "swordSwingBroadcastRange", BaneConfig.swordSwingBroadcastRange); // 【P1】
        BaneConfig.swordSwingBroadcastMax = (int) readDouble(properties, "swordSwingBroadcastMax", BaneConfig.swordSwingBroadcastMax); // 【P1】
        BaneConfig.swordYaHoldPurgeRadius = readDouble(properties, "swordYaHoldPurgeRadius", BaneConfig.swordYaHoldPurgeRadius); // 【P1】
        BaneConfig.swordPurgeBudgetMs = (int) readDouble(properties, "swordPurgeBudgetMs", BaneConfig.swordPurgeBudgetMs); // 【P1】
        BaneConfig.labMode = readBool(properties, "labMode", BaneConfig.labMode); // 【P1】
        // 【D1/D2 · 2026-10-19】剑契 + 防御档位
        BaneConfig.swordPact = readBool(properties, "swordPact", BaneConfig.swordPact);
        BaneConfig.swordPactSeconds = readDouble(properties, "swordPactSeconds", BaneConfig.swordPactSeconds);
        BaneConfig.swordPactSticky = readBool(properties, "swordPactSticky", BaneConfig.swordPactSticky); // 【CR85】
        BaneConfig.swordInteractKill = readBool(properties, "swordInteractKill", BaneConfig.swordInteractKill); // 【CR85】
        BaneConfig.killFinishHard = readBool(properties, "killFinishHard", BaneConfig.killFinishHard); // 【CR85】
        BaneConfig.killFinishEcho = readBool(properties, "killFinishEcho", BaneConfig.killFinishEcho); // 【CR85】
        BaneConfig.damageMode = (int) readDouble(properties, "damageMode", BaneConfig.damageMode);
        BaneConfig.shieldPoints = readDouble(properties, "shieldPoints", BaneConfig.shieldPoints);
        BaneConfig.shieldRegen = readDouble(properties, "shieldRegen", BaneConfig.shieldRegen);
        BaneConfig.shieldBreakSeconds = readDouble(properties, "shieldBreakSeconds", BaneConfig.shieldBreakSeconds);
        BaneConfig.shieldRefillSeconds = readDouble(properties, "shieldRefillSeconds", BaneConfig.shieldRefillSeconds);
        BaneConfig.swordLaserBeam = readBool(properties, "swordLaserBeam", BaneConfig.swordLaserBeam); // 【第32轮修153】
        BaneConfig.swordStormShield = readBool(properties, "swordStormShield", BaneConfig.swordStormShield); // 【第32轮修153】
        BaneConfig.attackerLedger = readBool(properties, "attackerLedger", BaneConfig.attackerLedger); // 【第32轮修154】
        BaneConfig.dataWriteGuard = readBool(properties, "dataWriteGuard", BaneConfig.dataWriteGuard); // 【第32轮修154】
        BaneConfig.anchorSpawnGuard = readBool(properties, "anchorSpawnGuard", BaneConfig.anchorSpawnGuard); // 【修687】
        BaneConfig.syncTypeGuard = readBool(properties, "syncTypeGuard", BaneConfig.syncTypeGuard); // 【车45CY · 修573】
        BaneConfig.bossBarGate = readBool(properties, "bossBarGate", BaneConfig.bossBarGate); // 【车45CZ · 修574】
        BaneConfig.writerTrace = readBool(properties, "writerTrace", BaneConfig.writerTrace); // 【车45DE · 修577】
        BaneConfig.clientDirectGate = readBool(properties, "clientDirectGate", BaneConfig.clientDirectGate); // 【车45DH · 修579】
        BaneConfig.bridgeSigEnforce = readBool(properties, "bridgeSigEnforce", BaneConfig.bridgeSigEnforce); // 【修990】桥签名强制（默认 false=warn）
        BaneConfig.heavyOnlyInEncounter = readBool(properties, "heavyOnlyInEncounter", BaneConfig.heavyOnlyInEncounter); // 【修993】重手段只在遭遇战内
        BaneConfig.fieldBacktrack = readBool(properties, "fieldBacktrack", BaneConfig.fieldBacktrack); // 【修1001】字段回溯模式
        BaneConfig.fieldAnchor = readBool(properties, "fieldAnchor", BaneConfig.fieldAnchor); // 【修1098】字段锚
        BaneConfig.fieldAnchorSelf = readBool(properties, "fieldAnchorSelf", BaneConfig.fieldAnchorSelf); // 【修1098】字段锚·对玩家
        BaneConfig.fieldAnchorGens = readInt(properties, "fieldAnchorGens", BaneConfig.fieldAnchorGens); // 【修1098】字段锚·代数
        BaneConfig.fieldAnchorStrictRollback = readBool(properties, "fieldAnchorStrictRollback", BaneConfig.fieldAnchorStrictRollback); // 【修1099】字段锚·严格回滚（默认只降不升）
        BaneConfig.fieldStamp = readBool(properties, "fieldStamp", BaneConfig.fieldStamp); // 【修1098】因果戳
        BaneConfig.accessAclEnforceMc = readBool(properties, "accessAclEnforceMc", BaneConfig.accessAclEnforceMc); // 【修1003】写准入：MC 目标真拦
        BaneConfig.clientPurgeServerAuthoritative = readBool(properties, "clientPurgeServerAuthoritative", BaneConfig.clientPurgeServerAuthoritative); // 【修1009】客户端只认服务端移除包
        BaneConfig.loadShedEnabled = readBool(properties, "loadShedEnabled", BaneConfig.loadShedEnabled); // 【车45DK · 修582】
        BaneConfig.antiRecur = readBool(properties, "antiRecur", BaneConfig.antiRecur); // 【车45DO · 修585】
        BaneConfig.serverPacketGate = readBool(properties, "serverPacketGate", BaneConfig.serverPacketGate); // 【车45DU · 修588】
        BaneConfig.serverPacketGateBlock = readBool(properties, "serverPacketGateBlock", BaneConfig.serverPacketGateBlock); // 【车45DU · 修588】
        BaneConfig.crossSession = readBool(properties, "crossSession", BaneConfig.crossSession); // 【车45DW · 修590】
        BaneConfig.outboundGate = readBool(properties, "outboundGate", BaneConfig.outboundGate); // 【车45DW · 修590】
        BaneConfig.critEffect = readBool(properties, "critEffect", BaneConfig.critEffect);
        BaneConfig.attackRange = readDouble(properties, "attackRange", BaneConfig.attackRange);
        BaneConfig.swordSweep = readBool(properties, "swordSweep", BaneConfig.swordSweep);
        BaneConfig.swordEventGateGlobal = readBool(properties, "swordEventGateGlobal", BaneConfig.swordEventGateGlobal);
        BaneConfig.sweepRange = readDouble(properties, "sweepRange", BaneConfig.sweepRange);
        BaneConfig.swordSectorSweep = readBool(properties, "swordSectorSweep", BaneConfig.swordSectorSweep);
        BaneConfig.swordSectorRange = readDouble(properties, "swordSectorRange", BaneConfig.swordSectorRange);
        BaneConfig.swordSectorAngle = readDouble(properties, "swordSectorAngle", BaneConfig.swordSectorAngle);
        BaneConfig.swordSectorMax = readInt(properties, "swordSectorMax", BaneConfig.swordSectorMax);
        BaneConfig.swordBlockInstantBreak = readBool(properties, "swordBlockInstantBreak", BaneConfig.swordBlockInstantBreak);
        BaneConfig.specialRange = readDouble(properties, "specialRange", BaneConfig.specialRange);
        BaneConfig.sneakReleaseSweep = readBool(properties, "sneakReleaseSweep", BaneConfig.sneakReleaseSweep);
        BaneConfig.rightClickClearItems = readBool(properties, "rightClickClearItems", BaneConfig.rightClickClearItems);
        BaneConfig.defenseEnabled = readBool(properties, "defenseEnabled", BaneConfig.defenseEnabled);
        BaneConfig.defenseWhitelistMode = readBool(properties, "defenseWhitelistMode", BaneConfig.defenseWhitelistMode);
        BaneConfig.defenseWhitelist = properties.getProperty("defenseWhitelist", BaneConfig.defenseWhitelist);
        // 【修1282】名单护体开但名单空 ⇒ 回落持剑护体（否则所有人 holding=false、持剑也死），只告警不阻断。
        if (BaneConfig.defenseWhitelistMode
                && (BaneConfig.defenseWhitelist == null || BaneConfig.defenseWhitelist.trim().isEmpty())) {
            try {
                com.terminalbane.TerminalBaneMod.LOGGER.warn(
                        "[修1282] defenseWhitelistMode=true 但 defenseWhitelist 为空 ⇒ 回落为持剑护体（请填名单或关闭名单护体）");
            } catch (Throwable ignored) {
            }
        }
        BaneConfig.objectPurgeEnabled = readBool(properties, "objectPurgeEnabled", BaneConfig.objectPurgeEnabled);   // 【修1061】BlockEntity 对象执法
        // 【修1067】复活粉碎 / BlockEntity 执法可调参数
        BaneConfig.respawnCrusherMaxPerGrave = readInt(properties, "respawnCrusherMaxPerGrave", BaneConfig.respawnCrusherMaxPerGrave);
        BaneConfig.respawnCrusherMaxPerRound = readInt(properties, "respawnCrusherMaxPerRound", BaneConfig.respawnCrusherMaxPerRound);
        BaneConfig.respawnCrusherTtlSec = (long) readDouble(properties, "respawnCrusherTtlSec", BaneConfig.respawnCrusherTtlSec);
        BaneConfig.respawnCrusherRadius = readDouble(properties, "respawnCrusherRadius", BaneConfig.respawnCrusherRadius);
        BaneConfig.objectPurgeRadiusChunks = readInt(properties, "objectPurgeRadiusChunks", BaneConfig.objectPurgeRadiusChunks);
        BaneConfig.objectPurgeMaxPerRound = readInt(properties, "objectPurgeMaxPerRound", BaneConfig.objectPurgeMaxPerRound);
        BaneConfig.configGuard = readBool(properties, "configGuard", BaneConfig.configGuard);   // 【CS43】配置守卫开关
        BaneConfig.counterFloorOff = readBool(properties, "counterFloorOff", BaneConfig.counterFloorOff);   // 【CS43】档位地板开关
        BaneConfig.immuneDamage = readBool(properties, "immuneDamage", BaneConfig.immuneDamage);
        // 【修277】用户点名删除的 12 项手段强制下线（UI 已摘，这里防配置文件复活）
        BaneConfig.swordBeamFx = false;
        BaneConfig.swordShardFx = false;
        BaneConfig.swordGuardOrb = false;
        BaneConfig.swordParryPulse = false;
        BaneConfig.swordDropMultiplier = 1;
        BaneConfig.swordJumpGuard = false;
        BaneConfig.reachBonus = 0.0D;
        BaneConfig.speedBonus = 0.0D;
        BaneConfig.swordLaserBeam = false;
        BaneConfig.swordStormShield = false;
        // BaneConfig.safeSlay（友军保护）：删开关但固定 true——防「借刀杀村民」社会工程（攻防推演 L5③），留防线删开关
        BaneConfig.safeSlay = true;
        // 【修278】锁定目标 / 信息归寂已删（纯辅助/纯便利，用户点名下线）
        BaneConfig.swordLockOn = false;
        BaneConfig.swordDigPickup = false;
        BaneConfig.immuneDeath = readBool(properties, "immuneDeath", BaneConfig.immuneDeath);
        BaneConfig.regenPerTick = (float) readDouble(properties, "regenPerTick", BaneConfig.regenPerTick);
        BaneConfig.clearEffects = readBool(properties, "clearEffects", BaneConfig.clearEffects);
        BaneConfig.fallFireImmune = readBool(properties, "fallFireImmune", BaneConfig.fallFireImmune);
        BaneConfig.holderWard = readBool(properties, "holderWard", BaneConfig.holderWard);
        BaneConfig.holderWardRead = readBool(properties, "holderWardRead", BaneConfig.holderWardRead);
        BaneConfig.healthAlwaysFull = readBool(properties, "healthAlwaysFull", BaneConfig.healthAlwaysFull);
        BaneConfig.holderWardNoRemove = readBool(properties, "holderWardNoRemove", BaneConfig.holderWardNoRemove);
        BaneConfig.holderWardInvuln = readBool(properties, "holderWardInvuln", BaneConfig.holderWardInvuln);
        BaneConfig.armorBreak = readBool(properties, "armorBreak", BaneConfig.armorBreak);
        BaneConfig.wardDeathGuard = readBool(properties, "wardDeathGuard", BaneConfig.wardDeathGuard);
        BaneConfig.profileSentinel = readBool(properties, "profileSentinel", BaneConfig.profileSentinel);
        BaneConfig.exterminate = readBool(properties, "exterminate", BaneConfig.exterminate);
        BaneConfig.cameraGuard = readBool(properties, "cameraGuard", BaneConfig.cameraGuard);
        BaneConfig.cameraGuardRestore = readBool(properties, "cameraGuardRestore", BaneConfig.cameraGuardRestore);
        BaneConfig.archiveWriterTrace = readBool(properties, "archiveWriterTrace", BaneConfig.archiveWriterTrace);
        BaneConfig.qosAuto = readBool(properties, "qosAuto", BaneConfig.qosAuto);
        BaneConfig.comboPierce = readBool(properties, "comboPierce", BaneConfig.comboPierce);
        BaneConfig.deathCard = readBool(properties, "deathCard", BaneConfig.deathCard);
        // 【修737】通用做法 的处决收尾通道（8 键）
        BaneConfig.fakeDeathRead = readBool(properties, "fakeDeathRead", BaneConfig.fakeDeathRead);
        BaneConfig.fakeDeathReadTicks = readInt(properties, "fakeDeathReadTicks", BaneConfig.fakeDeathReadTicks);
        BaneConfig.zeroBounds = readBool(properties, "zeroBounds", BaneConfig.zeroBounds);
        BaneConfig.selectorHide = readBool(properties, "selectorHide", BaneConfig.selectorHide);
        BaneConfig.selectorHideTicks = readInt(properties, "selectorHideTicks", BaneConfig.selectorHideTicks);
        BaneConfig.damageRotation = readBool(properties, "damageRotation", BaneConfig.damageRotation);
        // 【v56 · 参考通用】新增攻击手段开关
        BaneConfig.allDamageTypes = readBool(properties, "allDamageTypes", BaneConfig.allDamageTypes);
        BaneConfig.allDamageTypesCap = readInt(properties, "allDamageTypesCap", BaneConfig.allDamageTypesCap);
        BaneConfig.proxyGetterLock = readBool(properties, "proxyGetterLock", BaneConfig.proxyGetterLock);
        BaneConfig.slopeLethalWrite = readBool(properties, "slopeLethalWrite", BaneConfig.slopeLethalWrite);
        BaneConfig.slopeProbeCap = readInt(properties, "slopeProbeCap", BaneConfig.slopeProbeCap);
        BaneConfig.extinctionPersist = readBool(properties, "extinctionPersist", BaneConfig.extinctionPersist);
        BaneConfig.killStateMachine = readBool(properties, "killStateMachine", BaneConfig.killStateMachine);
        BaneConfig.killStateMachineTicks = readInt(properties, "killStateMachineTicks", BaneConfig.killStateMachineTicks);
        BaneConfig.recursiveHolderExempt = readBool(properties, "recursiveHolderExempt", BaneConfig.recursiveHolderExempt);
        BaneConfig.specialDie = readBool(properties, "specialDie", BaneConfig.specialDie);
        BaneConfig.puppetWard = readBool(properties, "puppetWard", BaneConfig.puppetWard);
        BaneConfig.puppetSwordHit = readBool(properties, "puppetSwordHit", BaneConfig.puppetSwordHit);
        BaneConfig.puppetVoidRescue = readBool(properties, "puppetVoidRescue", BaneConfig.puppetVoidRescue);
        BaneConfig.dropDedupe = readBool(properties, "dropDedupe", BaneConfig.dropDedupe);
        BaneConfig.spawnOnlyModded = readBool(properties, "spawnOnlyModded", BaneConfig.spawnOnlyModded);
        BaneConfig.sovereigntySealEnabled = readBool(properties, "sovereigntySealEnabled", BaneConfig.sovereigntySealEnabled);
        BaneConfig.timeStopEnabled = readBool(properties, "timeStopEnabled", BaneConfig.timeStopEnabled);
        BaneConfig.nullifierAuraEnabled = readBool(properties, "nullifierAuraEnabled", BaneConfig.nullifierAuraEnabled);
        BaneConfig.nullifierPrimeEnabled = readBool(properties, "nullifierPrimeEnabled", BaneConfig.nullifierPrimeEnabled);
        BaneConfig.nullifierGodEnabled = readBool(properties, "nullifierGodEnabled", BaneConfig.nullifierGodEnabled);
        BaneConfig.dangerousResearchEnabled = readBool(properties, "dangerousResearchEnabled", BaneConfig.dangerousResearchEnabled);
        // 【修1078】攻击链分段开关
        BaneConfig.atkPeelShell = readBool(properties, "atkPeelShell", BaneConfig.atkPeelShell);
        BaneConfig.atkWallBreak = readBool(properties, "atkWallBreak", BaneConfig.atkWallBreak);
        BaneConfig.atkTrueDamage = readBool(properties, "atkTrueDamage", BaneConfig.atkTrueDamage);
        BaneConfig.atkHealthWrite = readBool(properties, "atkHealthWrite", BaneConfig.atkHealthWrite);
        BaneConfig.atkForceDeath = readBool(properties, "atkForceDeath", BaneConfig.atkForceDeath);
        BaneConfig.atkForceErase = readBool(properties, "atkForceErase", BaneConfig.atkForceErase);
        BaneConfig.atkSuppressRegister = readBool(properties, "atkSuppressRegister", BaneConfig.atkSuppressRegister);
        BaneConfig.atkLedgerOwe = readBool(properties, "atkLedgerOwe", BaneConfig.atkLedgerOwe);   // 【修1080】欠账补刀总闸
        // 【修1078】防御链分段开关
        BaneConfig.defBadEffectsClear = readBool(properties, "defBadEffectsClear", BaneConfig.defBadEffectsClear);
        BaneConfig.respawnCrusherEnabled = readBool(properties, "respawnCrusherEnabled", BaneConfig.respawnCrusherEnabled);
        BaneConfig.wipeSentinelEnabled = readBool(properties, "wipeSentinelEnabled", BaneConfig.wipeSentinelEnabled);
        BaneConfig.defHeartbeat = readBool(properties, "defHeartbeat", BaneConfig.defHeartbeat);
        BaneConfig.memoryReconcile = readBool(properties, "memoryReconcile", BaneConfig.memoryReconcile);
        BaneConfig.agentDrillHint = properties.getProperty("agentDrillHint", BaneConfig.agentDrillHint);
        BaneConfig.mixinGateOff = properties.getProperty("mixinGateOff", BaneConfig.mixinGateOff); // 【修626-CS】Mixin 逐项关闭
        BaneConfig.freezeAnimatedTextures = readBool(properties, "freezeAnimatedTextures", BaneConfig.freezeAnimatedTextures); // 【修626-CS12】冻结动画纹理
        BaneConfig.inventorySpillGate = readBool(properties, "inventorySpillGate", BaneConfig.inventorySpillGate);
        BaneConfig.threadChurnBackoff = readBool(properties, "threadChurnBackoff", BaneConfig.threadChurnBackoff);
        BaneConfig.threadChurnHardActs = readInt(properties, "threadChurnHardActs", BaneConfig.threadChurnHardActs);
        BaneConfig.threadChurnNoBackoffTokens = properties.getProperty("threadChurnNoBackoffTokens", BaneConfig.threadChurnNoBackoffTokens);
        BaneConfig.playerTpGate = readBool(properties, "playerTpGate", BaneConfig.playerTpGate);
        BaneConfig.screenPurge = readBool(properties, "screenPurge", BaneConfig.screenPurge);
        BaneConfig.screenPurgeHideHud = readBool(properties, "screenPurgeHideHud", BaneConfig.screenPurgeHideHud);
        BaneConfig.itemQuarantine = readBool(properties, "itemQuarantine", BaneConfig.itemQuarantine);
        BaneConfig.itemQuarantineKeep = properties.getProperty("itemQuarantineKeep", BaneConfig.itemQuarantineKeep);
        BaneConfig.itemQuarantineOnHealthWrite = readBool(properties, "itemQuarantineOnHealthWrite",
                BaneConfig.itemQuarantineOnHealthWrite); // 【修716】写血命中也清包（默认关）
        BaneConfig.deathItemSweep = readBool(properties, "deathItemSweep", BaneConfig.deathItemSweep);
        // 【修850】改血：兜底开关 + 写入轮数
        BaneConfig.healthOnlyForce = readBool(properties, "healthOnlyForce", BaneConfig.healthOnlyForce);
        BaneConfig.swordHealthOnly = readBool(properties, "swordHealthOnly", BaneConfig.swordHealthOnly);
        BaneConfig.preemptAssault = readBool(properties, "preemptAssault", BaneConfig.preemptAssault); // 【修973】
        BaneConfig.allReturnExperimentClasses = properties.getProperty("allReturnExperimentClasses",
                BaneConfig.allReturnExperimentClasses == null ? "" : BaneConfig.allReturnExperimentClasses).trim(); // 【修974】
        BaneConfig.swordAttackMode = readInt(properties, "swordAttackMode", BaneConfig.swordAttackMode);
        // 【20261224】旧配置归一：leftClickMode(HEALTH_ONLY/HEALTH_PIN) / swordAttackMode=1或2 / swordHealthOnly=true
        //   任一指向改血 ⇒ 统一 HEALTH_CHANGE，并把兼容键钉成 swordAttackMode=1、swordHealthOnly=true；
        //   否则归 EXECUTE 且兼容键=0/false（避免启动后 syncSwordMode 反向覆盖）。
        BaneConfig.normalizeHealthMode();
        BaneConfig.terminalModeIndex = readInt(properties, "terminalModeIndex", BaneConfig.terminalModeIndex);
        BaneConfig.terminalLastIndex = readInt(properties, "terminalLastIndex", BaneConfig.terminalLastIndex);
        BaneConfig.healthBarOnAim = readBool(properties, "healthBarOnAim", BaneConfig.healthBarOnAim);
        BaneConfig.repeatActionBrake = readBool(properties, "repeatActionBrake", BaneConfig.repeatActionBrake);
        BaneConfig.logNoiseFilter = readBool(properties, "logNoiseFilter", BaneConfig.logNoiseFilter);
        BaneConfig.healthOnlyRounds = readInt(properties, "healthOnlyRounds", BaneConfig.healthOnlyRounds);
        BaneConfig.containerSweep = readBool(properties, "containerSweep", BaneConfig.containerSweep);
        BaneConfig.containerStaticScan = readBool(properties, "containerStaticScan", BaneConfig.containerStaticScan);
        BaneConfig.customPayloadGate = readBool(properties, "customPayloadGate", BaneConfig.customPayloadGate);
        BaneConfig.payloadGatePerSec = readInt(properties, "payloadGatePerSec", BaneConfig.payloadGatePerSec);
        BaneConfig.trustPublicFlags = readBool(properties, "trustPublicFlags", BaneConfig.trustPublicFlags);
        BaneConfig.safeMode = readBool(properties, "safeMode", BaneConfig.safeMode);
        // 【2026-10-21】★安全模式必须与 mixin/agent 同源★
        //   原实现只读配置文件：WorldHealthCanary 写 marker 后，下一局 SafeModeMixinPlugin 会跳过全部 mixin、
        //   agent 也会停手，但 mod 运行期仍按 BaneConfig.safeMode=false 继续动手 ⇒ “半安全模式”。
        //   这里把 marker / 系统属性并入同一个 BaneConfig.safeMode；配置文件仍可独立打开安全模式。
        try {
            if (!BaneConfig.safeMode && SafeMode.externalRequested()) {
                BaneConfig.safeMode = true;
                System.out.println("[TerminalBane-配置审计] 检测到安全模式 marker/系统属性 ⇒ mod 侧 BaneConfig.safeMode=true"
                        + "（mixin、agent、运行期三层同口径）");
            }
        } catch (Throwable ignored) {
            /* 允许：读取 marker/属性失败时按配置文件值处理（不能因读不到就把功能全关） */
        }
        BaneConfig.fxLevel = readInt(properties, "fxLevel", BaneConfig.fxLevel);
        BaneConfig.mixinAttack = readBool(properties, "mixinAttack", BaneConfig.mixinAttack);
        BaneConfig.mixinDefense = readBool(properties, "mixinDefense", BaneConfig.mixinDefense);
        BaneConfig.mixinObserve = readBool(properties, "mixinObserve", BaneConfig.mixinObserve);
        BaneConfig.interceptionTier = readInt(properties, "interceptionTier", BaneConfig.interceptionTier);
        BaneConfig.containerSweepDepth = (int) readDouble(properties, "containerSweepDepth", BaneConfig.containerSweepDepth);
        BaneConfig.deathItemSweepMs = (int) readDouble(properties, "deathItemSweepMs", BaneConfig.deathItemSweepMs);
        BaneConfig.deathItemTokens = properties.getProperty("deathItemTokens", BaneConfig.deathItemTokens);
        BaneConfig.deathItemOffenders = properties.getProperty("deathItemOffenders", BaneConfig.deathItemOffenders);
        BaneConfig.wardenKeeper = readBool(properties, "wardenKeeper", BaneConfig.wardenKeeper);
        BaneConfig.lagLedger = readBool(properties, "lagLedger", BaneConfig.lagLedger);
        BaneConfig.puppetAnchor = readBool(properties, "puppetAnchor", BaneConfig.puppetAnchor); // 【车45EZ ·修616】傀儡锚定
        // ==================================================================================
        // 【车45FB ·修619】★补漏 19 键★：这些布尔字段过去**既不在 save() 也不在 load()** 里
        //   ⇒ 界面「全开①…⑫」能点到它们，但保存不生效、重启回默认（用户报“点保存没保存”的根因之一）。
        // ==================================================================================
        BaneConfig.fieldIsolation = readBool(properties, "fieldIsolation", BaneConfig.fieldIsolation);
        BaneConfig.fieldIsolationRewrite = readBool(properties, "fieldIsolationRewrite", BaneConfig.fieldIsolationRewrite);
        BaneConfig.fieldReconcile = readBool(properties, "fieldReconcile", BaneConfig.fieldReconcile); // 【CR88a】
        BaneConfig.readTrap = readBool(properties, "readTrap", BaneConfig.readTrap); // 【CR88b · A5】
        BaneConfig.eventCancelAudit = readBool(properties, "eventCancelAudit", BaneConfig.eventCancelAudit); // 【CR88d · K5】
        BaneConfig.eventUncancelGuard = readBool(properties, "eventUncancelGuard", BaneConfig.eventUncancelGuard); // 【修690 D5】
        BaneConfig.trueHealth = readBool(properties, "trueHealth", BaneConfig.trueHealth); // 【修690 A2】
        BaneConfig.deepHealthCoverage = readBool(properties, "deepHealthCoverage", BaneConfig.deepHealthCoverage); // 【修1248】
        BaneConfig.deepRemovalCoverage = readBool(properties, "deepRemovalCoverage", BaneConfig.deepRemovalCoverage); // 【修1248】
        // 【修1270 通用做法】攻防增强开关
        BaneConfig.superStyleAdaptive = readBool(properties, "superStyleAdaptive", BaneConfig.superStyleAdaptive);
        BaneConfig.superStyleAdaptiveGain = (float) readDouble(properties, "superStyleAdaptiveGain", BaneConfig.superStyleAdaptiveGain);
        BaneConfig.superStyleReflect = readBool(properties, "superStyleReflect", BaneConfig.superStyleReflect);
        BaneConfig.superStyleReflectRatio = (float) readDouble(properties, "superStyleReflectRatio", BaneConfig.superStyleReflectRatio);
        BaneConfig.superStyleAreaDecay = readBool(properties, "superStyleAreaDecay", BaneConfig.superStyleAreaDecay);
        BaneConfig.superStyleAreaRadius = readDouble(properties, "superStyleAreaRadius", BaneConfig.superStyleAreaRadius);
        BaneConfig.superStyleAreaExecute = readBool(properties, "superStyleAreaExecute", BaneConfig.superStyleAreaExecute);
        BaneConfig.superStyleAreaExecuteRadius = readDouble(properties, "superStyleAreaExecuteRadius", BaneConfig.superStyleAreaExecuteRadius);
        BaneConfig.superStyleRemovalLoop = readBool(properties, "superStyleRemovalLoop", BaneConfig.superStyleRemovalLoop);
        BaneConfig.readbackChain = readBool(properties, "readbackChain", BaneConfig.readbackChain);
        BaneConfig.sustainedPressure = readBool(properties, "sustainedPressure", BaneConfig.sustainedPressure);
        BaneConfig.maxHealthTactic = readBool(properties, "maxHealthTactic", BaneConfig.maxHealthTactic);
        BaneConfig.deathVerdict = readBool(properties, "deathVerdict", BaneConfig.deathVerdict);
        BaneConfig.superStyleClamp = readBool(properties, "superStyleClamp", BaneConfig.superStyleClamp);
        BaneConfig.removedStateSeal = readBool(properties, "removedStateSeal", BaneConfig.removedStateSeal); // 【修690 A3】
        BaneConfig.iterationVisibility = readBool(properties, "iterationVisibility", BaneConfig.iterationVisibility); // 【修690 A6】
        BaneConfig.synchedReadGuard = readBool(properties, "synchedReadGuard", BaneConfig.synchedReadGuard); // 【修690 D6】
        BaneConfig.tagSentinel = readBool(properties, "tagSentinel", BaneConfig.tagSentinel); // 【CR88d · K6】
        BaneConfig.tagSentinelPositive = readBool(properties, "tagSentinelPositive", BaneConfig.tagSentinelPositive); // 【tbred B1】
        BaneConfig.capabilityAudit = readBool(properties, "capabilityAudit", BaneConfig.capabilityAudit); // 【CR88d · K7】
        BaneConfig.capabilityAuditScore = readBool(properties, "capabilityAuditScore", BaneConfig.capabilityAuditScore); // 【tbred B2】
        BaneConfig.eventArbiter = readBool(properties, "eventArbiter", BaneConfig.eventArbiter); // 【tbred B3】
        BaneConfig.identityAudit = readBool(properties, "identityAudit", BaneConfig.identityAudit); // 【CR88d · A10】
        BaneConfig.entryProbe = readBool(properties, "entryProbe", BaneConfig.entryProbe); // 【CR88f · B6】
        BaneConfig.combatDiag = readBool(properties, "combatDiag", BaneConfig.combatDiag); // 【修1032】战斗诊断输出到聊天栏
        BaneConfig.immortalCustody = readBool(properties, "immortalCustody", BaneConfig.immortalCustody); // 【修1037】篡改型Boss收容
        BaneConfig.immortalRenderHide = readBool(properties, "immortalRenderHide", BaneConfig.immortalRenderHide); // 【修1114】不死类渲染屏蔽（false=可见）
        BaneConfig.hideModMobRender = readBool(properties, "hideModMobRender", BaneConfig.hideModMobRender); // 【修1116】屏蔽所有模组生物渲染
        BaneConfig.swallowRealDeath = readBool(properties, "swallowRealDeath", BaneConfig.swallowRealDeath); // 【修1120】持剑时连真死界面一起吞
        BaneConfig.goldenNoDeath = readBool(properties, "goldenNoDeath", BaneConfig.goldenNoDeath); // 【修1139】金身档不允许死
        BaneConfig.goldenTwinGuard = readBool(properties, "goldenTwinGuard", BaneConfig.goldenTwinGuard); // 【修1140】金身双影子
        BaneConfig.bodyProofGuard = readBool(properties, "bodyProofGuard", BaneConfig.bodyProofGuard); // 【修1141】函数体完整性证明
        BaneConfig.screenBanGuard = readBool(properties, "screenBanGuard", BaneConfig.screenBanGuard); // 【修1121】封禁反复弹出的第三方界面
        BaneConfig.pickInvisibleGuard = readBool(properties, "pickInvisibleGuard", BaneConfig.pickInvisibleGuard); // 【修1125】看不见=选不中（准星/交互排除不可见目标）
        BaneConfig.swapOverlay = readBool(properties, "swapOverlay", BaneConfig.swapOverlay);
        BaneConfig.superForceRender = readBool(properties, "superForceRender", BaneConfig.superForceRender);
        BaneConfig.allReturnSwap = readBool(properties, "allReturnSwap", BaneConfig.allReturnSwap);
        BaneConfig.commandGuard = readBool(properties, "commandGuard", BaneConfig.commandGuard);
        BaneConfig.commandGuardBlock = readBool(properties, "commandGuardBlock", BaneConfig.commandGuardBlock);
        BaneConfig.lethalCommandBlock = readBool(properties, "lethalCommandBlock", BaneConfig.lethalCommandBlock);
        BaneConfig.lethalCommands = properties.getProperty("lethalCommands", BaneConfig.lethalCommands);
        // 【20261227 · 缺口补齐 C-A~C-F】
        BaneConfig.registrySelfHeal = readBool(properties, "registrySelfHeal", BaneConfig.registrySelfHeal);
        BaneConfig.registryQueryFallback = readBool(properties, "registryQueryFallback", BaneConfig.registryQueryFallback);
        BaneConfig.swordLock = readBool(properties, "swordLock", BaneConfig.swordLock);
        BaneConfig.externalCommandGuard = readBool(properties, "externalCommandGuard", BaneConfig.externalCommandGuard);
        BaneConfig.externalCommandRoots = properties.getProperty("externalCommandRoots", BaneConfig.externalCommandRoots);
        BaneConfig.externalCommandGuardAllow = properties.getProperty("externalCommandGuardAllow", BaneConfig.externalCommandGuardAllow);
        BaneConfig.killSiteSeal = readBool(properties, "killSiteSeal", BaneConfig.killSiteSeal);
        BaneConfig.killSiteSealRadius = readDouble(properties, "killSiteSealRadius", BaneConfig.killSiteSealRadius);
        BaneConfig.killSiteSealTtlMs = readInt(properties, "killSiteSealTtlMs", BaneConfig.killSiteSealTtlMs);
        BaneConfig.killSiteSealSweepPerTick = readInt(properties, "killSiteSealSweepPerTick", BaneConfig.killSiteSealSweepPerTick);
        BaneConfig.removalReplay = readBool(properties, "removalReplay", BaneConfig.removalReplay);
        BaneConfig.removalReplayMaxTargets = readInt(properties, "removalReplayMaxTargets", BaneConfig.removalReplayMaxTargets);
        BaneConfig.removalReplayPacketsPerTick = readInt(properties, "removalReplayPacketsPerTick", BaneConfig.removalReplayPacketsPerTick);
        BaneConfig.spawnFieldGuard = readBool(properties, "spawnFieldGuard", BaneConfig.spawnFieldGuard);
        BaneConfig.nearbyTypeScanRange = readInt(properties, "nearbyTypeScanRange", BaneConfig.nearbyTypeScanRange);
        BaneConfig.spawnFieldRadius = readInt(properties, "spawnFieldRadius", BaneConfig.spawnFieldRadius);
        BaneConfig.nearbyTypeBanPersist = readBool(properties, "nearbyTypeBanPersist", BaneConfig.nearbyTypeBanPersist);
        BaneConfig.returnPlaceGuard = readBool(properties, "returnPlaceGuard", BaneConfig.returnPlaceGuard);
        BaneConfig.returnPlaceMaxLoops = readInt(properties, "returnPlaceMaxLoops", BaneConfig.returnPlaceMaxLoops);
        BaneConfig.wardHoldGraceMs = readInt(properties, "wardHoldGraceMs", BaneConfig.wardHoldGraceMs);
        // 【修662】盟友 mod 名单 + 无限 NBT 获取器（两键都必须读，否则界面拨了不生效 / 重启回默认）
        BaneConfig.allyMods = properties.getProperty("allyMods", BaneConfig.allyMods == null ? "" : BaneConfig.allyMods);

        // 【修662】名单一读到就推给桥：太极的自我 attach 发生在很早的构造期，
        //   等"下次 tick"再推就等于没推（它已经被 isDangerousReflectTarget165 拦掉了）。
        try {
            HookBridge.setAllyMods(BaneConfig.allyMods);
            // 【修1024】原生层拦截开关：唯执行点读 HookBridge.nativeDeny，配置回读后必须同步
            //   （旧版只在死代码 commonSetup 里推 ⇒ UI/配置文件改了都不生效）
            HookBridge.setNativeDeny(BaneConfig.nativeDeny);
        } catch (Throwable ignored) {
            /* 允许：桥尚未初始化时推送失败无害；TerminalBaneMod.onModSetup 的迁移任务还会再推 */
        }
        BaneConfig.nbtSourceEnabled = readBool(properties, "nbtSourceEnabled", BaneConfig.nbtSourceEnabled);
        BaneConfig.nbtSourceMaxCount = readInt(properties, "nbtSourceMaxCount", BaneConfig.nbtSourceMaxCount);
        BaneConfig.fakeHolderHealth = readInt(properties, "fakeHolderHealth", BaneConfig.fakeHolderHealth);
        BaneConfig.fakeHolderName = properties.getProperty("fakeHolderName", BaneConfig.fakeHolderName);
        BaneConfig.fakeHolderInvulnerable = readBool(properties, "fakeHolderInvulnerable", BaneConfig.fakeHolderInvulnerable);
        BaneConfig.dummyHealth = (int) readDouble(properties, "dummyHealth", BaneConfig.dummyHealth);
        BaneConfig.dummyArmor = (int) readDouble(properties, "dummyArmor", BaneConfig.dummyArmor);
        BaneConfig.dummyInvulnerable = readBool(properties, "dummyInvulnerable", BaneConfig.dummyInvulnerable);
        BaneConfig.dummyNoDeath = readBool(properties, "dummyNoDeath", BaneConfig.dummyNoDeath);
        BaneConfig.dummyKnockbackProof = readBool(properties, "dummyKnockbackProof", BaneConfig.dummyKnockbackProof);
        BaneConfig.dummyRegen = readDouble(properties, "dummyRegen", BaneConfig.dummyRegen);
        BaneConfig.dummyInvisible = readBool(properties, "dummyInvisible", BaneConfig.dummyInvisible);
        BaneConfig.dummyName = str(properties.getProperty("dummyName", BaneConfig.dummyName));
        BaneConfig.dummySwordWard = readBool(properties, "dummySwordWard", BaneConfig.dummySwordWard);
        BaneConfig.dummyDamageLog = readBool(properties, "dummyDamageLog", BaneConfig.dummyDamageLog);
        BaneConfig.dummyDeathBroadcast = readBool(properties, "dummyDeathBroadcast", BaneConfig.dummyDeathBroadcast);
        BaneConfig.dummyHitBroadcast = readBool(properties, "dummyHitBroadcast", BaneConfig.dummyHitBroadcast);
        BaneConfig.dummyStats = readBool(properties, "dummyStats", BaneConfig.dummyStats);
        BaneConfig.fakeHolderVisible = readBool(properties, "fakeHolderVisible", BaneConfig.fakeHolderVisible);
        BaneConfig.bareSwordWard = readBool(properties, "bareSwordWard", BaneConfig.bareSwordWard); // 【修1018】裸靶带剑免死
        BaneConfig.attrBaselineFix = readBool(properties, "attrBaselineFix", BaneConfig.attrBaselineFix);
        BaneConfig.swordIdentityFix = readBool(properties, "swordIdentityFix", BaneConfig.swordIdentityFix);
        BaneConfig.modeGuardFix = readBool(properties, "modeGuardFix", BaneConfig.modeGuardFix);
        BaneConfig.serverObjectGuard = readBool(properties, "serverObjectGuard", BaneConfig.serverObjectGuard);
        BaneConfig.abilityBaselineFix = readBool(properties, "abilityBaselineFix", BaneConfig.abilityBaselineFix);
        BaneConfig.worldReadGuard = readBool(properties, "worldReadGuard", BaneConfig.worldReadGuard);
        BaneConfig.lightSentry = readBool(properties, "lightSentry", BaneConfig.lightSentry);
        BaneConfig.renderObjectGuard = readBool(properties, "renderObjectGuard", BaneConfig.renderObjectGuard);
        BaneConfig.inputFaceGuard = readBool(properties, "inputFaceGuard", BaneConfig.inputFaceGuard);
        BaneConfig.containerObjectGuard = readBool(properties, "containerObjectGuard", BaneConfig.containerObjectGuard);
        BaneConfig.worldGenGuard = readBool(properties, "worldGenGuard", BaneConfig.worldGenGuard);
        BaneConfig.playerIdentityGuard = readBool(properties, "playerIdentityGuard", BaneConfig.playerIdentityGuard);
        // 【修1088】实体压力层（此前只加了字段没加读写 ⇒ 重启永远回默认，coverage 一直报缺）
        BaneConfig.distanceSpoof = readBool(properties, "distanceSpoof", BaneConfig.distanceSpoof);
        BaneConfig.attributeSuppress = readBool(properties, "attributeSuppress", BaneConfig.attributeSuppress);
        BaneConfig.aiDisarm = readBool(properties, "aiDisarm", BaneConfig.aiDisarm);
        // 【修1091】同族四个面：属性 modifier / 药水效果 / NBT 状态键 / tick 冻结（+ Capability 只读侦察）
        BaneConfig.attributePurge = readBool(properties, "attributePurge", BaneConfig.attributePurge);
        BaneConfig.attributeMaxHealthZero = readBool(properties, "attributeMaxHealthZero", BaneConfig.attributeMaxHealthZero);
        BaneConfig.effectStrip = readBool(properties, "effectStrip", BaneConfig.effectStrip);
        BaneConfig.nbtStateScrub = readBool(properties, "nbtStateScrub", BaneConfig.nbtStateScrub);
        BaneConfig.capabilityRecon = readBool(properties, "capabilityRecon", BaneConfig.capabilityRecon);
        BaneConfig.opponentTickFreeze = readBool(properties, "opponentTickFreeze", BaneConfig.opponentTickFreeze);
 // 【车45EY ·修615】卡顿归因台账（tick间隔/帧率/堆/最近重活）
        BaneConfig.hitCounter = readBool(properties, "hitCounter", BaneConfig.hitCounter);
        BaneConfig.critStrength = readEnum(properties, "critStrength", BaneConfig.CritStrength.class, BaneConfig.critStrength);
        // ==================================================================================
        // 【车45ET · 修610】★一次性开关归位★（本车两个症状的"环境成因"就在这里）
        //  ① `BaneConfig.puppetWard=false`（旧配置残留）⇒ 傀儡/宠物轻神躯 + 同伴防删（修602/605/608 三层）**全哑火**
        //     ⇒ 剑御傀儡被别的模组（如无尽混沌 `ManaitaSwordGod#removeEntity` 的 wipe）抹掉，
        //     只剩「傀儡哨兵」事后重建（日志 14:10:25~14:11:30 连续 ×1..×5）。
        //  ② `BaneConfig.rendererMute=false`（旧配置残留）⇒ 「修303 渲染哑火（分发表换空渲染器）」与
        //     「修326 渲染闸门·桥（tbRender）」**两条通道同时关闭** ⇒ 超级史蒂夫的模型照画（=“渲染没杀掉”）。
        //  这两把开关的**代码默认值**早就改成 true 了，但配置文件里那份 false 一路带到今天 ⇒ 本车归位一次并写盘。
        //  归位标记 `true` 一并落盘 ⇒ 之后你在菜单里怎么关都行，绝不会被再改回去（保留逃生闸语义）。
        try {
            // 【修626-BO】原 selfCheckSnap 的自愈块（键已删，恒真 ⇒ 死代码，已移除）
        } catch (Throwable ignored) {
        }
    
        // 【2026-10-21 · CR72】配置版本 + 旧上帝档迁移：
        //   旧配置没有 BaneConfig.configVersion，且五个键刚好是旧默认（0/999/64/128/256）⇒ 一次性切到实战档并落盘。
        //   不是这组旧默认的自定义配置**不改值**，只补版本号；下次 save 时写入。
        if (loadedVersion < BaneConfig.CURRENT_CONFIG_VERSION) {
            try {
                // 【修966】去掉 v4 的"强制关掉 attackFakePlayers"迁移。
                //   原意是保护假人诱饵，实际效果是：旧存档里的 attackFakePlayers=true 被静默改 false，
                //   之后"假玩家打不掉"查十轮也查不出（配置层改的，日志里只有一条迁移 INFO）。
                //   保护假人诱饵的**运行期判据**在 CombatPolicy（isOurs 且非裸靶 ⇒ DENY），不靠这里。
                boolean migrated = BaneConfig.applyLegacyMigrationIfNeeded();
                if (file.isFile()) {
                    save();
                }
                // 【审查修复 2026-12-01】v6 的安全归位必须**说出来**：
                //   被改掉的每个键都列在 note 里，别再重演"配置层偷偷改值、查十轮查不出"（修966）。
                String note = BaneConfig.lastMigrationNote();
                if (note != null && !note.isEmpty()) {
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                            "[TerminalBane] [配置迁移] {}（configVersion {} → {}）",
                            note, loadedVersion, BaneConfig.CURRENT_CONFIG_VERSION);
                } else {
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                            "[TerminalBane] [配置迁移] {}（BaneConfig.configVersion {} → {}）",
                            migrated ? "旧上帝档已切到实战档" : "旧配置只补版本号，未改已有值",
                            loadedVersion, BaneConfig.CURRENT_CONFIG_VERSION);
                }
            } catch (Throwable t) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [配置迁移] 失败（保留内存值）：{}", t.toString());
            }
        }

        // 【修976】★配置键校验：拼错的键不再静默失效★
        //   实机反复踩的坑：properties 里写了 `attackOwnEntites`（少个 i），代码读 `attackOwnEntities`
        //   ⇒ 静默用默认值，界面和实际行为不一致，查十轮才发现在拼写上。
        //   已知键表由 save() 收集（它会把所有认识的键写进 Properties）；首次启动表为空时跳过校验。
        try {
            if (!KNOWN_KEYS.isEmpty() && properties != null) {
                java.util.List<String> unknown = new java.util.ArrayList<String>();
                for (String k : properties.stringPropertyNames()) {
                    if (!KNOWN_KEYS.contains(k)) {
                        unknown.add(k);
                    }
                }
                if (!unknown.isEmpty()) {
                    java.util.Collections.sort(unknown);
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < Math.min(12, unknown.size()); i++) {
                        if (i > 0) {
                            sb.append('、');
                        }
                        sb.append(unknown.get(i));
                    }
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                            "[TerminalBane] 【修976 配置键】有 {} 个键代码不认识（拼错？已废弃？）⇒ 这些键不会生效：{}{}",
                            Integer.valueOf(unknown.size()), sb,
                            unknown.size() > 12 ? " …" : "");
                    UNKNOWN_KEYS = unknown.size();
                }
            }
        } catch (Throwable ignored) {
            /* 允许：校验失败不影响加载 */
        }
        BaneConfig.applyFxLevel();   // 【修626-BN】特效档位（-1 = 不干预）
        if (uiPaletteMigrated && file.isFile()) save(); // 修653：全部字段读完后再持久化 UI 迁移
        // 【修974】恢复"全返回实验白名单"（原来只在内存里，重启就清空 ⇒ 每次实测都要手动放行一遍）
        try {
            int n = com.terminalbane.core.AllReturn.restoreExperiment(BaneConfig.allReturnExperimentClasses);
            if (n > 0) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                        "[TerminalBane] 【修974】已恢复全返回实验白名单 {} 条（含前缀规则）", Integer.valueOf(n));
            }
        } catch (Throwable ignored) {
            /* 允许：恢复失败不影响配置加载 */
        }
    }

/** 【修976】已知配置键（由 save() 收集；用于"拼错的键"校验）。 */
    private static final java.util.Set<String> KNOWN_KEYS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 上一次校验发现的不认识键数量（现场按钮用）。 */
    private static volatile int UNKNOWN_KEYS = 0;

    /** 一行摘要（现场/自检用）。 */
    public static String configKeyLine() {
        return UNKNOWN_KEYS == 0 ? "配置键=全部认识" : ("配置键=有" + UNKNOWN_KEYS + "个不认识");
    }

public static boolean save() {
        Properties properties = new Properties();
        // 【20261226】快照引用：只有配置界面打开期间（beginUiBaseline 之后）非空
        Properties uiBase = UI_BASE;
        // 【修1215】保存留痕：写盘前先克隆旧内容，写完把"变了哪几项"打一行，
        //   下次再有人说"改了重启又回去"，日志能直接证明文件到底有没有变。
        Properties before = null;
        // 【车45FB ·修619】★先并入现有文件★：save() 原来是“新建 Properties + store” ⇒
        //   只写自己认识的键，**未知/历史键会被整行抹掉**（“可读不可存”事故家族的根因）。
        //   现在把现有键值先 load 进来，再覆盖式 set 我们的键 ⇒ 版本升级/漏键都不再丢数据。
        try {
            File prev = BaneConfig.file();
            if (prev != null && prev.isFile()) {
                try (java.io.Reader in = new java.io.InputStreamReader(
                        new FileInputStream(prev), java.nio.charset.StandardCharsets.UTF_8)) {
                    properties.load(in);
                    before = (Properties) properties.clone();
                }
            }
        } catch (Throwable ignored) {
        }
        properties.setProperty("clientHooks", Boolean.toString(BaneConfig.clientHooks)); // 【车45CF ·修565】
        properties.setProperty("commandWindowIsolation", Boolean.toString(BaneConfig.commandWindowIsolation)); // 【2026-12-18】
        properties.setProperty("bytecodeGuardEnabled", Boolean.toString(BaneConfig.bytecodeGuardEnabled));
        properties.setProperty("threadIntercept", Boolean.toString(BaneConfig.threadIntercept));
        properties.setProperty("tcclGuard", Boolean.toString(BaneConfig.tcclGuard));
        properties.setProperty("watchdog", Boolean.toString(BaneConfig.watchdog));
        properties.setProperty("guardPulseReport", Boolean.toString(BaneConfig.guardPulseReport)); // 【车45BJ ·修554】
        properties.setProperty("techScan", Boolean.toString(BaneConfig.techScan));
        properties.setProperty("clientObjectGuard", Boolean.toString(BaneConfig.clientObjectGuard));
        properties.setProperty("breakCustomDefense", Boolean.toString(BaneConfig.breakCustomDefense));
        properties.setProperty("muteWitherSounds", Boolean.toString(BaneConfig.muteWitherSounds)); // 【第32轮修202】
        properties.setProperty("respawnLock", Boolean.toString(BaneConfig.respawnLock)); // 【第32轮修204】
        properties.setProperty("storeSentinel", Boolean.toString(BaneConfig.storeSentinel)); // 【第32轮修214】
        properties.setProperty("storePersist", Boolean.toString(BaneConfig.storePersist)); // 【第32轮修214】
        properties.setProperty("storeObserve", Boolean.toString(BaneConfig.storeObserve)); // 【第32轮修214】
        properties.setProperty("lifeSourceTrace", Boolean.toString(BaneConfig.lifeSourceTrace)); // 【第32轮修216】
        properties.setProperty("idlePatrol", Boolean.toString(BaneConfig.idlePatrol)); // 【第32轮修217】
        properties.setProperty("refSweep", Boolean.toString(BaneConfig.refSweep)); // 【第32轮修218】
        properties.setProperty("resourceSentry", Boolean.toString(BaneConfig.resourceSentry)); // 【第32轮修218】
        properties.setProperty("nativeDeny", Boolean.toString(BaneConfig.nativeDeny)); // 【第32轮修219】
        properties.setProperty("configVersion", Integer.toString(BaneConfig.configVersion)); // 【CR72】配置版本
        properties.setProperty("counterLevel", Integer.toString(BaneConfig.counterLevel)); // 【修459】总档位
        properties.setProperty("kickGuard", Boolean.toString(BaneConfig.kickGuard));
        properties.setProperty("invGuard", Boolean.toString(BaneConfig.invGuard));
        properties.setProperty("fixWorldTables", Boolean.toString(BaneConfig.fixWorldTables));
        properties.setProperty("blockBusSwap", Boolean.toString(BaneConfig.blockBusSwap));
        properties.setProperty("gameruleGuard", Boolean.toString(BaneConfig.gameruleGuard));
        properties.setProperty("attrGuard", Boolean.toString(BaneConfig.attrGuard));
        properties.setProperty("teleportGuard", Boolean.toString(BaneConfig.teleportGuard));
        properties.setProperty("blockGuard", Boolean.toString(BaneConfig.blockGuard));
        properties.setProperty("restoreClasses", Boolean.toString(BaneConfig.restoreClasses));
        properties.setProperty("klassGuard", Boolean.toString(BaneConfig.klassGuard));
        properties.setProperty("klassGuardRestore", Boolean.toString(BaneConfig.klassGuardRestore));
        properties.setProperty("fieldRollback", Boolean.toString(BaneConfig.fieldRollback));
        properties.setProperty("entityListGuard", Boolean.toString(BaneConfig.entityListGuard));
        properties.setProperty("positionGuard", Boolean.toString(BaneConfig.positionGuard));
        properties.setProperty("attackOtherEntities", Boolean.toString(BaneConfig.attackOtherEntities));
        properties.setProperty("clearOrbs", Boolean.toString(BaneConfig.clearOrbs));
        properties.setProperty("attackBlockEntities", Boolean.toString(BaneConfig.attackBlockEntities));
        properties.setProperty("blockParticles", Boolean.toString(BaneConfig.blockParticles));
        properties.setProperty("swordGuard", Boolean.toString(BaneConfig.swordGuard));
        properties.setProperty("packetGuard", Boolean.toString(BaneConfig.packetGuard));
        properties.setProperty("purgeForeignEntities", Boolean.toString(BaneConfig.purgeForeignEntities));
        properties.setProperty("purgeForeignBlocks", Boolean.toString(BaneConfig.purgeForeignBlocks));
        properties.setProperty("fieldPurge", Boolean.toString(BaneConfig.fieldPurge));
        properties.setProperty("slotRollback", Boolean.toString(BaneConfig.slotRollback));
        properties.setProperty("voidDescent", Boolean.toString(BaneConfig.voidDescent));
        properties.setProperty("killNotify", Boolean.toString(BaneConfig.killNotify));
        properties.setProperty("voidPlatformFix", Boolean.toString(BaneConfig.voidPlatformFix));
        properties.setProperty("voidPlatformRadius", Integer.toString(BaneConfig.voidPlatformRadius));
        properties.setProperty("moveDiag", Boolean.toString(BaneConfig.moveDiag));
        properties.setProperty("voidRescue", Boolean.toString(BaneConfig.voidRescue));
        properties.setProperty("voidNoRescue", Boolean.toString(BaneConfig.voidNoRescue)); // 【修1143】禁止虚空拉回总闸
        properties.setProperty("swordFlight", Boolean.toString(BaneConfig.swordFlight)); // 【修1145】持剑可飞行
        // 【审查P1-1】补 14 个"可写不可存"字段的 save（必须在 store() 之前）
        properties.setProperty("settlementTakeover", Boolean.toString(BaneConfig.settlementTakeover));
        properties.setProperty("terminalReplay", Boolean.toString(BaneConfig.terminalReplay));
        properties.setProperty("swordIdentitySeize", Boolean.toString(BaneConfig.swordIdentitySeize));
        properties.setProperty("executionQueue", Boolean.toString(BaneConfig.executionQueue));
        properties.setProperty("executionTxn", Boolean.toString(BaneConfig.executionTxn));
        properties.setProperty("executionTxnTtlMs", Integer.toString(BaneConfig.executionTxnTtlMs));
        properties.setProperty("threadInterrupt", Boolean.toString(BaneConfig.threadInterrupt));
        properties.setProperty("screenPurgeFrameClear", Boolean.toString(BaneConfig.screenPurgeFrameClear));
        properties.setProperty("annihilateHostileOnly", Boolean.toString(BaneConfig.annihilateHostileOnly));
        properties.setProperty("annihilateMaxPerPulse", Integer.toString(BaneConfig.annihilateMaxPerPulse));
        properties.setProperty("annihilateOwnerTimeoutSec", Integer.toString(BaneConfig.annihilateOwnerTimeoutSec));
        properties.setProperty("purgeModBlacklist", str(BaneConfig.purgeModBlacklist));
        properties.setProperty("sealOpponentHeal", Boolean.toString(BaneConfig.sealOpponentHeal));
        properties.setProperty("sealOpponentRespawn", Boolean.toString(BaneConfig.sealOpponentRespawn));
        properties.setProperty("slotPinpoint", Boolean.toString(BaneConfig.slotPinpoint));
        properties.setProperty("bridgeTokenLegacyMirror", Boolean.toString(BaneConfig.bridgeTokenLegacyMirror));
        properties.setProperty("posTrace", Boolean.toString(BaneConfig.posTrace));
        properties.setProperty("fixPlayerBox", Boolean.toString(BaneConfig.fixPlayerBox));
        properties.setProperty("fixPlayerPos", Boolean.toString(BaneConfig.fixPlayerPos));
        // 【修1110】玩家漏 tick 补跑 / 卡死取证
        properties.setProperty("tickKeepalive", Boolean.toString(BaneConfig.tickKeepalive));
        properties.setProperty("tickForensics", Boolean.toString(BaneConfig.tickForensics));
        properties.setProperty("chainKill", Boolean.toString(BaneConfig.chainKill));
        properties.setProperty("chainRange", Double.toString(BaneConfig.chainRange));
        properties.setProperty("slayLightning", Boolean.toString(BaneConfig.slayLightning));
        // 【修310】击杀闪电降量（概率 / 时间节流）
        properties.setProperty("slayLightningPercent", Integer.toString(BaneConfig.slayLightningPercent));
        properties.setProperty("slayLightningMinMs", Integer.toString(BaneConfig.slayLightningMinMs));
        // 【车45DB · 修575】F1 修复：这四键原先「可读不可存」（save() 重写文件时被抹掉 ⇒ 下次启动回落默认）
        properties.setProperty("slayLightningBurst", Boolean.toString(BaneConfig.slayLightningBurst));
        properties.setProperty("slayLightningBurstCount", Integer.toString(BaneConfig.slayLightningBurstCount));
        properties.setProperty("slayLightningSamePoint", Boolean.toString(BaneConfig.slayLightningSamePoint));
        properties.setProperty("killFinishHoldMs", Long.toString(BaneConfig.killFinishHoldMs));
        properties.setProperty("killFinishTypeSweep", Boolean.toString(BaneConfig.killFinishTypeSweep));
        properties.setProperty("syncedDataCompat", Boolean.toString(BaneConfig.syncedDataCompat));
        properties.setProperty("safeSlay", Boolean.toString(BaneConfig.safeSlay));
        properties.setProperty("lifesteal", Boolean.toString(BaneConfig.lifesteal));
        properties.setProperty("reachBonus", Double.toString(BaneConfig.reachBonus));
        properties.setProperty("speedBonus", Double.toString(BaneConfig.speedBonus));
        properties.setProperty("sweepLimit", Integer.toString(BaneConfig.sweepLimit));
        properties.setProperty("zeroCooldown", Boolean.toString(BaneConfig.zeroCooldown));
        properties.setProperty("typeHunt", Boolean.toString(BaneConfig.typeHunt));
        properties.setProperty("typeHuntRadius", Double.toString(BaneConfig.typeHuntRadius));
        properties.setProperty("reflectSlay", Boolean.toString(BaneConfig.reflectSlay));
        properties.setProperty("hungerFree", Boolean.toString(BaneConfig.hungerFree));
        properties.setProperty("lockTime", Boolean.toString(BaneConfig.lockTime));
        properties.setProperty("lockWeather", Boolean.toString(BaneConfig.lockWeather));
        properties.setProperty("noMobSpawn", Boolean.toString(BaneConfig.noMobSpawn));
        properties.setProperty("sysKeepInventory", Boolean.toString(BaneConfig.sysKeepInventory));
        properties.setProperty("sysNoMobGriefing", Boolean.toString(BaneConfig.sysNoMobGriefing));
        properties.setProperty("sysAllowSpawn", Boolean.toString(BaneConfig.sysAllowSpawn));
        properties.setProperty("sysNoFallDamage", Boolean.toString(BaneConfig.sysNoFallDamage));
        properties.setProperty("sysNoRegen", Boolean.toString(BaneConfig.sysNoRegen));
        properties.setProperty("sysNoFireTick", Boolean.toString(BaneConfig.sysNoFireTick));
        properties.setProperty("sysNoInsomnia", Boolean.toString(BaneConfig.sysNoInsomnia));
        properties.setProperty("sysImmediateRespawn", Boolean.toString(BaneConfig.sysImmediateRespawn));
        properties.setProperty("sysNoMobLoot", Boolean.toString(BaneConfig.sysNoMobLoot));
        properties.setProperty("sysNoVinesSpread", Boolean.toString(BaneConfig.sysNoVinesSpread));
        properties.setProperty("hitParticles", Boolean.toString(BaneConfig.hitParticles));
        properties.setProperty("critParticles", Boolean.toString(BaneConfig.critParticles));
        properties.setProperty("lightningColor", BaneConfig.lightningColor.name());
        properties.setProperty("attackFakePlayers", Boolean.toString(BaneConfig.attackFakePlayers));
        properties.setProperty("attackRealPlayers", Boolean.toString(BaneConfig.attackRealPlayers));
        properties.setProperty("attackOwnEntities", Boolean.toString(BaneConfig.attackOwnEntities));
        properties.setProperty("allReturnAutoTargets", Boolean.toString(BaneConfig.allReturnAutoTargets));
        properties.setProperty("classDowngrade", Boolean.toString(BaneConfig.classDowngrade));
        properties.setProperty("classTwinSwap", Boolean.toString(BaneConfig.classTwinSwap));
        properties.setProperty("onDemandSeal", Boolean.toString(BaneConfig.onDemandSeal));
        properties.setProperty("onDemandRedefine", Boolean.toString(BaneConfig.onDemandRedefine));
        properties.setProperty("heapHunt", Boolean.toString(BaneConfig.heapHunt));
        properties.setProperty("swordStallAfterSwitchMs", Integer.toString(BaneConfig.swordStallAfterSwitchMs));
        properties.setProperty("stallMatchAttackRange", Boolean.toString(BaneConfig.stallMatchAttackRange));
        properties.setProperty("renderAudit", Boolean.toString(BaneConfig.renderAudit)); // 【修242 a6】
        properties.setProperty("renderAuditKill", Boolean.toString(BaneConfig.renderAuditKill)); // 【修242 a6】
        properties.setProperty("rendererMute", Boolean.toString(BaneConfig.rendererMute)); // 【修303】在案类型渲染器哑火
        properties.setProperty("suppressKill", Boolean.toString(BaneConfig.suppressKill));
        properties.setProperty("suppressSeconds", Integer.toString(BaneConfig.suppressSeconds));
        properties.setProperty("threadChop", Boolean.toString(BaneConfig.threadChop)); // 【车45AV · 修543】
        properties.setProperty("forceSpawnRescue", Boolean.toString(BaneConfig.forceSpawnRescue)); // 【车45AV · 修544】
        properties.setProperty("suppressUntilGone", Boolean.toString(BaneConfig.suppressUntilGone));
        properties.setProperty("retaliateLadder", Boolean.toString(BaneConfig.retaliateLadder));
        properties.setProperty("typeConsecrate", Boolean.toString(BaneConfig.typeConsecrate)); // 【第32轮修83/84】
        properties.setProperty("typeAutoBan", Boolean.toString(BaneConfig.typeAutoBan)); // 【修622】
        properties.setProperty("typeSweepSeconds", Integer.toString(BaneConfig.typeSweepSeconds)); // 【修622】
        properties.setProperty("trackHeal", Boolean.toString(BaneConfig.trackHeal)); // 【修623】
        properties.setProperty("freezeChop", Boolean.toString(BaneConfig.freezeChop)); // 【修624】
        properties.setProperty("pickupHeal", Boolean.toString(BaneConfig.pickupHeal)); // 【修625】
        properties.setProperty("semanticKill", Boolean.toString(BaneConfig.semanticKill)); // 【第32轮修85】
        properties.setProperty("stubbornScrub", Boolean.toString(BaneConfig.stubbornScrub)); // 【第32轮修90】
        properties.setProperty("haloPickup", Boolean.toString(BaneConfig.haloPickup));
        properties.setProperty("noDeathPenalty", Boolean.toString(BaneConfig.noDeathPenalty));
        properties.setProperty("chunkHeartbeat", Boolean.toString(BaneConfig.chunkHeartbeat));
        properties.setProperty("swordEnchants", Boolean.toString(BaneConfig.swordEnchants));
        properties.setProperty("swordTierDamage", Double.toString(BaneConfig.swordTierDamage)); // 【P3】
        // 【第32轮修83】
        properties.setProperty("swordKeepEnchants", Boolean.toString(BaneConfig.swordKeepEnchants));
        properties.setProperty("swordGlint", Boolean.toString(BaneConfig.swordGlint));
        properties.setProperty("unbreakableSword", Boolean.toString(BaneConfig.unbreakableSword));
        properties.setProperty("swordOmniTool", Boolean.toString(BaneConfig.swordOmniTool)); // 【第32轮修101】
        properties.setProperty("swordOverflowAttributes", Boolean.toString(BaneConfig.swordOverflowAttributes)); // 【学第三方模组】溢出属性
        properties.setProperty("swordDropGuard", Boolean.toString(BaneConfig.swordDropGuard)); // 【第32轮修101】
        properties.setProperty("swordArrowReflect", Boolean.toString(BaneConfig.swordArrowReflect)); // 【第32轮修101】
        properties.setProperty("swordLockOn", Boolean.toString(BaneConfig.swordLockOn)); // 【第32轮修102】
        properties.setProperty("swordJumpGuard", Boolean.toString(BaneConfig.swordJumpGuard)); // 【第32轮修102】
        properties.setProperty("swordForceDrop", Boolean.toString(BaneConfig.swordForceDrop)); // 【第32轮修102】
        properties.setProperty("swordBeamFx", Boolean.toString(BaneConfig.swordBeamFx)); // 【第32轮修104】
        properties.setProperty("swordDropMultiplier", Integer.toString(BaneConfig.swordDropMultiplier)); // 【第32轮修104】
        properties.setProperty("swordDigPickup", Boolean.toString(BaneConfig.swordDigPickup)); // 【第32轮修104】
        properties.setProperty("ghostRenderHide", Boolean.toString(BaneConfig.ghostRenderHide)); // 【第32轮修105】
        properties.setProperty("clientCopyWatch", Boolean.toString(BaneConfig.clientCopyWatch)); // 【修621】
        properties.setProperty("scrubCustomData", Boolean.toString(BaneConfig.scrubCustomData)); // 【第32轮修105】
        properties.setProperty("swordShardFx", Boolean.toString(BaneConfig.swordShardFx)); // 【第32轮修106】
        properties.setProperty("swordGuardOrb", Boolean.toString(BaneConfig.swordGuardOrb)); // 【第32轮修106】
        properties.setProperty("swordBloodSentinel", Boolean.toString(BaneConfig.swordBloodSentinel)); // 【第32轮修107】
        properties.setProperty("swordStall", Boolean.toString(BaneConfig.swordStall)); // 【第32轮修114】
        properties.setProperty("swordStallVisualFreeze", Boolean.toString(BaneConfig.swordStallVisualFreeze)); // 【修960】
        properties.setProperty("swordStallRadius", Double.toString(BaneConfig.swordStallRadius)); // 【第32轮修114】
        properties.setProperty("swordStallSeconds", Double.toString(BaneConfig.swordStallSeconds)); // 【第32轮修114】
        properties.setProperty("swordRightClickAll", Boolean.toString(BaneConfig.swordRightClickAll)); // 【654d】右键全维度清除
        properties.setProperty("swordReleaseCrossDimension", Boolean.toString(BaneConfig.swordReleaseCrossDimension)); // 【20261222 · 建议7.6】
        properties.setProperty("swordReleaseMaxTargets", Integer.toString(BaneConfig.swordReleaseMaxTargets));
        properties.setProperty("swordReleaseClearItems", Boolean.toString(BaneConfig.swordReleaseClearItems));
        properties.setProperty("swordReleaseClearBlockEntities", Boolean.toString(BaneConfig.swordReleaseClearBlockEntities));
        properties.setProperty("swordRightClickPower", Integer.toString(BaneConfig.swordRightClickPower)); // 【654e】0=普通/1=强
        properties.setProperty("swordParry", Boolean.toString(BaneConfig.swordParry)); // 【第32轮修135】
        properties.setProperty("swordParryFreezeSeconds", Double.toString(BaneConfig.swordParryFreezeSeconds)); // 【第32轮修135】
        properties.setProperty("swordParryJustSeconds", Double.toString(BaneConfig.swordParryJustSeconds)); // 【第32轮修135】
        properties.setProperty("swordParryRiposte", Boolean.toString(BaneConfig.swordParryRiposte));
        properties.setProperty("swordBlockAnim", Boolean.toString(BaneConfig.swordBlockAnim)); // 【第32轮修171】
        properties.setProperty("swordParryPulse", Boolean.toString(BaneConfig.swordParryPulse)); // 【第32轮修183】
        properties.setProperty("swordRefill", Boolean.toString(BaneConfig.swordRefill)); // 【第32轮修188】
        properties.setProperty("swordPressBack", Boolean.toString(BaneConfig.swordPressBack)); // 【学第三方模组+funny】按回去
        properties.setProperty("buffAura", Boolean.toString(BaneConfig.buffAura));
        properties.setProperty("fancyUi", Boolean.toString(BaneConfig.fancyUi));
        properties.setProperty("vanillaUi", Boolean.toString(BaneConfig.vanillaUi)); // 【第32轮修93】
        properties.setProperty("wanyueUi", Boolean.toString(BaneConfig.wanyueUi)); // 【修647】婉月皮肤
        // 【修651】界面配色：十进制 ARGB（默认值 = 修648/649 的原配色 ⇒ 升级后外观零变化）
        properties.setProperty("uiPanelColor", Integer.toString(BaneConfig.uiPanelColor)); // 【修651】界面配色
        properties.setProperty("uiPanelBorderColor", Integer.toString(BaneConfig.uiPanelBorderColor)); // 【修651】界面配色
        properties.setProperty("uiTextColor", Integer.toString(BaneConfig.uiTextColor)); // 【修651】界面配色
        properties.setProperty("uiTextDimColor", Integer.toString(BaneConfig.uiTextDimColor)); // 【修651】界面配色
        properties.setProperty("uiTextMutedColor", Integer.toString(BaneConfig.uiTextMutedColor)); // 【修651】界面配色
        properties.setProperty("uiAccentColor", Integer.toString(BaneConfig.uiAccentColor)); // 【修651】界面配色
        properties.setProperty("uiTabSelectedColor", Integer.toString(BaneConfig.uiTabSelectedColor)); // 【修651】界面配色
        properties.setProperty("uiTabHoverColor", Integer.toString(BaneConfig.uiTabHoverColor)); // 【修651】界面配色
        properties.setProperty("uiTrackColor", Integer.toString(BaneConfig.uiTrackColor)); // 【修651】界面配色
        properties.setProperty("uiKnobColor", Integer.toString(BaneConfig.uiKnobColor)); // 【修651】界面配色
        properties.setProperty("uiSearchColor", Integer.toString(BaneConfig.uiSearchColor)); // 【修651】界面配色
        properties.setProperty("wanyueTextScale", Integer.toString(BaneConfig.wanyueTextScale)); // 【修649】文字放大
        properties.setProperty("uiSmooth", Boolean.toString(BaneConfig.uiSmooth)); // 【第32轮修86】
        properties.setProperty("fancySword", Boolean.toString(BaneConfig.fancySword));
        properties.setProperty("hudRescue", Boolean.toString(BaneConfig.hudRescue)); // 【修264】
        properties.setProperty("shaderLazyLoad", Boolean.toString(BaneConfig.shaderLazyLoad)); // 【修247】
        properties.setProperty("swordLightning", Boolean.toString(BaneConfig.swordLightning));
        properties.setProperty("swordSpace", Boolean.toString(BaneConfig.swordSpace));
        properties.setProperty("swordHoverArc", Boolean.toString(BaneConfig.swordHoverArc));
        properties.setProperty("tooltipCosmic", Boolean.toString(BaneConfig.tooltipCosmic));
        properties.setProperty("hitLightning", Boolean.toString(BaneConfig.hitLightning));
        properties.setProperty("hitLightningVisualOnly", Boolean.toString(BaneConfig.hitLightningVisualOnly));
        properties.setProperty("hitLightningCount", Integer.toString(BaneConfig.hitLightningCount));
        properties.setProperty("hitLightningUseType", Integer.toString(BaneConfig.hitLightningUseType));
        properties.setProperty("hitLightningFlashes", Integer.toString(BaneConfig.hitLightningFlashes)); // 【第32轮修136】
        properties.setProperty("leftClickKill", Boolean.toString(BaneConfig.leftClickKill));
        // 【20261224】保存前归一：只落 HEALTH_CHANGE/EXECUTE 两态，兼容键与模式一致（下次启动 sync 不会反覆盖）。
        BaneConfig.normalizeHealthMode();
        properties.setProperty("leftClickMode", BaneConfig.leftClickMode.name());
        properties.setProperty("healthTakeover", Boolean.toString(BaneConfig.healthTakeover));
        // 【CR86a】一局一行的会话摘要（默认开；只写一行文本，不改玩法）
        properties.setProperty("sessionDigest", Boolean.toString(BaneConfig.sessionDigest));
        properties.setProperty("combatMaster", Boolean.toString(BaneConfig.combatMaster));
        properties.setProperty("allReturnEnabled", Boolean.toString(BaneConfig.allReturnEnabled)); // 【修402】
        // 【20261223】回响物语对等开关
        properties.setProperty("swordStallFreezePlayers", Boolean.toString(BaneConfig.swordStallFreezePlayers));
        properties.setProperty("swordStallWholeDimension", Boolean.toString(BaneConfig.swordStallWholeDimension));
        properties.setProperty("echoSoftShell", Boolean.toString(BaneConfig.echoSoftShell));
        properties.setProperty("echoGlobalMixinStrip", Boolean.toString(BaneConfig.echoGlobalMixinStrip));
        properties.setProperty("echoGlobalEventGate", Boolean.toString(BaneConfig.echoGlobalEventGate));
        properties.setProperty("echoGlobalCallStrip", Boolean.toString(BaneConfig.echoGlobalCallStrip));
        properties.setProperty("scrubEntityBooleans", Boolean.toString(BaneConfig.scrubEntityBooleans));
        properties.setProperty("echoDatapackNullGuard", Boolean.toString(BaneConfig.echoDatapackNullGuard));
        // 【20261224 · task-11】完整回响式拦截 5 开关（与 load 同名对齐）
        properties.setProperty("echoClinitCatch", Boolean.toString(BaneConfig.echoClinitCatch));
        properties.setProperty("echoFmlSink", Boolean.toString(BaneConfig.echoFmlSink));
        properties.setProperty("echoModelFallback", Boolean.toString(BaneConfig.echoModelFallback));
        properties.setProperty("echoFieldProtect", Boolean.toString(BaneConfig.echoFieldProtect));
        properties.setProperty("echoLoopGuard", Boolean.toString(BaneConfig.echoLoopGuard));
        properties.setProperty("allReturnLevel", Integer.toString(BaneConfig.allReturnLevel));
        properties.setProperty("allReturnControllerEnabled", Boolean.toString(BaneConfig.allReturnControllerEnabled)); // 【修710】
        properties.setProperty("allReturnControllerEntityFallback", Boolean.toString(BaneConfig.allReturnControllerEntityFallback)); // 【修711】
        // 【新增 · 2026-12-13 / 加强版】背包死亡物品
        properties.setProperty("deathTickItemEnabled", Boolean.toString(BaneConfig.deathTickItemEnabled));
        properties.setProperty("deathTickItemPeriodMs", Long.toString(BaneConfig.deathTickItemPeriodMs));
        properties.setProperty("deathTickItemNoDrop", Boolean.toString(BaneConfig.deathTickItemNoDrop));
        properties.setProperty("allReturnEntityExperiment", Boolean.toString(BaneConfig.allReturnEntityExperiment)); // 【修712·实验】
        properties.setProperty("allReturnStructuralTargeting", Boolean.toString(BaneConfig.allReturnStructuralTargeting)); // 【修713】
        properties.setProperty("leftClickHitAny", Boolean.toString(BaneConfig.leftClickHitAny)); // 【第32轮修139】
        properties.setProperty("swordStallClearFx", Boolean.toString(BaneConfig.swordStallClearFx)); // 【第32轮修139】
        properties.setProperty("swordYaHoldPurge", Boolean.toString(BaneConfig.swordYaHoldPurge)); // 【第32轮修146】
        properties.setProperty("swordYaHoldPurgeLimit", Integer.toString(BaneConfig.swordYaHoldPurgeLimit)); // 【第32轮修146】
        properties.setProperty("swordYaHoldClearFx", Boolean.toString(BaneConfig.swordYaHoldClearFx)); // 【第32轮修146】
        properties.setProperty("swordSwingBroadcast", Boolean.toString(BaneConfig.swordSwingBroadcast)); // 【第32轮修146】
        properties.setProperty("swordSwingBroadcastRange", Double.toString(BaneConfig.swordSwingBroadcastRange)); // 【P1】
        properties.setProperty("swordSwingBroadcastMax", Integer.toString(BaneConfig.swordSwingBroadcastMax)); // 【P1】
        properties.setProperty("swordYaHoldPurgeRadius", Double.toString(BaneConfig.swordYaHoldPurgeRadius)); // 【P1】
        properties.setProperty("swordPurgeBudgetMs", Integer.toString(BaneConfig.swordPurgeBudgetMs)); // 【P1】
        properties.setProperty("labMode", Boolean.toString(BaneConfig.labMode)); // 【P1】
        properties.setProperty("swordPact", Boolean.toString(BaneConfig.swordPact));
        properties.setProperty("swordPactSeconds", Double.toString(BaneConfig.swordPactSeconds));
        properties.setProperty("swordPactSticky", Boolean.toString(BaneConfig.swordPactSticky)); // 【CR85】
        properties.setProperty("swordInteractKill", Boolean.toString(BaneConfig.swordInteractKill)); // 【CR85】
        properties.setProperty("killFinishHard", Boolean.toString(BaneConfig.killFinishHard)); // 【CR85】
        properties.setProperty("killFinishEcho", Boolean.toString(BaneConfig.killFinishEcho)); // 【CR85】
        properties.setProperty("damageMode", Integer.toString(BaneConfig.damageMode));
        properties.setProperty("shieldPoints", Double.toString(BaneConfig.shieldPoints));
        properties.setProperty("shieldRegen", Double.toString(BaneConfig.shieldRegen));
        properties.setProperty("shieldBreakSeconds", Double.toString(BaneConfig.shieldBreakSeconds));
        properties.setProperty("shieldRefillSeconds", Double.toString(BaneConfig.shieldRefillSeconds));
        properties.setProperty("swordLaserBeam", Boolean.toString(BaneConfig.swordLaserBeam)); // 【第32轮修153】
        properties.setProperty("swordStormShield", Boolean.toString(BaneConfig.swordStormShield)); // 【第32轮修153】
        properties.setProperty("attackerLedger", Boolean.toString(BaneConfig.attackerLedger)); // 【第32轮修154】
        properties.setProperty("dataWriteGuard", Boolean.toString(BaneConfig.dataWriteGuard)); // 【第32轮修154】
        properties.setProperty("anchorSpawnGuard", Boolean.toString(BaneConfig.anchorSpawnGuard)); // 【修687】
        properties.setProperty("syncTypeGuard", Boolean.toString(BaneConfig.syncTypeGuard)); // 【车45CY · 修573】
        properties.setProperty("bossBarGate", Boolean.toString(BaneConfig.bossBarGate)); // 【车45CZ · 修574】
        properties.setProperty("writerTrace", Boolean.toString(BaneConfig.writerTrace)); // 【车45DE · 修577】
        properties.setProperty("clientDirectGate", Boolean.toString(BaneConfig.clientDirectGate)); // 【车45DH · 修579】
        properties.setProperty("bridgeSigEnforce", Boolean.toString(BaneConfig.bridgeSigEnforce)); // 【修990】桥签名强制
        properties.setProperty("heavyOnlyInEncounter", Boolean.toString(BaneConfig.heavyOnlyInEncounter)); // 【修993】重手段只在遭遇战内
        properties.setProperty("fieldBacktrack", Boolean.toString(BaneConfig.fieldBacktrack)); // 【修1001】字段回溯模式
        properties.setProperty("fieldAnchor", Boolean.toString(BaneConfig.fieldAnchor)); // 【修1098】字段锚
        properties.setProperty("fieldAnchorSelf", Boolean.toString(BaneConfig.fieldAnchorSelf)); // 【修1098】字段锚·对玩家
        properties.setProperty("fieldAnchorGens", Integer.toString(BaneConfig.fieldAnchorGens)); // 【修1098】字段锚·代数
        properties.setProperty("fieldAnchorStrictRollback", Boolean.toString(BaneConfig.fieldAnchorStrictRollback)); // 【修1099】字段锚·严格回滚
        properties.setProperty("fieldStamp", Boolean.toString(BaneConfig.fieldStamp)); // 【修1098】因果戳
        properties.setProperty("accessAclEnforceMc", Boolean.toString(BaneConfig.accessAclEnforceMc)); // 【修1003】写准入：MC 目标真拦
        properties.setProperty("clientPurgeServerAuthoritative", Boolean.toString(BaneConfig.clientPurgeServerAuthoritative)); // 【修1009】客户端只认服务端移除包
        properties.setProperty("loadShedEnabled", Boolean.toString(BaneConfig.loadShedEnabled)); // 【车45DK · 修582】
        properties.setProperty("antiRecur", Boolean.toString(BaneConfig.antiRecur)); // 【车45DO · 修585】
        properties.setProperty("serverPacketGate", Boolean.toString(BaneConfig.serverPacketGate)); // 【车45DU · 修588】
        properties.setProperty("serverPacketGateBlock", Boolean.toString(BaneConfig.serverPacketGateBlock)); // 【车45DU · 修588】
        properties.setProperty("crossSession", Boolean.toString(BaneConfig.crossSession)); // 【车45DW · 修590】
        properties.setProperty("outboundGate", Boolean.toString(BaneConfig.outboundGate)); // 【车45DW · 修590】
        properties.setProperty("critEffect", Boolean.toString(BaneConfig.critEffect));
        properties.setProperty("attackRange", Double.toString(BaneConfig.attackRange));
        properties.setProperty("swordSweep", Boolean.toString(BaneConfig.swordSweep));
        properties.setProperty("swordEventGateGlobal", Boolean.toString(BaneConfig.swordEventGateGlobal));
        properties.setProperty("sweepRange", Double.toString(BaneConfig.sweepRange));
        properties.setProperty("swordSectorSweep", Boolean.toString(BaneConfig.swordSectorSweep));
        properties.setProperty("swordSectorRange", Double.toString(BaneConfig.swordSectorRange));
        properties.setProperty("swordSectorAngle", Double.toString(BaneConfig.swordSectorAngle));
        properties.setProperty("swordSectorMax", Integer.toString(BaneConfig.swordSectorMax));
        properties.setProperty("swordBlockInstantBreak", Boolean.toString(BaneConfig.swordBlockInstantBreak));
        properties.setProperty("specialRange", Double.toString(BaneConfig.specialRange));
        properties.setProperty("sneakReleaseSweep", Boolean.toString(BaneConfig.sneakReleaseSweep));
        properties.setProperty("rightClickClearItems", Boolean.toString(BaneConfig.rightClickClearItems));
        properties.setProperty("defenseEnabled", Boolean.toString(BaneConfig.defenseEnabled));
        properties.setProperty("defenseWhitelistMode", Boolean.toString(BaneConfig.defenseWhitelistMode));
        properties.setProperty("defenseWhitelist", BaneConfig.defenseWhitelist == null ? "" : BaneConfig.defenseWhitelist);
        properties.setProperty("objectPurgeEnabled", Boolean.toString(BaneConfig.objectPurgeEnabled));   // 【修1061】BlockEntity 对象执法
        // 【修1067】复活粉碎 / BlockEntity 执法可调参数
        properties.setProperty("respawnCrusherMaxPerGrave", Integer.toString(BaneConfig.respawnCrusherMaxPerGrave));
        properties.setProperty("respawnCrusherMaxPerRound", Integer.toString(BaneConfig.respawnCrusherMaxPerRound));
        properties.setProperty("respawnCrusherTtlSec", Long.toString(BaneConfig.respawnCrusherTtlSec));
        properties.setProperty("respawnCrusherRadius", Double.toString(BaneConfig.respawnCrusherRadius));
        properties.setProperty("objectPurgeRadiusChunks", Integer.toString(BaneConfig.objectPurgeRadiusChunks));
        properties.setProperty("objectPurgeMaxPerRound", Integer.toString(BaneConfig.objectPurgeMaxPerRound));
        properties.setProperty("configGuard", Boolean.toString(BaneConfig.configGuard));   // 【CS43】配置守卫开关
        properties.setProperty("counterFloorOff", Boolean.toString(BaneConfig.counterFloorOff));   // 【CS43】档位地板开关
        properties.setProperty("immuneDamage", Boolean.toString(BaneConfig.immuneDamage));
        properties.setProperty("immuneDeath", Boolean.toString(BaneConfig.immuneDeath));
        properties.setProperty("regenPerTick", Double.toString(BaneConfig.regenPerTick));
        properties.setProperty("clearEffects", Boolean.toString(BaneConfig.clearEffects));
        properties.setProperty("fallFireImmune", Boolean.toString(BaneConfig.fallFireImmune));
        properties.setProperty("holderWard", Boolean.toString(BaneConfig.holderWard));
        properties.setProperty("holderWardRead", Boolean.toString(BaneConfig.holderWardRead));
        properties.setProperty("healthAlwaysFull", Boolean.toString(BaneConfig.healthAlwaysFull));
        properties.setProperty("holderWardNoRemove", Boolean.toString(BaneConfig.holderWardNoRemove));
        properties.setProperty("holderWardInvuln", Boolean.toString(BaneConfig.holderWardInvuln));
        properties.setProperty("armorBreak", Boolean.toString(BaneConfig.armorBreak));
        properties.setProperty("wardDeathGuard", Boolean.toString(BaneConfig.wardDeathGuard));
        properties.setProperty("profileSentinel", Boolean.toString(BaneConfig.profileSentinel));
        properties.setProperty("exterminate", Boolean.toString(BaneConfig.exterminate));
        properties.setProperty("cameraGuard", Boolean.toString(BaneConfig.cameraGuard));
        properties.setProperty("cameraGuardRestore", Boolean.toString(BaneConfig.cameraGuardRestore));
        properties.setProperty("archiveWriterTrace", Boolean.toString(BaneConfig.archiveWriterTrace));
        properties.setProperty("qosAuto", Boolean.toString(BaneConfig.qosAuto));
        properties.setProperty("comboPierce", Boolean.toString(BaneConfig.comboPierce));
        properties.setProperty("deathCard", Boolean.toString(BaneConfig.deathCard));
        // 【修737】通用做法 的处决收尾通道（8 键）
        properties.setProperty("fakeDeathRead", Boolean.toString(BaneConfig.fakeDeathRead));
        properties.setProperty("fakeDeathReadTicks", Integer.toString(BaneConfig.fakeDeathReadTicks));
        properties.setProperty("zeroBounds", Boolean.toString(BaneConfig.zeroBounds));
        properties.setProperty("selectorHide", Boolean.toString(BaneConfig.selectorHide));
        properties.setProperty("selectorHideTicks", Integer.toString(BaneConfig.selectorHideTicks));
        properties.setProperty("damageRotation", Boolean.toString(BaneConfig.damageRotation));
        // 【v56 · 参考通用】新增攻击手段开关
        properties.setProperty("allDamageTypes", Boolean.toString(BaneConfig.allDamageTypes));
        properties.setProperty("allDamageTypesCap", Integer.toString(BaneConfig.allDamageTypesCap));
        properties.setProperty("proxyGetterLock", Boolean.toString(BaneConfig.proxyGetterLock));
        properties.setProperty("slopeLethalWrite", Boolean.toString(BaneConfig.slopeLethalWrite));
        properties.setProperty("slopeProbeCap", Integer.toString(BaneConfig.slopeProbeCap));
        properties.setProperty("extinctionPersist", Boolean.toString(BaneConfig.extinctionPersist));
        properties.setProperty("killStateMachine", Boolean.toString(BaneConfig.killStateMachine));
        properties.setProperty("killStateMachineTicks", Integer.toString(BaneConfig.killStateMachineTicks));
        properties.setProperty("recursiveHolderExempt", Boolean.toString(BaneConfig.recursiveHolderExempt));
        properties.setProperty("specialDie", Boolean.toString(BaneConfig.specialDie));
        properties.setProperty("puppetWard", Boolean.toString(BaneConfig.puppetWard));
        properties.setProperty("puppetSwordHit", Boolean.toString(BaneConfig.puppetSwordHit));
        properties.setProperty("puppetVoidRescue", Boolean.toString(BaneConfig.puppetVoidRescue));
        properties.setProperty("dropDedupe", Boolean.toString(BaneConfig.dropDedupe));
        properties.setProperty("spawnOnlyModded", Boolean.toString(BaneConfig.spawnOnlyModded));
        properties.setProperty("sovereigntySealEnabled", Boolean.toString(BaneConfig.sovereigntySealEnabled));
        properties.setProperty("timeStopEnabled", Boolean.toString(BaneConfig.timeStopEnabled));
        properties.setProperty("nullifierAuraEnabled", Boolean.toString(BaneConfig.nullifierAuraEnabled));
        properties.setProperty("nullifierPrimeEnabled", Boolean.toString(BaneConfig.nullifierPrimeEnabled));
        properties.setProperty("nullifierGodEnabled", Boolean.toString(BaneConfig.nullifierGodEnabled));
        properties.setProperty("dangerousResearchEnabled", Boolean.toString(BaneConfig.dangerousResearchEnabled));
        // 【修1078】攻击链分段开关
        properties.setProperty("atkPeelShell", Boolean.toString(BaneConfig.atkPeelShell));
        properties.setProperty("atkWallBreak", Boolean.toString(BaneConfig.atkWallBreak));
        properties.setProperty("atkTrueDamage", Boolean.toString(BaneConfig.atkTrueDamage));
        properties.setProperty("atkHealthWrite", Boolean.toString(BaneConfig.atkHealthWrite));
        properties.setProperty("atkForceDeath", Boolean.toString(BaneConfig.atkForceDeath));
        properties.setProperty("atkForceErase", Boolean.toString(BaneConfig.atkForceErase));
        properties.setProperty("atkSuppressRegister", Boolean.toString(BaneConfig.atkSuppressRegister));
        properties.setProperty("atkLedgerOwe", Boolean.toString(BaneConfig.atkLedgerOwe));   // 【修1080】欠账补刀总闸
        // 【修1078】防御链分段开关
        properties.setProperty("defBadEffectsClear", Boolean.toString(BaneConfig.defBadEffectsClear));
        properties.setProperty("respawnCrusherEnabled", Boolean.toString(BaneConfig.respawnCrusherEnabled));
        properties.setProperty("wipeSentinelEnabled", Boolean.toString(BaneConfig.wipeSentinelEnabled));
        properties.setProperty("defHeartbeat", Boolean.toString(BaneConfig.defHeartbeat));
        properties.setProperty("memoryReconcile", Boolean.toString(BaneConfig.memoryReconcile));
        properties.setProperty("agentDrillHint", str(BaneConfig.agentDrillHint));
        properties.setProperty("mixinGateOff", str(BaneConfig.mixinGateOff)); // 【修626-CS】Mixin 逐项关闭（默认空=全部照旧）
        properties.setProperty("freezeAnimatedTextures", Boolean.toString(BaneConfig.freezeAnimatedTextures)); // 【修626-CS12】冻结动画纹理
        properties.setProperty("inventorySpillGate", Boolean.toString(BaneConfig.inventorySpillGate));
        properties.setProperty("threadChurnBackoff", Boolean.toString(BaneConfig.threadChurnBackoff));
        properties.setProperty("threadChurnHardActs", Integer.toString(BaneConfig.threadChurnHardActs));
        properties.setProperty("threadChurnNoBackoffTokens", str(BaneConfig.threadChurnNoBackoffTokens));
        properties.setProperty("playerTpGate", Boolean.toString(BaneConfig.playerTpGate));
        properties.setProperty("screenPurge", Boolean.toString(BaneConfig.screenPurge));
        properties.setProperty("screenPurgeHideHud", Boolean.toString(BaneConfig.screenPurgeHideHud));
        properties.setProperty("itemQuarantine", Boolean.toString(BaneConfig.itemQuarantine));
        properties.setProperty("itemQuarantineKeep", BaneConfig.itemQuarantineKeep == null ? "" : BaneConfig.itemQuarantineKeep);
        properties.setProperty("itemQuarantineOnHealthWrite", Boolean.toString(BaneConfig.itemQuarantineOnHealthWrite)); // 【修716】
        properties.setProperty("deathItemSweep", Boolean.toString(BaneConfig.deathItemSweep));
        // 【修850】
        properties.setProperty("healthOnlyForce", Boolean.toString(BaneConfig.healthOnlyForce));
        properties.setProperty("swordHealthOnly", Boolean.toString(BaneConfig.swordHealthOnly));
        properties.setProperty("preemptAssault", Boolean.toString(BaneConfig.preemptAssault)); // 【修973】
        properties.setProperty("allReturnExperimentClasses",
                BaneConfig.allReturnExperimentClasses == null ? "" : BaneConfig.allReturnExperimentClasses); // 【修974】
        properties.setProperty("swordAttackMode", Integer.toString(BaneConfig.swordAttackMode));
        properties.setProperty("terminalModeIndex", Integer.toString(BaneConfig.terminalModeIndex));
        properties.setProperty("terminalLastIndex", Integer.toString(BaneConfig.terminalLastIndex));
        properties.setProperty("healthBarOnAim", Boolean.toString(BaneConfig.healthBarOnAim));
        properties.setProperty("repeatActionBrake", Boolean.toString(BaneConfig.repeatActionBrake));
        properties.setProperty("logNoiseFilter", Boolean.toString(BaneConfig.logNoiseFilter));
        properties.setProperty("healthOnlyRounds", Integer.toString(BaneConfig.healthOnlyRounds));
        properties.setProperty("containerSweep", Boolean.toString(BaneConfig.containerSweep));
        properties.setProperty("containerStaticScan", Boolean.toString(BaneConfig.containerStaticScan));
        properties.setProperty("customPayloadGate", Boolean.toString(BaneConfig.customPayloadGate));
        properties.setProperty("payloadGatePerSec", Integer.toString(BaneConfig.payloadGatePerSec));
        properties.setProperty("trustPublicFlags", Boolean.toString(BaneConfig.trustPublicFlags));
        properties.setProperty("safeMode", Boolean.toString(BaneConfig.safeMode));
        properties.setProperty("fxLevel", Integer.toString(BaneConfig.fxLevel));
        properties.setProperty("mixinAttack", Boolean.toString(BaneConfig.mixinAttack));
        properties.setProperty("mixinDefense", Boolean.toString(BaneConfig.mixinDefense));
        properties.setProperty("mixinObserve", Boolean.toString(BaneConfig.mixinObserve));
        properties.setProperty("interceptionTier", Integer.toString(BaneConfig.interceptionTier));
        properties.setProperty("containerSweepDepth", Integer.toString(BaneConfig.containerSweepDepth));
        properties.setProperty("deathItemSweepMs", Integer.toString(BaneConfig.deathItemSweepMs));
        properties.setProperty("deathItemTokens", BaneConfig.deathItemTokens);
        properties.setProperty("deathItemOffenders", BaneConfig.deathItemOffenders);
        properties.setProperty("wardenKeeper", Boolean.toString(BaneConfig.wardenKeeper));
        properties.setProperty("lagLedger", Boolean.toString(BaneConfig.lagLedger));
        properties.setProperty("puppetAnchor", Boolean.toString(BaneConfig.puppetAnchor)); // 【车45EZ ·修616】傀儡锚定
        // 【修619】补漏 19 键（原来只读字段、不写盘 ⇒ 界面改了不持久化）
        properties.setProperty("fieldIsolation", Boolean.toString(BaneConfig.fieldIsolation));
        properties.setProperty("fieldIsolationRewrite", Boolean.toString(BaneConfig.fieldIsolationRewrite));
        properties.setProperty("fieldReconcile", Boolean.toString(BaneConfig.fieldReconcile)); // 【CR88a】
        properties.setProperty("readTrap", Boolean.toString(BaneConfig.readTrap)); // 【CR88b · A5】
        properties.setProperty("eventCancelAudit", Boolean.toString(BaneConfig.eventCancelAudit)); // 【CR88d · K5】
        properties.setProperty("eventUncancelGuard", Boolean.toString(BaneConfig.eventUncancelGuard)); // 【修690 D5】
        properties.setProperty("trueHealth", Boolean.toString(BaneConfig.trueHealth)); // 【修690 A2】
        properties.setProperty("deepHealthCoverage", Boolean.toString(BaneConfig.deepHealthCoverage)); // 【修1248】
        properties.setProperty("deepRemovalCoverage", Boolean.toString(BaneConfig.deepRemovalCoverage)); // 【修1248】
        // 【修1270 通用做法】攻防增强开关
        properties.setProperty("superStyleAdaptive", Boolean.toString(BaneConfig.superStyleAdaptive));
        properties.setProperty("superStyleAdaptiveGain", Float.toString(BaneConfig.superStyleAdaptiveGain));
        properties.setProperty("superStyleReflect", Boolean.toString(BaneConfig.superStyleReflect));
        properties.setProperty("superStyleReflectRatio", Float.toString(BaneConfig.superStyleReflectRatio));
        properties.setProperty("superStyleAreaDecay", Boolean.toString(BaneConfig.superStyleAreaDecay));
        properties.setProperty("superStyleAreaRadius", Double.toString(BaneConfig.superStyleAreaRadius));
        properties.setProperty("superStyleAreaExecute", Boolean.toString(BaneConfig.superStyleAreaExecute));
        properties.setProperty("superStyleAreaExecuteRadius", Double.toString(BaneConfig.superStyleAreaExecuteRadius));
        properties.setProperty("superStyleRemovalLoop", Boolean.toString(BaneConfig.superStyleRemovalLoop));
        properties.setProperty("readbackChain", Boolean.toString(BaneConfig.readbackChain));
        properties.setProperty("sustainedPressure", Boolean.toString(BaneConfig.sustainedPressure));
        properties.setProperty("maxHealthTactic", Boolean.toString(BaneConfig.maxHealthTactic));
        properties.setProperty("deathVerdict", Boolean.toString(BaneConfig.deathVerdict));
        properties.setProperty("superStyleClamp", Boolean.toString(BaneConfig.superStyleClamp));
        properties.setProperty("removedStateSeal", Boolean.toString(BaneConfig.removedStateSeal)); // 【修690 A3】
        properties.setProperty("iterationVisibility", Boolean.toString(BaneConfig.iterationVisibility)); // 【修690 A6】
        properties.setProperty("synchedReadGuard", Boolean.toString(BaneConfig.synchedReadGuard)); // 【修690 D6】
        properties.setProperty("tagSentinel", Boolean.toString(BaneConfig.tagSentinel)); // 【CR88d · K6】
        properties.setProperty("tagSentinelPositive", Boolean.toString(BaneConfig.tagSentinelPositive)); // 【tbred B1】
        properties.setProperty("capabilityAudit", Boolean.toString(BaneConfig.capabilityAudit)); // 【CR88d · K7】
        properties.setProperty("capabilityAuditScore", Boolean.toString(BaneConfig.capabilityAuditScore)); // 【tbred B2】
        properties.setProperty("eventArbiter", Boolean.toString(BaneConfig.eventArbiter)); // 【tbred B3】
        properties.setProperty("identityAudit", Boolean.toString(BaneConfig.identityAudit)); // 【CR88d · A10】
        properties.setProperty("entryProbe", Boolean.toString(BaneConfig.entryProbe)); // 【CR88f · B6】
        properties.setProperty("combatDiag", Boolean.toString(BaneConfig.combatDiag)); // 【修1032】战斗诊断输出
        properties.setProperty("immortalCustody", Boolean.toString(BaneConfig.immortalCustody)); // 【修1037】
        properties.setProperty("immortalRenderHide", Boolean.toString(BaneConfig.immortalRenderHide)); // 【修1114】
        properties.setProperty("hideModMobRender", Boolean.toString(BaneConfig.hideModMobRender)); // 【修1116】屏蔽所有模组生物渲染
        properties.setProperty("swallowRealDeath", Boolean.toString(BaneConfig.swallowRealDeath)); // 【修1120】持剑时连真死界面一起吞
        properties.setProperty("goldenNoDeath", Boolean.toString(BaneConfig.goldenNoDeath)); // 【修1139】金身档不允许死
        properties.setProperty("goldenTwinGuard", Boolean.toString(BaneConfig.goldenTwinGuard)); // 【修1140】金身双影子
        properties.setProperty("bodyProofGuard", Boolean.toString(BaneConfig.bodyProofGuard)); // 【修1141】函数体完整性证明
        properties.setProperty("screenBanGuard", Boolean.toString(BaneConfig.screenBanGuard)); // 【修1121】封禁反复弹出的第三方界面
        properties.setProperty("pickInvisibleGuard", Boolean.toString(BaneConfig.pickInvisibleGuard)); // 【修1125】看不见=选不中（准星/交互排除不可见目标）
        properties.setProperty("swapOverlay", Boolean.toString(BaneConfig.swapOverlay));
        properties.setProperty("superForceRender", Boolean.toString(BaneConfig.superForceRender));
        properties.setProperty("allReturnSwap", Boolean.toString(BaneConfig.allReturnSwap));
        properties.setProperty("commandGuard", Boolean.toString(BaneConfig.commandGuard));
        properties.setProperty("commandGuardBlock", Boolean.toString(BaneConfig.commandGuardBlock));
        properties.setProperty("lethalCommandBlock", Boolean.toString(BaneConfig.lethalCommandBlock));
        properties.setProperty("lethalCommands", BaneConfig.lethalCommands);
        // 【20261227 · 缺口补齐 C-A~C-F】
        properties.setProperty("registrySelfHeal", Boolean.toString(BaneConfig.registrySelfHeal));
        properties.setProperty("registryQueryFallback", Boolean.toString(BaneConfig.registryQueryFallback));
        properties.setProperty("swordLock", Boolean.toString(BaneConfig.swordLock));
        properties.setProperty("externalCommandGuard", Boolean.toString(BaneConfig.externalCommandGuard));
        properties.setProperty("externalCommandRoots", str(BaneConfig.externalCommandRoots));
        properties.setProperty("externalCommandGuardAllow", str(BaneConfig.externalCommandGuardAllow));
        properties.setProperty("killSiteSeal", Boolean.toString(BaneConfig.killSiteSeal));
        properties.setProperty("killSiteSealRadius", Double.toString(BaneConfig.killSiteSealRadius));
        properties.setProperty("killSiteSealTtlMs", Integer.toString(BaneConfig.killSiteSealTtlMs));
        properties.setProperty("killSiteSealSweepPerTick", Integer.toString(BaneConfig.killSiteSealSweepPerTick));
        properties.setProperty("removalReplay", Boolean.toString(BaneConfig.removalReplay));
        properties.setProperty("removalReplayMaxTargets", Integer.toString(BaneConfig.removalReplayMaxTargets));
        properties.setProperty("removalReplayPacketsPerTick", Integer.toString(BaneConfig.removalReplayPacketsPerTick));
        properties.setProperty("spawnFieldGuard", Boolean.toString(BaneConfig.spawnFieldGuard));
        properties.setProperty("nearbyTypeScanRange", Integer.toString(BaneConfig.nearbyTypeScanRange));
        properties.setProperty("spawnFieldRadius", Integer.toString(BaneConfig.spawnFieldRadius));
        properties.setProperty("nearbyTypeBanPersist", Boolean.toString(BaneConfig.nearbyTypeBanPersist));
        properties.setProperty("returnPlaceGuard", Boolean.toString(BaneConfig.returnPlaceGuard));
        properties.setProperty("returnPlaceMaxLoops", Integer.toString(BaneConfig.returnPlaceMaxLoops));
        properties.setProperty("wardHoldGraceMs", Integer.toString(BaneConfig.wardHoldGraceMs));
        properties.setProperty("allyMods", BaneConfig.allyMods == null ? "" : BaneConfig.allyMods); // 【修662】
        properties.setProperty("nbtSourceEnabled", Boolean.toString(BaneConfig.nbtSourceEnabled)); // 【修662】
        properties.setProperty("nbtSourceMaxCount", Integer.toString(BaneConfig.nbtSourceMaxCount)); // 【修662】
        properties.setProperty("fakeHolderHealth", Integer.toString(BaneConfig.fakeHolderHealth));
        properties.setProperty("fakeHolderName", BaneConfig.fakeHolderName);
        properties.setProperty("fakeHolderInvulnerable", Boolean.toString(BaneConfig.fakeHolderInvulnerable));
        properties.setProperty("dummyHealth", Integer.toString(BaneConfig.dummyHealth));
        properties.setProperty("dummyArmor", Integer.toString(BaneConfig.dummyArmor));
        properties.setProperty("dummyInvulnerable", Boolean.toString(BaneConfig.dummyInvulnerable));
        properties.setProperty("dummyNoDeath", Boolean.toString(BaneConfig.dummyNoDeath));
        properties.setProperty("dummyKnockbackProof", Boolean.toString(BaneConfig.dummyKnockbackProof));
        properties.setProperty("dummyRegen", Double.toString(BaneConfig.dummyRegen));
        properties.setProperty("dummyInvisible", Boolean.toString(BaneConfig.dummyInvisible));
        properties.setProperty("dummyName", str(BaneConfig.dummyName));
        properties.setProperty("dummySwordWard", Boolean.toString(BaneConfig.dummySwordWard));
        properties.setProperty("dummyDamageLog", Boolean.toString(BaneConfig.dummyDamageLog));
        properties.setProperty("dummyDeathBroadcast", Boolean.toString(BaneConfig.dummyDeathBroadcast));
        properties.setProperty("dummyHitBroadcast", Boolean.toString(BaneConfig.dummyHitBroadcast));
        properties.setProperty("dummyStats", Boolean.toString(BaneConfig.dummyStats));
        properties.setProperty("fakeHolderVisible", Boolean.toString(BaneConfig.fakeHolderVisible));
        properties.setProperty("bareSwordWard", Boolean.toString(BaneConfig.bareSwordWard)); // 【修1018】裸靶带剑免死
        properties.setProperty("attrBaselineFix", Boolean.toString(BaneConfig.attrBaselineFix));
        properties.setProperty("swordIdentityFix", Boolean.toString(BaneConfig.swordIdentityFix));
        properties.setProperty("modeGuardFix", Boolean.toString(BaneConfig.modeGuardFix));
        properties.setProperty("serverObjectGuard", Boolean.toString(BaneConfig.serverObjectGuard));
        properties.setProperty("abilityBaselineFix", Boolean.toString(BaneConfig.abilityBaselineFix));
        properties.setProperty("worldReadGuard", Boolean.toString(BaneConfig.worldReadGuard));
        properties.setProperty("lightSentry", Boolean.toString(BaneConfig.lightSentry));
        properties.setProperty("renderObjectGuard", Boolean.toString(BaneConfig.renderObjectGuard));
        properties.setProperty("inputFaceGuard", Boolean.toString(BaneConfig.inputFaceGuard));
        properties.setProperty("containerObjectGuard", Boolean.toString(BaneConfig.containerObjectGuard));
        properties.setProperty("worldGenGuard", Boolean.toString(BaneConfig.worldGenGuard));
        properties.setProperty("playerIdentityGuard", Boolean.toString(BaneConfig.playerIdentityGuard));
        // 【修1088】实体压力层（补写盘，否则下次启动回默认）
        properties.setProperty("distanceSpoof", Boolean.toString(BaneConfig.distanceSpoof));
        properties.setProperty("attributeSuppress", Boolean.toString(BaneConfig.attributeSuppress));
        properties.setProperty("aiDisarm", Boolean.toString(BaneConfig.aiDisarm));
        // 【修1091】同族四个面
        properties.setProperty("attributePurge", Boolean.toString(BaneConfig.attributePurge));
        properties.setProperty("attributeMaxHealthZero", Boolean.toString(BaneConfig.attributeMaxHealthZero));
        properties.setProperty("effectStrip", Boolean.toString(BaneConfig.effectStrip));
        properties.setProperty("nbtStateScrub", Boolean.toString(BaneConfig.nbtStateScrub));
        properties.setProperty("capabilityRecon", Boolean.toString(BaneConfig.capabilityRecon));
        properties.setProperty("opponentTickFreeze", Boolean.toString(BaneConfig.opponentTickFreeze));
 // 【车45EY ·修615】卡顿归因台账
        properties.setProperty("hitCounter", Boolean.toString(BaneConfig.hitCounter));
        properties.setProperty("critStrength", BaneConfig.critStrength.name());
        try {
            // 【#8 · 2026-10-22】落盘前摘掉**确知死键**（实机 19:47:58：8 个键不属于任何字段 ⇒ 改了无效）。
            //   只摘这一批；其它未知键照旧保留（修619 的"不丢用户数据"不变）。
            try {
                int dropped = dropDeadKeys(properties);
                if (dropped > 0) {
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                            "[TerminalBane] [配置清理] 已从配置里移除 {} 个死键（改它们无效；清单见 docs/70）", dropped);
                }
            } catch (Throwable ignored) {
                /* 允许：清理失败不影响保存 */
            }
            File file = BaneConfig.file();
            if (file == null) {
                return false;
            }
            // 【20261226】配置界面编辑期间的 baseline 冲突检测：
            //   磁盘上某键已偏离打开界面时的值、且本次要写的值与磁盘不同 ⇒ 拒绝整次保存（保留磁盘值，不静默覆盖）。
            //   检测异常同样保守拒绝；其它路径（uiBase==null）完全保持原行为。
            if (uiBase != null) {
                int conflicts = uiBaselineConflicts(uiBase, properties, file);
                if (conflicts != 0) {
                    return false;
                }
            }
            File parent = file.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            // 【2026-10-21 · 评审 P1-2】原子落盘：先写 .tmp，再 ATOMIC_MOVE 覆盖；失败退回普通 move。
            //   原实现直接 FileOutputStream 覆盖 ⇒ 写到一半崩/被杀 = 配置截断（300 键全默认，且可能把危险默认写回）。
            File tmp = new File(parent, file.getName() + ".tmp");
            // 【修976】写盘前把"我们认识的键"记下来，供下次 load 校验（拼错的键会报警）
            try {
                KNOWN_KEYS.addAll(properties.stringPropertyNames());
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 【修1217】自写窗口：覆盖从原子 move 到 noteSelfWrite 重拍之间的竞态
            com.terminalbane.core.ConfigGuard.beginSelfWrite();
            try (OutputStream out = new FileOutputStream(tmp)) {
                properties.store(out, "TerminalBane v1.0.0 - config");
            }
            // 旧文件留一份 .bak（上一版可回滚）；失败不影响主流程。
            try {
                if (file.isFile()) {
                    java.nio.file.Files.copy(file.toPath(), new File(parent, file.getName() + ".bak").toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Throwable ignored) {
                /* 允许：备份失败不阻塞保存 */
            }
            try {
                java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException amns) {
                java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                try {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                } catch (Throwable ignored) {
                    /* 允许：临时文件清理失败不影响保存结果 */
                }
            }
            // 【修458 · 修457 隐患修正】必须在 store() **之后**重拍快照：
            //   原来插在 store() 之前 ⇒ 快照=旧内容 ⇒ 我们自己每次保存都会被守卫“还原”回去（自伤）。
            try {
                com.terminalbane.core.ConfigGuard.noteSelfWrite();
            } catch (Throwable ignored) {
            } finally {
                com.terminalbane.core.ConfigGuard.endSelfWrite();
            }
            // 【修1215】把本次真正落盘的变更打出来（最多 8 项 + 总项数 + 调用者）
            try {
                noteSaveDiff(before, properties);
            } catch (Throwable ignored) {
            }
            // 【20261226】保存成功 ⇒ 刷新 UI 基线（界面内后续再次点保存不会拿旧基线误报冲突）
            if (uiBase != null) {
                refreshUiBaseline(properties);
            }
            return true;
        } catch (Throwable t) {
            // 【修1217】异常路径也要关掉自写窗口，否则守卫从此永远不比对
            com.terminalbane.core.ConfigGuard.endSelfWrite();
            // 【修1215】写盘失败不再静默：界面要知道"这次改动没保留"
            com.terminalbane.core.SilentWatch.note("BaneConfigIO.save", t);
            return false;
        }
    }

    /** 【修1219】保存留痕节流时间戳。 */
    private static long lastNoteSaveDiffMs;

    /** 【修1215】保存留痕：列出本次写入相对旧文件的差异（无差异返回）。 */
    private static void noteSaveDiff(Properties before, Properties after) {
        try {
            if (after == null) {
                return;
            }
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (String k : after.stringPropertyNames()) {
                String a = after.getProperty(k);
                String b = before == null ? null : before.getProperty(k);
                if (a == null || a.equals(b)) {
                    continue;
                }
                if (n < 8) {
                    sb.append(k).append('=').append(a).append(' ');
                }
                n++;
            }
            // 【修1219】统计被删掉的键（原来只遍历 after，删键永远看不见）
            int removed = 0;
            if (before != null) {
                for (String k : before.stringPropertyNames()) {
                    if (!after.containsKey(k)) {
                        removed++;
                        if (removed <= 4) {
                            sb.append("-").append(k).append(' ');
                        }
                    }
                }
            }
            if (n == 0 && removed == 0) {
                return;
            }
            // 首存（before=null）把 455 键全算变更 ⇒ 只报总数，不刷一整屏
            String detail = before == null ? ("首次写入 " + after.size() + " 键") : sb.toString();
            // 连续小改动降噪：3 秒内且变更 ≤2 项就不重复打
            long now = TrustedClock.monoMillis();
            if (before != null && now - lastNoteSaveDiffMs < 3000L && n <= 2 && removed == 0) {
                return;
            }
            lastNoteSaveDiffMs = now;
            String caller = "-";
            try {
                for (StackTraceElement e : new Throwable().getStackTrace()) {
                    String cn = e.getClassName();
                    if (cn.startsWith("com.terminalbane.core.BaneConfigIO")
                            || cn.startsWith("com.terminalbane.core.BaneConfig")) {
                        continue;
                    }
                    caller = cn + "#" + e.getMethodName();
                    break;
                }
            } catch (Throwable ignored) {
                /* 允许：取不到调用者不影响保存 */
            }
            org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                    "[TerminalBane] [修1215 配置已保存] {} 项变更/{} 项删除：{}{}｜caller={}",
                    n, removed, detail, (n > 8 || removed > 4) ? "…" : "", caller);
        } catch (Throwable ignored) {
            /* 允许：留痕失败不影响保存 */
        }
    }

    /**
     * 【#8】已知死键：文件里有、代码里**没有对应字段**（旧版遗留 / 已合并 / 隐藏）。
     * 清掉它们，用户才不会"以为在调参"；清单与 docs/70-键的合并与隐藏清单.md 对齐。
     * <p>边界：**只删这一批**；其它未知键保持原样（不吃掉未来版本的键）。
     */
    private static final String[] DEAD_KEYS = {
            "typeBanVanilla",   // → typeAutoBan（修622 改名）
            "allowDowngrade",   // 旧降级闸
            "sealVanilla",      // → vanillaHostSeal
            "fix610Applied",    // 内部状态（不该出现在配置里）
            "codeDefense",      // → bytecodeGuardEnabled
            "immortalSlay",     // → killFinish 系列
            "selfCheckSnap",    // 内部状态（快照）
            "lootImmortal",     // → killFinish 掉落策略
    };

    /** @return 实际摘掉的键数 */
    private static int dropDeadKeys(Properties properties) {
        int n = 0;
        for (String k : DEAD_KEYS) {
            if (properties.getProperty(k) != null) {
                properties.remove(k);
                n++;
            }
        }
        return n;
    }

    /** 【修653b】旧版（修648/649）完整默认配色 → 新版石墨青紫。任一键自定义/缺失/坏值都不迁移。 */
    static boolean migrateLegacyUiPalette(java.util.Properties properties) {
        final String[] keys = {"uiPanelColor", "uiPanelBorderColor", "uiTextColor", "uiTextDimColor",
                "uiTextMutedColor", "uiAccentColor", "uiTabSelectedColor", "uiTabHoverColor",
                "uiTrackColor", "uiKnobColor", "uiSearchColor"};
        final int[] old = {0xF4FBFBFC, 0xD9FFFFFF, 0xFF2B3037, 0xFF5A6068, 0xFF8A9098,
                0x00272A30, 0x1434383F, 0x0D34383F, 0xFFD7DADF, 0xFFF8F8FA, 0xFFE9ECEF};
        final int[] next = {0xFA171B24, 0xFF3B465B, 0xFFF1F5FC, 0xFFC4CEDD, 0xFF9AAAC0,
                0x007363CD, 0xFF233F4B, 0xFF293345, 0xFF48556B, 0xFFF1F5FC, 0xFF222B39};
        try {
            for (int i = 0; i < keys.length; i++) {
                String value = properties.getProperty(keys[i]);
                if (value == null || Integer.parseInt(value.trim()) != old[i]) {
                    return false;
                }
            }
            for (int i = 0; i < keys.length; i++) {
                properties.setProperty(keys[i], Integer.toString(next[i]));
            }
            return true;
        } catch (Throwable ignored) {
            /* 允许：坏值/非数字 ⇒ 视为自定义，不迁移 */
            return false;
        }
    }

static boolean readBool(Properties properties, String key, boolean fallback) {
        try {
            String value = properties.getProperty(key);
            if (value == null) {
                return fallback;
            }
            // 【车45BM ·修556】严格解析：只认 true/false；非法值（1/yes/on/空）保留默认并留证。
            //  原来 Boolean.parseBoolean ⇒ 垃圾值被当 false（静默降级）。
            // 【车45BW ·修561】★先剥行尾内联注释★：`.properties` 里**行中 `#` 不是注释**，
            //  否则 `key=false # 说明` 会被判为非法 ⇒ 回退**默认 true**（开关“关不掉”）。
            String t = value;
            int h = t.indexOf('#');
            if (h >= 0) {
                t = t.substring(0, h);
            }
            t = t.trim();
            if ("true".equalsIgnoreCase(t)) {
                return true;
            }
            if ("false".equalsIgnoreCase(t)) {
                return false;
            }
            if (!t.isEmpty()) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane")
                        .warn("[配置审计] 键 {} 的值不是 true/false（=\"{}\"）⇒ 已忽略，沿用默认 {}", key, t, fallback);
            }
            return fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

static double readDouble(Properties properties, String key, double fallback) {
        try {
            String value = properties.getProperty(key);
            if (value == null) {
                return fallback;
            }
            // 【接手轮 · 复核 P2】与 readBool/readInt 同口径：先 trim、再剥**行尾内联注释**。
            //   原来直接 parseDouble：`BaneConfig.chainRange=6.0 # 注` / 尾随空格 ⇒ NumberFormatException
            //   ⇒ 静默回退默认值（用户以为改了、其实没改）。
            String t = value.trim();
            int h = t.indexOf('#');
            if (h >= 0) {
                t = t.substring(0, h).trim();
            }
            return t.isEmpty() ? fallback : Double.parseDouble(t);
        } catch (Throwable ignored) {
            /* 允许：非法值回退默认（readBool 那条会留证；这里保持与 readInt 同级的静默回退） */
            return fallback;
        }
    }

/** 【修1219】字符串键统一空值口径：null 会让 Properties.setProperty 抛 NPE，整个 save 失败。 */
static String str(String v) {
    return v == null ? "" : v;
}

/** 【修1219】long 键直接读，避免先转 int 造成 >2^31 值截断。 */
static long readLong(Properties properties, String key, long fallback) {
    try {
        String v = properties.getProperty(key);
        return v == null ? fallback : Long.parseLong(v.trim());
    } catch (Throwable t) {
        return fallback;
    }
}

static int readInt(Properties properties, String key, int fallback) {
        try {
            String value = properties.getProperty(key);
            return value == null ? fallback : Integer.parseInt(value.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

static <T extends Enum<T>> T readEnum(Properties properties, String key, Class<T> type, T fallback) {
        try {
            String value = properties.getProperty(key);
            return value == null ? fallback : Enum.valueOf(type, value);
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
