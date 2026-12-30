package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;

/**
 * 【修274】运行期注入巡检 + retransform 自愈（攻防推演遗留③：运行期注入不防）。
 *
 * <p>定因实锤（修274 分析外部模组 jar）：{@code com.example.othermod.core.transformer.GameAfterRendererTransformer}
 * 经 {@code ASMUtil.addMethod(…, "callGetFov", "(Lnet/minecraft/client/Camera;FZ)D", …)} 对
 * {@code net.minecraft.client.renderer.GameRenderer} 做 <b>addMethod 型万能注入</b>（注入体挂自家
 * {@code GameRendererHooks.afterRenderLevel}，还 GameRenderer.getFov 伪装原版）；同族
 * {@code JavassistOperationTransformer} 亦用 addMethod。InventoryGuard.m_172993_ 即此型产物
 * （装机 jar ground truth 零命中 = 运行期生成，callGetFov 家族第三次现身）。
 *
 * <p>检测判据（结构性、零名单）：「已加载类的运行期字节」方法名集合 与「干净基线字节」方法名集合的
 * <b>diff</b> —— 干净 jar 里没有、运行期却多出来的方法 = 注入方法。Mixin 合法生成名（handler$…$…、
 * accessor$…、lambda$…）都含 {@code $}，一律排除 ⇒ 不误伤；专抓无 $ 的注入名（callGetFov /
 * m_数字_ / func_数字_ 或任意陌生名）。
 *
 * <p>自愈路径（复用既有实证防线，零重复逻辑）：对嫌疑类发起 <b>不带 self 标记</b> 的 retransform
 * ⇒ JVM 喂当前字节进我方 transform()（classBeingRedefined != null）⇒ 走既有闸：
 * ① 我方 com/terminalbane/ 类 → 修272/273 铁壁（fetchOurJarBytes 干净字节覆盖 / 失败路径双兜底）；
 * ② 其余类 → 修110 restoreClasses 闸：字节 ≠ 基线 ⇒ 直接 return baseline（顶回干净字节）。
 *
 * <p>干净基线三来源（按序）：① agent jar 自身类（Integrity.agentBaseline）② 本 transformer 首载期
 * 缓存的 BASELINE（BaneTransformer，包级可见）③ 类资源原始字节 getResourceAsStream（ModLauncher
 * 的 TransformingClassLoader 返回未转换 jar 字节 = 干净）。基线取不到 ⇒ 不判不报（宁漏勿错）。
 *
 * <p>已知边界（诚实）：@Overwrite 型注入只改方法体、不加新方法名 ⇒ 方法名 diff 抓不到
 *（那是修220 OverwriteSeal 的线）；纯 Mixin @Inject（handler$ 命名）由修51 mixinGuard 线处理。
 * 本刀专打 <b>addMethod 型注入</b>（= 实锤凶手家族）。
 */
public final class InjectSweep {
    /** 【修437】"等长同形"（只有全量 hash 变）的次数：判 ASM round-trip，不自愈、只记账。 */
    public static final java.util.concurrent.atomic.AtomicLong ROUNDTRIP =
            new java.util.concurrent.atomic.AtomicLong();


    /** 本局巡检轮数。 */
    public static volatile long rounds;
    /** 已对比过的类数。 */
    public static volatile int swept;
    /** 判出「运行期注入」的嫌疑类数。 */
    public static volatile int suspects;
    /** 已发起自愈重转换的类次。 */
    public static volatile int healed;

    /** 最近一轮结果文本（stats / 体检用）。 */
    public static volatile String last = "尚未巡检";

    private static volatile boolean started;

    private InjectSweep() {
    }

    /** 统计一行（供 stats 文件 / 体检）。 */
    public static String summaryLine() {
        String extra = "";
        try {
            if (ALLRETURN_HITS > 0L) {
                extra = "｜★W57全返回命中 " + ALLRETURN_HITS + " 方法（最近：" + ALLRETURN_LAST + "）";
            } else if (!NO_FIGHT.isEmpty()) {
                extra = "｜停止拉锯 " + NO_FIGHT.size() + " 类";
            }
            if (SAME_AS_JAR > 0L) {
                extra = extra + "｜jar原样屏闭" + SAME_AS_JAR + " 类";
            }
            if (AR_UNSURE > 0L) {
                extra = extra + "｜存疑未判" + AR_UNSURE + " 类（jar 原文不可读）";
            }
            // 【修411】把“对手注入者指纹”的累计结果并进同一行
            extra = extra + InjectorFingerprint.summaryLine();
            // 【修412】循环哨兵的 bail 次数（= 救回来的"我方自冻结"次数）
            extra = extra + LoopSentinel.summaryLine();
            // 【修414】闭环：已为多少冻结嫌疑类装上回边探针
            extra = extra + FreezeLink.summaryLine();
            if (skippedOurs > 0L) {
                extra = extra + "｜我方插桩跳过" + skippedOurs + " 类";
            }
        } catch (Throwable ignored) {
        }
        return "[修274 注入巡检] " + rounds + " 轮｜对比 " + swept + " 类｜嫌疑 " + suspects
                + "｜自愈 " + healed + extra + "｜" + last;
    }

    /** 启动周期巡检线程（修213 startNativeAudit 同型先例）。 */
    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (inst == null || started) {
            return;
        }
        started = true;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    // 【修399】先设 TCCL：否则 Forge 事件系统会用 App loader 解析事件类 ⇒ 污染 eventbus ⇒ 启动崩
                    TBAgent.applyGameContextLoader();
                    boolean first = true;
                    while (true) {
                        try {
                            long iv = (cfg == null || cfg.injectSweepIntervalMs <= 0L)
                                    ? 30000L : cfg.injectSweepIntervalMs;
                            Thread.sleep(first ? 45000L : iv); // 首轮 45s：等游戏就绪后再扫，避启动期噪音
                            if (cfg != null && !cfg.injectSweep) {
                                continue;
                            }
                            pass(inst, !first); // 首轮全量留证，其后只报嫌疑
                            first = false;
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "tb-inject-sweep");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修274 注入巡检] 已启动：每 " + (cfg == null ? 30000L : cfg.injectSweepIntervalMs)
                    + "ms 对比「运行期字节 vs 干净基线」方法名 diff，命中即 retransform 自愈");
        } catch (Throwable t) {
            AgentLog.warn("[修274 注入巡检] 启动失败：" + t);
        }
    }

    /**
     * 一轮巡检（可被心跳等直接调用）。
     *
     * @param quiet true=只报嫌疑与汇总（心跳/后续轮）；false=首轮全量留证
     */
    public static void pass(Instrumentation inst, boolean quiet) {
        if (inst == null) {
            return;
        }
        rounds++;
        int cmp = 0;
        int hit = 0;
        // 【修404】★性能修复★：worldReady() 内部会遍历 getAllLoadedClasses()；原来它被放在**每类循环内**调用
        //   ⇒ O(N²)（实机 1500~6000 类 ⇒ 每 30 秒数百万次遍历）= 本局 FPS 掉到 1 的直接原因之一。
        //   现在每轮只算一次。
        final boolean canHeal = worldReady(inst);
        if (!canHeal) {
            skippedNotReady++;
        }
        try {
            Class<?>[] all = inst.getAllLoadedClasses();
            // 【修420 · 缺口修复】分批扫描：原来每轮遍历全部类（1500~6000 个 ⇒ 周期性卡顿）。
            //   现在每轮只扫 1/3（轮转游标 batchCursor），带基线的嫌疑类照样会在 3 轮内被看到。
            int total = all.length;
            int chunk = Math.max(1, total / 3);
            int from = (int) (batchCursor % Math.max(1, total));
            int to = Math.min(total, from + chunk);
            batchCursor = to >= total ? 0L : to;
            // 【修412】巡检主循环也上哨兵（防"某坏类把单次巡检撑爆"⇒我方自冻结）
            LoopSentinel.arm("InjectSweep.pass");
            for (int i = from; i < to; i++) {
                if (LoopSentinel.guard("InjectSweep.pass")) {
                    break;
                }
                Class<?> c = all[i];
                try {
                    if (c == null || c.isArray() || c.isPrimitive()) {
                        continue;
                    }
                    if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本不是"真类"，巡检基线比不了
                        continue;
                    }
                    String dot = c.getName();
                    if (dot == null) {
                        continue;
                    }
                    // 【修419】我方插过探针的类：体级 diff 必然"有差异"（那是我们自己的探针），
                    //   不判、不自愈（否则会把探针顶掉，来回对拉）。只计数。
                    if (LoopWeaver.isWoven(dot)) {
                        skippedOurs++;
                        continue;
                    }
                    // 内部/匿名/lambda/Mixin 生成类（类名含 $）不判（宁漏勿错）；
                    // 我方 agent 自身走铁壁/integrity 线，这里不重复报。
                    if (dot.indexOf('$') >= 0 || dot.startsWith("com.terminalbane.agent.")) {
                        continue;
                    }
                    String slash = dot.replace('.', '/');
                    // 【修399】★禁碰 Forge 基础设施★：对 net/minecraftforge/** 做 retransform 会让
                    //   eventbus 重建事件 handler，非 modloading 时机下必抛「building event handler」/CNFE
                    //   ⇒ 污染 eventbus 缓存 ⇒ **整个 mod 加载失败**（13:17 启动崩的直接链）。
                    if (slash.startsWith("net/minecraftforge/") || slash.startsWith("cpw/mods/")) {
                        InjectSweep.skippedForge++;
                        continue;
                    }
                    // 【修400】★只对第三方类做 diff★（本次启动崩的直接修复）：
                    //   原版类会被 Mixin/Forge 合法变换（方法名不变、方法体微改）⇒ 体级 diff 会把
                    //   EntityType/ServerLevel/Level/LivingEntity/Entity 等全判成“方法体被改”，
                    //   进而对**原版类**发起 retransform 自愈风暴 ⇒ 在 tb-inject-sweep 线程上触发
                    //   Forge eventbus 用 App loader 解析事件类 ⇒ 污染缓存 ⇒ MOD LOADING FAILED（实机两崩）。
                    if (!isThirdParty(dot)) {
                        InjectSweep.skippedVanilla++;
                        continue;
                    }
                    // 【修400】世界就绪前**不做自愈型 retransform**（启动期 retransform 是危险操作：
                    //   Forge/ModLauncher 的 transformer 会在我们这个线程上下文里重建事件 handler）。
                    // 【修404】canHeal 已在 pass() 开头按**每轮一次**算好（原来在这里按类调用 ⇒ O(N²)）
                    byte[] cur = resourceBytes(c, slash, true);
                    // 【修406】★去假信号（W50 元纪律的直接应用）★：如果“运行期/资源字节”与
                    //   **jar 内同名字节一致** ⇒ 该类跑的就是 jar 原样 ⇒ **绝不是攻击**（连基线不同源都免谈）。
                    //   实机教训（世界124/126）：超级史蒂夫的 jar **本身就带压平方法**（SSModParticles.registerParticleFactories
                    //   在 jar 里就是 len=1），而我们的“首载缓存基线”取到的是“被它自己 transformer 撑开后”的版本
                    //   ⇒ 于是 W57 把 jar 原样误报成“全返回命中”，台账里 6 条里 6 条都是假信号。
                    try {
                        byte[] jb = jarBytes(c, slash);
                        if (jb != null && cur != null && hashOf(jb) == hashOf(cur)) {
                            SAME_AS_JAR++;
                            continue; // jar 原样：不判被改、不判全返回
                        }
                    } catch (Throwable ignored) {
                    }
                    byte[] base = baseline(c, dot, slash);
                    if (cur == null || base == null || cur == base) {
                        continue;
                    }
                    java.util.Set<String> nCur = methodNames(cur);
                    java.util.Set<String> nBase = methodNames(base);
                    if (nCur == null || nBase == null || nCur.isEmpty()) {
                        continue;
                    }
                    cmp++;
                    java.util.List<String> diff = new java.util.ArrayList<String>();
                    for (String n : nCur) {
                        // 含 $ 的名字 = Mixin/lambda 合法生成，排除；只留无 $ 陌生名（callGetFov / m_数字_ 型）
                        if (n != null && n.indexOf('$') < 0 && !nBase.contains(n) && !"<init>".equals(n)
                                && !"<clinit>".equals(n)) {
                            diff.add(n);
                        }
                    }
                    if (diff.isEmpty()) {
                        // 【修395-W48】方法名没变 ⇒ 再比**方法体签名**（治 All-return：只改方法体、不增名）
                        java.util.Map<String, String> mb = methodBodies(base);
                        java.util.Map<String, String> mc = methodBodies(cur);
                        java.util.List<String> bodyChanged = bodyDiff(mb, mc);
                        if (bodyChanged.isEmpty()) {
                            DRIFT.remove(dot); // 【修401】体签名一致 ⇒ 漂移连续计数归零
                            continue;
                        }
                        // 【修401 · W57】先判「全返回指纹」（实体清除器的 AllReturn，实测把类压成 len=1/2）
                        int arHit = 0;
                        String arNote = "";
                        try {
                            for (java.util.Map.Entry<String, String> en2 : mc.entrySet()) {
                                String bv = mb.get(en2.getKey());
                                if (bv == null) {
                                    continue;
                                }
                                String shape = AllReturnShape.hit(en2.getValue(), bv);
                                if (shape != null) {
                                    arHit++;
                                    if (arNote.isEmpty()) {
                                        arNote = en2.getKey() + "（" + shape + "）";
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        // 【修422】★不确定即不定罪★：jar 原文读不到时（CodeSource 非文件且索引也没命中），
                        //   我们无法区分「jar 自带压平」与「运行期被压平」⇒ 只记账、**不写攻击台账、不打 WARN**。
                        if (arHit > 0 && jarBytes(c, slash) == null) {
                            AR_UNSURE++;
                            continue;
                        }
                        if (arHit > 0) {
                            noteAllReturn(dot, arHit, arNote);
                            ALLRETURN_HITS += arHit;
                            ALLRETURN_LAST = dot + "#" + arNote;
                            AgentLog.warn("[修401 W57全返回指纹] " + dot + " 有 " + arHit
                                    + " 个方法被压成 1~2 字节 return（首例：" + arNote
                                    + "）⇒ 判「全返回（All-Return）攻击」：对手用字节码把方法体整体换成默认 return");
                        }
                        // 【修401】稳定漂移门控 + 停止拉锯（不与“有自己 transformer 的第三方类”反复打架）
                        //   例外：**全返回指纹命中 = 明确攻击签名 ⇒ 立刻自愈**（但仍不与 NO_FIGHT 类拉锯）
                        // 【修436】对练靶豁免：只审计、不自愈
                        if (DrillTargets.isDrill(dot)) {
                            DrillTargets.note(dot);
                            suspects++;
                            continue;
                        }
                        // 【修437 · 现场定因】性质分级：**只改 h、len 与 o= 都没变** ⇒ 等长同形
                        //   （常量池/属性层差异，典型是别人做 ASM round-trip 重写整个类，而不是"压成早返回"）。
                        //   这种差异"顶回它"几乎没有安全收益，却要付一次 retransform（deopt）⇒ 只记账、不自愈。
                        //   注：真正的攻击签名（全返回/清空/早返回）必然改 **len 或 o=（前 2 字节 opcode）**，走下面的强信号路径。
                        if (arHit == 0 && shapeOnlyDrift(mb, mc)) {
                            try {
                                ROUNDTRIP.incrementAndGet();
                                AgentLog.throttled("roundtrip437:" + dot,
                                        "[修437 round-trip] " + dot
                                                + " 仅常量池/属性层差异（len/o 未变）⇒ 不自愈（省一次 retransform）；累计 "
                                                + ROUNDTRIP.get());
                            } catch (Throwable ignored) {
                            }
                            DRIFT.remove(dot);
                            continue;
                        }
                        boolean urgent = arHit > 0;
                        if (urgent) {
                            if (NO_FIGHT.contains(dot)) {
                                suspects++;
                                continue;
                            }
                        } else if (!allowFight(dot)) {
                            suspects++;
                            continue;
                        }
                        hit++;
                        suspects++;
                        if (!canHeal) {
                            continue; // 【修400】就绪前不自愈、不刷屏（只计入 suspects）
                        }
                        AgentLog.warn("[修395-W48 体级diff] " + dot + " 方法体被改 " + bodyChanged
                                + "（方法名未变 ⇒ 老判据盲区；All-return/entityeraser allReturnLevel 同族）"
                                + " → 发起重转换自愈（走铁壁/基线顶回）");
                        if (canHeal) {
                            // 【修436】拉锯闸：同类退避 / 预算已满 ⇒ 本次不自愈
                            if (ChurnGuard.allow(dot)) {
                                healed += heal(inst, c);
                            }
                        }
                        continue;
                    }
                    hit++;
                    suspects++;
                    if (!canHeal) {
                        continue; // 【修400】就绪前只统计不自愈
                    }
                    // 【修436】拉锯闸：同类退避 / 预算已满 ⇒ 本次不自愈
                    if (!ChurnGuard.allow(dot)) {
                        continue;
                    }
                    AgentLog.warn("[修274 自愈] " + dot + " 运行期多出方法 " + diff
                            + "（干净基线没有 = addMethod 型运行期注入，callGetFov/m_172993_ 同族）→ 发起重转换自愈（走铁壁/基线顶回）");
                    healed += heal(inst, c);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            AgentLog.warn("[修274 注入巡检] 巡检异常：" + t);
        }
        swept += cmp;
        last = "对比 " + cmp + " 类，嫌疑 " + hit + " 个";
        try {
            // 【修411 · 取长补短】顺带跑一次「对手注入者指纹」巡检（内部自带 5 分钟节流 + 每类只算一次）
            InjectorFingerprint.sweepOnce(inst);
        } catch (Throwable ignored) {
        }
        try {
            // 【修414 闭环中段】读 mod 的冻结嫌疑台账 ⇒ 给嫌疑类装回边探针（内部 20s 节流）
            FreezeLink.poll(inst);
        } catch (Throwable ignored) {
        }
        if (!quiet) {
            AgentLog.info("[修274 注入巡检] 首轮完成：" + last + "（基线取不到的类不判，宁漏勿错）");
        }
    }

    static long skippedForge;
    /** 【修419】因“我方插桩”而跳过的类数（避免自打自）。 */
    static long skippedOurs;
    /** 【修420】分批扫描游标（每轮只扫 1/3 类）。 */
    private static long batchCursor;
    /** 【修401 · W57】全返回指纹命中方法数 / 最近命中。 */
    static long ALLRETURN_HITS;
    static volatile String ALLRETURN_LAST = "";
    /** 【修401】漂移连续轮数（同一类连续几轮漂移才算“真”） / 已自愈过一次的类 / 停止自愈（避免拉锯）。 */
    private static final java.util.Map<String, Integer> DRIFT =
            new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    private static final java.util.Set<String> HEALED_ONCE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> NO_FIGHT = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 【修401】要不要对这个类的漂移“开战（自愈）”。
     *
     * <p>背景（本局实测）：`com.example.othermod.*` 等第三方类**自带 transformer/自安装流程**，
     * 我方每轮看它“与基线不同”就 retransform 顶回 ⇒ 它下轮又改 ⇒ **拉锯（嫌疑≈自愈 80/80）**，
     * 白耗 CPU 且可能与对手 transformer 打架。
     * 新口径：①**连续 2 轮**都漂移才第一次自愈；②**自愈过一次后再次漂移** ⇒ 判“对方自有变换/反复漂移”
     * ⇒ 加入 {@code NO_FIGHT}，**以后只记账不再自愈**（宁漏勿战）。
     */
    private static boolean allowFight(String dot) {
        try {
            if (NO_FIGHT.contains(dot)) {
                return false;
            }
            int streak = DRIFT.merge(dot, Integer.valueOf(1), (a, b) -> Integer.valueOf(a + b)).intValue();
            if (STREAK_REQUIRED > 1 && streak < STREAK_REQUIRED && !HEALED_ONCE.contains(dot)) {
                return false;
            }
            if (HEALED_ONCE.contains(dot) && streak >= 2) {
                NO_FIGHT.add(dot);
                AgentLog.warn("[修401 停止拉锯] " + dot + " 反复漂移（已自愈过又变）⇒ 判“对方自有变换/反复注入”："
                        + "以后只记账不再自愈（避免与对手 transformer 拉锯）");
                return false;
            }
            HEALED_ONCE.add(dot);
            DRIFT.put(dot, Integer.valueOf(0));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修402】把「全返回」命中**写入台账文件**（供 mod 审计页与离线复核）：
     * {@code /storage/emulated/0/FCL/terminalbane-allreturn-hits.log}，格式：
     * {@code 时间 | 类 | 命中方法数 | 首例方法（档位）}。
     * <p>同名类+同一首例只写一次（避免每轮刷屏）。
     */
    private static void noteAllReturn(String dot, int hits, String note) {
        try {
            String key = dot + "#" + note;
            if (!ALLRETURN_LEDGER.add(key)) {
                return;
            }
            String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss").format(new java.util.Date())
                    + " | " + dot + " | " + hits + " 方法 | " + note;
            synchronized (ALLRETURN_LOCK) {
                java.io.FileWriter fw = new java.io.FileWriter(ALLRETURN_LEDGER_PATH, true);
                try {
                    fw.write(line + "\n");
                } finally {
                    fw.close();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修402】台账路径与去重集合。 */
    static final String ALLRETURN_LEDGER_PATH = "/storage/emulated/0/FCL/terminalbane-allreturn-hits.log";
    private static final Object ALLRETURN_LOCK = new Object();
    private static final java.util.Set<String> ALLRETURN_LEDGER =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【修401】连续几轮漂移才允许第一次自愈。 */
    private static final int STREAK_REQUIRED = 2;
    /** 【修400】因“原版/框架/JDK 类不做 diff”而跳过的类数。 */
    static long skippedVanilla;
    /** 【修400】因“世界未就绪”而推迟自愈的类数。 */
    static long skippedNotReady;

    /** 【修406】与 jar 字节相同时跳过的类数（假信号屏闭计数，进统计便于自证）。 */
    static long SAME_AS_JAR;
    /** 【修422】jar 原文不可读 ⇒ 存疑未判的「全返回」候选数（只记账，不定罪）。 */
    static long AR_UNSURE;

    /** 【修406】与 {@code ByteSelfProof} 同源的字节哈希（长度+FNV 类）。 */
    private static long hashOf(byte[] b) {
        try {
            long h = 1125899906842597L;
            for (int i = 0; i < b.length; i++) {
                h = h * 31 + b[i];
            }
            return (h << 16) ^ b.length;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 【修401】从 codeSource 的 jar 里直读同名 class（绕开资源层；UFS/union 路径读不到就返回 null）。 */
    /**
     * 【修422】假信号真因修复：FCL/ModLauncher 下不少第三方类的 CodeSource 位置不是常规文件
     * （虚拟/union 路径或为 null）⇒ 旧 jarBytes 直接返回 null ⇒ 修406 的「jar 同源屏闭」被绕过
     * ⇒ W57 又把「jar 自带压平」误报成全返回攻击。现在加回退索引。
     */
    private static volatile java.util.Map<String, java.io.File> ENTRY_INDEX = null;

    private static java.util.Map<String, java.io.File> entryIndex() {
        java.util.Map<String, java.io.File> m = ENTRY_INDEX;
        if (m != null) {
            return m;
        }
        synchronized (InjectSweep.class) {
            if (ENTRY_INDEX != null) {
                return ENTRY_INDEX;
            }
            java.util.Map<String, java.io.File> idx = new java.util.HashMap<String, java.io.File>();
            java.util.List<java.io.File> dirs = new java.util.ArrayList<java.io.File>();
            dirs.add(new java.io.File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods"));
            dirs.add(new java.io.File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/libraries"));
            dirs.add(new java.io.File("/storage/emulated/0/FCL"));
            for (java.io.File d : dirs) {
                java.io.File[] fs = d.listFiles();
                if (fs == null) {
                    continue;
                }
                for (java.io.File f : fs) {
                    if (f == null || !f.isFile() || !f.getName().endsWith(".jar")) {
                        continue;
                    }
                    try {
                        java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f);
                        try {
                            java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                            int guard = 0;
                            while (en.hasMoreElements() && guard++ < 200000) {
                                String n = en.nextElement().getName();
                                if (n != null && n.endsWith(".class") && !idx.containsKey(n)) {
                                    idx.put(n, f);
                                }
                            }
                        } finally {
                            zf.close();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            ENTRY_INDEX = idx;
            AgentLog.detail("sweep-jaridx", "[修422] jar 条目索引已建：" + idx.size() + " 条");
            return idx;
        }
    }

    private static byte[] jarBytesByIndex(String slash) {
        try {
            java.io.File f = entryIndex().get(slash + ".class");
            if (f == null) {
                return null;
            }
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f);
            try {
                java.util.zip.ZipEntry e = zf.getEntry(slash + ".class");
                if (e == null) {
                    return null;
                }
                java.io.InputStream in = zf.getInputStream(e);
                try {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    byte[] b = bos.toByteArray();
                    return b.length > 8 ? b : null;
                } finally {
                    in.close();
                }
            } finally {
                zf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] jarBytes(Class<?> c, String slash) {
        byte[] b = jarBytesDirect(c, slash);
        if (b != null) {
            return b;
        }
        return jarBytesByIndex(slash);
    }

    private static byte[] jarBytesDirect(Class<?> c, String slash) {
        try {
            java.security.ProtectionDomain pd = c.getProtectionDomain();
            if (pd == null || pd.getCodeSource() == null || pd.getCodeSource().getLocation() == null) {
                return null;
            }
            java.io.File f = new java.io.File(pd.getCodeSource().getLocation().toURI());
            if (!f.isFile()) {
                return null;
            }
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f);
            try {
                java.util.zip.ZipEntry e = zf.getEntry(slash + ".class");
                if (e == null) {
                    return null;
                }
                java.io.InputStream in = zf.getInputStream(e);
                try {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    byte[] b = bos.toByteArray();
                    return b.length > 8 ? b : null;
                } finally {
                    in.close();
                }
            } finally {
                zf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【修400】只对第三方类做 diff（原版/框架/JDK/我方一律不碰；Mixin 合法变换不算篡改）。 */
    private static boolean isThirdParty(String dot) {
        return !(dot.startsWith("net.minecraft.") || dot.startsWith("net.minecraftforge.")
                || dot.startsWith("cpw.mods.") || dot.startsWith("com.terminalbane.")
                || dot.startsWith("java.") || dot.startsWith("javax.")
                || dot.startsWith("jdk.") || dot.startsWith("sun.")
                || dot.startsWith("org.spongepowered.") || dot.startsWith("org.openjdk.")
                || dot.startsWith("org.lwjgl.") || dot.startsWith("com.mojang.")
                || dot.startsWith("io.netty.") || dot.startsWith("it.unimi."));
    }

    /** 【修400】世界是否已就绪（判据同 LateSweep：已加载类里出现世界类；不触发类加载）。 */
    private static boolean worldReady(Instrumentation in) {
        try {
            Class<?>[] all = in.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null) {
                    continue;
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】
                    continue;
                }
                String n = c.getName();
                if ("net.minecraft.server.level.ServerLevel".equals(n)
                        || "net.minecraft.client.multiplayer.ClientLevel".equals(n)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 自愈：发起 retransform（**不带** self 标记 ⇒ restoreClasses 闸会顶回基线；我方类走铁壁块）。 */
    private static int heal(Instrumentation inst, Class<?> c) {
        // 【修399】双保险：Forge 基础设施类一律不 retransform（见 pass() 里的说明）
        try {
            String slash = c.getName().replace('.', '/');
            if (slash.startsWith("net/minecraftforge/") || slash.startsWith("cpw/mods/")) {
                skippedForge++;
                return 0;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (!inst.isRetransformClassesSupported()) {
                AgentLog.warn("[修274 自愈] 本 JVM 不支持 retransform，无法自愈：" + c.getName());
                return 0;
            }
            // 【修638】统一闸门（见 LoadedIndex.retransformAllowed）
            if (!LoadedIndex.retransformAllowed(c)) {
                AgentLog.count("retransformBlocked:injectSweep");
                return 0;
            }
            inst.retransformClasses(c);
            return 1;
        } catch (Throwable t) {
            AgentLog.warn("[修274 自愈] retransform 失败：" + c.getName() + " ← " + t);
            return 0;
        }
    }

    /** 干净基线：agent jar → 本 transformer 首载缓存 → 类资源原始字节。 */
    private static byte[] baseline(Class<?> c, String dot, String slash) {
        // ① agent jar 自身类
        if (dot.startsWith("com.terminalbane.agent.")) {
            byte[] b = Integrity.agentBaseline(dot);
            if (b != null) {
                return b;
            }
        }
        // 【修401】第三方类：**优先“jar 内同名字节”**（与 W45 字节自证同源）——
        //   原来用“首载缓存”，会把“对手/第三方自己在运行期合法变换”误判成被改（本局 80/80 拉锯的一部分）。
        if (!dot.startsWith("com.terminalbane.")) {
            byte[] jb = jarBytes(c, slash);
            if (jb != null) {
                return jb;
            }
        }
        // ② 首载期缓存基线（BaneTransformer.BASELINE，按加载器分组）
        try {
            java.util.concurrent.ConcurrentHashMap<String, byte[]> m =
                    BaneTransformer.baselineMap(c.getClassLoader(), false);
            if (m != null) {
                byte[] b = m.get(slash);
                if (b != null) {
                    return b;
                }
            }
        } catch (Throwable ignored) {
        }
        // ③ 类资源原始字节（TransformingClassLoader 的 getResource = 未转换 jar 字节）
        return resourceBytes(c, slash, false);
    }

    /**
     * 取类字节。
     *
     * @param live true=优先当前运行字节（retransform 感知路径：资源流在 ModLauncher 下可能已是转换后字节；
     *              这里尽力而为，取不到再退 Class.getResourceAsStream）；false=只取资源原始字节
     */
    static byte[] resourceBytes(Class<?> c, String slash, boolean live) {
        try {
            java.io.InputStream in = c.getResourceAsStream("/" + slash + ".class");
            if (in == null) {
                return null;
            }
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                byte[] b = bos.toByteArray();
                return b.length > 8 ? b : null;
            } finally {
                in.close();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 极简 class 解析：只取方法名集合（不依赖任何 ASM/内部解析类，自包含）。
     * <p>失败返回空集（不判不报）。
     */
    static java.util.Set<String> methodNames(byte[] b) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        try {
            if (b == null || b.length < 10) {
                return out;
            }
            int[] pos = {8}; // magic(4)+minor(2)+major(2)
            int cpCount = u2(b, pos);
            String[] utf8 = new String[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = u1(b, pos);
                switch (tag) {
                    case 1: { // Utf8
                        int len = u2(b, pos);
                        utf8[i] = new String(b, pos[0], len, "UTF-8");
                        pos[0] += len;
                        break;
                    }
                    case 7: case 8: case 16: case 19: case 20:
                        pos[0] += 2;
                        break;
                    case 15:
                        pos[0] += 3;
                        break;
                    case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
                        pos[0] += 4;
                        break;
                    case 5: case 6:
                        pos[0] += 8;
                        i++; // Long/Double 占两个常量槽
                        break;
                    default:
                        return out; // 认不出的 tag：放弃解析（不判不报）
                }
            }
            pos[0] += 6; // access + this + super
            int ifCount = u2(b, pos);
            pos[0] += 2 * ifCount;
            int fieldCount = u2(b, pos);
            skipMembers(b, pos, fieldCount);
            int methodCount = u2(b, pos);
            for (int i = 0; i < methodCount; i++) {
                pos[0] += 2; // access
                int nameIdx = u2(b, pos);
                pos[0] += 2; // desc
                int attrCount = u2(b, pos);
                skipAttrs(b, pos, attrCount);
                if (nameIdx > 0 && nameIdx < utf8.length && utf8[nameIdx] != null) {
                    out.add(utf8[nameIdx]);
                }
            }
        } catch (Throwable ignored) {
            // 解析失败：返回已取到的部分（空 = 不判）
        }
        return out;
    }

    /**
     * 【修395-W48】方法**体签名**：name+desc → (codeLen, 头部若干字节 hex)。
     * <p>为什么需要它：{@code methodNames()} 只比“方法名集合”，而 All-return（entityeraser 的
     * {@code allReturnLevel=2}）**只改方法体、不增方法名** ⇒ 老 diff 抓不到（文件里早已写明这条边界）。
     * 体签名能把“方法体被压短/被换头（典型：void 改空 + 调 super）”抓出来。
     */
    static java.util.Map<String, String> methodBodies(byte[] b) {
        java.util.Map<String, String> out = new java.util.HashMap<String, String>();
        try {
            if (b == null || b.length < 10) {
                return out;
            }
            int[] pos = {8};
            int cpCount = u2(b, pos);
            String[] utf8 = new String[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = u1(b, pos);
                switch (tag) {
                    case 1: {
                        int len = u2(b, pos);
                        utf8[i] = new String(b, pos[0], len, "UTF-8");
                        pos[0] += len;
                        break;
                    }
                    case 7: case 8: case 16: case 19: case 20:
                        pos[0] += 2;
                        break;
                    case 15:
                        pos[0] += 3;
                        break;
                    case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
                        pos[0] += 4;
                        break;
                    case 5: case 6:
                        pos[0] += 8;
                        i++;
                        break;
                    default:
                        return out;
                }
            }
            pos[0] += 6; // access + this + super
            int ifCount = u2(b, pos);
            pos[0] += 2 * ifCount;
            int fieldCount = u2(b, pos);
            skipMembers(b, pos, fieldCount);
            int methodCount = u2(b, pos);
            for (int i = 0; i < methodCount; i++) {
                pos[0] += 2; // access
                int nameIdx = u2(b, pos);
                int descIdx = u2(b, pos); // 【修396】u2 已前进，不能再手动 +2（否则把 attrCount 当 desc 读）
                String mname = (nameIdx > 0 && nameIdx < cpCount) ? utf8[nameIdx] : null;
                String mdesc = (descIdx > 0 && descIdx < cpCount) ? utf8[descIdx] : null;
                int attrCount = u2(b, pos);
                String sig = "-";
                for (int a = 0; a < attrCount; a++) {
                    int anIdx = u2(b, pos);
                    int len = (int) u4(b, pos); // 【修396】同上：u4 已前进，不能再 +4
                    String an = (anIdx > 0 && anIdx < cpCount) ? utf8[anIdx] : null;
                    if ("Code".equals(an) && len >= 8) {
                        int codeLen = (int) u4(b, pos[0] + 4);
                        // 【修397-W54】体签名升级：**全量 code hash**（旧版只看 len+首 8 字节，
                        //   对手改体尾/保持开头 8 字节不变即可绕过 ⇒ 红队第十四轮审计缺口）
                        long ch = 1125899906842597L;
                        int bodyStart = pos[0] + 8;
                        int nCode = Math.min(codeLen, Math.max(0, len - 8));
                        for (int k = 0; k < nCode; k++) {
                            ch = ch * 31 + (b[bodyStart + k] & 0xFF);
                        }
                        // 【修401】体签名加**前 2 字节 opcode**（两位十六进制/字节）：
                        //   全返回指纹靠它 —— 压平体是「[默认值压栈] return」，例如 void 是 `b1`、
                        //   有返回值是 `01b0`（aconst_null; areturn）⇒ 判据看**末字节**是否 return 系。
                        StringBuilder ops = new StringBuilder();
                        for (int q = 0; q < Math.min(2, nCode); q++) {
                            int v = b[bodyStart + q] & 0xFF;
                            if (v < 16) {
                                ops.append('0');
                            }
                            ops.append(Integer.toHexString(v));
                        }
                        if (ops.length() == 0) {
                            ops.append("??");
                        }
                        // 【修1289】体签名加**末 2 字节**（t=）：全返回指纹升级后要看"末指令是不是 return 系"，
                        //   而 o= 只带开头两字节 —— len>2 的体（对手补了 NOP / 用 getstatic）就没有尾巴可看。
                        //   追加在 h= 之后，不影响 shapeOnlyDrift 只比 "len=… o=…" 的口径。
                        StringBuilder tail = new StringBuilder();
                        for (int q = Math.max(0, nCode - 2); q < nCode; q++) {
                            int v = b[bodyStart + q] & 0xFF;
                            if (v < 16) {
                                tail.append('0');
                            }
                            tail.append(Integer.toHexString(v));
                        }
                        sig = "len=" + codeLen + " o=" + ops
                                + " h=" + Long.toHexString(ch ^ (ch >>> 32))
                                + (tail.length() == 0 ? "" : " t=" + tail);
                    }
                    pos[0] += len;
                }
                if (mname != null) {
                    out.put(mname + (mdesc == null ? "" : mdesc), sig);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 【修437】判断"只有 h 变、len 与 o= 都没变"（= 等长同形 ⇒ ASM round-trip 特征）。
     *
     * <p>体签名格式见 {@link #methodBodies}：{@code len=<n> o=<2字节opcode> h=<全量体hash>}；
     * 这里只比 {@code len=… o=…} 这一段（{@code h} 前面）。
     */
    static boolean shapeOnlyDrift(java.util.Map<String, String> base, java.util.Map<String, String> cur) {
        try {
            if (base == null || cur == null) {
                return false;
            }
            int n = 0;
            for (java.util.Map.Entry<String, String> e : cur.entrySet()) {
                String k = e.getKey();
                if (k == null || k.indexOf('$') >= 0 || k.startsWith("<init>") || k.startsWith("<clinit>")) {
                    continue;
                }
                String bv = base.get(k);
                if (bv == null || bv.equals(e.getValue())) {
                    continue;
                }
                n++;
                if (!sameLenAndOps(bv, e.getValue())) {
                    return false; // 有任何一条改了 len/o ⇒ 不是 round-trip（强信号）
                }
                if (n >= 8) {
                    break;
                }
            }
            return n > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 只比 {@code "len=… o=…"} 那一段（{@code " h="} 之前）。 */
    private static boolean sameLenAndOps(String a, String b) {
        try {
            int ia = a.indexOf(" h=");
            int ib = b.indexOf(" h=");
            if (ia < 0 || ib < 0) {
                return false;
            }
            return a.substring(0, ia).equals(b.substring(0, ib));
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修395-W48】同签名方法的**体被改**清单（排除 Mixin/lambda 与构造器）。 */
    static java.util.List<String> bodyDiff(java.util.Map<String, String> base,
                                           java.util.Map<String, String> cur) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            if (base == null || cur == null) {
                return out;
            }
            for (java.util.Map.Entry<String, String> e : cur.entrySet()) {
                String k = e.getKey();
                if (k == null || k.indexOf('$') >= 0 || k.startsWith("<init>") || k.startsWith("<clinit>")) {
                    continue;
                }
                String bv = base.get(k);
                if (bv == null || bv.equals(e.getValue())) {
                    continue;
                }
                // 只在“长度变化”或“头部变化”时判（两条都变 = 强信号）
                out.add(k + " [" + bv + " → " + e.getValue() + "]");
                if (out.size() >= 6) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void skipMembers(byte[] b, int[] pos, int count) {
        for (int i = 0; i < count; i++) {
            pos[0] += 6; // access + name + desc
            int attrCount = u2(b, pos);
            skipAttrs(b, pos, attrCount);
        }
    }

    private static void skipAttrs(byte[] b, int[] pos, int attrCount) {
        for (int i = 0; i < attrCount; i++) {
            pos[0] += 2; // name idx
            int len = u4(b, pos);
            pos[0] += len;
        }
    }

    /**
     * 【修395-W48】int 版读取器（**不前进游标**）——给 {@code methodBodies()} 的只读解析用；
     * 既有的 {@code u1/u2/u4(byte[], int[])} 是“读并前进”版，两者参数类型不同，重载共存。
     */
    static int u1(byte[] b, int p) {
        return b[p] & 0xFF;
    }

    static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    static int u4(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static int u1(byte[] b, int[] pos) {
        return b[pos[0]++] & 0xFF;
    }

    private static int u2(byte[] b, int[] pos) {
        int v = ((b[pos[0]] & 0xFF) << 8) | (b[pos[0] + 1] & 0xFF);
        pos[0] += 2;
        return v;
    }

    private static int u4(byte[] b, int[] pos) {
        int v = ((b[pos[0]] & 0xFF) << 24) | ((b[pos[0] + 1] & 0xFF) << 16)
                | ((b[pos[0] + 2] & 0xFF) << 8) | (b[pos[0] + 3] & 0xFF);
        pos[0] += 4;
        return v;
    }
}
