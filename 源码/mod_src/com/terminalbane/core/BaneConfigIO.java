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
final class BaneConfigIO {

    private BaneConfigIO() {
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
        // 【车45CS ·修570】★逃生闸必须先读（readGuardBool 要用它）——以前只用 getProperty 现读，save() 不写它 ⇒ 每次启动被冲掉
        BaneConfig.clientHooks = readBool(properties, "clientHooks", BaneConfig.clientHooks); // 【车45CF ·修565】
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
        BaneConfig.posTrace = readBool(properties, "posTrace", BaneConfig.posTrace);
        BaneConfig.fixPlayerBox = readBool(properties, "fixPlayerBox", BaneConfig.fixPlayerBox);
        BaneConfig.fixPlayerPos = readBool(properties, "fixPlayerPos", BaneConfig.fixPlayerPos);
        BaneConfig.chainKill = readBool(properties, "chainKill", BaneConfig.chainKill);
        BaneConfig.chainRange = readDouble(properties, "chainRange", BaneConfig.chainRange);
        BaneConfig.slayLightning = readBool(properties, "slayLightning", BaneConfig.slayLightning);
        // 【修310】击杀闪电降量（概率 / 时间节流）
        BaneConfig.slayLightningPercent = readInt(properties, "slayLightningPercent", BaneConfig.slayLightningPercent);
        BaneConfig.slayLightningMinMs = readInt(properties, "slayLightningMinMs", BaneConfig.slayLightningMinMs);
        // 【修447】击杀闪电「永爱形态」/ 永爱式收尾
        BaneConfig.slayLightningLikeForever = readBool(properties, "slayLightningLikeForever",
                BaneConfig.slayLightningLikeForever);
        BaneConfig.slayLightningBurstCount = readInt(properties, "slayLightningBurstCount", BaneConfig.slayLightningBurstCount);
        BaneConfig.slayLightningSamePoint = readBool(properties, "slayLightningSamePoint", BaneConfig.slayLightningSamePoint);
        BaneConfig.killFinishHoldMs = (long) readInt(properties, "killFinishHoldMs", (int) BaneConfig.killFinishHoldMs);
        BaneConfig.killFinishTypeSweep = readBool(properties, "killFinishTypeSweep", BaneConfig.killFinishTypeSweep);
        BaneConfig.omnimobsCompat = readBool(properties, "omnimobsCompat", BaneConfig.omnimobsCompat);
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
        BaneConfig.attackFakePlayers = BaneConfig.readGuardBool(properties, "attackFakePlayers"); // 【修241 d3】守卫化：降级需令牌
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
        BaneConfig.boundaryPurge = readBool(properties, "boundaryPurge", BaneConfig.boundaryPurge); // 【接手轮 2026-10-17】
        BaneConfig.boundarySwapContainers = readBool(properties, "boundarySwapContainers", BaneConfig.boundarySwapContainers);
        BaneConfig.boundaryGuardianOff = readBool(properties, "boundaryGuardianOff", BaneConfig.boundaryGuardianOff);
        BaneConfig.boundaryClearBackup = readBool(properties, "boundaryClearBackup", BaneConfig.boundaryClearBackup);
        BaneConfig.boundaryClientPurge = readBool(properties, "boundaryClientPurge", BaneConfig.boundaryClientPurge);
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
        BaneConfig.swordStallRadius = readDouble(properties, "swordStallRadius", BaneConfig.swordStallRadius); // 【第32轮修114】
        BaneConfig.swordStallSeconds = readDouble(properties, "swordStallSeconds", BaneConfig.swordStallSeconds); // 【第32轮修114】
        BaneConfig.swordParry = readBool(properties, "swordParry", BaneConfig.swordParry); // 【第32轮修135】
        BaneConfig.swordParryFreezeSeconds = readDouble(properties, "swordParryFreezeSeconds", BaneConfig.swordParryFreezeSeconds); // 【第32轮修135】
        BaneConfig.swordParryJustSeconds = readDouble(properties, "swordParryJustSeconds", BaneConfig.swordParryJustSeconds); // 【第32轮修135】
        BaneConfig.swordBlockAnim = readBool(properties, "swordBlockAnim", BaneConfig.swordBlockAnim); // 【第32轮修171】
        BaneConfig.swordParryPulse = readBool(properties, "swordParryPulse", BaneConfig.swordParryPulse); // 【第32轮修183】
        BaneConfig.swordRefill = readBool(properties, "swordRefill", BaneConfig.swordRefill); // 【第32轮修188】
        BaneConfig.buffAura = readBool(properties, "buffAura", BaneConfig.buffAura);
        BaneConfig.fancyUi = readBool(properties, "fancyUi", BaneConfig.fancyUi);
        BaneConfig.vanillaUi = readBool(properties, "vanillaUi", BaneConfig.vanillaUi); // 【第32轮修93】
        BaneConfig.wanyueUi = readBool(properties, "wanyueUi", BaneConfig.wanyueUi); // 【修647】婉月皮肤
        BaneConfig.wanyueTextScale = readInt(properties, "wanyueTextScale", BaneConfig.wanyueTextScale); // 【修649】文字放大
        BaneConfig.uiSmooth = readBool(properties, "uiSmooth", BaneConfig.uiSmooth); // 【第32轮修86】
        BaneConfig.fancySword = readBool(properties, "fancySword", BaneConfig.fancySword);
        BaneConfig.starSwordSkin = readBool(properties, "starSwordSkin", BaneConfig.starSwordSkin);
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
        BaneConfig.leftClickMode = readEnum(properties, "leftClickMode", BaneConfig.LeftClickMode.class, BaneConfig.leftClickMode);
        BaneConfig.healthTakeover = readBool(properties, "healthTakeover", BaneConfig.healthTakeover);
        // 【CR86a】一局一行 vs 上一局（写 FCL/terminalbane-digest.txt）；默认开，只为"能对账"。
        BaneConfig.sessionDigest = readBool(properties, "sessionDigest", BaneConfig.sessionDigest);
        BaneConfig.combatMaster = readBool(properties, "combatMaster", BaneConfig.combatMaster);
        BaneConfig.allReturnEnabled = readBool(properties, "allReturnEnabled", BaneConfig.allReturnEnabled); // 【修402】
        // 【修423】★用户要求：进游戏默认关闭「全返回」★
        //   代码默认本来就是 false，但**历史配置文件**里被写成 true（实机 config/terminalbane.properties:169
        //   = BaneConfig.allReturnEnabled=true）⇒ 一进游戏就是开着的。这里读完之后**强制归位为关**：
        //   ⇒ 每次进游戏都是关的；需要时在游戏内手动开（键位/审计页），或改本开关的默认值。
        BaneConfig.allReturnEnabled = false;
        try {
            BaneConfig.allReturnLevel = Integer.parseInt(properties.getProperty("allReturnLevel",
                    Integer.toString(BaneConfig.allReturnLevel)).trim());
        } catch (Throwable ignored) {
        }
        BaneConfig.leftClickHitAny = readBool(properties, "leftClickHitAny", BaneConfig.leftClickHitAny); // 【第32轮修139】
        BaneConfig.swordStallClearFx = readBool(properties, "swordStallClearFx", BaneConfig.swordStallClearFx); // 【第32轮修139】
        BaneConfig.bladeObjModel = readBool(properties, "bladeObjModel", BaneConfig.bladeObjModel); // 【第32轮修144】
        BaneConfig.swordYaHoldPurge = readBool(properties, "swordYaHoldPurge", BaneConfig.swordYaHoldPurge); // 【第32轮修146】
        BaneConfig.swordYaHoldPurgeInterval = readInt(properties, "swordYaHoldPurgeInterval", BaneConfig.swordYaHoldPurgeInterval); // 【第32轮修146】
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
        BaneConfig.hmbAttackCompat = readBool(properties, "hmbAttackCompat", BaneConfig.hmbAttackCompat);
        BaneConfig.syncTypeGuard = readBool(properties, "syncTypeGuard", BaneConfig.syncTypeGuard); // 【车45CY · 修573】
        BaneConfig.bossBarGate = readBool(properties, "bossBarGate", BaneConfig.bossBarGate); // 【车45CZ · 修574】
        BaneConfig.writerTrace = readBool(properties, "writerTrace", BaneConfig.writerTrace); // 【车45DE · 修577】
        BaneConfig.clientDirectGate = readBool(properties, "clientDirectGate", BaneConfig.clientDirectGate); // 【车45DH · 修579】
        BaneConfig.loadShedEnabled = readBool(properties, "loadShedEnabled", BaneConfig.loadShedEnabled); // 【车45DK · 修582】
        BaneConfig.antiRecur = readBool(properties, "antiRecur", BaneConfig.antiRecur); // 【车45DO · 修585】
        BaneConfig.serverPacketGate = readBool(properties, "serverPacketGate", BaneConfig.serverPacketGate); // 【车45DU · 修588】
        BaneConfig.serverPacketGateBlock = readBool(properties, "serverPacketGateBlock", BaneConfig.serverPacketGateBlock); // 【车45DU · 修588】
        BaneConfig.crossSession = readBool(properties, "crossSession", BaneConfig.crossSession); // 【车45DW · 修590】
        BaneConfig.outboundGate = readBool(properties, "outboundGate", BaneConfig.outboundGate); // 【车45DW · 修590】
        BaneConfig.critEffect = readBool(properties, "critEffect", BaneConfig.critEffect);
        BaneConfig.attackRange = readDouble(properties, "attackRange", BaneConfig.attackRange);
        BaneConfig.swordSweep = readBool(properties, "swordSweep", BaneConfig.swordSweep);
        BaneConfig.sweepRange = readDouble(properties, "sweepRange", BaneConfig.sweepRange);
        BaneConfig.specialRange = readDouble(properties, "specialRange", BaneConfig.specialRange);
        BaneConfig.sneakReleaseSweep = readBool(properties, "sneakReleaseSweep", BaneConfig.sneakReleaseSweep);
        BaneConfig.rightClickClearItems = readBool(properties, "rightClickClearItems", BaneConfig.rightClickClearItems);
        BaneConfig.defenseEnabled = readBool(properties, "defenseEnabled", BaneConfig.defenseEnabled);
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
        BaneConfig.puppetWard = readBool(properties, "puppetWard", BaneConfig.puppetWard);
        BaneConfig.puppetSwordHit = readBool(properties, "puppetSwordHit", BaneConfig.puppetSwordHit);
        BaneConfig.puppetVoidRescue = readBool(properties, "puppetVoidRescue", BaneConfig.puppetVoidRescue);
        BaneConfig.dropDedupe = readBool(properties, "dropDedupe", BaneConfig.dropDedupe);
        BaneConfig.spawnOnlyModded = readBool(properties, "spawnOnlyModded", BaneConfig.spawnOnlyModded);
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
        BaneConfig.deathItemSweep = readBool(properties, "deathItemSweep", BaneConfig.deathItemSweep);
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
        BaneConfig.tagSentinel = readBool(properties, "tagSentinel", BaneConfig.tagSentinel); // 【CR88d · K6】
        BaneConfig.capabilityAudit = readBool(properties, "capabilityAudit", BaneConfig.capabilityAudit); // 【CR88d · K7】
        BaneConfig.identityAudit = readBool(properties, "identityAudit", BaneConfig.identityAudit); // 【CR88d · A10】
        BaneConfig.entryProbe = readBool(properties, "entryProbe", BaneConfig.entryProbe); // 【CR88f · B6】
        BaneConfig.swapOverlay = readBool(properties, "swapOverlay", BaneConfig.swapOverlay);
        BaneConfig.superForceRender = readBool(properties, "superForceRender", BaneConfig.superForceRender);
        BaneConfig.allReturnSwap = readBool(properties, "allReturnSwap", BaneConfig.allReturnSwap);
        BaneConfig.commandGuard = readBool(properties, "commandGuard", BaneConfig.commandGuard);
        BaneConfig.commandGuardBlock = readBool(properties, "commandGuardBlock", BaneConfig.commandGuardBlock);
        BaneConfig.lethalCommandBlock = readBool(properties, "lethalCommandBlock", BaneConfig.lethalCommandBlock);
        BaneConfig.lethalCommands = properties.getProperty("lethalCommands", BaneConfig.lethalCommands);
        BaneConfig.wardHoldGraceMs = readInt(properties, "wardHoldGraceMs", BaneConfig.wardHoldGraceMs);
        BaneConfig.fakeHolderHealth = readInt(properties, "fakeHolderHealth", BaneConfig.fakeHolderHealth);
        BaneConfig.fakeHolderName = properties.getProperty("fakeHolderName", BaneConfig.fakeHolderName);
        BaneConfig.fakeHolderInvulnerable = readBool(properties, "fakeHolderInvulnerable", BaneConfig.fakeHolderInvulnerable);
        BaneConfig.fakeHolderVisible = readBool(properties, "fakeHolderVisible", BaneConfig.fakeHolderVisible);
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
        int loadedVersion = readInt(properties, "configVersion", 0);
        BaneConfig.configVersion = loadedVersion;
        if (loadedVersion < BaneConfig.CURRENT_CONFIG_VERSION) {
            try {
                boolean migrated = BaneConfig.applyLegacyMigrationIfNeeded();
                if (file.isFile()) {
                    save();
                }
                org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                        "[TerminalBane] [配置迁移] {}（BaneConfig.configVersion {} → {}）",
                        migrated ? "旧上帝档已切到实战档" : "旧配置只补版本号，未改已有值",
                        loadedVersion, BaneConfig.CURRENT_CONFIG_VERSION);
            } catch (Throwable t) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [配置迁移] 失败（保留内存值）：{}", t.toString());
            }
        }

        BaneConfig.applyFxLevel();   // 【修626-BN】特效档位（-1 = 不干预）
    }

public static void save() {
        Properties properties = new Properties();
        // 【车45FB ·修619】★先并入现有文件★：save() 原来是“新建 Properties + store” ⇒
        //   只写自己认识的键，**未知/历史键会被整行抹掉**（“可读不可存”事故家族的根因）。
        //   现在把现有键值先 load 进来，再覆盖式 set 我们的键 ⇒ 版本升级/漏键都不再丢数据。
        try {
            File prev = BaneConfig.file();
            if (prev != null && prev.isFile()) {
                try (java.io.Reader in = new java.io.InputStreamReader(
                        new FileInputStream(prev), java.nio.charset.StandardCharsets.UTF_8)) {
                    properties.load(in);
                }
            }
        } catch (Throwable ignored) {
        }
        properties.setProperty("clientHooks", Boolean.toString(BaneConfig.clientHooks)); // 【车45CF ·修565】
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
        properties.setProperty("posTrace", Boolean.toString(BaneConfig.posTrace));
        properties.setProperty("fixPlayerBox", Boolean.toString(BaneConfig.fixPlayerBox));
        properties.setProperty("fixPlayerPos", Boolean.toString(BaneConfig.fixPlayerPos));
        properties.setProperty("chainKill", Boolean.toString(BaneConfig.chainKill));
        properties.setProperty("chainRange", Double.toString(BaneConfig.chainRange));
        properties.setProperty("slayLightning", Boolean.toString(BaneConfig.slayLightning));
        // 【修310】击杀闪电降量（概率 / 时间节流）
        properties.setProperty("slayLightningPercent", Integer.toString(BaneConfig.slayLightningPercent));
        properties.setProperty("slayLightningMinMs", Integer.toString(BaneConfig.slayLightningMinMs));
        // 【车45DB · 修575】F1 修复：这四键原先「可读不可存」（save() 重写文件时被抹掉 ⇒ 下次启动回落默认）
        properties.setProperty("slayLightningLikeForever", Boolean.toString(BaneConfig.slayLightningLikeForever));
        properties.setProperty("slayLightningBurstCount", Integer.toString(BaneConfig.slayLightningBurstCount));
        properties.setProperty("slayLightningSamePoint", Boolean.toString(BaneConfig.slayLightningSamePoint));
        properties.setProperty("killFinishHoldMs", Integer.toString((int) BaneConfig.killFinishHoldMs));
        properties.setProperty("killFinishTypeSweep", Boolean.toString(BaneConfig.killFinishTypeSweep));
        properties.setProperty("omnimobsCompat", Boolean.toString(BaneConfig.omnimobsCompat));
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
        properties.setProperty("boundaryPurge", Boolean.toString(BaneConfig.boundaryPurge)); // 【接手轮 2026-10-17】
        properties.setProperty("boundarySwapContainers", Boolean.toString(BaneConfig.boundarySwapContainers));
        properties.setProperty("boundaryGuardianOff", Boolean.toString(BaneConfig.boundaryGuardianOff));
        properties.setProperty("boundaryClearBackup", Boolean.toString(BaneConfig.boundaryClearBackup));
        properties.setProperty("boundaryClientPurge", Boolean.toString(BaneConfig.boundaryClientPurge));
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
        properties.setProperty("swordStallRadius", Double.toString(BaneConfig.swordStallRadius)); // 【第32轮修114】
        properties.setProperty("swordStallSeconds", Double.toString(BaneConfig.swordStallSeconds)); // 【第32轮修114】
        properties.setProperty("swordParry", Boolean.toString(BaneConfig.swordParry)); // 【第32轮修135】
        properties.setProperty("swordParryFreezeSeconds", Double.toString(BaneConfig.swordParryFreezeSeconds)); // 【第32轮修135】
        properties.setProperty("swordParryJustSeconds", Double.toString(BaneConfig.swordParryJustSeconds)); // 【第32轮修135】
        properties.setProperty("swordBlockAnim", Boolean.toString(BaneConfig.swordBlockAnim)); // 【第32轮修171】
        properties.setProperty("swordParryPulse", Boolean.toString(BaneConfig.swordParryPulse)); // 【第32轮修183】
        properties.setProperty("swordRefill", Boolean.toString(BaneConfig.swordRefill)); // 【第32轮修188】
        properties.setProperty("buffAura", Boolean.toString(BaneConfig.buffAura));
        properties.setProperty("fancyUi", Boolean.toString(BaneConfig.fancyUi));
        properties.setProperty("vanillaUi", Boolean.toString(BaneConfig.vanillaUi)); // 【第32轮修93】
        properties.setProperty("wanyueUi", Boolean.toString(BaneConfig.wanyueUi)); // 【修647】婉月皮肤
        properties.setProperty("wanyueTextScale", Integer.toString(BaneConfig.wanyueTextScale)); // 【修649】文字放大
        properties.setProperty("uiSmooth", Boolean.toString(BaneConfig.uiSmooth)); // 【第32轮修86】
        properties.setProperty("fancySword", Boolean.toString(BaneConfig.fancySword));
        properties.setProperty("starSwordSkin", Boolean.toString(BaneConfig.starSwordSkin));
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
        properties.setProperty("leftClickMode", BaneConfig.leftClickMode.name());
        properties.setProperty("healthTakeover", Boolean.toString(BaneConfig.healthTakeover));
        // 【CR86a】一局一行的会话摘要（默认开；只写一行文本，不改玩法）
        properties.setProperty("sessionDigest", Boolean.toString(BaneConfig.sessionDigest));
        properties.setProperty("combatMaster", Boolean.toString(BaneConfig.combatMaster));
        properties.setProperty("allReturnEnabled", Boolean.toString(BaneConfig.allReturnEnabled)); // 【修402】
        properties.setProperty("allReturnLevel", Integer.toString(BaneConfig.allReturnLevel));
        properties.setProperty("leftClickHitAny", Boolean.toString(BaneConfig.leftClickHitAny)); // 【第32轮修139】
        properties.setProperty("swordStallClearFx", Boolean.toString(BaneConfig.swordStallClearFx)); // 【第32轮修139】
        properties.setProperty("bladeObjModel", Boolean.toString(BaneConfig.bladeObjModel)); // 【第32轮修144】
        properties.setProperty("swordYaHoldPurge", Boolean.toString(BaneConfig.swordYaHoldPurge)); // 【第32轮修146】
        properties.setProperty("swordYaHoldPurgeInterval", Integer.toString(BaneConfig.swordYaHoldPurgeInterval)); // 【第32轮修146】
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
        properties.setProperty("hmbAttackCompat", Boolean.toString(BaneConfig.hmbAttackCompat));
        properties.setProperty("syncTypeGuard", Boolean.toString(BaneConfig.syncTypeGuard)); // 【车45CY · 修573】
        properties.setProperty("bossBarGate", Boolean.toString(BaneConfig.bossBarGate)); // 【车45CZ · 修574】
        properties.setProperty("writerTrace", Boolean.toString(BaneConfig.writerTrace)); // 【车45DE · 修577】
        properties.setProperty("clientDirectGate", Boolean.toString(BaneConfig.clientDirectGate)); // 【车45DH · 修579】
        properties.setProperty("loadShedEnabled", Boolean.toString(BaneConfig.loadShedEnabled)); // 【车45DK · 修582】
        properties.setProperty("antiRecur", Boolean.toString(BaneConfig.antiRecur)); // 【车45DO · 修585】
        properties.setProperty("serverPacketGate", Boolean.toString(BaneConfig.serverPacketGate)); // 【车45DU · 修588】
        properties.setProperty("serverPacketGateBlock", Boolean.toString(BaneConfig.serverPacketGateBlock)); // 【车45DU · 修588】
        properties.setProperty("crossSession", Boolean.toString(BaneConfig.crossSession)); // 【车45DW · 修590】
        properties.setProperty("outboundGate", Boolean.toString(BaneConfig.outboundGate)); // 【车45DW · 修590】
        properties.setProperty("critEffect", Boolean.toString(BaneConfig.critEffect));
        properties.setProperty("attackRange", Double.toString(BaneConfig.attackRange));
        properties.setProperty("swordSweep", Boolean.toString(BaneConfig.swordSweep));
        properties.setProperty("sweepRange", Double.toString(BaneConfig.sweepRange));
        properties.setProperty("specialRange", Double.toString(BaneConfig.specialRange));
        properties.setProperty("sneakReleaseSweep", Boolean.toString(BaneConfig.sneakReleaseSweep));
        properties.setProperty("rightClickClearItems", Boolean.toString(BaneConfig.rightClickClearItems));
        properties.setProperty("defenseEnabled", Boolean.toString(BaneConfig.defenseEnabled));
        properties.setProperty("configGuard", Boolean.toString(BaneConfig.configGuard));   // 【CS43】配置守卫开关
        properties.setProperty("counterFloorOff", Boolean.toString(BaneConfig.counterFloorOff));   // 【CS43】档位地板开关
        properties.setProperty("immuneDamage", Boolean.toString(BaneConfig.immuneDamage));
        properties.setProperty("immuneDeath", Boolean.toString(BaneConfig.immuneDeath));
        properties.setProperty("regenPerTick", Double.toString(BaneConfig.regenPerTick));
        properties.setProperty("clearEffects", Boolean.toString(BaneConfig.clearEffects));
        properties.setProperty("fallFireImmune", Boolean.toString(BaneConfig.fallFireImmune));
        properties.setProperty("holderWard", Boolean.toString(BaneConfig.holderWard));
        properties.setProperty("holderWardRead", Boolean.toString(BaneConfig.holderWardRead));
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
        properties.setProperty("puppetWard", Boolean.toString(BaneConfig.puppetWard));
        properties.setProperty("puppetSwordHit", Boolean.toString(BaneConfig.puppetSwordHit));
        properties.setProperty("puppetVoidRescue", Boolean.toString(BaneConfig.puppetVoidRescue));
        properties.setProperty("dropDedupe", Boolean.toString(BaneConfig.dropDedupe));
        properties.setProperty("spawnOnlyModded", Boolean.toString(BaneConfig.spawnOnlyModded));
        properties.setProperty("memoryReconcile", Boolean.toString(BaneConfig.memoryReconcile));
        properties.setProperty("agentDrillHint", BaneConfig.agentDrillHint);
        properties.setProperty("mixinGateOff", BaneConfig.mixinGateOff); // 【修626-CS】Mixin 逐项关闭（默认空=全部照旧）
        properties.setProperty("freezeAnimatedTextures", Boolean.toString(BaneConfig.freezeAnimatedTextures)); // 【修626-CS12】冻结动画纹理
        properties.setProperty("inventorySpillGate", Boolean.toString(BaneConfig.inventorySpillGate));
        properties.setProperty("threadChurnBackoff", Boolean.toString(BaneConfig.threadChurnBackoff));
        properties.setProperty("threadChurnHardActs", Integer.toString(BaneConfig.threadChurnHardActs));
        properties.setProperty("threadChurnNoBackoffTokens", BaneConfig.threadChurnNoBackoffTokens);
        properties.setProperty("playerTpGate", Boolean.toString(BaneConfig.playerTpGate));
        properties.setProperty("screenPurge", Boolean.toString(BaneConfig.screenPurge));
        properties.setProperty("screenPurgeHideHud", Boolean.toString(BaneConfig.screenPurgeHideHud));
        properties.setProperty("itemQuarantine", Boolean.toString(BaneConfig.itemQuarantine));
        properties.setProperty("deathItemSweep", Boolean.toString(BaneConfig.deathItemSweep));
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
        properties.setProperty("tagSentinel", Boolean.toString(BaneConfig.tagSentinel)); // 【CR88d · K6】
        properties.setProperty("capabilityAudit", Boolean.toString(BaneConfig.capabilityAudit)); // 【CR88d · K7】
        properties.setProperty("identityAudit", Boolean.toString(BaneConfig.identityAudit)); // 【CR88d · A10】
        properties.setProperty("entryProbe", Boolean.toString(BaneConfig.entryProbe)); // 【CR88f · B6】
        properties.setProperty("swapOverlay", Boolean.toString(BaneConfig.swapOverlay));
        properties.setProperty("superForceRender", Boolean.toString(BaneConfig.superForceRender));
        properties.setProperty("allReturnSwap", Boolean.toString(BaneConfig.allReturnSwap));
        properties.setProperty("commandGuard", Boolean.toString(BaneConfig.commandGuard));
        properties.setProperty("commandGuardBlock", Boolean.toString(BaneConfig.commandGuardBlock));
        properties.setProperty("lethalCommandBlock", Boolean.toString(BaneConfig.lethalCommandBlock));
        properties.setProperty("lethalCommands", BaneConfig.lethalCommands);
        properties.setProperty("wardHoldGraceMs", Integer.toString(BaneConfig.wardHoldGraceMs));
        properties.setProperty("fakeHolderHealth", Integer.toString(BaneConfig.fakeHolderHealth));
        properties.setProperty("fakeHolderName", BaneConfig.fakeHolderName);
        properties.setProperty("fakeHolderInvulnerable", Boolean.toString(BaneConfig.fakeHolderInvulnerable));
        properties.setProperty("fakeHolderVisible", Boolean.toString(BaneConfig.fakeHolderVisible));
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
                return;
            }
            File parent = file.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            // 【2026-10-21 · 评审 P1-2】原子落盘：先写 .tmp，再 ATOMIC_MOVE 覆盖；失败退回普通 move。
            //   原实现直接 FileOutputStream 覆盖 ⇒ 写到一半崩/被杀 = 配置截断（300 键全默认，且可能把危险默认写回）。
            File tmp = new File(parent, file.getName() + ".tmp");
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
            }
        } catch (Throwable ignored) {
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
