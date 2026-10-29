package com.terminalbane.client;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 【车45BH ·修552】**手段翻译器**：把 agent/mod 的英文键名翻成中文人话，让界面不用看天书。
 *
 * <p>用法：{@code KeyNames.cn("mixinSeal")} → {@code "Mixin 封印（拦第三方 Mixin 手段）"}；
 * 没收录的键走「小词表逐段翻译」兜底（guardUnsafe → 「守护·Unsafe 句柄面」），
 * 再兜不住就原样返回键名（界面不会出现空白）。
 */
public final class KeyNames {

    private KeyNames() {
    }

    /** 精确词表：键 → 「中文名｜一句话说明」。 */
    private static final Map<String, String> EXACT = new LinkedHashMap<String, String>();
    /** 单词表（逐段翻译兜底）。 */
    private static final Map<String, String> TOKEN = new HashMap<String, String>();

    static {
        // ---------------- agent 侧 ----------------
        EXACT.put("enabled", "总开关（agent 本体）｜关掉=整个 Java 注入层停工");
        EXACT.put("exitGuard", "拦「退出游戏」调用｜第三方 mod 喊 System.exit 时被拦住");
        EXACT.put("threadBlock", "拦线程操作｜拦第三方 stop/suspend 我方线程（影响别人，已关）");
        EXACT.put("threadMark", "线程改名标记｜只标记不拦（轻量）");
        EXACT.put("strictBlock", "严格模式｜把危险 JDK 调用一律拒绝（对其它 mod 最凶的一项）");
        EXACT.put("mixinGuard", "Mixin 手段守护｜盯第三方 Mixin 的注入行为");
        EXACT.put("mixinSeal", "Mixin 封印｜直接把第三方的 Mixin 类封印（影响别人，已关）");
        EXACT.put("modTickSeal", "mod tick 封印｜封第三方每帧逻辑入口");
        EXACT.put("pseudoInstrSeal", "伪仪器面封印｜封第三方自造的 " + com.terminalbane.core.SensitiveText.join("Instr", "umentation"));
        EXACT.put("interceptWhile", "死循环拦截｜改写第三方类的 if/while（动别人字节码）");
        EXACT.put("reflectGuard", "反射链拦截｜第三方反射到危险类就哑火");
        EXACT.put("attachGuard", "Attach 拦截｜封第三方自附着 JVM（永爱自救链，已放行）");
        EXACT.put("vanillaRefAudit", "原版类引用审计｜听原版类里冒出非框架引用");
        EXACT.put("entityGuardBypass", "实体表保护·放行｜破解别人的“不能移除”保护");
        EXACT.put("hiddenAudit", "隐藏类审计｜听第三方 defineHiddenClass 小动作");
        EXACT.put("restorerSeal", "类还原器封印｜封对手把类还原回去的手段（永爱已放行）");
        EXACT.put("protectSelf", "自我保护｜防对手改我方开关/字段");
        EXACT.put("autoScope", "自动挂类范围｜自动决定要盯哪些类");
        EXACT.put("blockCommandCancel", "拦命令取消｜阻止第三方取消命令");
        EXACT.put("screenFlashGuard", "屏幕闪白守护｜防对手糊屏");
        EXACT.put("guardNative", "守护·原生调用｜拦 JNI/native 面（对第三方最敏感）");
        EXACT.put("guardJna", "守护·JNA｜拦 JNA 本地调用");
        EXACT.put("guardUnsafe", "守护·Unsafe 句柄｜拦 Unsafe 内存/类操作");
        EXACT.put("guardAsm", "守护·ASM 字节码｜拦第三方用 ASM 改类");
        EXACT.put("guardJavassist", "守护·Javassist｜拦第三方用 Javassist 改类");
        EXACT.put("guardClassLoader", "守护·类加载器｜拦自家类加载器被借用");
        EXACT.put("guardModLauncher", "守护·ModLauncher｜拦第三方动 FML 启动链");
        EXACT.put("guardMixin", "守护·Mixin｜拦第三方 Mixin 运行时");
        EXACT.put("resolveGate", "解析闸门｜类/资源解析时插一道检查");
        EXACT.put("blockThirdPartyUnsafe", "拦第三方 Unsafe｜直接掐掉别人的 Unsafe 面（曾致对手mod崩）");
        EXACT.put("transformerHeartbeat", "转换器心跳｜防我方 transformer 被摘（自身防拆）");
        EXACT.put("integrityAudit", "完整性巡检｜比对 jar 字节有没有被人改");
        EXACT.put("fileGuard", "文件守护｜盯关键配置文件被改");
        EXACT.put("poolGuard", "线程池守护｜盯线程池被换成别人的");
        EXACT.put("instrGuard", "仪器面守护｜防 " + com.terminalbane.core.SensitiveText.join("Instr", "umentation") + " 被抢（已关）");
        // 【车45DI · 修580】新手段的界面文案（AutoPages 反射自动列出，这里只给可读标签）
        EXACT.put("syncTypeGuard", "同步槽类型守卫｜任何写入者类型不符即拒写＋写入者取证（修573）");
        EXACT.put("bossBarGate", "Boss 条点名闸｜在案目标血条：服务端拒加＋客户端拦直发包（修574/576）");
        EXACT.put("writerTrace", "写入者取证｜移除/槽位/包/属性/效果 采样「谁在写」（修577）");
        EXACT.put("clientDirectGate", "直包闸·扩包型｜在案类型的同步数据/装备包直接取消（修579）");
        EXACT.put("renderChainAudit", "渲染链点名｜渲染/HUD 宿主运行期字节扫外部引用（修574-B）");
        EXACT.put("renderChainSeal", "渲染链封堵｜命中 token 即安装目标侧哑火＋补课（修579）");
        EXACT.put("selfBaseline", "自身基线｜给我方关键值打基线");
        EXACT.put("defineGuard", "类定义守护｜拦别人偷偷 defineClass");
        EXACT.put("counterIntel", "反情报｜反侦察对手探测");
        EXACT.put("originTriple", "原始三元组校验｜三处指纹对照");
        EXACT.put("bootstrapDistrust", "引导域不信任｜引导类加载器里的第三方类一律警惕");
        EXACT.put("dynamicAudit", "动态审计｜运行期新类出现就记一笔");
        EXACT.put("mixinShape", "Mixin 形态审计｜比对 Mixin 类形状是否被改");
        EXACT.put("lifeSourceTargets", "生命源目标｜点名盯“生命源”类");
        EXACT.put("lifeSourceMethodCut", "生命源方法切除｜切对手生命源方法（动别人）");
        EXACT.put("antiProbe", "反探针｜防对手探测我方");
        EXACT.put("nativeGuard", "原生守护｜原生库加载守护");
        EXACT.put("overwriteSeal", "覆写封印｜封对手往我方类里覆写");
        EXACT.put("injectRetrofit", "注入补课｜给之后加载的类补我方规则");
        EXACT.put("busAudit", "事件总线审计｜听谁在摘监听器（拔线嫌疑）");
        EXACT.put("injectSweep", "注入巡检｜周期扫可疑注入");
        EXACT.put("nativeAudit", "原生审计｜周期扫原生库/本地调用");
        EXACT.put("nativeAuditModsScan", "原生审计·扫 mods｜连 mods 目录一起扫（重活）");
        EXACT.put("tableSilence", "表格哑火｜静默第三方注册表刷屏");
        EXACT.put("tableSilenceMax", "表格哑火·条数上限｜每条最多记几行");
        EXACT.put("renderSilence", "渲染日志静默｜把第三方渲染刷屏压下去");
        EXACT.put("patcherSilence", "补丁日志静默｜把第三方打补丁刷屏压下去");
        EXACT.put("quietRewriteLogs", "改写日志降噪｜我方改写类时少刷屏");
        EXACT.put("techMaster", "技术总控｜我方技术手段的总闸门");
        EXACT.put("verbose", "啰嗦模式｜打印更多细节（调试用）");
        EXACT.put("heartbeatIntervalMs", "心跳间隔（毫秒）｜我方转换器自检频率");
        EXACT.put("injectSweepIntervalMs", "注入巡检间隔（毫秒）");
        EXACT.put("nativeAuditIntervalMs", "原生审计间隔（毫秒）");
        EXACT.put("manualEditTrust", "手改信任｜关掉后，手动改配置文件里的“降级”会被自动改回去");
        EXACT.put("sealMethods", "封印方法名名单｜命中这些方法名的第三方方法会被封（影响别人，慎用）");
        EXACT.put("sealClasses", "封印类名单｜点名封杀的类");
        EXACT.put("sealTargets", "封印目标｜要点名处理的类/方法");
        EXACT.put("sealForeignNames", "外来方法名封杀（我方类里的 callGetFov/m_数字_ 注入方法 → 恒返回默认值）");
        EXACT.put("structuralTargets", "结构改写目标｜要改结构的类");
        EXACT.put("callFixes", "调用点修复名单｜点名“某类某方法在第三方调用时哑火/改写”（我方最常用的一把刀）");
        EXACT.put("reflectNames", "反射危险名追加表｜额外要拦的反射目标");
        EXACT.put("mixinGuardAllow", "Mixin 守护白名单｜这些 Mixin 不拦");
        EXACT.put("drillTargets", "钻探目标｜重点解剖的对手包名");
        EXACT.put("extraPrefixes", "额外前缀｜追加要盯的包名前缀");
        EXACT.put("modsDir", "mods 目录路径");
        EXACT.put("dumpDir", "倾泻目录（诊断产物放哪）");
        EXACT.put("logFile", "agent 日志文件路径");
        EXACT.put("tableSilenceGuardWords", "表格哑火·守护词｜含这些词的刷屏不静默");
        EXACT.put("tableSilenceBoxWords", "表格哑火·黑名单词｜含这些词直接静默");
        EXACT.put("guardToken", "守卫令牌（不给界面改）");

        // ---------------- mod 侧 ----------------
        EXACT.put("typeConsecrate", "类型清场｜点名的生物类型一出现就被清掉（影响别的 mod 生物）");
        EXACT.put("typeHunt", "类型追猎｜点名类型持续压制");
        EXACT.put("typeHuntRadius", "类型追猎半径（格）");
        EXACT.put("suppressKill", "压制击杀｜被压制目标直接处决");
        EXACT.put("suppressSeconds", "压制时长（秒）");
        EXACT.put("suppressUntilGone", "压制到彻底消失");
        EXACT.put("leftClickKill", "左键处决｜左键一下单体必杀");
        EXACT.put("leftClickMode", "左键攻击方式｜全链处决 / 只改血 / 只改血·钉死");
        EXACT.put("healthTakeover", "血量读写接管｜钉血期间由我们当唯一真值源（默认关）");
        EXACT.put("combatMaster", "攻击总闸｜关掉后左键/右键/蓄力/自瞄全部交回原版");
        EXACT.put("leftClickHitAny", "左键可打任意目标｜连友方/装饰实体也算目标");
        EXACT.put("chainKill", "无穷湮灭｜杀一个连带波及周围");
        EXACT.put("chainRange", "湮灭半径（格）");
        EXACT.put("attackOtherEntities", "攻击其他实体｜我方攻击波及第三方实体");
        EXACT.put("attackFakePlayers", "攻击假玩家｜把第三方假人实体也当靶子");
        EXACT.put("attackBlockEntities", "攻击方块实体｜连箱子/机器一起打（影响别人机器）");
        EXACT.put("attackRange", "普通扫描半径（格）");
        EXACT.put("specialRange", "强敌狙击半径（格）");
        EXACT.put("entityListGuard", "实体表守护｜实体表被改就写回（动别人）");
        EXACT.put("purgeForeignEntities", "清外来实体｜非原版实体直接清");
        EXACT.put("purgeForeignBlocks", "清外地方块｜非原版方块直接清");
        EXACT.put("fieldPurge", "字段清场｜抹掉实体自定义字段");
        EXACT.put("storeSentinel", "存档哨兵｜盯存档被写（有文件 IO 开销）");
        EXACT.put("storePersist", "存档持久化守护");
        EXACT.put("storeObserve", "存档观察窗");
        EXACT.put("lifeSourceTrace", "生命源追踪｜追对手刷生物来源（周期扫描）");
        EXACT.put("idlePatrol", "空闲巡检｜没事就扫一圈");
        EXACT.put("refSweep", "引用巡检｜周期扫引用链");
        EXACT.put("resourceSentry", "资源哨兵｜盯资源包/材质被换");
        EXACT.put("techScan", "技术扫描｜扫第三方用了哪些技术");
        EXACT.put("nativeDeny", "原生拒绝｜拒绝第三方本地调用");
        EXACT.put("renderAudit", "渲染审计｜扫渲染链被谁接管");
        EXACT.put("renderAuditKill", "渲染审计·直接处置｜审计到就下手");
        EXACT.put("rendererMute", "渲染器哑火｜把被接管的渲染器静音");
        EXACT.put("hudRescue", "HUD 补显｜快捷栏/手持被吞时我方自绘保底");
        EXACT.put("swapOverlay", "画面覆盖层｜屏幕角落画一条“最后一层”自证");
        EXACT.put("superForceRender", "超强制渲染｜假死死亡界面一帧直接不显示");
        EXACT.put("clientObjectGuard", "客户端对象守护｜玩家/世界/字体被掉包就写回");
        EXACT.put("watchdog", "卡死哨兵｜主线程卡住就告警＋抓栈");
        EXACT.put("forceSpawnRescue", "强制生成通道｜绕过被吞的 use 链直接生成生物（已关）");
        EXACT.put("noMobSpawn", "禁止刷怪｜世界不再自然刷怪");
        EXACT.put("ghostRenderHide", "幽灵渲染隐藏｜把幻影实体藏掉");
        EXACT.put("slayLightning", "斩杀闪电（纯视觉）");
        EXACT.put("slayLightningPercent", "斩杀闪电概率（%）");
        EXACT.put("slayLightningMinMs", "斩杀闪电最小间隔（毫秒）");
        EXACT.put("blockParticles", "方块粒子");
        EXACT.put("critParticles", "暴击粒子");
        EXACT.put("hitParticles", "命中粒子");
        // 【车45ED ·修594】hudRescue 去重：统一用上方「HUD 补显｜快捷栏/手持被吞时我方自绘保底」
        EXACT.put("swordShardFx", "剑·碎片特效");
        EXACT.put("swordBeamFx", "剑·光束特效");
        EXACT.put("swordLaserBeam", "剑·激光束");
        EXACT.put("swordStormShield", "剑·风暴护盾");
        EXACT.put("swordSpace", "剑·深空剑体");
        EXACT.put("swordHoverArc", "剑·悬停弧光");
        EXACT.put("shaderLazyLoad", "着色器懒加载｜只编译真用得上的");
        EXACT.put("tooltipCosmic", "物品说明·星空字");
        EXACT.put("uiSmooth", "界面顺滑｜圆角/渐变美化");
        EXACT.put("fancyUi", "华丽界面");
        EXACT.put("vanillaUi", "原版风格界面");
        EXACT.put("wanyueUi", "婉月皮肤｜纯白圆角面板（优先于「原版风格界面」）");
        EXACT.put("wanyueTextScale", "婉月皮肤·文字放大｜0原始 / 1 / 2 / 3最大");

        // ---------------- 【车45EC ·修593】全补标签：agent 侧（51） ----------------
        EXACT.put("allReturnStructural", "结构全返回｜命中目标类的 void/boolean 方法恒返回默认值（默认关）");
        EXACT.put("autoWrapGuard", "自动反制包裹｜把对手「该不该拦」的自调用哑火（结构判据）");
        EXACT.put("autoWrapLog", "自动包裹日志｜命中时打一行（审计改了哪些类）");
        EXACT.put("bootHeal", "重启自愈｜快速重启/风暴后重挂 transformer＋写点名快照");
        EXACT.put("bridgeGuards", "调用点桥·实体回调｜LevelCallback 等接口调用点接管");
        EXACT.put("bridgePrecheck", "桥预检｜证明不了就不替换（宁可不桥，也不错杀）");
        EXACT.put("coremodRegistryLog", "coremod 注册表日志｜实名记录注册项");
        EXACT.put("ffmDowngrade", "FFM 降级｜invokeExact/downcall 调用点改名降级（默认关：先审计）");
        EXACT.put("ffmDowngradeEscalate", "FFM 反抗升级｜降级类被回改 ⇒升级整类封印");
        EXACT.put("ffmFormProbe", "FFM 形态探针｜300s/轮，检测「自带 FFM 移植」");
        EXACT.put("heldNsExtra", "豁免命名空间追加｜内容 mod 手工豁免（逗号分隔）");
        EXACT.put("hiddenClassLog", "隐藏类日志｜defineHiddenClass 审计");
        EXACT.put("indexTtlMs", "类索引缓存时长（毫秒）");
        EXACT.put("indyCallsiteLog", "动态调用点日志｜invokedynamic 审计");
        EXACT.put("indyHardSeal", "indy 整类封印｜够不着就整类拿下（默认关）");
        EXACT.put("interfereRules", "拦截规则块总闸｜false=一个拦/哑火规则都不追加（最小影响）");
        EXACT.put("jvmtiSelfGuard", "JVMTI 自保｜检出异常自动重挂 transformer");
        EXACT.put("lambdaSentinel", "Lambda 哨兵｜可疑合成类点名");
        EXACT.put("lateSweep", "晚扫补开关｜「常开无开关」六类手段的开关位（默认开）");
        EXACT.put("mixinGuardDrillMods", "Mixin 守护·点名 mods｜modid 段（空=从 drillTargets 推导）");
        EXACT.put("mixinGuardOnlyDrill", "Mixin 守护·仅点名范围");
        EXACT.put("modTickSealAllow", "tick 封印·放过名单｜默认放过我方/FCL");
        EXACT.put("nativeAuditAllow", "原生审计·可信路径追加（逗号分隔）");
        EXACT.put("neutralizeEnemyTransformers", "中性化对手 transformer｜transform(…)⇒封印");
        EXACT.put("neutralizerWatch", "中性化巡检｜对手 transformer 周期性巡检");
        EXACT.put("offsetProbe", "偏移量探测｜记录类/数组/字段偏移（只探测）");
        EXACT.put("onlyDrillScope", "仅点名范围｜false=对全部第三方动手");
        EXACT.put("ownerWhitelistExtra", "白名单追加｜原版调用点误判时加白");
        EXACT.put("patcherSilenceAll", "补丁器旁路·全量｜所有第三方 ASM 补丁器一律旁路");
        EXACT.put("patcherSilenceMax", "补丁器旁路·阈值｜超过只记账不改写");
        EXACT.put("readyFlagFile", "就绪标记文件｜agent 判断「游戏跑起来了」");
        EXACT.put("rebuildSilence", "重建链封印｜修328 重建链即时封印（默认开）");
        EXACT.put("rebuildSilenceOnlyDrill", "重建链封印·仅点名｜只对 drillTargets 生效");
        EXACT.put("renderSilenceAll", "渲染哑火·全量｜所有第三方渲染回调一律哑火");
        EXACT.put("renderSilenceMax", "渲染哑火·阈值｜超过只记账不改写");
        EXACT.put("restoreClasses", "反注入·还原｜被注入/重定义 ⇒还原基准字节（mod/agent 共用）");
        EXACT.put("retrofitBatch", "补课批量｜每批 retransform 类数");
        EXACT.put("retrofitDelayMs", "补课延迟（毫秒）｜首次补课前等待");
        EXACT.put("retrofitFullScan", "补课全量扫｜扫所有 net.minecraft.*（默认关）");
        EXACT.put("retrofitIntervalMs", "补课复查间隔（毫秒）");
        EXACT.put("retrofitPauseMs", "补课批间停顿（毫秒）");
        EXACT.put("retrofitReadyTimeoutMs", "补课就绪超时（毫秒）");
        EXACT.put("retrofitRequireWorld", "补课要求世界就绪｜没进世界不补课");
        EXACT.put("retrofitVanilla", "原版补课｜retransform 已加载原版类（默认开）");
        EXACT.put("sealEmergencyRewrite", "封印急救重写｜配置变更 ⇒命中类重写一遍");
        EXACT.put("selfAttach", "自附着｜attach 自身 jar（动态加载自用 agent）");
        EXACT.put("vanillaThirdPartyNeuter", "原版调用点哑火｜非白名单调用点（默认关）");
        EXACT.put("watchBatch", "主动反注入批量｜每轮处理类数");
        EXACT.put("watchForceEvery", "无条件校准频率｜每多少轮一次兜底");
        EXACT.put("watchIntervalMs", "主动反注入间隔（毫秒）");
        EXACT.put("watchSettleMs", "反注入就绪等待（毫秒）");

        // ---------------- 【车45EC ·修593】全补标签：mod 侧（149；restoreClasses 与 agent 共用） ----------------
        EXACT.put("abilityBaselineFix", "能力基线修复｜无敌/飞行/速度等 abilities 被改 ⇒还原");
        EXACT.put("allReturnEnabled", "全返回开关｜潜行+左键切换；命中实体换成「全空返回」副本");
        EXACT.put("allReturnLevel", "全返回档位｜1=只压 void（隐蔽） 3=所有方法（彻底）");
        EXACT.put("allReturnSwap", "全返回·换实体｜目标实例替换路线（历史 A 路线）");
        EXACT.put("antiRecur", "反制链·复发抑制｜同源 30min≥3 次复发 ⇒建议点名");
        EXACT.put("attackerLedger", "攻击者账本｜记录谁攻击过我方玩家（情报）");
        EXACT.put("attrBaselineFix", "属性基线｜max_health 基线被改 ⇒还原");
        EXACT.put("attrGuard", "属性守护｜移速/攻击/血上限/攻速/护甲/攻距被改 ⇒写回");
        EXACT.put("bladeObjModel", "剑·3D 刀模型｜true=永爱刀形；false=原版贴图剑");
        EXACT.put("blockBusSwap", "总线写回｜事件总线被换假总线 ⇒写回真总线");
        EXACT.put("blockGuard", "方块保护｜第三方（无玩家）拆方块 ⇒取消");
        EXACT.put("breakCustomDefense", "破防刀｜清自定义无敌墙＋自定义血量归零");
        EXACT.put("buffAura", "持剑光环｜力量/速度/抗性/夜视/幸运（无粒子）");
        EXACT.put("bytecodeGuardEnabled", "字节码防御总开关｜线程拦截/类加载守护/看门狗/技术审计");
        EXACT.put("chunkHeartbeat", "区块护航｜玩家周围 3×3 区块定期保活");
        EXACT.put("clearEffects", "清负面｜持续清掉负面效果");
        EXACT.put("clearOrbs", "靶向·经验球｜右键顺手清经验球");
        EXACT.put("clientHooks", "客户端钩子总闸｜false=客户端渲染/写回/HUD 一律早退");
        EXACT.put("fxLevel", "特效档位（-1=不干预 0=全关 1=少 2=标准 3=全套）");
        EXACT.put("commandGuard", "命令守卫·告警｜非玩家发起的危险命令 ⇒告警");
        EXACT.put("commandGuardBlock", "命令守卫·拦截｜命中时直接拦（默认关，防误伤）");
        EXACT.put("containerObjectGuard", "容器对象守护｜Inventory/Menu 被掉包 ⇒补剑/回滚");
        EXACT.put("counterLevel", "力度总档｜0 观测/1 常规/2 强硬/3 锁死（只升不降）");
        EXACT.put("critEffect", "暴击表现｜击退＋粒子＋音效");
        EXACT.put("critStrength", "暴击强度｜弱/中/强三档");
        EXACT.put("crossSession", "跨局对账｜写/读 store-last 快照＋启动对账");
        EXACT.put("dataWriteGuard", "玩家数据写守卫｜第三方写我方同步数据 ⇒取消＋记账");
        EXACT.put("hmbAttackCompat", "HMB 对手攻击兼容｜只放行 com.hnhn.hmb.* 的写血（对手测试）");
        EXACT.put("defenseEnabled", "防御总开关｜带剑免伤/免死/回血/清负面总闸");
        EXACT.put("fallFireImmune", "三免｜免摔/免燃/免溺水");
        EXACT.put("fancySword", "华丽剑渲染｜贴图＋辉光＋星空三层");
        EXACT.put("starSwordSkin", "星空剑皮肤｜绿黑星尘 3D 贴图（关掉回原蓝色剑体）");
        EXACT.put("fieldIsolation", "字段隔离｜关键开关被外部改 ⇒告警");
        EXACT.put("fieldIsolationRewrite", "字段隔离·回写｜被改的关键开关回写为基线");
        EXACT.put("fieldReconcile", "多路对账｜getter/字段/同步层三路比数（只读观测）"); // 【CR88a】
        EXACT.put("readTrap", "读陷阱定位｜试探值反推 getHealth 真值字段（必回填）"); // 【CR88b · A5】
        EXACT.put("eventCancelAudit", "事件取消镜像｜关键事件被取消时记账（只读）"); // 【CR88d · K5】
        EXACT.put("tagSentinel", "datapack tag 哨兵｜replace:true + bypasses_* 扫描（只读）"); // 【CR88d · K6】
        EXACT.put("capabilityAudit", "Capability 审计｜记录挂载的 capability（只读）"); // 【CR88d · K7】
        EXACT.put("identityAudit", "引用身份校验｜背包/同步 map 被换对象时记账（只读）"); // 【CR88d · A10】
        EXACT.put("entryProbe", "入口探针｜谁在调处决/接管/清场/对账（采样，只读）"); // 【CR88f · B6】
        EXACT.put("fieldRollback", "字段回溯｜经验/等级被清零 ⇒回滚快照");
        EXACT.put("fixPlayerBox", "包围盒自愈｜零尺寸玩家盒 ⇒重建");
        EXACT.put("fixPlayerPos", "位置补写｜游戏没推进位置时自己推");
        EXACT.put("fixWorldTables", "表写回｜tick 表/实体索引表被换 ⇒写回");
        EXACT.put("gameruleGuard", "游戏规则守护｜关键 gamerule 被改 ⇒写回");
        EXACT.put("guardPulseReport", "防线自证播报｜30s 对账【变】行与 10 分钟摘要");
        EXACT.put("haloPickup", "拾取光环｜持剑自动吸收 8 格掉落物");
        EXACT.put("hitLightning", "命中闪电｜命中即劈闪电（视觉型）");
        EXACT.put("hitLightningCount", "命中闪电·道数｜每次召唤 1~8 道");
        EXACT.put("hitLightningFlashes", "命中闪电·连闪｜连闪次数（30≈1.8s 狂闪）");
        EXACT.put("hitLightningUseType", "命中闪电·配色｜0 主题 1 青白 2 紫罗兰 3 动态彩虹 4 金色");
        EXACT.put("hitLightningVisualOnly", "命中闪电·纯视觉｜不伤害/不点火/不引雷");
        EXACT.put("hungerFree", "免饥饿｜持剑饥饿恒满");
        EXACT.put("immuneDamage", "免疫伤害｜带剑免疫一切伤害（虚空除外）");
        EXACT.put("immuneDeath", "免疫死亡｜带剑免疫死亡");
        EXACT.put("holderWard", "持剑神躯｜总开关（读取层＋移除层＋硬免疫）");
        EXACT.put("holderWardRead", "神躯·读取锚定｜血量读作≥1／isAlive／isDeadOrDying／死亡计时");
        EXACT.put("holderWardNoRemove", "神躯·移除闸｜不许被清场／踢出世界");
        EXACT.put("holderWardInvuln", "神躯·硬免疫｜isInvulnerableTo=true（连 /kill 也免疫）");
        EXACT.put("armorBreak", "拆甲窗口（攻击端）｜处决时让目标的免疫/假死判定失效 6~8 秒");
        EXACT.put("wardDeathGuard", "神躯·免死反制｜强关死亡界面＋逃生复活");
        EXACT.put("profileSentinel", "档案哨兵（存档层）｜玩家档案基线＋异常告警");
        EXACT.put("exterminate", "除根编排｜对点名根包生成并执行 7 链除根单（人按；可撤单）");
        EXACT.put("cameraGuard", "相机守卫｜无输入被迫转向 ⇒ 告警（写回另键）");
        EXACT.put("cameraGuardRestore", "相机守卫·写回｜告警时把视角写回上一帧（默认关）");
        EXACT.put("archiveWriterTrace", "存档层写入者取证｜谁在写存档（只取证不拦）");
        EXACT.put("qosAuto", "QoS 自动降载｜巡检超阈自动降非核心（核心集照跑）");
        EXACT.put("comboPierce", "连击穿透档｜同一挥内 3 拍（每拍清帧）");
        EXACT.put("deathCard", "伤害底牌·全穿透｜tb_death_card（无敌/护甲/抗性/冷却）");
        EXACT.put("puppetWard", "傀儡/宠物轻神躯｜读取层+移除层（默认开；含剑御傀儡）");
        EXACT.put("wardenKeeper", "傀儡哨兵·重建｜登记剑御傀儡，被清场/移除后自动重建（默认开）");
        EXACT.put("hitCounter", "受击自动反制｜谁打你 ⇒ 短窗拆甲＋建议点名");
        EXACT.put("inputFaceGuard", "输入/画面守卫｜按键被换、FOV/视距越界 ⇒夹回");
        EXACT.put("invGuard", "防清包｜第三方清空背包 ⇒取消＋还原");
        EXACT.put("kickGuard", "防踢/防断｜第三方踢出/断开 ⇒取消");
        // 【审查 P2-20】agent 侧新增的安全键也要有人话名（ui-label-audit 实测缺 4 个）
        EXACT.put("learnOpponentJars", "学对手特征段（从伪装类里学习命名空间）");
        EXACT.put("mixinSealNeedsAttribution", "封 handler 前必须验归属（防误封内容 mod）");
        EXACT.put("opponentJarAllReturn", "学到的对手整包走「结构全返回」");
        EXACT.put("allReturnStructuralExplicit", "「结构全返回」是用户显式设定");
        EXACT.put("omnimobsCompat", "omnimobs 兼容｜补建它没初始化的同步数据（防登录被踢）");
        EXACT.put("killFinishTypeSweep", "收尾类型连坐｜关=只清同 UUID 的重复幽灵（默认关，防整族消失）");
        EXACT.put("killFinishHoldMs", "击杀按住时长（毫秒）｜复活型目标本局回不来（默认 30 分钟）");
        EXACT.put("killNotify", "击杀播报（仅我方剑）｜用本剑消灭的生物在聊天栏公告裁决词");
        EXACT.put("klassGuard", "类指针守护｜关键对象类被换 ⇒告警＋记录");
        EXACT.put("klassGuardRestore", "类指针守护·还原｜过四道闸则写回");
        EXACT.put("lightSentry", "光照哨兵｜露天天空光异常 ⇒疑光照被抹、重算");
        EXACT.put("lightningColor", "闪电配色｜主题色/青白/紫罗兰等");
        EXACT.put("loadShedEnabled", "内存降载闸｜堆≥90% 降载、<80% 恢复");
        EXACT.put("lockTime", "时间停滞｜daylightCycle 停住");
        EXACT.put("lockWeather", "天气锁晴｜停天气循环＋清雨/雷暴");
        EXACT.put("modeGuardFix", "游戏模式守卫｜模式被改（旁观/冒险）⇒还原");
        EXACT.put("moveDiag", "移动体检｜每秒一行状态（定位动不了）");
        EXACT.put("muteWitherSounds", "凋零音效静音｜混沌凋灵借的凋零声周期静音");
        EXACT.put("noDeathPenalty", "死亡保护｜死后物品/经验不掉");
        EXACT.put("outboundGate", "出包对偶闸｜抓进程内伪造 Serverbound 包（只审计）");
        EXACT.put("packetGuard", "数据包守护｜拦强制传送包（防被拉走）");
        EXACT.put("playerIdentityGuard", "玩家身份守护｜同 UUID 实例被换 ⇒告警");
        EXACT.put("posTrace", "位置追踪｜谁在改玩家坐标（打调用栈）");
        EXACT.put("positionGuard", "坐标守护｜异常大位移 ⇒拉回原位");
        EXACT.put("reachBonus", "攻击距离加成（格）｜0=关");
        EXACT.put("reflectSlay", "碰剑者死｜金身挡伤时反杀攻击者");
        EXACT.put("regenPerTick", "每 tick 回血速度｜0=不回");
        EXACT.put("renderObjectGuard", "渲染对象守护｜渲染管线对象被掉包 ⇒反换回");
        EXACT.put("respawnLock", "复活锁｜同 UUID 5 分钟内回来 ⇒升级为复活型");
        EXACT.put("retaliateLadder", "反击阶梯｜谁打我，谁进压制名单");
        EXACT.put("rightClickClearItems", "右键清掉落物｜顺手清半径内掉落物");
        EXACT.put("safeSlay", "友军保护｜自动斩杀跳过村民/宠物等友方");
        EXACT.put("scrubCustomData", "清自定义数据｜处决时目标非原版同步数据写 0");
        EXACT.put("semanticKill", "语义处决｜统一汇报「已死」（AI/对手都认）");
        EXACT.put("serverObjectGuard", "服务端对象守护｜connection/gameMode 被掉包 ⇒反换回");
        EXACT.put("serverPacketGate", "服务端收包闸｜抓进程内伪造包（6 handler）");
        EXACT.put("serverPacketGateBlock", "收包闸·拒｜对可取消包直接取消（默认关=只审计）");
        EXACT.put("slayLightningBurstCount", "永爱形态·道数｜击杀闪电环绕道数");
        EXACT.put("slayLightningLikeForever", "永爱形态闪电｜每次击杀都劈＋彩虹环绕");
        EXACT.put("slayLightningSamePoint", "闪电同点｜都劈同一个点（照永爱实测）");
        EXACT.put("slotRollback", "槽位回溯｜槽被顶替 ⇒写回原物品");
        EXACT.put("sneakReleaseSweep", "潜行放斩｜潜行+松开右键＝大范围连坐处决");
        EXACT.put("speedBonus", "移速加成（+x%）｜0=关");
        EXACT.put("stubbornScrub", "顽固清尾｜血字段写 0＋旗标置 false＋摘静态名单");
        EXACT.put("sweepLimit", "范围斩上限｜单次清扫上限");
        EXACT.put("sweepRange", "自带判定半径（格）");
        EXACT.put("swordArrowReflect", "剑·因果断绝｜箭/投掷物原路弹回");
        EXACT.put("swordBlockAnim", "蓄力举剑动画｜按住右键出格挡姿态");
        EXACT.put("swordBloodSentinel", "血量哨兵｜血量被异常改写 ⇒立即回满＋记账");
        EXACT.put("swordDigPickup", "剑·信息归寂｜挖掉的方块掉落直飞背包");
        EXACT.put("swordDropGuard", "剑·自我本源｜掉出去的剑不销毁");
        EXACT.put("swordDropMultiplier", "掉落/经验倍率（1~5）｜只作用于补跑");
        EXACT.put("swordEnchants", "满配附魔｜自动补满附魔（默认关：会挡星空）");
        EXACT.put("swordForceDrop", "处决必掉｜补跑掉落表＋经验");
        EXACT.put("swordGlint", "附魔光效｜默认关（会挡剑身星空）");
        EXACT.put("swordGuard", "佩剑守护｜背包里的剑被清 ⇒重建（P0：容器/背包/自丢弃/展示框一律不补）");
        EXACT.put("swordGuardOrb", "守卫光球｜3 颗光球环绕、自动处决");
        EXACT.put("swordIdentityFix", "换回真剑｜冒牌剑自动换回");
        EXACT.put("swordJumpGuard", "跳跃无敌帧｜跳后 10 tick 免伤");
        EXACT.put("swordKeepEnchants", "保留附魔｜不再清掉玩家自己附的魔");
        EXACT.put("swordLightning", "剑身闪电层｜贴图 mask＋shader 电弧");
        EXACT.put("swordLockOn", "锁定目标｜潜行自动锁定 12 格敌人");
        EXACT.put("swordOmniTool", "剑·全能工具｜∞挖掘＋一切方块可挖");
        EXACT.put("swordParry", "格挡防砍｜正面攻击取消＋弹刀演出");
        EXACT.put("swordParryFreezeSeconds", "格挡冻结（秒）｜攻击者被停住时长");
        EXACT.put("swordParryJustSeconds", "衔尾窗口（秒）｜窗口内被击=双倍冻结");
        EXACT.put("swordParryPulse", "被击弹刀脉冲｜默认关（纯演出）");
        EXACT.put("swordRefill", "剑自恢复｜剑被清 ⇒1 秒内补发");
        EXACT.put("swordStall", "时序删去斩｜按住右键停住周围生物");
        EXACT.put("swordStallClearFx", "净场动画｜松开右键清全屏粒子");
        EXACT.put("swordStallRadius", "时序删去半径（格）");
        EXACT.put("swordStallSeconds", "最长蓄力（秒）｜到点自动发动");
        EXACT.put("swordSweep", "视线圆锥扫描｜自己按 ±60° 找目标处决");
        EXACT.put("swordSwingBroadcast", "挥剑广播包｜单机 + 32 格 + 最近 16 个（P1 收窄）");
        EXACT.put("swordSwingBroadcastRange", "挥剑广播半径（格）｜默认 32，上限 64");
        EXACT.put("swordSwingBroadcastMax", "挥剑广播目标数｜单次最多发几个攻击包");
        EXACT.put("swordYaHoldPurgeRadius", "蓄力全清半径（格）｜默认 64（原写死 500）");
        EXACT.put("swordPurgeBudgetMs", "蓄力全清预算（ms/tick）｜到点收手，防卡 tick");
        EXACT.put("labMode", "对照模式｜剑只当普通武器（不处决/不免疫/不免死/不补剑）");
        EXACT.put("swordTierDamage", "剑·面板伤害加成｜原 999（约 1007），研究档自动 20");
        EXACT.put("swordPact", "剑契｜剑被清后金身仍维持 N 秒（D1）");
        EXACT.put("swordPactSeconds", "剑契时长（秒）｜0=关剑契");
        EXACT.put("swordPactSticky", "剑契·本局绑定｜拿过一次剑本局一直算自己人（CR85）");
        EXACT.put("swordInteractKill", "右键实体处决｜任何交互都是入口（CR85）");
        EXACT.put("killFinishHard", "收尾·硬移除｜移除包/离开事件/假玩家血量包（CR85）");
        EXACT.put("killFinishEcho", "收尾·伪造死亡事件｜默认关，只对非玩家（CR85）");
        EXACT.put("damageMode", "防御档位｜0金身 / 1护盾池 / 2不免疫（D2）");
        EXACT.put("shieldPoints", "护盾池上限（点）｜仅档位1");
        EXACT.put("shieldRegen", "护盾回复（点/秒）｜仅档位1");
        EXACT.put("shieldBreakSeconds", "破盾脆弱期（秒）｜这期间金身/护盾都不生效");
        EXACT.put("shieldRefillSeconds", "破盾后回盾等待（秒）");
        EXACT.put("swordYaHoldClearFx", "按住净空粒子｜照永爱按住每 tick 清粒子");
        EXACT.put("swordYaHoldPurge", "右键按住·全清｜配置半径内逐 tick 处决（默认 64 格，带时间预算）");
        EXACT.put("swordYaHoldPurgeInterval", "全清执行间隔（tick）");
        EXACT.put("swordYaHoldPurgeLimit", "全清单次上限（保险阀）");
        EXACT.put("tcclGuard", "类加载器守护｜TCCL 被换第三方 ⇒写回");
        EXACT.put("teleportGuard", "传送守护｜第三方传送玩家 ⇒取消");
        EXACT.put("threadChop", "拆线程｜扫对手线程名并打断（默认只记账；开=真打断）");
        EXACT.put("threadIntercept", "第三方线程拦截｜打断含第三方帧的线程（影响大，默认关）");
        EXACT.put("unbreakableSword", "永不磨损｜剑耐久恒满");
        EXACT.put("voidDescent", "虚空下坠放行｜持剑跳虚空＝主动下坠（救援让路）");
        EXACT.put("voidPlatformFix", "虚空平台修复｜坐标溢出修复＋兜底补齐");
        EXACT.put("voidPlatformRadius", "虚空平台半径（格）");
        EXACT.put("voidRescue", "虚空救援｜卡半空/掉出平台 ⇒拉回");
        EXACT.put("worldGenGuard", "世界生成守护｜种子/生成器被改 ⇒告警");
        EXACT.put("worldReadGuard", "读世界守护｜区块源被掉包 ⇒告警＋强制加载");
        EXACT.put("zeroCooldown", "攻击零冷却｜蓄力恒满、刀刀满伤害");

        // 【接手轮 · 2026-10-16 · 界面说人话】以下键原来**没有友好名**：界面标题退化成「逐段翻译」（如 sys禁生物破坏方块 / 档位FloorOff），说明写「未收录详细说明」＝等于没解释。
        //   这批名字取自各键在源码里的注释（权威），并剥掉了【修626-AU】/车45 这类内部编号。
        EXACT.put("lifesteal", "击杀回满血｜每处决一个目标，立刻回满生命");
        EXACT.put("sysKeepInventory", "世界规则·死亡不掉落｜开＝死了背包不掉");
        EXACT.put("sysNoMobGriefing", "世界规则·生物不破坏地形｜开＝苦力怕/末影人不再拆方块");
        EXACT.put("sysAllowSpawn", "世界规则·允许刷怪｜开＝强制允许刷怪（默认开）");
        EXACT.put("sysNoFallDamage", "世界规则·无摔落伤害｜开＝摔下来不掉血");
        EXACT.put("sysNoRegen", "世界规则·关闭自然回血｜开＝吃饱也不再自动回血");
        EXACT.put("sysNoFireTick", "世界规则·火不蔓延｜开＝火不会扩散烧房");
        EXACT.put("sysNoInsomnia", "世界规则·不刷幻翼｜开＝久不睡觉也不刷幻翼");
        EXACT.put("sysImmediateRespawn", "世界规则·立即重生｜开＝死了不用点重生按钮");
        EXACT.put("sysNoMobLoot", "世界规则·生物不掉落｜开＝击杀生物不掉东西");
        EXACT.put("sysNoVinesSpread", "世界规则·藤蔓不蔓延｜开＝藤蔓不再长开");
        EXACT.put("boundaryPurge", "反境界·总开关｜两条破法（换容器／关守护线程）的总闸；关＝不做这两条");
        EXACT.put("boundarySwapContainers", "反境界·整体换容器｜不调 remove，把对手代理容器换成裸容器并剔除目标");
        EXACT.put("boundaryGuardianOff", "反境界·关守护线程开关｜把对手守护线程管理器 4 个开关置 false 并 interrupt 其线程");
        EXACT.put("boundaryClearBackup", "反境界·清复活备份表｜清空 YukariList.YUKARI_BACKUP（它就靠这张表重建实体）");
        EXACT.put("boundaryClientPurge", "客户端除名（默认关·空操作风险）");
        EXACT.put("typeAutoBan", "类型清场·自动连坐｜开＝同类型实体一起清；关＝只清你点名的");
        EXACT.put("typeSweepSeconds", "类型清场·持续秒数｜一次清场持续多久（5~1800 秒）");
        EXACT.put("trackHeal", "追踪修复·重新接入｜把「在世界里但没被追踪」的实体重新接上追踪与分区");
        EXACT.put("freezeChop", "卡顿时打断可疑线程｜客户端卡住时，对可疑第三方线程 interrupt()");
        EXACT.put("pickupHeal", "掉落物/经验亲取兜底｜不依赖分区扫描也能把掉落物/经验收掉");
        EXACT.put("clientCopyWatch", "客户端幽灵副本守望｜服务端补发，治「实体在客户端残留」");
        EXACT.put("lethalCommandBlock", "命令护命闸｜拦「非玩家来源、指向你」的致死/缴械命令（如 /kill、/clear 夺剑）");
        EXACT.put("lethalCommands", "视为致命的命令名单｜逗号分隔；留空用内置表");
        EXACT.put("wardHoldGraceMs", "刚持剑宽限（毫秒）｜换手/开背包那几秒仍免疫死亡（默认 5000）");
        EXACT.put("fakeHolderHealth", "假玩家·血量｜默认 40");
        EXACT.put("fakeHolderName", "假玩家·名字前缀｜默认「假·」+ 你的名字");
        EXACT.put("fakeHolderInvulnerable", "假玩家·无敌｜默认关（能被打死，方便当活靶）");
        EXACT.put("fakeHolderVisible", "假玩家·进玩家列表｜开＝客户端能看见它（默认开）");
        EXACT.put("configVersion", "配置版本｜自动迁移旧上帝档用（2=当前）");
        EXACT.put("configGuard", "配置防回写守卫｜做实验时请关掉它（否则你改的键会被写回，结论无效）");
        EXACT.put("counterFloorOff", "档位地板·总闸｜开＝档位不再强制拉起关键防线（文件里写什么就是什么）");
        EXACT.put("puppetSwordHit", "自家剑可打傀儡｜测试/清场用（默认开）");
        EXACT.put("puppetVoidRescue", "傀儡掉虚空拉回｜默认开");
        EXACT.put("dropDedupe", "掉落物去重兜底｜治「每防一次清包，地上就多一份掉落」");
        EXACT.put("spawnOnlyModded", "召唤页·只看模组生物｜默认开");
        EXACT.put("memoryReconcile", "记忆与世界对账｜定期摘掉「已不在世界清单」的记忆引用");
        EXACT.put("agentDrillHint", "agent 点名提示｜逗号分隔的命名空间，包闸用它给对手实体记账");
        EXACT.put("mixinGateOff", "单项关闭（按注入点）｜填注入点 id（如 LivingWardMixin#wardSetHealth）只关这一项；空＝全开");
        EXACT.put("freezeAnimatedTextures", "冻结动态贴图｜只影响观感，不参与攻防");
        EXACT.put("inventorySpillGate", "背包外抛拦截｜只拦「第三方替你清包」；你自己按 Q 不受影响");
        EXACT.put("threadChurnBackoff", "线程收敛退避｜同名第三方线程 10 秒内动手 2 次后只记账、不再掐");
        EXACT.put("threadChurnHardActs", "线程退避·例外阈值｜同名线程累计动手 ≥ 此值就不再退避");
        EXACT.put("threadChurnNoBackoffTokens", "线程退避·例外名单｜逗号分隔子串；这些线程不退避");
        EXACT.put("playerTpGate", "玩家传送闸｜只拦「第三方在移动你」；原版/我方/命令一律放行");
        EXACT.put("screenPurge", "清屏模式｜拦一切非原版界面与第三方 HUD 叠加（J 键开）");
        EXACT.put("screenPurgeHideHud", "清屏·连原版 HUD 一起藏｜默认关；开了就是真正的干净屏幕");
        EXACT.put("itemQuarantine", "拦截后清包｜拦下第三方动你背包后，把它的物品清出去");
        EXACT.put("containerSweep", "容器结构化枚举｜把目标从 Level 的所有集合/映射字段里摘掉");
        EXACT.put("containerStaticScan", "静态根枚举｜扫点名 jar 里的静态集合/映射，把目标摘掉");
        EXACT.put("customPayloadGate", "自定义网络包闸｜点名对手/含我方实体 UUID 的自定义包一律拒收");
        EXACT.put("payloadGatePerSec", "自定义包闸·每秒上限｜默认 20；超出只计数");
        EXACT.put("safeMode", "安全模式（兜底）｜开＝完全不干预、只观测，保证能进游戏");
        EXACT.put("interceptionTier", "拦截档位｜0 观测 / 1 防御 / 2 标准（运行期即时生效）");
        EXACT.put("mixinAttack", "攻类注入（22 个）｜让对手失效的那批");
        EXACT.put("mixinDefense", "防类注入（20 个）｜保护我方玩家/实体/物品的那批");
        EXACT.put("mixinObserve", "观测类注入（10 个）｜只记账、不改行为");
        EXACT.put("containerSweepDepth", "容器遍历深度｜默认 2；1＝只做浅层");
        EXACT.put("deathItemSweep", "死亡掉物·自动清除｜定期扫并清掉「被对手塞进来的死亡掉物」");
        EXACT.put("deathItemSweepMs", "死亡掉物·扫描周期（毫秒）｜默认 1000");
        EXACT.put("deathItemTokens", "死亡掉物·名字特征｜逗号分隔；留空用内置表");
        EXACT.put("deathItemOffenders", "死亡掉物·已抓过的物品｜拦截时自动学习并持久化");
        EXACT.put("lagLedger", "卡顿归因台账｜记录 tick 间隔/帧率/堆/最近重活（写 FCL/terminalbane-lag-ledger.txt）");
        EXACT.put("puppetAnchor", "傀儡锚定｜挡第三方对剑御傀儡的瞬移，超距自动回传");
        EXACT.put("trustPublicFlags", "信任公开目录的旗标文件｜默认关：只有私有目录那份算数（开了会告警）");
        EXACT.put("prefixes", "对手类前缀（封印）｜contains 匹配，例如 yukari");
        EXACT.put("vanillaHostSeal", "允许封印原版宿主类｜默认关；开了才会去封「注入在原版类里」的注入点");
                EXACT.put("pipelineReorder", "类定义重排｜默认开；排障/自测时设 false（避免与装载器抢类定义）");
        EXACT.put("heldExempt", "「玩家在用」豁免｜仍想保留该保护时设 true");
        EXACT.put("preReadyDefense", "就绪前防线｜世界就绪前也允许改写点名的对手类");
        EXACT.put("autoSealInjected", "学到的注入前缀即时生效｜当场加入封印规则（内容 mod 的注入不会被误封）");
        EXACT.put("stripOverridesAuto", "自动点名·剥死亡链覆写｜自动点名对手 jar 里继承原版实体的类");
        EXACT.put("startupPrefixScan", "启动期前缀扫描｜默认关（纯重复劳动且抢 CPU ⇒ 进游戏变慢）");
        EXACT.put("fingerprintSeal", "按方法形状追封改名类｜对手改名也追得到");
        EXACT.put("fingerprintTokens", "形状追封·人工种子｜逗号分隔的方法名；留空靠自动学习");
        EXACT.put("noRetreatCritical", "关键类绝不退让｜恢复机/容器/实体类永不退让（默认开）");
        EXACT.put("behaviorSeal", "按行为追封｜同一调用者反复复活/重建 ⇒ 当场封它（不靠名字与形状）");
        EXACT.put("preSealVerify", "封印前先校验｜过了 JVM 校验才封，过不了就放弃（保游戏）");
        EXACT.put("crashAutoExclude", "崩溃感知自愈｜上次硬终止 ⇒ 把最近动过手的类列入「不再封印」");
        EXACT.put("crashRecentMax", "崩溃自愈·纳入个数｜默认 8");
        EXACT.put("noSealTtlHours", "「不再封印」豁免时效（小时）｜默认 24");
        EXACT.put("noSealStrikes", "连续崩几次转永久豁免｜默认 2");
        EXACT.put("jarPreflight", "开箱自检｜启动时逐个检查 jar 的 mods.toml，坏 jar 直接点名");
        EXACT.put("neverTouch", "永不触碰·追加名单｜逗号分隔（点或斜杠都行）");
        EXACT.put("neverTouchDefault", "永不触碰·内置名单｜默认保留（关掉很危险：装载器/JDK 都可能被封印）");
        EXACT.put("logMaxLines", "agent 日志行数上限｜默认 3000；超出只计数（防刷屏）");
        EXACT.put("proposeOnly", "只提议、不自动封｜误伤从「开不了游戏」变成「多问一句」");
        EXACT.put("refSealOpponents", "封印「返回引用」的方法｜默认关（历史三次事故：对方拿到 null ⇒ 崩游戏）");
        EXACT.put("autoSealNeedsApproval", "自动封印需先批准｜默认开（批准后才生效）");
        EXACT.put("antiPurge", "反清场｜默认开；做实验时请关（否则结论无效）");
        EXACT.put("stripOverrides", "剥掉对手的覆写｜让调用落到原版实现（对手不能自己宣布「不死」）");
                EXACT.put("callFixOff", "调用点修复·总闸｜开＝一条调用点规则都不应用（A/B 对照用）");
        EXACT.put("dumpClasses", "调试·dump 类字节码｜子串匹配（逗号分隔）；空＝不 dump");

        // ---------------- 逐段翻译兜底词表 ----------------
        TOKEN.put("guard", "守护");
        TOKEN.put("unsafe", "Unsafe 句柄面");
        TOKEN.put("jna", "JNA 本地调用");
        TOKEN.put("native", "原生调用");
        TOKEN.put("asm", "ASM 字节码");
        TOKEN.put(com.terminalbane.core.SensitiveText.join("javas", "sist"), com.terminalbane.core.SensitiveText.join("Java", "ssist 改写"));
        TOKEN.put("classloader", "类加载器");
        TOKEN.put("modlauncher", "ModLauncher 启动链");
        TOKEN.put("mixin", "Mixin");
        TOKEN.put("seal", "封印");
        TOKEN.put("audit", "审计");
        TOKEN.put("guard", "守护");
        TOKEN.put("reflect", "反射");
        TOKEN.put("block", "拦截");
        TOKEN.put("entity", "实体");
        TOKEN.put("item", "物品");
        TOKEN.put("sword", "剑");
        TOKEN.put("slash", "斩击");
        TOKEN.put("hud", "HUD");
        TOKEN.put("render", "渲染");
        TOKEN.put("renderer", "渲染器");
        TOKEN.put("particle", "粒子");
        TOKEN.put("particles", "粒子");
        TOKEN.put("lightning", "闪电");
        TOKEN.put("kill", "处决");
        TOKEN.put("spawn", "生成");
        TOKEN.put("purge", "清场");
        TOKEN.put("clean", "清理");
        TOKEN.put("silence", "静默");
        TOKEN.put("max", "上限");
        TOKEN.put("min", "下限");
        TOKEN.put("interval", "间隔");
        TOKEN.put("seconds", "秒");
        TOKEN.put("time", "时间");
        TOKEN.put("radius", "半径");
        TOKEN.put("range", "范围");
        TOKEN.put("trace", "追踪");
        TOKEN.put("scan", "扫描");
        TOKEN.put("patrol", "巡检");
        TOKEN.put("sentry", "哨兵");
        TOKEN.put("probe", "探针");
        TOKEN.put("thread", "线程");
        TOKEN.put("block", "拦");
        TOKEN.put("mark", "标记");
        TOKEN.put("strict", "严格");
        TOKEN.put("true", "开");
        TOKEN.put("false", "关");
    }

    /** 常用列名/字段名小词表（mod 侧的 swordX / guardX / XxxGuard）。 */
    private static final Map<String, String> WORD = new HashMap<String, String>();

    static {
        WORD.put("sword", "剑");
        WORD.put("beam", "光束");
        WORD.put("shard", "碎片");
        WORD.put("fx", "特效");
        WORD.put("particle", "粒子");
        WORD.put("particles", "粒子");
        WORD.put("hit", "命中");
        WORD.put("crit", "暴击");
        WORD.put("drop", "掉落");
        WORD.put("guard", "守护");
        WORD.put("orb", "光球");
        WORD.put("hover", "悬停");
        WORD.put("arc", "弧光");
        WORD.put("lock", "锁定");
        WORD.put("on", "锁定");
        WORD.put("space", "深空");
        WORD.put("stall", "迟滞");
        WORD.put("clear", "清除");
        WORD.put("refill", "回充");
        WORD.put("parry", "格挡");
        WORD.put("freeze", "冻结");
        WORD.put("pulse", "脉冲");
        WORD.put("storm", "风暴");
        WORD.put("shield", "护盾");
        WORD.put("ya", "呀");
        WORD.put("hold", "持");
        WORD.put("broadcast", "广播");
        WORD.put("sweep", "扫荡");
        WORD.put("jump", "跳跃");
        WORD.put("dig", "挖掘");
        WORD.put("pickup", "拾取");
        WORD.put("glint", "辉光");
        WORD.put("enchant", "附魔");
        WORD.put("enchants", "附魔");
        WORD.put("lifesteal", "吸血");
        WORD.put("lightning", "闪电");
        WORD.put("flash", "闪白");
        WORD.put("color", "颜色");
        WORD.put("effect", "效果");
        WORD.put("immune", "免疫");
        WORD.put("damage", "伤害");
        WORD.put("death", "死亡");
        WORD.put("respawn", "重生");
        WORD.put("lockk", "锁定");
        WORD.put("weather", "天气");
        WORD.put("gamerule", "游戏规则");
        WORD.put("insomnia", "失眠刷怪");
        WORD.put("regen", "回血");
        WORD.put("hunger", "饥饿");
        WORD.put("spawn", "生成");
        WORD.put("mob", "生物");
        WORD.put("griefing", "破坏方块");
        WORD.put("loot", "掉落物");
        WORD.put("vines", "藤蔓");
        WORD.put("fall", "摔落");
        WORD.put("fire", "火焰");
        WORD.put("void", "虚空");
        WORD.put("rescue", "救援");
        WORD.put("descent", "下坠");
        WORD.put("platform", "平台");
        WORD.put("purge", "清场");
        WORD.put("foreign", "外来");
        WORD.put("blocks", "方块");
        WORD.put("entities", "实体");
        WORD.put("field", "字段");
        WORD.put("rollback", "回写");
        WORD.put("isolation", "隔离");
        WORD.put("rewrite", "改写");
        WORD.put("store", "存档");
        WORD.put("sentinel", "哨兵");
        WORD.put("persist", "持久化");
        WORD.put("observe", "观察");
        WORD.put("trace", "追踪");
        WORD.put("patrol", "巡检");
        WORD.put("ref", "引用");
        WORD.put("resource", "资源");
        WORD.put("tech", "技术");
        WORD.put("native", "原生");
        WORD.put("deny", "拒绝");
        WORD.put("render", "渲染");
        WORD.put("audit", "审计");
        WORD.put("kill", "处置");
        WORD.put("mute", "哑火");
        WORD.put("hud", "HUD");
        WORD.put("swap", "覆盖层");
        WORD.put("overlay", "覆盖层");
        WORD.put("super", "超");
        WORD.put("force", "强制");
        WORD.put("client", "客户端");
        WORD.put("object", "对象");
        WORD.put("watchdog", "卡死哨兵");
        WORD.put("rescue2", "救援");
        WORD.put("rescue", "保底");
        WORD.put("fancy", "华丽");
        WORD.put("vanilla", "原版");
        WORD.put("ui", "界面");
        WORD.put("smooth", "顺滑");
        WORD.put("tooltip", "物品说明");
        WORD.put("cosmic", "星空字");
        WORD.put("shader", "着色器");
        WORD.put("lazy", "懒");
        WORD.put("load", "加载");
        WORD.put("enabled", "总开关");
        WORD.put("level", "档位");
        WORD.put("counter", "档位");
        WORD.put("state", "状态");
        WORD.put("pos", "位置");
        WORD.put("player", "玩家");
        WORD.put("identity", "身份");
        WORD.put("input", "输入");
        WORD.put("face", "画面");
        WORD.put("mode", "模式");
        WORD.put("fix", "修复");
        WORD.put("add", "加");
        WORD.put("remove", "移除");
        WORD.put("block2", "拦");
        WORD.put("break", "破");
        WORD.put("custom", "自定义");
        WORD.put("defense", "防御");
        WORD.put("attack", "攻击");
        WORD.put("reach", "距离");
        WORD.put("speed", "速度");
        WORD.put("bonus", "加成");
        WORD.put("safe", "安全");
        WORD.put("slay", "斩杀");
        WORD.put("semantic", "语义");
        WORD.put("immortal", "不朽");
        WORD.put("no", "禁");
        WORD.put("free", "免");
        WORD.put("keep", "保留");
        WORD.put("inventory", "背包");
        WORD.put("inv", "背包");
        WORD.put("slot", "槽位");
        WORD.put("packet", "数据包");
        WORD.put("kick", "踢出");
        WORD.put("heal", "治疗");
        WORD.put("box", "包围盒");
        WORD.put("world", "世界");
        WORD.put("table", "表");
        WORD.put("chunk", "区块");
        WORD.put("heartbeat", "心跳");
    }

    /** 主入口：返回中文名（可能带“(原键名)”)；永不返回 null/空。 */
    public static String cn(String key) {
        if (key == null || key.isEmpty()) {
            return "（空键）";
        }
        String ex = EXACT.get(key);
        if (ex != null) {
            int bar = ex.indexOf('｜');
            return bar > 0 ? ex.substring(0, bar) : ex;
        }
        return translate(key);
    }

    /** 说明文本（没有收录就给“原键名”兜底，保证 tooltip 不是空的）。 */
    public static String desc(String key) {
        if (key == null) {
            return "";
        }
        String ex = EXACT.get(key);
        if (ex != null) {
            int bar = ex.indexOf('｜');
            return bar > 0 ? ex.substring(bar + 1) : ex;
        }
        return "按键名逐段翻译（未收录详细说明）";
    }

    /** 逐段翻译兜底：把 camelCase 拆词后查小词表，拼成中文；全部查不到就回原键名。 */
    private static String translate(String key) {
        StringBuilder sb = new StringBuilder();
        StringBuilder word = new StringBuilder();
        boolean anyHit = false;
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean upper = Character.isUpperCase(c);
            if (upper && word.length() > 0) {
                anyHit |= appendWord(sb, word.toString());
                word.setLength(0);
            }
            word.append(c);
        }
        anyHit |= appendWord(sb, word.toString());
        if (!anyHit) {
            return key;
        }
        return sb.toString().trim() + "（" + key + "）";
    }

    private static boolean appendWord(StringBuilder sb, String w) {
        if (w == null || w.isEmpty()) {
            return false;
        }
        String low = w.toLowerCase(Locale.ROOT);
        String hit = WORD.get(low);
        if (hit == null) {
            hit = TOKEN.get(low);
        }
        if (hit == null) {
            // 数字/短缩写原样保留
            sb.append(w);
            return false;
        }
        sb.append(hit);
        return true;
    }
}