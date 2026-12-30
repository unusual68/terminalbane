package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 【修418 · 取长补短】审计规则目录 + **风险分级**（吸收对手模组 1.1
 * {@code core/util/detector/RuleConfigManager}（{@code RuleConfiguration} / {@code ConfigMode} /
 * {@code ActionMode}）+ {@code gui/RuleConfigurationGUI}（含 {@code RiskLevelRenderer}）的思路）。
 *
 * <p><b>它怎么做的</b>：把 25 条检测规则做成"可配置对象"，每条带 <b>风险级</b>（RiskLevel，GUI 里按级别配色渲染）
 * 与**动作模式**（ActionMode：只报 / 清空方法体 / 丢弃类…），玩家能在游戏内逐条调。
 *
 * <p><b>我方吸收（补短）</b>：我方规则散在各页开关里，**没有风险级、没有动作口径、也没有总览**——
 * 出问题时说不清"哪条线最重要、被打了会怎样"。本类给每条规则补三件事：
 * <ol>
 *   <li><b>风险级 RISK</b>（该威胁一旦被对手利用，对本局的破坏力）：
 *       {@code CRIT} 夺舍/清空我方核心 ＞ {@code HIGH} 让一条防线哑火 ＞ {@code MED} 干扰/误报 ＞ {@code LOW} 情报级；</li>
 *   <li><b>动作口径 ACTION</b>：{@code 报}（只记账）/ {@code 还原}（把状态顶回去）/ {@code 封印}（让对手失效）/ {@code 拦}（阻断调用）；</li>
 *   <li><b>开关与命中</b>：可选的 getter/setter（直连 {@link BaneConfig}）与命中计数（能读到的就读，读不到写"见统计行"）。</li>
 * </ol>
 *
 * <p><b>为什么值得做</b>：给"该先保哪条线"提供客观排序；也是给下一轮红队的**靶子优先级表**。
 */
public final class RuleCatalog {

    /** 一条规则。 */
    public static final class Rule {
        /** 风险级：CRIT / HIGH / MED / LOW。 */
        public final String risk;
        /** 规则名（界面显示）。 */
        public final String name;
        /** 动作口径。 */
        public final String action;
        /** 开关（可为 null = 只读规则，没有开关）。 */
        public final Supplier<Boolean> get;
        public final Consumer<Boolean> set;
        /** 命中计数（可为 null = 见统计行）。 */
        public final Supplier<Long> hits;

        Rule(String risk, String name, String action,
             Supplier<Boolean> get, Consumer<Boolean> set, Supplier<Long> hits) {
            this.risk = risk;
            this.name = name;
            this.action = action;
            this.get = get;
            this.set = set;
            this.hits = hits;
        }

        public boolean switchable() {
            return get != null && set != null;
        }

        public String hitsText() {
            try {
                return hits == null ? "见统计行" : String.valueOf(hits.get().longValue());
            } catch (Throwable t) {
                return "?";
            }
        }
    }

    public static final String CRIT = "CRIT";
    public static final String HIGH = "HIGH";
    public static final String MED = "MED";
    public static final String LOW = "LOW";

    private RuleCatalog() {
    }

    /** 全部规则（按风险级从高到低排）。 */
    public static List<Rule> all() {
        List<Rule> l = new ArrayList<Rule>();
        // ---- CRIT：被打中就"夺舍/清空核心" ----
        l.add(new Rule(CRIT, "类指针还原", "还原",
                () -> BaneConfig.klassGuardRestore, v -> BaneConfig.klassGuardRestore = v, null));
        l.add(new Rule(CRIT, "类指针守护", "报",
                () -> BaneConfig.klassGuard, v -> BaneConfig.klassGuard = v, null));
        l.add(new Rule(CRIT, "字节码守护", "还原",
                () -> BaneConfig.bytecodeGuardEnabled, v -> BaneConfig.bytecodeGuardEnabled = v, null));
        l.add(new Rule(CRIT, "反注入（字节码还原）", "还原",
                () -> BaneConfig.restoreClasses, v -> BaneConfig.restoreClasses = v, null));
        l.add(new Rule(CRIT, "实体列表守护", "还原",
                () -> BaneConfig.entityListGuard, v -> BaneConfig.entityListGuard = v, null));
        // ---- HIGH：被打中则某条防线哑火 ----
        l.add(new Rule(HIGH, "字段回溯", "还原",
                () -> BaneConfig.fieldRollback, v -> BaneConfig.fieldRollback = v, null));
        l.add(new Rule(HIGH, "位置守护", "还原",
                () -> BaneConfig.positionGuard, v -> BaneConfig.positionGuard = v, null));
        l.add(new Rule(HIGH, "总线防换", "报",
                () -> BaneConfig.blockBusSwap, v -> BaneConfig.blockBusSwap = v, null));
        l.add(new Rule(HIGH, "全返回封印（我方）", "封印", null, null, () -> AllReturn.uses()));
        l.add(new Rule(HIGH, "死循环闭环封印", "封印", null, null, () -> LoopHotArbiter.SILENCED.get()));
        // ---- MED：干扰 / 误报 / 局部影响 ----
        l.add(new Rule(MED, "渲染回调审计", "报",
                () -> BaneConfig.renderAudit, v -> BaneConfig.renderAudit = v, null));
        l.add(new Rule(MED, "注入巡检（agent）", "报", null, null, null));
        l.add(new Rule(MED, "对手注入者指纹", "报", null, null, null));
        // ---- LOW：情报级 ----
        l.add(new Rule(LOW, "危险技术审计", "报",
                () -> BaneConfig.techScan, v -> BaneConfig.techScan = v, null));
        l.add(new Rule(LOW, "对方循环哨兵观察", "报", null, null, null));
        return l;
    }

    /** 分级总览：{@code "CRIT 5 · HIGH 6 · MED 3 · LOW 2"}。 */
    public static String riskSummary() {
        try {
            int crit = 0;
            int high = 0;
            int med = 0;
            int low = 0;
            List<Rule> rs = all();
            for (int i = 0; i < rs.size(); i++) {
                Rule r = rs.get(i);
                if (CRIT.equals(r.risk)) {
                    crit++;
                } else if (HIGH.equals(r.risk)) {
                    high++;
                } else if (MED.equals(r.risk)) {
                    med++;
                } else {
                    low++;
                }
            }
            return "CRIT " + crit + " · HIGH " + high + " · MED " + med + " · LOW " + low;
        } catch (Throwable t) {
            return "分级=?";
        }
    }

    /** 某一级别的规则名（逗号分隔，界面一行用）。 */
    public static String groupLine(String risk) {
        try {
            StringBuilder sb = new StringBuilder();
            List<Rule> rs = all();
            for (int i = 0; i < rs.size(); i++) {
                Rule r = rs.get(i);
                if (!risk.equals(r.risk)) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append('、');
                }
                sb.append(r.name);
            }
            return sb.length() == 0 ? "—" : sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }
}