package com.terminalbane.agent;

/**
 * 【修634 · 2026-10-28】禁封名单回归：治「铁律常量写错 ⇒ 静默失效」。
 *
 * <p>背景（真实事故）：`SealShield.FORBIDDEN` 里 5 个 SRG 名有 4 个写错，
 * 其中 `m_8099_`（= registerGoals）被当成 defineSynchedData，
 * 真正的 `m_8097_` 从没进过名单 ⇒ 10-28 10:46 局 StarlightDeathEntity 的
 * defineSynchedData 被整类封印 ⇒ 构造器 setHealth 读不到 dataitem ⇒ NPE ⇒ 服务端 tick 崩。
 *
 * <p>本测试锁三件事：
 * <ol>
 *   <li>正确的 SRG 名必须被挡（m_8097_ / m_135353_）；</li>
 *   <li>**结构判据**必须挡 createAttributes 的任意 SRG 变体（62 个，名字无关）；</li>
 *   <li>行为方法不能被误挡（否则"封印"这个功能本身就没用了）。</li>
 * </ol>
 */
public final class TestSealShieldSrg {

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

    public static void main(String[] args) {
        // ── ① 同步数据注册面：名字判据 ──────────────────────────────
        check("defineSynchedData 的 mojmap 名被挡", SealShield.forbidden("defineSynchedData"));
        check("defineSynchedData 的真 SRG(m_8097_) 被挡", SealShield.forbidden("m_8097_"));
        check("defineId 的真 SRG(m_135353_) 被挡", SealShield.forbidden("m_135353_"));
        check("setHealth 的真 SRG(m_21153_) 被挡", SealShield.forbidden("m_21153_"));
        check("getHealth 的真 SRG(m_21223_) 被挡", SealShield.forbidden("m_21223_"));

        // ── ② 属性注册面：结构判据（名字无关）──────────────────────
        // createAttributes 在 1.20.1 有 62 个 SRG 名，逐个列举必然漏 ⇒ 按返回类型挡
        String[] attrDescs = {
                "()Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier$Builder;",
                "()Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier;",
        };
        for (String d : attrDescs) {
            check("属性注册面按返回类型被挡：" + d, SealShield.forbiddenByShape(d));
        }
        // 任意假名 + 属性返回类型 ⇒ 照样挡（证明判据不依赖方法名）
        check("名字无关性：随便叫 m_99999_ 但返回 Builder 也要挡",
                SealShield.forbiddenByShape("()Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier$Builder;"));
        check("同步槽句柄按返回类型被挡",
                SealShield.forbiddenByShape("(Ljava/lang/Class;)Lnet/minecraft/network/syncher/EntityDataAccessor;"));

        // ── ③ 不能误挡：行为方法必须仍可封印 ───────────────────────
        check("行为方法 m_6074_（die）不被挡", !SealShield.forbidden("m_6074_"));
        check("行为方法 m_6469_（hurt）不被挡", !SealShield.forbidden("m_6469_"));
        check("行为方法 m_142687_（remove）不被挡", !SealShield.forbidden("m_142687_"));
        check("void 返回不被结构判据误挡", !SealShield.forbiddenByShape("()V"));
        check("boolean 返回不被结构判据误挡", !SealShield.forbiddenByShape("()Z"));
        check("float 返回不被结构判据误挡", !SealShield.forbiddenByShape("()F"));
        check("null 描述符不炸", !SealShield.forbiddenByShape(null));

        // ── ④ 回归护栏：历史上写错的那几个必须**不再**冒充正确名字 ──
        // m_8099_ 是 registerGoals，不是 defineSynchedData；它仍在名单里是**故意的**
        // （registerGoals 也该挡：封了它生物没 AI）。这里只断言"真名确实也挡"。
        check("m_8099_(registerGoals) 仍被挡（生物 AI 注册面）", SealShield.forbidden("m_8099_"));

        System.out.println("== 禁封名单 SRG 回归：" + (fail == 0 ? "通过" : "失败") + " "
                + pass + " / 失败 " + fail + " ==");
        if (fail != 0) {
            System.exit(1);
        }
    }
}
