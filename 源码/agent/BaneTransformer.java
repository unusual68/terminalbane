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
    private static volatile java.util.List<CallFix> POOL626 = null;

    private volatile AgentConfig cfg;

    /** mod 域被注入钩子（修5：调用点替换前要验证目标类加载器能看到它）。 */
    private static final String HOOK_BRIDGE_CLASS = "com.terminalbane.core.HookBridge";

    /** 技术监控计数（第27轮）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger> TECH =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 第31轮修12（D 组 14）：危险技术「来源类#技术」计数（供【情报】页排行）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger> DANGER =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 【第32轮修110】“我们自己发起的 retransform”标记（ThreadLocal）——自己发起的一律跳过“还原基线”。 */
    private static final ThreadLocal<Boolean> SELF_TRANSFORM = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** 标记一段“自己发起的 retransform”（由 TBAgent.retransformBatch 包住）。 */
    public static void enterSelfTransform() {
        SELF_TRANSFORM.set(Boolean.TRUE);
    }

    /** 解除标记。 */
    public static void exitSelfTransform() {
        SELF_TRANSFORM.set(Boolean.FALSE);
    }

    private static boolean selfTransform() {
        return Boolean.TRUE.equals(SELF_TRANSFORM.get());
    }

    /** 统计（供日志）。 */
    static volatile int seenTargets = 0;
    static volatile int patchedClasses = 0;

    // ================= 【接手轮 · 2026-10-15】(f1) 规则命中表 =================
    //  每个闸门包一层 R.test(原判据)：**返回值原样透传（零行为变更）**，只多记一次"放行/拦下"。
    //  为什么：A2 自检只说"配置与名单的现状"，说不出"这条判据本局有没有被走到"。
    //  读法与"从没走到"清单见落盘文件 FCL/terminalbane-rule-hits.txt；将来表驱动重写(f2)靠两版命中表比对做等价性验证。
    private static final RuleTable.Rule R_SELF_JUMP =
            RuleTable.rule("254.selfJumpGate", "自跳服务/基础设施类豁免（启动期不改写）", "selfJump", "开");
    private static final RuleTable.Rule R_PRE_READY_QUIET =
            RuleTable.rule("469.preReadyQuiet", "就绪前静默（第三方不改写）", "bootQuiet", "开");
    private static final RuleTable.Rule R_PRE_READY_THIRD =
            RuleTable.rule("626.preReadyThirdParty", "就绪前第三方总闸（含点名豁免）", "preReadyDefense", "开");
    private static final RuleTable.Rule R_VANILLA_HOST =
            RuleTable.rule("CS46b.vanillaHostGate", "原版宿主闸门（须显式点名或开 vanillaHostSeal）", "vanillaHostSeal", "关");
    private static final RuleTable.Rule R_HOST_PREFIX_SEAL =
            RuleTable.rule("626P.hostPrefixSeal", "原版宿主前缀封印放行（VANILLA_WATCH + 前缀规则）", "-", "开");
    private static final RuleTable.Rule R_HIT_ANY =
            RuleTable.rule("CORE.hitAny", "主命中判据（前缀命中/调用点规则/强制第三方）", "-", "-");
    private static final RuleTable.Rule R_STORM_GATE =
            RuleTable.rule("463.stormGate", "重转换风暴闸（第三方重定义我方类限频）", "-", "开");
    private static final RuleTable.Rule R_SELF_PROTECT =
            RuleTable.rule("088.selfProtect", "自保护（我方类不许被改）", "protectSelf", "开");
    private static final RuleTable.Rule R_SELF_BASELINE =
            RuleTable.rule("169.selfBaseline", "自我基线还原（被改写 ⇒ 还原 jar 原版）", "selfBaseline", "开");
    private static final RuleTable.Rule R_PSEUDO_INSTR =
            RuleTable.rule("234.pseudoInstr", "伪仪器封印（第三方自实现 Instrumentation）", "pseudoInstrSeal", "开");
    private static final RuleTable.Rule R_IRON_WALL =
            RuleTable.rule("272.ironWall", "铁壁（jar 字节校正 + 生成类坏方法手术）", "-", "开");
    private static final RuleTable.Rule R_RESEAL_THROTTLE =
            RuleTable.rule("626CM.resealThrottle", "重封节流（同字节/预算/退避）", "-", "开");
    private static final RuleTable.Rule R_PRESEAL_VERIFY =
            RuleTable.rule("AQ.preSealVerify", "封印前 JVM 校验（过不了就放弃改写）", "preSealVerify", "开");
    private static final RuleTable.Rule R_AUTOWRAP =
            RuleTable.rule("046.autoWrapGuard", "容器子类自动哑火（自动识别阻断判断）", "autoWrapGuard", "开");

    /** 【车45EW ·修613】LWJGL 帧检视折叠计数（首 5 条明细 + 每 50 条一条进度）。 */
    private static final java.util.concurrent.atomic.AtomicInteger LWJGL_FRAME_SEEN =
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
    private static boolean foreignSource(java.security.ProtectionDomain pd, String className) {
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

    private static boolean isJdkRoot(String className) {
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
    private static boolean looksLikeMixinHandlerBytes(byte[] b) {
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

    private static boolean isAlnum(byte c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** 廉价判断：类字节里是否出现过某个 ASCII 串（用于“有没有 handler$”预筛）。 */
    private static boolean bytesContain(byte[] b, String s) {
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
    private static final java.util.Map<ClassLoader, java.util.concurrent.ConcurrentHashMap<String, byte[]>> BASELINE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    static volatile int restoredClasses = 0;

    /** 【第32轮修112】漂移上报：最近被还原的类名（最多 40，供 stats / 界面）。 */
    public static final java.util.List<String> RESTORED_NAMES =
            java.util.Collections.synchronizedList(new java.util.ArrayList<String>());
    /** 【第32轮修88】自保护计数：拒绝对 com.terminalbane.* 的重定义/重转换次数。 */
    static volatile int selfProtected = 0;
    /** 【第32轮修169】自我基线累计还原次数。 */
    static volatile int selfBaselineFixes = 0;
    /** 【第32轮修173】反侦察计数：第三方引用我方命名空间的类数。 */
    static volatile int probeCount = 0;
    // ===== 【第32轮修215】L1 四缝计数（来源三证 / 引导域降信任 / 动态定义审计 / Mixin 形态审计）=====
    static volatile int disguisedCount = 0;
    /** 【第32轮修224b】伪装判定熔断阈值（超过即自动关闭该防线）。 */
    private static final int DISGUISE_FUSE = 60;
    static volatile int bootDistrustCount = 0;
    static volatile int dynAuditCount = 0;
    static volatile int mixinShapeCount = 0;
    static volatile int lifeSourceHits = 0; // 【第32轮修216】被 mod 标记的保活源（承载物）命中数

    /** 【车45BO ·修557】修328 的“点名范围”判据：`rebuildSilenceOnlyDrill=true` 时，
     *  只有类名命中 `drillTargets`（点名对手包名；斜杠/点号两种写法都认）才允许走重建链封印。 */
    /** 【车45BR ·修559】来源判定：这个类是不是“mods 目录里的内容 mod”（且不是点名对手）。
     *  用途：内容 mod（尤其混淆打包的，如全知之刃的 `a/b/c/**`）字节里**没有**命名空间字样 ⇒
     *  修451 的“字节白名单”匹配不到 ⇒ 只能按**来源 jar** 兜底豁免整类封印。 */
    private static boolean contentModSource(java.security.ProtectionDomain pd, String slashName) {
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

    private static boolean drillHit328(AgentConfig c, String slashName) {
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
            return SealAudit.summary(TBAgent.CFG);
        } catch (Throwable t) {
            return "封印对账单：不可用（" + t + "）";
        }
    }

    /** 【修626-Z】给 Mod 界面读：A2 防线自检（哪些保护在生效 / 哪些闸门在推迟）。 */
    public static String defenseSelfCheck() {
        try {
            return SealAudit.selfCheck(TBAgent.CFG);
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
    private static final java.util.Set<String> MODDED_CLASSES =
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
    private static final java.util.Set<String> STARTUP_SKIPPED =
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
            // 实测 pig2mod 的 MyLib2 就是靠 `Launcher.INSTANCE` + getDeclaredField/setAccessible/Field.set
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
    private static volatile int loaderInfraSkipped = 0;

    /** 【修626｜B 方案】世界就绪前被推迟改写的**第三方**类数（日志前 12 个点名）。 */
    private static volatile int preReadyDeferred = 0;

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
    private static boolean isGeneratedWrapper(String slash) {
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
                    //   （pig2/靶/FCL 用的系统信息库）⇒ 解析它们既无攻防收益又白烧装模时间。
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
     *  类的常量池里出现了我们配置的前缀（例如 {@code yukari$}）⇒ 说明**这个类里已经被注入了对手的 handler**
     *  ⇒ 无论它是原版类还是 mod 类、无论**世界就绪前后**加载，都必须放行让封印落下去。
     *
     *  <p>为什么必须这样（实机三次踩坑）：对手的 mixin 类**不走我们的变换器**（Mixin 用自己的加载链），
     *  而它注入的 handler 是**复制进原版宿主类**的 —— 所以唯一可靠的打法就是在**宿主类加载时**按字节判据认出它。
     *  之前的做法依赖"类名在 VANILLA_WATCH 里"＋"就绪门豁免"，实机证明仍会漏（宿主类就绪前加载、
     *  名单偶尔对不上）。字节判据与加载时机、类名清单全部无关。 */
    private static boolean bytesSealWanted(AgentConfig cfg, byte[] buf) {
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
    private boolean defenseTarget626u(AgentConfig cfg, String className, byte[] buf, boolean bytesWanted) {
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


    private static boolean sealHost626p(AgentConfig cfg, String className) {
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
    private static void writeDump(String path, byte[] b) {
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
    private static int countStackMapTable(byte[] b) {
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

    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) throws IllegalClassFormatException {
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
        // 【兼容 · 2026-10-18】omnimobs 的 LivingEntity handler 封印（放在"残留清理"之后）：
        //   只在**已加载类**（重转换）时走 PreSealVerify；首次定义期只做格式校验
        //   （首载期间隔离 defineClass 会 duplicate class definition ⇒ 启动崩，见 2026-10-17 事故）。
        try {
            if (cfg != null && cfg.enabled && !cfg.safeMode && cfg.omnimobsHandlerSeal
                    && OmnimobsSeal.TARGET_CLASS.equals(className) && classfileBuffer != null) {
                byte[] sealedOmni = OmnimobsSeal.seal(classfileBuffer);
                if (sealedOmni != null && sealedOmni != classfileBuffer) {
                    boolean ok;
                    if (classBeingRedefined != null) {
                        ok = PreSealVerify.ok(cfg, loader, className, sealedOmni);
                    } else {
                        ok = OmnimobsSeal.parses(sealedOmni);
                    }
                    if (ok) {
                        AgentLog.info("[兼容] 已封 omnimobs 在 LivingEntity 的同步数据 handler（防登录崩；"
                                + "它的血量增量同步会失效，可用 omnimobsHandlerSeal=false 恢复）");
                        return sealedOmni;
                    }
                    AgentLog.warn("[兼容] omnimobs handler 封印的字节未通过校验 ⇒ 放弃（保持原样）");
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:BaneTransformer");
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
        try {
            if (!cfg.enabled) {
                return null;
            }
            // 【修626-BC】★铁律·永不触碰★：装载器/配置/库/JDK 的类**一个字节都不动**。
            //   摆在最前面 ⇒ 封印 / 剥覆写 / 调用点修复 / 指纹追封 全部管不着它们。
            // 【修626-BI · 1】**干预决策中心**：类级"要不要动"只在这里裁决（不再各处各自判）。
            try {
                InterventionPolicy.Decision dec626bi = InterventionPolicy.decide(cfg, className, protectionDomain);
                if (dec626bi.act != InterventionPolicy.Act.SEAL) {
                    if (dec626bi.act == InterventionPolicy.Act.DO_NOT_TOUCH) {
                        NeverTouch.noteSkip(className);
                    }
                    AgentLog.detail("policy", "不动手：" + className + " ⇒ " + dec626bi.why);
                    return null;
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修626-BG · 2】**对练靶"只审计"**：名单里的类 **且** 属于还放过的种类（渲染/物品/界面/基建）
            //   ⇒ 一个字节都不改（这条让豁免对所有封印路径**一致**生效：以前有些路径绕过它
            //   导致 omnimobs/chaoswither 明明在靶名单里却照样被封了几百个方法）。
            //   复活/守护/每tick 这类（ServerTickHandler、YukariList、Guardian*）**不再豁免** ⇒ 可以打死。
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
            // 【修626-AA】**反向点名**：宿主类字节里出现`<前缀>$xxx` ⇒ 反查它属于哪个点名对手的 jar，
            //   命中就当场加入封印规则（对手的 mixin 类不走我们的变换器，但它们的 handler 一定落在宿主类里）。
            try {
                InjectReverse.learn(cfg, className, classfileBuffer);
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修626-AM】**按形状指纹追封改名的类**：方法名与已封对手类重合 ≥2 ⇒ 当目标处理
            try {
                if (cfg.fingerprintSeal && Fingerprints.matches(className, classfileBuffer)) {
                    SealGate.markSealedOnce(className);
                    try {
                        NoSealMemory.recordAction(className);   // 【修626-AS A】记"我们动过它"（崩溃自愈用）
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:BaneTransformer");
                    }
                    AutoSeal.add(cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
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
            boolean hostish626ac = className != null && (className.startsWith("net/minecraft/")
                    || cfg.drillCovers(className.replace('/', '.')));
            // 【修626-CS46b】★原版宿主统一闸门★：这是**唯一**允许"改写原版宿主"的判据。
            //   事故第二次复现的原因：`bytesWanted626s`（字节里已含 yukari$ handler）本身就能放行原版宿主，
            //   绕过了我上一版只加在 `sealHost626p` 上的闸 ⇒ 必须把闸加在**所有入口**上。
            //   放行条件（三者之一）：开了 vanillaHostSeal / 该类被显式点名 / 非原版类。
            boolean vanillaClass626 = className != null && (className.startsWith("net/minecraft/")
                    || className.startsWith("com/mojang/"));
            boolean hostAllowed626 = R_VANILLA_HOST.test(
                    !vanillaClass626 || cfg.vanillaHostSeal || cfg.isExplicitlyNamed(className));
            boolean bytesWanted626s = hostAllowed626 && hostish626ac && bytesSealWanted(cfg, classfileBuffer);
            boolean bytes626ac = bytesSealWanted(cfg, classfileBuffer);
            boolean defense626u = defenseTarget626u(cfg, className, classfileBuffer, bytes626ac);
            // 【审查 P0-1】★先学对手，再进两道就绪门★（原 learn 在门后 ⇒ 装模期加载的伪装类永远学不到；
            //   实机 allReturn:FantasyBoundary=0 的直接成因）。learn 幂等、只读 PD/名字，成本可忽略。
            if (cfg.originTriple && classBeingRedefined == null
                    && ClassOrigin.looksDisguised(className, protectionDomain)) {
                try {
                    OpponentJars.learn(className, protectionDomain);
                    OpponentJars.mergeInto(cfg);
                } catch (Throwable t) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            if (R_PRE_READY_QUIET.test(BootQuiet.enabled && !BootQuiet.done() && !bytesWanted626s && !defense626u
                    && !SealGate.sealedOnce(className)
                    && !sealHost626p(cfg, className)
                    && !matchesSealConfig(className) && !matchesSealTarget(className)
                    // 【接手轮 · 2026-10-17】★学到的对手类不受"就绪前静默"限制★
                    //   实机：他们的类多在启动期加载，被 469.preReadyQuiet 拦下 3853 次
                    //   ⇒ 结构全返回一次都没执行（日志 allReturn:FantasyBoundary = 0 条）。
                    //   "静默"是为了别在启动期扰动正常 mod；但**对手不在此列**。
                    && !OpponentJars.matches(className))) {
                // 【修476 诊断】LWJGL 帧检视：看流到本处的字节带不带栈图（判断丢帧在本处上游/下游）
                //  纯字节扫描，不碰类元数据。
                // 【车45EW ·修613 打磨】折叠：原来按"类名+10s窗口"节流 ⇒ 一局 ~50 条纯刷屏。
                //  改为「首 5 条明细 + 每 50 条一条进度」（与修370 封印闸门同款口径），总量一局 ≤ ~十几条。
                try {
                    if (className != null && className.startsWith("org/lwjgl/system/")) {
                        int frN = LWJGL_FRAME_SEEN.incrementAndGet();
                        if (frN <= 5 || frN % 50 == 0) {
                            AgentLog.info("[修476 帧检视·折叠] 第 " + frN + " 个 LWJGL 类："
                                    + className + " len="
                                    + (classfileBuffer == null ? -1 : classfileBuffer.length)
                                    + " frames=" + countStackMapTable(classfileBuffer));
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
                    if (FRAME_RESCUE && FRAME_RESCUE_QUIET
                            && className != null && className.startsWith("org/lwjgl/system/")) {
                        byte[] fixed = LwjglFrameFixer.fix(classfileBuffer, loader);
                        if (fixed != null) {
                            AgentLog.info("[修477 帧救援] " + className + " ⇒ 已重算栈图（"
                                    + (classfileBuffer == null ? -1 : classfileBuffer.length) + "→" + fixed.length + "）");
                            // 【修478 取证】把 Library 的入参/出参落盘（本地验尸 / 复现用）
                            if ("org/lwjgl/system/Library".equals(className)) {
                                writeDump("/storage/emulated/0/FCL/tb-lib-in.class", classfileBuffer);
                                writeDump("/storage/emulated/0/FCL/tb-lib-out.class", fixed);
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
                if (!matchesSealConfig(className)) {
                    return null;
                }
            }
            // 【修483 · 车20】帧救援**挪到就绪之后**：静默期一律 pass-through（不再抢在 LWJGL 初始化里改字节）。
            //  就绪后 LWJGL 类基本已加载完，这里只是兜底；层次解析不全时 LwjglFrameFixer 返回 null ⇒ 自动 pass-through。
            if (FRAME_RESCUE && className != null && className.startsWith("org/lwjgl/system/")) {
                try {
                    byte[] fixedQ = LwjglFrameFixer.fix(classfileBuffer, loader);
                    if (fixedQ != null) {
                        AgentLog.info("[修483 帧救援·就绪后] " + className + " ⇒ 已重算栈图（"
                                + (classfileBuffer == null ? -1 : classfileBuffer.length) + "→" + fixedQ.length + "）");
                        if ("org/lwjgl/system/Library".equals(className)) {
                            writeDump("/storage/emulated/0/FCL/tb-lib-in.class", classfileBuffer);
                            writeDump("/storage/emulated/0/FCL/tb-lib-out.class", fixedQ);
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
                className = sniffClassName(classfileBuffer);
                if (className == null) {
                    return null;
                }
                // 【第32轮修152】隐藏类审计（无名字节 → 嗅探成功）
                if (cfg.hiddenAudit) {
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
            boolean infraExempt244 = isLoaderInfra(className)
                    && !ClassOrigin.fromMods(protectionDomain) && !ClassOrigin.fromWritable(protectionDomain);
            if (isLoaderInfra(className) && !infraExempt244) {
                AgentLog.throttled("infra244:" + className,
                        "[修244 g5] 名像加载器底座但来源在 mods/可写目录 ⇒ 移出豁免区（包名伪装）："
                                + className.replace('/', '.'));
            }
            if (infraExempt244) {
                // 【修254】降噪：明细限 8 条 + 汇总计数（超长会话十几行刷屏的遗留，接修250 模式）
                int n0 = loaderInfraSkipped;
                loaderInfraSkipped = n0 + 1;
                AgentLog.count("infraExempt");
                if (n0 < 8) {
                    AgentLog.info("[基础设施豁免] 不改写加载器/引导类：" + className.replace('/', '.'));
                }
                return null;
            }
            // 【第32轮修254】自跳服务豁免闸（启动链保护）：来源是「自跳服务 jar」且启动期未就绪 ⇒ 一律不改写。
            // 实战教训（闪退事故）：永爱 2.2-fix3 的 UnsafeUtil.<clinit> 被我方反射链哑火+伪仪器封印连锁炸死
            //（NPE 数组长变 null）⇒ ModLauncher onInitialize 抛异常 ⇒ OpenJDK exit 1。
            // 铁律：启动器层永不当对手处理（自跳服务=把游戏装起来的一环）；就绪后照打（攻防恢复）。
            if (R_SELF_JUMP.test(!LifeSourceTargets.gameReady()
                    && (SelfJump.isInfraClass(className) || SelfJump.isInfraSource(protectionDomain)))) {
                SelfJump.skipped++;
                AgentLog.count("selfJump");
                return null;
            }
            // ===== 【修626 · B 方案｜2026-10-11】就绪前「第三方一律不改写」总闸 =====
            // 病根（两个实机崩溃同族，见 FCL/.minecraft/versions/*/crash-reports/）：
            //   就绪前改写第三方类 ⇒ 把对方的**静态初始化 / 静态字段**打成 null ⇒
            //   对方在自己构造期 NPE ⇒ FML 判「Mod loading error」⇒ 整局崩。
            //   ① 2026-10-04 永爱 2.2-fix3 `UnsafeUtil.<clinit>`（本文件 769 行也记着这条教训）；
            //   ② 2026-10-10 SuperSteve `Agt$Tsf.TRANSFORMERS is null` @ `SuperSteveMod.<init>`。
            // 为什么现在补：修254 只豁免「自跳服务 jar / 基础设施类」，而 supersteve 这类**普通第三方
            //   mod jar**（不带 ITransformationService）不在豁免里；修469 启动静默只覆盖装模开头
            //   （10-10 实测 21.4s 结束），到「世界就绪」之间还有几分钟真空 —— 崩溃正发生在那里。
            // 放行（就绪前）：我方命名空间；显式点名（sealClasses / sealTargets）；我方自己的 transform。
            // **能力不丢**：就绪后「修329 世界就绪重扫 / 修243 封印补课」会重扫已加载类，
            //   形状类封印（表哑火 / 补丁器旁路 / 渲染哑火 / 伪仪器 / 反射链…）届时自动接手。
            if (R_PRE_READY_THIRD.test(!LifeSourceTargets.gameReady() && !selfTransform()
                    && className != null && !className.startsWith("com/terminalbane/")
                    && foreignSource(protectionDomain, className)
                    && !matchesSealConfig(className)
                    && !matchesSealTarget(className)
                    /* 【修626-U】防线目标（点名对手整包 / 字节带封印前缀）**就绪前也放行**
                       —— 用户指令：让升级手段在"世界就绪前"生效（否则永远慢半拍）。 */
                    && !defense626u
                    /* 【审查 P0-1】学到的对手类就绪前也放行（原来 626 门不认 OpponentJars ⇒
                       `opponentTokens=` 能过 469 门却仍被 626 门拦下）。 */
                    && !OpponentJars.matches(className)
                    /* 生成类包装器（__X_… / $$Lambda）放行：修272 的坏指纹手术在 1384 行、
                       在本闸门之后，专治这类类里的 VerifyError —— 挡了它反而会让对方 mod 崩。 */
                    && !isGeneratedWrapper(className))) {
                int n626 = preReadyDeferred;
                preReadyDeferred = n626 + 1;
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
            if (classBeingRedefined != null && className.startsWith("com/terminalbane/agent/") && !selfTransform()) {
                StormGate.noteAttempt();
                if (R_STORM_GATE.test(StormGate.stormActive())) {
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
            if (cfg.integrityAudit && className.startsWith("com/terminalbane/agent/")
                    && !"com/terminalbane/agent/Heartbeat".equals(className)) {
                try {
                    String dotA = className.replace('/', '.');
                    if (!Integrity.sameAsJar(dotA, classfileBuffer)) {
                        if (Integrity.warnOnce("integrity:" + className)) {
                            AgentLog.warn("[完整性] " + dotA + " 与 agent jar 字节不一致（疑被加载期改写）");
                        }
                        if (R_SELF_BASELINE.test(cfg.selfBaseline)) {
                            byte[] baseA = Integrity.agentBaseline(dotA);
                            if (baseA != null) {
                                selfBaselineFixes++;
                                // 【第32轮修243 e5】我方类被反复改写 ≥3 次 ⇒ 熔断（attach 二次 agent 的典型痕迹）
                                if (selfBaselineFixes == 3) {
                                    Tripwire.trip("我方类字节被反复改写（自我基线还原已达 " + selfBaselineFixes + " 次）");
                                }
                                AgentLog.throttled("agentBase177:" + className,
                                        "[自我基线] " + dotA + " 与 agent jar 不一致 → 已还原原版字节（第 "
                                                + selfBaselineFixes + " 次）");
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
            try {
                if (className != null) {
                    String src160 = codeSourceText(protectionDomain);
                    if (src160.contains("/mods/") || src160.contains("\\mods\\")) {
                        String dot160 = className.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
                        if (className.startsWith("com/terminalbane/")) {
                            if (!src160.contains("terminalbane")) {
                                if (MODDED_CLASSES.size() < 80000) {
                                    MODDED_CLASSES.add(dot160);
                                }
                                AgentLog.throttled("squat160:" + dot160,
                                        "[自保护] 检测到第三方类占用我方命名空间：" + dot160
                                                + "（来源 " + src160 + "，按第三方处理 + 方法体封印）");
                                // 【修626-I】写进共享动作台账 ⇒ mod 侧开局就能点名"谁在冒我们的名"
                                ActionLedger.record("impostor", dot160 + " ← " + src160);
                                try {
                                    // 【第32轮修165】能拦就拦：冒名者整类封印（除构造器），不再只是“按第三方处理”
                                    if (!NameMatch.isNamedClass(cfg, dot160)) {
                                        AutoSeal.add(cfg, dot160, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
                                    }
                                } catch (Throwable ignored) {
                                    AgentLog.count("silent:BaneTransformer");
                                }
                            }
                        } else if (!isLibraryPackage(dot160)) {
                            if (MODDED_CLASSES.size() < 80000) {
                                MODDED_CLASSES.add(dot160);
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
            if (cfg.counterIntel && classBeingRedefined == null && !className.startsWith("com/terminalbane/")
                    && !CallFix.isFrameworkClass(className)) {
                try {
                    if (bufferReferencesUs(classfileBuffer)) {
                        probeCount++;
                        AgentLog.throttled("probe173:" + className,
                                "[反侦察] " + dot + " 引用了我方命名空间（com/terminalbane）——疑似对手在探测");
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            boolean forceThirdParty = false;
            // ===== 【第32轮修215】**L1 四缝**：来源三证 / 引导域降信任 / 动态定义审计 / Mixin 形态审计 =====
            // (1) 来源三证（缝1）：包名像框架（net.minecraft.* / org.spongepowered.* …），但 jar 来自
            //     mods 目录或可写目录（/sdcard、/storage、/tmp …）⇒ 判为“包名伪装”，按第三方处理。
            if (cfg.originTriple && classBeingRedefined == null
                    && ClassOrigin.looksDisguised(className, protectionDomain)) {
                disguisedCount++;
                // 【第32轮修224b·自愈】误判熔断：真实环境里“包名伪装”极罕见（实测一局 862 次全是
                // libraries/ 误判 ⇒ 打崩游戏）。一旦单局超过阈值，直接**自动关掉这条防线**并大声报警，
                // 宁可少一层防护，也不能把框架/原版拉进第三方处理。
                if (disguisedCount > DISGUISE_FUSE) {
                    cfg.originTriple = false;
                    AgentLog.info("[来源三证·熔断] 本局伪装判定已达 " + disguisedCount
                            + " 次（远超合理范围）⇒ **自动关闭 originTriple**。"
                            + "这通常意味着“可写目录/来源判据”在该环境下整体误判（例如 FCL 把 libraries 放在 /sdcard）。"
                            + "已回退到“不判伪装”，游戏可正常继续；如需再启用请在 properties 里手动开。");
                }
                forceThirdParty = true;
                // 【接手轮 · 2026-10-17 · 红队加固①】伪装命中 ⇒ **顺手学"这是哪个对手"**，
                //   并把特征段并进 structuralTargets（子串匹配）⇒ 他们**整包类**走结构全返回，
                //   不再依赖"名字里有没有 yukari"（实测：他们的代理类叫 ProxyInt2ObjectMap，名字里什么都没有）。
                try {
                    OpponentJars.learn(className, protectionDomain);
                    OpponentJars.mergeInto(cfg);
                } catch (Throwable t) {
                    AgentLog.count("silent:BaneTransformer");
                }
                AgentLog.throttled("originTriple:" + dot,
                        "[来源三证] " + dot + " 包名像框架，但来源=" + ClassOrigin.codeSource(protectionDomain)
                                + "（mods / 可写目录）→ 判为包名伪装，按第三方处理（名字+来源+加载器）");
            }
            // (2) 引导域降信任（缝4）：bootstrap 域（loader==）出现“非框架类” ⇒ 列为不信任源，
            //     本类以及它后续每次 transform 都整体按第三方处理（旧行为只记日志）。
            if (cfg.bootstrapDistrust && classBeingRedefined == null && loader == null
                    && !CallFix.isFrameworkClass(className) && !isJdkRoot(className)) {
                BootstrapDistrust.mark(className);
                bootDistrustCount++;
                forceThirdParty = true;
                AgentLog.throttled("bootstrapDistrust:" + dot,
                        "[引导域降信任] " + dot + " 被加载到 bootstrap 域（疑被注入）→ 已列为不信任源，整体按第三方处理");
            } else if (cfg.bootstrapDistrust && BootstrapDistrust.isUntrusted(className)) {
                forceThirdParty = true;
            } else if (cfg.hiddenAudit && classBeingRedefined == null && loader == null
                    && !CallFix.isFrameworkClass(className) && !isJdkRoot(className)) {
                AgentLog.throttled("bootstrapAudit:" + dot,
                        "[引导域审计] " + dot + " 被加载到 bootstrap 域（疑被注入；引导域正常不应有第三方类）");
            }
            // (2b) 保活源定向加固（【第32轮修216】攻防推演 ②）：mod 侧 LifeSourceTrace 定位出的承载物
            //     （物品 tick / capability / 方块实体 / 调度器）→ 本类整体按第三方处理，从上游掐掉保活源。
            if (cfg.lifeSourceTargets && classBeingRedefined == null && LifeSourceTargets.isCarrier(className)) {
                // 【第32轮修225】断“复活链”：把 mod 定位到的“重建动作”按**方法级**哑火
                //（私有表 add / tick / 召唤 / 防御 lambda）——光“整体按第三方处理”不够。
                lifeSourceMethodCut += LifeSourceTargets.installRules(cfg, className);
                // 【第32轮修222】投毒硬化：名单文件在公开可写目录，对手可以塞“原版类/正常 mod 类”来让我们
                // 自伤。这里**就地验来源**：只有确实来自 mods 目录 / 可写目录的类才认（原版类名投毒直接失效）。
                boolean thirdSource = ClassOrigin.fromMods(protectionDomain)
                        || ClassOrigin.fromWritable(protectionDomain);
                if (!thirdSource) {
                    lifeSourceRejected++;
                    AgentLog.throttled("lifeSourceReject:" + dot,
                            "[定向加固] 拒绝可疑条目：" + dot + " 来自非第三方来源（" + ClassOrigin.codeSource(protectionDomain)
                                    + "）—— 名单文件可被投毒，只认 mods/可写目录的类");
                } else {
                    lifeSourceHits++;
                    forceThirdParty = true;
                    AgentLog.throttled("lifeSource:" + dot,
                            "[定向加固] " + dot + " 被 mod 侧标记为保活源（承载物）→ 整体按第三方处理（从上游掐断重建）");
                }
            }
            // (2c) 反探测记账（【第32轮修217】攻防推演 ③）：第三方类常量池含我方标识串 → 记来源。
            //     探测这件事本身会留下痕迹；顺便给"它是不是已经知道我们在"提供凭据。
            if (cfg.antiProbe && classBeingRedefined == null
                    && !className.startsWith("com/terminalbane/")
                    && !CallFix.isFrameworkClass(className)) {
                try {
                    String rep217 = ProbeAudit.scan(classfileBuffer);
                    if (rep217 != null) {
                        probeClasses217++;
                        AgentLog.throttled("antiProbe:" + dot, "[反探测] " + dot + " " + rep217);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // (2d) 总线审计（【第32轮修226】）：找出“会调用 EventBus.unregister 的手”（拔线嫌疑人）
            if (cfg.busAudit && classBeingRedefined == null && !CallFix.isFrameworkClass(className)) {
                try {
                    String rep226 = UnregisterAudit.scan(classfileBuffer);
                    if (rep226 != null) {
                        busAuditHits++;
                        AgentLog.throttled("busAudit:" + dot, "[总线审计] " + dot + " " + rep226);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // (3) 动态定义审计（缝2）：LambdaMetafactory / Lookup#defineClass / defineHiddenClass /
            //     ClassLoader#defineClass / Unsafe#defineClass 等“运行时造类”入口 → 记下来并带来源类。
            if (cfg.dynamicAudit && classBeingRedefined == null && !CallFix.isFrameworkClass(className)) {
                try {
                    String rep215 = DynamicAudit.scan(classfileBuffer, className);
                    if (rep215 != null) {
                        dynAuditCount++;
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
            if (cfg.mixinShape && classBeingRedefined == null && !CallFix.isFrameworkClass(className)) {
                try {
                    String rep215b = MixinShapeAudit.scan(classfileBuffer);
                    if (rep215b != null) {
                        mixinShapeCount++;
                        // 【第32轮修220】@Overwrite 形态封堵：这种形态没有 handler$ 可哑火，
                        // 改按“注入源根包”安装**目标侧**（原版/Forge）调用点规则 → 切它在原版里的那只手。
                        OverwriteSeal.note(cfg, className);
                        AgentLog.throttled("mixinShape:" + dot, "[Mixin形态审计] " + dot + " " + rep215b);
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // ===== 【第32轮修88】自保护（对齐 Secret 的 ProtectedClassGuardian 思路） =====
            // 任何人对我们（mod + agent）核心类的**重定义 / 重转换**一律拒绝：
            // 在 transformer 里抛异常 ⇒ 调用方（javaagent / retransform）的这次操作直接失败，
            // 我们的类**保持原样**。加载期（classBeingRedefined == null）不受影响（mixin/AT 正常）。
            if (R_SELF_PROTECT.test(cfg.protectSelf && classBeingRedefined != null
                    && className.startsWith("com/terminalbane/")
                    && !"com/terminalbane/agent/Heartbeat".equals(className))) {
                selfProtected++;
                StormGate.noteReject(); // 【修463】常规拒绝也入账（与风暴期同一本账）
                AgentLog.throttled("selfProtect:" + className,
                        "[自保护] " + dot + " 被第三方重定义/重转换 → 已拒绝（第 " + selfProtected + " 次）");
                throw new IllegalClassFormatException("terminalbane-self-protect:" + className);
            }
            // ===== 【第32轮修169】自我基线：加载期我方类被他人改写 → 直接还原为 jar 原版字节 =====
            // （带 @Mod.EventBusSubscriber 的类会被 Forge 合法改写 → 自动放行；其余不一致 = 疑被他人改写）
            if (cfg.selfBaseline && classBeingRedefined == null && className.startsWith("com/terminalbane/")) {
                try {
                    byte[] base169 = Integrity.modBaseline(dot);
                    if (base169 != null
                            && !Integrity.containsAscii(base169, AgentStrings.join("EventBus", "Subscriber"))
                            && !java.util.Arrays.equals(base169, classfileBuffer)) {
                        selfBaselineFixes++;
                        AgentLog.throttled("selfBase169:" + className,
                                "[自我基线] " + dot + " 与 jar 不一致（疑被加载期改写）→ 已还原原版字节（第 "
                                        + selfBaselineFixes + " 次）");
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
            if (cfg.restoreClasses && classBeingRedefined != null && !selfTransform()) {
                try {
                    // 【修436】① 对练靶豁免（只审计、不还原）② 拉锯闸（同类退避 + 全局预算）：
                    //   02:44 那局「反注入 156 条 + W48 132 条」就是"被改↔还原"拉锯，retransform 是掉帧主因
                    if (DrillTargets.isDrill(dot)) {
                        DrillTargets.note(dot);
                    } else if (!ChurnGuard.allow(dot)) {
                        // 本次跳过：同类 10s 内只还原一次 / 每分钟预算已满（下一窗口再来）
                    } else {
                    java.util.concurrent.ConcurrentHashMap<String, byte[]> bmap = baselineMap(loader, false);
                    byte[] baseline = (bmap == null) ? null : bmap.get(className);
                    if (baseline != null && !java.util.Arrays.equals(baseline, classfileBuffer)) {
                        restoredClasses++;
                        try {
                            // 【第32轮修112】漂移上报：最近被还原的类（供 stats / 界面）
                            synchronized (RESTORED_NAMES) {
                                if (RESTORED_NAMES.size() < 40 && !RESTORED_NAMES.contains(dot)) {
                                    RESTORED_NAMES.add(dot);
                                }
                            }
                        } catch (Throwable ignored) {
                            AgentLog.count("silent:BaneTransformer");
                        }
                        AgentLog.warn("[反注入] " + dot + " 被重定义/注入 → 已还原（第 " + restoredClasses + " 次）");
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
            if (cfg.techMaster) {
                String tech = null;
                if (cfg.guardJavassist && lower.startsWith("javassist.")) {
                    tech = "javassist";
                } else if (cfg.guardJna && lower.startsWith("com.sun.jna")) {
                    tech = "jna";
                } else if (cfg.guardAsm && lower.startsWith("org.objectweb.asm")) {
                    tech = "asm";
                } else if (cfg.guardMixin && lower.startsWith("org.spongepowered.asm")) {
                    tech = "mixin";
                } else if (cfg.guardModLauncher && lower.startsWith("cpw.mods.modlauncher")) {
                    tech = "modlauncher";
                }
                if (tech != null) {
                    techCount(tech, dot);
                }
            }
            // ===== 第31轮修29：dump 提前到 hit 判定之前 =====
            // 原来 dump 写在 `if (!hit) return null;` 之后，导致**非对手类**（例如原版 net.minecraft.*）
            // 的运行时字节码永远取不到 —— 排查"运行时类被谁改过"时正好需要这些类。
            boolean dump = cfg.shouldDump(className.toUpperCase(Locale.ROOT));
            if (dump) {
                dumpBytes(className + ".in", classfileBuffer);
            }
            boolean prefixHit = false;
            for (int i = 0; i < cfg.prefixes.size(); i++) {
                String p = cfg.prefixes.get(i);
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
            java.util.List<CallFix> fixes = cfg.selectFixes(lower, classfileBuffer);
            // ===== 第31轮修46：**自动检测模组 · 自动拦字节码** =====
            // 判据（纯结构性，不含任何 mod 名 / 方法名）：
            //   这个类的**直接父类**是 JDK / fastutil 的容器（Map / Set / List / ConcurrentMap /
            //   原版 ClassInstanceMultiMap …）⇒ 它就是一个“容器子类”。
            //   这类类常见的花样是：在 remove/put/clear 里先问一句“该不该拦”（返回 boolean 的判断），
            //   从而拦住别人移除实体。做法：自动生成一条规则，把**它自己内部返回 boolean 的自调用**哑火
            //   ⇒ 它的“阻断判断”恒为 false ⇒ 原版与我们自己的移除/写入全部恢复正常。
            if (R_AUTOWRAP.test(cfg.autoWrapGuard)) {
                try {
                    String sup = superClassName(classfileBuffer);
                    if (sup != null && !sup.equals(className) && isJavaContainerName(sup)
                            && !isJavaContainerName(className) && !isLibraryPackage(lower)) {
                        // 第31轮修47（**收紧范围**）：只处理“**来自 mods 目录**的类”，或名字明显是包装/代理的类。
                        // 原因：修46 上线后日志显示它把原版 / Guava / Netty / fastutil 自己的容器子类也一起
                        // 哑火了（`net.minecraft.core.NonNullList`、`Multimaps$Entries`、`LocalCache`、
                        // `MapMakerInternalMap`…）——有破坏游戏的风险，必须收窄。
                        String src = codeSourceText(protectionDomain);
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
                                autoWrapClasses++;
                                synchronized (AUTO_WRAP_NAMES) {
                                    if (AUTO_WRAP_NAMES.size() < 40 && !AUTO_WRAP_NAMES.contains(dot)) {
                                        AUTO_WRAP_NAMES.add(dot);
                                    }
                                }
                                if (cfg.autoWrapLog) {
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
            // 背景：pig2mod 2.8.2 的 `MyKeisou implements java.lang.instrument.Instrumentation`（自带 gInstance），
            // 用自造仪器去 addTransformer / defineClass ⇒ 绕过我们“对真 Instrumentation 的调用点哑火”。
            // 判据（结构性、零 mod 名单）：来源含 /mods/ **且**不在基础设施豁免里 **且**字节里同时出现
            // `java/lang/instrument/Instrumentation` 与仪器方法名（addTransformer/retransformClasses/redefineClasses/defineClass）。
            if (R_PSEUDO_INSTR.test(cfg.pseudoInstrSeal)) {
                try {
                    String srcP = codeSourceText(protectionDomain);
                    boolean modsSrc = srcP.contains("/mods/") || srcP.contains("\\mods\\");
                    if (modsSrc && !isLoaderInfra(lower) && looksPseudoInstrument(classfileBuffer)) {
                        if (PSEUDO_INSTR.add(dot)) {
                            AgentLog.info("[伪仪器] " + dot
                                    + " 自己实现了 Instrumentation（想绕“仪器面封锁”）⇒ 它的仪器方法将被封成恒返回默认值");
                        }
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            boolean hit = R_HIT_ANY.test(prefixHit || !fixes.isEmpty() || forceThirdParty
                    || OpponentJars.matches(className)
                    // 【审查 P1-5/测试契约】**被显式点名的类必须处理**（否则点名了也不封）
                    || matchesSealConfig(className) || matchesSealTarget(className));   // 【红队加固①/③】学到的对手整包**永远算命中** // 【第32轮修215】伪装/不信任源强制纳入
            // ===== 第31轮修53：**自动扩大守卫范围**（审计修） =====
            // exitGuard / threadBlock / threadMark / 技术守卫 原先只在“命中名单”的类里生效；
            // 修8 之后没有内置名单 ⇒ 它们实际上没生效。这里用**结构性判据**补上：
            // 类来自 mods 目录（code source 含 /mods/）且不属于框架/库 ⇒ 纳入重型守卫。
            boolean autoScoped = false;
            // 【车45CO ·修568】点名范围：只把**点名目标**的类纳入重型守卫
            //（旧行为：mods 目录里的任何第三方都被纳入 ⇒ 内容 mod 的类也吃重型守卫）
            if (cfg.autoScope && !isLibraryPackage(lower) && cfg.drillCovers(dot)) {
                try {
                    String src = codeSourceText(protectionDomain);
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
            String mgScope = cfg.mixinGuardScopeCsv();
            if (cfg.mixinGuard && mgScope != null && mgScope.length() == 0) {
                AgentLog.throttled("mixinGuardScopeEmpty566",
                        "[拦截Mixin] 点名范围为空（mixinGuardDrillMods / drillTargets 均未配）⇒ 本机制不动手（不再误伤内容 mod）");
            }
            if (cfg.mixinGuard && (mgScope == null || mgScope.length() > 0)
                    && looksLikeMixinHandlerBytes(classfileBuffer)) {
                try {
                    CallFix mg = CallFix.autoMixinGuard(className.toLowerCase(Locale.ROOT), cfg.mixinGuardAllow, mgScope);
                    if (mg != null && mg.usable()) {
                        if (fixes == null || fixes.isEmpty()) {
                            fixes = new java.util.ArrayList<CallFix>(1);
                        } else {
                            fixes = new java.util.ArrayList<CallFix>(fixes);
                        }
                        fixes.add(mg);
                        hit = true;
                        mixinGuardClasses++;
                        synchronized (AUTO_WRAP_NAMES) {
                            if (MIXIN_GUARD_NAMES.size() < 40 && !MIXIN_GUARD_NAMES.contains(dot)) {
                                MIXIN_GUARD_NAMES.add(dot);
                            }
                        }
                        if (cfg.autoWrapLog) {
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
            // ===== 【第32轮修148】学「永爱之刃2.6」的模组攻防手段：死循环拦截 / 反射链拦截 =====
            // 仅对「来自 mods 目录的第三方类」的**加载期**处理（等长改写：不改长度 / 不动 StackMap）
            // ① 死循环拦截（LoopBreaker）：无出口回跳 → 直行化，防"恶意死循环卡死"；
            // ② 反射链拦截（ReflectGuard）：危险类 forName 入口 → 等长哑火，断"反射 exit/halt/Unsafe/attach"链。
            if ((cfg.interceptWhile || cfg.reflectGuard) && classBeingRedefined == null) {
                try {
                    String src148 = codeSourceText(protectionDomain);
                    boolean fromMods148 = src148.contains("/mods/") || src148.contains("\\mods\\");
                    // 【第32轮修224·紧急】LoopBreaker / ReflectGuard 只对**第三方类**用；
                    // 对框架/原版类做等长改写（尤其死循环直行化）风险太大（会打坏正常链路）。
                    // 【修266 顺带】排除我方：我方 mod jar 也住 mods 目录 ⇒ fromMods148 会把我方当第三方，
                    // 直行化打到 BaneBytecodeGuard.startWatchdog 的轮询循环=自伤（看门狗被改写=低帧/防线停摆候选）。
                    if ((fromMods148 || forceThirdParty) && !CallFix.isFrameworkClass(className)
                            && !className.startsWith("com/terminalbane/")) {
                        if (cfg.interceptWhile) {
                            byte[] nb148 = LoopBreaker.process(classfileBuffer, className);
                            if (nb148 != null) {
                                classfileBuffer = nb148;
                                hit = true;
                            }
                        }
                        if (cfg.reflectGuard) {
                            ReflectGuard.HIDDEN_AUDIT = cfg.hiddenAudit; // 【修152】
                            // 【修182】单查：默认放行，opt-in 拦
                            // 【修309 止血】**加载期（游戏未就绪）绝不拦**：那时正是各 mod 自举期，
                            // 哑火 super-steve 的 `ClassLoader_defineClass0` 句柄会让它在 common_setup
                            // 里 defineHiddenClass 时 NPE ⇒ registry 阶段整局崩（crash-22.08.42 实锤）。
                            ReflectGuard.SINGLE_BLOCK = cfg.blockThirdPartyUnsafe && TBAgent.gameReadyConfirmed();
                            byte[] nb148b = ReflectGuard.process(classfileBuffer, className, cfg.reflectNames);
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
            // ===== 【第32轮修150】原版类审计（学「永爱之刃2.6」ReplaceClass 的检测面）=====
            // net.minecraft.* 加载时若常量表引用“非框架类” → 记日志（疑被第三方改写/注入/替换；只记录不改字节）。
            if (cfg.vanillaRefAudit && classBeingRedefined == null && lower.startsWith("net.minecraft.")) {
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
            if (R_IRON_WALL.test(className != null && className.startsWith("com/terminalbane/"))) {
                // 【修378】★字节来源校正（治真隐患 + 治 TestFix169）★
                //   背景：agent jar 里**也含一份** `core/HookBridge`、`core/BaneModRegistry`（共用源码），
                //   而 `fetchOurJarBytes` 是「用加载器的资源流取同名 .class」⇒ 对 **mod 的**类，
                //   它会经父加载器拿到 **agent jar 那一份**（同源代码但不同 javac 产物）⇒
                //   ①铁壁会把 mod 的类字节换成 agent 编译版（来源不一致，危险）；
                //   ②原版字节与 jar 只能二选一，导致“无改动也返回非 null”（TestFix169 两项断言长期 FAIL）。
                //   现在：**按类自己的 code source 选基线来源** —— agent 自身类用资源流；mod 类只认 mod 基线。
                byte[] orig272;
                String src378 = codeSourceText(protectionDomain);
                boolean agentOwn378 = src378 != null && src378.contains("terminalbane-agent");
                if (agentOwn378) {
                    orig272 = fetchOurJarBytes(loader, className); // agent 自身类：资源流来源正确
                } else {
                    orig272 = Integrity.modBaseline(dot); // mod 类：只认 mod jar 基线（来源与运行时一致）
                }
                if (orig272 == null) {
                    // 【修378 兜底】PD 指向的那一份拿不到（例：单元测试里 PD 被伪造成 mod jar，而类其实是
                    //   agent 自己的类）⇒ 用**另一个**来源兜底；两边都拿不到才走下面的“生成类”路径。
                    //   注意：只有在 PD 首选来源为空时才兜底 ⇒ 不会出现“两份 HookBridge 混用”。
                    orig272 = agentOwn378 ? Integrity.modBaseline(dot) : fetchOurJarBytes(loader, className);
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
                    guarded273 = BytecodeEditor.process(classfileBuffer, AgentConfig.foreignGuardView(),
                            className, false, new java.util.ArrayList<CallFix>(), loader);
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
                byte[] sealed272 = sealOrphanGenerated(className,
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
            // 【修626-P · 2026-10-11】★根因修复★：对手把取消逻辑**注入到原版类**（实证：幻想境界的
            //   `yukari$preventHurt` 住在 net/minecraft/world/entity/LivingEntity 里），而这里原来是
            //   `if (!hit) return null;` ⇒ **原版类压根进不了改写器** ⇒ 我们的 `yukari$*` 前缀封印
            //   一直在空转（这就是"没杀死八云紫"的真因）。
            //   放宽条件（代价可控）：**承载注入的原版关键类清单**（VANILLA_WATCH，约 34 个）
            //   ＋ 配置里存在前缀封印规则（以 * 结尾）⇒ 放它进来，让前缀封印真正落到原版类上。
            boolean vanillaHost626p = R_HOST_PREFIX_SEAL.test(hostAllowed626
                    && (sealHost626p(cfg, className) || bytesWanted626s
                    || SealGate.sealedOnce(className)));   // 【修626-AL】封过的类永远放行
            if (!hit && !vanillaHost626p) {
                return null;
            }
            if (R_RESEAL_THROTTLE.test(classBeingRedefined != null && SealGate.sealedOnce(className)
                    && !SealGate.allowReseal(className))) {
                // [626-CM] (2) Reseal budget/backoff exhausted: skip this round. This is the
                // direct stop-bleed for the FPS collapse (see SealGate.allowReseal).
                SealGate.noteThrottledSkip(className, "重封预算/退避");
                return null;
            }
            if (classBeingRedefined != null && SealGate.sealedOnce(className)) {
                // 【修626-AL】漂移即重封：对手还原/重定义 ⇒ 我们照旧（重新）封印
                AgentLog.throttled("reseal626al:" + className,
                        "[修626-AL 漂移即重封] " + className.replace('/', '.')
                                + " 被重定义 ⇒ 按封印版本重新处理");
            }
            seenTargets++;
            // 【修626-V A1】记下"这个点名目标我们见到了"（对账单用）
            try {
                SealAudit.noteClass(cfg, className);
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 修29：`.in` 已在前面 dump 过（提前到 hit 判定之前）；这里只负责 `.out`
            // 第28轮修5：目标类所在加载器看不到 HookBridge 时（服务层/引导层类），只做方法封印、
            // 跳过全部“调用点替换”——否则运行到改写点必定 NoClassDefFoundError（pig2mod 实测）。
            // 【车45EA · 修592】V3-3 FFM反抗升级：已降级类被“回改/重载” ⇒ 升级整类封印
            try {
                if (FfmDowngrade.wasDowngraded(className)) {
                    FfmDowngrade.verifyOrEscalate(cfg, className, classfileBuffer);
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            boolean hooksOk = !cfg.resolveGate || hookVisible(loader);
            // 第28轮修18 安全阀：**非对手类**（只靠调用点规则命中，例如原版 ItemStack）走“轻量视图” ——
            // 只做调用点修复，绝不封印它的任何方法、也不做 exit/线程/技术守卫替换。
            // 【第32轮修224·紧急】框架/原版类**永不用重型视图**：forceThirdParty 只允许让"调用点修复"生效，
            // 不允许对 net.minecraft./框架类做方法封印 / exit-线程-技术守卫替换（那会打坏正常链路）。
            boolean heavyOk = !CallFix.isFrameworkClass(className);
            // 【修626-P】"包名像框架、来源却是 mods/" 的**冒名者**（来源三证已能识别）：
            //   只要它命中封印名单，也必须拿到重型视图 —— 否则封印被静默丢弃。
            //   实证：幻想境界的 `net.minecraft.FantasyBoundary.*` 就是这么一直没被封住
            //   （包名以 net/minecraft 开头 ⇒ isFrameworkClass=true ⇒ heavyOk=false ⇒ sealClasses 打空）。
            if (!heavyOk) {
                try {
                    if (foreignSource(protectionDomain, className)) {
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
                for (String cls : cfg.sealClasses) {
                    if (className.contains(cls)) {
                        sealWanted273 = true;
                        break;
                    }
                }
                if (!sealWanted273) {
                    for (String tg : cfg.sealTargets) {
                        int hash273 = tg.indexOf('#');
                        if (hash273 > 0 && className.contains(tg.substring(0, hash273))) {
                            sealWanted273 = true;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修311 · 类加载即封】第三方「ASM 补丁器 / coremod 目标类」在**加载瞬间**就封印。
            // 定因（实测）：启动扫描（PatcherSilence，22:55/22:20 两局）跑的时候这些类还没被加载 ⇒ 命中 0
            // ⇒ 它们随后加载并立刻开工 —— super-steve 的 `PreventMixinsClassVisitor` 把我们一大批 mixin
            //   拔掉（自检 `7/15`、`28/49`，列了一串 `XxxMixin#terminalbane$…` 未挂）。
            // 现在：在每次类加载的 transform 里就地判形状 ⇒ 加入 cfg.sealClasses ⇒ **本次即生效**。
            try {
                if (cfg.patcherSilence && classBeingRedefined == null
                        && !className.startsWith("com/terminalbane/")
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && foreignSource(protectionDomain, className)) {
                    String shape311 = PatcherSilence.instantSealReason(className, classfileBuffer);
                    if (shape311 != null) {
                        if (!NameMatch.isNamedClass(cfg, className)) {
                            AutoSeal.add(cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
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
                if (cfg.renderSilence && classBeingRedefined == null
                        && !className.startsWith("com/terminalbane/")
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && foreignSource(protectionDomain, className)) {
                    String why326 = RenderSilence.instantReason(className, classfileBuffer);
                    if (why326 != null) {
                        // 【修370】通用封印闸门：注册/初始化/配置/胶水类、实体类、常量池含注册参与者标记的类
                        //   ⇒ 绝不整类封印（封了 = 注册期调用返回 null = 启动崩；本车第二次实机崩的根因）
                        String gate326 = SealGate.block(className, classfileBuffer);
                        if (gate326 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate326 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate326);
                        } else {
                            if (!NameMatch.isNamedClass(cfg, className)) {
                                AutoSeal.add(cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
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
            // 【修388·形状判据】渲染接管 / 背包壳（由永爱解剖推出，纯父类形状、不点名）
            //  定因：`EmptyPlayerRenderer extends PlayerRenderer`（override m_7392_/m_117770_/m_117813_
            //  ⇒ **玩家手持物品根本不画** = 实机「装了永爱手上就拿不了剑」的视觉层）＋
            //  `ForeverGameRenderer extends GameRenderer`（全局渲染接管）；
            //  另：`ForeverInventory extends Inventory`、`ProtectedNonNullList extends NonNullList`
            //  （配 EmptyItemStack 假空物品）⇒ 背包被换成它的子类（修263 抓到的「列表被掉包」）。
            //  刀法：渲染接管 ⇒ 整类封印候选（过 SealGate）；背包/集合壳 ⇒ **只记账不封印**（防自伤）。
            try {
                if (classBeingRedefined == null
                        && !className.startsWith("com/terminalbane/")
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && foreignSource(protectionDomain, className)) {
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
                        String gate388 = SealGate.block(className, classfileBuffer);
                        if (gate388 != null) {
                            AgentLog.throttled("gate388:" + className,
                                    "[修388 封印闸门] " + className.replace('/', '.')
                                            + " ⇒ 跳过整类封印（" + gate388 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate388);
                        } else {
                            if (!NameMatch.isNamedClass(cfg, className)) {
                                AutoSeal.add(cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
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
                if (cfg.tableSilence && classBeingRedefined == null
                        && !className.startsWith("com/terminalbane/")
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && foreignSource(protectionDomain, className)) {
                    String why329 = TableSilence.instantReason(className, classfileBuffer);
                    if (why329 != null) {
                        // 【修370】通用封印闸门（同上）—— 表哑火同样不许封「注册/初始化/实体」类
                        String gate329 = SealGate.block(className, classfileBuffer);
                        if (gate329 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate329 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate329);
                        } else {
                            if (!NameMatch.isNamedClass(cfg, className)) {
                                AutoSeal.add(cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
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
                SealGate.noteSource(className, contentModSource(protectionDomain, className));
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            // 【修328】对手「自我修复 / 重建实体链」的**即时封印**：这些操作不走调用点
            //   （pig2 的 MyHelper 直接 `new EntityLookup()` / `new EntityTickList()` 塞回管理器），
            //   所以判据放在**字节形状**上：第三方类同时引用多个实体管理器组件 ⇒ 它在自己造实体管理器
            //   ⇒ 整类封印（方法体 no-op）⇒ 重建链断掉。判据无 mod 名。
            try {
                if (classBeingRedefined == null
                        && !className.startsWith("com/terminalbane/")
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        // 【车45BO ·修557】开关 + 点名范围：rebuildSilence=false 直接不判；
                        //  rebuildSilenceOnlyDrill=true 时只对 drillTargets 点名的目标生效。
                        && cfg.rebuildSilence
                        && (!cfg.rebuildSilenceOnlyDrill || drillHit328(cfg, className))
                        && foreignSource(protectionDomain, className)) {
                    String why328 = RebuildSilence.instantReason(className, classfileBuffer);
                    if (why328 != null) {
                        // 【修370】通用封印闸门（同上）
                        String gate328 = SealGate.block(className, classfileBuffer);
                        if (gate328 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate328 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate328);
                        } else {
                            if (!NameMatch.isNamedClass(cfg, className)) {
                                AutoSeal.add(cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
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
                if (classBeingRedefined == null
                        && !className.startsWith("com/terminalbane/")
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && foreignSource(protectionDomain, className)) {
                    String why330 = PurgeSilence.instantReason(className, classfileBuffer);
                    if (why330 != null) {
                        // 【修370】通用封印闸门 —— ★本局崩因就在这条★：
                        //   `…metapotent_flashfur.MetapotentFlashfurEntity` 被整类封印 ⇒ `applyAttributes()` 返 null
                        //   ⇒ 属性注册 NPE ⇒ 启动崩。实体类/注册参与者一律不许整类封印。
                        String gate330 = SealGate.block(className, classfileBuffer);
                        if (gate330 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate330 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate330);
                        } else {
                            if (!NameMatch.isNamedClass(cfg, className)) {
                                AutoSeal.add(cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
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
                if (cfg.indyHardSeal && classBeingRedefined == null
                        && !className.startsWith("com/terminalbane/")
                        && !className.startsWith("net/minecraft/") && !className.startsWith("net/minecraftforge/")
                        && !className.startsWith("org/spongepowered/") && !className.startsWith("org/objectweb/")
                        && !className.startsWith("cpw/") && !className.startsWith("java/")
                        && foreignSource(protectionDomain, className)
                        && BytecodeEditor.hasIndy(classfileBuffer)) {
                    String cn349 = className.toLowerCase(java.util.Locale.ROOT);
                    boolean risky349 = cn349.contains("health") || cn349.contains("kill") || cn349.contains("remove")
                            || cn349.contains("purge") || cn349.contains("clean") || cn349.contains("guard")
                            || cn349.contains("render") || cn349.contains("hook") || cn349.contains("coremod")
                            || cn349.contains("mixin") || cn349.contains("spawn") || cn349.contains("entity");
                    if (risky349) {
                        String why349 = "含 invokedynamic ＋危险名字形（调用点层够不着 ⇒ 整类封印）";
                        // 【修370】通用封印闸门（同上；默认关的这条也一起过闸，避免以后打开时炸启动）
                        String gate349 = SealGate.block(className, classfileBuffer);
                        if (gate349 != null) {
                            AgentLog.throttled("gate370:" + className,
                                    "[修370 封印闸门] " + className.replace('/', '.') + " ⇒ 跳过整类封印（" + gate349 + "）");
                            RulesDigest.appendInstantSeal(className, "闸门跳过：" + gate349);
                        } else {
                            if (!NameMatch.isNamedClass(cfg, className)) {
                                AutoSeal.add(cfg, className, "自动判据");   // 【修626-BJ · 4】提议制：未批准 ⇒ 只提议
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
            if (cfg.threadBlock || cfg.threadMark) {
                try {
                    if (!isLibraryPackage(lower)) {
                        String src626 = codeSourceText(protectionDomain);
                        threadWide = src626.contains("/mods/") || src626.contains("\\mods\\");
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            AgentConfig procCfg = (prefixHit || autoScoped || (forceThirdParty && heavyOk) || (sealWanted273 && heavyOk))
                    ? cfg
                    : (threadWide ? cfg.threadOnlyView() : cfg.callFixOnlyView());
            // 【修626-H】线程面池化：只在"来自 mods 目录的第三方类"上，把 Executors.new*/execute/submit
            //   改指 HookBridge 的哑火池（永不建线程 + 已完成 Future）。其余类（JDK/框架/库/点名之外的
            //   内容 mod 之外的路径）不受影响 —— 规则**不写进全局 callFixes**，只在这里临时并入。
            java.util.List<CallFix> fixes626 = fixes;
            if (threadWide) {
                try {
                    if (POOL626 == null) {
                        java.util.ArrayList<CallFix> tmp = new java.util.ArrayList<CallFix>();
                        for (String r626 : AgentConfig.THREAD_FACE_POOL_BLOCKS) {
                            CallFix fx626 = CallFix.parse(r626);
                            if (fx626 != null && fx626.usable()) {
                                tmp.add(fx626);
                            }
                        }
                        POOL626 = tmp;
                    }
                    if (!POOL626.isEmpty()) {
                        java.util.ArrayList<CallFix> merged = new java.util.ArrayList<CallFix>(fixes.size() + POOL626.size());
                        merged.addAll(fixes);
                        merged.addAll(POOL626);
                        fixes626 = merged;
                    }
                } catch (Throwable ignored) {
                    AgentLog.count("silent:BaneTransformer");
                }
            }
            // 【修626-W D1】先剥掉对手实体类的死亡链覆写（删方法 ⇒ 调用落到原版实现）
            try {
                if (OverrideStripper.wanted(cfg, className, classfileBuffer)) {
                    byte[] stripped = OverrideStripper.strip(className, classfileBuffer);
                    if (stripped != null) {
                        classfileBuffer = stripped;
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            byte[] out = BytecodeEditor.process(classfileBuffer, procCfg, className, hooksOk, fixes626, loader);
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
                if (out != null && out != classfileBuffer && classBeingRedefined != null) {
                    preSealOk = PreSealVerify.ok(cfg, loader, className, out);
                }
                if (out != null && out != classfileBuffer
                        && !R_PRESEAL_VERIFY.test(preSealOk)) {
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
                    AgentLog.warn("[修626-P 前缀封印] " + dot626p + " 封 " + ps626p.size()
                            + " 个注入 handler ⇒ " + ps626p);
                    ActionLedger.record("prefixSeal", dot626p + " ⇒ " + ps626p);
                    // 【修626-AL】记下"这个类封过" ⇒ 之后对手把它还原/重定义时，我们会**重新封印**
                    SealGate.markSealedOnce(className);
                    if (classBeingRedefined != null) {
                        AgentLog.warn("[修626-AL 漂移即重封] " + dot626p
                                + " 运行期字节与封印不一致（对手重定义/还原）⇒ 已按封印版本重新封印："
                                + ps626p.size() + " 个方法");
                        ActionLedger.record("reseal", dot626p + "｜重转换时重新封印 " + ps626p.size() + " 个方法");
                    }
                    // 【修626-V A1】记下"这个目标封了多少方法"（对账单用）
                    SealAudit.noteSealed(cfg, className, ps626p.size());
                    // 【修626-AM】把这批**方法名**记成"行为形状指纹" ⇒ 以后对手换类名也认得出来
                    try {
                        Fingerprints.record(ps626p);
                    } catch (Throwable ignored) {
                        AgentLog.count("silent:BaneTransformer");
                    }
                }
            } catch (Throwable ignored) {
                AgentLog.count("silent:BaneTransformer");
            }
            if (out != null) {
                patchedClasses++;
                if (classBeingRedefined != null) {
                    retrofitPatched++; // 第31轮修60：补课时真的改写了这个类
                }
                if (dump) {
                    dumpBytes(className + ".out", out);
                }
                // 【修386-W38】封印生效校验：把“改写后的字节”哈希登记下来（世界就绪后复核它是否还在）
                try {
                    if (NameMatch.isNamedClass(cfg, className)) {   // 【审查 P1-5】统一判据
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
                cacheBaseline(loader, className, out);
                // [626-CM] Remember the sealed bytes so identical redefinitions cost nothing.
                SealGate.rememberSealed(className, out);
        return out;
            }
            cacheBaseline(loader, className, classfileBuffer);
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

    /** 第31轮修11：缓存「基准字节码」（按加载器分组；只缓存非框架类，每个加载器上限 4000 个）。 */
    private void cacheBaseline(ClassLoader loader, String className, byte[] bytes) {
        try {
            if (!cfg.restoreClasses || className == null || bytes == null) {
                return;
            }
            // 第31轮修12：原版关键类也要缓存基线（用于「原版类守护」）；其余框架类不缓存
            if (CallFix.isFrameworkClass(className) && !VANILLA_WATCH.contains(className)) {
                return;
            }
            java.util.concurrent.ConcurrentHashMap<String, byte[]> m = baselineMap(loader, true);
            if (m != null && m.size() < 4000) {
                m.put(className, bytes);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
    }

    /** 调试：把类字节写到 dumpDir（第28轮修18）。 */
    private void dumpBytes(String name, byte[] bytes) {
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
    private static final java.util.Map<ClassLoader, Boolean> HOOK_VISIBLE_CACHE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<ClassLoader, Boolean>());

    /** 【车45V ·修485】目标类所在加载器能否解析 mod 域 HookBridge（决定是否允许「调用点替换」）。
     *  旧实现在 transform 回调里 `Class.forName` —— 那是**类加载**操作，会去抢该加载器的类加载锁，
     *  与并发 retransform（运行期看门狗的封印补课）互等 ⇒ 装模期 main 线程 BLOCKED
     *  （2026-09-28 06:09 threaddump 实证：main → BaneTransformer.transform → BuiltinClassLoader.loadClass）。
     *  现改为**资源探测** `getResource("…/HookBridge.class")`：与 loadClass 走同一批搜索路径
     *  （URLClassLoader / Forge ModuleClassLoader 同源），但**不触发类加载、不取类锁**；结果按加载器缓存。
     *  诚实边界：若某加载器只重写了 loadClass 而资源搜索不同源，探测结果可能与旧实现不同 ——
     *  届时只会**更保守**（判不可见 ⇒ 跳过调用点替换），不会造成 NoClassDefFoundError。 */
    private boolean hookVisible(ClassLoader loader) {
        if (loader == null) {
            return false; // bootstrap 域：看不到（保守跳过；真实游戏里引导层类命中前缀的概率≈0）
        }
        try {
            Boolean c = HOOK_VISIBLE_CACHE.get(loader);
            if (c != null) {
                return c.booleanValue();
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
            HOOK_VISIBLE_CACHE.put(loader, Boolean.valueOf(ok));
        } catch (Throwable ignored) {
            AgentLog.count("silent:BaneTransformer");
        }
        return ok;
    }

    /** 【修271】取我方 mod jar 里的原始字节（className 斜杠格式）：被任何 transformer 改坏时用它覆盖回去。
     *  失败返回 null（诚实边界：拿不到就放行原字节，不伪造）。 */
    private static byte[] fetchOurJarBytes(ClassLoader loader, String className) {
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
    private static byte[] sealOrphanGenerated(String className, byte[] data) {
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
    private static String sniffClassName(byte[] b) {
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

    private static int u2(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    /** 第31轮修46：从 class 字节里解析**直接父类**名（内部斜杠格式）；失败返回 null。 */
    private static String superClassName(byte[] b) {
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
    private static String codeSourceText(java.security.ProtectionDomain pd) {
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
    private static boolean isLibraryPackage(String dotLower) {
        return dotLower.startsWith("java.") || dotLower.startsWith("javax.") || dotLower.startsWith("jdk.")
                || dotLower.startsWith("sun.") || dotLower.startsWith("com.sun.")
                || dotLower.startsWith("com.google.") || dotLower.startsWith("io.netty.")
                || dotLower.startsWith("it.unimi.") || dotLower.startsWith("org.objectweb.")
                || dotLower.startsWith("org.apache.") || dotLower.startsWith("com.mojang.")
                || dotLower.startsWith("org.spongepowered.") || dotLower.startsWith("cpw.")
                || dotLower.startsWith("mio.") || dotLower.startsWith("kotlin.")
                || dotLower.startsWith("net.minecraftforge.") || dotLower.startsWith("com.terminalbane.");
    }

    /** 第31轮修46：这个名字是不是“**容器**”（结构性判据用）。
     * <p>收紧版：必须落在 JDK / fastutil 容器包下，**且类名以容器后缀结尾**
     * （Map / Set / List / Collection / Queue / Deque）——
     * 否则 `java/util/TimerTask` 之类的非容器也会被误判。
     */
    /** 【第32轮修234】已识别的“伪仪器”类（点号小写）。 */
    private static final java.util.Set<String> PSEUDO_INSTR =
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

    private static boolean isJavaContainerName(String slashName) {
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
    private static void techCount(String kind, String dot) {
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