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

    /**
     * 【修719】按“键名 / 中文说明”搜索配置键（{@code /tbk find 关键词} 用）。
     * 只读静态词表，不碰任何游戏状态。
     */
    public static java.util.List<String> search(String q, int limit) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (q == null || q.trim().isEmpty() || limit <= 0) {
            return out;
        }
        String k = q.trim().toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : EXACT.entrySet()) {
            if (e.getKey() == null) {
                continue;
            }
            String v = e.getValue() == null ? "" : e.getValue();
            if (e.getKey().toLowerCase(Locale.ROOT).contains(k)
                    || v.toLowerCase(Locale.ROOT).contains(k)) {
                out.add(e.getKey() + " = " + v);
                if (out.size() >= limit) {
                    return out;
                }
            }
        }
        for (Map.Entry<String, String> e : TOKEN.entrySet()) {
            if (e.getKey() == null) {
                continue;
            }
            String v = e.getValue() == null ? "" : e.getValue();
            if (e.getKey().toLowerCase(Locale.ROOT).contains(k)
                    || v.toLowerCase(Locale.ROOT).contains(k)) {
                out.add(e.getKey() + " ≈ " + v);
                if (out.size() >= limit) {
                    return out;
                }
            }
        }
        return out;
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
        EXACT.put("attachGuard", "Attach 拦截｜封第三方自附着 JVM（第三方模组自救链，已放行）");
        EXACT.put("vanillaRefAudit", "原版类引用审计｜听原版类里冒出非框架引用");
        EXACT.put("entityGuardBypass", "实体表保护·放行｜破解别人的“不能移除”保护");
        EXACT.put("hiddenAudit", "隐藏类审计｜听第三方 defineHiddenClass 小动作");
        EXACT.put("restorerSeal", "类还原器封印｜封对手把类还原回去的手段（第三方模组已放行）");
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
        EXACT.put("syncTypeGuard", "同步槽类型守卫｜任何写入者类型不符即拒写＋写入者取证");
        EXACT.put("bossBarGate", "Boss 条点名闸｜在案目标血条：服务端拒加＋客户端拦直发包");
        EXACT.put("writerTrace", "写入者取证｜移除/槽位/包/属性/效果 采样「谁在写」");
        EXACT.put("clientDirectGate", "直包闸·扩包型｜在案类型的同步数据/装备包直接取消");
        EXACT.put("bridgeSigEnforce", "桥签名强制｜/tb 写面必须带 HMAC 签名（APK 1.8.8 起支持）");
        EXACT.put("heavyOnlyInEncounter", "重手只在遭遇战内｜类型清场/永久封杀/换类平时不动手");
        EXACT.put("fieldBacktrack", "剑·字段回溯｜出手前恢复我方上次快照，对抗第三方模组的每刀回滚");
        EXACT.put("accessAclEnforceMc", "写准入·真拦 MC｜第三方反射/Unsafe 往 net.minecraft 对象落笔也跳过（默认关＝只留证）");
        EXACT.put("clientPurgeServerAuthoritative", "客户端只认服务端移除包｜不再手写客户端实体表（默认关＝现状主动摘）");
        EXACT.put("renderChainAudit", "渲染链点名｜渲染/HUD 宿主运行期字节扫外部引用");
        EXACT.put("renderChainSeal", "渲染链封堵｜命中 token 即安装目标侧哑火＋补课");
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
        EXACT.put("sovereigntySealEnabled", "主权封印｜关掉后短时写面否决全部失效");
        EXACT.put("timeStopEnabled", "时间暂停（tick 冻结）｜关掉后不再冻结目标实体");
        EXACT.put("nullifierAuraEnabled", "归零兽光环｜完全体/巨像/树苗/神的光环总开关");
        EXACT.put("nullifierPrimeEnabled", "归零兽·完全体可行动｜关掉生成即退场");
        EXACT.put("nullifierGodEnabled", "归零兽·神可行动｜关掉生成即退场");
        EXACT.put("dangerousResearchEnabled", "危险研究物品｜因果/灵魂/绝对优先/口袋/时间暂停/规则笔总闸");
        EXACT.put("tableSilenceBoxWords", "表格哑火·黑名单词｜含这些词直接静默");
        EXACT.put("guardToken", "守卫令牌（不给界面改）");

        // ---------------- mod 侧 ----------------
        EXACT.put("typeConsecrate", "类型清场｜点名的生物类型一出现就被清掉（影响别的 mod 生物）");
        EXACT.put("typeHunt", "类型追猎｜点名类型持续压制");
        EXACT.put("typeHuntRadius", "类型追猎半径（格）");
        EXACT.put("suppressKill", "压制击杀｜被压制目标直接处决");
        EXACT.put("suppressSeconds", "压制时长（秒）");
        EXACT.put("suppressUntilGone", "压制到彻底消失");
        EXACT.put("leftClickKill", "左键处决｜关闭后不再改血、收容、横扫或广播，不影响右键清场");
        EXACT.put("leftClickMode", "左键攻击方式｜全链处决 / 改血（命中即全量写血+起钉/读锁）");
        EXACT.put("healthTakeover", "血量读写接管｜钉血期间由我们当唯一真值源（默认关）");
        EXACT.put("combatMaster", "攻击总闸｜关掉后左键/右键/蓄力/自瞄全部交回原版");
        EXACT.put("leftClickHitAny", "左键可打任意目标｜连友方/装饰实体也算目标");
        EXACT.put("chainKill", "无穷湮灭｜杀一个连带波及周围");
        EXACT.put("chainRange", "湮灭半径（格）");
        EXACT.put("attackOtherEntities", "攻击其他实体｜我方攻击波及第三方实体");
        EXACT.put("attackFakePlayers", "攻击假玩家｜把第三方假人实体也当靶子");
        EXACT.put("attackRealPlayers", "攻击真玩家｜开启后左键/右键/连锁/命令也能命中真人");
        EXACT.put("attackOwnEntities", "攻击我方生物｜开启后连剑灵/召唤物/裸靶也打");
        EXACT.put("allReturnAutoTargets", "全返回自动填表｜处决成功后按结构索引把目标类写进 agent structuralTargets；全局全返回/软空壳开着时不填（避免纯自动目标被当成显式目标绕过只读血覆写护栏）");
                EXACT.put("PlayerAttackGuardMixin#terminalbane$guardAttackOnDetached", "攻击空世界闸｜目标 level 为空时取消 Player.attack（防 NPE 崩客户端）");
EXACT.put("classDowngrade", "降级换类｜把目标的类换成父类，让它自己的免伤/复活方法失效");
        EXACT.put("classTwinSwap", "孪生替换｜换成我方孪生类：die 直接移除、恒判死");
        EXACT.put("onDemandSeal", "按需重定义｜请求 agent 立刻把对手类的方法整替成默认返回");
        EXACT.put("onDemandRedefine", "按需物理重定义｜用 redefineClasses 直接替换对手字节码");
        EXACT.put("heapHunt", "堆扫描兜底｜遍历对象图找账本并清零");
        EXACT.put("swordStallAfterSwitchMs", "时停换手宽限｜松开或切武器后时停再保持的毫秒数");
        EXACT.put("swordStallVisualFreeze", "时停视觉冻结｜开=雨/云/光照/贴图动画/拾取动画/渲染插值都停；关=只停逻辑 tick");
        EXACT.put("stallMatchAttackRange", "时停对齐攻击半径｜冻结圈 = 攻击范围（否则只冻 16 格）");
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

        // 【修651】界面配色：这些键在「界面」页里是滑条，但配置总表/日志里也要有人话名，
        //   否则（S42g）会把它们当成"半中半英标题"报出来。
        EXACT.put("uiPanelColor", "界面配色｜面板底色（十进制 ARGB）");
        EXACT.put("uiPanelBorderColor", "界面配色｜面板描边色");
        EXACT.put("uiTextColor", "界面配色｜主文字色");
        EXACT.put("uiTextDimColor", "界面配色｜次要文字色");
        EXACT.put("uiTextMutedColor", "界面配色｜更淡文字色");
        EXACT.put("uiAccentColor", "界面配色｜强调色（按钮/选中项）");
        EXACT.put("uiTabSelectedColor", "界面配色｜页签选中底色");
        EXACT.put("uiTabHoverColor", "界面配色｜页签悬停底色");
        EXACT.put("uiTrackColor", "界面配色｜开关轨道色（关）");
        EXACT.put("uiKnobColor", "界面配色｜开关/滑条圆钮色");
        EXACT.put("uiSearchColor", "界面配色｜搜索框底色");
        EXACT.put("wanyueTextScale", "婉月皮肤·文字放大｜0原始 / 1 / 2 / 3最大");

        // ---------------- 【车45EC ·修593】全补标签：agent 侧（51） ----------------
        EXACT.put("allReturnStructural", "结构全返回｜命中目标类的 void/boolean 方法恒返回默认值（agent 原始配置默认关；全局全返回开启时随启动自动打开）");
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
        EXACT.put("rebuildSilence", "重建链封印｜重建链即时封印（agent 侧默认关）");
        EXACT.put("rebuildSilenceOnlyDrill", "重建链封印·仅点名｜只对 drillTargets 生效");
        EXACT.put("renderSilenceAll", "渲染哑火·全量｜所有第三方渲染回调一律哑火");
        EXACT.put("renderSilenceMax", "渲染哑火·阈值｜超过只记账不改写");
        EXACT.put("restoreClasses", "反注入·还原｜被注入/重定义 ⇒还原基准字节（mod/agent 共用）");
        EXACT.put("retrofitDelayMs", "补课延迟（毫秒）｜首次补课前等待");
        EXACT.put("retrofitIntervalMs", "补课复查间隔（毫秒）");
        EXACT.put("retrofitReadyTimeoutMs", "补课就绪超时（毫秒）");
        EXACT.put("retrofitRequireWorld", "补课要求世界就绪｜没进世界不补课");
        EXACT.put("retrofitVanilla", "原版补课｜仅点名目标、低频限量 retransform（默认关）");
        EXACT.put("sealEmergencyRewrite", "封印急救重写｜配置变更 ⇒命中类重写一遍");
        EXACT.put("selfAttach", "自附着｜attach 自身 jar（动态加载自用 agent）");
        EXACT.put("vanillaThirdPartyNeuter", "原版调用点哑火｜非白名单调用点（默认关）");
        EXACT.put("watchIntervalMs", "主动反注入间隔（毫秒）");
        EXACT.put("watchSettleMs", "反注入就绪等待（毫秒）");

        // ---------------- 【车45EC ·修593】全补标签：mod 侧（149；restoreClasses 与 agent 共用） ----------------
        EXACT.put("abilityBaselineFix", "能力基线修复｜无敌/飞行/速度等 abilities 被改 ⇒还原");
        EXACT.put("allReturnEnabled", "全局全返回开关｜G 键/控制器右键一键全局开/关；开=对所有已加载外部模组类（含隐藏类）自动结构全返回，关=恢复并清空显式结构目标；默认关（启动按配置同步；显式开启后下一局恢复）");
        EXACT.put("swordStallWholeDimension", "时停·全维度冻结｜开=同维度所有非持剑者实体（含远处 Boss/其它玩家）全部停 tick（默认开）；关=只冻半径内（旧半径模式）");
        EXACT.put("swordStallSeconds", "时停·总时长上限（秒）｜按住右键期间自动续期不会到点失效；松开/切剑后的保留上限，默认 300（范围 30~600）");
        EXACT.put("swordStallFreezePlayers", "时停·冻结其它玩家｜开=时序删去范围内除持剑者外的玩家也停 tick（含假玩家）；关=只冻非玩家实体（默认开）");
        EXACT.put("echoSoftShell", "全局拦截·全局软空壳｜开=agent allReturnAuto+structuralMode=ALL，所有第三方 mod 类方法体→默认返回（含非 void）；关=退出 ALL、恢复 V,Z（控制器全局全返回开着时保留，否则全关恢复）。在 K 界面「反制 › 全局拦截」页开关。");
        EXACT.put("echoGlobalMixinStrip", "全局拦截·全局Mixin抹除｜开=所有第三方 handler$/mixin$/foreign$ 方法体封默认返回（含原版宿主；用户显式放行的命名空间注入的 handler 不碰）；默认关");
        EXACT.put("echoGlobalEventGate", "全局拦截·全局事件闸门｜开=每 500ms 摘除 EVENT_BUS 上非框架/非我方监听（其它内容 mod 事件也会跳；用户显式放行的命名空间监听保留）；默认关");
        EXACT.put("echoGlobalCallStrip", "全局拦截·全局调用剥除｜一键强制 reflectGuard/fileGuard/thread/Unsafe/exit 等基础守卫；默认关（关=恢复原值）");
        EXACT.put("scrubEntityBooleans", "处决·全布尔清零｜除名阶段把目标类继承链上所有实例 boolean 置 false（默认关）");
        EXACT.put("echoDatapackNullGuard", "全局拦截·datapack空key守卫｜跳过第三方 DataPackRegistryEvent 里 key/codec 为 null 的坏注册（默认关）");
        EXACT.put("echoClinitCatch", "全局拦截·类初始化异常吞噬｜开=第三方类 <clinit> 抛异常时吞掉并继续加载（默认开，可能带着半初始化状态继续跑）");
        EXACT.put("echoFmlSink", "全局拦截·FML 构造/事件/方块烘焙异常兜底｜开=全局吞掉 FML 构造/事件/block-bake 异常并继续（默认开，可能掩盖真实报错）");
        EXACT.put("echoModelFallback", "全局拦截·模型兜底｜开=客户端模型取不到/异常时回落空 ModelPart（ModelFallbackSupport；默认开）");
        EXACT.put("echoFieldProtect", "全局拦截·字段保护｜开=agent 在第三方类里剥除对 MinecraftForge.EVENT_BUS 与 Entity.removalReason 的写入（默认开）");
        EXACT.put("echoLoopGuard", "全局拦截·循环保护｜开=agent 周期性采样线程栈，对疑似死循环告警（杀线程默认关闭）；默认开");
        EXACT.put("allReturnLevel", "全返回档位｜1=只压 void（隐蔽） 2=void 优先托管父类/接口实现（AllSuper） 3=所有方法（彻底） 4=合法全返回（重写方法回退父类/接口实现）");
        EXACT.put("allReturnControllerEnabled", "全返回控制器｜物品右键=一键全局开/关，潜行右键=切档，左键=对目标施放/登记（默认开；剑另有 G/H）");
        EXACT.put("allReturnControllerEntityFallback", "控制器/剑·实体回落｜目标实体（禁换类）⇒ 走常规处决链（默认开）");
        EXACT.put("allReturnEntityExperiment", "实体全返回实验｜非结构路线时让实体真换类（控制器/剑共用；默认关·高危：会崩客户端）");
        EXACT.put("allReturnStructuralTargeting", "控制器/剑·结构全返回登记｜显式点名的目标类（隐藏类取归一化基类名）写进 agent structuralTargets（类级哑火，默认开；控制器潜行左键可撤销；全局自动/自动填表不写此名单）");
        EXACT.put("allReturnSwap", "全返回·换实体｜目标实例替换路线（历史 A 路线）");
        EXACT.put("antiRecur", "反制链·复发抑制｜同源 30min≥3 次复发 ⇒建议点名");
        EXACT.put("attackerLedger", "攻击者账本｜记录谁攻击过我方玩家（情报）");
        EXACT.put("attrBaselineFix", "属性基线｜max_health 基线被改 ⇒还原");
        EXACT.put("attrGuard", "属性守护｜移速/攻击/血上限/攻速/护甲/攻距被改 ⇒写回");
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
        EXACT.put("defenseEnabled", "防御总开关｜带剑免伤/免死/回血/清负面总闸");
        EXACT.put("fallFireImmune", "三免｜免摔/免燃/免溺水");
        EXACT.put("fancySword", "剑·旧 2D 星空外观｜开=旧 2D 三层，关=三维像素模型（默认）");
        EXACT.put("fieldIsolation", "字段隔离｜关键开关被外部改 ⇒告警");
        EXACT.put("fieldIsolationRewrite", "字段隔离·回写｜被改的关键开关回写为基线");
        EXACT.put("fieldReconcile", "多路对账｜getter/字段/同步层三路比数（只读观测）"); // 【CR88a】
        EXACT.put("readTrap", "读陷阱定位｜试探值反推 getHealth 真值字段（必回填）"); // 【CR88b · A5】
        EXACT.put("eventCancelAudit", "事件取消镜像｜关键事件被取消时记账（只读）"); // 【CR88d · K5】
        EXACT.put("eventUncancelGuard", "事件反取消｜受保护对象的事件被第三方取消 ⇒ 复位"); // 【修690 D5】
        EXACT.put("trueHealth", "真值血量｜API/字段/同步三路对账判活（只读）"); // 【修690 A2】
        EXACT.put("removedStateSeal", "死亡态硬写收尾｜确认除名后补 dead/deathTime/levelCallback"); // 【修690 A3】
        EXACT.put("iterationVisibility", "迭代面可见性｜表里有、遍历看不见时以表为准"); // 【修690 A6】
        EXACT.put("synchedReadGuard", "同步读层守卫｜受保护玩家血量/吸收槽读真值"); // 【修690 D6】
        EXACT.put("tagSentinel", "datapack tag 哨兵｜replace:true + bypasses_* 扫描（只读）"); // 【CR88d · K6】
        EXACT.put("tagSentinelPositive", "tag 哨兵·正向面｜底牌 entry 还在不在（注册表直读；只提示）"); // 【tbred B1】
        EXACT.put("capabilityAudit", "Capability 审计｜记录挂载的 capability（只读）"); // 【CR88d · K7】
        EXACT.put("capabilityAuditScore", "Capability 分级｜保护对象×血量/免伤形态 ⇒ 嫌疑板/建议点名（只建议）"); // 【tbred B2】
        EXACT.put("eventArbiter", "事件对账｜投递与我方处理器执行窗口对账（只提示）"); // 【tbred B3】
        EXACT.put("identityAudit",  "引用身份校验｜背包/同步 map 被换对象时记账（只读）"); // 【CR88d · A10】
        EXACT.put("entryProbe", "入口探针｜谁在调处决/接管/清场/对账（采样，只读）"); // 【CR88f · B6】
        EXACT.put("combatDiag", "战斗诊断｜聊天栏显示 [攻] 处决步骤链 / [收容] 自愈·不死收容 / [防] 伤害·写血·死亡拦截（默认开；[防] 2.5s 节流，[收容] 成功 30s/类）"); // 【修1032】
        EXACT.put("immortalCustody", "难杀实体通用收容｜停tick、按对象身份逐层删键、世界身份核验；收容成功/回挂强证据时记 24h 自愈类灭绝（/tbk unban 可清，默认开）");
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
        EXACT.put("healthAlwaysFull", "血量恒 20｜受保护玩家 getHealth/原始槽/死亡计时都钉在 20/0（最后防线）");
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
        EXACT.put("fakeDeathRead", "假死读数｜处决目标 getHealth 恒 0，让引擎自己判死");
        EXACT.put("fakeDeathReadTicks", "假死读数时长｜tick（默认 60 = 3 秒）");
        EXACT.put("zeroBounds", "零碰撞箱｜删不掉还站着的目标抓不到人/点选不到");
        EXACT.put("selectorHide", "选择器隐形｜目标对 /kill @e、execute as @e 不可见");
        EXACT.put("selectorHideTicks", "选择器隐形时长｜tick（默认 200 = 10 秒）");
        EXACT.put("damageRotation", "伤害轮换｜一次处决轮流打多种伤害类型");
        EXACT.put("specialDie", "findSpecial 直调 die｜绕过 die 覆写的兜底");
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
        EXACT.put("syncedDataCompat", "同步数据兼容｜补建第三方模组未初始化的同步数据（防登录被踢）");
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
        EXACT.put("muteWitherSounds", "凋零音效静音｜第三方 Boss 借用的凋零声周期静音");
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
        EXACT.put("terminalReplay", "终态回放｜处决连续失败 3 次后，把「死透」的字段组整套回放到目标（血先写 0 验证；写不动就放弃）");
        EXACT.put("serverObjectGuard", "服务端对象守护｜connection/gameMode 被掉包 ⇒反换回");
        EXACT.put("serverPacketGate", "服务端收包闸｜抓进程内伪造包（6 handler）");
        EXACT.put("serverPacketGateBlock", "收包闸·拒｜对可取消包直接取消（默认关=只审计）");
        EXACT.put("slayLightningBurstCount", "击杀闪电·道数｜击杀时环绕闪电的道数");
        EXACT.put("slayLightningBurst", "落雷爆发｜每次击杀都劈＋彩虹环绕");
        EXACT.put("slayLightningSamePoint", "闪电同点｜都劈在同一个点");
        EXACT.put("slotRollback", "槽位回溯｜槽被顶替 ⇒写回原物品");
        EXACT.put("sneakReleaseSweep", "[已停用] 潜行放斩｜历史功能，当前无运行时读取");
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
        EXACT.put("swordEnchants", "满配附魔｜自动补满 9 种 10 级附魔（默认关；附魔光效由 swordGlint 单独控制）");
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
        EXACT.put("swordOverflowAttributes", "剑·溢出属性｜五维属性 +∞（伤害/攻速/幸运/手长/方块距离）");
        EXACT.put("swordParry", "格挡防砍｜正面攻击取消＋弹刀演出");
        EXACT.put("swordParryFreezeSeconds", "格挡冻结（秒）｜攻击者被停住时长");
        EXACT.put("swordParryJustSeconds", "衔尾窗口（秒）｜窗口内被击=双倍冻结");
        EXACT.put("swordParryRiposte", "衔尾反击｜完美格挡后对 16 格内非玩家攻击者自动处决");
        EXACT.put("executionTxn", "处决事务｜同对象合并 / 租约 / 1-5-20 tick 复核 / 战斗黑匣子");
        EXACT.put("executionTxnTtlMs", "事务合并/租约时限（毫秒）");
        EXACT.put("swordEventGateGlobal", "事件门全局旧档｜开=摘全部第三方监听；关=只摘已交战对手根包（默认）");
        EXACT.put("swordParryPulse", "[已停用] 被击弹刀脉冲｜历史功能，当前无运行时读取");
        EXACT.put("swordRefill", "剑自恢复｜剑被清 ⇒1 秒内补发");
        EXACT.put("swordPressBack", "按回去（通用保活）｜剑在背包时每 tick+30ms 强按回满血/revive/清火/能力锁");
        EXACT.put("swordStall", "时序删去斩｜按住右键停住周围生物");
        EXACT.put("swordStallClearFx", "净场动画｜松开右键清全屏粒子");
        EXACT.put("swordStallRadius", "时序删去半径（格）");
        // 【654f】右键全维度清除 + 强度档（新增键必须有中文名，smoke S42g 会查）
        EXACT.put("swordRightClickAll", "右键=全维度清除｜蓄力后松开：清除可清除实体（开启全返回时改走全返回解除）");
        EXACT.put("swordReleaseCrossDimension", "全维度清除·跨维度｜松开右键时清除所有已加载维度的可清除目标（默认开）");
        EXACT.put("swordReleaseClearItems", "全维度清除·清掉落物｜松开右键时清除范围内掉落物与经验球（默认开）");
        EXACT.put("swordReleaseClearBlockEntities", "全维度清除·清方块实体｜松开右键时清除 114 格内第三方方块实体（默认开）");
        EXACT.put("swordReleaseMaxTargets", "全维度清除·目标上限｜单次最多清除多少目标（默认 4096）");
        EXACT.put("swordRightClickPower", "右键清除强度｜0=普通 1=强（强档对打不死的目标走升级链）");
        EXACT.put("swordStallSeconds", "最长蓄力（秒）｜到点自动发动");
        EXACT.put("swordSweep", "挥剑判定｜准星优先，零件按本体结算，冷却每人独立 150 毫秒");
        EXACT.put("swordSectorSweep", "挥剑扇形｜额外横扫多个目标，不检查方块遮挡");
        EXACT.put("swordSectorRange", "扇形处决半径（格）｜默认 128");
        EXACT.put("swordSectorAngle", "扇形半角（度）｜默认 10");
        EXACT.put("swordSectorMax", "扇形单次目标上限｜默认 128");
        EXACT.put("swordBlockInstantBreak", "剑·即时破方块｜开始挖就破坏并掉落（服务端）");
        EXACT.put("defenseWhitelistMode", "名单护体｜只看名单判定防御（不要求持剑；名单留空时按持剑护体）");
        EXACT.put("defenseWhitelist", "护体玩家名单｜逗号分隔");
        EXACT.put("swordSwingBroadcast", "挥剑广播包｜仅单机，需开启左键处决，半径与目标数另设");
        EXACT.put("swordSwingBroadcastRange", "挥剑广播半径（格）｜默认 32，上限 64");
        EXACT.put("swordSwingBroadcastMax", "挥剑广播目标数｜单次最多发几个攻击包");
        EXACT.put("swordYaHoldPurgeRadius", "蓄力全清半径（格）｜默认 32（旧版写死 500；现为兼容旧配置保留）");
        EXACT.put("swordPurgeBudgetMs", "蓄力全清预算（ms/tick）｜到点收手，防卡 tick");
        EXACT.put("labMode", "对照模式｜剑只当普通武器（不处决/不免疫/不免死/不补剑）");
        EXACT.put("swordTierDamage", "剑·面板伤害加成｜原 999（约 1007），研究档自动 20");
        EXACT.put("swordPact", "剑契｜剑被清后金身仍维持 N 秒（D1）");
        EXACT.put("swordPactSeconds", "剑契时长（秒）｜0=关剑契");
        EXACT.put("swordPactSticky", "剑契·本局绑定｜拿过一次剑本局一直算自己人");
        EXACT.put("swordInteractKill", "右键实体处决｜任何交互都是入口");
        EXACT.put("killFinishHard", "收尾·硬移除｜移除包/离开事件/假玩家血量包");
        EXACT.put("killFinishEcho", "收尾·伪造死亡事件｜默认关，只对非玩家");
        EXACT.put("damageMode", "防御档位｜0金身 / 1护盾池 / 2不免疫（D2）");
        EXACT.put("shieldPoints", "护盾池上限（点）｜仅档位1");
        EXACT.put("shieldRegen", "护盾回复（点/秒）｜仅档位1");
        EXACT.put("shieldBreakSeconds", "破盾脆弱期（秒）｜这期间金身/护盾都不生效");
        EXACT.put("shieldRefillSeconds", "破盾后回盾等待（秒）");
        EXACT.put("swordYaHoldClearFx", "按住净空粒子｜按住右键时每 tick 清屏粒子");
        EXACT.put("swordYaHoldPurge", "[已停用] 右键按住·全清｜历史功能，当前无运行时读取");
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
        EXACT.put("voidNoRescue", "禁止虚空拉回｜开=没剑能掉虚空死");
        EXACT.put("swordFlight", "持剑飞行｜开=持我方剑可飞行（与创造模式同款：双击空格开关/跳跃上升/潜行下降，其他模式也能飞）、剑离手落地");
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
        EXACT.put("typeAutoBan", "类型清场·自动连坐｜开＝同类型实体一起清；关＝只清你点名的");
        EXACT.put("typeSweepSeconds", "类型清场·持续秒数｜一次清场持续多久（5~1800 秒）");
        EXACT.put("trackHeal", "追踪修复·重新接入｜把「在世界里但没被追踪」的实体重新接上追踪与分区");
        EXACT.put("freezeChop", "卡顿时打断可疑线程｜客户端卡住时，对可疑第三方线程 interrupt()");
        EXACT.put("pickupHeal", "掉落物/经验亲取兜底｜不依赖分区扫描也能把掉落物/经验收掉");
        EXACT.put("clientCopyWatch", "客户端幽灵副本守望｜服务端补发，治「实体在客户端残留」");
        EXACT.put("lethalCommandBlock", "命令护命闸｜拦「非玩家来源、指向你」的致死/缴械命令（如 /kill、/clear 夺剑）");
        EXACT.put("lethalCommands", "视为致命的命令名单｜逗号分隔；留空用内置表");
        EXACT.put("registrySelfHeal", "自有注册项内存自愈｜我方物品/实体类型被删改时原地回写（只守自有条目）");
        EXACT.put("registryQueryFallback", "注册表查询回退｜异常窗口内只对我方对象的查询返回快照");
        EXACT.put("swordLock", "锁剑模式｜受保护玩家不能把剑放进外部容器（默认关）");
        EXACT.put("externalCommandGuard", "外部命令护栏｜受保护玩家在线时，非玩家来源的 /clear /give /kill 直接取消");
        EXACT.put("externalCommandRoots", "外部命令护栏·根命令｜逗号分隔（默认 clear,give,kill）");
        EXACT.put("externalCommandGuardAllow", "外部命令护栏·放行源｜逗号分隔的命令源/实体名子串；留空=无放行");
        EXACT.put("killSiteSeal", "处决点封禁｜邻接豁免 + EntityType/精确类双匹配 + 下一 tick 扫尾");
        EXACT.put("killSiteSealRadius", "处决点封禁半径（格）｜默认 12");
        EXACT.put("killSiteSealTtlMs", "处决点封禁时长（毫秒）｜默认 30000");
        EXACT.put("killSiteSealSweepPerTick", "处决点扫尾每 tick 上限｜默认 4");
        EXACT.put("returnPlaceGuard", "关背包归还护栏｜防第三方包装列表卡死（默认开）");
        EXACT.put("returnPlaceMaxLoops", "归还单次最大循环数｜超过掉落在脚下（默认 8）");
        EXACT.put("removalReplay", "移除包节拍重播｜处决后按 Fibonacci tick 重播移除包（仅 ERASED/幽灵）");
        EXACT.put("removalReplayMaxTargets", "重播队列上限（目标数）｜默认 256");
        EXACT.put("removalReplayPacketsPerTick", "重播每 tick 包预算｜默认 8（每包 128 id）");
        EXACT.put("spawnFieldGuard", "随身禁生场｜场主附近已选类型停 tick / 拒绝加入");
        EXACT.put("nearbyTypeScanRange", "附近活体类型扫描半径（格）｜默认 128");
        EXACT.put("spawnFieldRadius", "随身禁生场半径（格）｜默认 128，随玩家移动");
        EXACT.put("nearbyTypeBanPersist", "随身禁生场按存档落盘｜默认关（只在本局内存生效）");
        EXACT.put("wardHoldGraceMs", "刚持剑宽限（毫秒）｜换手/开背包那几秒仍免疫死亡（默认 5000）");
        EXACT.put("allyMods", "盟友 mod 名单｜我方不拦这些 mod（清空即恢复拦截）");
        EXACT.put("nbtSourceEnabled", "无限 NBT 获取器开关｜关掉后只提示「已被配置关闭」");
        EXACT.put("nbtSourceMaxCount", "NBT 获取器·单次上限｜一次最多给多少个（1~64）");
        EXACT.put("fakeHolderHealth", "假玩家·血量｜默认 40");
        EXACT.put("fakeHolderName", "假玩家·名字前缀｜默认「假·」+ 你的名字");
        // 【修703】语义扩展：除"无敌/移除闸"外，也管假玩家的渲染宿主写回与兜底自绘（见 FakeHolderRenderGuard/FallbackRender）
        EXACT.put("fakeHolderInvulnerable", "假玩家·无敌+渲染保护｜默认关（关掉后能被当活靶打，也不再兜底自绘）");
        EXACT.put("fakeHolderVisible", "假玩家·进玩家列表｜开＝客户端能看见它（默认开）");
        EXACT.put("bareSwordWard", "裸靶带剑免死｜背包放我方剑后不再被一刀打死（默认开；关＝回到旧版半截行为）");
        EXACT.put("configVersion", "配置版本｜自动迁移旧上帝档用（2=当前）");
        EXACT.put("configGuard", "配置防回写守卫｜做实验时请关掉它（否则你改的键会被写回，结论无效）");
        EXACT.put("counterFloorOff", "档位地板·总闸｜开＝档位不再强制拉起关键防线（文件里写什么就是什么）");
        EXACT.put("puppetSwordHit", "自家剑可打傀儡｜测试/清场用（默认开）");
        EXACT.put("puppetVoidRescue", "傀儡掉虚空拉回｜默认开");
        EXACT.put("dropDedupe", "掉落物去重兜底｜治「每防一次清包，地上就多一份掉落」");
        EXACT.put("spawnOnlyModded", "召唤/假玩家·只看模组生物｜默认开");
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
        EXACT.put("screenPurgeFrameClear", "清屏·抹帧（第四层）｜默认关；只用于拦「GLSL 直接画屏」的对手，开了世界画面会被清空（只剩 HUD）");
        EXACT.put("distanceSpoof", "距离污染｜对手在自己的 tick 内算「它到玩家」的距离时放大 100 格，近战/远程/追击全部落空（渲染不受影响）");
        EXACT.put("attributeSuppress", "属性压制｜点名对手攻击力/护甲/移速归零，每 16 tick 复核；不碰血量");
        EXACT.put("aiDisarm", "AI 解除｜点名对手清目标 + 关 AI，每 16 tick 复核；关掉后它仍会追打");
        EXACT.put("itemQuarantine", "拦截后清包｜拦下第三方动你背包后，把它的物品清出去");
        EXACT.put("itemQuarantineKeep", "清包保留名单｜按物品显示名跳过（内置保留：强制死亡、死亡物品；默认只保留“强制死亡”）");
        EXACT.put("itemQuarantineOnHealthWrite", "写血守卫命中也清包｜默认关（否则对手写一次血就清一族物品）");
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
        // 【修850】改血两键
        EXACT.put("terminalModeIndex", "合并终端·全局模式｜没有 NBT 覆盖时用它（换物品不丢）");
        EXACT.put("terminalLastIndex", "合并终端·上次模式｜潜行+右键=快速切回上次模式");
        EXACT.put("swordAttackMode", "剑·攻击模式｜0=全链 1=改血(命中即全量写血+起钉/读锁，跳底层强摘) 2=旧值兼容(同改血)");
        EXACT.put("swordHealthOnly", "剑·改血开关｜开=改血（命中即全量写血+起钉/读锁，每 tick 持续写 0）；关=全链处决（默认）");
        EXACT.put("healthBarOnAim", "持剑瞄准·显示生物血量｜准心对准生物时画血条（默认开）");
        EXACT.put("repeatActionBrake", "重复动作闸（通用）｜tick 过慢/日志洪泛时采样服务端线程，自动封反复执行的第三方方法（含非 void 安全默认/空集合；暂停期不触发；默认开）");
        EXACT.put("logNoiseFilter", "日志降噪｜对 Log4j2 重复/洪泛日志限流（ERROR/FATAL 不拦，第三方 INFO 4 条/5s、WARN 6 条/5s；默认开）");
        EXACT.put("healthOnlyForce", "改血·超时兜底｜开=30 tick 未移除则强制致死/移除（默认）；关=超时后记录放弃，不强制移除");
        EXACT.put("healthOnlyRounds", "改血·每 tick 写入轮数｜默认 2，对抗写回钩子");
        EXACT.put("deathItemTokens", "死亡掉物·名字特征｜逗号分隔；留空用内置表");
        EXACT.put("deathItemOffenders", "死亡掉物·已抓过的物品｜拦截时自动学习并持久化");
        EXACT.put("lagLedger", "卡顿归因台账｜记录 tick 间隔/帧率/堆/最近重活（写 FCL/terminalbane-lag-ledger.txt）");
        EXACT.put("puppetAnchor", "傀儡锚定｜挡第三方对剑御傀儡的瞬移，超距自动回传");
        EXACT.put("trustPublicFlags", "信任公开目录的旗标文件｜mod 侧默认开（同时采信公开目录，会告警）；agent 侧默认关（只认私有目录）");
        EXACT.put("prefixes", "对手类前缀（封印）｜contains 匹配，按需配置");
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

        // ---------------- 【2026-12-15】高级页"直译兜底"补全 --------------
        // 这些键原来不在 EXACT 里，K 界面高级页只能显示逐段直译名 +「未收录详细说明」。
        // 这里逐个改成中文人话（名称｜一句话说明）。
        EXACT.put("deepHealthCoverage", "深层改血（血不在普通血量槽也能改）｜对已判死的目标多路写血：字段、能力模块、对象图、存档数据都试一遍。专治血量不放在原版血量槽里的自定义 Boss，只碰已判死目标。");
        EXACT.put("deepRemovalCoverage", "深层移除（删除被架空时的补刀）｜调 remove() 却还在世界里时，再按各种移除回调、区块回调、内部表项删一轮。只对非玩家、已确认除名的目标生效。");
        EXACT.put("superStyleAdaptive", "自适应真伤（血越厚打得越重）｜真伤按目标的最大血量自动放大，专门对付血量特别高的目标。");
        EXACT.put("superStyleReflect", "受击反伤（被打也还手）｜目标被击中时，把同样的伤害回敬给攻击者（走强制伤害，不走原版攻击流程）。");
        EXACT.put("superStyleAreaDecay", "广域削血（打一只，周围一起掉血）｜挥剑命中后，对周围非我方生物按最大血量比例削一圈血。会波及附近生物，默认关。");
        EXACT.put("superStyleAreaExecute", "广域一刀清（命中后范围内一起处决）｜学对手的挥剑清场：范围内非我方生物全部进处决链。会波及很多目标，默认关。");
        EXACT.put("superStyleRemovalLoop", "移除后复核再补删｜把目标从实体表摘掉后再查一遍，发现还在表里就立刻再删一轮。");
        EXACT.put("readbackChain", "改血读回验证（写不进去就换招）｜每一步写血后都读回确认是否生效，失败自动换成下一种写法。");
        EXACT.put("sustainedPressure", "持续施压（按回血速度追着打）｜对一直自己回血的顽固目标，按它的回血速度持续压血量。");
        EXACT.put("maxHealthTactic", "降血上限（血钉死时压上限）｜对手把血量上限锁死时，改降它的最大生命值来突破。");
        EXACT.put("deathVerdict", "统一死亡裁决 + 封图腾｜用一套统一判定决定目标死没死，并封掉不死图腾复活。");
        EXACT.put("superStyleClamp", "受保护实体血量钳制｜把受保护实体的血量限制在 0 到（上限−1）之间，防止异常回血。");
        EXACT.put("immortalRenderHide", "隐藏已收容实体的模型｜关掉 = 恢复显示模型（服务端仍会收容它），只影响画面，不影响处理。");
        EXACT.put("hideModMobRender", "隐藏其他模组生物（仅画面）｜让其他模组的生物不显示，玩家和我方召唤物不受影响。只改画面，不改服务端实体。");
        EXACT.put("swallowRealDeath", "持剑时吞掉真实死亡界面｜手里拿着剑时，即使服务端判定真死也不弹死亡界面，继续走护体。关掉 = 真死就正常弹死亡界面。");
        EXACT.put("goldenNoDeath", "金身档不死（金身档 + 持剑）｜金身档且手里有剑时，任何死亡都直接否决并把血回满。");
        EXACT.put("goldenTwinGuard", "金身状态双影子校验｜用两份混淆存储互相校验金身状态，发现被第三方改过就改回原值。");
        EXACT.put("bodyProofGuard", "保命代码完整性自检｜随机出题检查核心保命方法有没有被改名或替换，防止对手把整个方法体换掉。");
        EXACT.put("screenBanGuard", "自动关闭第三方弹窗｜反复弹出的第三方界面自动关掉（原版、我方、盟友的界面不动）。");
        EXACT.put("pickInvisibleGuard", "隐身生物不可被准星选中｜让“看不见但还能被点中”的模组生物选不中。关掉 = 恢复原版行为。");
        EXACT.put("tickKeepalive", "防玩家卡住（tick 保活）｜玩家进世界后不能动、收不到 tick 时自动修复。");
        EXACT.put("tickForensics", "tick 卡住取证｜记录玩家 tick 异常的证据，方便排查“人动不了”。");
        EXACT.put("annihilateHostileOnly", "归零兽只清敌对目标｜只对敌对和对手目标生效。关掉 = 除玩家和我方外全清（危险）。");
        EXACT.put("sessionDigest", "每 60 秒写一行会话摘要｜只写一行文本到日志/台账，不改任何游戏行为。");
        EXACT.put("deathTickItemEnabled", "背包死亡物品开关｜物品放在背包里，就每 tick 把自己打进死亡链（全档位生效，可右键切换）。");
        EXACT.put("deathTickItemNoDrop", "死亡物品不可丢弃｜禁止按 Q 丢弃或一键清包把它丢掉。");
        EXACT.put("anchorSpawnGuard", "拦截远处原点的空投生成｜有第三方实体在离所有玩家很远的原点柱生成时拦下；若要在原点柱做实验可以关掉。");
        EXACT.put("bridgeTokenLegacyMirror", "桥令牌兼容旧版 APK｜让旧版 APK 也能用（桥另有签名校验兜底）。");
        EXACT.put("fieldAnchor", "字段回溯锚（拍底片/回滚）｜允许对实体拍字段快照并按需回滚（物品『回溯锚』的后端）。");
        EXACT.put("fieldAnchorSelf", "字段锚允许用于玩家｜允许对玩家（包括自己）拍字段底片。错一次可能秒杀真人，默认关。");
        EXACT.put("fieldAnchorStrictRollback", "字段回滚严格模式｜回滚失败时按严格模式处理，默认关。");
        EXACT.put("fieldStamp", "因果戳（字段指纹/差异）｜只读记录实体字段指纹和变化（物品『因果戳』的后端）。");
        EXACT.put("dummyInvulnerable", "靶子无敌｜开启后靶子不受任何伤害。");
        EXACT.put("dummyNoDeath", "靶子免死｜血量归零也不死（锁在 1 点）。");
        EXACT.put("dummyKnockbackProof", "靶子免疫击退｜开启后靶子不会被击退或位移。");
        EXACT.put("dummyInvisible", "靶子隐身｜靶子看不见，但仍能被击中。");
        EXACT.put("dummySwordWard", "靶子持剑金身模式｜模拟“拿着剑的玩家”有多抗打：锁血 + 免死 + 免伤 + 清死亡态。");
        EXACT.put("dummyDamageLog", "靶子受伤记录｜每次被击记录伤害来源和数值（右键靶子查看）。");
        EXACT.put("dummyDeathBroadcast", "靶子死亡播报｜靶子死亡时向全场播报击杀者和伤害类型。");
        EXACT.put("dummyHitBroadcast", "靶子受击播报｜每次被打都在聊天栏显示伤害数值、来源、类型。");
        EXACT.put("dummyStats", "靶子统计数据｜受击播报附带累计伤害、最大一击、连击、每秒伤害（DPS）和用时。");
        EXACT.put("swordIdentitySeize", "剑身份抢占｜背包里没有我方剑时，把对手塞进来的假剑换回我方剑（开着容器或创造模式时不抢）。");
        EXACT.put("settlementTakeover", "结算接管（强制按伤害结算）｜对手削伤害或取消事件时，按原始伤害×1.6+6 强制结算穿透。");
        EXACT.put("sealOpponentHeal", "封对手回血｜点名对手使用回血事件时直接取消，让它回不了血。");
        EXACT.put("sealOpponentRespawn", "封对手复活｜点名对手想取消自己的死亡事件来复活时，驳回它的取消。");
        EXACT.put("slotPinpoint", "武器槽位引用校验｜每 tick 比对手里和副手的物品对象，抓被原地替换成第三方剑的情况。");
        EXACT.put("executionQueue", "处决排队（按威胁度）｜本 tick 的时间预算用完后，目标按威胁度排队（重档每 tick 1 个、轻档 8 个），不再先到先得。");
        EXACT.put("threadInterrupt", "允许打断第三方线程｜默认只记录不打断（打断服务端线程会卡顿）；需要时手动开。");
        EXACT.put("objectPurgeEnabled", "方块实体执法（清指定方块实体）｜每 2 秒扫描玩家周围被点名的方块实体并移除，默认关。");
        EXACT.put("allDamageTypes", "全伤害类型遍历｜固定 6 种伤害之后，再遍历整个伤害类型注册表每种打一次（含第三方类型）。");
        EXACT.put("proxyGetterLock", "动态代理锁血（读血恒为 0）｜用 Java 动态代理包住目标的血量读取方法，让它恒返回 0。");
        EXACT.put("slopeLethalWrite", "斜率反解写血｜采样两个点推断“数据源→血量读数”的换算关系，反解出让对方血量归零的写入值。");
        EXACT.put("extinctionPersist", "灭绝持久化（重启仍禁生成）｜把击杀目标的类型和 UUID 写盘，重启后仍禁止该类型生成或加入游戏，默认关。");
        EXACT.put("killStateMachine", "击杀状态机收尾｜击杀后由独立计时器等 N tick 再统一清理（代替一次性收尾）。");
        EXACT.put("recursiveHolderExempt", "事件对象图豁免持剑者｜遍历事件里的对象引用，识别到持剑者时豁免（防误伤自己）。");
        EXACT.put("atkPeelShell", "处决第 1 步：剥保命壳｜处决时清掉目标的无敌帧、药水效果和伤害吸收。");
        EXACT.put("atkWallBreak", "处决第 2 步：破自定义防御｜清除对手自己实现的无敌墙、面板外血量。");
        EXACT.put("atkTrueDamage", "处决第 3 步：真伤轮｜打 20000 点真伤，并在多种伤害类型之间轮换重试。");
        EXACT.put("atkHealthWrite", "处决第 4 步：兜底写血｜直接 setHealth(0)，并用多种方式把血量写死。");
        EXACT.put("atkForceDeath", "处决第 5 步：强制死亡｜直接调用 die()，并绕过被对手改成空实现的方法。");
        EXACT.put("atkForceErase", "处决第 6 步：强制移除｜把目标从实体存储里摘掉。关掉 = 只按原版死亡流程走。");
        EXACT.put("atkSuppressRegister", "处决第 7 步：压制登记｜把“处决了却还活着”的目标登记进压制名单，每 100ms 阶梯补刀。");
        EXACT.put("atkLedgerOwe", "处决第 8 步：欠账补刀｜没打成的刀记入账本：每 tick 补打，前 3 次重放真伤+写 0 血，之后强摘。");
        EXACT.put("defBadEffectsClear", "防御：每 tick 清减益效果｜清掉中毒、凋零、饥饿、失明、黑暗、缓慢、虚弱、挖掘减速、反胃、漂浮等 10 种效果。");
        EXACT.put("respawnCrusherEnabled", "复活粉碎｜处决时登记位置，2 秒扫描一次，原地复活的对手自动补刀。");
        EXACT.put("wipeSentinelEnabled", "全清哨兵｜实体总数突然暴跌时触发反击，防止被对手一把清空。");
        EXACT.put("defHeartbeat", "防御心跳｜周期性体检保护玩家的血量和死亡计时，发现异常立刻修复。");
        EXACT.put("attributePurge", "属性清零（攻击/护甲/韧性/击退/移速）｜把点名对手的危险属性基础值归零（只压基础值挡不住 +1000 这种加成）。");
        EXACT.put("attributeMaxHealthZero", "清对手最大生命值｜把点名对手的最大生命值改成 0，让任何治疗都被夹回 0。真玩家不碰。");
        EXACT.put("effectStrip", "剥离有益药水效果｜每 tick 移除点名对手身上的抗性、吸收、再生、生命提升、伤害提升等增益。");
        EXACT.put("nbtStateScrub", "NBT 复活状态键清零｜把对手存档数据里 revive/phase/shield/invuln 这类复活、护盾字段清零（tb.* 不动）。");
        EXACT.put("capabilityRecon", "能力模块只读侦察｜记录点名对手挂了哪些能力模块和数值字段，只写日志不改数据。");
        EXACT.put("opponentTickFreeze", "冻结对手 tick｜点名对手的每 tick 逻辑直接短路，它的回血、反击、复活都不跑（已死目标照常消失）。");
        EXACT.put("preemptAssault", "打不死的目标先来一轮总攻｜同一目标连续打不死时，下一次出手先拆掉它的基础设施再走常规链。某些目标上会卡 5 秒左右，可在 APK 一键关掉。");
        EXACT.put("sharedRenderClassSeal", "封公共渲染类（生物都画不出来）｜把第三方共享渲染基类改成空实现，依赖它的生物全部不显示。只在愿意牺牲可见性换封印时打开。");
        EXACT.put("reentryRepair", "类加载重入修复｜对手变换类时嵌套加载会把静态字段覆盖成别的类名，这里改成等长读取本地槽来修正（只修不改变逻辑）。");
        EXACT.put("classNameGuard", "类名护栏｜交回 JVM 的字节里类名必须等于请求的类名，不符就重读原始字节，防止把 A 的字节交给 B 导致崩溃。");
        EXACT.put("safeModeRepair", "安全档也做类修复｜安全模式（只观测）下仍做“让对手的类能正常加载”的等长修复，封印和哑火仍全部关闭。");
        EXACT.put("fieldWriteGuard", "拦第三方写我方字段｜在写入点拦住第三方改我方开关和字段，防止对手偷偷拨开关。");
        EXACT.put("fieldReadGuard", "拦第三方读我方字段｜第三方读我方静态字段时返回默认值（false/0/null），不让它拿我方状态做判断。");
        EXACT.put("structuralMode", "结构模式参数｜决定结构处理方式（V,Z 等），一般不用改。");
        EXACT.put("cmdFileEnabled", "文件命令通道（旧方式）｜允许用手机里的命令文件操控 agent。默认关，优先走 mod 桥。");
        EXACT.put("moduleWatch", "原生模块巡检｜每 30 秒对比一次进程加载的原生模块清单，发现新增就记账（只记录）。");

        EXACT.put("allyExecAudit", "盟友的执行层也审计｜盟友模组如果自带 agent/hook 层也要审计，不能按名字整包放过。");
        EXACT.put("allyStrictSource", "盟友来源双证｜盟友类若落在 agent/hook/JVMTI 等执行层命名空间，必须同时命中 jar 白名单才放行。");
        EXACT.put("orphanLoaderAudit", "私生类加载器审计｜记录不是白名单加载器定义的类（只记账，60 秒一轮）。");
        EXACT.put("launchPipeBodyAudit", "启动管道方法体自证｜每 60 秒读运行期字节，比对有没有人改启动管道的方法体（只告警）。");
        EXACT.put("criticalMethodBaseline", "核心方法基线｜首次见到 getHealth/setHealth/setRemoved/EventBus.post/玩家 die 时记录方法体签名，之后比对（只审计）。");
        EXACT.put("criticalMethodRestore", "核心方法体被改时自动还原｜发现核心方法体被改写时自动还原。默认关，建议先审计一轮再开。");
        EXACT.put("selfBodyGuard", "我方方法体自证｜我方类结构没变但方法体被换掉也算被改写，防止把校验方法换成恒真返回。");
        EXACT.put("auditSweep", "全量审计巡检（较重）｜周期性全量扫描类，占内存和性能，只在取证时打开。");
        EXACT.put("unsafeEnumGuard", "封 Unsafe 枚举｜防止对手用 Unsafe 直接改枚举或内存（默认开）。");
        EXACT.put("accessAcl", "写准入总闸｜拦第三方通过反射或 Unsafe 往原版和我方对象写入的总开关。");
        EXACT.put("comboAudit", "组合规则审计｜识别对手一连串操作组合（只留证据，不处置）。");
        EXACT.put("entityStoreWriteGuard", "实体表写守护｜拦第三方直接写实体表字段（按字段归属+名字白名单，不动原版、Forge、JDK 类）。");
        EXACT.put("nativeAtomicSeal", "原生规则自动派生通配版｜把点名的原生调用规则自动扩展成通配版（只作用于第三方类）。");
        EXACT.put("staticKillSeal", "直杀调用面封印｜拦截第三方“直接杀掉实体”的调用方式，默认开。");
        EXACT.put("agentCmdSigRequired", "agent 命令强制签名｜agent 命令面必须带 nonce+HMAC 签名。默认关（灰度用）。");
        EXACT.put("securityFloor", "安全键下限保护｜记录安全关键开关的启动值，运行期被改就还原并告警。");
        EXACT.put("tierAlignWithMod", "档位跟 mod 对齐｜agent 和 mod 两边取更保守的档位；读不到 mod 配置就用本侧的值。");
        EXACT.put("heartbeatQuickMs", "快速心跳周期（毫秒）｜在 30 秒主心跳之间追加的轻量检查间隔（默认 2000）。");

        // ---- K 界面补充：AutoPages 可见但此前缺词条的键 ----
        EXACT.put("commandWindowIsolation", "命令窗口隔离｜执行命令时开 250ms 窗口，让 @e/@a 等实体/玩家选择器对第三方失明（默认开）");
        EXACT.put("allReturnAuto", "自动全返回｜agent 自动把命中的第三方类加入结构全返回（agent 原始配置默认关；全局全返回开启时随启动自动打开）");
        EXACT.put("globalMixinStrip", "全局 Mixin 抹除｜把第三方 Mixin 处理器方法体封成默认返回（默认关；会大面积影响其它模组）");
        EXACT.put("healthGetterShield", "getHealth 护栏｜在健康读取入口加闸，绕开第三方污染的 getHealth 注入（agent 侧默认开）");
        EXACT.put("reflectCacheShield", "反射缓存盾｜只封「清理 JDK 反射缓存」形状的第三方方法体，不封整类（agent 侧默认开）");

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
        return "暂无中文说明（可对照名称理解；配置文件中也有原键名注释）";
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