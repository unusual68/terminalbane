package com.terminalbane.agent;

import java.io.File;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修436 · 现场定因】<b>对练靶豁免</b>：把"我们拿来对练的测试靶"从<b>封印/还原</b>里放出来（只审计、不干预）。
 *
 * <p><b>为什么要它</b>（02:44 那局判读）：那一局 agent 侧 `[修311 即时封印]` 把外部模组靶的补丁链掐了
 * （`com.example.othermod.core.transformer.MixinClassTransformer$MixinAnnotationFilterMethodVisitor ← ASM 补丁器形状`，
 * 另有 `ASMHelper$ReplaceMethodVisitor` / `MixinClassTransformer$MixinFilterClassVisitor` 被反复还原），
 * 而靶自己的渲染/物品链就挂在这条补丁链上 ⇒ 用户看到「**外部模组物品看不见**」。
 * 靶是我们**故意装上的对手件**：对它的正确策略是"**看着它干活**"（审计 + 记录），
 * 而不是把它当敌手打残 —— 打残了就没法测了。
 *
 * <p><b>判据（配置驱动，不是硬编码点名）</b>：按<b>类名前缀</b>匹配，来源优先级：
 * <ol>
 *   <li>系统属性 {@code -Dterminalbane.drill=<前缀,前缀…>}（最高优先，空串=不豁免任何东西）；</li>
 *   <li>配置文件 {@code /storage/emulated/0/FCL/terminalbane-agent.properties} 里的 {@code drillTargets=…}；</li>
 *   <li>默认值 {@code com.example.othermod}（当前的对练靶包名）。</li>
 * </ol>
 *
 * <p>计数：`对练靶豁免=…（跳N）`，可 grep 日志/在判读时确认豁免是否生效。
 */
public final class DrillTargets {

    /** 因"对练靶"而被放过的干预次数（封印/还原/自愈）。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    private static volatile Set<String> PREFIX;
    // prefixes() 发布后只读，reset 后换新集合；源和推导值必须一起发布。
    private static volatile java.util.Map.Entry<Set<String>, String> modIds;

    private DrillTargets() {
    }

    /** 【修626-BG · 2】**按类豁免**：对练靶只有"渲染/物品/界面"这类还放过，复活/守护/每tick链不再豁免
     *  （用户 2026-10-11 的选择：靶要留着看得见，但"扛打"的机器要能被打掉）。
     *  <p>mode：{@code kind}（默认，按类豁免）｜{@code all}（旧行为：整包放过）｜{@code none}（一个都不放过）。 */
    private static volatile String MODE = null;
    private static volatile Set<String> KINDS = null;

    private static String mode() {
        String m = MODE;
        if (m != null) {
            return m;
        }
        m = "kind";
        try {
            for (String ln : Files.readAllLines(new File("/storage/emulated/0/FCL/terminalbane-agent.properties").toPath())) {
                int i = ln.indexOf("drillExemptMode");
                if (i == 0) {
                    int e = ln.indexOf('=');
                    if (e > 0) {
                        String v = ln.substring(e + 1).trim().toLowerCase(Locale.ROOT);
                        if (v.length() > 0) {
                            m = v;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        MODE = m;
        return m;
    }

    private static Set<String> kinds() {
        Set<String> k = KINDS;
        if (k != null) {
            return k;
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        out.add("render");
        out.add("item");
        out.add("ui");
        try {
            for (String ln : Files.readAllLines(new File("/storage/emulated/0/FCL/terminalbane-agent.properties").toPath())) {
                int i = ln.indexOf("drillExemptKinds");
                if (i != 0) {
                    continue;
                }
                int e = ln.indexOf('=');
                if (e > 0 && ln.substring(e + 1).trim().length() > 0) {
                    out.clear();
                    for (String t : ln.substring(e + 1).trim().toLowerCase(Locale.ROOT).split("[,;\\s]+")) {
                        if (t.length() > 1) {
                            out.add(t);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        KINDS = out;
        return out;
    }

    /** 基建类（启动器/引导）永远放过 —— 封了会连游戏都起不来。 */
    private static boolean infraName(String simple) {
        return simple.contains("wrapper") || simple.contains("launcher") || simple.contains("bootstrap");
    }

    /** 这个类的"职责种类"：render / item / ui / other。 */
    static String kindOf(String simple) {
        String n = simple.toLowerCase(Locale.ROOT);
        if (n.contains("render") || n.contains("model") || n.contains("shader") || n.contains("texture")
                || n.contains("particle") || n.contains("skin")) {
            return "render";
        }
        if (n.contains("item") || n.contains("block") || n.contains("inventory") || n.contains("recipe")
                || n.contains("loot") || n.contains("tool")) {
            return "item";
        }
        if (n.contains("gui") || n.contains("screen") || n.contains("hud") || n.contains("overlay")
                || n.contains("menu") || n.contains("button")) {
            return "ui";
        }
        return "other";
    }

    /** 【修626-BG · 2】**这个类是不是"只审计不干预"**（= 对练靶 + 属于还放过的种类）。 */
    public static boolean onlyAudit(String dotOrSlash) {
        try {
            if (!isDrill(dotOrSlash)) {
                return false;
            }
            String m = mode();
            if ("all".equals(m)) {
                return true;
            }
            if ("none".equals(m)) {
                return false;
            }
            String slash = dotOrSlash.replace('.', '/');
            int cut = slash.indexOf('$');
            if (cut > 0) {
                slash = slash.substring(0, cut);
            }
            int last = slash.lastIndexOf('/');
            String simple = last >= 0 ? slash.substring(last + 1) : slash;
            if (infraName(simple.toLowerCase(Locale.ROOT))) {
                SPARED.incrementAndGet();
                return true;
            }
            String kind = kindOf(simple);
            if (kinds().contains(kind)) {
                SPARED.incrementAndGet();
                return true;
            }
            UNSPARED.incrementAndGet();
            lastNote = dotOrSlash.replace('/', '.') + "（种类=" + kind + " ⇒ 不再豁免）";
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static final AtomicLong SPARED = new AtomicLong();
    public static final AtomicLong UNSPARED = new AtomicLong();
    private static volatile String lastNote = "-";

    public static String summary() {
        return "对练靶豁免=放过" + SPARED.get() + "/不再豁免" + UNSPARED.get()
                + "（模式=" + mode() + " 种类=" + kinds() + "；最近：" + lastNote + "）";
    }

    /** 【修626-BI · 2】测试用：清缓存（换名单后重新读）。 */
    static void reset() {
        PREFIX = null;
        MODE = null;
        KINDS = null;
    }

    private static Set<String> prefixes() {
        Set<String> p = PREFIX;
        if (p != null) {
            return p;
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        String s = null;
        try {
            s = System.getProperty("terminalbane.drill", null);
        } catch (Throwable ignored) {
        }
        if (s == null || s.isEmpty()) {
            try {
                File f = new File("/storage/emulated/0/FCL/terminalbane-agent.properties");
                if (f.isFile()) {
                    for (String ln : Files.readAllLines(f.toPath())) {
                        int i = ln.indexOf("drillTargets");
                        if (i < 0) {
                            continue;
                        }
                        int e = ln.indexOf('=');
                        if (e > 0) {
                            s = ln.substring(e + 1).trim();
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        boolean explicit = true;
        if (s == null || s.isEmpty()) {
            // 没有显式配置 ⇒ 用默认靶包名（可用 -Dterminalbane.drill= 传空串来彻底关掉豁免）
            String prop = null;
            try {
                prop = System.getProperty("terminalbane.drill", null);
            } catch (Throwable ignored) {
            }
            if (prop != null && prop.isEmpty()) {
                explicit = false; // 显式关掉
            }
            s = explicit ? "" : "";
        }
        if (s != null) {
            for (String t : s.split(",")) {
                String v = t.trim();
                if (!v.isEmpty()) {
                    out.add(v);
                }
            }
        }
        PREFIX = out;
        return out;
    }

    /** 这个类是不是"对练靶"的类（实际豁免时计数）。 */
    public static boolean isDrill(String dotOrSlash) {
        boolean match = matches(dotOrSlash);
        if (match) SKIPPED.incrementAndGet();
        return match;
    }

    /** Pure prefix query for diagnostics; it does not mutate the exemption counter. */
    static boolean matches(String dotOrSlash) {
        if (dotOrSlash == null) return false;
        try {
            Set<String> active = prefixes();
            if (active.isEmpty()) return false;
            for (String prefix : active) {
                if (prefix.length() > dotOrSlash.length()) continue;
                int i = 0;
                while (i < prefix.length()) {
                    char c = dotOrSlash.charAt(i);
                    if ((c == '/' ? '.' : c) != prefix.charAt(i)) break;
                    i++;
                }
                if (i == prefix.length()) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 记一笔（供调用点显式计数；{@link #isDrill} 已经计过，重复调用只做日志节流）。 */
    public static void note(String dot) {
        try {
            AgentLog.throttled("drill436:" + dot, "[修436 对练靶豁免] 只审计不干预：" + dot.replace('/', '.'));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【车45CL ·修566】把靶前缀**推导成 mixin handler 的 modid 候选段**（CSV）。
     * <p>用途：`mixinGuard` 的「点名范围」默认从这里取 —— 只有 modid 段命中这些候选的 `handler$`
     * 才会被哑火；内容 mod（`source_of_annihilation` / `endlesschaos` …）不在其中 ⇒ 不再误伤。
     * <p>推导：每个前缀按 `.` 拆，取长度 ≥ 4 的段（`com.example.othermod` ⇒ `othermod`；
     * `com.example.othermod` ⇒ `example,othermod`）。短段（com/net/example）不取，避免误命中。
     */
    public static String modidCsv() {
        try {
            Set<String> active = prefixes();
            if (active.isEmpty()) return "";
            java.util.Map.Entry<Set<String>, String> cached = modIds;
            if (cached != null && cached.getKey() == active) return cached.getValue();
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (String v : active) {
                for (String seg : v.split("\\.")) {
                    String s = seg.trim();
                    if (s.length() >= 4) {
                        out.add(s);
                    }
                }
            }
            StringBuilder sb = new StringBuilder();
            for (String s : out) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(s);
            }
            String csv = sb.toString();
            modIds = new java.util.AbstractMap.SimpleImmutableEntry<>(active, csv);
            return csv;
        } catch (Throwable t) {
            return "";
        }
    }

    /** 一行摘要（判读用）。 */
    public static String line() {
        return "对练靶豁免=" + prefixes() + "（跳 " + SKIPPED.get() + "）";
    }
}