package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.HashMap;
import java.util.Map;

/**
 * 【修386 · 红队第十二轮 W38】封印生效校验（封了就一定生效吗？）。
 *
 * <p><b>为什么要它</b>：红队第十二轮解剖发现外部模组有
 * {@code EntityListProtectionTransformer}／{@code FieldAccessTransformer}／{@code ClassProtectedTransformer}
 * ——它会**给自己关心的类插“字段访问拦截/保护壳”**；而我们的整类封印是在**它的类加载那一刻**改写字节。
 * 两者叠加时有两种坏结局：①我们的封印被它的保护壳“包住”而实际没生效；
 * ②它在我们封印后（世界就绪重扫/retransform 时）把自己的类**改回去**。
 * 这两种情况**日志上都看不出来**（我们只打印“已封印”）。
 *
 * <p><b>刀法</b>：①封印时把**改写后字节的哈希**记下来（{@link #record}）；
 * ②之后（世界就绪后）用「挂一个只抓字节、返回 null 的捕获 transformer + retransform」读回
 * **运行期真实字节**，与记录比对：一致 ⇒ 封印仍生效；不一致 ⇒ 告警「封印被撤销/被二次改写」。
 *
 * <p><b>安全</b>：捕获 transformer 永远返回 null（不改字节）；每轮最多复核 3 个类；
 * 全过程 try/catch 吞异常 —— 绝不让校验本身把游戏搞崩（这是修38x 车最容易自伤的地方）。
 */
public final class SealVerify {

    /**
     * 【修417 · 接口杀规避】"只抓字节"的**委托**（故意不实现 {@code ClassFileTransformer}）。
     *
     * <p>由 {@link TransformerProxy} 包装成真正的 transformer（{@code com.sun.proxy.$ProxyN}）——
     * 这样我方类在字节码层面没有"实现了危险接口"的痕迹，躲开外部模组 ForeverTransformer 的接口杀。
     */
    static final class Capture {
        private final String slashName;
        private final Map<String, byte[]> sink;

        Capture(String slashName, Map<String, byte[]> sink) {
            this.slashName = slashName;
            this.sink = sink;
        }

        /** 签名与 {@code ClassFileTransformer#transform} 一致（供代理反射转发）。 */
        public byte[] transform(ClassLoader loader, String cn, Class<?> cbr,
                                ProtectionDomain pd, byte[] buf) {
            try {
                if (slashName.equals(cn) && buf != null) {
                    sink.put(cn, buf);
                }
            } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
            return null; // 抓字节，不改
        }
    }

    private static final Map<String, Integer> SEALED_HASH = new HashMap<String, Integer>();
    /** 【修396-W48×W38】封印时的**体签名**（name+desc → codeLen+首 8 字节 hex），用于"漂移三分类"。 */
    private static final Map<String, java.util.Map<String, String>> SEALED_BODIES =
            new HashMap<String, java.util.Map<String, String>>();
    private static volatile String lastNote = "";
    /** 【修968】回封额度与冷却：漂移就回封，但同一个类最多 3 次 / 间隔 ≥30s（防"封→改→封"互相刷屏）。 */
    /** 【修1050】审查 P1-8：只读抓字节标记。
     *  <p>旧实现"先 retransform（我方 transformer 重新封印）再抓字节"⇒ 抓到的必然是我方输出
     *  ⇒ 恒判"生效"，指标实际是"规则命中率"而不是"封印仍在"。
     *  现在抓字节时置位本标记，{@link BanePipeline#run} 见到就**直接返回 null（不改字节）**，
     *  Capture 拿到的就是运行期真实字节。 */
    private static final ThreadLocal<Boolean> CAPTURE_ONLY = ThreadLocal.withInitial(new java.util.function.Supplier<Boolean>() {
        @Override
        public Boolean get() {
            return Boolean.FALSE;
        }
    });

    static boolean captureOnly() {
        try {
            return Boolean.TRUE.equals(CAPTURE_ONLY.get());
        } catch (Throwable t) {
            return false;
        }
    }

    private static void enterCaptureOnly() {
        CAPTURE_ONLY.set(Boolean.TRUE);
    }

    private static void exitCaptureOnly() {
        CAPTURE_ONLY.set(Boolean.FALSE);
    }

    /** 【修1050】审查 P1-9：轮转游标（旧实现每轮都从表头取前 N 个，几百个类里只有前 3 个被反复核）。 */
    private static volatile int CURSOR = 0;

    private static final int MAX_RESEAL = 3;
    private static final long RESEAL_GAP_MS = 30_000L;
    private static final Map<String, Integer> RESEAL = new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    private static final Map<String, Long> RESEAL_AT = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    /** 【修1095】空转次数（回封执行了、字节却没变）—— 与"额度"分开算。
     *  <p>为什么必须分开：额度是"我们花了多少次机会"，空转是"花了机会但没效果"。
     *  旧实现两者混在一起 ⇒ 12-03 局里 SSUtil 因为被崩溃自愈拉黑导致封印规则不作用，
     *  每次回封都是空转，但每次都在扣额度 ⇒ 12 次后永久放弃回封，整局封印失效。
     *  现在：空转不扣额度，只把冷却按 2 的幂拉长（15s→30s→60s→…→240s 封顶）。 */
    private static final Map<String, Integer> RESEAL_NO_EFFECT_N =
            new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    private static final java.util.concurrent.atomic.AtomicLong RESEALED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1024 A1】回封"空转"（抓不到字节/字节未变）次数：进 A2 自检红项。 */
    private static final java.util.concurrent.atomic.AtomicLong RESEAL_NO_EFFECT =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile int verified;
    private static volatile int revoked;
    private static volatile int rounds;
    /** 【修396】体级漂移（封印被覆盖改写）计数。 */
    private static volatile int bodyDrift;
    /** 【修396】方法名漂移（被二次注入）计数。 */
    private static volatile int nameDrift;
    /** 【修396】仅元数据/常量池漂移（封印主体仍在，降级）。 */
    private static volatile int metaDrift;

    private SealVerify() {
    }

    /** 封印时登记（由 BaneTransformer 在“改写后的字节”出口调用）。 */
    public static void record(String className, byte[] sealed) {
        try {
            if (className == null || sealed == null) {
                return;
            }
            // 【20261225】隐藏类（基类名归一化后）不占同名真类的复核基线；复核只针对真类。
            if (HiddenAccess.inHiddenTransform()) {
                return;
            }
            synchronized (SEALED_HASH) {
                SEALED_HASH.put(className, Integer.valueOf(hash(sealed)));
            }
            // 【修396-W48×W38】同时登记体签名（供漂移三分类）；解析失败/过大则跳过（不判不报）
            try {
                if (sealed.length < 3000000) {
                    synchronized (SEALED_BODIES) {
                        SEALED_BODIES.put(className, InjectSweep.methodBodies(sealed));
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
        } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
    }

    private static int hash(byte[] b) {
        try {
            long h = 1125899906842597L;
            for (int i = 0; i < b.length; i++) {
                h = 31 * h + b[i];
            }
            return (int) (h ^ (h >>> 32));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 复核一审：读回运行期字节，与封印时哈希比对。 */
    public static void verify(Instrumentation inst, int maxPerRound) {
        try {
            if (inst == null) {
                return;
            }
            // 【修1100】★判死后不再每 90 秒烧 8 次全局 STW★
            //   12-03 局实证：18:54 已判死（修1097），但 SealVerify 仍每 ~90s 跑一轮、每轮 8 个类
            //   **各一次** retransformClasses。同一秒服务端 tick=1084ms，紧接着 Can't keep up 4439ms；
            //   而我们的分项 profiler（Prof）只看到 210ms —— 停顿发生在 JVM 安全点里，Java 侧量不到。
            //   判死期只保留 RtHealth 的 5 分钟恢复探测，且每轮只核 1 个类（不抓 8 个）。
            // 【修1101 · 审查 P0-1】有漂移交接时，判死恢复探测从 5 分钟缩到 60 秒：
            //   漂移类正在被对手持续使用，越早发现通道恢复就能越早回封一次。
            if (RtHealth.dead() && !RtHealth.probeAllowed(
                    DriftHandoff.count() > 0 ? 60_000L : RtHealth.DEAD_PROBE_MS)) {
                return;
            }
            int lim0 = RtHealth.dead() ? 1 : maxPerRound;
            java.util.List<String> todo = new java.util.ArrayList<String>();
            // 【修1050】审查 P1-9：轮转抽样（每轮从上次停下的位置继续），不再"永远核前 3 个"
            java.util.List<String> all = new java.util.ArrayList<String>();
            synchronized (SEALED_HASH) {
                all.addAll(SEALED_HASH.keySet());
            }
            int lim = Math.max(1, lim0);
            if (!all.isEmpty()) {
                java.util.Collections.sort(all);
                int start = Math.abs(CURSOR) % all.size();
                for (int i = 0; i < Math.min(lim, all.size()); i++) {
                    todo.add(all.get((start + i) % all.size()));
                }
                CURSOR = (start + todo.size()) % all.size();
            }
            if (todo.isEmpty()) {
                return;
            }
            rounds++;
            int ok = 0;
            int bad = 0;
            for (final String slashName : todo) {
                Class<?> target = null;
                try {
                    for (Class<?> c : inst.getAllLoadedClasses()) {
                        // 【CR85z】跳过我方隔离校验副本：这里挑的是"要 retransform 的真类"，
                        //   副本与真类同名，撞上了就会对副本动手（空转）并记为已处理。
                        if (IsolationCopies.isCopy(c)) {
                            continue;
                        }
                        if (c != null && !c.isArray() && slashName.replace('/', '.').equals(c.getName())) {
                            target = c;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
                if (target == null) {
                    continue; // 还没（再）加载，跳过
                }
                final Map<String, byte[]> got = new HashMap<String, byte[]>();
                // 【修417 · 接口杀规避】抓字节的 transformer 走**动态代理**：本类（及内部类）不再
                //   implements ClassFileTransformer ⇒ 外部模组 ForeverTransformer 的"实现接口即拒载"打不到
                // 【修736】再进一步：优先用隐藏类外壳 —— 否则这段"复核封印"的抓字节器本身会被
                //   外部模组 那类"按实现接口挖空 + retransform 已加载实现类"的手法打哑，复核会静默失真。
                ClassFileTransformer cap = TransformerHeal.build(new Capture(slashName, got));
                // 【修638】统一闸门（见 LoadedIndex.retransformAllowed）
                if (!LoadedIndex.retransformAllowed(target)) {
                    AgentLog.count("retransformBlocked:sealVerify");
                    return;
                }
                boolean added = false;
                try {
                    // 【修1050】审查 P1-8：只读抓取（我方 transformer 这轮不动作）
                    enterCaptureOnly();
                    inst.addTransformer(cap, true);
                    added = true;
                    inst.retransformClasses(target);
                } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            } finally {
                    exitCaptureOnly();
                    if (added) {
                        try {
                            inst.removeTransformer(cap);
                        } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
                    }
                }
                byte[] cur = got.get(slashName);
                if (cur == null) {
                    continue;
                }
                Integer expect = SEALED_HASH.get(slashName);
                if (expect != null && expect.intValue() == hash(cur)) {
                    ok++;
                    verified++;
                    // 【修1100】运行期字节与封印基线一致 ⇒ 这是"通道还活着"的硬证据。
                    //   判死期每 5 分钟只核 1 个类，核中就必须能自动复活；否则一旦对手收手，
                    //   RtHealth 会永远停在判死态，后续封印整局不恢复。
                    if (RtHealth.dead()) {
                        RtHealth.noteOk();
                    }
                } else {
                    bad++;
                    revoked++;
                    lastNote = slashName.replace('/', '.');
                    // 【修396 · W48×W38】整类哈希不等 ⇒ 不再“只会喊失効”，而是**体级定因三分类**：
                    //   ①体级漂移（封印被覆盖改写，如 All-return 把封好的方法体压空/换头）⇒ 判「封印被撤销」+ 撤下待核名单
                    //   ②方法名漂移（多出/少了方法）⇒ 判「被二次注入」
                    //   ③两者都无（只有常量池/附加属性变了）⇒ 判「仅元数据漂移」——封印主体仍生效，**降级**只记账
                    String why = "";
                    try {
                        java.util.Map<String, String> sealedBodies;
                        synchronized (SEALED_BODIES) {
                            sealedBodies = SEALED_BODIES.get(slashName);
                        }
                        java.util.Map<String, String> curBodies = InjectSweep.methodBodies(cur);
                        java.util.List<String> bd = InjectSweep.bodyDiff(sealedBodies, curBodies);
                        // 方法名集合：用体签名的 key 集合比（与封印时同源，避免再解析一次）
                        java.util.List<String> nd = new java.util.ArrayList<String>();
                        if (sealedBodies != null) {
                            for (String k : curBodies.keySet()) {
                                if (k.indexOf('$') < 0 && !sealedBodies.containsKey(k)
                                        && !k.startsWith("<init>") && !k.startsWith("<clinit>")) {
                                    nd.add("+ " + k);
                                }
                            }
                            for (String k : sealedBodies.keySet()) {
                                if (k.indexOf('$') < 0 && !curBodies.containsKey(k)
                                        && !k.startsWith("<init>") && !k.startsWith("<clinit>")) {
                                    nd.add("- " + k);
                                }
                            }
                        }
                        if (!bd.isEmpty()) {
                            bodyDrift++;
                            why = "体级漂移 " + bd;
                        } else if (!nd.isEmpty()) {
                            nameDrift++;
                            why = "方法名漂移 " + nd;
                        } else {
                            metaDrift++;
                            why = "仅元数据/常量池漂移（封印主体仍在）";
                        }
                        // 【修968】★漂移不再只是"撤销待核登记"★
                        //   原来检出体级/名级漂移就把这个类从复核表里删掉 ⇒ 对手 redefine 一次，
                        //   我们就**永远不再管它**（日志只留一句"已撤销待核登记；请查对手 redefine"）。
                        //   实测 11-27 局：Alarm / ManaitaSwordGod / FinalDiamond / InfinitySword 四个类
                        //   就是这样被漂移一次后彻底脱管。现在改成：立刻回封（retransform ⇒ 封印规则再作用一次），
                        //   回封成功后用新字节重建复核基线；回封失败才撤登记并留证。
                        if (!bd.isEmpty() || !nd.isEmpty()) {
                            boolean re = reseal(target, slashName, inst, cur);
                            String skip = re ? "-" : lastSkipReason();
                            why = why + (re ? "｜已回封" : "｜回封未执行（" + skip + "）");
                            if (!re) {
                                // 【修1050】审查 P1-9：回封失败**不再把类从复核表摘掉**。
                                //   旧行为"对手还原 3 次 ⇒ 该类永久脱管"（实测 Alarm/ManaitaSwordGod 等四个类
                                //   就是这样消失的）。现在保留登记、继续轮转复核，只是告警升级 + 记账。
                                AgentLog.warn("[修1050 封印复核] " + slashName.replace('/', '.')
                                        + " 漂移后回封未执行（" + skip + "）⇒ **保留复核登记**继续观察"
                                        + "｜回滚：-Dtb.noSeal=" + slashName.replace('/', '.')
                                        + "（若确认是误封，加此参数本次不再封它）");
                                ActionLedger.record("sealResealExhausted", slashName.replace('/', '.') + "｜" + skip);
                                // 【修1101 · 审查 P0-1】**不再只留着**：交给 mod 行为层（收容/摘除优先）。
                                //   这是"封印失效后仍有后手"的唯一闭环；mod 侧 AgentDriftHandoff 每 5 秒读。
                                DriftHandoff.record(slashName, skip);
                            } else {
                                // 回封成功 ⇒ 撤销交接（已恢复，不再升级处置）
                                DriftHandoff.clear(slashName);
                            }
                        }
                    } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
                    // 【修952】漂移是"主卖点失效"，不能只留 INFO；每类首次升 WARN。
                    if (Integrity.warnOnce("sealDrift:" + slashName)) {
                        AgentLog.warn("[修952 封印漂移] " + slashName.replace('/', '.')
                                + " 运行期字节与封印时**不一致** ⇒ " + why
                                + "｜已撤销待核登记；请查 InjectSweep/对手 redefine");
                    } else {
                        AgentLog.throttled("sealrevoke386:" + slashName,
                                "[修396 封印复核(体级)] " + slashName.replace('/', '.')
                                        + " 运行期字节与封印时**不一致** ⇒ " + why);
                    }
                }
            }
            if (ok > 0 || bad > 0) {
                AgentLog.detail("sealverify", "[修386-W38 封印复核] 第 " + rounds + " 轮：生效 " + ok
                        + " / 失効 " + bad + "（累计生效 " + verified + "，失効 " + revoked + "）");
            }
        } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
    }

    /**
     * 【修968】漂移回封：重新 retransform 一次，让封印规则（sealClasses / structuralTargets / 整类）再作用一次，
     * 然后用**回封后的真实字节**重建复核基线。
     *
     * <p>为什么这样就够：封印不是"写死一份字节"，而是**每次 transform 都按当前规则重算**。
     * 对手 redefine 掉的是"上一次封印的结果"；再喂一遍原始字节进来，规则会重新把它压掉。
     *
     * <p>额度：同一类最多 {@link #MAX_RESEAL} 次、间隔 ≥{@link #RESEAL_GAP_MS}；
     * 用尽后仍会报漂移（只是不再自动回封），避免"封→改→封"把主线程拖死。
     */
    /** 【修1083】优先回封对象：对手点名名单（修1060）或已在册封印的类。 */
    private static boolean isPriorityReseal(String slashName, Class<?> target) {
        try {
            if (SEALED_HASH.containsKey(slashName)) {
                return true;
            }
            OpponentLedger.size(); // 顺手刷新缓存
            String dotted = slashName.replace('/', '.');
            return OpponentLedger.isOpponent(dotted);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1095】上一次跳过回封的具体原因（额度/冷却/闸门/空转退避），供调用方如实打日志。 */
    private static volatile String lastSkip = "-";

    static String lastSkipReason() {
        return lastSkip;
    }

    private static boolean reseal(Class<?> target, String slashName, Instrumentation inst, byte[] drifted) {
        try {
            if (target == null || inst == null) {
                lastSkip = "参数为空";
                return false;
            }
            // 【修1097】通道判死后一律短路：不动作、不扣额度、不烧 STW。
            //   12-03 局实证：运行期 retransform 整局空转（6 类"字节相同" + CFLH 无响应 ×4），
            //   而每次"回封"仍在付一次 retransform 的停顿。判死后只由 JvmtiProbe 每 5 分钟探一次恢复。
            if (RtHealth.dead()) {
                lastSkip = "运行期通道已判死（修1097：回封不生效，仅保留 5 分钟恢复探测）";
                return false;
            }
            if (!LoadedIndex.retransformAllowed(target)) {
                lastSkip = "闸门拒绝（类加载器/父类不可解析）";
                return false;
            }
            // 【修1083】对手点名类回封额度放宽：12-02 局实锤——SSUtil 被对手 redefine 反复洗白，
            //   3 次额度耗尽后永久放弃回封（"保留登记"但不再回封）⇒ 封印整局失效。
            //   点名对手（修1060 名单/整类封印在册）是活跃对抗目标，值得花额度：12 次 / 15s 冷却。
            boolean priority = isPriorityReseal(slashName, target);
            int quota = priority ? 12 : MAX_RESEAL;
            long gap = priority ? 15_000L : RESEAL_GAP_MS;
            // 【修1095】空转退避：连续空转 n 次 ⇒ 冷却 ×2^n（封顶 16 倍 = 240s）。
            //   为什么要退避：空转说明"规则没命中"（多半是被崩溃自愈拉黑/或被对手抢先 redefine），
            //   每 15s 白烧一次 retransform 只是拖慢主线程，不如把间隔拉开、等下一轮复核再看。
            Integer neN = RESEAL_NO_EFFECT_N.get(slashName);
            int ne = neN == null ? 0 : neN.intValue();
            if (ne > 0) {
                long mul = 1L << Math.min(4, ne);
                gap = gap * mul;
            }
            Integer n = RESEAL.get(slashName);
            int cnt = n == null ? 0 : n.intValue();
            if (cnt >= quota) {
                lastSkip = "额度用尽（已回封 " + cnt + "/" + quota + " 次）";
                return false;
            }
            long now = System.currentTimeMillis();
            Long at = RESEAL_AT.get(slashName);
            if (at != null && now - at.longValue() < gap) {
                lastSkip = "冷却中（还需 " + ((gap - (now - at.longValue())) / 1000L) + "s"
                        + (ne > 0 ? "，空转退避×" + (1L << Math.min(4, ne)) : "") + "）";
                return false;
            }
            RESEAL_AT.put(slashName, Long.valueOf(now));
            // ① 回封：不带 Capture ⇒ 我方 transformer 正常跑，按规则重写字节
            // 【本轮修复】本次 retransform 是 SealVerify 主动回封，必须绕开重封节流：
            //   旧版被 SealGate.allowReseal 跳过（日志“重封节流 skip reseal”）后，抓到的字节==漂移字节，
            //   又被误判成“回封空转/封印规则未重新作用”，于是把类写进漂移交接名单、回封退避越拉越长。
            SealGate.beginForcedReseal();
            try {
                inst.retransformClasses(target);
            } finally {
                SealGate.endForcedReseal();
            }
            // ② 重抓真实字节，重建基线（否则下一轮必然又报"漂移"）
            Map<String, byte[]> got = new HashMap<String, byte[]>();
            ClassFileTransformer cap = TransformerHeal.build(new Capture(slashName, got));
            try {
                inst.addTransformer(cap, true);   // 注意：这个重载返回 void（不是 boolean）
            } catch (Throwable t) {
                // 回封本身已经成功，只是没能重建基线：仍然返回 true 并计额度，让调用方保留登记继续观察
                RESEAL.put(slashName, Integer.valueOf(cnt + 1));
                lastSkip = "-";
                AgentLog.warn("[修968 漂移回封] 抓字节器挂载失败（基线未重建）：" + slashName.replace('/', '.')
                        + " ← " + t);
                return true;
            }
            try {
                inst.retransformClasses(target);
            } catch (Throwable ignored) {
                /* 允许：抓不到就当基线未重建 */
            } finally {
                try {
                    inst.removeTransformer(cap);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            byte[] fresh = got.get(slashName);
            // 【修1024 A1】回封必须**自证生效**：抓不到回封后的字节，或回封后字节与漂移字节完全相同
            //   ⇒ 说明这次 reseal 根本没让封印重新作用（transform 没回调/规则没命中）。旧实现照样
            //   打"已重新封印并重建基线"=假绿；现在这两种都返回 false，让调用方撤登记并留证。
            if (fresh == null) {
                RESEAL_NO_EFFECT.incrementAndGet();
                RESEAL_NO_EFFECT_N.put(slashName, Integer.valueOf(ne + 1));
                lastSkip = "空转（回封后抓不到字节，第 " + (ne + 1) + " 次）";
                AgentLog.warn("[修1024 回封空转] " + slashName.replace('/', '.')
                        + " 回封后抓不到运行期字节（transform 未回调？）⇒ **不算回封成功**"
                        + "｜不扣额度，冷却拉长到 " + (gap * 2L / 1000L) + "s");
                ActionLedger.record("resealNoCapture", slashName);
                RtHealth.noteNoop("抓不到回封字节:" + slashName.replace('/', '.'));
                return false;
            }
            if (drifted != null && hash(fresh) == hash(drifted)) {
                RESEAL_NO_EFFECT.incrementAndGet();
                RESEAL_NO_EFFECT_N.put(slashName, Integer.valueOf(ne + 1));
                lastSkip = "空转（回封后字节与漂移字节相同，第 " + (ne + 1) + " 次）";
                AgentLog.warn("[修1024 回封空转] " + slashName.replace('/', '.')
                        + " 回封后字节与漂移字节**相同**（封印规则未重新作用）⇒ **不算回封成功**"
                        + "｜不扣额度，冷却拉长到 " + (gap * 2L / 1000L) + "s"
                        + "｜排查方向：该类是否在「不再封印」名单（崩溃自愈）或被动过手");
                ActionLedger.record("resealNoEffect", slashName);
                // 【修1103】"确实执行了 reseal 但字节没变"是硬证据（transform 回调了但规则没命中）
                RtHealth.noteNoop("回封字节相同:" + slashName.replace('/', '.'), true);
                return false;
            }
            // 【修1095】只有"字节确实变了"才计额度 —— 空转白烧机会是 12-03 局封印失效的直接原因。
            RESEAL.put(slashName, Integer.valueOf(cnt + 1));
            RESEAL_NO_EFFECT_N.remove(slashName);
            lastSkip = "-";
            if (fresh != null) {
                synchronized (SEALED_HASH) {
                    SEALED_HASH.put(slashName, Integer.valueOf(hash(fresh)));
                }
                try {
                    java.util.Map<String, String> bodies = InjectSweep.methodBodies(fresh);
                    synchronized (SEALED_BODIES) {
                        SEALED_BODIES.put(slashName, bodies);
                    }
                } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
            }
            try {
                inst.removeTransformer(cap);
            } catch (Throwable ignored) {
                /* 允许：封印复核是旁路，单步失败不得把复核本身变成崩溃源 */
            }
            RESEALED.incrementAndGet();
            RtHealth.noteOk();
            AgentLog.warn("[修968 漂移回封] " + slashName.replace('/', '.')
                    + " ⇒ 已重新封印并重建基线（第 " + (cnt + 1) + "/" + MAX_RESEAL + " 次）");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 摘要行（供 agent 统计/台账）。 */
    /** 【修1024 A1】回封空转次数（自检/诊断用）。 */
    public static long resealNoEffect() {
        return RESEAL_NO_EFFECT.get();
    }

    public static String summaryLine() {
        try {
            synchronized (SEALED_HASH) {
                if (SEALED_HASH.isEmpty()) {
                    return "sealVerify=无封印可核";
                }
            }
            if (revoked == 0) {
                return "sealVerify=生效" + verified + "/失効0（登记" + SEALED_HASH.size() + "）";
            }
            return "sealVerify=⚠失効" + revoked + "（体漂移" + bodyDrift + "/名漂移" + nameDrift
                    + "/仅元数据" + metaDrift + "，最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "sealVerify=?";
        }
    }
}