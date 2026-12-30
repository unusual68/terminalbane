package com.terminalbane.agent;

import java.util.List;
import java.util.Locale;

/**
 * 【修987b】结构全返回（方法体压成固定返回）的**方向裁决**。
 *
 * <p>为什么单独成类：方向错一条就等于帮对手（{@code hurt()} 恒 false = 永久无敌；
 * {@code isDeadOrDying()} 恒 false = 永远不认死）。抽出来才能用
 * {@code tools/structural-direction-test.py} 做表驱动回归（agent 主流程不可单测）。
 *
 * <p>裁决顺序（先命中先赢）：
 * <ol>
 *   <li>显式覆盖 {@code structuralForceTrue}：名字含该串 ⇒ true；写 {@code !name} ⇒ false；</li>
 *   <li>防护词（invulnerable/immune/resist/block/protect/shield/cancel/deny/reflect）⇒ <b>false</b>；</li>
 *   <li>死亡/移除认领词（dead/dying/removed/killed/eliminated/despawn）⇒ <b>true</b>（压 false 就是帮它装活，修986 的口径）；</li>
 *   <li>伤害词（hurt/take/attack/damage/apply/pierce/break/penetrat/ignore）⇒ <b>true</b>；</li>
 *   <li>其它 ⇒ <b>false</b>。</li>
 * </ol>
 *
 * <p>防护词优先于死亡/伤害词：防 {@code isInvulnerableToDamage} 被「damage」误判成伤害类。
 */
public final class StructuralDirection {

    /** 防护类：压 false 才对我们有利。 */
    // 【修1292】词表改成**运行期拼接**（{@link AgentStrings#join}）：整词不再以 LDC 常量进 class 文件。
    //   为什么要：这几张表等于把"我们会把哪些方法压成 true"直接写给对手看（尤其 m_213877_/m_21224_
    //   这两条 SRG 映射）—— 反编译我们 jar 的人一眼就知道该躲哪些名字。拼接后 `strings` 扫不到整词。
    public static final String[] GUARD_WORDS = {
            AgentObf.str(new int[]{40574,59208,27651,62193,31423,64652,18260,52786,22526,56780,23441,41321}),
            AgentObf.str(new int[]{40574,59211,27672,62193,31421,64647}),
            AgentObf.str(new int[]{40549,59203,27654,62189,31392,64662}),
            AgentObf.str(new int[]{40565,59210,27674,62183,31416}),
            AgentObf.str(new int[]{40551,59220,27674,62192,31414,64641,18245}),
            AgentObf.str(new int[]{40548,59214,27676,62177,31423,64646}),
            AgentObf.str(new int[]{40564,59207,27675,62183,31414,64654}),
            AgentObf.str(new int[]{40563,59203,27675,62205}),
            AgentObf.str(new int[]{40549,59203,27667,62184,31414,64641,18245})};

    /** 死亡/移除认领类：压 true = 让它自己认死（修986 的 isDeadOrDying 属于这一类）。 */
    public static final String[] DEATH_WORDS = {
            AgentObf.str(new int[]{40563,59203,27668,62176}),
            AgentObf.str(new int[]{40563,59231,27676,62186,31412}),
            AgentObf.str(new int[]{40549,59203,27672,62187,31397,64647,18261}),
            AgentObf.str(new int[]{40572,59215,27673,62184,31414,64646}),
            AgentObf.str(new int[]{40562,59210,27676,62185,31418,64652,18256,52788,22522,56778}),
            AgentObf.str(new int[]{40563,59203,27654,62196,31410,64661,18271}),
            AgentObf.str(new int[]{40570,59257,27719,62133,31456,64730,18182,52855,22464}),
            AgentObf.str(new int[]{40570,59257,27719,62133,31457,64720,18181,52767})};

    /** 伤害类：压 true 才对我们有利（压 false = 帮对手免疫）。 */
    public static final String[] DAMAGE_WORDS = {
            AgentObf.str(new int[]{40575,59219,27655,62192}),
            AgentObf.str(new int[]{40547,59207,27678,62177}),
            AgentObf.str(new int[]{40566,59218,27649,62181,31408,64649}),
            AgentObf.str(new int[]{40563,59207,27672,62181,31412,64647}),
            AgentObf.str(new int[]{40566,59222,27653,62184,31402}),
            AgentObf.str(new int[]{40551,59215,27664,62198,31408,64647}),
            AgentObf.str(new int[]{40565,59220,27664,62181,31416}),
            AgentObf.str(new int[]{40551,59203,27675,62177,31399,64656,18256,52788}),
            AgentObf.str(new int[]{40574,59201,27675,62187,31393,64647})};

    private StructuralDirection() {
    }

    /** {@code true} ⇒ 这个 boolean 方法压成 true。 */
    public static boolean forceTrue(String name, List<String> overrides) {
        return decide(name, overrides);
    }

    /** 规则名（取证用）：覆盖:xxx / 防护词:xxx / 死亡词:xxx / 伤害词:xxx / 默认。 */
    public static String rule(String name, List<String> overrides) {
        String m = marker(name, overrides);
        return m == null ? "默认" : m;
    }

    /** 命中规则名；未命中返回 null。 */
    static String marker(String name, List<String> overrides) {
        if (name == null) {
            return null;
        }
        String ln = name.toLowerCase(Locale.ROOT);
        if (overrides != null) {
            for (String s : overrides) {
                if (s == null || s.isEmpty()) {
                    continue;
                }
                String one = s.toLowerCase(Locale.ROOT);
                if (one.startsWith("!")) {
                    if (ln.contains(one.substring(1))) {
                        return "覆盖:" + s;
                    }
                } else if (ln.contains(one)) {
                    return "覆盖:" + s;
                }
            }
        }
        for (String g : GUARD_WORDS) {
            if (ln.contains(g)) {
                return "防护词:" + g;
            }
        }
        for (String d : DEATH_WORDS) {
            if (ln.contains(d)) {
                return "死亡词:" + d;
            }
        }
        for (String d : DAMAGE_WORDS) {
            if (ln.contains(d)) {
                return "伤害词:" + d;
            }
        }
        return null;
    }

    /** 最终方向。 */
    static boolean decide(String name, List<String> overrides) {
        String m = marker(name, overrides);
        if (m == null) {
            return false;
        }
        if (m.startsWith("覆盖:")) {
            return !m.startsWith("覆盖:!");
        }
        if (m.startsWith("防护词:")) {
            return false;
        }
        return true;   // 死亡词 / 伤害词
    }
}
