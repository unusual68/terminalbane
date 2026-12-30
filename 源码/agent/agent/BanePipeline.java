package com.terminalbane.agent;

import java.lang.instrument.IllegalClassFormatException;
import java.security.ProtectionDomain;
import java.util.Locale;

/**
 * 【CR85j · roadmap 4.1】{@code BaneTransformer.transform()} 的**实现主体**（1437 行，原样搬出）。
 *
 * <p>JVMTI 回调里的顺序流水线：残留清理 → 决策中心 → 兼容封印 → 就绪门 → 对练靶 →
 * 反向点名/指纹追封 → 封印 → 校验。**逻辑一行未改**；{@code BaneTransformer.transform} 保留一行委托。
 */
final class BanePipeline {

    private BanePipeline() {
    }

    /** Pure fast-path decision: byte-prefix scanning is only valid for vanilla hosts or configured targets. */
    static boolean shouldScanHostBytes(AgentConfig cfg, String className, boolean vanillaWatch) {
        if (className == null) return false;
        return cfg != null && cfg.auditScope(className, vanillaWatch);
    }

    static byte[] run(BaneTransformer owner, ClassLoader loader, String className,
                      Class<?> classBeingRedefined, ProtectionDomain protectionDomain,
                      byte[] classfileBuffer) throws IllegalClassFormatException {

        // 【修1050】审查 P1-8：封印复核的**只读抓取**轮次 —— 我方一个字节都不改，
        //   让 Capture 拿到运行期真实字节（否则"先重封再抓"必然抓到自己的输出，复核恒判生效）。
        if (SealVerify.captureOnly()) {
            return null;
        }
        // 【20261225】隐藏类重转换兜底归一化（BaneTransformer 入口已做；防直接调用/新入口漏掉）：
        //   pkg/Cls+0x…、pkg.Cls/0x… ⇒ pkg/Cls，并回退 PD 到父类/接口链。
        if (className != null && HiddenAccess.isHiddenName(className)) {
            String hiddenBase = HiddenAccess.toSlashBase(className);
            if (hiddenBase != null && !hiddenBase.isEmpty() && !hiddenBase.equals(className)) {
                AgentLog.throttled("hiddenPipe:" + className, "[隐藏类·可改] 管线收到隐藏类名 " + className
                        + " ⇒ 归一化基类=" + hiddenBase);
                className = hiddenBase;
                protectionDomain = HiddenAccess.effectivePd(protectionDomain, classBeingRedefined);
            }
        }

        // 【2026-12-16】"我方命名空间"按来源判：com/terminalbane/* 但来源不是我方 jar ⇒ 冒名类，按第三方处理。
        //   下面所有原按类名跳过 com/terminalbane/* 的闸一律改用本布尔。
        final boolean ourN = OursNamespace.isOursSource(className, protectionDomain);

        // 【接手轮 · 复核 P1-2 · 结构性兜底】**每个类开处理前先清空可能残留的封印记录**。
        //   为什么要有这一步：`BytecodeEditor.process()` 把「本线程封印了哪些方法」记进 ThreadLocal，
        //   而 transform 里存在若干「调用 process 之后直接 return」的路径（铁壁分支、静态校验否决、节流跳过…）。
        //   只要漏掉一处，那批方法名就会串到**下一个被处理的类**上，被它的 takeSealed626() 一起取走 ⇒
        //   SealGate.markSealedOnce / Fingerprints / SealAudit 全记到错误的类头上（「这个类封过」⇒ 越过自动豁免）。
        //   与其逐个返回点打补丁（已经漏了 3 处），不如在这里放一道**不变量**：残留活不过一个类。
        //   闸门：tools/preseal-veto-audit.py（顺序级：每个 process 调用点之前都必须已 take）
        try {
            java.util.List<String> stale626 = BytecodeEditor.takeSealed626();
            if (!stale626.isEmpty()) {
                String dotStale = className.replace('/', '.');
                AgentLog.warn("[修626-P 残留清理] " + dotStale + " 开处理前清掉上一类残留的封印记录 "
                        + stale626.size() + " 条：" + stale626);
                ActionLedger.record("sealRecordStale", dotStale + "｜清掉残留 " + stale626.size() + " 条");
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        // 【修626-CS30】记下 game 的类加载器（为 agent 侧帧率记录器）——一行字符串比较的成本
        try {
            AgentPerf.noteClass(className, loader);
        } catch (Throwable ignored) {
            /* 允许：采样记录不该影响转换 */
        }
        // 【修1005】组合规则（行为形态留证）：只看第三方类，只记不杀 —— 误杀率要靠真机日志才敢收紧。
        try {
            if (className != null && classfileBuffer != null) {
                ComboScan.inspect(className, classfileBuffer);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:combo");
        }
        try {
            if (owner.cfg == null || !owner.cfg.enabled) {
                return null;
            }
            // 【修626-BC】★铁律·永不触碰★：装载器/配置/库/JDK 的类**一个字节都不动**。
            //   摆在最前面 ⇒ 封印 / 剥覆写 / 调用点修复 / 指纹追封 全部管不着它们。
            // 【修626-BI · 1】**干预决策中心**：类级"要不要动"只在这里裁决（不再各处各自判）。
            try {
                InterventionPolicy.Decision dec626bi = InterventionPolicy.decide(owner.cfg, className, protectionDomain, classfileBuffer);
                TransformOrder.mark(TransformOrder.P_POLICY);
                if (dec626bi.act != InterventionPolicy.Act.SEAL) {
                    if (dec626bi.act == InterventionPolicy.Act.DO_NOT_TOUCH) {
                        NeverTouch.noteSkip(className);
                    }
                    AgentLog.detail("policy", "不动手：" + className + " ⇒ " + dec626bi.why);
                    return null;
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
                return null; // 【修652】裁决失败也不许跌入兼容/封印分支。
            }
            // 【20261224 · 回响物语加强】CFT 加载期即时盾：点名范围内的第三方
            //   ClassFileTransformer（如回响的 某外部守护GuardTransformer / ShellLoadGate / FinalSayGate）
            //   在注册/首波转换之前就整类封印；add 进 sealClasses/sealTargets 后，下面 hit / sealWanted
            //   会走现有封印管线，并在末尾由 native CFLH 钉住这份已封字节。
            // 【20261224】带 ProtectionDomain：不再要求点名，第三方 mod 的 CFT/Instrumentation/agent 入口类自动盾。
            ProtectionDomain pdCft = protectionDomain;
            if (pdCft == null && classBeingRedefined != null) {
                try {
                    pdCft = classBeingRedefined.getProtectionDomain();
                } catch (Throwable ignored) {
                }
            }
            CftShield.protect(owner.cfg, className, classfileBuffer, pdCft);
            // 【20261224 · 回响物语源码对照】目标方法级盾：点名范围内“杀/冻结线程”（某外部守护Agent 的
            //   killEnemyThreads 等）或“改 ModLauncher 发现列表”（某外部守护Excluder 等）的方法，加载期
            //   精确封该方法体；只封这一个方法，不整类、不碰构造器/clinit。
            HostileMethodShield.protect(owner.cfg, className, classfileBuffer);
            // 【20261224 · 反射缓存盾】第三方方法命中“清 JDK 反射缓存”行为（reflectionData/declaredFields…）
            //   ⇒ 只精确封这些方法体（加入 sealTargets）；行为判据、不点名任何 mod/类；不按对练靶裁剪。
            ReflectCacheShield.protect(owner.cfg, protectionDomain, className, classfileBuffer);
            boolean vanillaWatch626 = BaneTransformer.VANILLA_WATCH.contains(className);
            boolean targetedAudit626 = owner.cfg.auditScope(className, vanillaWatch626);
            boolean targetedWork626 = targetedAudit626 && !vanillaWatch626;
            // 【修652】兼容修复也受唯一裁决控制：观测档、永不触碰和只审计均先返回。
            // 首载只做格式校验；已加载类仍走完整 PreSealVerify，避免首载重复定义。
            // 【修626-BG · 2】**对练靶"只审计"**：名单里的类 **且** 属于还放过的种类（渲染/物品/界面/基建）
            //   ⇒ 一个字节都不改（这条让豁免对所有封印路径**一致**生效：以前有些路径绕过它
            //   导致 othermod/othermod 明明在靶名单里却照样被封了几百个方法）。
            //   复活/守护/每tick 这类（ServerTickHandler、ExternalList、Guardian*）**不再豁免** ⇒ 可以打死。
            // （对练靶放过已并入干预决策中心，见上）
            // 【第32轮修161】transformer 心跳哨兵：只计数、不改字节（且不被“自保护”拦截）
            // 【修626-CM】① 传入字节就是我们**已封过的版本** ⇒ 零开销跳过（对手"重定义成同一份"时不再重跑 ASM/校验）
            // [626-CM] Fast skip, but never for our own agent classes: their bytes must
            // always reach the self-integrity restore below (defense in depth).
            if (classBeingRedefined != null && !className.startsWith("com/terminalbane/agent/")
                    && SealGate.sameAsSealed(className, classfileBuffer)) {
                SealGate.noteThrottledSkip(className, "字节与已封版本一致");
                return null;
            }
            if (classBeingRedefined != null && "com/terminalbane/agent/Heartbeat".equals(className)) {
                Heartbeat.beats++;
                Heartbeat.lastBeatMs = TrustedClock.monoMillis();
                return null;
            }
            // 【修670】★类变换管道重入修复★（2026-11-08 两次启动崩的直接病因）
            //   「先 putstatic 再 getstatic 同一静态字段」的类变换器 = 不可重入：变换期间一旦发生
            //   嵌套类加载（Mixin 在处理 A 时要 B 字节），内层把静态字段覆盖，外层继续用 ⇒ 产出
            //   this_class 与请求名不符的字节 ⇒ defineClass 报 "X (wrong name: Y)" ⇒ FML 判装载失败。
            //   改法：把后续的 getstatic 等长换成本地槽读取（3 字节→3 字节，栈效果相同，帧无需重算）。
            //   位置：放在**所有就绪门/封印闸之前**，命中即返回 —— 启动链上的类只做这一处等长修正，
            //   绝不顺带封印/哑火（修254 铁律：启动器层永不当对手处理）。
            //   幂等：重转换时同一份字节再进来，已无可改之处（返回 0）。
            try {
                if (owner.cfg.reentryRepair && classfileBuffer != null) {
                    byte[] isolated = FieldArgumentRepair.repair(className, classfileBuffer);
                    if (isolated != null) return isolated;
                    byte[] vanilla = VanillaFieldCallRepair.repair(className, classfileBuffer);
                    if (vanilla != null) return vanilla;
                }
                if (owner.cfg.reentryRepair && classfileBuffer != null
                        && ReentryRepair.maybeHasTransformer(classfileBuffer)) {
                    byte[] repaired670 = ReentryRepair.repair(classfileBuffer, className);
                    if (repaired670 != null) {
                        return repaired670;
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：这一处修复失败必须退回原字节（宁可不修，也不能改坏启动链） */
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修626-AA】**反向点名**：宿主类字节里出现`<前缀>$xxx` ⇒ 反查它属于哪个点名对手的 jar，
            //   命中就当场加入封印规则（对手的 mixin 类不走我们的变换器，但它们的 handler 一定落在宿主类里）。
            try {
                InjectReverse.learn(owner.cfg, className, classfileBuffer);
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修626-AM】**按形状指纹追封改名的类**：方法名与已封对手类重合 ≥2 ⇒ 当目标处理
            try {
                if (owner.cfg.fingerprintSeal && Fingerprints.matches(className, classfileBuffer)) {
                    SealGate.markSealedOnce(className);
                    try {
                        NoSealMemory.recordAction(className);   // 【修626-AS A】记"我们动过它"（崩溃自愈用）
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:BaneTransformer");
                    }
                    AutoSeal.add(owner.cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修469 · 车6 · 启动期静默】就绪前我方一行字节码都不碰：只做**纯字符串**就绪标记探测
            //（不反射、不碰类元数据 —— 铁律：启动期回调里只允许字符串比较）。
            // 实证：对照局 A（我方 mod 禁 / agent 静默）能跑到 modloading-worker → 资源加载 → 进游戏。
            // 【修626-Q · 2026-10-11】启动静默的豁免再放宽一步：**封印名单命中的类**也要在就绪前放行 ——
            //   对手的取消逻辑是靠 Mixin 在**就绪前**注入的，而 Mixin 复制的正是"我们改写过的 mixin 类"；
            //   若把它们的 mixin 类挡在静默里，封的就是空气（这就是"没杀死八云紫"的最后一道闸）。
            // 【修626-AC · 性能】字节判据只在"可能的宿主"上跑：原版类 / 点名对手的类。
            //   （注入 handler 只会落在这些类里；其余几万个库类不必每个都扫一遍字节）
            boolean hostish626ac = shouldScanHostBytes(owner.cfg, className, vanillaWatch626);
            // 【修626-CS46b】★原版宿主统一闸门★：这是**唯一**允许"改写原版宿主"的判据。
            //   事故第二次复现的原因：`bytesWanted626s`（字节里已含 foreign$ handler）本身就能放行原版宿主，
            //   绕过了我上一版只加在 `sealHost626p` 上的闸 ⇒ 必须把闸加在**所有入口**上。
            //   放行条件（三者之一）：开了 vanillaHostSeal / 该类被显式点名 / 非原版类。
            boolean vanillaClass626 = className != null && (className.startsWith("net/minecraft/")
                    || className.startsWith("com/mojang/"));
            boolean hostAllowed626 = BaneTransformer.R_VANILLA_HOST.test(
                    !vanillaClass626 || owner.cfg.vanillaHostSeal || owner.cfg.isExplicitlyNamed(className));
            // 【全返回 · 打开即生效】用户打开 allReturnAuto 后，外部模组类无需先被攻击登记，
            //   加载/重定义时直接纳入结构全返回（安全边界见 AllReturnAuto）。
            boolean allReturnAutoHere = AllReturnAuto.eligible(owner.cfg, className, protectionDomain, ourN, classfileBuffer);
            // 【20261225】显式结构目标（structuralTargets，含隐藏类基类名）：旧管线只有 allReturnAutoHere
            //   能放行结构全返回；纯显式目标在 allReturnAuto=false 时 hit=false 会被提前 return null。
            boolean structuralHitHere = false;
            try {
                if (owner.cfg != null && !owner.cfg.structuralTargets.isEmpty()) {
                    for (String st : owner.cfg.structuralTargets) {
                        if (st != null && !st.isEmpty() && NameMatch.structuralHit(className, st)) {
                            structuralHitHere = true;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            boolean bytesWanted626s = hostAllowed626 && hostish626ac
                    && BaneTransformer.bytesSealWanted(owner.cfg, classfileBuffer);
            boolean bytes626ac = hostish626ac && BaneTransformer.bytesSealWanted(owner.cfg, classfileBuffer);
            boolean defense626u = owner.defenseTarget626u(owner.cfg, className, classfileBuffer, bytes626ac);
            // 【审查 P0-1】★先学对手，再进两道就绪门★（原 learn 在门后 ⇒ 装模期加载的伪装类永远学不到；
            //   实机 allReturn:OtherMod=0 的直接成因）。learn 幂等、只读 PD/名字，成本可忽略。
            if (owner.cfg.originTriple && classBeingRedefined == null
                    && ClassOrigin.looksDisguised(className, protectionDomain)) {
                try {
                    OpponentJars.learn(className, protectionDomain);
                    OpponentJars.mergeInto(owner.cfg);
                } catch (Throwable t) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // 【修1106 对手自动点名】处决档案（修1060 落盘的"玩家打过谁"）也进两道就绪门——
            //   原来 469/626 门只认伪装学习（OpponentJars，只能抓"包名伪装成原版"的对手）；
            //   处决档案只进了回封与点名判定 ⇒ 玩家处决过的对手（正常包名）在**加载期**
            //   （下一局启动、类首次加载）仍被两道门拦下 ⇒ 自动点名慢半拍，用户诉求正中此处。
            //   口径：前缀匹配整包（对手子类/内部类都算，与 isOpponent 修1060-验证补同款）；
            //   ★isVanillaHost 硬保护★（CS45 同款保险）：名单万一混进原版命名空间也绝不放行，
            //   防 "duplicate abstract class definition" 启动崩（性能：isOpponent 有 5 秒文件缓存
            //   + 内存 Set 匹配，transform 热路径可忽略；空名单 O(1) 短路）。
            boolean foeLedger626 = className != null && className.indexOf('/') > 0
                    && !AgentConfig.isVanillaHost(className)
                    && OpponentLedger.isOpponent(className.replace('/', '.'));
            if (foeLedger626) {
                AgentLog.throttled("foeLedger626:" + className,
                        "[修1106 自动点名] " + className.replace('/', '.')
                                + " 命中处决档案 ⇒ 就绪门前放行（469 静默门 / 626 第三方门）");
            }
            if (BaneTransformer.R_PRE_READY_QUIET.test(BootQuiet.enabled && !BootQuiet.done() && !bytesWanted626s && !defense626u
                    && !SealGate.sealedOnce(className)
                    && !BaneTransformer.sealHost626p(owner.cfg, className)
                    && !owner.matchesSealConfig(className) && !owner.matchesSealTarget(className)
                    // 【接手轮 · 2026-10-17】★学到的对手类不受"就绪前静默"限制★
                    //   实机：他们的类多在启动期加载，被 469.preReadyQuiet 拦下 3853 次
                    //   ⇒ 结构全返回一次都没执行（日志 allReturn:OtherMod = 0 条）。
                    //   "静默"是为了别在启动期扰动正常 mod；但**对手不在此列**。
                    // 【修1106】处决档案命中的对手类同样放行（自动点名，见上方注释）。
                    && !OpponentJars.matches(className) && !foeLedger626)) {
                // 【修476 诊断】LWJGL 帧检视：看流到本处的字节带不带栈图（判断丢帧在本处上游/下游）
                //  纯字节扫描，不碰类元数据。
                // 【车45EW ·修613 打磨】折叠：原来按"类名+10s窗口"节流 ⇒ 一局 ~50 条纯刷屏。
                //  改为「首 5 条明细 + 每 50 条一条进度」（与修370 封印闸门同款口径），总量一局 ≤ ~十几条。
                try {
                    if (className != null && className.startsWith("org/lwjgl/system/")) {
                        int frN = BaneTransformer.LWJGL_FRAME_SEEN.incrementAndGet();
                        if (frN <= 5 || frN % 50 == 0) {
                            AgentLog.info("[修476 帧检视·折叠] 第 " + frN + " 个 LWJGL 类："
                                    + className + " len="
                                    + (classfileBuffer == null ? -1 : classfileBuffer.length)
                                    + " frames=" + BaneTransformer.countStackMapTable(classfileBuffer));
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 【修477 帧救援】对 org/lwjgl/system/*：就地 COMPUTE_FRAMES 重算栈图并回写
                //（我方已抢到管道末位 ⇒ 最终定义的就是修好的版本；任何失败都回落 pass-through）。
                // 【修483 · 车20】**静默期默认不再做**（见 FRAME_RESCUE_QUIET 头注）：就绪前一律 pass-through，
                //  只有显式 -Dtb.frameRescueQuiet=1 才允许在静默期救（回退/对照实验用）。
                try {
                    if (BaneTransformer.FRAME_RESCUE && BaneTransformer.FRAME_RESCUE_QUIET
                            && className != null && className.startsWith("org/lwjgl/system/")) {
                        byte[] fixed = LwjglFrameFixer.fix(classfileBuffer, loader);
                        if (fixed != null) {
                            AgentLog.info("[修477 帧救援] " + className + " ⇒ 已重算栈图（"
                                    + (classfileBuffer == null ? -1 : classfileBuffer.length) + "→" + fixed.length + "）");
                            // 【修478 取证】把 Library 的入参/出参落盘（本地验尸 / 复现用）
                            if ("org/lwjgl/system/Library".equals(className)) {
                                BaneTransformer.writeDump("/storage/emulated/0/FCL/tb-lib-in.class", classfileBuffer);
                                BaneTransformer.writeDump("/storage/emulated/0/FCL/tb-lib-out.class", fixed);
                            }
                            BootQuiet.note(className);
                            return fixed;
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                BootQuiet.note(className);
                // 【车45AP · 修526】★登录链例外★：装模期的静默不该护住“登录注入器”的网络链。
                // 45AJ~45AO 四连卡死的栈：每次 defineClass → authlib-injector 的 ClassTransformer.transform
                // → URLProcessor.transform → getLocalApiPort → **NanoHTTPD.start 无限 sleep**
                //（它自己的服务线程启动即死 ⇒ while(!isAlive()) 永不满足）。
                // 现在：命中 cfg.sealClasses 的类（＝我方显式点名要封印的类）在静默期也**照常走封印管线**。
                if (!owner.matchesSealConfig(className)) {
                    return null;
                }
            }
            // 【修483 · 车20】帧救援**挪到就绪之后**：静默期一律 pass-through（不再抢在 LWJGL 初始化里改字节）。
            //  就绪后 LWJGL 类基本已加载完，这里只是兜底；层次解析不全时 LwjglFrameFixer 返回 null ⇒ 自动 pass-through。
            if (BaneTransformer.FRAME_RESCUE && className != null && className.startsWith("org/lwjgl/system/")) {
                try {
                    byte[] fixedQ = LwjglFrameFixer.fix(classfileBuffer, loader);
                    if (fixedQ != null) {
                        AgentLog.info("[修483 帧救援·就绪后] " + className + " ⇒ 已重算栈图（"
                                + (classfileBuffer == null ? -1 : classfileBuffer.length) + "→" + fixedQ.length + "）");
                        if ("org/lwjgl/system/Library".equals(className)) {
                            BaneTransformer.writeDump("/storage/emulated/0/FCL/tb-lib-in.class", classfileBuffer);
                            BaneTransformer.writeDump("/storage/emulated/0/FCL/tb-lib-out.class", fixedQ);
                        }
                        return fixedQ;
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            if (className == null) {
                // 第28轮修15：hidden class（Lookup.defineHiddenClass）常拿不到类名 —— 从字节里嗅探真实类名。
                // 不嗅探的话，对手的“隐藏副本”会绕过全部封印（死亡链上一局就是这么漏的）。
                className = BaneTransformer.sniffClassName(classfileBuffer);
                if (className == null) {
                    return null;
                }
                // 【第32轮修152】隐藏类审计（无名字节 → 嗅探成功）
                if (owner.cfg.hiddenAudit) {
                    AgentLog.throttled("hiddenAudit:" + className,
                            "[隐藏类审计] 检测到隐藏类（无名字节），嗅探为：" + className.replace('/', '.') + " → 走完整管道");
                }
            }
            // 【第32轮修230】**加载器/引导基础设施：永不改写**（结构性包名前缀，零 mod 名单）。
            // 为什么必须加：实测「agent 开 → 崩在 mio.Wrapper.main → ModLauncher Launcher.run →
            // launchPlugins is null（final 字段为 null = 构造链被干扰）」，「agent 关 → 一路进游戏」。
            // 这一层是“把游戏装起来的那一层”，改它没有任何攻防收益，只有崩服风险
            // （也是修61 既定原则：只在“游戏就绪”之后再动类）。
            // 【第32轮修244 g5】打人不打链：名像加载器底座、来源却在 /mods/或可写目录 ⇒ 包名伪装，移出豁免区
            //（真底座永远住在 libraries/ 或版本 jar；这个判据不会误伤真启动链 ⇒ 不重现 launchPlugins 崩）。
            boolean infraExempt244 = BaneTransformer.isLoaderInfra(className)
                    && !ClassOrigin.fromMods(protectionDomain) && !ClassOrigin.fromWritable(protectionDomain);
            if (BaneTransformer.isLoaderInfra(className) && !infraExempt244) {
                AgentLog.throttled("infra244:" + className,
                        "[修244 g5] 名像加载器底座但来源在 mods/可写目录 ⇒ 移出豁免区（包名伪装）："
                                + className.replace('/', '.'));
            }
            if (infraExempt244) {
                // 【修254】降噪：明细限 8 条 + 汇总计数（超长会话十几行刷屏的遗留，接修250 模式）
                int n0 = owner.loaderInfraSkipped;
                owner.loaderInfraSkipped = n0 + 1;
                AgentLog.count("infraExempt");
                if (n0 < 8) {
                    AgentLog.info("[基础设施豁免] 不改写加载器/引导类：" + className.replace('/', '.'));
                }
                return null;
            }
            // 【第32轮修254】自跳服务豁免闸（启动链保护）：来源是「自跳服务 jar」且启动期未就绪 ⇒ 一律不改写。
            // 实战教训（闪退事故）：外部模组 的 UnsafeUtil.<clinit> 被我方反射链哑火+伪仪器封印连锁炸死
            //（NPE 数组长变 null）⇒ ModLauncher onInitialize 抛异常 ⇒ OpenJDK exit 1。
            // 铁律：启动器层永不当对手处理（自跳服务=把游戏装起来的一环）；就绪后照打（攻防恢复）。
            if (BaneTransformer.R_SELF_JUMP.test(!LifeSourceTargets.gameReady()
                    && (SelfJump.isInfraClass(className) || SelfJump.isInfraSource(protectionDomain)))) {
                SelfJump.skipped++;
                AgentLog.count("selfJump");
                return null;
            }
            // ===== 【修626 · B 方案｜2026-10-11】就绪前「第三方一律不改写」总闸 =====
            // 病根（两个实机崩溃同族，见 FCL/.minecraft/versions/*/crash-reports/）：
            //   就绪前改写第三方类 ⇒ 把对方的**静态初始化 / 静态字段**打成 null ⇒
            //   对方在自己构造期 NPE ⇒ FML 判「Mod loading error」⇒ 整局崩。
            //   ① 2026-10-04 外部模组 `UnsafeUtil.<clinit>`（本文件 769 行也记着这条教训）；
            //   ② 2026-10-10 ExternalMod `Agt$Tsf.TRANSFORMERS is null` @ `ExternalModMod.<init>`。
            // 为什么现在补：修254 只豁免「自跳服务 jar / 基础设施类」，而 examplemod 这类**普通第三方
            //   mod jar**（不带 ITransformationService）不在豁免里；修469 启动静默只覆盖装模开头
            //   （10-10 实测 21.4s 结束），到「世界就绪」之间还有几分钟真空 —— 崩溃正发生在那里。
            // 放行（就绪前）：我方命名空间；显式点名（sealClasses / sealTargets）；我方自己的 transform。
            // **能力不丢**：就绪后「修329 世界就绪重扫 / 修243 封印补课」会重扫已加载类，
            //   形状类封印（表哑火 / 补丁器旁路 / 渲染哑火 / 伪仪器 / 反射链…）届时自动接手。
            if (BaneTransformer.R_PRE_READY_THIRD.test(!LifeSourceTargets.gameReady() && !BaneTransformer.selfTransform()
                    && className != null && !ourN
                    && BaneTransformer.foreignSource(protectionDomain, className)
                    && !owner.matchesSealConfig(className)
                    && !owner.matchesSealTarget(className)
                    /* 【修744】点名"必须提前拦"的类（如 某状态模组 的 <clinit> 注入）：就绪前也放行调用点修复 */
                    && !owner.cfg.preReadyCallFixAllowed(className)
                    /* 【修626-U】防线目标（点名对手整包 / 字节带封印前缀）**就绪前也放行**
                       —— 用户指令：让升级手段在"世界就绪前"生效（否则永远慢半拍）。 */
                    && !defense626u
                    /* 【审查 P0-1】学到的对手类就绪前也放行（原来 626 门不认 OpponentJars ⇒
                       `opponentTokens=` 能过 469 门却仍被 626 门拦下）。 */
                    /* 【修1106】处决档案命中的对手类就绪前也放行（自动点名整包；
                       foeLedger626 已带 isVanillaHost 硬保护，见上方定义处注释）。 */
                    && !OpponentJars.matches(className) && !foeLedger626
                    /* 【全返回 · 打开即生效】用户显式打开全返回自动模式 ⇒ 就绪前也放行该外部模组类
                       （否则启动首个客户端 tick 触发的批量重转换会被这道门挡掉）。安全边界全在
                       AllReturnAuto.eligible + 结构保护表里。 */
                    && !allReturnAutoHere
                    /* 生成类包装器（__X_… / $$Lambda）放行：修272 的坏指纹手术在 1384 行、
                       在本闸门之后，专治这类类里的 VerifyError —— 挡了它反而会让对方 mod 崩。 */
                    && !BaneTransformer.isGeneratedWrapper(className))) {
                int n626 = owner.preReadyDeferred;
                owner.preReadyDeferred = n626 + 1;
                if (n626 < 12) {
                    AgentLog.info("[修626 就绪门] 世界未就绪 ⇒ 第三方类不改写（防打坏对方静态初始化）："
                            + className.replace('/', '.'));
                } else if (n626 == 12) {
                    AgentLog.info("[修626 就绪门] 同类后续不再逐条打印（累计见 preReadyDeferred 计数）");
                }
                return null;
            }
            // 【修463】重转换风暴闸：统计“第三方对我方 agent 类的重定义/重转换”频率；
            //   风暴期 ⇒ **直接拒绝**（类保持我方字节 ⇒ 安全等价），并**跳过昂贵的 jar 逐字节比较**（省 CPU/内存）。
            if (classBeingRedefined != null && className.startsWith("com/terminalbane/agent/") && !BaneTransformer.selfTransform()) {
                StormGate.noteAttempt();
                if (BaneTransformer.R_STORM_GATE.test(StormGate.stormActive())) {
                    StormGate.noteReject();
                    StormGate.noteHeavySkipped();
                    throw new IllegalClassFormatException("terminalbane-storm-limit:" + className);
                }
            }
            // 【第32轮修161】完整性巡检：agent 类字节 vs 自身 jar（不一致 = 疑被加载期改写）
            // 【第32轮修177】升级：selfBaseline 开时——直接还原 agent jar 原版字节（自愈）
            // 【第32轮修244 e5 精化】条件放开到重载期（去掉 classBeingRedefined == null）：
            // 攻击 #8 的 redefine/他人 transformer 会在 retransform 期也喂改写后的字节 ——
            // 首载期才校验 = 留着"重载期改写"的窗口；现在两个时期都还原 jar 基线。
            if (owner.cfg.integrityAudit && className.startsWith("com/terminalbane/agent/")
                    && !"com/terminalbane/agent/Heartbeat".equals(className)) {
                try {
                    String dotA = className.replace('/', '.');
                    // 【修632】★这里原来用 sameAsJar（字节逐字比对），是修629 漏改的 agent 侧★
                    //   修629 只把 mod 侧 selfBaseline 换成语义等价，agent 侧仍是字节比对
                    //   ⇒ agent 自己的类每局仍被误判 1~2 次（实测 selfBaselineFixes 从 3 降到 2 就卡住了）。
                    //   现在两边统一用语义等价：比类结构，不比常量池顺序/调试信息。
                    byte[] baseAgent = Integrity.agentBaseline(dotA);
                    // 【修1276】结构 + 方法体双证：只比结构挡不住"把 guard 的方法体换成 return"。
                    boolean structOk = baseAgent == null
                            || Integrity.semanticallySame(baseAgent, classfileBuffer);
                    // 【修1276】@EventBusSubscriber 类会被 Forge 合法改写（与铁壁同一豁免，见修378）：
                    //   对它们只比结构，不比方法体，否则会把 Forge 的事件注册改写一并还原掉。
                    boolean subscriberBody = baseAgent != null
                            && Integrity.containsAscii(baseAgent, AgentStrings.join("EventBus", "Subscriber"));
                    boolean bodyOk = baseAgent == null || subscriberBody || !owner.cfg.selfBodyGuard
                            || Integrity.bodiesSame(baseAgent, classfileBuffer);
                    if (baseAgent != null && (!structOk || !bodyOk)) {
                        if (structOk && !bodyOk) {
                            BaneTransformer.selfBodyFixes++;
                            AgentLog.throttled("agentBody1276:" + className,
                                    "[自保护] " + dotA + " 结构没变但方法体被换掉 → 按被改写处理（第 "
                                            + BaneTransformer.selfBodyFixes + " 次）");
                        }
                        if (Integrity.warnOnce("integrity:" + className)) {
                            AgentLog.warn("[完整性] " + dotA + " 与 agent jar 字节不一致（疑被加载期改写）");
                        }
                        if (BaneTransformer.R_SELF_BASELINE.test(owner.cfg.selfBaseline)) {
                            byte[] baseA = baseAgent;   // 【修632】复用上面已取到的基线，不再多读一次 jar
                            if (baseA != null) {
                                BaneTransformer.selfBaselineFixes++;
                                // 【第32轮修243 e5】我方类被反复改写 ≥3 次 ⇒ 熔断（attach 二次 agent 的典型痕迹）
                                if (BaneTransformer.selfBaselineFixes == 3) {
                                    Tripwire.trip("我方类字节被反复改写（自我基线还原已达 " + BaneTransformer.selfBaselineFixes + " 次）");
                                }
                                AgentLog.throttled("agentBase177:" + className,
                                        "[自我基线] " + dotA + " 与 agent jar 不一致 → 已还原原版字节（第 "
                                                + BaneTransformer.selfBaselineFixes + " 次）");
                                return baseA;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // 【第32轮修160】记录“来自 mods 目录”的类（含藏进原版命名空间的）→ 供 mod 侧“反旁路”判据。
            // ·我方命名空间的冒名者（src 不含 terminalbane）→ 记为 modded + 报警；·其余非框架包 → 记为 modded。
            boolean impostor160 = false;
            try {
                if (className != null) {
                    String src160 = BaneTransformer.codeSourceText(protectionDomain);
                    if (src160.contains("/mods/") || src160.contains("\\mods\\")) {
                        String dot160 = className.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
                        if (ourN) {
                            // 我方类：来源已由 OursNamespace 核定，不做冒名处理
                        } else if (className.startsWith("com/terminalbane/")) {
                            // 【2026-12-16】来源不是我方 jar 的 com/terminalbane/* ⇒ 冒名者（不再按名字放行）
                            impostor160 = true;
                            if (BaneTransformer.MODDED_CLASSES.size() < 80000) {
                                BaneTransformer.MODDED_CLASSES.add(dot160);
                            }
                            AgentLog.throttled("squat160:" + dot160,
                                    "[自保护] 检测到第三方类占用我方命名空间：" + dot160
                                            + "（来源 " + src160 + "，按第三方处理 + 方法体封印）");
                            // 【修626-I】写进共享动作台账 ⇒ mod 侧开局就能点名"谁在冒我们的名"
                            ActionLedger.record("impostor", dot160 + " ← " + src160);
                            try {
                                // 【第32轮修165】能拦就拦：冒名者整类封印（除构造器），不再只是“按第三方处理”
                                if (!NameMatch.isNamedClass(owner.cfg, dot160)) {
                                    AutoSeal.add(owner.cfg, dot160, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                                }
                            } catch (Throwable ignored) {
                                AgentLog.count("silent:BaneTransformer");
                            }
                        } else if (!BaneTransformer.isLibraryPackage(dot160)) {
                            if (BaneTransformer.MODDED_CLASSES.size() < 80000) {
                                BaneTransformer.MODDED_CLASSES.add(dot160);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 快速判定：点格式类名 contains 任一对手前缀（大小写不敏感）
            String dot = className.replace('/', '.');
            String lower = dot.toLowerCase(Locale.ROOT);
            // ===== 【第32轮修152】引导域审计：bootstrap 域出现“非框架类” → 疑被注入 =====
            // 【第32轮修173】反侦察：第三方类引用我方命名空间（com/terminalbane）→ 记一条（每类一次）
            if (owner.cfg.counterIntel && classBeingRedefined == null && targetedAudit626
                    && !ourN && !CallFix.isFrameworkClass(className)) {
                try {
                    if (BaneTransformer.bufferReferencesUs(classfileBuffer)) {
                        BaneTransformer.probeCount++;
                        AgentLog.throttled("probe173:" + className,
                                "[反侦察] " + dot + " 引用了我方命名空间（com/terminalbane）——疑似对手在探测");
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            boolean forceThirdParty = impostor160 || OursNamespace.isForeignImpostor(className);
            // ===== 【第32轮修215】**L1 四缝**：来源三证 / 引导域降信任 / 动态定义审计 / Mixin 形态审计 =====
            // (1) 来源三证（缝1）：包名像框架（net.minecraft.* / org.spongepowered.* …），但 jar 来自
            //     mods 目录或可写目录（/sdcard、/storage、/tmp …）⇒ 判为“包名伪装”，按第三方处理。
            if (owner.cfg.originTriple && classBeingRedefined == null
                    && ClassOrigin.looksDisguised(className, protectionDomain)) {
                BaneTransformer.disguisedCount++;
                // 【第32轮修224b·自愈】误判熔断：真实环境里“包名伪装”极罕见（实测一局 862 次全是
                // libraries/ 误判 ⇒ 打崩游戏）。一旦单局超过阈值，直接**自动关掉这条防线**并大声报警，
                // 宁可少一层防护，也不能把框架/原版拉进第三方处理。
                if (BaneTransformer.disguisedCount > BaneTransformer.DISGUISE_FUSE) {
                    owner.cfg.originTriple = false;
                    AgentLog.info("[来源三证·熔断] 本局伪装判定已达 " + BaneTransformer.disguisedCount
                            + " 次（远超合理范围）⇒ **自动关闭 originTriple**。"
                            + "这通常意味着“可写目录/来源判据”在该环境下整体误判（例如 FCL 把 libraries 放在 /sdcard）。"
                            + "已回退到“不判伪装”，游戏可正常继续；如需再启用请在 properties 里手动开。");
                }
                forceThirdParty = true;
                // 【接手轮 · 2026-10-17 · 红队加固①】伪装命中 ⇒ **顺手学"这是哪个对手"**，
                //   并把特征段并进 structuralTargets（子串匹配）⇒ 他们**整包类**走结构全返回，
                //   不再依赖"名字里有没有 external"（实测：他们的代理类叫 ProxyInt2ObjectMap，名字里什么都没有）。
                try {
                    OpponentJars.learn(className, protectionDomain);
                    OpponentJars.mergeInto(owner.cfg);
                } catch (Throwable t) {
                    AgentLog.count("silent:BaneTransformer");
                }
                AgentLog.throttled("originTriple:" + dot,
                        "[来源三证] " + dot + " 包名像框架，但来源=" + ClassOrigin.codeSource(protectionDomain)
                                + "（mods / 可写目录）→ 判为包名伪装，按第三方处理（名字+来源+加载器）");
            }
            // (2) 引导域降信任（缝4）：bootstrap 域（loader==）出现“非框架类” ⇒ 列为不信任源，
            //     本类以及它后续每次 transform 都整体按第三方处理（旧行为只记日志）。
            if (owner.cfg.bootstrapDistrust && classBeingRedefined == null && loader == null
                    && !CallFix.isFrameworkClass(className) && !BaneTransformer.isJdkRoot(className)) {
                BootstrapDistrust.mark(className);
                BaneTransformer.bootDistrustCount++;
                forceThirdParty = true;
                AgentLog.throttled("bootstrapDistrust:" + dot,
                        "[引导域降信任] " + dot + " 被加载到 bootstrap 域（疑被注入）→ 已列为不信任源，整体按第三方处理");
            } else if (owner.cfg.bootstrapDistrust && BootstrapDistrust.isUntrusted(className)) {
                forceThirdParty = true;
            } else if (owner.cfg.hiddenAudit && classBeingRedefined == null && loader == null
                    && !CallFix.isFrameworkClass(className) && !BaneTransformer.isJdkRoot(className)) {
                AgentLog.throttled("bootstrapAudit:" + dot,
                        "[引导域审计] " + dot + " 被加载到 bootstrap 域（疑被注入；引导域正常不应有第三方类）");
            }
            // (2b) 保活源定向加固（【第32轮修216】攻防推演 ②）：mod 侧 LifeSourceTrace 定位出的承载物
            //     （物品 tick / capability / 方块实体 / 调度器）→ 本类整体按第三方处理，从上游掐掉保活源。
            if (owner.cfg.lifeSourceTargets && classBeingRedefined == null && LifeSourceTargets.isCarrier(className)) {
                // 【第32轮修225】断“复活链”：把 mod 定位到的“重建动作”按**方法级**哑火
                //（私有表 add / tick / 召唤 / 防御 lambda）——光“整体按第三方处理”不够。
                BaneTransformer.lifeSourceMethodCut += LifeSourceTargets.installRules(owner.cfg, className);
                // 【第32轮修222】投毒硬化：名单文件在公开可写目录，对手可以塞“原版类/正常 mod 类”来让我们
                // 自伤。这里**就地验来源**：只有确实来自 mods 目录 / 可写目录的类才认（原版类名投毒直接失效）。
                boolean thirdSource = ClassOrigin.fromMods(protectionDomain)
                        || ClassOrigin.fromWritable(protectionDomain);
                if (!thirdSource) {
                    BaneTransformer.lifeSourceRejected++;
                    AgentLog.throttled("lifeSourceReject:" + dot,
                            "[定向加固] 拒绝可疑条目：" + dot + " 来自非第三方来源（" + ClassOrigin.codeSource(protectionDomain)
                                    + "）—— 名单文件可被投毒，只认 mods/可写目录的类");
                } else {
                    BaneTransformer.lifeSourceHits++;
                    forceThirdParty = true;
                    AgentLog.throttled("lifeSource:" + dot,
                            "[定向加固] " + dot + " 被 mod 侧标记为保活源（承载物）→ 整体按第三方处理（从上游掐断重建）");
                }
            }
            // (2c) 反探测记账（【第32轮修217】攻防推演 ③）：第三方类常量池含我方标识串 → 记来源。
            //     探测这件事本身会留下痕迹；顺便给"它是不是已经知道我们在"提供凭据。
            if (owner.cfg.antiProbe && classBeingRedefined == null
                    && hostish626ac && !ourN
                    && !CallFix.isFrameworkClass(className)) {
                try {
                    String rep217 = ProbeAudit.scan(classfileBuffer);
                    if (rep217 != null) {
                        BaneTransformer.probeClasses217++;
                        AgentLog.throttled("antiProbe:" + dot, "[反探测] " + dot + " " + rep217);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // (2d) 总线审计（【第32轮修226】）：找出“会调用 EventBus.unregister 的手”（拔线嫌疑人）
            if (owner.cfg.busAudit && classBeingRedefined == null && targetedAudit626
                    && !CallFix.isFrameworkClass(className)) {
                try {
                    String rep226 = UnregisterAudit.scan(classfileBuffer);
                    if (rep226 != null) {
                        BaneTransformer.busAuditHits++;
                        AgentLog.throttled("busAudit:" + dot, "[总线审计] " + dot + " " + rep226);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // (3) 动态定义审计（缝2）：LambdaMetafactory / Lookup#defineClass / defineHiddenClass /
            //     ClassLoader#defineClass / Unsafe#defineClass 等“运行时造类”入口 → 记下来并带来源类。
            if (owner.cfg.dynamicAudit && classBeingRedefined == null && targetedAudit626
                    && !CallFix.isFrameworkClass(className)) {
                try {
                    String rep215 = DynamicAudit.scan(classfileBuffer, className);
                    if (rep215 != null) {
                        BaneTransformer.dynAuditCount++;
                        // 【第32轮修215】降噪：纯 lambda（现代 Java 每个 lambda 都有）走明细；
                        // 真·运行时造类入口（defineClass / defineHiddenClass / Unsafe#defineClass）才进 INFO。
                        boolean realDefine = rep215.contains("defineClass")
                                || rep215.contains("defineHiddenClass");
                        if (realDefine) {
                            AgentLog.throttled("dynAudit:" + dot, "[动态定义审计] " + dot + " " + rep215);
                        } else {
                            AgentLog.detail("dynAudit",
                                    "[动态定义审计·明细] " + dot + " " + rep215 + "（verbose=true 展开）");
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // (4) Mixin 形态审计（缝3）：是 Mixin 类却不带 handler$（@Overwrite / 非常规注入 / 自研注入）
            //     ⇒ 封印判定覆盖不到（已知边界）→ 记一条，排查时优先查它的注入目标方法。
            if (owner.cfg.mixinShape && classBeingRedefined == null && targetedAudit626
                    && !CallFix.isFrameworkClass(className)) {
                try {
                    String rep215b = MixinShapeAudit.scan(classfileBuffer);
                    if (rep215b != null) {
                        BaneTransformer.mixinShapeCount++;
                        // 【第32轮修220】@Overwrite 形态封堵：这种形态没有 handler$ 可哑火，
                        // 改按“注入源根包”安装**目标侧**（原版/Forge）调用点规则 → 切它在原版里的那只手。
                        OverwriteSeal.note(owner.cfg, className);
                        AgentLog.throttled("mixinShape:" + dot, "[Mixin形态审计] " + dot + " " + rep215b);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // ===== 【第32轮修88】自保护（对齐 参考实现 的 ProtectedClassGuardian 思路） =====
            // 任何人对我们（mod + agent）核心类的**重定义 / 重转换**一律拒绝：
            // 在 transformer 里抛异常 ⇒ 调用方（javaagent / retransform）的这次操作直接失败，
            // 我们的类**保持原样**。加载期（classBeingRedefined == null）不受影响（mixin/AT 正常）。
            if (BaneTransformer.R_SELF_PROTECT.test(owner.cfg.protectSelf && classBeingRedefined != null
                    && ourN
                    && !"com/terminalbane/agent/Heartbeat".equals(className)
                    && !BaneTransformer.selfTransform())) {
                BaneTransformer.selfProtected++;
                StormGate.noteReject(); // 【修463】常规拒绝也入账（与风暴期同一本账）
                AgentLog.throttled("selfProtect:" + className,
                        "[自保护] " + dot + " 被第三方重定义/重转换 → 已拒绝（第 " + BaneTransformer.selfProtected + " 次）");
                // 【修952】★抛 ICFE 在本机挡不住链上后续 transformer★（log 484→486 实证）：
                //   改为**直接返回我方 jar 基线字节**，无论链序如何，最终结果都是我方的字节。
                byte[] selfBase = Integrity.agentBaseline(dot);
                if (selfBase == null) {
                    selfBase = Integrity.modBaseline(dot);
                }
                if (selfBase != null) {
                    return selfBase;
                }
                throw new IllegalClassFormatException("terminalbane-self-protect:" + className);
            }
            // ===== 【第32轮修169】自我基线：加载期我方类被他人改写 → 直接还原为 jar 原版字节 =====
            // （带 @Mod.EventBusSubscriber 的类会被 Forge 合法改写 → 自动放行；其余不一致 = 疑被他人改写）
            if (owner.cfg.selfBaseline && classBeingRedefined == null && ourN) {
                try {
                    byte[] base169 = Integrity.modBaseline(dot);
                    // 【修629】判据从「字节逐字相等 + 搜 EventBusSubscriber 字符串」改成「语义等价」：
                    //   ① 旧判据把 ModLauncher/Mixin 首载期的合法改写（常量池重排/调试信息）当成攻击
                    //      ⇒ 每局误判 3 次 + 第 3 次触发 Tripwire（本意是抓 attach 二次 agent）；
                    //   ② 旧判据靠搜字符串放行 ⇒ 对手只要在自己改写的字节里塞一个 EventBusSubscriber
                    //      字符串常量就被自动放行。现在比类结构（签名/父类/字段表），不搜字符串。
                    boolean structOk169 = base169 == null
                            || Integrity.semanticallySame(base169, classfileBuffer);
                    boolean subscriber169 = base169 != null
                            && Integrity.containsAscii(base169, AgentStrings.join("EventBus", "Subscriber"));
                    boolean bodyOk169 = base169 == null || subscriber169 || !owner.cfg.selfBodyGuard
                            || Integrity.bodiesSame(base169, classfileBuffer);
                    if (base169 != null && (!structOk169 || !bodyOk169)) {
                        if (structOk169 && !bodyOk169) {
                            BaneTransformer.selfBodyFixes++;
                            AgentLog.throttled("modBody1276:" + className,
                                    "[自保护] " + dot + " 结构没变但方法体被换掉 → 已还原原版字节（第 "
                                            + BaneTransformer.selfBodyFixes + " 次）");
                        }
                        BaneTransformer.selfBaselineFixes++;
                        AgentLog.throttled("selfBase169:" + className,
                                "[自我基线] " + dot + " 与 jar 不一致（疑被加载期改写）→ 已还原原版字节（第 "
                                        + BaneTransformer.selfBaselineFixes + " 次）");
                        return base169;
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // ===== 第31轮修11：反注入 / 字节码还原 =====
            // 【第32轮修110】修复“还原判定”断链：修60 为救补课把条件写成 `== null`，
            // 结果 redefine（classBeingRedefined != null）永远不走还原 ⇒ 整段成死代码。
            // 现在：有基准字节码的类，在「非我们自己发起」的重定义/重转换中被改动 → 直接还原为基准。
            //   ① 我们自己发起的 retransform（补课/反注入/封印急救）带 ThreadLocal 标记 → 跳过还原
            //       （修60 的教训：那条路要“处理当前字节”，不能还原成基线）；
            //   ② 对手的 redefine / retransform：字节 ≠ 基准 → 返回基准
            //       （结构不变则当场顶回；结构变了会被 JVM 直接拒绝 = 同样拦住）。
            if (owner.cfg.restoreClasses && classBeingRedefined != null && !BaneTransformer.selfTransform()) {
                try {
                    // 【修436】① 对练靶豁免（只审计、不还原）② 拉锯闸（同类退避 + 全局预算）：
                    //   02:44 那局「反注入 156 条 + W48 132 条」就是"被改↔还原"拉锯，retransform 是掉帧主因
                    if (DrillTargets.isDrill(dot)) {
                        DrillTargets.note(dot);
                    } else if (!ChurnGuard.allow(dot)) {
                        // 本次跳过：同类 10s 内只还原一次 / 每分钟预算已满（下一窗口再来）
                    } else {
                    java.util.concurrent.ConcurrentHashMap<String, byte[]> bmap = BaneTransformer.baselineMap(loader, false);
                    byte[] baseline = (bmap == null) ? null : bmap.get(className);
                    if (baseline != null && !java.util.Arrays.equals(baseline, classfileBuffer)) {
                        BaneTransformer.restoredClasses++;
                        try {
                            // 【第32轮修112】漂移上报：最近被还原的类（供 stats / 界面）
                            synchronized (BaneTransformer.RESTORED_NAMES) {
                                if (BaneTransformer.RESTORED_NAMES.size() < 40 && !BaneTransformer.RESTORED_NAMES.contains(dot)) {
                                    BaneTransformer.RESTORED_NAMES.add(dot);
                                }
                            }
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:BaneTransformer");
                        }
                        AgentLog.warn("[反注入] " + dot + " 被重定义/注入 → 已还原（第 " + BaneTransformer.restoredClasses + " 次）");
                        return baseline;
                    }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // 第31轮修12：原版类注入审计（任何对 net/minecraft/ 类的重定义都记录一次）
            if (classBeingRedefined != null && lower.startsWith("net/minecraft.")) {
                AgentLog.throttled("vanillaRework:" + dot, "原版类被重定义（注入）：" + dot);
            }
            // 技术监控前缀（第27轮）：对"工具库"类只计数/记录（不改字节码、不阻止——ASM 等是 Forge 自己在用的库）
            if (owner.cfg.techMaster) {
                String tech = null;
                if (owner.cfg.guardJavassist && lower.startsWith("javassist.")) {
                    tech = "javassist";
                } else if (owner.cfg.guardJna && lower.startsWith("com.sun.jna")) {
                    tech = "jna";
                } else if (owner.cfg.guardAsm && lower.startsWith("org.objectweb.asm")) {
                    tech = "asm";
                } else if (owner.cfg.guardMixin && lower.startsWith("org.spongepowered.asm")) {
                    tech = "mixin";
                } else if (owner.cfg.guardModLauncher && lower.startsWith("cpw.mods.modlauncher")) {
                    tech = "modlauncher";
                }
                if (tech != null) {
                    BaneTransformer.techCount(tech, dot);
                }
            }
            // ===== 第31轮修29：dump 提前到 hit 判定之前 =====
            // 原来 dump 写在 `if (!hit) return null;` 之后，导致**非对手类**（例如原版 net.minecraft.*）
            // 的运行时字节码永远取不到 —— 排查"运行时类被谁改过"时正好需要这些类。
            boolean dump = owner.cfg.shouldDump(className.toUpperCase(Locale.ROOT));
            if (dump) {
                owner.dumpBytes(className + ".in", classfileBuffer);
            }
            boolean prefixHit = false;
            for (int i = 0; i < owner.cfg.prefixes.size(); i++) {
                String p = owner.cfg.prefixes.get(i);
                if (p == null || p.length() == 0) {
                    continue;
                }
                if (lower.contains(p.toLowerCase(Locale.ROOT))) {
                    prefixHit = true;
                    break;
                }
            }
            // 第28轮修18：调用点修复（可作用于原版类等**任意**类 —— 对手把坏调用注入到原版类时的唯一解）。
            // 带 owner 字面量的规则先做一次类字节廉价预筛，绝大多数类在这里就被排除（开销≈0）。
            java.util.List<CallFix> fixes = owner.cfg.selectFixes(lower, classfileBuffer, forceThirdParty);
            // ===== 第31轮修46：**自动检测模组 · 自动拦字节码** =====
            // 判据（纯结构性，不含任何 mod 名 / 方法名）：
            //   这个类的**直接父类**是 JDK / fastutil 的容器（Map / Set / List / ConcurrentMap /
            //   原版 ClassInstanceMultiMap …）⇒ 它就是一个“容器子类”。
            //   这类类常见的花样是：在 remove/put/clear 里先问一句“该不该拦”（返回 boolean 的判断），
            //   从而拦住别人移除实体。做法：自动生成一条规则，把**它自己内部返回 boolean 的自调用**哑火
            //   ⇒ 它的“阻断判断”恒为 false ⇒ 原版与我们自己的移除/写入全部恢复正常。
            if (BaneTransformer.R_AUTOWRAP.test(owner.cfg.autoWrapGuard) && targetedWork626) {
                try {
                    String sup = BaneTransformer.superClassName(classfileBuffer);
                    if (sup != null && !sup.equals(className) && BaneTransformer.isJavaContainerName(sup)
                            && !BaneTransformer.isJavaContainerName(className) && !BaneTransformer.isLibraryPackage(lower)) {
                        // 第31轮修47（**收紧范围**）：只处理“**来自 mods 目录**的类”，或名字明显是包装/代理的类。
                        // 原因：修46 上线后日志显示它把原版 / Guava / Netty / fastutil 自己的容器子类也一起
                        // 哑火了（`net.minecraft.core.NonNullList`、`Multimaps$Entries`、`LocalCache`、
                        // `MapMakerInternalMap`…）——有破坏游戏的风险，必须收窄。
                        String src = BaneTransformer.codeSourceText(protectionDomain);
                        boolean fromMod = src.contains("/mods/") || src.contains("\\mods\\");
                        boolean looksWrapper = lower.contains("proxy") || lower.contains("wrapper")
                                || lower.contains("delegate");
                        if (fromMod || looksWrapper) {
                            CallFix auto = CallFix.autoGateContainers(className.toLowerCase(Locale.ROOT));
                            if (auto != null && auto.usable()) {
                                if (fixes == null || fixes.isEmpty()) {
                                    fixes = new java.util.ArrayList<CallFix>(1);
                                } else {
                                    fixes = new java.util.ArrayList<CallFix>(fixes);
                                }
                                fixes.add(auto);
                                BaneTransformer.autoWrapClasses++;
                                synchronized (BaneTransformer.AUTO_WRAP_NAMES) {
                                    if (BaneTransformer.AUTO_WRAP_NAMES.size() < 40 && !BaneTransformer.AUTO_WRAP_NAMES.contains(dot)) {
                                        BaneTransformer.AUTO_WRAP_NAMES.add(dot);
                                    }
                                }
                                if (owner.cfg.autoWrapLog) {
                                    AgentLog.info("[自动检测] " + dot + " 继承容器 " + sup
                                            + " ⇒ 已自动哑火它的“阻断判断”（依据："
                                            + (fromMod ? "来自 mods 目录" : "类名含 proxy/wrapper/delegate")
                                            + "；结构性判据，无 mod 名单）");
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // ===== 【第32轮修234】**伪仪器**：第三方类自己实现 Instrumentation =====
            // 背景：某内容模组 2.8.2 的 `MyKeisou implements java.lang.instrument.Instrumentation`（自带 gInstance），
            // 用自造仪器去 addTransformer / defineClass ⇒ 绕过我们“对真 Instrumentation 的调用点哑火”。
            // 判据（结构性、零 mod 名单）：来源含 /mods/ **且**不在基础设施豁免里 **且**字节里同时出现
            // `java/lang/instrument/Instrumentation` 与仪器方法名（addTransformer/retransformClasses/redefineClasses/defineClass）。
            if (BaneTransformer.R_PSEUDO_INSTR.test(owner.cfg.pseudoInstrSeal) && targetedWork626) {
                try {
                    String srcP = BaneTransformer.codeSourceText(protectionDomain);
                    boolean modsSrc = srcP.contains("/mods/") || srcP.contains("\\mods\\");
                    if (modsSrc && !BaneTransformer.isLoaderInfra(lower) && BaneTransformer.looksPseudoInstrument(classfileBuffer)) {
                        if (BaneTransformer.PSEUDO_INSTR.add(dot)) {
                            AgentLog.info("[伪仪器] " + dot
                                    + " 自己实现了 Instrumentation（想绕“仪器面封锁”）⇒ 它的仪器方法将被封成恒返回默认值");
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            boolean hit = BaneTransformer.R_HIT_ANY.test(prefixHit || !fixes.isEmpty() || forceThirdParty
                    || OpponentJars.matches(className)
                    // 【审查 P1-5/测试契约】**被显式点名的类必须处理**（否则点名了也不封）
                    || owner.matchesSealConfig(className) || owner.matchesSealTarget(className)   // 【红队加固①/③】学到的对手整包**永远算命中** // 【第32轮修215】伪装/不信任源强制纳入
                    || allReturnAutoHere   // 【全返回 · 打开即生效】外部模组自动目标
                    || structuralHitHere   // 【20261225】显式结构目标（含隐藏类基类名匹配）
                    || (owner.cfg.globalMixinStrip && (vanillaWatch626
                    || BaneTransformer.looksLikeMixinHandlerBytes(classfileBuffer))));   // 【20261223】全局 Mixin 处理器抹除
            // ===== 第31轮修53：**自动扩大守卫范围**（审计修） =====
            // exitGuard / threadBlock / threadMark / 技术守卫 原先只在“命中名单”的类里生效；
            // 修8 之后没有内置名单 ⇒ 它们实际上没生效。这里用**结构性判据**补上：
            // 类来自 mods 目录（code source 含 /mods/）且不属于框架/库 ⇒ 纳入重型守卫。
            boolean autoScoped = false;
            // 【车45CO ·修568】点名范围：只把**点名目标**的类纳入重型守卫
            //（旧行为：mods 目录里的任何第三方都被纳入 ⇒ 内容 mod 的类也吃重型守卫）
            if (owner.cfg.autoScope && !BaneTransformer.isLibraryPackage(lower) && targetedWork626) {
                try {
                    String src = BaneTransformer.codeSourceText(protectionDomain);
                    autoScoped = src.contains("/mods/") || src.contains("\\mods\\");
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                if (autoScoped) {
                    hit = true;
                }
            }
            // ===== 第31轮修51：**拦截 Mixin 注入** =====
            // Mixin 把逻辑注入到原版方法时，会生成 `handler$<hash>$<modid>$<name>` 处理器并在注入点调用它。
            // 这里把**第三方**的这些调用哑火（保留方法名含 mixinGuardAllow 的，默认 terminalbane = 我们自己）
            // ⇒ 那个 mixin 的逻辑等于没执行（@Inject 的 cancel 也失效）。
            // 【车45CL ·修566】点名范围：`mixinGuardOnlyDrill=true` ⇒ 只对**点名目标**（mixinGuardDrillMods，
            //  为空时自动取 DrillTargets.modidCsv()）的 handler$ 动手；名单为空 ⇒ 本机制**彻底不动手**。
            //  定因（45CK）：旧行为把所有第三方 handler$ 一律哑火，把内容 mod 注入
            //  ItemRenderer / ItemInHandRenderer / TextureAtlas / ParticleEngine 的渲染链整条拔掉 ⇒ 物品图标空白。
            String mgScope = owner.cfg.mixinGuardScopeCsv();
            if (owner.cfg.mixinGuard && mgScope != null && mgScope.length() == 0) {
                AgentLog.throttled("mixinGuardScopeEmpty566",
                        "[拦截Mixin] 点名范围为空（mixinGuardDrillMods / drillTargets 均未配）⇒ 本机制不动手（不再误伤内容 mod）");
            }
            if ((owner.cfg.mixinGuard || owner.cfg.globalMixinStrip) && (mgScope == null || mgScope.length() > 0)
                    && BaneTransformer.looksLikeMixinHandlerBytes(classfileBuffer)) {
                try {
                    CallFix mg = CallFix.autoMixinGuard(className.toLowerCase(Locale.ROOT), owner.cfg.mixinGuardAllow, mgScope);
                    if (mg != null && mg.usable()) {
                        if (fixes == null || fixes.isEmpty()) {
                            fixes = new java.util.ArrayList<CallFix>(1);
                        } else {
                            fixes = new java.util.ArrayList<CallFix>(fixes);
                        }
                        fixes.add(mg);
                        hit = true;
                        BaneTransformer.mixinGuardClasses++;
                        synchronized (BaneTransformer.AUTO_WRAP_NAMES) {
                            if (BaneTransformer.MIXIN_GUARD_NAMES.size() < 40 && !BaneTransformer.MIXIN_GUARD_NAMES.contains(dot)) {
                                BaneTransformer.MIXIN_GUARD_NAMES.add(dot);
                            }
                        }
                        if (owner.cfg.autoWrapLog) {
                            // 【车45CM ·修567】文案必须写清“已挂规则”与“真的哑火”是两回事：
                            //   点名范围内才动手；名单外的 handler$ **不会**被哑火。
                            //  （旧文案“里的第三方 handler$ 调用已哑火”在 45CL 之后会误导判读：日志照打、实际没动）
                            AgentLog.detail("mixin", "[拦截Mixin] " + dot + " 已挂《点名范围》规则（范围="
                                    + (mgScope == null ? "全量第三方（mixinGuardOnlyDrill=false）" : mgScope)
                                    + "；名单外的 handler$ 不哑火）");
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // ===== 【第32轮修148】借鉴通用做法的模组攻防手段：死循环拦截 / 反射链拦截 =====
            // 仅对「来自 mods 目录的第三方类」的**加载期**处理（等长改写：不改长度 / 不动 StackMap）
            // ① 死循环拦截（LoopBreaker）：无出口回跳 → 直行化，防"恶意死循环卡死"；
            // ② 反射链拦截（ReflectGuard）：危险类 forName 入口 → 等长哑火，断"反射 exit/halt/Unsafe/attach"链。
            if ((owner.cfg.interceptWhile || owner.cfg.reflectGuard) && classBeingRedefined == null && targetedWork626) {
                try {
                    String src148 = BaneTransformer.codeSourceText(protectionDomain);
                    boolean fromMods148 = src148.contains("/mods/") || src148.contains("\\mods\\");
                    // 【第32轮修224·紧急】LoopBreaker / ReflectGuard 只对**第三方类**用；
                    // 对框架/原版类做等长改写（尤其死循环直行化）风险太大（会打坏正常链路）。
                    // 【修266 顺带】排除我方：我方 mod jar 也住 mods 目录 ⇒ fromMods148 会把我方当第三方，
                    // 直行化打到 BaneBytecodeGuard.startWatchdog 的轮询循环=自伤（看门狗被改写=低帧/防线停摆候选）。
                    if ((fromMods148 || forceThirdParty) && !CallFix.isFrameworkClass(className)
                            && !ourN) {
                        if (owner.cfg.interceptWhile) {
                            byte[] nb148 = LoopBreaker.process(classfileBuffer, className);
                            if (nb148 != null) {
                                classfileBuffer = nb148;
                                hit = true;
                            }
                        }
                        // 【修907】基础设施豁免：库类不参与 Unsafe 封印（否则 Netty/Guava 会被打断）
                        boolean unsafeExempt907 = owner.cfg.blockThirdPartyUnsafe
                                && ReflectGuard.isExcepted(className);
                        if (owner.cfg.reflectGuard && !unsafeExempt907) {
                            ReflectGuard.HIDDEN_AUDIT = owner.cfg.hiddenAudit; // 【修152】
                            // 【修182】单查：默认放行，opt-in 拦
                            // 【修309 止血】**加载期（游戏未就绪）绝不拦**：那时正是各 mod 自举期，
                            // 哑火 外部模组 的 `ClassLoader_defineClass0` 句柄会让它在 common_setup
                            // 里 defineHiddenClass 时 NPE ⇒ registry 阶段整局崩（crash-22.08.42 实锤）。
                            ReflectGuard.SINGLE_BLOCK = owner.cfg.blockThirdPartyUnsafe && TBAgent.gameReadyConfirmed();
                            byte[] nb148b = ReflectGuard.process(classfileBuffer, className, owner.cfg.reflectNames);
                            if (nb148b != null) {
                                classfileBuffer = nb148b;
                                hit = true;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // ===== 【第32轮修150】原版类审计（借鉴通用做法ReplaceClass 的检测面）=====
            // net.minecraft.* 加载时若常量表引用“非框架类” → 记日志（疑被第三方改写/注入/替换；只记录不改字节）。
            if (owner.cfg.vanillaRefAudit && classBeingRedefined == null && vanillaWatch626
                    && lower.startsWith("net.minecraft.")) {
                try {
                    String rep150 = VanillaAudit.scan(classfileBuffer, className);
                    if (rep150 != null) {
                        // 【接手轮 · 降噪】原来这里 `throttled("vanillaAudit:" + dot, ...)` 是**按类名**节流
                        //   ⇒ 每个类都有自己的 key ⇒ 等于没节流（实测一局 1341 行）。改为折叠计数。
                        VanillaAudit.note(dot, rep150);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // 【修272 铁壁前移+生成类封印】修270/271 的 bug=早退块放在 if(!hit) 之后，我方类 hit=false
            // 直接 return null 根本走不到⇒铁壁从未生效⇒三次 VerifyError 崩（实锤日志零命中）。
            // 前移到 hit 判定之前=真拦截：我方类=不许任何人改。
            if (BaneTransformer.R_IRON_WALL.test(className != null && ourN)) {
                // 【修378】★字节来源校正（治真隐患 + 治 TestFix169）★
                //   背景：agent jar 里**也含一份** `core/HookBridge`、`core/BaneModRegistry`（共用源码），
                //   而 `fetchOurJarBytes` 是「用加载器的资源流取同名 .class」⇒ 对 **mod 的**类，
                //   它会经父加载器拿到 **agent jar 那一份**（同源代码但不同 javac 产物）⇒
                //   ①铁壁会把 mod 的类字节换成 agent 编译版（来源不一致，危险）；
                //   ②原版字节与 jar 只能二选一，导致“无改动也返回非 null”（TestFix169 两项断言长期 FAIL）。
                //   现在：**按类自己的 code source 选基线来源** —— agent 自身类用资源流；mod 类只认 mod 基线。
                byte[] orig272;
                String src378 = BaneTransformer.codeSourceText(protectionDomain);
                boolean agentOwn378 = src378 != null && src378.contains("terminalbane-agent");
                if (agentOwn378) {
                    orig272 = BaneTransformer.fetchOurJarBytes(loader, className); // agent 自身类：资源流来源正确
                } else {
                    orig272 = Integrity.modBaseline(dot); // mod 类：只认 mod jar 基线（来源与运行时一致）
                }
                if (orig272 == null) {
                    // 【修378 兜底】PD 指向的那一份拿不到（例：单元测试里 PD 被伪造成 mod jar，而类其实是
                    //   agent 自己的类）⇒ 用**另一个**来源兜底；两边都拿不到才走下面的“生成类”路径。
                    //   注意：只有在 PD 首选来源为空时才兜底 ⇒ 不会出现“两份 HookBridge 混用”。
                    orig272 = agentOwn378 ? Integrity.modBaseline(dot) : BaneTransformer.fetchOurJarBytes(loader, className);
                }
                if (orig272 != null) {
                    // 【修378】★`@EventBusSubscriber` 例外（与修169 同一策略）★
                    //   带该标记的类会被 **Forge 合法改写**（注册事件处理器）⇒ 与 jar 字节“天然不同”，
                    //   铁壁若照样覆盖，就会**掀掉 Forge 的合法改写 ⇒ 静默丢事件处理器**（防线跟着失效）。
                    //   没法区分“Forge 改写”与“对手改写”⇒ 按既定策略放行（交回正常处理链）。
                    if (Integrity.containsAscii(orig272, AgentStrings.join("EventBus", "Subscriber"))) {
                        return null;
                    }
                    // 【修378】★一致就不重写★：原来只要 jar 字节拿得到就无条件 return orig272
                    //   ⇒ 即便输入字节与 jar 完全相同也返回非 null（违反 transform 契约「无改动 ⇒ null」）：
                    //   ①TestFix177/TestFix169 两项断言（原版 → 不改）因此长期 FAIL；
                    //   ②每个我方类加载都会计一次“已改写”并刷一条「铁壁」行（噪音）。
                    //   语义不变（字节相同 ⇒ 铁壁无事可做），只是把“空改写”改成 return null。
                    if (java.util.Arrays.equals(orig272, classfileBuffer)) {
                        return null;
                    }
                    // 【修282】全局 key：10s 全局一条（per-class 曾 ×79）
                    AgentLog.throttled("iron273", "[修272/273 铁壁] " + className.replace('/', '.') + " jar 干净字节覆盖上游污染");
                    return orig272; // jar 有=铁壁：返回干净字节（覆盖上游污染）
                }
                // jar 拿不到=Mixin/lambda 生成类（__X_xxx）或 fetch 失败：外来方法封杀+孤儿手术双兜底
                //（修273 修掉失败路径放行 bug：以前普通我方类污染字节原样放行=修270 老病复发）
                byte[] guarded273 = null;
                try {
                    guarded273 = BytecodeEditor.process(classfileBuffer, AgentConfig.foreignGuardView(owner.cfg),
                            className, false, new java.util.ArrayList<CallFix>(), loader);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                byte[] sealed272 = BaneTransformer.sealOrphanGenerated(className,
                        guarded273 != null ? guarded273 : classfileBuffer);
                byte[] out273 = sealed272 != null ? sealed272 : guarded273;
                // 【接手轮 · 复核 P1-2（同型第三处）】本分支**紧接着就 return** ⇒ 必须立刻取走封印记录。
                //   否则 record 会残留到**下一个被处理的类**上，被那个类的 takeSealed626() 一起取走，
                //   于是 SealGate.markSealedOnce / Fingerprints / SealAudit 全记到错误的类头上。
                //   （这条是 tools/preseal-veto-audit.py 抓出来的：它扫描"process 之后、take 之前的返回点"。）
                try {
                    java.util.List<String> ps273 = BytecodeEditor.takeSealed626();
                    if (!ps273.isEmpty()) {
                        String dot273 = className.replace('/', '.');
                        AgentLog.throttled("seal273:" + dot273, "[修272/273 封印] " + dot273
                                + " 封 " + ps273.size() + " 个方法：" + ps273);
                        ActionLedger.record("seal273", dot273 + " ⇒ " + ps273);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 【修282】全局 key
                AgentLog.throttled("iron273f", "[修272/273 铁壁] " + className.replace('/', '.') + " jar 字节拿不到⇒外来封杀="
                        + (guarded273 != null ? "已动刀" : "无需") + " 孤儿手术="
                        + (sealed272 != null ? "已动刀" : "无需") + "（铁壁执行自证）");
                return out273;
            }
            // 【修626-P · 2026-10-11】★根因修复★：对手把取消逻辑**注入到原版类**（实证：外部模组的
            //   `foreign$preventHurt` 住在 net/minecraft/world/entity/LivingEntity 里），而这里原来是
            //   `if (!hit) return null;` ⇒ **原版类压根进不了改写器** ⇒ 我们的 `foreign$*` 前缀封印
            //   一直在空转（这就是"没杀死八云紫"的真因）。
            //   放宽条件（代价可控）：**承载注入的原版关键类清单**（VANILLA_WATCH，约 34 个）
            //   ＋ 配置里存在前缀封印规则（以 * 结尾）⇒ 放它进来，让前缀封印真正落到原版类上。
            boolean vanillaHost626p = BaneTransformer.R_HOST_PREFIX_SEAL.test(hostAllowed626
                    && (BaneTransformer.sealHost626p(owner.cfg, className) || bytesWanted626s
                    || SealGate.sealedOnce(className)));   // 【修626-AL】封过的类永远放行
            if (!hit && !vanillaHost626p) {
                return null;
            }
            if (BaneTransformer.R_RESEAL_THROTTLE.test(classBeingRedefined != null && SealGate.sealedOnce(className)
                    && !SealGate.allowReseal(className))) {
                // [626-CM] (2) Reseal budget/backoff exhausted: skip this round. This is the
                // direct stop-bleed for the FPS collapse (see SealGate.allowReseal).
                SealGate.noteThrottledSkip(className, "重封预算/退避");
                return null;
            }
            if (classBeingRedefined != null && SealGate.sealedOnce(className) && !HiddenAccess.inHiddenTransform()) {
                // 【修626-AL】漂移即重封：对手还原/重定义 ⇒ 我们照旧（重新）封印
                AgentLog.throttled("reseal626al:" + className,
                        "[修626-AL 漂移即重封] " + className.replace('/', '.')
                                + " 被重定义 ⇒ 按封印版本重新处理");
            }
            BaneTransformer.seenTargets++;
            // 【修626-V A1】记下"这个点名目标我们见到了"（对账单用）
            try {
                SealAudit.noteClass(owner.cfg, className);
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 修29：`.in` 已在前面 dump 过（提前到 hit 判定之前）；这里只负责 `.out`
            // 第28轮修5：目标类所在加载器看不到 HookBridge 时（服务层/引导层类），只做方法封印、
            // 跳过全部“调用点替换”——否则运行到改写点必定 NoClassDefFoundError（某内容模组 实测）。
            // 【车45EA · 修592】V3-3 FFM反抗升级：已降级类被“回改/重载” ⇒ 升级整类封印
            try {
                if (FfmDowngrade.wasDowngraded(className)) {
                    FfmDowngrade.verifyOrEscalate(owner.cfg, className, classfileBuffer);
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【CR88f 评审修复】桥可见性是硬前提：resolveGate 只控制“预检/解析”策略，不能绕过
            //   “目标加载器看不到 HookBridge”这一事实；否则改写的调用点运行时会 NoClassDefFoundError。
            boolean hooksOk = owner.hookVisible(loader);
            // 第28轮修18 安全阀：**非对手类**（只靠调用点规则命中，例如原版 ItemStack）走“轻量视图” ——
            // 只做调用点修复，绝不封印它的任何方法、也不做 exit/线程/技术守卫替换。
            // 【第32轮修224·紧急】框架/原版类**永不用重型视图**：forceThirdParty 只允许让"调用点修复"生效，
            // 不允许对 net.minecraft./框架类做方法封印 / exit-线程-技术守卫替换（那会打坏正常链路）。
            boolean heavyOk = !CallFix.isFrameworkClass(className);
            // 【修626-P】"包名像框架、来源却是 mods/" 的**冒名者**（来源三证已能识别）：
            //   只要它命中封印名单，也必须拿到重型视图 —— 否则封印被静默丢弃。
            //   实证：外部模组的 `net.example.othermod.*` 就是这么一直没被封住
            //   （包名以 net/minecraft 开头 ⇒ isFrameworkClass=true ⇒ heavyOk=false ⇒ sealClasses 打空）。
            if (!heavyOk) {
                try {
                    if (BaneTransformer.foreignSource(protectionDomain, className)) {
                        heavyOk = true;
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // 【修273 坑23修复】封印名单命中（sealClasses/sealTargets）必须走全量视图 ——
            // callFixOnlyView 会把封印列表静默丢弃（只拷 callFixes+mixin 守卫），修267 封印
            // InfiniteLoopInterceptor 就是这么打空的（前缀数=0⇒轻量视图⇒封印从未执行）。
            boolean sealWanted273 = false;
            try {
                // 【审查修正】sealClasses 同样必须走唯一判据 NameMatch（点/斜互认 + 大小写 + 去空白）。
                //   旧实现是原始 className.contains(cls)：Neutralizer 自动加入的条目是小写点号
                //   （test.bad.badagent$1），而这里是斜杠大小写形态 ⇒ 永不命中 ⇒ 视图退成
                //   callFixOnlyView/轻量视图 ⇒ sealClasses 被静默丢弃 ⇒ “看得见、封不了”。
                //   这次（20261224）修死：sealClasses/sealTargets 都走 NameMatch。
                if (NameMatch.isNamedClass(owner.cfg, className)) {
                    sealWanted273 = true;
                }
                if (!sealWanted273 && NameMatch.isNamedTargetClass(owner.cfg, className)) {
                    sealWanted273 = true;
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修311 · 类加载即封】第三方「ASM 补丁器 / coremod 目标类」在**加载瞬间**就封印。
            // 定因（实测）：启动扫描（PatcherSilence，22:55/22:20 两局）跑的时候这些类还没被加载 ⇒ 命中 0
            // ⇒ 它们随后加载并立刻开工 —— 外部模组 的 `PreventMixinsClassVisitor` 把我们一大批 mixin
            //   拔掉（自检 `7/15`、`28/49`，列了一串 `XxxMixin#terminalbane$…` 未挂）。
            // 现在：在每次类加载的 transform 里就地判形状 ⇒ 加入 cfg.sealClasses ⇒ **本次即生效**。
            try {
                if (owner.cfg.patcherSilence && classBeingRedefined == null && targetedWork626
                        && !ourN
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && BaneTransformer.foreignSource(protectionDomain, className)) {
                    String shape311 = PatcherSilence.instantSealReason(className, classfileBuffer);
                    if (shape311 != null) {
                        if (!NameMatch.isNamedClass(owner.cfg, className)) {
                            AutoSeal.add(owner.cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                        }
                        AgentLog.throttled("instant311:" + className,
                                "[修311 即时封印] 第三方补丁器/靶类（加载期）：" + className.replace('/', '.')
                                        + " ← " + shape311);
                        // 【修312】台账追加（对账用：证明补丁器确实在加载期被掐掉）
                        RulesDigest.appendInstantSeal(className, shape311);
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修326】渲染回调类的「类加载即判」：对手渲染类往往**世界期才加载**（启动扫描必然 0 命中
            //   —— 实机日志一直是「已加载类里未命中第三方渲染回调（0 个）」）⇒ 这里在本类加载的 transform 里
            //   就地判形状，命中就加入 sealClasses（**本次 transform 即生效**，与上面修311 同款）。
            try {
                if (owner.cfg.renderSilence && classBeingRedefined == null && targetedAudit626
                        && !ourN
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && BaneTransformer.foreignSource(protectionDomain, className)) {
                    String why326 = RenderSilence.instantReason(className, classfileBuffer);
                    if (why326 != null) {
                        // 【修370】通用封印闸门：注册/初始化/配置/胶水类、实体类、常量池含注册参与者标记的类
                        //   ⇒ 绝不整类封印（封了 = 注册期调用返回 null = 启动崩；本车第二次实机崩的根因）
                        String gate326 = SealGate.block(className, classfileBuffer, classBeingRedefined != null);
                        if (gate326 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate326 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate326);
                        } else {
                            if (!NameMatch.isNamedClass(owner.cfg, className)) {
                                AutoSeal.add(owner.cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                            }
                            AgentLog.throttled("rs326:" + className,
                                    "[修326 渲染类即时封印] " + className.replace('/', '.') + " ← " + why326);
                            RulesDigest.appendInstantSeal(className, why326);
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修388·形状判据】渲染接管 / 背包壳（由通用结构分析推出，纯父类形状、不点名）
            //  定因：`EmptyPlayerRenderer extends PlayerRenderer`（override m_7392_/m_117770_/m_117813_
            //  ⇒ **玩家手持物品根本不画** = 实机「装了外部模组手上就拿不了剑」的视觉层）＋
            //  `ForeverGameRenderer extends GameRenderer`（全局渲染接管）；
            //  另：`ForeverInventory extends Inventory`、`ProtectedNonNullList extends NonNullList`
            //  （配 EmptyItemStack 假空物品）⇒ 背包被换成它的子类（修263 抓到的「列表被掉包」）。
            //  刀法：渲染接管 ⇒ 整类封印候选（过 SealGate）；背包/集合壳 ⇒ **只记账不封印**（防自伤）。
            try {
                if (classBeingRedefined == null && targetedAudit626
                        && !ourN
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && BaneTransformer.foreignSource(protectionDomain, className)) {
                    String renderTake = SuperShape.renderTakeoverReason(classfileBuffer);
                    if (renderTake != null) {
                        // 【修391】★接管反转优先★：把接管类的 override 方法**删掉**（=让它继承原版实现）
                        //  —— 原方案“整类封印”等于让它什么都不做（手持照样不画）；反转才是恢复原版行为。
                        byte[] reversed = null;
                        try {
                            reversed = TakeoverReverse.stripOverrides(classfileBuffer);
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:BaneTransformer");
                        }
                        if (reversed != null) {
                            AgentLog.throttled("rev391:" + className,
                                    "[修391 接管反转] " + className.replace('/', '.') + " ← " + renderTake
                                            + " ⇒ 已删除其 override 方法（继承原版实现；不再整类封印）");
                            RulesDigest.appendInstantSeal(className, "接管反转（删 override）：" + renderTake);
                            // 直接返回反转后的字节（不进入后续封印/改写链）
                            return reversed;
                        }
                        String gate388 = SealGate.block(className, classfileBuffer, classBeingRedefined != null);
                        if (gate388 != null) {
                            AgentLog.throttled("gate388:" + className,
                                    "[修388 封印闸门] " + className.replace('/', '.')
                                            + " ⇒ 跳过整类封印（" + gate388 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate388);
                        } else {
                            if (!NameMatch.isNamedClass(owner.cfg, className)) {
                                AutoSeal.add(owner.cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                            }
                            AgentLog.throttled("rt388:" + className,
                                    "[修388 渲染接管封印] " + className.replace('/', '.') + " ← " + renderTake);
                            RulesDigest.appendInstantSeal(className, renderTake);
                        }
                    }
                    String invShell = SuperShape.inventoryShellReason(classfileBuffer);
                    if (invShell != null) {
                        // 只记账：背包/集合类是框架高频路径，整类封印必自伤（铁律②③）
                        AgentLog.throttled("invshell388:" + className,
                                "[修388 背包壳·只记账] " + className.replace('/', '.') + " ← " + invShell
                                        + "（不封印；由 mod 侧修263 列表对账/我方探针兜）");
                        RulesDigest.appendInstantSeal(className, "只记账（背包壳）：" + invShell);
                    }
                    // 【修392 补刀】非继承式接管：持渲染器字段 / 实现渲染接口 ⇒ 只记账（删 override 对它无效；
                    //  ItemInHandRenderer 字段的写回由 mod 侧 [修392 ItemInHandRestore] 负责）
                    try {
                        String hold392 = TakeoverReverse.holdsRendererReason(classfileBuffer);
                        if (hold392 != null) {
                            AgentLog.throttled("hold392:" + className,
                                    "[修392 组合式接管·只记账] " + className.replace('/', '.') + " ← " + hold392
                                            + "（mod 侧 ItemInHandRestore 负责把被换的字段写回原版实例）");
                            RulesDigest.appendInstantSeal(className, "只记账（组合式接管）：" + hold392);
                        }
                        String iface392 = TakeoverReverse.implementsRenderInterfaceReason(classfileBuffer);
                        if (iface392 != null) {
                            AgentLog.throttled("iface392:" + className,
                                    "[修392 接口式接管·只记账] " + className.replace('/', '.') + " ← " + iface392);
                            RulesDigest.appendInstantSeal(className, "只记账（接口式接管）：" + iface392);
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:BaneTransformer");
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修329】「守卫 / 表」类的即时封印：把修300 表哑火从**只做启动扫描**补上**类加载即判**。
            //  定因（实机日志三局一致）：[修300 表哑火] 全是「已加载类里未命中「守卫 / 表」形状（0 个）」
            //   —— 不是判据错，而是启动扫描跑的时候对手的守卫 / 表类还没被加载（世界期才加载）。
            //  判据与启动扫描**完全同口径**（第三方来源 × [守卫词 + 容器词] 类名字形），命中即加入
            //  sealClasses ⇒ **本次 transform 即生效**（与修311/326/328 同款接线）。
            try {
                if (owner.cfg.tableSilence && classBeingRedefined == null && targetedWork626
                        && !ourN
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && BaneTransformer.foreignSource(protectionDomain, className)) {
                    String why329 = TableSilence.instantReason(className, classfileBuffer);
                    if (why329 != null) {
                        // 【修370】通用封印闸门（同上）—— 表哑火同样不许封「注册/初始化/实体」类
                        String gate329 = SealGate.block(className, classfileBuffer, classBeingRedefined != null);
                        if (gate329 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate329 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate329);
                        } else {
                            if (!NameMatch.isNamedClass(owner.cfg, className)) {
                                AutoSeal.add(owner.cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                            }
                            AgentLog.throttled("ts329:" + className,
                                    "[修329 表哑火即时封印] " + className.replace('/', '.') + " ← " + why329);
                            RulesDigest.appendInstantSeal(className, why329);
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【车45BR ·修559】登记“来源是否为内容 mod”（供 SealGate 的来源豁免：
            //  mods 目录里的非点名 mod 一律不做整类封印 —— 直治“加 agent 后物品空白、不加就正常”）
            try {
                SealGate.noteSource(className, BaneTransformer.contentModSource(protectionDomain, className));
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修328】对手「自我修复 / 重建实体链」的**即时封印**：这些操作不走调用点
            //   （某内容模组 的 MyHelper 直接 `new EntityLookup()` / `new EntityTickList()` 塞回管理器），
            //   所以判据放在**字节形状**上：第三方类同时引用多个实体管理器组件 ⇒ 它在自己造实体管理器
            //   ⇒ 整类封印（方法体 no-op）⇒ 重建链断掉。判据无 mod 名。
            try {
                if (classBeingRedefined == null
                        && !ourN
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        // 【车45BO ·修557】开关 + 点名范围：rebuildSilence=false 直接不判；
                        //  rebuildSilenceOnlyDrill=true 时只对 drillTargets 点名的目标生效。
                        && owner.cfg.rebuildSilence
                        && (!owner.cfg.rebuildSilenceOnlyDrill || BaneTransformer.drillHit328(owner.cfg, className))
                        && targetedWork626
                        && BaneTransformer.foreignSource(protectionDomain, className)) {
                    String why328 = RebuildSilence.instantReason(className, classfileBuffer);
                    if (why328 != null) {
                        // 【修370】通用封印闸门（同上）
                        String gate328 = SealGate.block(className, classfileBuffer, classBeingRedefined != null);
                        if (gate328 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate328 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate328);
                        } else {
                            if (!NameMatch.isNamedClass(owner.cfg, className)) {
                                AutoSeal.add(owner.cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                            }
                            AgentLog.throttled("rs328:" + className,
                                    "[修328 重建链即时封印] " + className.replace('/', '.') + " ← " + why328);
                            RulesDigest.appendInstantSeal(className, why328);
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修330】对手「攻击 / 清实体」链的即时封印（修328 的重建链之外的另一半）：
            //  它自己 new 出来的实体集合循环里直接 setRemoved / discard / setHealth ⇒ **不走任何调用点**
            //  ⇒ 调用点闸门看不见 ⇒ 判据只能落在字节形状上：第三方类同时命中「移除/抹除」面与
            //  「击杀/清血」面（或移除面 + 类名清场形状词）⇒ 整类封印（方法体 no-op）。
            try {
                if (classBeingRedefined == null && targetedWork626
                        && !ourN
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && BaneTransformer.foreignSource(protectionDomain, className)) {
                    String why330 = PurgeSilence.instantReason(className, classfileBuffer);
                    if (why330 != null) {
                        // 【修370】通用封印闸门 —— ★本局崩因就在这条★：
                        //   `…example_boss.某实体模组实体` 被整类封印 ⇒ `applyAttributes()` 返 null
                        //   ⇒ 属性注册 NPE ⇒ 启动崩。实体类/注册参与者一律不许整类封印。
                        String gate330 = SealGate.block(className, classfileBuffer, classBeingRedefined != null);
                        if (gate330 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate330 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate330);
                        } else {
                            if (!NameMatch.isNamedClass(owner.cfg, className)) {
                                AutoSeal.add(owner.cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                            }
                            AgentLog.throttled("ps330:" + className,
                                    "[修330 攻击/清实体链即时封印] " + className.replace('/', '.') + " ← " + why330);
                            RulesDigest.appendInstantSeal(className, why330);
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修349-W14】动态调用点**整类封印**（默认关，见 AgentConfig.indyHardSeal）：
            //  invokedynamic 的调用目标**运行期**才由 bootstrap 决定 ⇒ 调用点替换够不着它；
            //  本块把「够不着」提升为「整类拿下」（含 invokedynamic ＋ 危险名字形 ⇒ 整类封印）。
            //  默认关：大量良性 mod 也用 lambda / 字符串拼接（都会产生 invokedynamic）⇒ 开着有误伤风险。
            try {
                if (owner.cfg.indyHardSeal && classBeingRedefined == null && targetedWork626
                        && !ourN
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && BaneTransformer.foreignSource(protectionDomain, className)
                        && BytecodeEditor.hasIndy(classfileBuffer)) {
                    String cn349 = className.toLowerCase(java.util.Locale.ROOT);
                    boolean risky349 = cn349.contains("health") || cn349.contains("kill") || cn349.contains("remove")
                            || cn349.contains("purge") || cn349.contains("clean") || cn349.contains("guard")
                            || cn349.contains("render") || cn349.contains("hook") || cn349.contains("coremod")
                            || cn349.contains("mixin") || cn349.contains("spawn") || cn349.contains("entity");
                    if (risky349) {
                        String why349 = "含 invokedynamic ＋危险名字形（调用点层够不着 ⇒ 整类封印）";
                        // 【修370】通用封印闸门（同上；默认关的这条也一起过闸，避免以后打开时炸启动）
                        String gate349 = SealGate.block(className, classfileBuffer, classBeingRedefined != null);
                        if (gate349 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate349 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate349);
                        } else {
                            if (!NameMatch.isNamedClass(owner.cfg, className)) {
                                AutoSeal.add(owner.cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                            }
                            AgentLog.throttled("indy349:" + className,
                                    "[修349-W14 动态调用点整类封印] " + className.replace('/', '.') + " ← " + why349);
                            RulesDigest.appendInstantSeal(className, why349);
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修626-E · 2026-10-11】线程面**名单无关**：来自 mods 目录的第三方类（非库/非宿主包），
            //   即使不在点名名单里，也让它的 Thread.start() 被改写（threadOnlyView）。
            //   用户要求：「监控到线程就掐，守护线程是谁的都不放过」。
            //   只放线程面；exitGuard/技术守卫/Mixin 拦截等仍按点名（修562/566/568 的老坑）。
            boolean threadWide = false;
            if (owner.cfg.threadBlock || owner.cfg.threadMark) {
                try {
                    if (!BaneTransformer.isLibraryPackage(lower)) {
                        String src626 = BaneTransformer.codeSourceText(protectionDomain);
                        threadWide = src626.contains("/mods/") || src626.contains("\\mods\\");
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            AgentConfig procCfg = (prefixHit || autoScoped || (forceThirdParty && heavyOk) || (sealWanted273 && heavyOk)
                    || allReturnAutoHere || structuralHitHere)
                    ? owner.cfg
                    : (threadWide ? owner.cfg.threadOnlyView() : owner.cfg.callFixOnlyView());
            // 【修626-H】线程面池化：只在"来自 mods 目录的第三方类"上，把 Executors.new*/execute/submit
            //   改指 HookBridge 的哑火池（永不建线程 + 已完成 Future）。其余类（JDK/框架/库/点名之外的
            //   内容 mod 之外的路径）不受影响 —— 规则**不写进全局 callFixes**，只在这里临时并入。
            java.util.List<CallFix> fixes626 = fixes;
            if (threadWide) {
                try {
                    if (owner.POOL626 == null) {
                        java.util.ArrayList<CallFix> tmp = new java.util.ArrayList<CallFix>();
                        for (String r626 : AgentConfig.THREAD_FACE_POOL_BLOCKS) {
                            CallFix fx626 = CallFix.parse(r626);
                            if (fx626 != null && fx626.usable()) {
                                tmp.add(fx626);
                            }
                        }
                        owner.POOL626 = tmp;
                    }
                    if (!owner.POOL626.isEmpty()) {
                        java.util.ArrayList<CallFix> merged = new java.util.ArrayList<CallFix>(fixes.size() + owner.POOL626.size());
                        merged.addAll(fixes);
                        merged.addAll(owner.POOL626);
                        fixes626 = merged;
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // 【修626-W D1】先处理对手实体类的死亡链覆写（首载删方法；重转换按已加载形态删/改写为直调 super）
            //   【20261223】主机实测：对已加载且仍声明方法的类 retransform 删方法必抛
            //   UnsupportedOperationException，但回调照样发生（"回调=1"≠生效）。这里把承载类传给
            //   OverrideStripper，由它用反射核对已加载形态：仍声明⇒保留方法槽改方法体（重转换必过），
            //   已无⇒继续删（与首载一致）。
            byte[] preStrip = classfileBuffer;
            try {
                // 【20261223】重转换（classBeingRedefined!=null）时保护域可能为 null，用承载类的真实来源补判
                java.security.ProtectionDomain pdStrip = protectionDomain;
                if (pdStrip == null && classBeingRedefined != null) {
                    try {
                        pdStrip = classBeingRedefined.getProtectionDomain();
                    } catch (Throwable ignored) {
                    }
                }
                if (OverrideStripper.wanted(owner.cfg, className, classfileBuffer, pdStrip)) {
                    // 【20261225 · 04:00 局护栏】显式目标（structuralTargets/sealClasses/sealTargets/
                    //   stripOverrides/drill/剑命中档案）才剥读血/写血/判死四件；纯自动/隐式目标
                    //   （仅 mods+healthCheat 或 allReturnAuto 自动命中）保留 getHealth/setHealth/
                    //   isDeadOrDying/isAlive（保留自定义血量实现，防 omnimobs BossEntity 0 血复发）。
                    boolean explicitStrip = OverrideStripper.explicitTarget(owner.cfg, className);
                    byte[] stripped = OverrideStripper.strip(className, classfileBuffer, classBeingRedefined, explicitStrip);
                    if (stripped != null) {
                        classfileBuffer = stripped;
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            byte[] out = BytecodeEditor.process(classfileBuffer, procCfg, className, hooksOk, fixes626, loader, allReturnAutoHere);
            TransformOrder.mark(TransformOrder.P_EDIT);
            // 【修626-AQ · D】**封印前静态校验**：把改写后的字节丢进隔离加载器验一次
            //   （只定义不初始化，不跑 <clinit>、无副作用）——过不了就**放弃封印保游戏**，
            //   并记一笔"封印被校验否决"，改用容器摘除/语义击杀那条线处理它。
            try {
                // 【接手轮 2026-10-16 · 启动崩定因】★首次定义期间禁止隔离校验★
                //   实机事故（13:34/13:35 两次进不去游戏，栈顶实证）：
                //     LinkageError: loader 'TRANSFORMER' attempted duplicate abstract class definition
                //     for net.minecraft.world.entity.LivingEntity
                //     ← GameData.<clinit> ← BuiltInRegistries.<clinit> ← Bootstrap.m_135870_
                //   成因：PreSealVerify 用**父加载器**做隔离 defineClass，随后强制链接（解析签名），
                //   于是向游戏加载器索要**正在定义中的那个类**（自引用签名极常见）⇒ 重入 defineClass
                //   ⇒ duplicate definition ⇒ 启动崩。
                //   修法：类**已经在加载器里**时才做隔离校验（重定义/重转换，classBeingRedefined != null），
                //   首次定义期间一律跳过（校验的目的本就是"封印前验一遍"，重封场景才是主战场）。
                boolean preSealOk = true;
                if (out != null && out != classfileBuffer) {
                    if (classBeingRedefined != null) {
                        preSealOk = PreSealVerify.ok(owner.cfg, loader, className, out);
                    } else {
                        // 【修1050】审查 P1-13：首载也校验 —— 但只做**结构自检**（不 defineClass，
                        //   避免"duplicate class definition"崩启动），挡住 CP/方法表被写坏的事故。
                        try {
                            preSealOk = PreSealVerify.structureSane(out);
                        } catch (Throwable ignored) {
                            preSealOk = true;
                        }
                    }
                }
                if (out != null && out != classfileBuffer
                        && !BaneTransformer.R_PRESEAL_VERIFY.test(preSealOk)) {
                    // 【接手轮 · 复核 P1-2】**否决路径也必须取走本线程的封印记录**。
                    //   漏了这一步的后果：BytecodeEditor.process 记下的"前缀封印了哪些方法"会**残留到
                    //   下一个被处理的类**上 —— 那个类的 takeSealed626() 会把它一起取走，于是
                    //   SealGate.markSealedOnce / Fingerprints.record / SealAudit.noteSealed
                    //   全都记到**错误的类**头上（"这个类封过" ⇒ 之后越过自动豁免）。
                    java.util.List<String> dropped626 = BytecodeEditor.takeSealed626();
                    if (!dropped626.isEmpty()) {
                        String dot626 = className.replace('/', '.');
                        AgentLog.warn("[修626-AQ] 封印被静态校验否决 ⇒ 丢弃本类封印记录 " + dot626
                                + "：" + dropped626.size() + " 个方法（防止串到下一个类）");
                        ActionLedger.record("presealVeto", dot626 + "｜丢弃 " + dropped626.size() + " 个封印记录");
                    }
                    return null;
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修626-P】把"前缀封印封了哪些方法"记下来（否则永远看不出到底有没有封到）
            try {
                java.util.List<String> ps626p = BytecodeEditor.takeSealed626();
                if (!ps626p.isEmpty()) {
                    String dot626p = className.replace('/', '.');
                    AgentLog.info("[修626-P 前缀封印] " + dot626p + " 封 " + ps626p.size()
                            + " 个注入 handler ⇒ " + ps626p);
                    ActionLedger.record("prefixSeal", dot626p + " ⇒ " + ps626p);
                    // 【本轮修复】封过能力型方法（klassPtr/defineHiddenClass/safeEntity/直杀等）的类登记为“关键回封”，
                    //   重定义后不被重封节流/顽固退避跳过（见 SealGate.allowReseal）。
                    SealGate.markCriticalIfCapability(className, ps626p);
                    // 【修626-AL】记下"这个类封过" ⇒ 之后对手把它还原/重定义时，我们会**重新封印**
                    SealGate.markSealedOnce(className);
                    if (classBeingRedefined != null && !HiddenAccess.inHiddenTransform()) {
                        AgentLog.warn("[修626-AL 漂移即重封] " + dot626p
                                + " 运行期字节与封印不一致（对手重定义/还原）⇒ 已按封印版本重新封印："
                                + ps626p.size() + " 个方法");
                        ActionLedger.record("reseal", dot626p + "｜重转换时重新封印 " + ps626p.size() + " 个方法");
                    }
                    // 【修626-V A1】记下"这个目标封了多少方法"（对账单用）
                    SealAudit.noteSealed(owner.cfg, className, ps626p.size());
                    // 【修626-AM】把这批**方法名**记成"行为形状指纹" ⇒ 以后对手换类名也认得出来
                    try {
                        // 【20261227】全返回**自动**目标（allReturnAutoHere / via="全返回(自动):"）的封名
                        //   不进指纹：它封的是自动选中的第三方 API 类，方法名是普通 API 形状；记进指纹
                        //   会把同库其它类误判成“改名新类”（20:41 实机误封渲染/事件类，20:42 连通用数学库都命中）。
                        //   显式点名 / 混入 / 前缀等非自动条目仍照常学习。
                        java.util.List<String> fp626 = ps626p;
                        if (allReturnAutoHere) {
                            fp626 = new java.util.ArrayList<String>();
                            for (int fi = 0; fi < ps626p.size(); fi++) {
                                String fv = ps626p.get(fi);
                                if (fv != null && !fv.startsWith("全返回(自动):")) {
                                    fp626.add(fv);
                                }
                            }
                            AgentLog.detail("fpSkip", "自动全返回目标不进指纹："
                                    + className.replace('/', '.') + "（自动条目已剔除，保留 "
                                    + fp626.size() + " 条显式/混入封名）");
                        }
                        if (!fp626.isEmpty()) {
                            Fingerprints.record(fp626);
                        }
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:BaneTransformer");
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            if (out != null) {
                BaneTransformer.patchedClasses++;
                if (classBeingRedefined != null) {
                    BaneTransformer.retrofitPatched++; // 第31轮修60：补课时真的改写了这个类
                }
                if (dump) {
                    owner.dumpBytes(className + ".out", out);
                }
                // 【20261224 改血读锁·内联血闸】在登记基线/封印/复核**之前**并入血读闸门：
                //   钉住字节、基线字节、封印记忆、复核哈希、交回 JVM 的字节必须是同一份（带闸）。
                //   幂等：已带闸字节再处理返回 null；配置关/失败放行返回 null（保持原字节）。
                try {
                    byte[] healthOut = BaneTransformer.healthInline(owner.cfg, loader, className,
                            protectionDomain, classBeingRedefined, out);
                    if (healthOut != null) {
                        out = healthOut;
                        if (dump) {
                            owner.dumpBytes(className + ".health", out);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 【20261224 玩家参数闸】同样在登记/封印/钉住之前并入最终字节（幂等；只插 void/原始类型返回的
                //   玩家参数方法；随后登记基线/封印/复核都取这份最终字节）。
                try {
                    byte[] guardedOut = BaneTransformer.playerArgGuardInline(owner.cfg, loader, className,
                            pdCft, classBeingRedefined, out);
                    if (guardedOut != null) {
                        out = guardedOut;
                        if (dump) {
                            owner.dumpBytes(className + ".guard", out);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 【20261224 回响对等】clinitCatch/fmlSink/modelFallback/fieldProtect 同口径并入最终字节后再登记。
                try {
                    byte[] echoOut = BaneTransformer.echoInline(owner.cfg, loader, className,
                            pdCft, classBeingRedefined, out);
                    if (echoOut != null) {
                        out = echoOut;
                        if (dump) {
                            owner.dumpBytes(className + ".echo", out);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 【修386-W38】封印生效校验：把“改写后的字节”哈希登记下来（世界就绪后复核它是否还在）
                try {
                    if (NameMatch.isNamedClass(owner.cfg, className)) {   // 【审查 P1-5】统一判据
                        SealVerify.record(className, out);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 【修396】改写出口台账：登记“我方主动改写过这个类”，供 W45 自身自证区分「预期自我改写 / ⚠可疑」
                try {
                    SelfLedger.noteModified(className, "agent 改写（封印/反转/补写出口）");
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                AgentLog.detail("class", "已改写：" + dot); // 【第32轮修208】折叠
                owner.cacheBaseline(loader, className, out);
                // [626-CM] Remember the sealed bytes so identical redefinitions cost nothing.
                SealGate.rememberSealed(className, out);
        return out;
            }
            // 【修1050】★审查 P0-5：剥离成果必须交回 JVM★
            //   旧实现：OverrideStripper 把 classfileBuffer 换成了"删掉 hurt/getHealth/die 覆写"的字节，
            //   但 BytecodeEditor.process 在"没有可封印/可修复方法"时返回 null（纯实体类常见），
            //   而这里直接 return null ⇒ **JVM 用原始字节** ⇒ 剥离白做 ⇒ 对手 hurt() 恒 false、getHealth() 恒 20，
            //   与实机"[修899 改血计划] ExternalModEntity‖读血覆写/判死覆写"＋"血写 0 却站着不死"完全对应。
            if (classfileBuffer != preStrip) {
                BaneTransformer.patchedClasses++;
                if (classBeingRedefined != null) {
                    BaneTransformer.retrofitPatched++;
                }
                if (dump) {
                    owner.dumpBytes(className + ".stripped", classfileBuffer);
                }
                try {
                    SelfLedger.noteModified(className, "agent 剥离死亡链覆写（OverrideStripper 直返）");
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                AgentLog.info("[修1050 剥离直返] " + dot
                        + " ⇒ 死亡链覆写已处理（首载=删方法；重转换=按已加载形态删/改写为直调 super）"
                        + "并**把处理后的字节交回 JVM**（无其它改写也能生效；重转换不增删方法）");
                ActionLedger.record("stripOnly", dot + "｜剥离字节直接交回");
                // 【20261224 改血读锁·内联血闸】剥离直返（BossEntity 走的就是这条）同样先并入血读闸门，
                //   再登记基线与封印记忆：否则剥覆写后的直返字节不带闸，或被主变换/顺序覆盖后永远读回假血。
                try {
                    byte[] healthStripped = BaneTransformer.healthInline(owner.cfg, loader, className,
                            protectionDomain, classBeingRedefined, classfileBuffer);
                    if (healthStripped != null) {
                        classfileBuffer = healthStripped;
                        if (dump) {
                            owner.dumpBytes(className + ".stripped.health", classfileBuffer);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 【20261224 玩家参数闸】剥离直返路径同样并入最终字节（幂等）。
                try {
                    byte[] guardedStripped = BaneTransformer.playerArgGuardInline(owner.cfg, loader, className,
                            pdCft, classBeingRedefined, classfileBuffer);
                    if (guardedStripped != null) {
                        classfileBuffer = guardedStripped;
                        if (dump) {
                            owner.dumpBytes(className + ".stripped.guard", classfileBuffer);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 【20261224 回响对等】剥离直返路径同样并入 clinitCatch/fieldProtect（幂等）。
                try {
                    byte[] echoStripped = BaneTransformer.echoInline(owner.cfg, loader, className,
                            pdCft, classBeingRedefined, classfileBuffer);
                    if (echoStripped != null) {
                        classfileBuffer = echoStripped;
                        if (dump) {
                            owner.dumpBytes(className + ".stripped.echo", classfileBuffer);
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                // 与 out 分支同口径：点名类的封印复核登记也取**最终带闸字节**（否则复核把带闸运行期字节误判漂移）。
                try {
                    if (NameMatch.isNamedClass(owner.cfg, className)) {
                        SealVerify.record(className, classfileBuffer);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                owner.cacheBaseline(loader, className, classfileBuffer);
                SealGate.rememberSealed(className, classfileBuffer);
                return classfileBuffer;
            }
            owner.cacheBaseline(loader, className, classfileBuffer);
            return null;
        } catch (IllegalClassFormatException icfe161) {
            // 【第32轮修161】自保护等场景抛出的 IllegalClassFormatException 必须外抛：
            // 吞掉=“操作照样执行（只是我们没改字节）”；抛出去才能让对手的 retransform 整体失败。
            throw icfe161;
        } catch (Throwable t) {
            AgentLog.error("transform 异常（放过 " + className + "）", t);
            return null;
        }
    
    }
}
