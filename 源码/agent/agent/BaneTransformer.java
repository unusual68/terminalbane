package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.IllegalClassFormatException;
import java.security.ProtectionDomain;
import java.util.Locale;

/**
 * 类文件转换器：只对“对手前缀”命中的类做改写，其它类零开销放过。
 * <p>
 * 时机说明：JVMTI 的 ClassFileLoadHook 在**类真正被 JVM 定义之前**触发，
 * 位于 Mixin / ModLauncher 全部 Java 层转换器**之后** —— 因此本 agent 的改写真值最终版本，
 * 对手的 Mixin 插件无法删除我们的修改。
 */
public final class BaneTransformer {

    /** 【修626-H】线程面池化规则（懒解析缓存）。 */
    static volatile java.util.List<CallFix> POOL626 = null;

    volatile AgentConfig cfg;

    /** mod 域被注入钩子（修5：调用点替换前要验证目标类加载器能看到它）。 */
    static final String HOOK_BRIDGE_CLASS = "com.terminalbane.core.HookBridge";

    /** 技术监控计数（第27轮）。 */
    static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger> TECH =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 第31轮修12（D 组 14）：危险技术「来源类#技术」计数（供【情报】页排行）。 */
    static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger> DANGER =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 【第32轮修110】“我们自己发起的 retransform”标记（ThreadLocal）——自己发起的一律跳过“还原基线”。 */
    static final ThreadLocal<Boolean> SELF_TRANSFORM = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** 标记一段“自己发起的 retransform”（由 TBAgent.retransformBatch 包住）。 */
    public static void enterSelfTransform() {
        SELF_TRANSFORM.set(Boolean.TRUE);
    }

    /** 解除标记。 */
    public static void exitSelfTransform() {
        SELF_TRANSFORM.set(Boolean.FALSE);
    }

    static boolean selfTransform() {
        return Boolean.TRUE.equals(SELF_TRANSFORM.get());
    }

    /** 统计（供日志）。 */
    static volatile int seenTargets = 0;
    static volatile int patchedClasses = 0;

    // ================= 【接手轮 · 2026-10-15】(f1) 规则命中表 =================
    //  每个闸门包一层 R.test(原判据)：**返回值原样透传（零行为变更）**，只多记一次"放行/拦下"。
    //  为什么：A2 自检只说"配置与名单的现状"，说不出"这条判据本局有没有被走到"。
    //  读法与"从没走到"清单见落盘文件 FCL/terminalbane-rule-hits.txt；将来表驱动重写(f2)靠两版命中表比对做等价性验证。
    static final RuleTable.Rule R_SELF_JUMP =
            RuleTable.rule("254.selfJumpGate", "自跳服务/基础设施类豁免（启动期不改写）", "selfJump", "开");
    static final RuleTable.Rule R_PRE_READY_QUIET =
            RuleTable.rule("469.preReadyQuiet", "就绪前静默（第三方不改写）", "bootQuiet", "开");
    static final RuleTable.Rule R_PRE_READY_THIRD =
            RuleTable.rule("626.preReadyThirdParty", "就绪前第三方总闸（含点名豁免）", "preReadyDefense", "开");
    static final RuleTable.Rule R_VANILLA_HOST =
            RuleTable.rule("CS46b.vanillaHostGate", "原版宿主闸门（须显式点名或开 vanillaHostSeal）", "vanillaHostSeal", "关");
    static final RuleTable.Rule R_HOST_PREFIX_SEAL =
            RuleTable.rule("626P.hostPrefixSeal", "原版宿主前缀封印放行（VANILLA_WATCH + 前缀规则）", "-", "开");
    static final RuleTable.Rule R_HIT_ANY =
            RuleTable.rule("CORE.hitAny", "主命中判据（前缀命中/调用点规则/强制第三方）", "-", "-");
    static final RuleTable.Rule R_STORM_GATE =
            RuleTable.rule("463.stormGate", "重转换风暴闸（第三方重定义我方类限频）", "-", "开");
    static final RuleTable.Rule R_SELF_PROTECT =
            RuleTable.rule("088.selfProtect", "自保护（我方类不许被改）", "protectSelf", "开");
    static final RuleTable.Rule R_SELF_BASELINE =
            RuleTable.rule("169.selfBaseline", "自我基线还原（被改写 ⇒ 还原 jar 原版）", "selfBaseline", "开");
    static final RuleTable.Rule R_PSEUDO_INSTR =
            RuleTable.rule("234.pseudoInstr", "伪仪器封印（第三方自实现 Instrumentation）", "pseudoInstrSeal", "开");
    static final RuleTable.Rule R_IRON_WALL =
            RuleTable.rule("272.ironWall", "铁壁（jar 字节校正 + 生成类坏方法手术）", "-", "开");
    static final RuleTable.Rule R_RESEAL_THROTTLE =
            RuleTable.rule("626CM.resealThrottle", "重封节流（同字节/预算/退避）", "-", "开");
    static final RuleTable.Rule R_PRESEAL_VERIFY =
            RuleTable.rule("AQ.preSealVerify", "封印前 JVM 校验（过不了就放弃改写）", "preSealVerify", "开");
    static final RuleTable.Rule R_AUTOWRAP =
            RuleTable.rule("046.autoWrapGuard", "容器子类自动哑火（自动识别阻断判断）", "autoWrapGuard", "开");

    /** 【车45EW ·修613】LWJGL 帧检视折叠计数（首 5 条明细 + 每 50 条一条进度）。 */
    static final java.util.concurrent.atomic.AtomicInteger LWJGL_FRAME_SEEN =
            new java.util.concurrent.atomic.AtomicInteger();

    // ===== 第31轮修46：**自动检测模组 / 自动拦字节码**的统计（供界面显示）=====
    /** 被自动判定为“容器子类”并改写的类数。 */
    static volatile int autoWrapClasses = 0;
    /** 最近自动处理的类名（点格式，最多留 40 个）。 */
    public static final java.util.List<String> AUTO_WRAP_NAMES =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
// ===== 第31轮修51：**拦截 Mixin 注入**的统计 =====
    /** 被“哑火第三方 handler$ 调用”处理过的类数。 */
    static volatile int mixinGuardClasses = 0;
    /** 最近被拦截的类名（点格式，最多 40 个）。 */
    public static final java.util.List<String> MIXIN_GUARD_NAMES =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());

    /** 界面用：拦截 Mixin 摘要。 */
    public static String mixinGuardSummary() {
        int n = mixinGuardClasses;
        if (n <= 0) {
            return "0 个类（未发现第三方 handler$ 注入）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(n).append(" 个类");
        synchronized (MIXIN_GUARD_NAMES) {
            int show = Math.min(3, MIXIN_GUARD_NAMES.size());
            for (int i = 0; i < show; i++) {
                sb.append(i == 0 ? "：" : "、").append(MIXIN_GUARD_NAMES.get(i));
            }
            if (MIXIN_GUARD_NAMES.size() > show) {
                sb.append(" 等");
            }
        }
        return sb.toString();
    }

    /** 【第32轮修211】JDK/平台自带根包（bootstrap 域出现它们 = 正常，不算“被注入”）。 */
    /** 【修347-W15】类来源判定（加宽版）：/mods 或可写目录 ⇒ 第三方；
     *  **另外**：名字不在「原版 / JDK / Forge / Sponge / Mixin / ASM / Mojang / 我方」白名单里 ⇒ **也当第三方**。
     *  <p>为什么：红队第五轮 W15（来源判定盲区）—— 原来的判据只有 fromMods/fromWritable，
     *  对手把 jar 放进 libraries/、versions/ 或由 boot layer 加载时，它**既不算原版也不算第三方**，
     *  落进「灰区」⇒ 启动扫描链（会 `getClassLoader()==null` 直接跳过）与即时封印全链**跳过它**。
     *  加宽后它会被当第三方看待（形状判据仍必须命中才会封印 ⇒ 不会误伤普通库）。
     */
    static boolean foreignSource(java.security.ProtectionDomain pd, String className) {
        try {
            if (ClassOrigin.fromMods(pd) || ClassOrigin.fromWritable(pd)) {
                return true;
            }
            if (className == null || className.length() == 0) {
                return false;
            }
            return !ClassOrigin.nameLooksLikeFramework(className);
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean isJdkRoot(String className) {
        if (className == null) {
            return false;
        }
        return className.startsWith("java/") || className.startsWith("javax/") || className.startsWith("jdk/")
                || className.startsWith("sun/") || className.startsWith("com/sun/")
                || className.startsWith("org/w3c/") || className.startsWith("org/xml/")
                || className.startsWith("org/ietf/") || className.startsWith("org/jcp/");
    }

    /**
     * 第31轮修52：**精确预筛**“类里有没有 Mixin 生成的处理器名”。
     * <p>形如 {@code handler$zzc000$modid$name}：`handler$` 后面必须是 **5~6 位字母数字（hash 段）且再跟一个 `$`**。
     * <p>修51 只用 `handler$` 子串判断 ⇒ 会被**字符串字面量**（例如界面说明文字里的 `handler$*`）误判；
     * 收紧后这类误报消失。
     */
    static boolean looksLikeMixinHandlerBytes(byte[] b) {
        try {
            if (b == null) {
                return false;
            }
            byte[] p = "handler$".getBytes("UTF-8");
            outer:
            for (int i = 0; i + p.length + 7 <= b.length; i++) {
                for (int j = 0; j < p.length; j++) {
                    if (b[i + j] != p[j]) {
                        continue outer;
                    }
                }
                // 后面 5~6 位字母数字
                int k = i + p.length;
                int ok = 0;
                while (ok < 6 && k < b.length && isAlnum(b[k])) {
                    k++;
                    ok++;
                }
                if (ok < 5) {
                    continue;
                }
                // 再要求紧跟着一个 '$'
                if (k < b.length && b[k] == (byte) '$') {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return false;
    }

    static boolean isAlnum(byte c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** 廉价判断：类字节里是否出现过某个 ASCII 串（用于“有没有 handler$”预筛）。 */
    static boolean bytesContain(byte[] b, String s) {
        try {
            if (b == null || s == null || s.length() == 0) {
                return false;
            }
            byte[] p = s.getBytes("UTF-8");
            outer:
            for (int i = 0; i + p.length <= b.length; i++) {
                for (int j = 0; j < p.length; j++) {
                    if (b[i + j] != p[j]) {
                        continue outer;
                    }
                }
                return true;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return false;
    }

    /** 界面用：自动检测摘要。 */
    public static String autoWrapSummary() {
        int n = autoWrapClasses;
        if (n <= 0) {
            return "0 个（未发现“容器子类”型拦截器）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(n).append(" 个类");
        synchronized (AUTO_WRAP_NAMES) {
            int show = Math.min(3, AUTO_WRAP_NAMES.size());
            for (int i = 0; i < show; i++) {
                sb.append(i == 0 ? "：" : "、").append(AUTO_WRAP_NAMES.get(i));
            }
            if (AUTO_WRAP_NAMES.size() > show) {
                sb.append(" 等");
            }
        }
        return sb.toString();
    }
    /** 第31轮修11：基准字节码表（**按 ClassLoader 分组** —— 同一类名在不同加载器里互不干扰）。 */
    static final java.util.Map<ClassLoader, java.util.concurrent.ConcurrentHashMap<String, byte[]>> BASELINE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    static volatile int restoredClasses = 0;

    /** 【第32轮修112】漂移上报：最近被还原的类名（最多 40，供 stats / 界面）。 */
    public static final java.util.List<String> RESTORED_NAMES =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
    /** 【第32轮修88】自保护计数：拒绝对 com.terminalbane.* 的重定义/重转换次数。 */
    static volatile int selfProtected = 0;
    /** 【第32轮修169】自我基线累计还原次数。 */
    static volatile int selfBaselineFixes = 0;
    /** 【修1276】其中"结构一样、方法体被换掉"的次数（selfBodyGuard 命中）。 */
    static volatile int selfBodyFixes = 0;
    /** 【第32轮修173】反侦察计数：第三方引用我方命名空间的类数。 */
    static volatile int probeCount = 0;
    // ===== 【第32轮修215】L1 四缝计数（来源三证 / 引导域降信任 / 动态定义审计 / Mixin 形态审计）=====
    static volatile int disguisedCount = 0;
    /** 【第32轮修224b】伪装判定熔断阈值（超过即自动关闭该防线）。 */
    static final int DISGUISE_FUSE = 60;
    static volatile int bootDistrustCount = 0;
    static volatile int dynAuditCount = 0;
    static volatile int mixinShapeCount = 0;
    static volatile int lifeSourceHits = 0; // 【第32轮修216】被 mod 标记的保活源（承载物）命中数

    /** 【车45BO ·修557】修328 的“点名范围”判据：`rebuildSilenceOnlyDrill=true` 时，
     *  只有类名命中 `drillTargets`（点名对手包名；斜杠/点号两种写法都认）才允许走重建链封印。 */
    /** 【车45BR ·修559】来源判定：这个类是不是“mods 目录里的内容 mod”（且不是点名对手）。
     *  用途：内容 mod（尤其混淆打包的，如全知之刃的 `a/b/c/**`）字节里**没有**命名空间字样 ⇒
     *  修451 的“字节白名单”匹配不到 ⇒ 只能按**来源 jar** 兜底豁免整类封印。 */
    static boolean contentModSource(java.security.ProtectionDomain pd, String slashName) {
        try {
            if (pd == null || slashName == null || slashName.length() == 0) {
                return false;
            }
            if (slashName.startsWith("com/terminalbane/")) {
                return false;
            }
            if (DrillTargets.isDrill(slashName.replace('/', '.'))) {
                return false; // 点名的对手不算“内容 mod”，照旧处理
            }
            String loc = "";
            try {
                java.security.CodeSource cs = pd.getCodeSource();
                loc = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString();
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            if (loc.length() == 0) {
                return false;
            }
            String low = loc.toLowerCase(java.util.Locale.ROOT);
            return low.contains("/mods/") || low.contains("%2fmods%2f") || low.contains("mods%2f");
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return false;
    }

    static boolean drillHit328(AgentConfig c, String slashName) {
        try {
            if (slashName == null || slashName.length() == 0) {
                return false;
            }
            // 走现成的 DrillTargets（它自己读 properties 的 `drillTargets=`，点号/斜杠都认）
            return DrillTargets.isDrill(slashName.replace('/', '.'));
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return false;
    }
    static volatile int lifeSourceRejected = 0; // 【第32轮修222】被拒绝的可疑条目数（来源校验不过）
    static volatile int lifeSourceMethodCut = 0; // 【第32轮修225】方法级断链规则已安装数
    static volatile int busAuditHits = 0; // 【第32轮修226】“会调用 unregister”的第三方类数（拔线嫌疑人）
    static volatile int probeClasses217 = 0; // 【第32轮修217】含我方标识串的第三方类数（= 探测痕迹）
    /** 【第32轮修173】第三方类字节里引用了我方命名空间（com/terminalbane）→ 反侦察判据。 */
    public static boolean bufferReferencesUs(byte[] b) {
        return Integrity.containsAscii(b, "com/terminalbane");
    }

    // ================= 第31轮修60：全量原版补课 的统计 =================

    /** 「全量原版补课」累计 retransform 过的原版类数。 */
    public static volatile int retrofitted = 0;
    /** 补课过程中**真的被我们改写**的类数（= 封印/替换真的生效了）。 */
    public static volatile int retrofitPatched = 0;
    /** 最近一次补课的时间/结果文本。 */
    public static volatile String retrofitLast = "尚未补课（启动后 " + "约 20 秒开始）";
    /** 第31轮修62：“游戏就绪”门槛的状态（等待中 / 已就绪 + 命中的判据 / 超时）—— 给界面与统计文件看。 */
    public static volatile String retrofitReady = "尚未开始";

    // ================= 第31轮修63：「主动反注入（每 30 秒校准）」的统计 =================

    /** 校准轮数。 */
    public static volatile long watchRounds = 0L;
    /** 累计重定义成功的类次。 */
    public static volatile long watchOk = 0L;
    /** 累计重定义失败的类次（某个类不许重定义时会 +1 —— 它是修60 吃过亏的那个坑）。 */
    public static volatile long watchFail = 0L;
    /** 最近一轮的结果文本。 */
    public static volatile String watchLast = "尚未校准（启动后约 30 秒开始）";

    /** 【修626-Z】给 Mod 界面读：A1 封印对账单（点名了但没封到的会被点名）。 */
    public static String sealAuditSummary() {
        try {
            return SealAudit.summary(TBAgent.liveCfg());
        } catch (Throwable t) {
            return "封印对账单：不可用（" + t + "）";
        }
    }

    /** 【修626-Z】给 Mod 界面读：A2 防线自检（哪些保护在生效 / 哪些闸门在推迟）。 */
    public static String defenseSelfCheck() {
        try {
            return SealAudit.selfCheck(TBAgent.liveCfg());
        } catch (Throwable t) {
            return "防线自检：不可用（" + t + "）";
        }
    }

    /** 给 Mod 界面 / 统计文件读的摘要。 */
    public static String watchSummary() {
        return "主动反注入 " + watchRounds + " 轮｜成功 " + watchOk
                + (watchFail > 0 ? "失败 " + watchFail : "") + "｜" + watchLast;
    }

    /** 给 Mod 界面读的摘要。 */
    public static String retrofitSummary() {
        return "补课：" + retrofitted + " 个原版类（其中被改写 " + retrofitPatched + "）｜就绪："
                + retrofitReady + "｜" + retrofitLast;
    }

    /** 第31轮修12：原版关键类清单（这些类也缓存基线 + 可被「主动反注入」校准）。
     * <p>【第32轮修111】扩圈 12 → 33：按「对手实际注入过的战线」补全（实体管道 / 回调 / 管理器 / 数据属性 / 分数板 / 网络命令 / 区块）。 */
    public static final java.util.List<String> VANILLA_WATCH = java.util.Arrays.asList(
            "net/minecraft/world/item/ItemStack",
            "net/minecraft/world/entity/Entity",
            "net/minecraft/world/entity/LivingEntity",
            "net/minecraft/world/entity/Mob",
            "net/minecraft/world/entity/player/Player",
            "net/minecraft/world/level/Level",
            "net/minecraft/world/level/entity/EntityTickList",
            "net/minecraft/server/level/ServerLevel",
            "net/minecraft/server/level/ServerPlayer",
            "net/minecraft/client/Minecraft",
            "net/minecraft/client/player/LocalPlayer",
            "net/minecraft/client/multiplayer/ClientLevel",
            // 第31轮修59：★这个类是“每 tick 反扑”的宿主，而且实测**从没经过本 transformer**
            //（她的 mixin 注入进 `MinecraftServer.tickServer` 的 handler 一直在跑，agent 日志里却 0 条记录）
            // ⇒ 靠“主动反注入（每 30 秒 retransform 一次）”把它拉回来，handler 才会被 mixin 封印掉。
            "net/minecraft/server/MinecraftServer",
            // ===== 【第32轮修111】扩圈·实体管道族（对手"阻止移除"链最爱注入的一串）=====
            "net/minecraft/world/level/entity/EntityLookup",
            "net/minecraft/world/level/entity/EntitySection",
            "net/minecraft/world/level/entity/EntitySectionStorage",
            "net/minecraft/util/ClassInstanceMultiMap",
            "net/minecraft/server/level/ChunkMap",
            "net/minecraft/server/level/ServerLevel$EntityCallbacks",
            "net/minecraft/client/multiplayer/ClientLevel$EntityCallbacks",
            // ===== 【第32轮修111】扩圈·实体管理器与回调（preventRemoval 注入点）=====
            "net/minecraft/world/level/entity/PersistentEntitySectionManager$Callback",
            "net/minecraft/world/level/entity/TransientEntitySectionManager$Callback",
            "net/minecraft/world/level/entity/PersistentEntitySectionManager",
            "net/minecraft/world/level/entity/TransientEntitySectionManager",
            // ===== 【第32轮修111】扩圈·数据 / 属性（改血 / 改属性注入点）=====
            "net/minecraft/network/syncher/SynchedEntityData",
            "net/minecraft/world/entity/ai/attributes/AttributeInstance",
            "net/minecraft/world/entity/ai/attributes/AttributeMap",
            "net/minecraft/world/entity/EntityType",
            // ===== 【第32轮修111】扩圈·分数板 / 团队（八云紫式操作面）=====
            "net/minecraft/world/scores/Scoreboard",
            "net/minecraft/world/scores/PlayerTeam",
            // ===== 【第32轮修111】扩圈·网络 / 命令（断连 / 踢人注入点）=====
            "net/minecraft/server/network/ServerGamePacketListenerImpl",
            "net/minecraft/server/commands/KickCommand",
            // ===== 【第32轮修111】扩圈·区块（容器面）=====
            "net/minecraft/server/level/ChunkHolder",
            "net/minecraft/world/level/chunk/LevelChunk",
            // 【第32轮修178】扩圈·背包/效果/食物/伤害/输入（对手常打的面）
            "net/minecraft/world/entity/player/Inventory",
            "net/minecraft/world/effect/MobEffectInstance",
            "net/minecraft/world/food/FoodData",
            "net/minecraft/world/damagesource/DamageSource",
            "net/minecraft/client/KeyboardHandler",
            "net/minecraft/client/MouseHandler",
            // 【修307】补上渲染链宿主：对手 coremod 往 `LevelRenderer.m_109599_`(renderLevel) 里插
            // `CoreModHooks.renderAfterEntities`（CFR 实锤）——先纳入观察名单（本车只做“检测面补全”，
            // 真正的中和由 PatcherSilence.silenceCoreTargets 对**被调目标方法**下手）。
            "net/minecraft/client/renderer/LevelRenderer",
            // 【修454·客户端命门】渲染分发（`EntityRenderer.m_7392_` 的调用点桥宿主）——
            //   不在名单里 ⇒ 从没被“基线缓存 / 每 30s 校准”碰过 ⇒ 渲染静音桥可能一直没装上。
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher", // 【修454】
            // 【修454·客户端命门】客户端包处理面（我们的包守卫/审计都落在这里）。
            "net/minecraft/client/multiplayer/ClientPacketListener"); // 【修454】

    /** 【修1071】对账节流：5 分钟一次（挂 TBAgent 10 秒看门狗循环）。 */
    private static volatile long lastWatchAuditMs = 0L;
    /** 【修1071】agent 启动时刻：开局 10 分钟宽容期内不做"半数未见"评判（类是渐进加载的）。 */
    private static final long BOOT_MS = TrustedClock.monoMillis();

    /**
     * 【修1071】VANILLA_WATCH 名单加载对账：封印/补课/桥宿主三套判据都吃这份名单，
     * 名单类因版本升级改名/移动后判据**静默落空**（失防了自己不知道）。这里每 5 分钟
     * 用「已加载类索引」对一次账：已见 X/Y；连续多轮"名单类大量未见"时明确提示
     * "可能是版本升级导致名单失配"——把静默失防变成可见告警。只读索引，绝不触发类加载。
     */
    static void vanillaWatchAudit() {
        long now = TrustedClock.monoMillis();
        if (now - lastWatchAuditMs < 300_000L) {
            return;
        }
        lastWatchAuditMs = now;
        try {
            java.lang.instrument.Instrumentation inst = TBAgent.instrumentation();
            if (inst == null) {
                return;
            }
            int seen = 0;
            java.util.List<String> missing = new java.util.ArrayList<String>();
            for (int i = 0; i < VANILLA_WATCH.size(); i++) {
                String slash = VANILLA_WATCH.get(i);
                Class<?> c = LoadedIndex.bySlashName(inst, slash);
                if (c != null) {
                    seen++;
                } else if (missing.size() < 6) {
                    missing.add(slash);
                }
            }
            int total = VANILLA_WATCH.size();
            // 宽容期：开局 10 分钟内类是渐进加载的，只报数不做失配评判
            boolean graceOver = now - BOOT_MS > 600_000L;
            if (seen < total) {
                AgentLog.info("[修1071 名单对账] VANILLA_WATCH 已加载 " + seen + "/" + total
                        + (missing.isEmpty() ? "" : "；未见：" + String.join(", ", missing))
                        + (graceOver && seen * 2 < total
                                ? " —— 半数以上未见：**可能 Minecraft/Forge 版本升级导致名单失配**"
                                  + "（封印/补课/桥宿主判据会静默落空），请核对名单或更新版本"
                                : ""));
            }
        } catch (Throwable t) {
            AgentLog.count("silent:BaneTransformer");
        }
    }

    /**
     * 【修693】我方**防线核心类**基线缓存名单。
     *
     * <p>为什么单独一份、不塞进 {@code VANILLA_WATCH}：那份名单还会驱动“原版类补课/前缀封印”，
     * 把 mod 类放进去会顺带触发那些链路。这里只做两件事：\
     * ① {@link #cacheBaseline} 把它们的**首载字节**存进 BASELINE；
     * ② 对手 retransform/redefine 时走既有 {@code restoreClasses} 基线还原，顶回原字节。
     * <p>JVMTI 原生 Redefine 不走 Java transformer，仍由运行期字节巡检/进程隔离兜（docs/79）。
     */
    public static final java.util.List<String> SELF_WATCH = java.util.Arrays.asList(
            "com/terminalbane/core/DefenseSeal",
            "com/terminalbane/core/HolderWard",
            "com/terminalbane/core/BaneGuard",
            "com/terminalbane/core/PlayerLifecycleCoordinator",
            "com/terminalbane/core/CallerGuard",
            "com/terminalbane/core/StaticFieldSentinel");

    /** 基线缓存的类总数（统计用）。 */
    public static int cachedBaselineCount() {
        try {
            int n = 0;
            for (java.util.concurrent.ConcurrentHashMap<String, byte[]> m : BASELINE.values()) {
                if (m != null) {
                    n += m.size();
                }
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 第31轮修12：危险技术计数摘要（模组画像用）。 */
    public static String techSummary() {
        try {
            if (TECH.isEmpty()) {
                return "(无)";
            }
            StringBuilder sb = new StringBuilder();
            for (java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicInteger> e : TECH.entrySet()) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(e.getKey()).append('=').append(e.getValue().get());
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "(读取失败)";
        }
    }

    /** 取某个加载器的基准表（create=false 时可能为 null）。 */
    static java.util.concurrent.ConcurrentHashMap<String, byte[]> baselineMap(ClassLoader loader, boolean create) { // 【修274】包级：InjectSweep 复用
        try {
            java.util.concurrent.ConcurrentHashMap<String, byte[]> m = BASELINE.get(loader);
            if (m == null && create) {
                m = new java.util.concurrent.ConcurrentHashMap<>();
                BASELINE.put(loader, m);
            }
            return m;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 【第32轮修160】modded 类注册表：从 /mods/ 装载过的类（点号小写；上限 8 万条）。 */
    static final java.util.Set<String> MODDED_CLASSES =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【第32轮修160】给 mod 侧判据用：这个类是否从 mods 目录装载（含“躲进原版命名空间”的对手）。 */
    public static boolean isModdedClass(String dotLower) {
        try {
            return dotLower != null && MODDED_CLASSES.contains(dotLower.toLowerCase(java.util.Locale.ROOT));
        } catch (Throwable t) {
            return false;
        }
    }

    // 【退修231 · 2026-09-22】下面这三个成员（STARTUP_SKIPPED / startupSkipped / referencesLoaderApi / startupCaps）
    // **当前未接线**：用户要求退修 231，行为已移除，只留判据与画像能力备用。
    // 重新启用：在 transform() 的修230 基础设施豁免之后，恢复那段
    //   `if (!LifeSourceTargets.gameReady() && referencesLoaderApi(classfileBuffer)) { … return null; }`
    // 并在 waitUntilGameReady 就绪分支里重新接上 startupSkipped() 的 retrofit 即可。
    /** 【第32轮修231·已退】启动期豁免的“加载器插件类”清单（world=1 后回补）。 */
    static final java.util.Set<String> STARTUP_SKIPPED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【第32轮修231】启动期豁免清单快照（供就绪后 retransform 回补）。 */
    public static java.util.List<String> startupSkipped() {
        try {
            return new java.util.ArrayList<String>(STARTUP_SKIPPED);
        } catch (Throwable ignored) {
            return new java.util.ArrayList<String>();
        }
    }

    /**
     * 【第32轮修231】字节里是否引用“加载器 API / Instrumentation”（便宜的结构性判据，不用解析类）。
     * <p>命中的类在**启动期**一律不改写：它们是“把游戏装起来”的插件（ModLauncher 转换服务、
     * 自跳注入器、java agent 辅助类），动它们会让启动器初始化断链。
     */
    public static boolean referencesLoaderApi(byte[] b) {
        try {
            if (b == null || b.length == 0) {
                return false;
            }
            String s = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
            // 【第32轮修232】扩全：`cpw/mods/modlauncher/`（任意，含 Launcher/LaunchPluginHandler/
            // TransformingClassLoader/TransformationServiceDecorator/TransformStore）与 Unsafe ——
            // 实测 某内容模组 的 MyLib2 就是靠 `Launcher.INSTANCE` + getDeclaredField/setAccessible/Field.set
            // + Unsafe.objectFieldOffset 改写启动器私有字段（含 launchPlugins）。
            return s.contains("cpw/mods/modlauncher/")
                    || s.contains(AgentStrings.join("java/lang/instrument/", "Instrumentation"))
                    || s.contains("cpw/mods/bootstraplauncher/")
                    || s.contains("net/minecraftforge/fml/loading/")
                    || s.contains("sun/misc/Unsafe")
                    || s.contains("jdk/internal/misc/Unsafe");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【第32轮修232】启动期“能力画像”（纯审计）：这个类**有没有本事改启动链**。
     * <p>判据全部是常量池字符串扫描：Unsafe 写字段 / 反射私有字段 / Instrumentation / 启动器内部类型。
     */
    public static String startupCaps(byte[] b) {
        try {
            if (b == null || b.length == 0) {
                return "无";
            }
            String s = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
            StringBuilder sb = new StringBuilder();
            if (s.contains("sun/misc/Unsafe") || s.contains("jdk/internal/misc/Unsafe")) {
                sb.append("Unsafe写字段 ");
            }
            if (s.contains("setAccessible")) {
                sb.append("反射私有字段 ");
            }
            if (s.contains(AgentStrings.join("java/lang/instrument/", "Instrumentation"))) {
                sb.append("Instrumentation ");
            }
            if (s.contains("cpw/mods/modlauncher/LaunchPluginHandler")) {
                sb.append("直摸LaunchPluginHandler ");
            }
            if (s.contains("cpw/mods/modlauncher/Launcher")) {
                sb.append("直摸Launcher ");
            }
            if (s.contains("StackTraceElement")) {
                sb.append("调用者指纹 ");
            }
            if (s.contains("defineClass") || s.contains("defineHiddenClass")) {
                sb.append("自造类 ");
            }
            String out = sb.toString().trim();
            return out.isEmpty() ? "无" : out;
        } catch (Throwable ignored) {
            return "未知";
        }
    }

    /** 【第32轮修230】已豁免（未改写）的“加载器/引导基础设施”类数（日志可见，前 12 个点名）。 */
    static volatile int loaderInfraSkipped = 0;

    /** 【修626｜B 方案】世界就绪前被推迟改写的**第三方**类数（日志前 12 个点名）。 */
    static volatile int preReadyDeferred = 0;

    /** 【修626】推迟计数（供自证行/体检）。 */
    public static int preReadyDeferredCount() {
        return preReadyDeferred;
    }

    /** 【第32轮修230】豁免计数（体检用）。 */
    public static int loaderInfraSkippedCount() {
        return loaderInfraSkipped;
    }

    /**
     * 【第32轮修230】是否“加载器/引导基础设施”类（结构性包名前缀，**零 mod 名单**）。
     * <p>这些类负责把游戏装起来：ModLauncher 与安全 Jar 层、Forge 加载层、EventBus 基础设施、
     * Mixin 的启动/服务层、启动器包装（mio）、JDK 与 LWJGL 底座。
     * <p>判定依据与现有 {@code mixinGuardAllow}（spongepowered/cpw/fml/mio/forge…）同一思路：
     * 这一层是**平台自身**，不是对手；改写它只会把平台弄坏。
     */
    /** 【车45AP · 修526】类名（斜杠形式）是否命中 cfg.sealClasses（contains 匹配，与 BytecodeEditor 同口径）。
     *  <p>用途：静默期（装模期）唯一被放行的“登录链例外”判据 —— 只对我方显式点名要封印的类生效。
     */
    boolean matchesSealConfig(String slash) {
        return NameMatch.isNamedClass(this.cfg, slash);   // 【审查 P1-5】唯一判据
    }

    /** 【修626】生成类包装器（{@code __X_...} / {@code $$Lambda}）——
     *  这类类**必须放行**：修272 的「生成类坏方法字节手术」在 1384 行，位于就绪门之后，
     *  而它治的正是这种类里的 VerifyError 坏指纹（不治 ⇒ 对方 mod 在构造期 Class.forName 就崩）。
     *  口径与 {@link #sealOrphanGenerated} 一字不差，免得两处慢慢漂移。 */
    static boolean isGeneratedWrapper(String slash) {
        try {
            if (slash == null || slash.length() == 0) {
                return false;
            }
            String simple = slash.substring(slash.lastIndexOf('/') + 1);
            return simple.startsWith("__") || slash.contains("$$Lambda");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修626】显式点名（{@code sealTargets} = 「类#方法」）是否覆盖这个类；点号/斜杠都认。 */
    boolean matchesSealTarget(String slash) {
        return NameMatch.isNamedTargetClass(this.cfg, slash);   // 【审查 P1-5】唯一判据
    }

    public static boolean isLoaderInfra(String slash) {
        try {
            if (slash == null || slash.isEmpty()) {
                return false;
            }
            // 【第32轮修233】JDK 核心包也是“底座”：永不当对手处理（也更不能被回补 retransform）
            if (slash.startsWith("java/") || slash.startsWith("javax/")) {
                return true;
            }
            return slash.startsWith("cpw/mods/")
                    || slash.startsWith("net/minecraftforge/fml/")
                    || slash.startsWith("net/minecraftforge/eventbus/")
                    || slash.startsWith("net/minecraftforge/forgespi/")
                    || slash.startsWith("net/minecraftforge/coremod/")
                    || slash.startsWith("mio/")
                    || slash.startsWith("org/spongepowered/asm/launch/")
                    || slash.startsWith("org/spongepowered/asm/service/")
                    || slash.startsWith("jdk/")
                    || slash.startsWith("sun/")
                    || slash.startsWith("com/sun/")
                    // 【车45AL · 修521】Nashorn/coremod JS 脚本类：不碰（45AJ/45AK 两局都在这里报
                    //   「字节码处理失败（跳过 org/openjdk/nashorn/internal/scripts/Script$Recompilation$N$…）::
                    //    IllegalStateException: 未知常量池 tag」⇒ 装模期白烧；它们是 Forge coremod 的载体，
                    //    改它没有攻防收益，只有拖慢/干扰 coremod 的风险）
                    || slash.startsWith("org/openjdk/nashorn/")
                    || slash.startsWith("org/openjdk/nashorn/internal/scripts/")
                    // 【车45AM · 修523】库类也豁免：45AL 局的 39 条「未知常量池 tag」全落在 `oshi/**`
                    //   （某内容模组/靶/FCL 用的系统信息库）⇒ 解析它们既无攻防收益又白烧装模时间。
                    || slash.startsWith("oshi/")
                    || slash.startsWith("com/sun/jna/")
                    || slash.startsWith("com/google/")
                    || slash.startsWith("io/netty/")
                    || slash.startsWith("org/slf4j/")
                    || slash.startsWith("org/apache/")
                    || slash.startsWith("org/joml/")
                    || slash.startsWith("it/unimi/dsi/")
                    || slash.startsWith(AgentStrings.join("org/object", "web/asm/"))
                    || slash.startsWith("org/lwjgl/");
        } catch (Throwable ignored) {
            return false;
        }
    }



    /** 【修626-S · 2026-10-11】**按字节判据**决定要不要放这一类进封印：
     *  类的常量池里出现了我们配置的前缀（例如 {@code foreign$}）⇒ 说明**这个类里已经被注入了对手的 handler**
     *  ⇒ 无论它是原版类还是 mod 类、无论**世界就绪前后**加载，都必须放行让封印落下去。
     *
     *  <p>为什么必须这样（实机三次踩坑）：对手的 mixin 类**不走我们的变换器**（Mixin 用自己的加载链），
     *  而它注入的 handler 是**复制进原版宿主类**的 —— 所以唯一可靠的打法就是在**宿主类加载时**按字节判据认出它。
     *  之前的做法依赖"类名在 VANILLA_WATCH 里"＋"就绪门豁免"，实机证明仍会漏（宿主类就绪前加载、
     *  名单偶尔对不上）。字节判据与加载时机、类名清单全部无关。 */
    static boolean bytesSealWanted(AgentConfig cfg, byte[] buf) {
        try {
            if (cfg == null || buf == null || buf.length == 0) {
                return false;
            }
            // 【修626-AC · 性能】字节级扫描：以前每个类都 `new String(整个类字节)`（几万类 × 几十 KB
            //   ⇒ 数 GB 的临时对象），这正是"进游戏很慢"的主因之一。现在零大分配。
            for (String sm : cfg.sealMethods) {
                if (sm == null || sm.length() < 3 || !sm.endsWith("*")) {
                    continue;
                }
                String pre = sm.substring(0, sm.length() - 1);
                if (pre.length() < 2) {
                    continue;
                }
                if (FastScan.containsAscii(buf, pre)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return false;
    }

    /** 【修626-P】"承载对手注入的原版关键类"＋"配置里存在前缀封印规则" ⇒ 需要在本类上落封印。
     *  <p>为什么要在**启动期静默**（修469）之外单独放行：对手把取消逻辑注入到
     *  {@code net/minecraft/world/entity/LivingEntity} 这类**原版关键类**里，而这些类恰恰是在
     *  **世界就绪之前**加载的 —— 若被启动静默挡住，前缀封印永远落不下去（"没杀死八云紫"的真因）。 */

    /** 【修626-U · 2026-10-11】**就绪前防线目标判据**（用户指令：让升级手段在"世界就绪前"也生效）。
     *
     *  <p>背景：原来的"就绪门"（修626）在**世界就绪前一律不改写第三方类**（防打坏对方静态初始化）；
     *  实操后果：对手的类（点名对手的 util / 守护线程 / 事件总线 / 容器代理…）在**就绪前**就把自己装好了，
     *  我们的封印/中性化/调用点修复要等就绪后才生效 ⇒ **升级手段整体慢半拍甚至落空**。
     *
     *  <p>本判据把这些类挑出来放行（其余第三方类仍保持"就绪前不动"的原安全策略）：
     *  ① 字节里带我们的封印前缀（已被注入的宿主类）；② sealClasses/sealTargets 命中；
     *  ③ **点名对手整包**（drillTargets 前缀匹配）。安全阀：{@code preReadyDefense=false} 退回旧策略。
     */
    boolean defenseTarget626u(AgentConfig cfg, String className, byte[] buf, boolean bytesWanted) {
        try {
            if (cfg == null || !cfg.preReadyDefense) {
                return false;
            }
            if (matchesSealConfig(className) || matchesSealTarget(className)) {
                return true;
            }
            if (bytesWanted) {
                return true;
            }
            if (className != null) {
                String dot = className.replace('/', '.');
                if (cfg.drillCovers(dot)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return false;
    }


    static boolean sealHost626p(AgentConfig cfg, String className) {
        try {
            if (className == null || cfg == null) {
                return false;
            }
            boolean prefixRule = false;
            for (String sm : cfg.sealMethods) {
                if (sm != null && sm.endsWith("*")) {
                    prefixRule = true;
                    break;
                }
            }
            // 【修626-CS46】★必须显式开启★才允许封原版宿主（默认 false）：
            //   否则"学到前缀 ⇒ 封 LivingEntity ⇒ 与 Mixin/Forge 类定义撞车 ⇒ 启动崩"会复现。
            if (!cfg.vanillaHostSeal) {
                return false;
            }
            return prefixRule && VANILLA_WATCH.contains(className);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public BaneTransformer(AgentConfig cfg) {
        this.cfg = cfg;
    }

    /** 【第32轮修91】热重载：配置更新后替换引用（对"之后新加载的类"立即生效）。 */
    public void setCfg(AgentConfig c) {
        if (c != null) {
            this.cfg = c;
        }
    }

    /** 【修478】取证落盘（本地验尸 / 复现用）。 */
    static void writeDump(String path, byte[] b) {
        if (b == null) {
            return;
        }
        try {
            java.io.FileOutputStream fo = new java.io.FileOutputStream(path);
            try {
                fo.write(b);
                fo.flush();
            } finally {
                fo.close();
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
    }

    /** 【修476】数字节里 "StackMapTable" 出现次数（纯字节扫描，不反射、不碰类元数据）。 */
    static int countStackMapTable(byte[] b) {
        if (b == null) {
            return -1;
        }
        final char[] k = "StackMapTable".toCharArray();
        int n = 0;
        outer:
        for (int i = 0; i + k.length <= b.length; i++) {
            for (int j = 0; j < k.length; j++) {
                if ((b[i + j] & 0xFF) != (k[j] & 0xFF)) {
                    continue outer;
                }
            }
            n++;
        }
        return n;
    }

    /** 【修483 · 车20】帧救援总开关（默认开）。纯属性读取，类初始化期不碰类元数据。 */
    static final boolean FRAME_RESCUE = !"0".equals(System.getProperty("tb.frameRescue"));

    /** 【修483 · 车20】是否允许**静默期**（就绪前）也做帧救援。默认**关**：
     *  车19 实机证据 —— 静默期救 = 在 LWJGL 初始化那一刻改写其字节（Library 21870→22073 等），
     *  主线程随即停在 Loading ImmediateWindowProvider fmlearlywindow 再无一行。 */
    static final boolean FRAME_RESCUE_QUIET = "1".equals(System.getProperty("tb.frameRescueQuiet"));
    /** 性能诊断仅报告实机观测到会导致可见尖峰的 ≥400ms 单类变换，减少正常加载噪声。 */
    static final long SLOW_TRANSFORM_MS = 400L;
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> SLOW_LOG_LAST =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final java.util.concurrent.atomic.AtomicLong SLOW_LOG_FOLDED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SLOW_LOG_LAST_SUMMARY =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * 【修1292】慢类小表：类名（斜杠）→ 本局最慢一次 ms。
     * <p>为什么单独一张表：`SLOW_TRANSFORM_MS` 是 400ms，只抓"一眼可见的尖峰"；
     * 而实机里更多是"一批类各 30–80ms"叠成卡顿。这里 ≥20ms 就记，最多 64 条，
     * 由 stats 文件落一行 TOP8，下次排查直接看类名。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> SLOW_CLASS_TOP =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final int SLOW_CLASS_TOP_MAX = 64;

    /** 【修1292】记一个慢类（同名保留最慢的一次；表满整体清空重来，内存有界）。 */
    static void noteSlowClass(String slashName, long ms) {
        try {
            Long prev = SLOW_CLASS_TOP.get(slashName);
            if (prev != null && prev.longValue() >= ms) {
                return;
            }
            if (prev == null && SLOW_CLASS_TOP.size() >= SLOW_CLASS_TOP_MAX) {
                SLOW_CLASS_TOP.clear();
            }
            SLOW_CLASS_TOP.put(slashName, Long.valueOf(ms));
        } catch (Throwable ignored) {
            /* 允许：诊断失败不影响类变换 */
        }
    }

    /** 【修1292】慢类 TOP8（stats 落盘用）。 */
    public static String slowClassesLine() {
        try {
            if (SLOW_CLASS_TOP.isEmpty()) {
                return "（无 ≥20ms 的类变换）";
            }
            java.util.List<java.util.Map.Entry<String, Long>> list =
                    new java.util.ArrayList<java.util.Map.Entry<String, Long>>(SLOW_CLASS_TOP.entrySet());
            list.sort(new java.util.Comparator<java.util.Map.Entry<String, Long>>() {
                @Override
                public int compare(java.util.Map.Entry<String, Long> a, java.util.Map.Entry<String, Long> b) {
                    return Long.compare(b.getValue().longValue(), a.getValue().longValue());
                }
            });
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (java.util.Map.Entry<String, Long> e : list) {
                if (n >= 8) {
                    break;
                }
                if (n > 0) {
                    sb.append('｜');
                }
                String cn = e.getKey().replace('/', '.');
                int dot = cn.lastIndexOf('.');
                sb.append(dot > 0 ? cn.substring(dot + 1) : cn)
                        .append('=').append(e.getValue().longValue()).append("ms");
                n++;
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /**
     * 【20261224 · 双通道去重】隐藏外壳（proxyRef）与 {@link RetransformBridge} 可能在同一轮 retransform 中
     * 各被 JVM 回调一次（本机实测两者都收）。去重在两个转发入口（HiddenTransformer.dispatch / RetransformBridge）
     * 用“首份处理完后的出口标记”完成：同一线程/类/classBeingRedefined 的第二份在 30ms 内到达即跳过，
     * 不再依赖“首份处理耗时”（单类变换可长达数百 ms，入口时间窗会误判）。否则 Heartbeat.beats 每轮 +2
     * 被误判成“重复注册”的旧逻辑虽已修成 countOf>1 才删，但每轮双份处理仍浪费且 selfMiss 噪声。
     */
    static final java.util.concurrent.atomic.AtomicLong DEDUP_FORWARDS = new java.util.concurrent.atomic.AtomicLong();
    /** 【20261225】隐藏类双通道去重跳过次数（同一回调被第二通道重复送进 transform 的次数）。 */
    static final java.util.concurrent.atomic.AtomicLong HIDDEN_DEDUP = new java.util.concurrent.atomic.AtomicLong();

    /** 【修654】单类变换耗时累计（每 1000 类打一行平均/最大，判断瓶颈在 JVM 还是我们）。 */
    static final java.util.concurrent.atomic.AtomicLong TF_COUNT = new java.util.concurrent.atomic.AtomicLong();
    static final java.util.concurrent.atomic.AtomicLong TF_TOTAL_NS = new java.util.concurrent.atomic.AtomicLong();
    /** 【修895】FakePlayer 系类的一次性加载点名（只打一次）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean FAKEPLAYER_TRACED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    static final java.util.concurrent.atomic.AtomicLong TF_MAX_NS = new java.util.concurrent.atomic.AtomicLong();

    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) throws IllegalClassFormatException {
        // 【CR85j · roadmap 4.1】1437 行的主体搬到 BanePipeline（纯位置变化，逻辑未改）。
        // 【修654】单类变换耗时自证：本局启动期实测只有 ~16 类/秒（02:12:20→02:13:01 的 41s 空档），
        //   但分不清是 JVM 加载/校验还是我们的管线。这里覆盖**所有 return 路径**计时，
        //   并按类累计进 Prof（每 1000 类一行）；仅单类 ≥400ms 时单独留一条，降低正常冷启动 I/O。
        long t0 = System.nanoTime();
        TransformOrder.begin();
        // 【20261225】隐藏类重转换：CFLH 回调名形如 pkg/Cls+0x…（Class.getName 形如 pkg.Cls/0x…）。
        //   在入口归一化成基类斜杠名，让 structuralTargets/全返回/剥覆写/规则判定都按基类名走；
        //   同时用 ThreadLocal 标记"隐藏类上下文"，避免把隐藏类字节记进同名真类的基线/封印台账/钉住。
        String hiddenOrigName = className;
        boolean hiddenCtx = false;
        if (className != null && HiddenAccess.isHiddenName(className)) {
            String hiddenBase = HiddenAccess.toSlashBase(className);
            if (hiddenBase != null && !hiddenBase.isEmpty() && !hiddenBase.equals(className)) {
                // 【20261225】隐藏类双通道去重：同一 (Class, 原隐藏名, 配置签名) 500ms 内只处理一次
                //   （防主外壳 + RetransformBridge 重复进管线；本机实测隐藏类重复处理可触发 JVM 崩溃）
                String sig = null;
                try {
                    AgentConfig dc = TBAgent.liveCfg();
                    if (dc != null) {
                        sig = (dc.allReturnAuto ? "A1" : "A0") + "|"
                                + (dc.structuralTargets == null ? 0 : dc.structuralTargets.hashCode());
                    }
                } catch (Throwable ignored) {
                }
                if (HiddenAccess.hiddenDuplicate(hiddenOrigName, classBeingRedefined, sig)) {
                    HIDDEN_DEDUP.incrementAndGet();
                    return null;
                }
                className = hiddenBase;
                HiddenAccess.enterHiddenTransform(hiddenOrigName);
                hiddenCtx = true;
            }
        }
        try {
            if (hiddenCtx) {
                // 隐藏类 PD 的 CodeSource 可能为空：回退父类/接口链（隐藏副本继承宿主模组来源）
                protectionDomain = HiddenAccess.effectivePd(protectionDomain, classBeingRedefined);
            }
            // 【修952b】每个类变换前过一遍 cfg()：CFG 被同 JVM 的第三方清成 null 时立刻用快照恢复 + WARN，
            //   不再"静默哑火到重启"。开销是一次 volatile 读 + null 判断。
            AgentConfig shieldCfg = TBAgent.liveCfg();
            // 【20261224 · 回响对等加固】Mixin 引擎盾：在进入常规管线之前，把被第三方改写/劫持的
            //   Mixin 引擎类（MixinApplicatorStandard/MixinTransformer 等）顶回上游原版字节。
            //   预钉在原生的 CFLH pin 表里；即使本 Java transformer 被对手 removeTransformer，
            //   只要预钉成功，native 回调仍会顶回原版。不针对任何 mod；不改变游戏逻辑。
            try {
                if ((shieldCfg == null || shieldCfg.enabled)
                        && MixinEngineShield.enabled()) {
                    byte[] shieldBytes = MixinEngineShield.guard(loader, className, classfileBuffer, classBeingRedefined);
                    if (shieldBytes != null) {
                        return shieldBytes;
                    }
                }
            } catch (Throwable t) {
                AgentLog.count("silent:MixinEngineShield");
            }
            // 不按具体第三方模组/类名做首载定向改写；只保留下方通用安全闸门与结构判据。
            // 【修895 · 类加载点名】17:25 那局启动末尾出现：
            //   `Could not find parent net/minecraft/server/network/ServerGamePacketListenerImpl
            //    for class net/minecraftforge/common/util/FakePlayer$FakePlayerNetHandler
            //    in classloader AppClassLoader` ⇒ 有人用**系统加载器**请求游戏类，
            //   Forge 的 EventSubclassTransformer 因此构建事件处理器失败（那次转换直接作废）。
            //   这里在名字命中时留一次"请求方栈"，下次启动就能点名到具体调用点。
            if (className != null && className.indexOf("FakePlayer") >= 0
                    && FAKEPLAYER_TRACED.compareAndSet(false, true)) {
                try {
                    // 【修1024 A6】旧实现取栈前 10 帧 ⇒ 全是 transformer 分发链（ClassFileTransformer.transform/
                    //   InstrumentationImpl.transform/…），真正该点名的"谁 defineClass"被截断，等于零信息。
                    //   现在先跳过框架/自身/反射帧，再从第一个真实帧起取 6 帧，并把首个真实帧置顶。
                    StringBuilder sbT = new StringBuilder("[修895 类加载点名] ").append(className)
                            .append("｜loader=").append(loader);
                    StackTraceElement[] stT = new Throwable().getStackTrace();
                    int taken = 0;
                    int skipped = 0;
                    for (int iT = 0; iT < stT.length && taken < 6; iT++) {
                        String cnT = stT[iT].getClassName();
                        if (cnT == null || isTraceNoise(cnT)) {
                            skipped++;
                            continue;
                        }
                        sbT.append(taken == 0 ? "｜调用者=" : " ← ")
                                .append(cnT).append('.').append(stT[iT].getMethodName());
                        taken++;
                    }
                    sbT.append("｜跳过噪声帧=").append(skipped);
                    AgentLog.info(sbT.toString());
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // 【修741】类名护栏：进管前先验（前序变换服务可能已把别的类字节塞进来，不过则用重读字节继续）；
            //   出口再验一次，确保交回 JVM 的 this_class == 请求名（不符就重读、救不回才原样放行）。
            AgentConfig c = this.cfg;
            // 只护「首次定义」：retransform 是我们自己发起的，字节来自我们，不存在张冠李戴；
            // 而隐藏类/代理类的命名与 this_class 语义不同，别去打扰它们。
            boolean guardOn = (c == null || c.classNameGuard) && classBeingRedefined == null;
            byte[] in = ClassNameGuard.guard(guardOn, loader, className, classfileBuffer);
            boolean recovered = in != classfileBuffer;
            TransformOrder.mark(TransformOrder.P_PRE);
            byte[] out;
            try {
                out = BanePipeline.run(this, loader, className, classBeingRedefined, protectionDomain, in);
            } catch (IllegalClassFormatException icfe) {
                TransformFaults.record("pipeline", className, icfe);
                TransformFaults.degrade();
                throw icfe;
            } catch (Throwable tf) {
                /* 【P2-12】单个类的转换故障只降级该类（原样放行），不影响其他类。 */
                TransformFaults.record("pipeline", className, tf);
                TransformFaults.degrade();
                out = null;
            }
            TransformOrder.mark(TransformOrder.P_VERIFY);
            byte[] checked = ClassNameGuard.guard(guardOn, loader, className, out != null ? out : in);
            // 【20261228 外来改写自愈】首次定义、我方未改写、外来 coremod 插桩破坏栈 ⇒ jar 原字节兜底
            if (classBeingRedefined == null && out == null && !recovered && checked == in) {
                try {
                    byte[] healed = ForeignRewriteHeal.heal(c, loader, className, checked, protectionDomain);
                    if (healed != null) {
                        checked = healed;
                    }
                } catch (Throwable ignored) {
                }
            }
            ProtectionDomain pdExit = protectionDomain;
            if (pdExit == null && classBeingRedefined != null) {
                try {
                    pdExit = classBeingRedefined.getProtectionDomain();
                } catch (Throwable ignored) {
                }
            }
            AgentConfig fcfg = shieldCfg != null ? shieldCfg : c;
            if (out == null && !recovered && checked == in) {
                // 【20261224 玩家参数闸 + 回响对等】管线没改/DO_NOT_TOUCH 的类也必须过出口变换：
                //   PlayerArgGuard（第三方 mod 类）+ EchoIntercept（第三方 clinit/字段 + FML/模型目标，即使框架类）。
                //   任一命中则把处理后字节交回 JVM（并按最终字节登记/钉住）；都没命中保持"未改动"语义返回 null。
                byte[] pChecked = playerArgGuardInline(fcfg, loader, className, pdExit, classBeingRedefined, checked);
                byte[] eBase = pChecked != null ? pChecked : checked;
                byte[] eOut = echoInline(fcfg, loader, className, pdExit, classBeingRedefined, eBase);
                byte[] exitBytes = eOut != null ? eOut : pChecked;
                if (exitBytes == null) {
                    return null;
                }
                recordHealthFinal(fcfg, loader, className, exitBytes);
                return finishAndPin(fcfg, loader, className, classBeingRedefined, pdExit, in, exitBytes);
            }
            // 【20261224 改血读锁·内联钉住】最终出口：先把血读闸门并入最终字节（幂等：BanePipeline 的
            //   登记分支已在 cacheBaseline/SealGate/SealVerify 之前内联过；早退分支/护栏重读字节在这里补齐），
            //   再让 native 钉住**同一份** finalBytes；登记/复核/钉住/交回 JVM 的字节始终一致。
            // 【修1295】只对**我们改过的、且在目标名单里的**类做 native 钉住（patchedClasses 通常十几个）。
            return finishAndPin(fcfg, loader, className, classBeingRedefined, pdExit, in, checked);
        } finally {
            if (hiddenCtx) {
                HiddenAccess.exitHiddenTransform();
            }
            long ns = System.nanoTime() - t0;
            long n = TF_COUNT.incrementAndGet();
            TF_TOTAL_NS.addAndGet(ns);
            TF_MAX_NS.accumulateAndGet(ns, Math::max);
            long ms = ns / 1_000_000L;
            TransformOrder.finish(className, ms);
            // 【修1292】慢类 TOP-N：≥20ms 就记进小表（上限 64），stats 里落一行。
            //   原来只有 ≥400ms 才单独留痕，20~400ms 的类完全看不见——而实机启动/补课的"均匀变慢"
            //   恰恰是几十毫秒一堆类叠出来的。借鉴通用做法 的"逐个 transformer 计时"思路。
            if (ms >= 20L && className != null) {
                noteSlowClass(className, ms);
            }
            if (n % 1000L == 0L) {
                long total = TF_TOTAL_NS.get();
                AgentLog.info("[修654 变换耗时] 已处理 " + n + " 类｜平均 "
                        + (total / n / 1_000_000L) + "ms｜最大 " + (TF_MAX_NS.get() / 1_000_000L) + "ms");
            }
            if (ms >= SLOW_TRANSFORM_MS) {
                String name = className == null ? "?" : className.replace('/', '.');
                long now = System.currentTimeMillis();
                Long previous = SLOW_LOG_LAST.put(name, now);
                if (previous == null || now - previous.longValue() >= 300000L) {
                    AgentLog.throttled("slowTransform:" + name,
                            "[修654 慢变换] " + name + " 耗时 " + ms + "ms");
                } else {
                    SLOW_LOG_FOLDED.incrementAndGet();
                }
                long lastSummary = SLOW_LOG_LAST_SUMMARY.get();
                if (now - lastSummary >= 60000L && SLOW_LOG_LAST_SUMMARY.compareAndSet(lastSummary, now)
                        && SLOW_LOG_FOLDED.get() > 0L) {
                    AgentLog.info("[修654 慢变换汇总] 重复类报告折叠累计=" + SLOW_LOG_FOLDED.get());
                }
                if (SLOW_LOG_LAST.size() > 2048) SLOW_LOG_LAST.clear();
            }
        }
    }

    /**
     * 【修1295】该（斜杠）类是不是我们要"钉住"的目标：structuralTargets（结构全返回）或
     * sealClasses（整类封印）点名命中。只在"字节真的被我们改过"时调用 ⇒ 不是热路径。
     */
    private static boolean isPinTarget(String slash) {
        try {
            AgentConfig c = TBAgent.liveCfg();
            if (c == null || slash == null) {
                return false;
            }
            for (String t : c.structuralTargets) {
                if (t != null && !t.isEmpty() && NameMatch.structuralHit(slash, t)) {
                    return true;
                }
            }
            for (String t : c.sealClasses) {
                if (t != null && !t.isEmpty() && NameMatch.structuralHit(slash, t)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return false;
    }

    /** 【修1024 A6】栈帧噪声判据：agent 自身 / 反射 / 线程与 Instrumentation 分发链。 */
    private static boolean isTraceNoise(String cn) {
        return cn.startsWith("com.terminalbane.agent.")
                || cn.startsWith("sun.instrument.")
                || cn.startsWith("java.lang.instrument.")
                || cn.startsWith("jdk.internal.reflect.")
                || cn.startsWith("java.lang.reflect.")
                || cn.startsWith("sun.reflect.")
                || cn.startsWith("java.lang.Thread")
                || cn.startsWith("jdk.internal.misc.");
    }

    /** 第31轮修11：缓存「基准字节码」（按加载器分组；只缓存非框架类，每个加载器上限 4000 个）。 */
    void cacheBaseline(ClassLoader loader, String className, byte[] bytes) {
        cacheBaselineBytes(this.cfg, loader, className, bytes);
    }

    /** 同 {@link #cacheBaseline(ClassLoader, String, byte[])}，显式带配置（出口补齐最终字节时用）。 */
    static void cacheBaselineBytes(AgentConfig useCfg, ClassLoader loader, String className, byte[] bytes) {
        try {
            if (useCfg == null || !useCfg.restoreClasses || className == null || bytes == null) {
                return;
            }
            // 【20261225】隐藏类字节不能写进同名基类的基线表：否则真类日后被对手重定义时，
            //   "反注入还原"会把隐藏副本的字节顶回真类（灾难）。隐藏类重转换由 native 解锁+按需重转换负责。
            if (HiddenAccess.inHiddenTransform()) {
                return;
            }
            // 第31轮修12：原版关键类也要缓存基线（用于「原版类守护」）；其余框架类不缓存
            if (CallFix.isFrameworkClass(className) && !VANILLA_WATCH.contains(className)
                    && !SELF_WATCH.contains(className)) {
                return;   // 【修693】我方防线核心类也要缓存基线（否则运行期被 retransform 时无基线可顶回）
            }
            java.util.concurrent.ConcurrentHashMap<String, byte[]> m = baselineMap(loader, true);
            if (m != null && m.size() < 4000) {
                m.put(className, bytes);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
    }

    /**
     * 【20261224 改血读锁·内联钉住】宿主测试钩子：native 钉住前记录实际交给 {@link NativeBridge#pin} 的字节。
     * 生产恒为 null（只多一次 null 判断），仅供离线验证"钉住字节=带闸最终字节"。
     */
    static volatile java.util.function.BiConsumer<String, byte[]> PIN_TEST_SINK;

    /**
     * 【20261224 改血读锁·内联】把血读闸门并入主变换产出的最终字节：
     * {@link HealthGetterShield#processInline} 与独立 CFT 共用同一套纯处理（幂等）。
     * 返回 null = 无需改动（不改字节/配置关闭/失败放行）；否则返回已带闸的新字节。
     * 在 BanePipeline 的 cacheBaseline/SealGate.rememberSealed/SealVerify.record 之前调用，
     * 让"登记字节 = 钉住字节 = 交回 JVM 字节"。
     */
    /** 【20261224 回响对等】把 EchoIntercept（clinitCatch/fmlSink/modelFallback/fieldProtect）并入字节（幂等；失败放行）。 */
    static byte[] echoInline(AgentConfig useCfg, ClassLoader loader, String className,
                             ProtectionDomain pd, Class<?> classBeingRedefined, byte[] bytes) {
        if (bytes == null || bytes.length < 32) {
            return null;
        }
        try {
            AgentConfig hcfg = useCfg != null ? useCfg : TBAgent.liveCfg();
            return EchoIntercept.process(hcfg, loader, className, pd, bytes);
        } catch (Throwable t) {
            AgentLog.count("silent:BaneTransformer");
            return null;
        }
    }

    /** 【20261224 玩家参数闸】把 PlayerArgGuard 并入最终字节（幂等；失败放行返回 null）。 */
    static byte[] playerArgGuardInline(AgentConfig useCfg, ClassLoader loader, String className,
                                       ProtectionDomain pd, Class<?> classBeingRedefined, byte[] bytes) {
        if (bytes == null || bytes.length < 32) {
            return null;
        }
        try {
            AgentConfig hcfg = useCfg != null ? useCfg : TBAgent.liveCfg();
            return PlayerArgGuard.process(hcfg, loader, className, pd, bytes, classBeingRedefined != null);
        } catch (Throwable t) {
            AgentLog.count("silent:BaneTransformer");
            return null;
        }
    }

    static byte[] healthInline(AgentConfig useCfg, ClassLoader loader, String className,
                               ProtectionDomain pd, Class<?> classBeingRedefined, byte[] bytes) {
        if (bytes == null || bytes.length < 32) {
            return null;
        }
        try {
            AgentConfig hcfg = useCfg != null ? useCfg : TBAgent.liveCfg();
            return HealthGetterShield.processInline(hcfg, loader, className, pd, bytes,
                    classBeingRedefined != null);
        } catch (Throwable t) {
            AgentLog.count("silent:BaneTransformer");
            return null;
        }
    }

    /**
     * 【20261224 改血读锁·内联】主变换出口：并入血读闸门 →（若此处才并入）按最终字节重登记基线/封印/复核
     * → native 钉住**同一份** finalBytes → 返回 finalBytes。
     *
     * <p>为什么出口还要再做一次：BanePipeline 有多条"改过就早退"的路径（重入修复/静态校验/自我基线/
     * 反注入还原/反转等），它们在 cacheBaseline/rememberSealed 之外直接返回字节；出口统一补齐可保证
     * 这些路径同样带闸，且 BanePipeline 两个登记分支已内联过的类在这里是幂等空操作（返回 null）。
     * <p>宿主测试：设置 {@link #PIN_TEST_SINK} 可捕获交给 NativeBridge.pin 的字节。
     */
    static byte[] finishAndPin(AgentConfig cfg, ClassLoader loader, String className,
                               Class<?> classBeingRedefined, ProtectionDomain pd,
                               byte[] in, byte[] checked) {
        if (checked == null) {
            return null;
        }
        byte[] finalBytes = checked;
        boolean healthInline = false;
        ProtectionDomain gpd = pd;
        if (gpd == null && classBeingRedefined != null) {
            try {
                gpd = classBeingRedefined.getProtectionDomain();
            } catch (Throwable ignored) {
            }
        }
        try {
            byte[] gated = healthInline(cfg, loader, className, gpd, classBeingRedefined, checked);
            if (gated != null) {
                finalBytes = gated;
                healthInline = true;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        // 【20261224 玩家参数闸】在健康闸之后、登记/钉住之前并入（幂等；BanePipeline 两个登记分支已先并入的类在此为空操作）。
        boolean playerArgInline = false;
        try {
            byte[] guarded = playerArgGuardInline(cfg, loader, className, gpd, classBeingRedefined, finalBytes);
            if (guarded != null) {
                finalBytes = guarded;
                playerArgInline = true;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        // 【20261224 回响对等】clinitCatch/FML sink/model fallback/field protect：在登记/钉住前并入最终字节
        //   （FML/模型目标即使是框架/DO_NOT_TOUCH 类也必须走到这里；幂等：BanePipeline 分支已并入的在此为空操作）。
        boolean echoChanged = false;
        try {
            byte[] echoed = echoInline(cfg, loader, className, gpd, classBeingRedefined, finalBytes);
            if (echoed != null) {
                finalBytes = echoed;
                echoChanged = true;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        if (healthInline || playerArgInline || echoChanged) {
            // 出口才并入的路径：BanePipeline 可能已按并入前的旧字节登记过基线/封印，或根本没登记；
            // 这里一律以 finalBytes 重登记（后写覆盖），避免复核把带闸字节误判成漂移、基线/快照回灌旧字节。
            recordHealthFinal(cfg, loader, className, finalBytes);
        }
        try {
            // 【20261225】隐藏类不按基类名做 native 钉住：CFLH 重转换名是 Base+0x…，钉 Base 会误伤同名真类。
            if (finalBytes != null && finalBytes != in && className != null
                    && NativeBridge.loaded() && isPinTarget(className)
                    && !HiddenAccess.inHiddenTransform()) {
                java.util.function.BiConsumer<String, byte[]> sink = PIN_TEST_SINK;
                if (sink != null) {
                    try {
                        sink.accept(className, finalBytes);
                    } catch (Throwable ignored) {
                        /* 测试钩子失败不影响钉住 */
                    }
                }
                boolean pinned = NativeBridge.pin(className, finalBytes);
                // 证据行：钉住字节里确有闸门（字节级），前 12 次明细，之后折叠。
                if (FastScan.containsAscii(finalBytes, "tbHealthLocked")
                        || FastScan.containsAscii(finalBytes, "tbHealthGetter")) {
                    HealthGetterShield.noteInlinePin(className, finalBytes, pinned);
                }
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return finalBytes;
    }

    /** 【20261224 改血读锁·内联】出口补齐登记：基线 + 封印记忆 + 封印复核，全部记最终带闸字节。 */
    private static void recordHealthFinal(AgentConfig cfg, ClassLoader loader, String className, byte[] finalBytes) {
        if (className == null || finalBytes == null) {
            return;
        }
        cacheBaselineBytes(cfg, loader, className, finalBytes);
        try {
            SealGate.rememberSealed(className, finalBytes);
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        try {
            AgentConfig c = cfg != null ? cfg : TBAgent.liveCfg();
            if (c != null && NameMatch.isNamedClass(c, className)) {
                SealVerify.record(className, finalBytes);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
    }

    /** 调试：把类字节写到 dumpDir（第28轮修18）。 */
    void dumpBytes(String name, byte[] bytes) {
        try {
            java.io.File dir = new java.io.File(cfg.dumpDir);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            java.io.File f = new java.io.File(dir, name.replace('/', '_') + ".class");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            fos.write(bytes);
            fos.close();
        } catch (Throwable ignored) {
            // dump 失败不影响 agent
        }
    }

    /** 目标类所在加载器能否解析 mod 域 HookBridge（决定是否允许“调用点替换”）。 */
    /** 【车45V ·修485】桥可见性缓存（键=加载器；弱引用，避免钉住加载器）。 */
    static final java.util.Map<ClassLoader, Boolean> HOOK_VISIBLE_CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<ClassLoader, Boolean>());
    /** 【审查修复 · P1-04】负结果只缓存一个短 TTL：早期 loader 尚未挂载 mod 时不能永久判死。 */
    static final java.util.Map<ClassLoader, Long> HOOK_NEG_AT =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<ClassLoader, Long>());
    static final long HOOK_NEG_TTL_MS = 30_000L;

    /** 【车45V ·修485】目标类所在加载器能否解析 mod 域 HookBridge（决定是否允许「调用点替换」）。
     *  旧实现在 transform 回调里 `Class.forName` —— 那是**类加载**操作，会去抢该加载器的类加载锁，
     *  与并发 retransform（运行期看门狗的封印补课）互等 ⇒ 装模期 main 线程 BLOCKED
     *  （2026-09-28 06:09 threaddump 实证：main → BaneTransformer.transform → BuiltinClassLoader.loadClass）。
     *  现改为**资源探测** `getResource("…/HookBridge.class")`：与 loadClass 走同一批搜索路径
     *  （URLClassLoader / Forge ModuleClassLoader 同源），但**不触发类加载、不取类锁**；结果按加载器缓存。
     *  诚实边界：若某加载器只重写了 loadClass 而资源搜索不同源，探测结果可能与旧实现不同 ——
     *  届时只会**更保守**（判不可见 ⇒ 跳过调用点替换），不会造成 NoClassDefFoundError。 */
    boolean hookVisible(ClassLoader loader) {
        if (loader == null) {
            return false; // bootstrap 域：看不到（保守跳过；真实游戏里引导层类命中前缀的概率≈0）
        }
        try {
            Boolean c = HOOK_VISIBLE_CACHE.get(loader);
            if (c != null) {
                return c.booleanValue();
            }
            Long negAt = HOOK_NEG_AT.get(loader);
            if (negAt != null) {
                long age = (System.nanoTime() - negAt.longValue()) / 1_000_000L;
                if (age >= 0L && age < HOOK_NEG_TTL_MS) {
                    return false;   // 负结果只在 TTL 内生效，过期重探
                }
                HOOK_NEG_AT.remove(loader);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        boolean ok = false;
        try {
            ok = loader.getResource(HOOK_BRIDGE_CLASS.replace('.', '/') + ".class") != null;
        } catch (Throwable ignored) {
            ok = false;
        }
        try {
            if (ok) {
                HOOK_VISIBLE_CACHE.put(loader, Boolean.TRUE);
                HOOK_NEG_AT.remove(loader);
            } else {
                HOOK_NEG_AT.put(loader, Long.valueOf(System.nanoTime()));
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return ok;
    }

    /** 【修271】取我方 mod jar 里的原始字节（className 斜杠格式）：被任何 transformer 改坏时用它覆盖回去。
     *  失败返回 null（诚实边界：拿不到就放行原字节，不伪造）。 */
    static byte[] fetchOurJarBytes(ClassLoader loader, String className) {
        try {
            ClassLoader cl = loader != null ? loader : BaneTransformer.class.getClassLoader();
            java.io.InputStream in = cl.getResourceAsStream(className + ".class");
            if (in == null) {
                return null;
            }
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            } finally {
                in.close();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 【修272】生成类坏方法字节手术：jar 无此类（Mixin/lambda 动态生成 __X_xxx 命名）时，
     *  把「callGetFov 注入坏方法」的 8 字节指纹（2a 2b 24 1d b7 XX XX af = aload_0/1/2,iload_3,invokespecial,dreturn）
     *  覆盖成 dconst_0;dreturn;nop×6（0E AF 00 00 00 00 00 00）=方法恒返 0.0D ⇒ VerifyError 根治。
     *  三连崩实锤此指纹固定（AnyEntityAttackClient/ClientEvents/__ClientEvents_ 三个类同一手法）；
     *  崩溃发生在类加载期（FML constructMod Class.forName）⇒ transform 期手术有效。
     *  诚实边界：只治此指纹形态；若注入者换指令组合需追加指纹（修272 指纹表可扩）。 */
    static byte[] sealOrphanGenerated(String className, byte[] data) {
        try {
            String simple = className.substring(className.lastIndexOf('/') + 1);
            if (!simple.startsWith("__") && !className.contains("$$Lambda")) {
                return null;
            }
            byte[] out = null;
            int sealed = 0;
            for (int i = 0; i + 7 < data.length; i++) {
                // 指纹：aload_0(2A) aload_1(2B) aload_2(24) iload_3(1D) invokespecial(B7) idx idx dreturn(AF)
                if (data[i] == 0x2A && data[i + 1] == 0x2B && data[i + 2] == 0x24 && data[i + 3] == 0x1D
                        && data[i + 4] == (byte) 0xB7 && data[i + 7] == (byte) 0xAF) {
                    if (out == null) {
                        out = data.clone();
                    }
                    out[i] = 0x0E;      // dconst_0
                    out[i + 1] = (byte) 0xAF; // dreturn
                    for (int k = 2; k < 8; k++) {
                        out[i + k] = 0x00; // nop 填充
                    }
                    sealed++;
                    i += 7;
                }
            }
            if (sealed > 0) {
                ActionLedger.record("seal272", className.replace('/', '.') + " 封死 " + sealed + " 处坏指纹");
                AgentLog.warn("[修272 生成类手术] " + className.replace('/', '.')
                        + " 封死 " + sealed + " 处 callGetFov 注入坏方法（8 字节指纹→dconst_0;dreturn）⇒ VerifyError 根治");
                // [626-CM] Remember the sealed bytes so identical redefinitions cost nothing.
                SealGate.rememberSealed(className, out);
        return out;
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 从 class 字节里解析 this_class 名字（内部斜杠格式）；失败返回 null。第28轮修15。 */
    static String sniffClassName(byte[] b) {
        try {
            if (b == null || b.length < 16 || b[0] != (byte) 0xCA || b[1] != (byte) 0xFE) {
                return null;
            }
            int p = 8;
            int cpCount = u2(b, p);
            p += 2;
            int[] utf8Off = new int[cpCount];
            int[] utf8Len = new int[cpCount];
            int[] clsNameIdx = new int[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p] & 0xFF;
                p++;
                switch (tag) {
                    case 1: {
                        utf8Len[i] = u2(b, p);
                        utf8Off[i] = p + 2;
                        p += 2 + utf8Len[i];
                        break;
                    }
                    case 7: {
                        clsNameIdx[i] = u2(b, p);
                        p += 2;
                        break;
                    }
                    case 8:
                    case 16:
                    case 19:
                    case 20: {
                        p += 2;
                        break;
                    }
                    case 15: {
                        p += 3;
                        break;
                    }
                    case 3:
                    case 4:
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18: {
                        p += 4;
                        break;
                    }
                    case 5:
                    case 6: {
                        p += 8;
                        i++;
                        break;
                    }
                    default: {
                        return null;
                    }
                }
            }
            int thisClass = u2(b, p + 2);
            if (thisClass <= 0 || thisClass >= cpCount) {
                return null;
            }
            int nameIdx = clsNameIdx[thisClass];
            if (nameIdx <= 0 || nameIdx >= cpCount || utf8Off[nameIdx] == 0) {
                return null;
            }
            return new String(b, utf8Off[nameIdx], utf8Len[nameIdx], "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    static int u2(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    /** 第31轮修46：从 class 字节里解析**直接父类**名（内部斜杠格式）；失败返回 null。 */
    static String superClassName(byte[] b) {
        try {
            if (b == null || b.length < 16 || b[0] != (byte) 0xCA || b[1] != (byte) 0xFE) {
                return null;
            }
            int p = 8;
            int cpCount = u2(b, p);
            p += 2;
            int[] utf8Off = new int[cpCount];
            int[] utf8Len = new int[cpCount];
            int[] clsNameIdx = new int[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p] & 0xFF;
                p++;
                switch (tag) {
                    case 1:
                        utf8Len[i] = u2(b, p);
                        utf8Off[i] = p + 2;
                        p += 2 + utf8Len[i];
                        break;
                    case 7:
                        clsNameIdx[i] = u2(b, p);
                        p += 2;
                        break;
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
            // 之后依次是 access_flags(2) / this_class(2) / super_class(2)
            int supClass = u2(b, p + 4);
            if (supClass <= 0 || supClass >= cpCount) {
                return null;
            }
            int nameIdx = clsNameIdx[supClass];
            if (nameIdx <= 0 || nameIdx >= cpCount || utf8Off[nameIdx] == 0) {
                return null;
            }
            return new String(b, utf8Off[nameIdx], utf8Len[nameIdx], "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 第31轮修47：读取保护域里的 code source 文本（用来判“这个类是不是来自 mods 目录”）。 */
    static String codeSourceText(java.security.ProtectionDomain pd) {
        try {
            if (pd == null || pd.getCodeSource() == null || pd.getCodeSource().getLocation() == null) {
                return "";
            }
            return pd.getCodeSource().getLocation().toString().toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 第31轮修47：框架 / 库包（自动检测绝不碰这些）。注意：**不排除 net.minecraft.**（有的 mod 就住在那儿）。 */
    static boolean isLibraryPackage(String dotLower) {
        return dotLower.startsWith("java.") || dotLower.startsWith("javax.") || dotLower.startsWith("jdk.")
                || dotLower.startsWith("sun.") || dotLower.startsWith("com.sun.")
                || dotLower.startsWith("com.google.") || dotLower.startsWith("io.netty.")
                || dotLower.startsWith("it.unimi.") || dotLower.startsWith("org.objectweb.")
                || dotLower.startsWith("org.apache.") || dotLower.startsWith("com.mojang.")
                || dotLower.startsWith("org.spongepowered.") || dotLower.startsWith("com.llamalad7.")
                || dotLower.startsWith("cpw.")
                || dotLower.startsWith("mio.") || dotLower.startsWith("kotlin.")
                || dotLower.startsWith("net.minecraftforge.") || dotLower.startsWith("com.terminalbane.");
    }

    /**
     * 【20261227 热修】Mixin 基础设施判定（只给“自动全返回 / 回响拦截”这类广谱自动路径用）：
     * Mixin/MixinExtras 本体、任意 {@code .mixin} 包及其配置/插件类（*MixinPlugin / *MixinConfig /
     * *MixinOption / *MixinClassValidator）。这些类被压成空返回会把整套 Mixin 配置/插件停摆，
     * 导致其它模组（包括渲染优化与字体/UI 注入）加载失败或文字消失；显式点名/手工封印路径不受此方法限制。
     */
    static boolean isMixinInfra(String className) {
        try {
            if (className == null || className.isEmpty()) {
                return false;
            }
            String lower = className.replace('.', '/').toLowerCase(Locale.ROOT);
            return lower.startsWith("com/llamalad7/")
                    || lower.startsWith("org/spongepowered/asm/")
                    || lower.contains("/mixin/")
                    || lower.startsWith("mixin/")
                    || lower.endsWith("/mixin")
                    || lower.endsWith("mixinplugin")
                    || lower.endsWith("mixinconfig")
                    || lower.endsWith("mixinoption")
                    || lower.endsWith("mixinclassvalidator");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 第31轮修46：这个名字是不是“**容器**”（结构性判据用）。
     * <p>收紧版：必须落在 JDK / fastutil 容器包下，**且类名以容器后缀结尾**
     * （Map / Set / List / Collection / Queue / Deque）——
     * 否则 `java/util/TimerTask` 之类的非容器也会被误判。
     */
    /** 【第32轮修234】已识别的“伪仪器”类（点号小写）。 */
    static final java.util.Set<String> PSEUDO_INSTR =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【第32轮修234】这个类是不是“伪仪器”（供 BytecodeEditor 封印它的仪器方法）。 */
    public static boolean isPseudoInstrument(String slashName) {
        try {
            return slashName != null && PSEUDO_INSTR.contains(slashName.replace('/', '.').toLowerCase(Locale.ROOT));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【第32轮修234】字节里是否“看起来自己实现了 Instrumentation”（廉价常量池字符串扫描）。
     * <p>要同时命中：接口名 + 仪器方法名（只判接口名会把“仅仅引用了 Instrumentation 类型”的类误伤）。
     */
    public static boolean looksPseudoInstrument(byte[] b) {
        try {
            if (b == null || b.length == 0) {
                return false;
            }
            String t = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
            if (!t.contains(AgentStrings.join("java/lang/instrument/", "Instrumentation"))) {
                return false;
            }
            return t.contains("addTransformer") || t.contains("retransformClasses")
                    || t.contains("redefineClasses") || t.contains("removeTransformer");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【第32轮修243 e4】运行时伪仪器判定（接口形状，绕不开字符串加密）：第三方类（mods/可写目录）的类层级里
     *  真挂着 {@code java.lang.instrument.Instrumentation} ⇒ 判为伪仪器并登记（等封印规则立即生效）。
     *  <p>与 {@link #looksPseudoInstrument}（加载期字节同现判据，可被字符串加密绕）互补：这把是 Class 对象硬事实。
     *  <p>范围收窄：跳过引导/加载器底座（{@link #isLoaderInfra}）与 java.* 自身；已登记返回 false（只报一次）。 */
    static boolean markPseudoInstrumentRuntime(Class<?> c) {
        try {
            if (c == null || c.isInterface()) {
                return false;
            }
            String n = c.getName();
            if (n.startsWith("java.") || n.startsWith("javax.")) {
                return false;
            }
            String slash = n.replace('.', '/');
            if (isLoaderInfra(slash)) {
                return false;
            }
            boolean hit = false;
            for (Class<?> i : c.getInterfaces()) {
                if ("java.lang.instrument.Instrumentation".equals(i.getName())) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                return false;
            }
            // 来源收窄：只对第三方（mods/可写目录）生效 —— 我方/原版不会有这种类
            try {
                java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
                String loc = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString().toLowerCase(Locale.ROOT);
                if (!loc.contains("/mods/") && !loc.contains("/sdcard") && !loc.contains("/storage")
                        && !loc.contains("/tmp") && !loc.contains("/data/local/tmp")) {
                    return false;
                }
            } catch (Throwable ignored) {
                return false;
            }
            if (PSEUDO_INSTR.add(n)) {
                AgentLog.warn("[伪仪器·运行时] " + n + " 类层级真挂 Instrumentation（接口形状判定）⇒ 登记，封印即将生效");
                return true;
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return false;
    }

    static boolean isJavaContainerName(String slashName) {
        if (slashName == null) {
            return false;
        }
        String pkgOk;
        String simple;
        int slash = slashName.lastIndexOf('/');
        if (slash < 0) {
            pkgOk = "";
            simple = slashName;
        } else {
            pkgOk = slashName.substring(0, slash + 1);
            simple = slashName.substring(slash + 1);
        }
        if (slashName.endsWith("ClassInstanceMultiMap")) {
            return true; // 原版自己的多值容器
        }
        if (!pkgOk.startsWith("java/util/") && !pkgOk.startsWith("it/unimi/")) {
            return false;
        }
        return simple.endsWith("Map") || simple.endsWith("Set") || simple.endsWith("List")
                || simple.endsWith("Collection") || simple.endsWith("Queue") || simple.endsWith("Deque");
    }

    /** 技术监控计数（第27轮）。 */
    static void techCount(String kind, String dot) {
        try {
            java.util.concurrent.atomic.AtomicInteger c = TECH.get(kind);
            if (c == null) {
                c = new java.util.concurrent.atomic.AtomicInteger();
                java.util.concurrent.atomic.AtomicInteger prev = TECH.putIfAbsent(kind, c);
                if (prev != null) {
                    c = prev;
                }
            }
            int n = c.incrementAndGet();
            // 第31轮修12（D 组 14）：按「来源类 → 技术」再记一份，供 mod 侧【情报】页做危险技术排行
            java.util.concurrent.atomic.AtomicInteger d = DANGER.get(kind + "#" + (dot == null ? "?" : dot));
            if (d == null) {
                // 【修1081-M17】上限淘汰：DANGER 以「来源类#技术」为 key 且无上限，对手刷海量类可撑大 map
                //   （对照 SLOW_LOG_LAST 有 2048 上限）。超 4096 清零重建——只损排行统计，不损功能。
                if (DANGER.size() > 4096) {
                    DANGER.clear();
                }
                d = new java.util.concurrent.atomic.AtomicInteger();
                java.util.concurrent.atomic.AtomicInteger prev = DANGER.putIfAbsent(
                        kind + "#" + (dot == null ? "?" : dot), d);
                if (prev != null) {
                    d = prev;
                }
            }
            d.incrementAndGet();
            if (AgentLog.isQuietRewrite()) {
                AgentLog.summaryIfDue(120_000L); // 【第32轮修208】简洁模式：用“汇总”代替逐条技术监控
            } else {
                AgentLog.throttled("tech:" + kind, "技术监控：" + kind + " 类加载累计 " + n + "（最新 " + dot + "）");
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
    }

    /**
     * 第31轮修12（D 组 14）：危险技术排行（次数降序，最多 n 条）。
     * <p>
     * 返回 {@code 来源类#技术#次数} 形式，供 agent 写进统计文件、mod 侧【情报】页解析。
     */
    public static java.util.List<String> dangerSummary(int n) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            java.util.List<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicInteger>> list =
                    new java.util.ArrayList<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicInteger>>(DANGER.entrySet());
            java.util.Collections.sort(list,
                    new java.util.Comparator<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicInteger>>() {
                        @Override
                        public int compare(java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicInteger> a,
                                           java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicInteger> b) {
                            return Integer.compare(b.getValue().get(), a.getValue().get());
                        }
                    });
            for (int i = 0; i < list.size() && out.size() < n; i++) {
                java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicInteger> e = list.get(i);
                int hash = e.getKey().indexOf('#');
                if (hash <= 0) {
                    continue;
                }
                String cls = e.getKey().substring(0, hash);
                String kind = e.getKey().substring(hash + 1);
                out.add(cls + "#" + kind + "#" + e.getValue().get());
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return out;
    }
}