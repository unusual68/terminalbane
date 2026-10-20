package com.terminalbane.agent;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/**
 * 【第32轮修150】原版类审计（学「永爱之刃2.6」ReplaceClass 的检测面）。
 *
 * <p>对 {@code net.minecraft.*} 类做“加载期常量表审计”：如果它的常量表里出现了
 * <b>非框架类</b>（原版 / Forge / JDK / 常见库 / 我们之外的类）的引用 —— 那就是
 * “原版类被第三方改写 / 注入 / 整体替换”的强迹象（正常 MC 原版不会引用任何第三方 mod 的类）。
 * 只<b>记录</b>、不改字节（审计 / 情报性质）。
 */
public final class VanillaAudit {

    // 【接手轮 · 2026-10-16 · 降噪】★折叠器★
    //   实测一局 `[原版类审计]` 有 **1341 行**（占 agent 日志 99%，第二名只有 5 行）——
    //   每个"引用了非框架类的原版类"各占一行，而其中大量是 `ModelPart$Polygon`、`Axolotl$Variant`
    //   这类**无害的内部类**。这里改成：**只留前 8 条明细 + 按原因分桶计数 + 就绪/退出时一行汇总**。
    private static final java.util.concurrent.atomic.AtomicLong AUDIT_TOTAL =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> AUDIT_BY_REASON =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();
    private static final java.util.Map<String, String> AUDIT_SAMPLE =
            new java.util.concurrent.ConcurrentHashMap<String, String>();
    private static final int AUDIT_DETAIL_LIMIT = 8;

    /** 记一条（**折叠**：只计数 + 前 8 条留明细）。 */
    public static void note(String dot, String rep) {
        try {
            long n = AUDIT_TOTAL.incrementAndGet();
            String reason = reasonOf(rep);
            java.util.concurrent.atomic.AtomicLong c = AUDIT_BY_REASON.get(reason);
            if (c == null) {
                c = new java.util.concurrent.atomic.AtomicLong();
                java.util.concurrent.atomic.AtomicLong prev = AUDIT_BY_REASON.putIfAbsent(reason, c);
                if (prev != null) {
                    c = prev;
                }
            }
            c.incrementAndGet();
            AUDIT_SAMPLE.put(reason, dot);
            if (n <= AUDIT_DETAIL_LIMIT) {
                AgentLog.info("[原版类审计] " + dot + " " + rep);
            } else if (n == AUDIT_DETAIL_LIMIT + 1L) {
                AgentLog.info("[原版类审计] 明细已折叠（本局后续只计数；退出/就绪时出汇总行 " + summaryLine() + "）");
            }
        } catch (Throwable t) {
            AgentLog.count("silent:VanillaAudit");
        }
    }

    /** 原因短标签（把长描述收敛成可分组的小类）。 */
    private static String reasonOf(String rep) {
        try {
            if (rep == null) {
                return "未知";
            }
            int i = rep.indexOf('：');
            String head = i > 0 ? rep.substring(0, i) : rep;
            return head.length() > 24 ? head.substring(0, 24) : head;
        } catch (Throwable t) {
            return "未知";
        }
    }

    /** 一行汇总（给就绪/退出的摘要用）。 */
    public static String summaryLine() {
        try {
            long total = AUDIT_TOTAL.get();
            if (total <= 0L) {
                return "原版类审计=0（本局没有'原版类引用非框架类'的命中）";
            }
            java.util.List<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>> es =
                    new java.util.ArrayList<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong>>(
                            AUDIT_BY_REASON.entrySet());
            java.util.Collections.sort(es, new java.util.Comparator<java.util.Map.Entry<String,
                    java.util.concurrent.atomic.AtomicLong>>() {
                @Override
                public int compare(java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> a,
                                   java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> b) {
                    return Long.compare(b.getValue().get(), a.getValue().get());
                }
            });
            StringBuilder sb = new StringBuilder("原版类审计=累计 ").append(total).append(" 个类｜原因 TOP3：");
            for (int i = 0; i < es.size() && i < 3; i++) {
                java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLong> e = es.get(i);
                if (i > 0) {
                    sb.append(" / ");
                }
                sb.append(e.getKey()).append("×").append(e.getValue().get())
                        .append("（例 ").append(AUDIT_SAMPLE.get(e.getKey())).append("）");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "原版类审计=读取失败";
        }
    }

    private VanillaAudit() {
    }

    /** 常见库白名单（非“第三方 mod 特征”，避免误报）。 */
    private static final String[] LIB_WHITELIST = {
            "org/joml", "org/objectweb", "org/openjdk", "com/llamalad7",
            "net/minecraft/", "net/minecraftforge/", "com/mojang/", "com/terminalbane/",
            "org/lwjgl", "io/netty", "org/apache", "com/google", "it/unimi",
            "org/slf4j", "org/jetbrains", "org/spongepowered", "cpw/mods",
            "java/", "javax/", "jdk/", "sun/", "com/sun/", "kotlin/"
    };

    /**
     * 扫描一个类字节的常量表，返回“非框架类引用”报告（无 = null）。
     */
    public static String scan(byte[] data, String className) {
        try {
            if (data == null || data.length < 32) {
                return null;
            }
            java.util.LinkedHashSet<String> refs = new LinkedHashSet<String>();
            Map<Integer, String> utf8 = new HashMap<Integer, String>();
            Map<Integer, Integer> classIdx = new HashMap<Integer, Integer>(); // cpIndex → utf8 idx
            java.util.List<Integer> refOwners = new java.util.ArrayList<Integer>();
            int pos = 8;
            int cpCount = LoopBreaker.u2(data, pos);
            pos += 2;
            for (int i = 1; i < cpCount; i++) {
                int tag = data[pos] & 0xFF;
                pos++;
                switch (tag) {
                    case 1: {
                        int len = LoopBreaker.u2(data, pos);
                        utf8.put(i, new String(data, pos + 2, len, "UTF-8"));
                        pos += 2 + len;
                        break;
                    }
                    case 3:
                    case 4:
                        pos += 4;
                        break;
                    case 5:
                    case 6:
                        pos += 8;
                        i++;
                        break;
                    case 7: {
                        int idx = LoopBreaker.u2(data, pos);
                        classIdx.put(i, idx);
                        pos += 2;
                        break;
                    }
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        pos += 2;
                        break;
                    case 9:
                    case 10:
                    case 11: {
                        int a = LoopBreaker.u2(data, pos);
                        refOwners.add(a);
                        pos += 4;
                        break;
                    }
                    case 12:
                    case 17:
                    case 18:
                        pos += 4;
                        break;
                    case 15:
                        pos += 3;
                        break;
                    default:
                        return null;
                }
            }
            for (Map.Entry<Integer, Integer> e : classIdx.entrySet()) {
                String s = utf8.get(e.getValue());
                if (s != null) {
                    refs.add(s);
                }
            }
            for (int ci : refOwners) {
                Integer u = classIdx.get(ci);
                if (u != null) {
                    String s = utf8.get(u);
                    if (s != null) {
                        refs.add(s);
                    }
                }
            }
            java.util.List<String> susp = new java.util.ArrayList<String>();
            for (String r : refs) {
                String name = r;
                if (name.startsWith("[")) {
                    name = name.substring(name.lastIndexOf('[') + 1);
                    if (name.startsWith("L") && name.endsWith(";")) {
                        name = name.substring(1, name.length() - 1);
                    } else {
                        continue;
                    }
                }
                if (name.startsWith("net/minecraft/")) {
                    continue;
                }
                if (isFrameworkOrLib(name)) {
                    continue;
                }
                susp.add(name.replace('/', '.'));
                if (susp.size() >= 8) {
                    break;
                }
            }
            if (susp.isEmpty()) {
                return null;
            }
            // 【第32轮修158】“自研注入系统”特征点名（学永爱 WzzMixin 的检测面）：
            // 自研 mixin（不走 sponge 的 handler$）改写原版类时，会“直接调用它家的静态方法”——
            // 常量表里出现它家的类引用。这里做“特征标注”（情报级；不写死 mod 名单，按“com.wzz 前缀”这类结构判）。
            String tag = "";
            for (String s : susp) {
                String sl = s.toLowerCase();
                if (sl.startsWith("com.wzz") || sl.contains("wzzmixin") || sl.contains("forever_love_sword")) {
                    tag = "（特征=自研注入系统：类被“直接插入外部调用”改写，不走 sponge handler$）";
                    break;
                }
            }
            return "引用了非框架类（疑被第三方改写）：" + String.join(", ", susp) + tag;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isFrameworkOrLib(String r) {
        try {
            if (CallFix.isFrameworkClass(r)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        for (String w : LIB_WHITELIST) {
            if (r.startsWith(w)) {
                return true;
            }
        }
        return false;
    }
}