package com.terminalbane.agent;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修397 · 红队第十四轮 W55】「隐藏类 / 运行期定义」形态判据。
 *
 * <p><b>要治的对手手法（entityeraser_re 实证）</b>：主类反射读自包内字节，用
 * {@code MethodHandles.Lookup#defineClass(NESTMATE|STRONG)} 在运行期定义真身 ⇒
 * <ul>
 *   <li>W45 的“jar 内是否有同名 class”判据抓得住**已加载**的那些；但对手若用
 *       {@code defineHiddenClass}（隐藏类）⇒ 可能**不出现在** {@code getAllLoadedClasses()}；</li>
 *   <li>对手把真身定义在**自建 ClassLoader** 里 ⇒ 只需盯“谁在定义类”。</li>
 * </ul>
 *
 * <p><b>本类刀法（纯字节形态 + 计数）</b>：
 * <ol>
 *   <li>扫第三方类字节省量池里的「运行期定义」形态词：
 *       {@code defineClass}、{@code defineHiddenClass}、{@code NESTMATE}、{@code STRONG}、
 *       {@code MethodHandles$Lookup}、{@code ClassLoader#defineClass}；</li>
 *   <li>命中 **defineHiddenClass** ⇒ 直接判（它几乎没有正当用途，且正好在我们视野外）；</li>
 *   <li>其它形态词 ≥3 个 ⇒ 判「运行期自举形态（疑似 defineClass 自举）」；</li>
 *   <li>另统计 JVM 里第三方 {@code ClassLoader} 子类数量（≥6 报一次，可能对手自建 loader 群）。</li>
 * </ol>
 * 与 W45 的差别：W45 看“字节对不对得上”，本类看“它有没有那个**能力/形态**”——互补。
 */
public final class HiddenClassAudit {

    private static final String[] FORMS = {
            "defineHiddenClass", "defineClass", "NESTMATE", "STRONG",
            "MethodHandles$Lookup", "ClassLoader", "lookupClass", "HiddenClass",
    };

    private static final Set<String> DONE = new HashSet<String>();
    private static final AtomicLong SUSPECTS = new AtomicLong();
    private static final AtomicLong SCANNED = new AtomicLong();
    private static final AtomicLong HIDDEN = new AtomicLong();
    private static final AtomicLong LOADERS = new AtomicLong();
    private static volatile String lastNote = "";

    private HiddenClassAudit() {
    }

    private static int u1(byte[] b, int p) {
        return b[p] & 0xFF;
    }

    private static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    /** 【可离线测】对类字节判「运行期定义 / 隐藏类」形态；返回理由或 null。 */
    public static String reasonOf(byte[] data) {
        try {
            if (data == null || data.length < 32) {
                return null;
            }
            int p = 8;
            int cpCount = u2(data, p);
            p += 2;
            Set<String> hit = new HashSet<String>();
            for (int i = 1; i < cpCount; i++) {
                int tag = u1(data, p);
                p++;
                switch (tag) {
                    case 1: {
                        int len = u2(data, p);
                        p += 2;
                        String s = new String(data, p, len, "UTF-8");
                        p += len;
                        for (String f : FORMS) {
                            if (s.contains(f)) {
                                hit.add(f);
                            }
                        }
                        break;
                    }
                    case 7:
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        p += 2;
                        break;
                    case 15:
                        p += 3;
                        break;
                    case 3:
                    case 4:
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        p += 4;
                        break;
                    case 5:
                    case 6:
                        p += 8;
                        i++;
                        break;
                    default:
                        return null;
                }
            }
            if (hit.contains("defineHiddenClass")) {
                return "含 defineHiddenClass（隐藏类：**不进 getAllLoadedClasses**，正好是自举真身的藏法）"
                        + " 命中词=" + hit;
            }
            boolean selfDrive = hit.contains("defineClass") && hit.contains("MethodHandles$Lookup")
                    && hit.contains("NESTMATE");
            if (selfDrive || hit.size() >= 3 && hit.contains("defineClass")) {
                return "运行期自举形态（疑似 defineClass 定义真身）命中词=" + hit;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 每轮：扫第三方类 + 数第三方 ClassLoader 子类。 */
    public static void sweep(java.lang.instrument.Instrumentation inst, int maxPerRound) {
        try {
            if (inst == null) {
                return;
            }
            int n = 0;
            int thirdPartyLoaders = 0;
            for (Class<?> c : inst.getAllLoadedClasses()) {
                try {
                    if (c == null) {
                        continue;
                    }
                    String dot = c.getName();
                    if (dot == null) {
                        continue;
                    }
                    boolean third = !(dot.startsWith("net.minecraft.") || dot.startsWith("net.minecraftforge.")
                            || dot.startsWith("cpw.mods.") || dot.startsWith("com.terminalbane.")
                            || dot.startsWith("java.") || dot.startsWith("javax.")
                            || dot.startsWith("jdk.") || dot.startsWith("sun."));
                    if (!third) {
                        continue;
                    }
                    // 数第三方 ClassLoader 子类（可能对手自建 loader 群）
                    try {
                        if (ClassLoader.class.isAssignableFrom(c) && !java.lang.reflect.Modifier.isAbstract(c.getModifiers())) {
                            thirdPartyLoaders++;
                        }
                    } catch (Throwable ignored) {
                    }
                    if (c.isArray() || c.isPrimitive() || dot.indexOf('$') >= 0) {
                        continue;
                    }
                    synchronized (DONE) {
                        if (!DONE.add(dot)) {
                            continue;
                        }
                    }
                    byte[] bytes = InjectSweep.resourceBytes(c, dot.replace('.', '/'), true);
                    if (bytes == null) {
                        continue;
                    }
                    SCANNED.incrementAndGet();
                    String why = reasonOf(bytes);
                    if (why != null) {
                        SUSPECTS.incrementAndGet();
                        if (why.indexOf("defineHiddenClass") >= 0) {
                            HIDDEN.incrementAndGet();
                        }
                        lastNote = dot;
                        AgentLog.infoOnce("hidden397:" + dot,
                                "[修397-W55 运行期定义形态] " + dot + " ⇒ " + why);
                        n++;
                    }
                } catch (Throwable ignored) {
                }
                if (n >= Math.max(1, maxPerRound)) {
                    break;
                }
            }
            LOADERS.set(thirdPartyLoaders);
            if (thirdPartyLoaders >= 6) {
                AgentLog.throttled("loaders397:" + thirdPartyLoaders,
                        "[修397-W55 运行期定义形态] 第三方 ClassLoader 子类达 " + thirdPartyLoaders
                                + " 个 ⇒ 可能有自建 loader 群（自举真身常用手法）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 摘要行。 */
    public static String summaryLine() {
        try {
            if (SCANNED.get() == 0L) {
                return "运行期定义形态=未扫";
            }
            String base = "运行期定义形态=命中" + SUSPECTS.get() + "/隐藏类" + HIDDEN.get()
                    + "（已扫 " + SCANNED.get() + "，第三方Loader " + LOADERS.get() + "）";
            if (SUSPECTS.get() == 0L) {
                return "运行期定义形态=正常（已扫 " + SCANNED.get() + "，第三方Loader " + LOADERS.get() + "）";
            }
            return base + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "运行期定义形态=?";
        }
    }
}