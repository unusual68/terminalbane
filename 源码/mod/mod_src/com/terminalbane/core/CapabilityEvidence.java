package com.terminalbane.core;

/**
 * 【tbred-20261123 · B2】**Capability 扩展面判定**（纯逻辑，无 MC 依赖 ⇒ 可真值表/端到端测试）。
 *
 * <p>为什么要有它：旧 {@link CapabilityAudit} 只记账（`[CR88d Capability] 类 挂载 名（provider=…）`），
 * 红队 R2（`20-attack/R2-capability/result.txt`）实测 OPEN：往我方保护对象
 * （`com.terminalbane.entity.AnnihilationBeast`）挂 `terminalbane:bypass_ward` 与往 `Zombie` 挂
 * `evil:no_death` **待遇完全一样**，`SuspectsFile/建议/处置` 引用数全 0；且同 key 30 秒节流会把
 * 重复挂载吞掉 ⇒ 反复挂同一 capability 在日志上只出现一次。
 *
 * <p>这里补两件事（都只是**判定 + 记账**，不取消、不解挂）：
 * <ol>
 *   <li><b>目标是否我方保护对象</b> × <b>provider 是否属于可影响血量/伤害/移除的形态</b> ⇒ 三级
 *       {@link Grade#OBSERVE}（只台账）/ {@link Grade#SUSPECT}（嫌疑板）/ {@link Grade#ADVISE}（建议点名）；</li>
 *   <li>判定文案与落点分离：文案在这里生成（可测），落点在 {@link Sink}（真实实现由
 *       {@link CapabilityAudit} 注入台账/嫌疑板/事件环/聊天）。</li>
 * </ol>
 *
 * <p>纪律：只建议不拒；我方自己的 provider 一律 {@link Grade#OUR_OWN} 不报；
 * 判定与计数**不受 30 秒节流影响**（节流只管聊天/事件环/台账的重复输出）。
 */
public final class CapabilityEvidence {

    /** provider 等级。 */
    public enum Grade {
        /** 我方自己的 provider：不报。 */
        OUR_OWN,
        /** 只记账。 */
        OBSERVE,
        /** 进嫌疑板（目标是我方保护对象，或 provider 属于可影响血量/免伤/移除的形态）。 */
        SUSPECT,
        /** 进嫌疑板 + 写「建议点名」（最高档，仍然只建议）。 */
        ADVISE
    }

    /** 血量/生命类类名 token（小写比对，只看简单类名）。 */
    public static final String[] HEALTH_TOKENS = {
            "health", "maxhealth", "hp", "heal", "vital", "life"};
    /** 伤害/免伤类 token。 */
    public static final String[] DAMAGE_TOKENS = {
            "damage", "hurt", "immun", "invuln", "invulnerab", "protect", "ward", "armor", "resist", "shield"};
    /** 移除/死亡类 token。 */
    public static final String[] REMOVAL_TOKENS = {
            "remove", "remov", "kill", "erase", "purge", "destroy"};

    /** 记账落点（真实实现：台账/嫌疑板/事件环/聊天；测试实现：收集到内存断言）。 */
    public interface Sink {
        void ledger(String tag, String detail);

        void suspect(String source, String detail, String root);

        void event(String key, String msg);

        void chat(String msg);
    }

    /** 一次判定的结果（文案在纯逻辑侧生成，落点由 Sink 决定）。 */
    public static final class Decision {
        public final Grade grade;
        /** 形态描述（血量类/免伤类/移除类/我方接口/外来）。 */
        public final String shape;
        /** 台账/事件环/嫌疑板共用的详细文案。 */
        public final String detail;
        /** 「建议点名」文案（只对 {@link Grade#ADVISE} 非空）。 */
        public final String advice;

        Decision(Grade grade, String shape, String detail, String advice) {
            this.grade = grade;
            this.shape = shape;
            this.detail = detail;
            this.advice = advice;
        }

        public boolean suspicious() {
            return grade == Grade.SUSPECT || grade == Grade.ADVISE;
        }
    }

    private CapabilityEvidence() {
    }

    /** 简单类名（去掉包名前缀）。 */
    public static String simpleName(String cls) {
        if (cls == null) {
            return "";
        }
        int i = cls.lastIndexOf('.');
        return i < 0 ? cls : cls.substring(i + 1);
    }

    /** 类名是否命中某一族 token（只看简单类名，小写）。 */
    public static boolean hit(String providerClass, String[] tokens) {
        String s = simpleName(providerClass).toLowerCase(java.util.Locale.ROOT);
        if (s.isEmpty() || tokens == null) {
            return false;
        }
        for (String t : tokens) {
            if (t != null && !t.isEmpty() && s.indexOf(t) >= 0) {
                return true;
            }
        }
        return false;
    }

    public static boolean healthLike(String providerClass) {
        return hit(providerClass, HEALTH_TOKENS);
    }

    public static boolean damageLike(String providerClass) {
        return hit(providerClass, DAMAGE_TOKENS);
    }

    public static boolean removalLike(String providerClass) {
        return hit(providerClass, REMOVAL_TOKENS);
    }

    /** 形态描述（日志用；顺序固定 ⇒ 可断言）。 */
    public static String shapeOf(String providerClass) {
        StringBuilder sb = new StringBuilder();
        if (healthLike(providerClass)) {
            sb.append("血量类");
        }
        if (damageLike(providerClass)) {
            sb.append(sb.length() > 0 ? "+免伤类" : "免伤类");
        }
        if (removalLike(providerClass)) {
            sb.append(sb.length() > 0 ? "+移除类" : "移除类");
        }
        return sb.length() == 0 ? "外来" : sb.toString();
    }

    /**
     * 分级判据（真值表口径，顺序即优先级）：
     * <pre>
     * 我方 provider                     ⇒ OUR_OWN（不报）
     * 保护对象 + (我方接口|血量|免伤|移除) ⇒ ADVISE（建议点名）
     * 保护对象                          ⇒ SUSPECT
     * 非保护对象 + (我方接口|血量|免伤|移除) ⇒ SUSPECT
     * 其余                              ⇒ OBSERVE
     * </pre>
     */
    public static Grade grade(boolean providerIsOurs, boolean protectedTarget, boolean implementsOurs,
                              boolean healthLike, boolean damageLike, boolean removalLike) {
        if (providerIsOurs) {
            return Grade.OUR_OWN;
        }
        boolean capable = implementsOurs || healthLike || damageLike || removalLike;
        if (protectedTarget) {
            return capable ? Grade.ADVISE : Grade.SUSPECT;
        }
        return capable ? Grade.SUSPECT : Grade.OBSERVE;
    }

    /** 组一条判定（文案一次性生成，避免落点各自拼措辞）。 */
    public static Decision decide(String owner, Object capName, String provider,
                                  boolean providerIsOurs, boolean protectedTarget, boolean implementsOurs) {
        String p = provider == null ? "null" : provider;
        boolean health = healthLike(p);
        boolean damage = damageLike(p);
        boolean removal = removalLike(p);
        Grade g = grade(providerIsOurs, protectedTarget, implementsOurs, health, damage, removal);
        String shape = shapeOf(p);
        if (implementsOurs) {
            shape = shape + "+我方接口";
        }
        String who = String.valueOf(owner);
        String cap = String.valueOf(capName);
        String detail = "[扩展面] " + who + " 挂载 " + cap + "（provider=" + p + "）"
                + "｜判据=CapabilityEvidence#decide｜等级=" + g + "｜形态=" + shape
                + (protectedTarget ? "｜目标=我方保护对象" : "｜目标=非我方")
                + (g == Grade.ADVISE ? "（建议点名，只建议不拒）" : "（只记账，不拒）");
        String advice = g == Grade.ADVISE
                ? "扩展面·建议点名：" + who + " 被挂 " + cap + "（provider=" + p + "，形态=" + shape
                + "）——挂在我方保护对象上且能影响血量/伤害/移除；只建议，人点头才点名"
                : "";
        return new Decision(g, shape, detail, advice);
    }

    /**
     * 落四个面（只对 SUSPECT/ADVISE 写；OBSERVE/OUR_OWN 不写）。
     *
     * <p>ADVISE 额外写一条「建议点名」到嫌疑板（K 菜单「一键采纳」的来源之一）。
     *
     * @return 写入条数（台账/事件环各 +1；嫌疑板 +1；ADVISE 再 +1 建议点名）
     */
    public static int report(Decision d, String root, Sink sink) {
        if (d == null || sink == null || !d.suspicious()) {
            return 0;
        }
        String rt = root == null || root.isEmpty() ? "cap/?" : root;
        int n = 0;
        try {
            sink.ledger("扩展面", d.detail);
            sink.event("capability:" + rt, d.detail);
            sink.suspect("扩展面", d.detail, rt);
            n += 3;
            if (d.grade == Grade.ADVISE && d.advice != null && !d.advice.isEmpty()) {
                sink.suspect("建议点名", d.advice, rt);
                sink.chat(d.advice);
                n += 2;
            }
        } catch (Throwable ignored) {
            /* 允许：落点失败不改变判定（调用方各自兜底，见 CapabilityAudit 的 Sink 实现） */
        }
        return n;
    }
}
