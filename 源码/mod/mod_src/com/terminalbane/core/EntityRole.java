package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修899 · 车A/B1】**实体语义单一真源**。
 *
 * <p>为什么要有这个类：修844→修898 一共十几轮，"这个实体到底是谁"的语义散落在
 * 20+ 处判据里（{@code isOurs} / {@code isBare} / {@code isRealPlayer} / {@code isSelfClass}），
 * 于是反复出现同一类事故：
 * <ul>
 *   <li>名字前缀被当豁免 ⇒ 真人改名 {@code 裸靶子-*} 就能白嫖（修893 才补上）；</li>
 *   <li>自家裸靶被"真人护体"接管，类被换回原版 ⇒ 空手打不动、尸体回填（修894/897 才补上）。</li>
 * </ul>
 *
 * <p>本类**不新造判据**，只把既有实现收敛到一个入口；所有安全相关的闸门（放宽攻击 / 关掉护体）
 * 必须读这里，不许各写一份。新增判据时只改这一处，从而保证"同一语义只有一种答案"。
 */
public final class EntityRole {

    /** 语义分类（互斥，按优先级从高到低判定）。 */
    public enum Role {
        /** 非实体。 */
        NONE,
        /** 我方裸靶子（可打的测试靶；可能是 OwnedFakePlayer 或登记的 UUID）。 */
        OURS_BARE,
        /** 我方其它假人/诱饵（永不自动命中、永不处决）。 */
        OURS_FAKE,
        /** 真人玩家（受护体保护；带连接）。 */
        REAL_PLAYER,
        /** 第三方实体（对手 mod 的生物/物品等）。 */
        THIRD_PARTY,
        /** 原版实体（动物/怪/掉落物）。 */
        VANILLA
    }

    private EntityRole() {
    }

    /** 唯一入口：给一个实体定性。 */
    public static Role of(Entity e) {
        try {
            if (e == null) {
                return Role.NONE;
            }
            // 【修1016】① 先问**登记表**（id/UUID 双源），再看类：对手换 klass 后 `instanceof` 会失真，
            //   但登记表认得它（11-29 10:55 假人被打死就是被换类后落到 REAL_PLAYER 分支）。
            int kind = FakeHolderSpawner.registeredKind(e);
            if (kind == 1) {
                return Role.OURS_BARE;
            }
            if (kind == 2) {
                return Role.OURS_FAKE;
            }
            // ①b 裸靶子优先：它是"可打"的那一类，任何护体/豁免都以它为准
            if (FakeHolderSpawner.isBareStrict(e)) {
                return Role.OURS_BARE;
            }
            // ② 我方其它假人（诱饵/活靶）
            if (FakeHolderSpawner.isOurs(e)) {
                return Role.OURS_FAKE;
            }
            // ③ 真人玩家（【2026-12-16】结构性真人也算：配置/类名伪装不能把真人降成第三方）
            if (e instanceof Player) {
                return (BaneCore.isRealPlayer(e) || BaneCore.isStructuralRealPlayer(e))
                        ? Role.REAL_PLAYER : Role.THIRD_PARTY;
            }
            // ④ 第三方 / 原版
            if (ClassOrigin.isSelfClass(e.getClass()) || ClassOrigin.fromMods(e.getClass())) {
                return Role.THIRD_PARTY;
            }
            return Role.VANILLA;
        } catch (Throwable t) {
            SilentWatch.note("EntityRole.of", t);
            return Role.NONE;
        }
    }

    // ── 语义查询（安全闸门只许用这四个） ────────────────────────────────

    /** 自家裸靶子：可以被打、被处决、被范围斩。 */
    public static boolean isBare(Entity e) {
        return of(e) == Role.OURS_BARE;
    }

    /** 我方假人（含裸靶）：用于"别误伤自己人"的场合。 */
    public static boolean isOurs(Entity e) {
        Role r = of(e);
        return r == Role.OURS_FAKE || r == Role.OURS_BARE;
    }

    /** 真人：任何"放宽攻击 / 关掉护体"的分支都必须先问它。 */
    public static boolean isRealPlayer(Entity e) {
        return of(e) == Role.REAL_PLAYER;
    }

    /** 第三方（对手 mod 的实体）：范围斩/清场的优先候选。 */
    public static boolean isThirdParty(Entity e) {
        return of(e) == Role.THIRD_PARTY;
    }

    /** 自证行片段（进自检行/页面，证明本类真的被接线了）。 */
    public static String line() {
        return "语义源=EntityRole";
    }
}
