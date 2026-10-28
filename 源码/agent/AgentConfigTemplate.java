package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;

/**
 * 【CR85g · roadmap 4.1】配置**默认模板**的写出（从 {@link AgentConfigLoader} 再拆一层）。
 *
 * <p>搬的是 {@code writeDefault()} / {@code writeKeyManifest()} / 两个 {@code join()}。
 * 它们只依赖 {@code AgentConfig} 的 public 常量，不碰运行时状态 ⇒ 拆出来最安全。
 */
final class AgentConfigTemplate {

    private AgentConfigTemplate() {
    }

    static void writeDefault(File f) {
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            PrintWriter w = new PrintWriter(new FileWriter(f));
            w.println("# ===== TerminalBane 硬拦截 agent 配置（修改后重启游戏生效） =====");
            w.println("# 总开关");
            w.println("enabled=true");
            w.println("# 追加的对手类前缀（可选；逗号分隔，contains 匹配；默认空 —— 不内置任何对手名单）");
            w.println("extraPrefixes=");
            w.println("learnOpponentJars=true");      // 【审查 P0-3】补进默认模板（原来没有 ⇒ 从没被读）
            w.println("omnimobsHandlerSeal=true");   // 【兼容】封印 omnimobs 的 4 个 LivingEntity handler（防登录崩）
            w.println("opponentJarAllReturn=false");
            w.println("mixinSealNeedsAttribution=true");
            w.println("# 在第三方类里被强制“返回默认值”的方法名（逗号分隔）");
            w.println("sealMethods=" + join(AgentConfig.DEFAULT_SEAL_METHODS));
            w.println("# 整类封印：类名 contains 命中时，该类除构造器/静态初始化外全部方法封印（逗号分隔，慎用）");
            w.println("sealClasses=");
            w.println("# 【第32轮修91】结构全返回（默认关）：structuralTargets 命中类里的 void/boolean 方法恒返回（学 AllReturnPatch，收窄版）");
            w.println("allReturnStructural=false");
            w.println("structuralTargets=");
            w.println("# 【修300 · All-return 接线 B 路线】对手「守卫/表对象」自动哑火：判据=第三方来源 × 形状[守卫词+容器词]");
            w.println("#   ⇒ 进「类级封印」管线（非构造方法恒返回默认值）⇒ 对手的 Safe*/Protected*/*Guard* 表天生是**空表**（低风险）");
            w.println("#   关法：tableSilence=false（改完重启）。命中数超 tableSilenceMax ⇒ 只记账不改写（防判据写宽）");
            w.println("tableSilence=false");
            w.println("tableSilenceMax=32");
            w.println("# 【修300】词表可覆盖（逗号分隔；留空=内置默认）。守卫词默认 safe/protect/guard/shield/seal/clone/copy/twin/mirror/backup/fallback");
            w.println("#   容器词默认 map/table/cache/set/list/data/struct/pool/holder/store/...");
            w.println("tableSilenceGuardWords=");
            w.println("tableSilenceBoxWords=");
            w.println("# 【修302】渲染事件回调方法级哑火：第三方类里形参含 Render*Event 的方法（@SubscribeEvent）⇒ 恒返回默认值");
            w.println("#   （对手把假模型画在渲染回调里、不走实体系统 ⇒ 登记闸门/幽灵清除/类型连坐都够不着；默认开）");
            w.println("#   关法：renderSilence=false；renderSilenceAll=true ⇒ 放开“渲染形状词”这层（一律哑火）");
            w.println("renderSilence=true");
            w.println("renderSilenceAll=false");
            w.println("renderSilenceMax=48");
            w.println("# 【修304/305】对手 coremod 补丁器旁路：第三方「纯 ASM 补丁器」类（父链含 ClassVisitor/MethodVisitor）整类旁路");
            w.println("#   ⇒ visit* 返回 null ⇒ ASM 跳过 ⇒ 补丁不插入（拔 mixin / 假活 isAlive+health / 渲染钩 / 服务端钩一并失效）");
            w.println("#   默认只掐高危（扫该类 jar 字节关键词）；关法：patcherSilence=false；patcherSilenceAll=true ⇒ 所有第三方 ASM 补丁器一律旁路");
            w.println("patcherSilence=true");
            w.println("patcherSilenceAll=false");
            w.println("patcherSilenceMax=24");
            w.println("# 【车45CZ · 修574】渲染链注入点名：对 LevelRenderer/GuiGraphics/BossHealthOverlay/EntityRenderDispatcher");
            w.println("#   取运行期真实字节（就绪后、≥120s 一次、每轮只抓 1 个）扫外部引用候选 ⇒ 点名留证；关法：renderChainAudit=false");
            w.println("renderChainAudit=true");
            w.println("# 【车45DH · 修579】渲染链注入封堵：点名命中 token 时按根包安装「目标侧哑火」规则＋主动补课；关法：renderChainSeal=false");
            w.println("renderChainSeal=true");
            w.println("# 【车45DJ · 修581】JVMTI 自保：探针检出异常自动重挂 transformer；FFM 形态审计独立探针；关法：jvmtiSelfGuard=false / ffmFormProbe=false");
            w.println("jvmtiSelfGuard=true");
            w.println("ffmFormProbe=true");
            w.println("# 【车45DO · 修585】BootHeal：检出快速重启/风暴 ⇒ 就绪后重挂 transformer＋写点名范围快照；关法：bootHeal=false");
            w.println("bootHeal=true");
            w.println("# 【车45DS · 修588】FFM 反制降级：在案/点名类 invokeExact/downcall 调用点改名降级；关法：ffmDowngrade=false");
            w.println("ffmDowngrade=false");
            w.println("# 【车45EA · 修592】FFM 反抗升级：降级类被回改/重载 ⇒ 升级整类封印（默认开；关法：ffmDowngradeEscalate=false）");
            w.println("ffmDowngradeEscalate=true");
            w.println("# 【修308】原版类里的「非白名单调用点」＝ coremod 注入痕 ⇒ 原地哑火（堆栈等价；只对 net/minecraft/** 生效）");
            w.println("#   用途：让「主动反注入」也能看见 coremod（老判据只认 Mixin 的 handler$）；关法：vanillaThirdPartyNeuter=false");
            w.println("#   ownerWhitelistExtra：追加白名单（逗号分隔，斜杠形式），万一良性库被误判可自行加白");
            w.println("vanillaThirdPartyNeuter=false");
            w.println("# 【修314-B】调用点替换试点（HookBridge 桥）：被拔 mixin 的关键闸门**上移到调用点**（桥内做条件判断）");
            w.println("#   桥覆盖（修314-B）：EntityLookup.add → HookBridge.tbEntityAdd；ClassInstanceMultiMap.add → HookBridge.tbMultiMapAdd");
            w.println("#   桥覆盖（修315）：addFreshEntity(m_7967_)/m_143334_/EntitySection.m_188346_/EntityTickList.m_156908_/addNewEntityWithoutEvent/m_157538_");
            w.println("#   桥覆盖（修316 · 移除链）：Entity.m_142467_(setRemoved)/PersistentEntitySectionManager.m_157533_(removeEntity)/EntityLookup.m_156822_(remove)");
            w.println("#   桥覆盖（修317 · 实体回调接口点）：LevelCallback.m_141983_（invokeinterface ⇒ 等长 nop nop 改写）");
            w.println("bridgeGuards=true");
            w.println("# 【修319】桥替换预检：证明得了“运行时可解析原方法”才改写调用点（关法=false，回到“先替换 + 三层查找兜”）");
            w.println("bridgePrecheck=true");
            w.println("# 【CR88b · A2】字段写重定向：第三方直写我方配置字段（AgentConfig/BaneConfig 的 PUTSTATIC/PUTFIELD）⇒ 丢弃；");
            w.println("#   点名对手类里的 Field.set* ⇒ 改指 HookBridge 写闸（只拦我方字段，其余原样转调）。关法=false");
            w.println("fieldWriteGuard=true");
            w.println("# 【CR88c · A1】字段读重定向：永爱 FieldHandler.getField → 真实字段直读；第三方读我方配置字段 ⇒ 默认值。关法=false");
            w.println("fieldReadGuard=true");
            w.println("ownerWhitelistExtra=");
            w.println("# 替换第三方对 System.exit / Runtime.halt / Runtime.exit 的调用（防对方关游戏）");
            w.println("exitGuard=true");
            w.println("# 拦截第三方类发起的 Thread.start");
            w.println("threadBlock=true");
            w.println("# 线程标记");
            w.println("threadMark=true");
            w.println("# 第31轮修53：自动扩大守卫范围（把“来自 mods 目录的类”纳入退出/线程/技术守卫，无需名单）");
            w.println("autoScope=true");
            w.println("# 日志文件");
            w.println("logFile=" + AgentConfig.DEFAULT_LOG);
            w.println("# 详细日志（排查时开）");
            w.println("# 【CS43】verbose=true 时：写出 AgentLog.detail 的**明细日志**（默认折叠不写）");
            w.println("verbose=false");
            w.println("# 【第32轮修208】简洁日志：逐类明细折叠为“汇总行”（默认 true；排查设 false 展开明细）");
            w.println("quietRewriteLogs=true");
            w.println("# 【第32轮修213】已加载原生库（.so）审计：枚举 /proc/self/maps + 扫 mods 内嵌原生库（默认开）");
            w.println("injectSweep=true");
            w.println("injectSweepIntervalMs=30000");
            w.println("nativeAudit=true");
            w.println("neutralizeEnemyTransformers=true");
            w.println("nativeAuditIntervalMs=30000");
            w.println("nativeAuditModsScan=true");
            w.println("# 【第32轮修224·紧急】默认 false：FCL 把 libraries/游戏 jar 都放 /storage ⇒ “可写目录”判据会整体误判（曾致闪退）；只在确认有“包名伪装”时才开");
            w.println("originTriple=true");   // 【修626-CC】原来写 false ⇒ 新配置会把"来源三证"防御关掉 ✗
            w.println("# 【第32轮修215】引导域降信任：bootstrap 域出现非框架类 → 列为不信任源，整体按第三方处理");
            w.println("bootstrapDistrust=true");
            w.println("# 【第32轮修215】动态定义审计：LambdaMetafactory / Lookup#defineClass / Unsafe#defineClass → 记来源类");
            w.println("dynamicAudit=true");
            w.println("# 【第32轮修215】Mixin 形态审计：是 Mixin 却不带 handler$（@Overwrite/自研注入）→ 记一条");
            w.println("mixinShape=true");
            w.println("# 【第32轮修216】保活源定向加固：读 mod 写的 terminalbane-lifesources.txt，承载物整体按第三方处理");
            w.println("lifeSourceTargets=true");
            w.println("# 【第32轮修225】方法级断链：把 mod 定位到的“重建动作”按调用点哑火（断它复活链）");
            w.println("lifeSourceMethodCut=true");
            w.println("# 【第32轮修226】总线审计：记录“会调用 EventBus.unregister 的第三方类”（拔线嫌疑人）");
            w.println("busAudit=true");
            w.println("# 【第32轮修217】反探测记账：第三方类含我方标识串（com/terminalbane、tb_game_ready 等）→ 记来源");
            w.println("antiProbe=true");
            w.println("# 【第32轮修219】原生层守卫：审计可写目录/(deleted) 的已加载 .so → 不信任名单（配 tbLoad 拦截 System.load）");
            w.println("nativeGuard=true");
            w.println("# 【第32轮修220】@Overwrite 封堵：是 Mixin 却不带 handler$ → 按注入源根包安装“目标侧（原版/Forge）调用点哑火”");
            w.println("overwriteSeal=true");
            w.println("# 【第32轮修221】安装后主动补课：规则装好就把已加载且引用该注入源的框架类 retransform 一遍（默认 true）");
            w.println("injectRetrofit=true");
            w.println("# 额外可信路径前缀（逗号分隔；默认空）");
            w.println("nativeAuditAllow=");
            w.println("# ——技术拦截（第27轮，界面【硬拦截C/D】页）——");
            w.println("techMaster=true");
            w.println("# 第31轮修46：自动检测模组并自动拦字节码（结构性判据：容器子类 ⇒ 哑火其“阻断判断”）");
            w.println("autoWrapGuard=true");
            w.println("autoWrapLog=true");
            w.println("# 第31轮修51：拦截 Mixin注入（把第三方 handler$* 调用哑火；mixinGuardAllow 里的子串除外）");
            w.println("mixinGuard=true");
            w.println("# 【车45CL ·修566】点名范围（默认 true = 安全侧）：只对 mixinGuardDrillMods（空则自动从 drillTargets 推导）的目标动手");
            w.println("#   true  ⇒ 名单外第三方（内容 mod / 友军）的 handler$ 一律不碰（旧行为会把内容 mod 的渲染链拔掉 ⇒ 物品图标空白）");
            w.println("#   false ⇒ 旧行为：所有第三方 handler$ 一律哑火");
            w.println("mixinGuardOnlyDrill=true");
            w.println("# 【车45CO ·修568】攻击面类机制的通用「点名范围」（默认 true = 只对点名目标动手）");
            w.println("#   管：autoScope（重型守卫）/ bridgeGuards（改写原版调用点）/ modTickSeal（封第三方每 tick 回调）");
            w.println("#       / techMaster（技术拦截：System.load / Runtime.exec / Class.forName / File.delete …）/ neutralizerWatch（封第三方 transformer）");
            w.println("#   false ⇒ 旧行为：对所有第三方动手（共存环境下会误伤内容 mod）");
            w.println("# 【CS47】pipelineReorder=false 时：启动期不抢 transformer 管道末位（排障/自测建议关，防类定义冲突）");
            w.println("pipelineReorder=true");
            w.println("# 【CS46】vanillaHostSeal=true 才允许封印原版宿主类（LivingEntity 等）；默认 false=禁止（防启动崩）");
            w.println("vanillaHostSeal=false");
            w.println("onlyDrillScope=true");
            w.println("# 点名范围内的 modid 段（逗号分隔；空 = 自动从 drillTargets 推导，例：forever_love_sword,mcreator,echoesoflegend）");
            w.println("mixinGuardDrillMods=");
            w.println("# 第31轮修55：调用点哑火遇到“实参槽位过多”会失败 ⇒ 改为直接封印 handler 方法体（恒返回默认值）");
            w.println("mixinSeal=true");
            w.println("# 第31轮修58：封印第三方 mod 的“每 tick 事件回调”（判据=参数类型含 net/minecraftforge/event/TickEvent）");
            w.println("modTickSeal=true");
            w.println("# 注意：这里不要放 minecraft/forge —— 对手的类住在 net.minecraft.<她的包> 下，会被一起放过");
            w.println("modTickSealAllow=terminalbane,tb,fcl");
            w.println("# 第32轮修105：封锁第三方 Unsafe（getUnsafe()/theUnsafe → 哑火；默认关，开启后对之后加载的第三方类生效）");
            w.println("blockThirdPartyUnsafe=false");
            w.println("# 第31轮修60：全量原版补课（retransform 所有已加载的 net.minecraft.* 类，拿到“注入之后”的字节码）");
            w.println("retrofitVanilla=true");
            w.println("retrofitDelayMs=20000");
            w.println("retrofitIntervalMs=60000");
            w.println("retrofitBatch=40");
            w.println("retrofitPauseMs=60");
            w.println("# 注意：必须含 tb（我们自己的处理器形如 handler$zzh000$tb$setPosRaw）");
            w.println("mixinGuardAllow=terminalbane,tb,fcl,forge,minecraft,mio,cpw,fml,spongepowered");
            w.println("# 第31轮修11：反注入 / 字节码还原（缓存基准字节码；被重定义 → 还原）");
            w.println("restoreClasses=true");
            w.println("# 【第32轮修88】自保护：拒绝对 com.terminalbane.*（mod+agent）的重定义/重转换");
            w.println("protectSelf=true");
            w.println("# 【第32轮修89】命令解锁：把「任何人取消 CommandEvent」的调用点哑火（/say 等不再被第三方吞掉）");
            w.println("blockCommandCancel=true");
            w.println("# 【第32轮修95】屏幕白闪抑制：把「任何第三方 ScreenFlash 类对 setScreenFlash 的调用」哑火（全屏白覆盖不再出现）");
            w.println("screenFlashGuard=true");
            w.println("# 【第32轮修159/160】永爱“类还原器/军火库”封印：restore 链入口恒空 + WzzNative 危险直呼哑火");
            w.println("restorerSeal=true");
            w.println("# 【第32轮修161】防篡改/心跳/完整性：守卫降级需界面令牌（tbGuardToken 由 mod 自动带）；心跳 + jar 完整性巡检");
            w.println("transformerHeartbeat=true");
            w.println("heartbeatIntervalMs=3000");
            w.println("integrityAudit=true");
            w.println("# 【第32轮修166】文件护卫：第三方 NIO 删除/移动我方文件 → 拦（Files.delete/deleteIfExists/move）");
            w.println("fileGuard=true");
            w.println("# 【第32轮修167】线程池守卫：第三方 Executors.new* / ForkJoinPool.execute|submit|invoke → 拦（默认开；伤到正常 mod 可设 false）");
            w.println("poolGuard=true");
            w.println("instrGuard=true");
            w.println("# 【第32轮修169】自我基线：我方类被加载期改写 → 还原 jar 原版字节（默认开）");
            w.println("selfBaseline=true");
            w.println("# 【第32轮修170】类定义封锁：第三方 defineClass 全形态 → 拦（默认开）");
            w.println("defineGuard=true");
            w.println("# 【第32轮修173】反侦察审计：第三方引用我方命名空间 → 日志+计数（默认开）");
            w.println("counterIntel=true");
            w.println("guardNative=true");
            w.println("guardJna=true");
            w.println("guardUnsafe=true");
            w.println("guardAsm=true");
            w.println("guardJavassist=true");
            w.println("guardClassLoader=true");
            w.println("guardModLauncher=true");
            w.println("guardMixin=true");
            w.println("# 严格阻断模式（危险项直接拒绝，默认关）");
            w.println("# 【CS42】strictBlock **未接线**：改它不改变任何行为（详见字段注释）");
            w.println("strictBlock=false");
            w.println("# 调用点替换前的 HookBridge 可解析闸门（修5：服务层类必须跳过；默认开，不建议关）");
            w.println("resolveGate=true");
            w.println("# 剑 mod 的 mods 目录（agent 启动时检查这里有没有未禁用的 terminalbane*.jar；没有则整体静默）");
            w.println("modsDir=/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods");
            w.println("# ——第28轮修18：调用点修复（原版类里被对手注入的坏调用）——");
            w.println("# 语法：<类过滤>#<owner>|<方法>|<描述>=<动作>；多条用 ~ 分隔；NEUTER=原地哑火（堆栈等价）");
            w.println("#   类过滤：逗号分隔子串(contains) 或 * ；owner 子串匹配；方法/描述 精确或 *");
            w.println("callFixes=" + join(AgentConfig.DEFAULT_CALL_FIXES, AgentConfig.CALL_FIX_SEPARATOR));
            w.println("# 【CS36】callFixOff=true 时：调用点修复整层关闭（A/B 用；内置默认规则也一并丢弃）");
            w.println("callFixOff=false");
            w.println("# 调试：dump 这些类(子串,逗号分隔)的原始/改写后字节码到 dumpDir（空=不 dump）");
            w.println("dumpClasses=");
            w.println("dumpDir=/storage/emulated/0/FCL/tb_dump");
            // 【车45ED ·修594】模板补齐：31 个「读有模板无」键中除 tbGuardToken 外的 30 个（值=字段默认）
            w.println("# 【车45ED ·修594】模板补齐（以下键原本只在读取侧存在，现随新文件一并生成）");
            w.println("attachGuard=true");
            // 【修627 · A3 补口】Unsafe 枚举式获取封锁（class 字面量 + getDeclaredFields 绕过 forName/theUnsafe/getUnsafe 三道闸）
            w.println("unsafeEnumGuard=true");
            // 【修628 · A1 补口】实体存储写闸：第三方类里换 byId/byUuid/entityMap/position… 引用 → 丢弃
            w.println("entityStoreWriteGuard=true");
            // 【修633】自证扫描总闸（W45/W47/W55/W52；默认关=尊重修520 降载，需要取证时打开）
            w.println("auditSweep=false");
            w.println("coremodRegistryLog=true");
            w.println("entityGuardBypass=true");
            w.println("heldNsExtra=");
            w.println("heldExempt=false"); // 【修626-R】451 豁免总闸（默认 false=取消）
            w.println("preReadyDefense=true"); // 【修626-U】就绪前防线（默认 true）
            w.println("autoSealInjected=true"); // 【修626-AA】反向点名（默认 true）
            w.println("stripOverridesAuto=true"); // 【修626-AB】D1 自动点名实体类（默认 true）
            w.println("startupPrefixScan=false"); // 【修626-AC】启动期扫 jar（默认关：反向点名已替代）
            w.println("# 【CS43】antiPurge=false 时：不做「配置防改写回」（允许运行中直接改配置并生效；做 A/B 时建议关）");
            w.println("antiPurge=true");
            w.println("fingerprintSeal=false"); // 【修626-AM】按形状指纹追封改名的类
            w.println("fingerprintTokens="); // 【修626-AM】指纹人工种子（方法名，逗号分隔）
            w.println("noRetreatCritical=true"); // 【修626-AM】分级退让：恢复机/容器/实体类绝不退让
            w.println("behaviorSeal=true"); // 【修626-AP】A：行为级追封（不靠名字）
            w.println("preSealVerify=true"); // 【修626-AQ】D：封印前静态校验（防一碰就崩）
            w.println("crashAutoExclude=true"); // 【修626-AS】A：崩溃感知自愈（上次硬终止 ⇒ 不再封印那几个类）
            w.println("crashRecentMax=8"); // 【修626-AS】A：纳入"不再封印"的最近目标个数
            w.println("noSealTtlHours=24"); // 【修626-AT】1：不再封印的时效（小时）
            w.println("noSealStrikes=2"); // 【修626-AT】1：连续崩几次才永久免封
            w.println("trustPublicFlags=false"); // 【修626-AY F2】是否信任公开目录的 disarm/noseal（默认否）
            w.println("jarPreflight=true"); // 【修626-BB】开箱自检：点名读不出 mods.toml 的 jar
            w.println("# 【修626-BC】永不触碰名单（追加；内置已含 com/electronwill/ net/minecraftforge/ cpw/mods/ org/spongepowered/ java/ 等）");
            w.println("neverTouch=");
            w.println("neverTouchDefault=true");
            w.println("logMaxLines=3000"); // 【修626-BE】一局日志行数上限（防刷屏）
            w.println("safeMode=false"); // 【修626-BI】安全模式：只记录不干预（进不了游戏时打开它）
            w.println("proposeOnly=true"); // 【修626-BJ】默认提议制：自动判据只提议、由界面批准
            w.println("interceptionTier=2"); // 【CR86a】拦截档位（与 mod 侧同名同刻度）：0 观测 / 1 防御 / 2 标准
            w.println("refSealOpponents=false"); // 【修626-CI】默认不解禁引用封印（封了对方拿 null 会崩游戏）
            w.println("autoSealNeedsApproval=true"); // 【修626-CS】反向点名等自动封印路径也走提议制（写 false 恢复"学到即封"）
            w.println("stripOverrides=net/minecraft/FantasyBoundary/entity/yukari/Yukari"); // 【修626-W D1】要剥死亡链覆写的类
            w.println("hiddenAudit=true");
            w.println("hiddenClassLog=true");
            w.println("indexTtlMs=5000");
            w.println("indyCallsiteLog=true");
            w.println("indyHardSeal=false");
            w.println("interceptWhile=true");
            w.println("interfereRules=true");
            w.println("lambdaSentinel=true");
            w.println("lateSweep=true");
            w.println("manualEditTrust=true");
            w.println("neutralizerWatch=true");
            w.println("pseudoInstrSeal=true");
            w.println("rebuildSilence=false");
            w.println("rebuildSilenceOnlyDrill=false");
            w.println("reflectGuard=true");
            w.println("reflectNames=");
            w.println("retrofitFullScan=false");
            w.println("retrofitReadyTimeoutMs=600000");
            w.println("retrofitRequireWorld=true");
            w.println("sealEmergencyRewrite=true");
            w.println("sealTargets=");
            w.println("vanillaRefAudit=true");
            w.println("watchBatch=4");
            w.println("watchForceEvery=10");
            w.println("watchIntervalMs=120000");
            w.println("watchSettleMs=15000");
            w.close();
        } catch (Throwable ignored) {
            // 配置写不出来也不影响 agent 用内置默认值运行
        }
    }

static void writeKeyManifest(String cfgPath) {
        try {
            java.io.File f = new java.io.File(cfgPath);
            if (!f.isFile()) {
                return;
            }
            java.util.TreeSet<String> keys = new java.util.TreeSet<String>();
            for (String ln : java.nio.file.Files.readAllLines(f.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                String t = ln == null ? "" : ln.trim();
                if (t.length() == 0 || t.startsWith("#") || t.startsWith("//")) {
                    continue;
                }
                int e = t.indexOf('=');
                if (e > 0) {
                    keys.add(t.substring(0, e).trim());
                }
            }
            java.io.File out = new java.io.File(StateDir.dir(), "terminalbane-agent-keys.txt");
            StringBuilder sb = new StringBuilder();
            sb.append("# 本 agent 认识的配置键（每行一个）—— 由 agent 自动生成于 ")
                    .append(new java.util.Date()).append('\n');
            for (String k : keys) {
                sb.append(k).append('\n');
            }
            java.nio.file.Files.write(out.toPath(),
                    sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

private static String join(String[] arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(arr[i]);
        }
        return sb.toString();
    }

private static String join(String[] arr, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(arr[i]);
        }
        return sb.toString();
    }
}
