package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261224 · 运行时自 attach 外来代理防御 / 门禁自证】
 *
 * <p><b>要治的病（16:07-16:16 局实证）</b>：某内容模组 的 MyXformer2 / 某实体模组 的 Agt\$Tsf 各自运行时
 * self-attach 了**自己的** {@code Instrumentation}（某内容模组 MyKeisou.gInstance / 某实体模组 AgtCallback.INST）。
 * 这些代理在 premain agent 之后追加 CFT，其输出是最终字节：
 * <ul>
 *   <li>某内容模组 MyXformer2 先把类字节重置为 jar 原始字节再应用自己的改写 ⇒ 我方闸/封印被整段冲掉；</li>
 *   <li>某实体模组 Agt\$Tsf 对目标 retransform 时插入 post-gate 尾钩 Cutter.getHealth(this, 0f) ⇒
 *       即使入口闸在，getHealth 仍读回 1024；</li>
 *   <li>我方 roster（修273）只读**我方** InstrumentationImpl，看不见它们（stats 永远“我方4/共4”）。</li>
 * </ul>
 *
 * <p><b>做法（通用、不点名任何 mod/类）</b>：
 * <ol>
 *   <li>{@link CftShield} 在类加载期对任何第三方 mod 来源的 CFT/Instrumentation/agent 入口类自动方法级封
 *       transform/afterTransform/agentmain/addTransformer/retransformClasses/redefineClasses（本类负责已加载存量）；</li>
 *   <li>本类定期扫已加载类：识别 CFT/Instrumentation/agent 入口类 → 读它们的静态 Instrumentation/CFT 字段 →
 *       遍历**外来 Instrumentation** 的 TransformerManager 名录，把其中非框架/非我方 CFT 用
 *       {@code removeTransformer} 摘掉（公开 API，作用于外来实例）；摘不掉的把类/方法记入 LIVE_FOREIGN；</li>
 *   <li>把发现的 CFT/agent 类加入 sealTargets（方法级），由 {@link TBAgent#retrofitClassesByNames} retransform
 *       让封印落库；再对最近被我方加闸的目标类做一次 reapply retransform，使**我方字节重新成为末位**；</li>
 *   <li><b>门禁自证</b>：重贴后读 {@link HealthGetterShield#lastProofFor(String)}（我方输出字节级
 *       tbHealthLocked×N/tbHealthGetter×M）+ 本轮外来 CFT 清除计数，写一行结论（通过/未定）。</li>
 * </ol>
 * 安全边界：框架/JDK/Forge/Mixin/平台 javaagent（cacio/Mio/authlib 等前缀或安装位置来源）/我方/盟友永不碰；
 * 不做整类封（仅精确方法级），异常一律吞掉不影响主流程。
 */
final class ForeignCftDefense {

    private ForeignCftDefense() {
    }

    static final AtomicLong REMOVED_CFTS = new AtomicLong();
    static final AtomicLong SEALED_CLASSES = new AtomicLong();
    static final AtomicLong SEALED_METHODS = new AtomicLong();
    static final AtomicLong REAPPLIED = new AtomicLong();
    static final AtomicLong PROOF_OK = new AtomicLong();
    static final AtomicLong PROOF_UNKNOWN = new AtomicLong();
    static final AtomicLong SWEEPS = new AtomicLong();
    private static final AtomicLong PROOF_LOGS = new AtomicLong();
    private static final AtomicLong REAPPLY_TICK = new AtomicLong();

    private static String lastOf(List<String> l) {
        try {
            return (l == null || l.isEmpty()) ? null : l.get(l.size() - 1);
        } catch (Throwable t) {
            return null;
        }
    }
    private static final AtomicLong SWEEP_CAS = new AtomicLong();
    private static final AtomicLong LAST_REAPPLY_NS = new AtomicLong();
    private static final long SWEEP_INTERVAL_NS = 12_000_000_000L;
    /** 无外来 CFT 发现时的保守周期重贴间隔（仅 1 个类）：避免每 20s 固定 retransform 4 个类造成额外卡顿。 */
    private static final long REAPPLY_INTERVAL_NS = 120_000_000_000L;
    private static final int MAX_CANDIDATES = 16;
    private static final int MAX_REAPPLY = 4;
    private static final int PROOF_LOG_LIMIT = 12;
    private static final int NAMES_MAX = 512;
    /** 已发现但未能从外来 Instrumentation 名录摘除的 CFT（小写点号类名）。 */
    private static final Set<String> LIVE_FOREIGN = ConcurrentHashMap.newKeySet();
    private static final Set<String> LEDGER = ConcurrentHashMap.newKeySet();
    private static volatile String lastNote = "尚未扫描";

    private static final String[] PLATFORM_PREFIXES = {
            "mio.", "moe.yushi.", "com.mio.", "com.tungsten.", "com.github.caciocavallosilano.",
            "org.openjdk.", "net.minecraftforge.coremod.", "cpw.mods.", "oshi.", "com.electronwill.",
            "org.spongepowered.", "com.mojang.", "com.google.", "org.apache.", "org.lwjgl.",
            "io.netty.", "it.unimi.", "org.slf4j.", "kotlin.", "javassist."
    };

    static String summary() {
        return "外来CFT防御=扫" + SWEEPS.get() + "轮｜摘CFT " + REMOVED_CFTS.get() + "｜封类 " + SEALED_CLASSES.get()
                + "/方法 " + SEALED_METHODS.get() + "｜重贴 " + REAPPLIED.get()
                + "｜门禁自证=通过" + PROOF_OK.get() + "/未定" + PROOF_UNKNOWN.get()
                + "｜未清外来CFT=" + LIVE_FOREIGN.size() + "（" + lastNote + "）";
    }

    static int liveForeign() {
        return LIVE_FOREIGN.size();
    }

    private static boolean skipName(String slash, String lower, ProtectionDomain pd) {
        if (slash == null || lower == null) {
            return true;
        }
        if (lower.startsWith("com/terminalbane/") || CallFix.isFrameworkClass(slash)) {
            return true;
        }
        String dot = lower.replace('/', '.');
        for (int i = 0; i < PLATFORM_PREFIXES.length; i++) {
            if (dot.startsWith(PLATFORM_PREFIXES[i])) {
                return true;
            }
        }
        try {
            if (NeverTouch.isProtected(slash, pd)) {
                return true;
            }
            if (AllyMods.isAlly(slash, pd)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 第三方来源判定：mods/ 或可写目录，或非安装位置来源（自 attach 临时 jar / 运行期 defineClass）。 */
    private static boolean thirdPartySource(Class<?> c, ProtectionDomain pd, boolean[] fromModsOut) {
        try {
            boolean fm = ClassOrigin.fromMods(pd);
            if (fromModsOut != null) {
                fromModsOut[0] = fm;
            }
            if (fm || ClassOrigin.fromWritable(pd)) {
                return true;
            }
            String src = ClassOrigin.codeSource(pd);
            if (src != null && !src.isEmpty() && ClassOrigin.isLegitHome(src)) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 运行时维护入口（心跳/快检线程调用；内部 12s 节流 + CAS 防并发；不做首次类加载）。
     */
    static void sweep(Instrumentation ours, AgentConfig cfg) {
        try {
            if (ours == null || cfg == null || !cfg.enabled || cfg.safeMode) {
                return;
            }
            if (!cfg.neutralizeEnemyTransformers || !cfg.neutralizerWatch
                    || !CounterLevel.atLeast(CounterLevel.HARD)) {
                return;
            }
            long now = System.nanoTime();
            long last = SWEEP_CAS.get();
            if (now - last < SWEEP_INTERVAL_NS) {
                return;
            }
            if (!SWEEP_CAS.compareAndSet(last, now)) {
                return;
            }
            sweep0(ours, cfg, now);
        } catch (Throwable t) {
            AgentLog.count("silent:foreignCftDefense");
        }
    }

    private static void sweep0(Instrumentation ours, AgentConfig cfg, long now) {
        SWEEPS.incrementAndGet();
        // 1) 枚举第三方候选类（CFT/Instrumentation/Agent 入口）
        final Map<String, LinkedHashSet<String>> sealPlan = new LinkedHashMap<String, LinkedHashSet<String>>();
        final List<Class<?>> candidates = new ArrayList<Class<?>>();
        final List<Instrumentation> foreignInsts = new ArrayList<Instrumentation>();
        final List<ClassFileTransformer> foreignCfts = new ArrayList<ClassFileTransformer>();
        int scanned = 0;
        int suspicious = 0;
        Class<?>[] all;
        try {
            all = ours.getAllLoadedClasses();
        } catch (Throwable t) {
            return;
        }
        for (int i = 0; i < all.length; i++) {
            Class<?> c = all[i];
            if (c == null || c.isArray() || c.isPrimitive() || c.isInterface()) {
                continue;
            }
            scanned++;
            String dot;
            try {
                dot = c.getName();
                if (dot == null || dot.indexOf('/') >= 0) {
                    continue; // 隐藏类/代理名（含 /0x）跳过：JVMTI 不可 retransform
                }
            } catch (Throwable t) {
                continue;
            }
            String slash = dot.replace('.', '/');
            String lower = slash.toLowerCase(Locale.ROOT);
            ProtectionDomain pd = null;
            try {
                pd = c.getProtectionDomain();
            } catch (Throwable ignored) {
            }
            if (skipName(slash, lower, pd)) {
                continue;
            }
            boolean[] fm = new boolean[1];
            boolean third = thirdPartySource(c, pd, fm);
            boolean cftIface = false;
            boolean instIface = false;
            try {
                cftIface = ClassFileTransformer.class.isAssignableFrom(c);
                instIface = Instrumentation.class.isAssignableFrom(c);
            } catch (Throwable ignored) {
            }
            // 普通 mod 类的 agentmain/addTransformer 检测交给加载期 CftShield；已加载存量只对
            //   (a) 直接实现 CFT/Instrumentation 的类、(b) 非 mods 来源（自 attach 临时 jar/defineClass）做反射扫描。
            if (!cftIface && !instIface && !third) {
                continue;
            }
            if (!cftIface && !instIface && fm[0]) {
                continue;
            }
            if (!third && !cftIface && !instIface) {
                continue;
            }
            suspicious++;
            LinkedHashSet<String> methods = null;
            boolean[] kind = new boolean[2];
            try {
                methods = candidateMethods(c, cftIface, instIface, kind);
            } catch (Throwable ignored) {
            }
            if (methods == null || methods.isEmpty()) {
                continue;
            }
            String slashLower = lower;
            LinkedHashSet<String> plan = sealPlan.get(slashLower);
            if (plan == null) {
                plan = new LinkedHashSet<String>();
                sealPlan.put(slashLower, plan);
            }
            plan.addAll(methods);
            if (candidates.size() < MAX_CANDIDATES) {
                candidates.add(c);
            }
            readInstrumentationFields(c, ours, foreignInsts, foreignCfts);
        }
        // 2) 外来 Instrumentation 名录：摘除其中的第三方 CFT（框架/平台/我方除外）
        int removedNow = 0;
        int failNow = 0;
        LinkedHashSet<String> newLive = new LinkedHashSet<String>();
        for (int i = 0; i < foreignInsts.size(); i++) {
            Instrumentation fi = foreignInsts.get(i);
            if (fi == null || fi == ours) {
                continue;
            }
            List<ClassFileTransformer> cfts;
            try {
                cfts = TransformerEvictor.cftsOf(fi);
            } catch (Throwable t) {
                cfts = new ArrayList<ClassFileTransformer>();
            }
            for (int j = 0; j < cfts.size(); j++) {
                ClassFileTransformer t = cfts.get(j);
                if (t == null) {
                    continue;
                }
                String tn;
                try {
                    tn = t.getClass().getName();
                } catch (Throwable e) {
                    continue;
                }
                String ts = tn.replace('.', '/');
                String tl = ts.toLowerCase(Locale.ROOT);
                if (skipName(ts, tl, null)) {
                    continue; // 我方/框架/平台 CFT 不碰
                }
                boolean ok = false;
                try {
                    ok = fi.removeTransformer(t);
                } catch (Throwable ignored) {
                }
                if (ok) {
                    removedNow++;
                    REMOVED_CFTS.incrementAndGet();
                    newLive.remove(tn);
                } else {
                    failNow++;
                    if (newLive.size() < NAMES_MAX) {
                        newLive.add(tn);
                    }
                }
            }
        }
        for (int i = 0; i < foreignCfts.size(); i++) {
            ClassFileTransformer t = foreignCfts.get(i);
            if (t == null) {
                continue;
            }
            String tn;
            try {
                tn = t.getClass().getName();
            } catch (Throwable e) {
                continue;
            }
            String ts = tn.replace('.', '/');
            String tl = ts.toLowerCase(Locale.ROOT);
            if (skipName(ts, tl, null)) {
                continue;
            }
            // 静态字段里暴露的 CFT 实例：不直接算“存活外来 CFT”（摘除/封方法后即失效），
            // 但把它的类纳入方法级封计划，防止它从旁路被直接调用。
            if (!sealPlan.containsKey(ts.toLowerCase(Locale.ROOT))) {
                try {
                    LinkedHashSet<String> m2 = candidateMethods(t.getClass(), true, false, null);
                    if (m2 != null && !m2.isEmpty()) {
                        sealPlan.put(ts.toLowerCase(Locale.ROOT), m2);
                        if (candidates.size() < MAX_CANDIDATES) {
                            candidates.add(t.getClass());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // 3) 把候选方法加入 sealTargets（自动台账）并 retransform 让封印落库
        LinkedHashSet<String> retransform = new LinkedHashSet<String>();
        int sealedNow = 0;
        int sealedMethodsNow = 0;
        for (Map.Entry<String, LinkedHashSet<String>> e : sealPlan.entrySet()) {
            String slash = e.getKey();
            boolean changed = CftShield.addSealMethods(cfg, slash, e.getValue(), "运行时外来CFT中性化");
            if (changed) {
                sealedNow++;
                sealedMethodsNow += e.getValue().size();
                retransform.add(slash);
                if (LEDGER.size() < NAMES_MAX) {
                    LEDGER.add(slash);
                }
            } else if (!CftShield.isAutoShielded(slash) && !LEDGER.contains(slash)) {
                // 候选类既没被加载期自动盾认定、也没有本轮新封：无法确认其 transform 已哑火。
                if (newLive.size() < NAMES_MAX) {
                    newLive.add(slash.replace('/', '.'));
                }
            }
        }
        if (retransform.size() > MAX_CANDIDATES) {
            List<String> cut = new ArrayList<String>(retransform);
            retransform = new LinkedHashSet<String>(cut.subList(0, MAX_CANDIDATES));
        }
        int sealedOk = 0;
        if (!retransform.isEmpty()) {
            try {
                sealedOk = TBAgent.retrofitClassesByNames(new ArrayList<String>(retransform));
            } catch (Throwable ignored) {
            }
            SEALED_CLASSES.addAndGet(sealedNow);
            SEALED_METHODS.addAndGet(sealedMethodsNow);
        }
        // 4) 重贴我方最近加闸的类（让我们的字节重新成为末位）并做门禁自证
        long lastRe = LAST_REAPPLY_NS.get();
        boolean finding = removedNow > 0 || sealedNow > 0 || failNow > 0;
        boolean doReapply = finding || (now - lastRe >= REAPPLY_INTERVAL_NS);
        if (doReapply && LAST_REAPPLY_NS.compareAndSet(lastRe, now)) {
            try {
                reapplyAndProve(cfg, finding ? MAX_REAPPLY : 1);
            } catch (Throwable t) {
                AgentLog.count("silent:foreignCftDefense");
            }
        }
        // 本轮未清外来 CFT = 摘除失败 + 既未加载期封也未本轮封的候选类
        LIVE_FOREIGN.clear();
        LIVE_FOREIGN.addAll(newLive);
        lastNote = "候选中性化=" + suspicious + "｜本轮摘CFT=" + removedNow + "/失败" + failNow
                + "｜新封类=" + sealedNow + "/方法=" + sealedMethodsNow + "/落库ok=" + sealedOk
                + "｜未清=" + LIVE_FOREIGN.size();
        if (removedNow > 0 || sealedNow > 0 || failNow > 0) {
            AgentLog.warn("[20261224 外来CFT防御] " + lastNote
                    + (LEDGER.isEmpty() ? "" : "｜样例：" + sample(LEDGER, 6)));
        }
    }

    /** 反射找候选类声明的方法：CFT 的 transform/byte[] 方法、agentmain/premain、addTransformer 等。 */
    private static LinkedHashSet<String> candidateMethods(Class<?> c, boolean cftIface, boolean instIface,
                                                          boolean[] kind) {
        Method[] ms;
        try {
            ms = c.getDeclaredMethods();
        } catch (Throwable t) {
            return null;
        }
        boolean hasTransform = false;
        boolean hasAgent = false;
        boolean hasAdd = false;
        for (int i = 0; i < ms.length; i++) {
            Method m = ms[i];
            String n;
            try {
                n = m.getName();
            } catch (Throwable t) {
                continue;
            }
            if (n == null) {
                continue;
            }
            if ("transform".equals(n) && m.getReturnType() == byte[].class
                    && m.getParameterTypes().length >= 5) {
                hasTransform = true;
            }
            if ("agentmain".equals(n) || "premain".equals(n)) {
                hasAgent = true;
            }
            if ("addTransformer".equals(n)) {
                hasAdd = true;
            }
        }
        boolean isCft = cftIface || hasTransform;
        boolean isAgent = instIface || hasAdd || hasAgent;
        if (!isCft && !isAgent) {
            return null;
        }
        LinkedHashSet<String> seal = new LinkedHashSet<String>();
        for (int i = 0; i < ms.length; i++) {
            Method m = ms[i];
            String n;
            try {
                n = m.getName();
            } catch (Throwable t) {
                continue;
            }
            if (n == null || n.startsWith("<")) {
                continue;
            }
            boolean take = false;
            if (isCft && (n.equals("transform") || n.startsWith("transform") || n.equals("afterTransform")
                    || n.equals("shouldTransform"))) {
                take = true;
            }
            if (isCft) {
                try {
                    if (m.getReturnType() == byte[].class) {
                        take = true;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (isAgent && (n.equals("addTransformer") || n.equals("retransformClasses")
                    || n.equals("redefineClasses") || n.equals("appendToBootstrapClassLoaderSearch")
                    || n.equals("appendToSystemClassLoaderSearch") || n.equals("setNativeMethodPrefix"))) {
                take = true;
            }
            if (n.equals("agentmain") || n.equals("premain")) {
                take = true;
            }
            if (take) {
                seal.add(n);
            }
        }
        if (kind != null && kind.length >= 2) {
            kind[0] = isCft;
            kind[1] = isAgent;
        }
        return seal;
    }

    /** 读候选类声明的静态 Instrumentation / ClassFileTransformer 字段（只读已加载类；不触发首次类加载）。 */
    private static void readInstrumentationFields(Class<?> c, Instrumentation ours,
                                                  List<Instrumentation> insts,
                                                  List<ClassFileTransformer> cfts) {
        try {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                Field[] fs;
                try {
                    fs = k.getDeclaredFields();
                } catch (Throwable t) {
                    break;
                }
                for (int i = 0; i < fs.length; i++) {
                    Field f = fs[i];
                    try {
                        if (!Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        Class<?> ft = f.getType();
                        boolean isInst = Instrumentation.class.isAssignableFrom(ft);
                        boolean isCft = ClassFileTransformer.class.isAssignableFrom(ft);
                        if (!isInst && !isCft) {
                            continue;
                        }
                        f.setAccessible(true);
                        Object v = f.get(null);
                        if (v instanceof Instrumentation) {
                            if (v != ours && !containsIdentity(insts, (Instrumentation) v)) {
                                insts.add((Instrumentation) v);
                            }
                        } else if (v instanceof ClassFileTransformer) {
                            if (!containsIdentityCft(cfts, (ClassFileTransformer) v)) {
                                cfts.add((ClassFileTransformer) v);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean containsIdentity(List<Instrumentation> l, Instrumentation v) {
        for (int i = 0; i < l.size(); i++) {
            if (l.get(i) == v) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsIdentityCft(List<ClassFileTransformer> l, ClassFileTransformer v) {
        for (int i = 0; i < l.size(); i++) {
            if (l.get(i) == v) {
                return true;
            }
        }
        return false;
    }

    /** 重贴最近加闸类 → 读我方输出字节级证明 + 外来 CFT 清除状态 → 写门禁自证行。 */
    private static void reapplyAndProve(AgentConfig cfg, int max) {
        int cap = Math.max(1, Math.min(MAX_REAPPLY, max));
        // 重贴清单同时包含：健康闸受护类 + 玩家参数闸受护类 + 回响拦截受护类（FML sink/模型兜底/clinit/字段保护）。
        //   Foreign CFT 会整段重置我们的输出：FML/模型/clinit/字段兜底被重置后不重启就失效，必须纳入重贴/自证。
        List<String> recentH = HealthGetterShield.recentGated(cap * 2);
        List<String> recentP = PlayerArgGuard.recentGuarded(cap * 2);
        List<String> recentE = EchoIntercept.recentGuarded(cap * 2);
        List<String> target = new ArrayList<String>();
        if (cap <= 1) {
            // 周期单类：健康闸 / 玩家参数闸 / 回响拦截 三类轮换，保证每一类都会被重贴/自证
            int pickIdx = (int) (REAPPLY_TICK.getAndIncrement() % 3L);
            String[] lasts = {lastOf(recentH), lastOf(recentP), lastOf(recentE)};
            for (int k = 0; k < 3; k++) {
                String s = lasts[(pickIdx + k) % 3];
                if (s != null) {
                    target.add(s);
                    break;
                }
            }
        } else {
            LinkedHashSet<String> pool = new LinkedHashSet<String>();
            String ph = lastOf(recentH);
            String pp = lastOf(recentP);
            String pe = lastOf(recentE);
            if (ph != null) {
                pool.add(ph);
            }
            if (pp != null) {
                pool.add(pp);
            }
            if (pe != null) {
                pool.add(pe);
            }
            if (recentH != null) {
                for (int i = recentH.size() - 1; i >= 0; i--) {
                    if (recentH.get(i) != null) {
                        pool.add(recentH.get(i));
                    }
                }
            }
            if (recentP != null) {
                for (int i = recentP.size() - 1; i >= 0; i--) {
                    if (recentP.get(i) != null) {
                        pool.add(recentP.get(i));
                    }
                }
            }
            if (recentE != null) {
                for (int i = recentE.size() - 1; i >= 0; i--) {
                    if (recentE.get(i) != null) {
                        pool.add(recentE.get(i));
                    }
                }
            }
            for (String s : pool) {
                if (target.size() >= cap) {
                    break;
                }
                target.add(s);
            }
        }
        if (target.isEmpty()) {
            return;
        }
        int ok = 0;
        try {
            ok = TBAgent.retrofitClassesByNames(target);
        } catch (Throwable ignored) {
        }
        REAPPLIED.addAndGet(ok);
        String proofSlash = null;
        String proof = null;
        boolean playerProof = false;
        boolean echoProof = false;
        for (int i = 0; i < target.size(); i++) {
            String s = target.get(i);
            String hp = HealthGetterShield.lastProofFor(s);
            String pp = PlayerArgGuard.lastProofFor(s);
            String ep = EchoIntercept.lastProofFor(s);
            if (hp != null || pp != null || ep != null) {
                proofSlash = s;
                playerProof = pp != null;
                echoProof = ep != null;
                proof = (hp == null ? "" : hp) + (pp == null ? "" : (hp == null ? "" : "＋") + pp)
                        + (ep == null ? "" : ((hp == null && pp == null) ? "" : "＋") + ep);
                break;
            }
        }
        if (proofSlash == null) {
            PROOF_UNKNOWN.incrementAndGet();
            return;
        }
        int live = LIVE_FOREIGN.size();
        // 通过必须同时满足：本轮重贴确实有回调落库（ok>0）且没有已知存活外来 CFT。
        // 只看旧 proof 不够：若本轮 retransform 空转（ok=0），不能拿旧输出冒充“末位是我们”。
        boolean clean = ok > 0 && live == 0;
        if (clean) {
            PROOF_OK.incrementAndGet();
        } else {
            PROOF_UNKNOWN.incrementAndGet();
        }
        lastNote = "门禁自证=" + (clean ? "通过" : "未定") + "（" + proofSlash.replace('/', '.') + "，ok=" + ok
                + "/" + target.size() + "，未清=" + live + "）";
        long n = PROOF_LOGS.incrementAndGet();
        if (n <= PROOF_LOG_LIMIT) {
            String reason;
            if (clean) {
                reason = "通过（本轮重贴回调落库 ok>0，且无已知外来 CFT 在我方之后）";
            } else if (live > 0) {
                reason = "未定（仍有外来CFT存活：" + sample(LIVE_FOREIGN, 4) + "）";
            } else {
                reason = "未定（本轮重贴 retransform 无回调落库 ok=0，不能用旧输出冒充末位）";
            }
            String line = "[20261224 门禁自证] " + proofSlash.replace('/', '.')
                    + "｜我方输出含 " + proof
                    + "｜重贴 retransform 回调落库=" + ok + "/" + target.size()
                    + "｜外来CFT未清=" + live + "（已摘除累计=" + REMOVED_CFTS.get()
                    + "，已封方法类=" + SEALED_CLASSES.get() + "）"
                    + "｜结论=" + reason;
            if (clean) {
                AgentLog.info(line);
            } else {
                AgentLog.warn(line);
            }
        } else if (n == PROOF_LOG_LIMIT + 1L) {
            AgentLog.info("[20261224 门禁自证] 后续门禁自证明细折叠（计数见 stats：外来CFT防御=…/门禁自证…）");
        }
        // 【玩家参数闸·自证】重贴类带玩家参数闸时单独回显：若未清外来 CFT 或重贴无回调 ⇒ 未定（可能被外来 CFT 重置）。
        if (playerProof && n <= PROOF_LOG_LIMIT) {
            String pl = "[玩家参数闸·自证] " + proofSlash.replace('/', '.')
                    + "｜重贴 retransform 回调落库=" + ok + "/" + target.size()
                    + "｜外来CFT未清=" + live
                    + "｜结论=" + (clean ? "通过（重贴后玩家参数闸仍在，且无已知外来 CFT 覆盖）"
                    : "未定（重贴无回调或仍有外来 CFT，可能已被重置，稍后继续重贴）");
            if (clean) {
                AgentLog.info(pl);
            } else {
                AgentLog.warn(pl);
            }
        }
        // 【回响拦截·自证】重贴类带回响拦截（FML sink/模型兜底/clinit/字段保护）时单独回显，防外来 CFT 重置后静默丢失。
        if (echoProof && n <= PROOF_LOG_LIMIT) {
            String el = "[回响拦截·自证] " + proofSlash.replace('/', '.')
                    + "｜重贴 retransform 回调落库=" + ok + "/" + target.size()
                    + "｜外来CFT未清=" + live
                    + "｜结论=" + (clean ? "通过（重贴后回响拦截仍在，且无已知外来 CFT 覆盖）"
                    : "未定（重贴无回调或仍有外来 CFT，可能已被重置，稍后继续重贴）");
            if (clean) {
                AgentLog.info(el);
            } else {
                AgentLog.warn(el);
            }
        }
    }

    private static String sample(Set<String> set, int max) {
        try {
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (String s : set) {
                if (n >= max) {
                    sb.append(",…");
                    break;
                }
                if (sb.length() > 0) {
                    sb.append('、');
                }
                sb.append(s);
                n++;
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }
}
