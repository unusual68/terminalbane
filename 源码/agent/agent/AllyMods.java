package com.terminalbane.agent;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修662 · 2026-11-04】**盟友 mod 名单** —— 用户点名"我方不要拦它"的 mod，**一个字节都不动**。
 *
 * <p><b>它和现有两张名单的区别（别混用）</b>：
 * <ul>
 *   <li>{@link DrillTargets 对练靶豁免}：靶要留着看得见，所以放过"渲染/物品/界面"类，
 *       但<b>复活/守护/每tick 链照打</b>（靶得能被打掉）；</li>
 *   <li>{@link NeverTouch 永不触碰}：装载器/配置/库/JDK，因为<b>碰了游戏开不起来</b>；</li>
 *   <li><b>本类（盟友）</b>：用户**显式**声明"这是我的友军，别动它" ⇒ 整包放过，
 *       连"它扛不扛打"也不管。判据为类名命名空间或显式精确 JAR 来源。</li>
 * </ul>
 *
 * <p><b>为什么必须放在唯一裁决点</b>（{@link InterventionPolicy#decide}）：
 * 把类送进封印/剥覆写/改调用点的入口有 9 处（指纹追封 / 重建链 / 表哑火 / 清实体 /
 * 动态调用点 / 补丁器 / 冒名者 / 行为追封 / 前缀规则）。账本 L-11 的两次复发都是
 * "只给其中一条路加判据"。{@code BanePipeline} 在 {@code decide != SEAL} 时**直接 return null**，
 * 所以在这一层放过 = 上面 9 条路全部覆盖。
 *
 * <p><b>默认空 = 零行为变化</b>：没配置时 {@link #isAlly(String)} 恒 false，
 * 所有判据与加这个键之前一字不差。要恢复拦截：把 {@code allyMods} 清空或删掉该条目（重启生效）。
 *
 * <p><b>防自伤</b>：配置里出现 {@code terminalbane} / {@code com.terminalbane} 一律**拒绝收录**
 * 并告警 —— 把自己写进"别动"名单等于把整个 agent 关掉，这种配置错必须当场说出来。
 */
final class AllyMods {

    /** 点号形式的前缀（如 {@code com.example.othermod} 或裸 modid {@code othermod}）。 */
    private static final Set<String> PREFIX = ConcurrentHashMap.newKeySet();
    // 不内置任何第三方包名或 Mixin 别名。盟友只能来自用户明确配置的命名空间/来源令牌。
    private static final Set<String> SOURCE_TOKENS = ConcurrentHashMap.newKeySet();
    /** 【修690 D1】执行代是否要求来源双证（默认 true；content 仍按名字放行）。 */
    private static volatile boolean STRICT_SOURCE = true;
    /** 因"自己人"被拒绝收录的条目（自证用）。 */
    private static final Set<String> REJECTED = ConcurrentHashMap.newKeySet();
    /** 放过的类数（A2 自检里能看到这条防线到底动没动手）。 */
    public static final AtomicLong SKIPPED = new AtomicLong();
    /** 【修690 D1】盟友名单里"执行代"类（agent/hook/transform/JVMTI/类加载/织入）被降级为只审计的次数。
     *  不是拦截：不改字节，只让 {@link InterventionPolicy} 返回 AUDIT_ONLY —— 防"盟友升级后自带 agent 被整包放过"。 */
    public static final AtomicLong EXEC_AUDITED = new AtomicLong();
    private static final String[] EXEC_SEGMENTS = {
            ".agent.", ".hook.", ".transform.", ".instrumentation.", ".jvmti.",
            ".weaver.", ".redefiner.", ".classcontrol.", ".bytecode."
    };
    private static final String[] EXEC_WORDS = {
            "transformer", "instrumentation", "definehook", "classloader", "jvmti", "redefin", "weaver",
            "agentholder", "nativebridge", "nativeload", "classcontrol"
    };
    private static volatile String lastNote = "-";

    private AllyMods() {
    }

    /** 开局/热重载装载名单（cfg.allyMods）。 */
    static void load(AgentConfig cfg) {
        try {
            PREFIX.clear();
            SOURCE_TOKENS.clear();
            REJECTED.clear();
            STRICT_SOURCE = cfg == null || cfg.allyStrictSource;
            String csv = cfg == null ? null : cfg.allyMods;
            if (csv != null) {
                for (String s : csv.split("[,;\\s]+")) {
                    String t = s == null ? "" : s.trim();
                    if (t.length() < 4) {
                        continue;
                    }
                    String dot = t.replace('/', '.').toLowerCase(Locale.ROOT);
                    if (dot.startsWith("jar:")) {
                        String token = dot.substring(4).trim();
                        if (token.length() >= 8 && token.matches("[a-z0-9._-]+")) {
                            SOURCE_TOKENS.add(token);
                        }
                        continue;
                    }
                    // 防自伤：把自己写进"别动"名单 = 把整个 agent 关掉
                    if (dot.contains("terminalbane") || dot.equals("tb") || dot.startsWith("com.tb.")) {
                        REJECTED.add(t);
                        AgentLog.warn("[修662 盟友名单] 拒绝收录自己人：" + t
                                + "（写进 allyMods 等于把 agent 关掉；已忽略）");
                        continue;
                    }
                    PREFIX.add(dot);
                }
            }
            if (PREFIX.isEmpty() && SOURCE_TOKENS.isEmpty()) {
                AgentLog.info("[修662 盟友名单] 空（没有显式配置的第三方会被整包放过；行为与默认策略一致）"
                        + (REJECTED.isEmpty() ? "" : "｜被拒绝的自己人=" + REJECTED));
            } else {
                AgentLog.info("[修662 盟友名单] 已装载 " + PREFIX.size() + " 条：" + PREFIX
                        + " ⇒ 仅按用户显式配置放行"
                        + (REJECTED.isEmpty() ? "" : "｜被拒绝的自己人=" + REJECTED));
            }
        } catch (Throwable t) {
            AgentLog.warn("[修662 盟友名单] 装载异常（按空处理）：" + t);
        }
    }

    /**
     * 这个类是不是盟友的（点号/斜杠都认）。
     *
     * <p>匹配三种形态，缺一不可（配置一般写 modid，而类名在作者包下面）：
     * <ol>
     *   <li>类名以该前缀开头 —— {@code com.example.othermod} 命中 {@code com.example.othermod.mixin.X}；</li>
     *   <li>类名里有 {@code .前缀.} 这一段 —— {@code othermod} 命中 {@code com.example.othermod.X}；</li>
     *   <li>类名以 {@code .前缀} 结尾（包名恰好到底）。</li>
     * </ol>
     */
    static boolean isAlly(String dotOrSlash) {
        return isAlly(dotOrSlash, null);
    }

    static boolean isAlly(String dotOrSlash, java.security.ProtectionDomain pd) {
        try {
            if (dotOrSlash != null) {
                String n = dotOrSlash.replace('/', '.').toLowerCase(Locale.ROOT);
                for (String p : PREFIX) {
                    // 【修1050】审查 P1-11：前缀必须有**包边界** —— 旧写法 `n.startsWith(p)` 让盟友 "othermod"
                //   把 "othermodcheat.*" 也一起免了（对手只要起个以盟友名开头的包名）。
                if (n.equals(p) || n.startsWith(p + ".") || n.contains("." + p + ".") || n.endsWith("." + p)) {
                        // 【修690 D1】执行代必须来源双证：包名可伪造，content 不误伤。
                        if (STRICT_SOURCE && isExecutionClass(n) && !SOURCE_TOKENS.isEmpty()) {
                            return pd != null && sourceMatches(pd);
                        }
                        return true;
                    }
                }
            }
            if (pd == null || SOURCE_TOKENS.isEmpty() || pd.getCodeSource() == null
                    || pd.getCodeSource().getLocation() == null) {
                return false;
            }
            return sourceMatches(pd);
        } catch (Throwable ignored) {
            AgentLog.count("silent:AllyMods");
        }
        return false;
    }

    /** 来源是否命中 jar 白名单（与旧判据同口径）。 */
    private static boolean sourceMatches(java.security.ProtectionDomain pd) {
        try {
            if (pd == null || SOURCE_TOKENS.isEmpty() || pd.getCodeSource() == null
                    || pd.getCodeSource().getLocation() == null) {
                return false;
            }
            String source = pd.getCodeSource().getLocation().getPath();
            if (source == null) {
                return false;
            }
            source = source.replace('\\', '/').toLowerCase(Locale.ROOT);
            for (String token : SOURCE_TOKENS) {
                int at = source.indexOf(token);
                while (at >= 0) {
                    int end = at + token.length();
                    boolean left = at == 0 || source.charAt(at - 1) == '/';
                    boolean right = end == source.length() || source.startsWith("%23", end)
                            || source.startsWith("!", end) || source.charAt(end) == '/'
                            || source.charAt(end) == '?';
                    if (left && right) {
                        return true;
                    }
                    at = source.indexOf(token, at + 1);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:AllyMods");
        }
        return false;
    }

    /**
     * 【20261226 · 回响拦截豁免】这个 Mixin handler 方法名是不是盟友注入的。
     *
     * Mixin 生成的处理器位于宿主类中，宿主类本身不一定属于盟友命名空间。
     * 因此这里只接受用户显式配置前缀的末段匹配，不内置任何第三方 modid 别名。
     */
    static boolean isAllyMixinHandler(String methodName) {
        try {
            if (methodName == null) {
                return false;
            }
            String lower = methodName.toLowerCase(Locale.ROOT);
            if (!lower.startsWith("handler$")) {
                return false;
            }
            String[] segs = lower.split("\\$");
            // 第 0 段 handler、第 1 段 hash；其余段里看 modid（Module 名可能带下划线/连写）
            for (int i = 2; i < segs.length; i++) {
                String seg = segs[i];
                if (seg == null || seg.isEmpty()) {
                    continue;
                }
                for (String p : PREFIX) {
                    if (p == null || p.isEmpty()) {
                        continue;
                    }
                    int dot = p.lastIndexOf('.');
                    String tail = dot >= 0 ? p.substring(dot + 1) : p;
                    if (seg.equals(tail) || (tail.length() >= 5 && seg.contains(tail))) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:AllyMods");
        }
        return false;
    }

    /** 【修690 D1】这个类是不是"盟友的执行代"（agent/变压器/类加载/织入/JVMTI）。
     *  <p>判据只看结构性词，**不点名 mod**；命中后由 {@link InterventionPolicy} 降级为 AUDIT_ONLY：
     *  不改它的字节，只记账。这样盟友的 content 仍整包放过，但它新版本里可能自带的 agent 不再被豁免。 */
    static boolean isExecutionClass(String dotOrSlash) {
        try {
            if (dotOrSlash == null) {
                return false;
            }
            String n = dotOrSlash.replace('/', '.').toLowerCase(Locale.ROOT);
            for (String seg : EXEC_SEGMENTS) {
                if (n.contains(seg)) {
                    return true;
                }
            }
            String simple = n.substring(n.lastIndexOf('.') + 1);
            for (String word : EXEC_WORDS) {
                if (simple.contains(word)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:AllyMods");
        }
        return false;
    }

    /** 【修690 D1】执行代降级计数 + 留痕（前 5 条 INFO，之后只计数）。 */
    static void noteExecutionAudit(String slash) {
        try {
            long n = EXEC_AUDITED.incrementAndGet();
            if (n <= 5L) {
                AgentLog.info("[修690 盟友执行代] 只审计不改字节：" + (slash == null ? "-" : slash.replace('/', '.')));
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:AllyMods");
        }
    }

    static boolean isAllySource(java.security.ProtectionDomain pd) {
        return isAlly(null, pd);
    }



    static boolean isAllySource(Class<?> type) {
        try {
            return type != null && isAllySource(type.getProtectionDomain());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 拦下并记账（每类只刷一次日志，计数进 A2 自检）。 */
    static void noteSkip(String slash) {
        try {
            SKIPPED.incrementAndGet();
            lastNote = slash == null ? "-" : slash.replace('/', '.');
            if (SKIPPED.get() <= 5L) {
                AgentLog.info("[修662 盟友名单] 放过：" + lastNote + "（一个字节都不改）");
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:AllyMods");
        }
    }

    /** 【修662】配置里是否真的写了这个前缀（热重载对照用；与 isAlly 同口径）。 */
    static boolean configured(String dotOrSlash) {
        return isAlly(dotOrSlash);
    }

    /** 当前名单（自检/测试用）。 */
    static String describe() {
        try {
            return PREFIX.toString();
        } catch (Throwable t) {
            return "[]";
        }
    }

    static String summary() {
        String n = lastNote;
        if (n == null || n.length() == 0) {
            n = "-";
        } else if (n.length() > 48) {
            n = n.substring(0, 48) + "…";
        }
        return "盟友放过=" + SKIPPED.get() + "次/" + PREFIX.size() + "条｜执行代审计=" + EXEC_AUDITED.get()
                + "次（最近：" + n + "）";
    }
}
