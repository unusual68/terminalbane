package com.terminalbane.agent;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修395 · 红队第十三轮 W47】FFM / native 直呼的**形态判据**。
 *
 * <p><b>要治的对手（entityeraser_re v1.1.0 实证）</b>：它自带 **43 个 `util/downcall` 类**，
 * 内容就是 JDK22 的 {@code java.lang.foreign} 全套（{@code Linker}、{@code Linker$AArch}、
 * {@code Linker$x64$Sysv}、{@code CABI}、{@code FunctionDescriptor}、{@code CallingSequenceBuilder}…）
 * ⇒ **把 FFM 移植回 JDK17**，从而在 1.20.1 上直接 downcall 调 native。</p>
 *
 * <p><b>为什么现有判据看不见</b>：{@code NativeAudit} 的依据是「已加载的 native 库清单」+ 扫 mods 里的
 * {@code .so}；而 FFM downcall **不经过 {@code System.load}** ⇒ 不进清单；它也没有写死
 * {@code libc/dlopen/kernel32} 之类的串可供 grep。</p>
 *
 * <p><b>本类刀法（形态判据，纯字节扫描）</b>：
 * <ol>
 *   <li>扫类字节里出现的“FFM 形态词”集合：{@code Linker}／{@code FunctionDescriptor}／
 *       {@code SymbolLookup}／{@code CallingSequenceBuilder}／{@code CABI}／{@code MemoryLayout}／
 *       {@code invokeExact}；命中 **≥3 个不同形态词** ⇒ 判「自带/移植 FFM」；</li>
 *   <li>★**强信号**：{@code java/lang/foreign} 在 JDK17 **本不存在** ⇒ 第三方类里出现
 *       {@code java/lang/foreign} 或“自带同名 API”一律记账实名（对手把 API 搬进自己包时，
 *       包里会出现 {@code Linker}/{@code FunctionDescriptor} 这种**JDK 专属命名**）；</li>
 *   <li>顺带统计 {@code MethodHandle.invokeExact} 的使用面（FFM downcall 的调用落地）。</li>
 * </ol>
 * 本类只**记账+告警**（native 面反制风险极高，须先红队推演）。
 */
public final class NativeFormAudit {

    /** FFM 形态词（按“不同词命中数”计数，避免单词刷命中）。 */
    private static final String[] FORMS = {
            "java/lang/foreign", "Linker", "FunctionDescriptor", "SymbolLookup",
            "CallingSequenceBuilder", "MemoryLayout", "MemorySegment", "CABI",
            "invokeExact", "Linker$AArch", "Linker$x64",
    };

    /** JDK 专属 FFM 类**简单名**——只有“第三方自己的包里定义了这些名字”才算移植。 */
    private static final String[] JDK_FFM_SIMPLE = {
            "Linker", "Linker$AArch", "Linker$x64", "Linker$x64$Sysv", "FunctionDescriptor",
            "SymbolLookup", "CallingSequenceBuilder", "MemoryLayout", "MemorySegment",
            "Arena", "CABI", "SegmentAllocator", "ValueLayout",
    };

    private static final Set<String> DONE = new HashSet<String>();
    private static final AtomicLong SUSPECTS = new AtomicLong();
    private static final AtomicLong SCANNED = new AtomicLong();
    private static volatile String lastNote = "";

    private NativeFormAudit() {
    }

    private static int u1(byte[] b, int p) {
        return b[p] & 0xFF;
    }

    private static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    /**
     * 【可离线测】对**类字节**判 FFM 形态：返回理由（正常 null）。
     * 只看常量池 Utf8（够用且实现极简）。
     */
    public static String reasonOf(byte[] data) {
        try {
            if (data == null || data.length < 32) {
                return null;
            }
            int p = 8;
            int cpCount = u2(data, p);
            p += 2;
            Set<String> hit = new HashSet<String>();
            boolean jdkForeign = false;
            int invokeExact = 0;
            // 【修397-W53】收集所有 CONSTANT_Class 的 name_index（循环后再解出类名，避免前向引用问题）
            java.util.List<Integer> classRefIdx = new java.util.ArrayList<Integer>();
            String[] utf8 = new String[Math.max(cpCount, 1)];
            // 【修397】Class 槽位 → name_index 的映射（**必须多跳一级**：Class 条目本身不是 Utf8）
            int[] classEntryNameIdx = new int[Math.max(cpCount, 1)];
            for (int i = 1; i < cpCount; i++) {
                int tag = u1(data, p);
                p++;
                switch (tag) {
                    case 1: {
                        int len = u2(data, p);
                        p += 2;
                        String s = new String(data, p, len, "UTF-8");
                        p += len;
                        utf8[i] = s;
                        for (String f : FORMS) {
                            if (s.contains(f)) {
                                hit.add(f);
                                if ("java/lang/foreign".equals(f)) {
                                    jdkForeign = true;
                                }
                                if ("invokeExact".equals(f)) {
                                    invokeExact++;
                                }
                            }
                        }
                        break;
                    }
                    case 7: {
                        // 【修397-W53】CONSTANT_Class：记 name_index，循环后解名
                        int ni = u2(data, p);
                        p += 2;
                        classRefIdx.add(Integer.valueOf(ni));
                        classEntryNameIdx[i] = ni;
                        break;
                    }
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
            // 【修397-W53】解出本类名与引用类名，交给 classify 做**两级判定**（自家移植 vs 合法引用 JDK）
            String thisName = "";
            try {
                int thisIdx = u2(data, p + 2); // CP 之后：access(2) this(2) super(2) —— 这是 **Class 槽**
                if (thisIdx > 0 && thisIdx < classEntryNameIdx.length) {
                    int ni = classEntryNameIdx[thisIdx];
                    if (ni > 0 && ni < utf8.length) {
                        thisName = utf8[ni] == null ? "" : utf8[ni];
                    }
                }
            } catch (Throwable ignored) {
            }
            Set<String> refClasses = new HashSet<String>();
            try {
                for (Integer idx : classRefIdx) {
                    int k = idx == null ? 0 : idx.intValue();
                    // 【修397】classRefIdx 里存的就是 **name_index**（Class 条目→Utf8 一跳即到）
                    if (k > 0 && k < utf8.length && utf8[k] != null) {
                        refClasses.add(utf8[k]);
                    }
                }
            } catch (Throwable ignored) {
            }
            String verdict = classify(thisName, refClasses, hit, invokeExact);
            if (DEBUG) {
                int nonNullUtf8 = 0;
                for (int i = 0; i < utf8.length; i++) {
                    if (utf8[i] != null) {
                        nonNullUtf8++;
                    }
                }
                DBG = DBG + " ｜ classRefIdx=" + classRefIdx.size() + " utf8NonNull=" + nonNullUtf8
                        + " cpEnd=" + p + " thisName=" + thisName;
            }
            if (verdict != null) {
                return verdict;
            }
            // 合法引用（JDK22+ 的 Loom/FFM）：仅记账，不当罪状（去误报的关键）
            if (jdkForeign) {
                LEGIT_FFM.incrementAndGet();
                if (LAST_LEGIT.isEmpty()) {
                    LAST_LEGIT = thisName;
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final AtomicLong LEGIT_FFM = new AtomicLong();
    private static volatile String LAST_LEGIT = "";

    /** 【修397 调试口】打开后 classify 会把入参/中间量记到 DBG（离线排障用）。 */
    public static volatile boolean DEBUG = false;
    private static volatile String DBG = "";

    /** 【修397 调试口】读最近一次 classify 的内部量。 */
    public static String debugLast() {
        return DBG;
    }

    /**
     * 【修397-W53】两级判定（**可离线测**）：区分「第三方**自己包里**移植 FFM」与「合法引用 JDK 的 FFM」。
     *
     * <p>为什么要分级：原来的实现只要第三方类命中≥3 个形态词就判“移植 FFM” ⇒ 在
     * **JDK22+ / 合法使用 Loom 的 mod** 上会**误报**（它只是 import 了 JDK 的 {@code Linker}）。
     * 正确口径：**JDK 专属命名出现在“第三方自己的包内”**（如
     * {@code net/apphhzp/eraser_re_service/util/downcall/Linker}）才算移植。
     *
     * @param thisName   本类内部名（斜杠）
     * @param refClasses 本类常量池里引用的全部类名（斜杠）
     * @param forms      命中的形态词集合
     * @param invokeExact {@code invokeExact} 出现次数
     * @return 判「自有 FFM（移植）」的理由；合法/不判则 null
     */
    public static String classify(String thisName, Set<String> refClasses, Set<String> forms, int invokeExact) {
        try {
            String pkg = "";
            if (thisName != null && thisName.indexOf('/') >= 0) {
                pkg = thisName.substring(0, thisName.lastIndexOf('/'));
            }
            java.util.List<String> owned = new java.util.ArrayList<String>();
            if (!pkg.isEmpty() && refClasses != null) {
                for (String c : refClasses) {
                    if (c == null || !c.startsWith(pkg + "/")) {
                        continue;
                    }
                    String simple = c.substring(c.lastIndexOf('/') + 1);
                    for (String s : JDK_FFM_SIMPLE) {
                        if (s.equals(simple)) {
                            owned.add(c);
                            break;
                        }
                    }
                }
            }
            boolean ownedLinker = false;
            for (String c : owned) {
                String simple = c.substring(c.lastIndexOf('/') + 1);
                if (simple.startsWith("Linker")) {
                    ownedLinker = true;
                }
            }
            if (DEBUG) {
                DBG = "this=" + thisName + " pkg=" + pkg + " refs="
                        + (refClasses == null ? -1 : refClasses.size()) + " owned=" + owned
                        + " forms=" + forms;
            }
            // ① 自家包里定义了 JDK 专属命名（≥2 个）且含 Linker ⇒ 判「移植 FFM」
            if (owned.size() >= 2 && ownedLinker) {
                return "自有 FFM（自家包内定义 " + owned.size() + " 个 JDK 专属类，如 "
                        + owned.get(0) + "）⇒ 疑把 FFM 移植回 JDK17（invokeExact=" + invokeExact + "）";
            }
            // ② 只引用 java/lang/foreign/**、或自家包内只出现孤立命名 ⇒ **不判**（合法引用/噪声）
            if (forms != null && !forms.isEmpty()) {
                AgentLog.detail("ffm399", "[修397-W53 FFM分级] " + thisName + " 命中形态词 " + forms
                        + " 但**无自家包内定义** ⇒ 判「合法引用 JDK FFM（JDK22+）」/噪声，不计嫌疑");
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 扫描一轮：对已加载第三方类做 FFM 形态审计（每轮上限）。 */
    public static void sweep(java.lang.instrument.Instrumentation inst, int maxPerRound) {
        try {
            if (inst == null) {
                return;
            }
            int n = 0;
            for (Class<?> c : inst.getAllLoadedClasses()) {
                try {
                    if (c == null || c.isArray() || c.isPrimitive()) {
                        continue;
                    }
                    if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本不会带 native 方法，但会让计数翻倍
                        continue;
                    }
                    String dot = c.getName();
                    if (dot.startsWith("net.minecraft.") || dot.startsWith("net.minecraftforge.")
                            || dot.startsWith("cpw.mods.") || dot.startsWith("com.terminalbane.")
                            || dot.startsWith("java.") || dot.startsWith("javax.")
                            || dot.startsWith("jdk.") || dot.startsWith("sun.")) {
                        continue;
                    }
                    String slash = dot.replace('.', '/');
                    synchronized (DONE) {
                        if (!DONE.add(slash)) {
                            continue;
                        }
                    }
                    byte[] bytes = InjectSweep.resourceBytes(c, slash, true);
                    if (bytes == null) {
                        continue;
                    }
                    SCANNED.incrementAndGet();
                    String why = reasonOf(bytes);
                    if (why != null) {
                        SUSPECTS.incrementAndGet();
                        lastNote = dot;
                        // 【车45DK · 修582】喂嫌疑聚合板（P1）
                        Suspects.note("FFM", why, Suspects.rootOf(dot));
                        // 【车45DS · 修588】FFM 反制降级：在案/点名 + 开关 ⇒ 把该类危险调用点改名降级
                        try {
                            FfmDowngrade.tryDowngrade(inst, c, slash, bytes);
                        } catch (Throwable ignored) {
                        }
                        AgentLog.infoOnce("ffm395:" + slash,
                                "[修395-W47 FFM形态] " + dot + " ⇒ " + why
                                        + "｜该类可用 native 直呼（不经 System.load ⇒ 现有 native 审计看不见）");
                        n++;
                    }
                } catch (Throwable ignored) {
                }
                if (n >= Math.max(1, maxPerRound)) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ===== 【车45DJ · 修581】独立探针：FFM 形态审计（300s/轮、每轮 20 个新类、就绪后；开关 ffmFormProbe） =====
    private static volatile long LAST_TICK_MS;

    /** 由 coremod-watch 线程周期调用（内部自带开关/节流/就绪门）。 */
    public static void tick(java.lang.instrument.Instrumentation inst) {
        try {
            AgentConfig cfg = TBAgent.liveCfg();
            if (cfg == null || !cfg.ffmFormProbe) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - LAST_TICK_MS < 300000L) {
                return;
            }
            LAST_TICK_MS = now;
            if (!TBAgent.gameReadyConfirmed()) {
                return;
            }
            sweep(inst, 20);
        } catch (Throwable ignored) {
        }
    }

    /** 摘要行（进 agent 统计）。 */
    public static String summaryLine() {
        try {
            long s = SUSPECTS.get();
            if (SCANNED.get() == 0L) {
                return "FFM形态=未扫";
            }
            if (s == 0L) {
                return "FFM形态=正常（已扫 " + SCANNED.get() + "）";
            }
            return "FFM形态=命中" + s + "类（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "FFM形态=?";
        }
    }
}