package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;

/**
 * 【修1005】**组合规则**（借鉴通用做法 的 {@code DetectionRule + RuleType}）。
 *
 * <p>2.6 的规则表是"几种模式 + 命中几条算数 + 匹配语义"，我们原来只有单条
 * `owner|method|desc = 动作`。单条规则表达不了"反射取 Unsafe 要同时出现 forName + theUnsafe +
 * getDeclaredField"，于是这类行为以前只能靠人看日志。
 *
 * <p>语法（一行一条；写进 {@code comboRules} 键，默认见 {@link #DEFAULTS}）：
 * <pre>
 *   NAME|TYPE|REQ|p1;p2;p3
 *   TYPE := SEQUENTIAL（按字节码顺序出现）｜ANY_ORDER（都出现即可）｜CALL_CHAIN（连续出现）
 *   REQ  := 至少要命中几个（0 或省略 = 全部）
 *   模式 := M:owner|name|desc ｜ F:owner|name ｜ T:类型 ｜ L:字符串常量（都是子串匹配，* = 任意）
 * </pre>
 *
 * <p><b>本类只做判定，不做处决</b>：命中先留证（{@link ComboScan} 负责落盘/嫌疑板），
 * 处决（封印方法）等真机日志证明误杀率再说 —— 与 2.6 "命中就整类清空" 的差别就在这里。
 */
final class ComboRule {

    enum Kind { SEQUENTIAL, ANY_ORDER, CALL_CHAIN }

    /** 一条模式。kind：'M' 调用 / 'F' 字段 / 'T' 类型 / 'L' 常量。 */
    static final class Pat {
        final char kind;
        final String a;
        final String b;
        final String c;

        Pat(char kind, String a, String b, String c) {
            this.kind = kind;
            this.a = a;
            this.b = b;
            this.c = c;
        }

        /** 模式是否匹配一个 token（token 形如 "M|owner|name|desc"）。 */
        boolean hits(String token) {
            if (token == null || token.isEmpty() || token.charAt(0) != kind) {
                return false;
            }
            String[] parts = token.split("\\|", -1);
            if (kind == 'L') {
                return parts.length >= 2 && contains(parts[1], a);
            }
            if (kind == 'T') {
                return parts.length >= 2 && contains(parts[1], a);
            }
            String owner = parts.length >= 2 ? parts[1] : "";
            String name = parts.length >= 3 ? parts[2] : "";
            String desc = parts.length >= 4 ? parts[3] : "";
            return contains(owner, a) && contains(name, b) && (c == null || contains(desc, c));
        }

        private static boolean contains(String actual, String pat) {
            if (pat == null || "*".equals(pat) || pat.isEmpty()) {
                return true;
            }
            return actual != null && actual.contains(pat);
        }
    }

    final String name;
    final Kind kind;
    final int required;
    final List<Pat> pats = new ArrayList<Pat>();

    private ComboRule(String name, Kind kind, int required) {
        this.name = name;
        this.kind = kind;
        this.required = required;
    }

    static ComboRule parse(String spec) {
        try {
            if (spec == null) {
                return null;
            }
            String s = spec.trim();
            if (s.isEmpty()) {
                return null;
            }
            String[] head = s.split("\\|", 4);
            if (head.length < 4) {
                return null;
            }
            String name = head[0].trim();
            Kind kind = Kind.valueOf(head[1].trim().toUpperCase(java.util.Locale.ROOT));
            int req = 0;
            try {
                req = Integer.parseInt(head[2].trim());
            } catch (NumberFormatException ignored) {
                req = 0;
            }
            ComboRule r = new ComboRule(name, kind, req);
            for (String p : head[3].split(";")) {
                Pat pat = parsePat(p);
                if (pat != null) {
                    r.pats.add(pat);
                }
            }
            if (r.pats.isEmpty()) {
                return null;
            }
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Pat parsePat(String raw) {
        try {
            String p = raw == null ? "" : raw.trim();
            if (p.isEmpty()) {
                return null;
            }
            char kind = 'M';
            if (p.length() > 1 && p.charAt(1) == ':') {
                kind = Character.toUpperCase(p.charAt(0));
                p = p.substring(2);
            }
            String[] f = p.split("\\|", -1);
            if (kind == 'L' || kind == 'T') {
                return new Pat(kind, f.length > 0 ? f[0] : "*", null, null);
            }
            return new Pat(kind,
                    f.length > 0 ? f[0] : "*",
                    f.length > 1 ? f[1] : "*",
                    f.length > 2 ? f[2] : null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 这个方法里的 token 序列是否命中本规则；命中返回"命中模式数"，否则 -1。 */
    int match(List<String> tokens) {
        try {
            if (tokens == null || tokens.isEmpty()) {
                return -1;
            }
            int need = required > 0 ? Math.min(required, pats.size()) : pats.size();
            if (kind == Kind.ANY_ORDER) {
                boolean[] hit = new boolean[pats.size()];
                int n = 0;
                for (String t : tokens) {
                    for (int i = 0; i < pats.size(); i++) {
                        if (!hit[i] && pats.get(i).hits(t)) {
                            hit[i] = true;
                            n++;
                            break;
                        }
                    }
                }
                return n >= need ? n : -1;
            }
            if (kind == Kind.CALL_CHAIN) {
                for (int start = 0; start + pats.size() <= tokens.size(); start++) {
                    boolean ok = true;
                    for (int i = 0; i < pats.size(); i++) {
                        if (!pats.get(i).hits(tokens.get(start + i))) {
                            ok = false;
                            break;
                        }
                    }
                    if (ok) {
                        return pats.size();
                    }
                }
                return -1;
            }
            // SEQUENTIAL：子序列（顺序一致，可间隔）
            int idx = 0;
            for (String t : tokens) {
                if (idx < pats.size() && pats.get(idx).hits(t)) {
                    idx++;
                }
            }
            return idx >= need ? idx : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * 默认规则：**不点名任何 mod**，只写"行为形态"（与工程纪律一致）。
     * 这些是 2.6 的 {@code RuleLibrary} 同族，但我们只留证、不处决。
     */
    static final String[] DEFAULTS = {
            // 反射取 Unsafe：forName("sun.misc.Unsafe") → getDeclaredField("theUnsafe") → setAccessible → get
            "unsafe-acquire|SEQUENTIAL|4|L:sun.misc.Unsafe;M:java/lang/Class|forName;L:theUnsafe;M:*|getDeclaredField;M:*|setAccessible;M:*|get",
            // 退出链：Runtime.getRuntime() 之后紧跟 exit/halt
            "exit-chain|CALL_CHAIN|2|M:java/lang/Runtime|getRuntime;M:java/lang/Runtime|exit",
            // 类指针改写：objectFieldOffset + putIntVolatile/putInt（换 klass 的两块积木）
            "klass-ptr|ANY_ORDER|2|M:*|objectFieldOffset;M:*|putIntVolatile",
            // 静态字段快照回滚：getDeclaredFields + Field.get + Map.put
            "field-snapshot|ANY_ORDER|3|M:java/lang/Class|getDeclaredFields;M:java/lang/reflect/Field|get;M:java/util/*Map|put",
            // 隐藏类定义（defineHiddenClass 的产物类名带 /0x，正是洗栈要藏的那种）
            "hidden-class|ANY_ORDER|1|M:java/lang/invoke/MethodHandles$Lookup|defineHiddenClass"
    };
}
