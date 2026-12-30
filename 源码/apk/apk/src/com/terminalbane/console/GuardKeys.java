package com.terminalbane.console;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 【修1025-APK】与 mod 侧"桥写面拒绝集"同源的键名单（K2）。
 *
 * <p>背景：mod 修952/修1021 起，{@code /tb/toggle} 会先拒封条键（DefenseSeal）、危险键
 * （DANGEROUS_KEYS）和"名字像防御键"的新键（isDefenseLikeName），而 APK 1.8.9 仍把它们
 * 画成可写开关 ⇒ panic/预设/遥控/配置页"点了没生效却提示成功"。
 *
 * <p>这份名单是 **APK 侧的快照镜像**（mod 源码：{@code BaneBridgeCore.java}、
 * {@code DefenseSeal.java}）。mod 以后新增封条字段时：要么同步这里，要么（更好）
 * 由 mod 在 {@code /tb/schema} 每项增 {@code toggleAllowed} 字段、APK 直接按它渲染
 * （契约变更已列给 integration，proto 需 +1）。
 *
 * <p>纪律：这里只做"已知会拒的键"的 UX 层判断；真正的兜底是**所有 toggle 调用都必须
 * 检查响应 {@code "ok":true}**，因此即使名单落后，也会显示"被 mod 拒绝"而不是假成功。
 */
public final class GuardKeys {

    /** mod BaneBridgeCore.DANGEROUS_KEYS（19 项 +【修1021】bareSwordWard = 20）。 */
    private static final Set<String> DANGEROUS = new HashSet<String>(Arrays.asList(
            "safeMode", "labMode", "mixinAttack", "mixinDefense", "mixinObserve",
            "lethalCommandBlock", "commandGuard", "blockGuard", "customPayloadGate",
            "itemQuarantine", "deathItemSweep", "voidRescue", "klassGuard",
            "worldGenGuard", "swordDropGuard", "containerSweep", "containerStaticScan",
            "playerTpGate", "inventorySpillGate", "bareSwordWard"));

    /** mod DefenseSeal 的非 final 静态字段名（SEALED_KEYS 由反射自动生成，含【修1021】bareSwordWard）。 */
    private static final Set<String> SEALED = new HashSet<String>(Arrays.asList(
            "lastRefreshMs",
            "defenseEnabled", "safeMode", "labMode", "damageMode",
            "wardDeathGuard", "holderWard", "holderWardRead", "holderWardNoRemove",
            "holderWardInvuln", "healthAlwaysFull", "safeSlay",
            "immuneDamage", "immuneDeath", "swordPact", "swordPactSticky", "swordPactSeconds",
            "swordGuard", "swordParry", "swordRefill", "invGuard",
            "dataWriteGuard", "eventUncancelGuard", "attrBaselineFix", "clientHooks",
            "fakeHolderInvulnerable", "attackFakePlayers", "attackRealPlayers", "attackOwnEntities",
            "mixinGateOff", "allyMods", "storePersist",
            "shieldPoints", "shieldBreakSeconds", "shieldRefillSeconds",
            "wardHoldGraceMs", "swordParryJustSeconds", "sovereigntySealEnabled",
            "bareSwordWard"));

    /** mod BaneBridgeCore.DEFENSE_LIKE 正则（未区分大小写）。 */
    private static final java.util.regex.Pattern DEFENSE_LIKE =
            java.util.regex.Pattern.compile(
                    "(?i).*(ward|guard|immune|invuln|shield|defen|protect|seal|ban|bare|gate|pin"
                            + "|anchor|erase|ghost|hunt|soul|pact|noremove|block).*");

    private GuardKeys() {
    }

    /** 这个键是否已被 mod 的 修952/修1021 写面拒绝（用于渲染只读/禁用）。 */
    public static boolean blocked(String key) {
        return reason(key) != null;
    }

    /** 返回被拒原因（"封条键" / "危险键" / "防御类键名"）；允许返回 null。 */
    public static String reason(String key) {
        if (key == null || key.length() == 0) {
            return "空键";
        }
        if (SEALED.contains(key)) {
            return "封条键（DefenseSeal，mod 修952）";
        }
        if (DANGEROUS.contains(key)) {
            return "危险键（DANGEROUS_KEYS，mod 修952）";
        }
        try {
            if (DEFENSE_LIKE.matcher(key).matches()) {
                return "防御类键名（mod 修1021 默认拒绝）";
            }
        } catch (Throwable t) {
            /* 允许：正则异常时按防御键处理（fail-closed，与 mod 同口径） */
            return "防御类键名（判定异常，按 fail-closed）";
        }
        return null;
    }

    /** 单元测试/状态页显示用：封条键数量。 */
    public static int sealedCount() {
        return SEALED.size();
    }
}
