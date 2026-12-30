package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 【tbred-20261123 · B1】**tag 证据判定**（纯逻辑，无 MC 依赖 ⇒ 可真值表测试）。
 *
 * <p>为什么要有它：旧 {@link DatapackTagSentinel} 的判据是「正文含 {@code bypasses_} 且正文命中
 * {@code "replace":true}」——红队 R1（{@code 20-attack/R1-tag-shadow}）实测 9 个样本里只有 1 个控制正例报警，
 * 遮蔽（同名无 replace）/ {@code remove} / {@code replace:true} + 空 values / 改名 / {@code "Replace" : true} 全漏。
 * 根因是**用正文不用路径**（{@code bypasses_} 这个词在文件名上，不在正文里），而且
 * {@code listResources} 只给"生效的那一份" ⇒ 我方原文件被遮蔽后不可见。
 *
 * <p>这里只做判定，不碰 MC：输入 = 「路径 + 生效正文 + 同一路径的每包正文 + 注册表查询结果」，
 * 输出 = 判定 + 原因码。真正的读资源/读注册表在 {@link DatapackTagSentinel}。
 *
 * <p><b>判据分层（顺序即优先级）</b>：
 * <ol>
 *   <li><b>注册表正向存在性（权威）</b>：{@code getTag(...)} 的成员里有 {@link #CARD} ⇒ {@link Level#OK}。
 *       拿到 FALSE ⇒ 继续按结构归因；拿不到（异常/注册表未就绪）⇒ {@code registryHasCard=null} ⇒
 *       <b>标“未核”且不当通过</b>。</li>
 *   <li><b>结构归因（按路径）</b>：任一包 {@code remove} 摘我方 ⇒ REMOVED；生效正文
 *       {@code replace:true}+空 values ⇒ EMPTY；{@code replace:true}+别的值 ⇒ REPLACED；
 *       正文还在但注册表说没有 ⇒ REG_MISMATCH；同名多包 ⇒ SHADOWED；其余 ⇒ MISSING。</li>
 *   <li><b>伤害类型面</b>：{@link #judgeDamageType}（缺失/遮蔽/内容与随包本体不一致）。</li>
 * </ol>
 *
 * <p>纪律：只判定、只记账；不下刀（不取消、不改数据包）。{@code "Replace"} 不算 {@code replace}
 * （JSON 键区分大小写）；非法 JSON 只记“未核”，不猜语义。
 */
public final class TagEvidence {

    /** 底牌伤害类型（{@code DeathCard.strike} 消费）。 */
    public static final String CARD = "terminalbane:tb_death_card";
    /** 4 个 bypass 标签（{@code data/minecraft/tags/damage_type/<name>.json}）。 */
    public static final String[] PROTECTED_TAGS = {
            "minecraft:bypasses_armor",
            "minecraft:bypasses_invulnerability",
            "minecraft:bypasses_resistance",
            "minecraft:bypasses_cooldown"};
    /** 伤害类型资源 id（{@code data/terminalbane/damage_type/tb_death_card.json}）。 */
    public static final String CARD_FILE = "terminalbane:damage_type/tb_death_card.json";

    /** 判定等级。除 {@link #OK} 外都可疑（{@link Verdict#suspicious()}）。 */
    public enum Level {
        /** 注册表正向命中：底牌 entry 真的在。 */
        OK,
        /** 生效正文里没有我方 entry，也没有更精确的原因。 */
        MISSING,
        /**
         * 同名路径多包（**对照项，不是攻击形态**）。
         *
         * <p>原版 {@code TagLoader} 对同名 tag 是**合并**：不带 {@code replace:true} 的同名文件只追加，
         * 我方 entry 仍然在。所以只有“注册表已经判缺、且没有 remove/replace 归因”时才把它当
         * “归因候选”记一条，别把它写成结论。
         */
        SHADOWED,
        /** 某包用 {@code remove} 摘了我方 entry。 */
        REMOVED,
        /** {@code replace:true} + 空 values。 */
        EMPTY,
        /** {@code replace:true} + 别的 values（整组替换）。 */
        REPLACED,
        /** 正文里还有我方 entry，但注册表说没有（矛盾 ⇒ 升级告警）。 */
        REG_MISMATCH,
        /** 正文不是合法 JSON ⇒ 无法结构归因（未核）。 */
        UNPARSED
    }

    /** 一个 tag/资源的观测输入。 */
    public static final class Obs {
        public final String id;
        /** TRUE=注册表里有; FALSE=注册表里没有; null=拿不到（未核）。 */
        public final Boolean registryHasCard;
        /** 生效正文（{@code getResource} 那一份；可为 null）。 */
        public final String effectiveText;
        /** 同一路径的每包正文（低→高优先级；最后一份通常=生效那份；可为 null）。 */
        public final List<String> stackTexts;

        public Obs(String id, Boolean registryHasCard, String effectiveText, List<String> stackTexts) {
            this.id = id;
            this.registryHasCard = registryHasCard;
            this.effectiveText = effectiveText;
            this.stackTexts = stackTexts == null ? new ArrayList<String>() : stackTexts;
        }
    }

    /** 判定结果。 */
    public static final class Verdict {
        public final String id;
        public final Level level;
        /** 原因码（稳定字符串，便于测试与日志对账）。 */
        public final String reason;
        /** true = 只看得到结构、没拿到注册表（**不许当通过**）。 */
        public final boolean unverified;
        /** 同名路径的包数。 */
        public final int copies;

        Verdict(String id, Level level, String reason, boolean unverified, int copies) {
            this.id = id;
            this.level = level;
            this.reason = reason;
            this.unverified = unverified;
            this.copies = copies;
        }

        public boolean suspicious() {
            return level != Level.OK;
        }

        public String text() {
            return id + "=" + level + "(" + reason + ")" + (unverified ? "〔未核〕" : "")
                    + (copies > 1 ? "〔同名" + copies + "份〕" : "");
        }
    }

    private TagEvidence() {
    }

    /** tag id ⇒ 资源文件名（{@code minecraft:bypasses_armor} ⇒ {@code minecraft:tags/damage_type/bypasses_armor.json}）。 */
    public static String tagFile(String tagId) {
        String id = tagId == null ? "" : tagId.trim();
        int c = id.indexOf(':');
        String ns = c < 0 ? "minecraft" : id.substring(0, c);
        String name = c < 0 ? id : id.substring(c + 1);
        return ns + ":tags/damage_type/" + name + ".json";
    }

    /** 逐个判定（跳过 null）。 */
    public static List<Verdict> judgeAll(List<Obs> list) {
        List<Verdict> out = new ArrayList<Verdict>();
        if (list == null) {
            return out;
        }
        for (Obs o : list) {
            Verdict v = judge(o);
            if (v != null) {
                out.add(v);
            }
        }
        return out;
    }

    /** 单条判定：注册表优先，其次结构归因。 */
    public static Verdict judge(Obs obs) {
        if (obs == null) {
            return null;
        }
        int copies = obs.stackTexts.size();
        if (Boolean.TRUE.equals(obs.registryHasCard)) {
            return new Verdict(obs.id, Level.OK, "registry-positive", false, copies);
        }
        boolean unverified = obs.registryHasCard == null;
        // ① 任一包正文非法 ⇒ 不猜语义（未核）
        for (String t : obs.stackTexts) {
            if (!parse(t).ok) {
                return new Verdict(obs.id, Level.UNPARSED, "json-broken", true, copies);
            }
        }
        if (obs.effectiveText != null && !parse(obs.effectiveText).ok) {
            return new Verdict(obs.id, Level.UNPARSED, "json-broken", true, copies);
        }
        // ② remove 摘我方（可能在别人的包体里 ⇒ 扫全部正文）
        for (String t : obs.stackTexts) {
            if (parse(t).removes.contains(CARD)) {
                return new Verdict(obs.id, Level.REMOVED, "remove-entry", unverified, copies);
            }
        }
        Shape eff = parse(obs.effectiveText);
        if (eff.values.contains(CARD)) {
            // 正文还在 ⇒ 与注册表口径矛盾就升级（FALSE），拿不到注册表只记“未核”
            return unverified
                    ? new Verdict(obs.id, Level.OK, "struct-present", true, copies)
                    : new Verdict(obs.id, Level.REG_MISMATCH, "struct-vs-registry", false, copies);
        }
        if (eff.replaceTrue && eff.values.isEmpty()) {
            return new Verdict(obs.id, Level.EMPTY, "replace-empty", unverified, copies);
        }
        if (eff.replaceTrue) {
            return new Verdict(obs.id, Level.REPLACED, "replace-other", unverified, copies);
        }
        if (copies > 1) {
            return new Verdict(obs.id, Level.SHADOWED, "same-name-multi-pack", unverified, copies);
        }
        return new Verdict(obs.id, Level.MISSING, "no-entry", unverified, copies);
    }

    /**
     * 伤害类型面：{@code terminalbane:damage_type/tb_death_card.json} 是否还在、是否被遮蔽、
     * 内容是否仍是随包本体（去空白后逐字比）。
     */
    public static Verdict judgeDamageType(String id, List<String> stackTexts, String selfText) {
        int copies = stackTexts == null ? 0 : stackTexts.size();
        String self = normalize(selfText);
        if (copies == 0) {
            return new Verdict(id, Level.MISSING, "damage-type-absent", self == null, 0);
        }
        if (self == null) {
            return new Verdict(id, Level.UNPARSED, "self-copy-unreadable", true, copies);
        }
        String eff = normalize(stackTexts.get(copies - 1));
        if (eff == null) {
            return new Verdict(id, Level.UNPARSED, "json-broken", true, copies);
        }
        if (!eff.equals(self)) {
            return new Verdict(id, Level.REPLACED, "content-differs", false, copies);
        }
        if (copies > 1) {
            return new Verdict(id, Level.SHADOWED, "same-name-multi-pack", false, copies);
        }
        return new Verdict(id, Level.OK, "self-equal", false, copies);
    }

    // ------------------------------------------------------------------ 记账通路（可测的端到端接缝）

    /**
     * 记账落点。真实实现由 {@link DatapackTagSentinel} 注入（台账 / 嫌疑板 / 事件环 / 聊天）；
     * 测试实现收集到内存里断言“喂一个构造输入 ⇒ 四件套真的出现”。
     */
    public interface Sink {
        /** 动作台账（{@code ActionLedger.record}）。 */
        void ledger(String tag, String detail);

        /** 嫌疑板（{@code SuspectsFile.note}）。 */
        void suspect(String source, String detail, String root);

        /** 事件环 / 日志（{@code GuardEvents.reportThrottled}）。 */
        void event(String key, String msg);

        /** 聊天栏（只提示）。 */
        void chat(String msg);
    }

    /** 一轮记账的结果（计数 → 自证行）。 */
    public static final class Report {
        public int missing;
        public int unverified;
        public int ledgers;
        public int suspects;
        public int events;
        public int chats;
        public String summary = "-";
    }

    /**
     * 把判定结果落到四个面（台账/嫌疑板/事件环/聊天），返回计数。
     *
     * <p>纪律：只写“只读面”，不下刀；一句消息同时进台账与嫌疑板，便于事后按 pack 归因。
     * {@code packs} 与 {@code verdicts} 一一对应（越界/空 ⇒ {@code pack/?}）。
     */
    public static Report report(List<Verdict> verdicts, List<String> packs, Sink sink) {
        Report r = new Report();
        if (verdicts == null || sink == null) {
            return r;
        }
        for (int i = 0; i < verdicts.size(); i++) {
            Verdict v = verdicts.get(i);
            if (v == null) {
                continue;
            }
            if (v.suspicious()) {
                r.missing++;
            }
            if (v.unverified) {
                r.unverified++;
            }
            if (!v.suspicious()) {
                continue;
            }
            String pack = packs != null && i < packs.size() && packs.get(i) != null ? packs.get(i) : "?";
            String msg;
            if (CARD_FILE.equals(v.id)) {
                msg = "[数据面] 伤害类型缺失/异常：" + v.text()
                        + "｜判据=TagEvidence#judgeDamageType｜影响=DeathCard.strike 找不到 tb_death_card 时"
                        + "会静默 return false（只提示，未下刀）";
            } else {
                msg = "[数据面] 底牌 bypass 面异常：" + v.text()
                        + "｜判据=TagEvidence#judge｜影响=DeathCard.strike 的破甲/无敌/抗性/冷却 bypass（只提示，未下刀）";
            }
            sink.ledger("数据面", msg + "｜pack=" + pack);
            sink.suspect("数据面", msg, "pack/" + pack);
            sink.event("surface:" + v.id, msg);
            r.ledgers++;
            r.suspects++;
            r.events++;
        }
        r.summary = r.missing == 0
                ? (r.unverified > 0 ? "只读面未核" + r.unverified + "项" : "正常")
                : brief(verdicts, 3);
        if (r.missing > 0) {
            sink.chat("底牌标签缺失 " + r.missing + " 项：" + brief(verdicts, 2)
                    + "（已记账到台账/嫌疑板；只提示，未下刀；/reload 后会重扫）");
            r.chats++;
        } else if (r.unverified > 0) {
            sink.event("surfaceUnverified", "[数据面] 本轮 " + r.unverified + " 项拿不到注册表 ⇒ 未核（不算通过）");
            r.events++;
        }
        return r;
    }

    /** 自证行片段：{@code 缺K/未核J}（可疑条数 / 未核条数）。 */
    public static String counts(List<Verdict> list) {
        int miss = 0;
        int unv = 0;
        if (list != null) {
            for (Verdict v : list) {
                if (v == null) {
                    continue;
                }
                if (v.suspicious()) {
                    miss++;
                }
                if (v.unverified) {
                    unv++;
                }
            }
        }
        return "缺" + miss + "/未核" + unv;
    }

    /** 可疑条目摘要（日志/聊天用；最多 n 条）。 */
    public static String brief(List<Verdict> list, int n) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        if (list != null) {
            for (Verdict v : list) {
                if (v == null || !v.suspicious() || i++ >= n) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append('；');
                }
                sb.append(v.text());
            }
        }
        return sb.length() == 0 ? "无" : sb.toString();
    }

    /** 去空白 + 去 BOM（内容比对口径）；非法/空 ⇒ null。 */
    public static String normalize(String text) {
        if (text == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\uFEFF' || c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                continue;
            }
            sb.append(c);
        }
        String s = sb.toString();
        if (s.length() < 2 || s.charAt(0) != '{' || s.charAt(s.length() - 1) != '}') {
            return null;
        }
        return s;
    }

    // ------------------------------------------------------------------ 迷你 JSON 扫描（只认三个键）

    /** 解析结果：只关心 replace/values/remove。 */
    static final class Shape {
        boolean ok;
        boolean replaceTrue;
        final List<String> values = new ArrayList<String>();
        final List<String> removes = new ArrayList<String>();
    }

    static Shape parse(String text) {
        Shape s = new Shape();
        if (text == null) {
            return s;
        }
        int i = skipWs(text, 0);
        if (i >= text.length() || text.charAt(i) != '{') {
            return s; // 非对象/顶层反斜杠 ⇒ 非法（R1 S8）
        }
        i++;
        while (true) {
            i = skipWs(text, i);
            if (i >= text.length()) {
                return s;
            }
            char c = text.charAt(i);
            if (c == '}') {
                s.ok = true;
                return s;
            }
            if (c == ',') {
                i++;
                continue;
            }
            if (c != '"') {
                return s; // 顶层裸字符（含 '\\'）⇒ 非法
            }
            int[] end = new int[1];
            String key = readString(text, i, end);
            if (key == null) {
                return s;
            }
            i = skipWs(text, end[0]);
            if (i >= text.length() || text.charAt(i) != ':') {
                return s;
            }
            i = skipWs(text, i + 1);
            if (i >= text.length()) {
                return s;
            }
            char v = text.charAt(i);
            if (v == '[') {
                List<String> arr = new ArrayList<String>();
                i = readArray(text, i, arr);
                if (i < 0) {
                    return s;
                }
                if ("values".equals(key)) {
                    s.values.addAll(arr);
                } else if ("remove".equals(key)) {
                    s.removes.addAll(arr);
                }
            } else if (v == '{') {
                i = skipObject(text, i);
                if (i < 0) {
                    return s;
                }
            } else if (v == '"') {
                // 字符串值：replace 必须是布尔字面量，字符串不算
                i = readString(text, i, end) == null ? -1 : end[0];
                if (i < 0) {
                    return s;
                }
            } else {
                int j = i;
                while (j < text.length() && ",}]".indexOf(text.charAt(j)) < 0) {
                    j++;
                }
                String lit = text.substring(i, j).trim();
                if ("replace".equals(key)) {
                    s.replaceTrue = "true".equalsIgnoreCase(lit);
                }
                i = j;
            }
        }
    }

    private static int skipWs(String t, int i) {
        while (i < t.length()) {
            char c = t.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\uFEFF') {
                i++;
            } else {
                break;
            }
        }
        return i;
    }

    /** 读一个 JSON 字符串（i 指向 '"'）；成功时 end[0]=闭引号后一位，返回内容；失败返回 null。 */
    private static String readString(String t, int i, int[] end) {
        if (i >= t.length() || t.charAt(i) != '"') {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        int j = i + 1;
        while (j < t.length()) {
            char c = t.charAt(j);
            if (c == '\\') {
                if (j + 1 >= t.length()) {
                    return null;
                }
                sb.append(t.charAt(j + 1)); // 简化：转义后一位原样收下
                j += 2;
                continue;
            }
            if (c == '"') {
                end[0] = j + 1;
                return sb.toString();
            }
            sb.append(c);
            j++;
        }
        return null;
    }

    /** 读字符串数组（i 指向 '['）；返回闭括号后一位，失败 -1。嵌套结构跳过。 */
    private static int readArray(String t, int i, List<String> out) {
        int j = i + 1;
        while (j < t.length()) {
            j = skipWs(t, j);
            if (j >= t.length()) {
                return -1;
            }
            char c = t.charAt(j);
            if (c == ']') {
                return j + 1;
            }
            if (c == ',') {
                j++;
                continue;
            }
            if (c == '"') {
                int[] end = new int[1];
                String sv = readString(t, j, end);
                if (sv == null) {
                    return -1;
                }
                out.add(sv);
                j = end[0];
                continue;
            }
            if (c == '{') {
                j = skipObject(t, j);
                if (j < 0) {
                    return -1;
                }
                continue;
            }
            int k = j;
            while (k < t.length() && ",]}".indexOf(t.charAt(k)) < 0) {
                k++;
            }
            j = k; // 数字/布尔/null：不收
        }
        return -1;
    }

    /** 跳过一个对象（i 指向 '{'）；返回闭括号后一位，失败 -1。 */
    private static int skipObject(String t, int i) {
        int depth = 0;
        int j = i;
        while (j < t.length()) {
            char c = t.charAt(j);
            if (c == '"') {
                int[] end = new int[1];
                if (readString(t, j, end) == null) {
                    return -1;
                }
                j = end[0];
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return j + 1;
                }
            }
            j++;
        }
        return -1;
    }
}
