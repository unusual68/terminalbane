package com.terminalbane.core;

import net.minecraftforge.fml.loading.FMLPaths;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;

/**
 * 「元设定权柄」运行时配置（第31轮修9 · **去针对化** 之后）。
 * <p>
 * 原则：**只保留「通用」开关** ——
 * <ul>
 *   <li><b>硬实力 / 剑</b>：一刀必杀、无穷湮灭、闪电、吸血、攻距 / 移速、不死必杀、零冷却、金身…</li>
 *   <li><b>通用代码对抗</b>（不看 mod 名字，只看行为 / 来源）：字节码防御、表 / 总线写回、防踢、防清包、
 *       规则 / 属性守护、看门狗、危险技术审计、客户端对象守护、第三方线程拦截、类加载器守护；</li>
 *   <li><b>接管系统</b>：法则（时间 / 天气 / 刷怪 / 拾取）、世界（死亡保护 / 区块护航 / 掉落物永生）、
 *       神剑（附魔 / 耐久 / 光环）。</li>
 * </ul>
 * 历史版本里的「对手名单 / 实体拦截 / 封印持久化 / 限力模式 / 危险物品扫描」等**针对性开关已全部删除**。
 */
public final class BaneConfig {

    // ------------------------------------------------------------------ 代码对抗（通用）
    /** 「代码对抗」总开关（默认开）：通用底层攻防，**不针对任何 mod**（只看来源 / 行为）。 */

    /**
     * 【车45CS ·修570】★逃生闸★（默认 <b>false</b>：不留后门）。
     * <p>{@code true} ⇒ 文件里写的 {@code false} **一律采信**。
     * 【接手轮 · 2026-10-16】令牌机制已**整体删除**（它本来就是空壳：令牌与键同在一个文件里，
     * 谁都能照抄；且三条分支最终都返回文件值）⇒ 这里不再引用 checkGuardToken。
     * 历史原因（保留备查）：令牌只在 **±10 分钟**内有效 ⇒ 离线/隔一会儿改配置，9 个关键守卫键必然被判
     * “未知来源降级”而**保留 true**，实机症状就是“开关怎么改都不生效”（45CB 的“关总闸”就是这么白关的）。
     * 现读 ⇒ {@link #save()} 不写它 ⇒ **每次启动配置重写都会把它冲掉**
     *（实测：手动加在文件末尾的 `true=true` 在下一局消失）。
     * 现在它是真字段：load 先读、save 会写 ⇒ 改一次就**长期生效**。
     */

    /** 【车45CF ·修565】★客户端钩子总闸（诊断/最小影响用）★：false ⇒ 客户端**对抗类**钩子一律早退
     *  （对第三方的渲染写回 / HUD / 输入 / 提示）。
     *  <p>【接手轮 · 2026-10-15】**不含我方内容注册**：剑的模型 loader 与自家着色器
     *  （{@code BaneCosmicSetup}）**不再**受本闸管辖 —— 那两项是"我方物品怎么显示"，不是对抗手段，
     *  被本闸连坐的实测后果是剑变成空模型（{@code Model loader 'terminalbane:bane_cosmic' not found}）。
     *  视觉层另有自己的开关：{@code fancySword} / {@code shaderLazyLoad} / {@code swordLightning}。
     *  闸门见 {@code tools/smoke-mod.py} 的 S21b（防这条边界被改回去）。 */
    public static boolean clientHooks = true;
    /** 【2026-10-21 · CR72】**配置版本**：0/缺失 = 旧配置；2 = 当前（安全默认/迁移已完成）。 */
    public static final int CURRENT_CONFIG_VERSION = 2;
    public static int configVersion = CURRENT_CONFIG_VERSION;
    /** 上次 load 时的迁移说明（给启动日志/界面看；空 = 没迁移）。 */
    private static volatile String lastMigrationNote = "";

    public static String lastMigrationNote() {
        return lastMigrationNote;
    }

    /** 取一次就清空：进世界只提示一次，不在每次重进时刷屏。 */
    public static String consumeMigrationNote() {
        String n = lastMigrationNote;
        lastMigrationNote = "";
        return n;
    }

    /** 【第32轮修242 a6】第三方渲染回调审计（枚举总线监听表，点名"假模型可藏在这里"的第三方渲染监听）。 */
    public static boolean renderAudit = true;
    /** 【第32轮修242 a6】一键禁用：审计到第三方渲染回调直接 unregister（默认关——先审计看名单再开）。 */
    public static boolean renderAuditKill = false;
    /** 字节码防御总开关（线程拦截 / 类加载器守护 / 看门狗 / 危险技术审计）。 */
    public static boolean bytecodeGuardEnabled = true;
    /** 第三方线程拦截：调用栈里出现「第三方」帧的线程（不在安全名单）→ 打断。
     *  第31轮修16：**默认改为 false** —— 它会把启动器/框架的基础设施线程（cacio 的显示·输入事件泵、
     *  authlib-injector 的本地认证代理、FML 的配置监听）当成"第三方"打断，表现为**动不了 / 认证超时**。 */
    public static boolean threadIntercept = false;
    /** 类加载器守护：Server / Render / main 线程的 contextClassLoader 被换成第三方 → 写回。 */
    public static boolean tcclGuard = true;
    /** 看门狗：主逻辑长时间无心跳（疑似死循环）→ 报警 + 写线程快照。 */
    public static boolean watchdog = true;
    /** 【车45BJ ·修554】防线自证日志（修262）——30 秒对账的【变】行与 10 分钟摘要是否落盘。
     *  关掉只停“正常播报”，**探针冻结告警仍会打**（那是关键事件）。 */
    public static boolean guardPulseReport = true;
    /** 危险技术审计：扫 JNA / ASM / Javassist / Unsafe / Mixin 痕迹并记录**来源**。 */
    public static boolean techScan = true;
    /** 客户端核心对象守护：本地玩家 / 世界 / 字体对象被第三方掉包 → 写回。 */
    public static boolean clientObjectGuard = true;
    /** 【第32轮修195】“自定义体系”破防：处决 / 压制时清目标的自定义无敌墙（int/long 名含 invulnerab/invincib）与自定义血量（ssSetHealth→0）。 */
    public static boolean breakCustomDefense = true;
    /** 【第32轮修202】凋零音效静音：把混沌凋灵借用的原版“凋零”声音周期性静音（客户端）。 */
    public static boolean muteWitherSounds = true;
    /** 【第32轮修204】通用复活锁：同 UUID 被清掉后又在 5 分钟内回来 → 自动升级为“复活型”（隔离+类型清场）。 */
    public static boolean respawnLock = true;
    /** 【第32轮修214】存档哨兵：拦"从存档 / NBT 重生"的目标（EntityType.loadEntityRecursive 出口）。 */
    public static boolean storeSentinel = true;
    /** 【第32轮修214】隔离档案落盘：重启 / 崩后不清空隔离期与类型清场。 */
    public static boolean storePersist = true;
    /** 【第32轮修214】放行前复核（观察窗）：隔离期满但最近 60 秒还见过它 → 续隔离（不算真放行）。 */
    public static boolean storeObserve = true;
    /** 【第32轮修216】承载物保活源定位：反复把目标重建回来的"非实体承载物"（物品 tick / capability / 调度器）→ 定位并落盘。 */
    public static boolean lifeSourceTrace = true;
    /** 【第32轮修217】空转期巡查：隔离名单还在时，不等它冒头也每 5 秒低强度扫一遍（治"隐忍型"）。 */
    public static boolean idlePatrol = true;
    /** 【第32轮修218】引用面清尾：清场时顺带清掉藏在 ThreadLocal 里的目标引用。 */
    public static boolean refSweep = true;
    /** 【第32轮修218】资源哨兵：tick 连续超时（≥2 秒 ×3）→ 自动降级重手段（保命优先于清场）。 */
    public static boolean resourceSentry = true;
    /** 【第32轮修219】原生层拦截：第三方 System.load(可写目录的 .so) → 拒绝（配 HookBridge.tbLoad）。 */
    public static boolean nativeDeny = true;
    /** 【第32轮修291 · 取长补短】②字段隔离：关键开关守护（默认只告警，见 FieldIsolation）。 */
    public static boolean fieldIsolation = true;
    /** 【第32轮修291】字段隔离：是否把被外部改动的关键开关**回写**成基线（默认关，避免误伤 K 菜单操作）。 */
    public static boolean fieldIsolationRewrite = true;
    /**
     * 【CR88a · 底层手段 A6】多路对账：对登记过的目标，同时用 getter / 字段直读 / 同步层三条路径读血量，
     * 不一致就记账。<b>对账路径只读、不改字节码</b>；没有登记目标时零开销。默认开。
     * 注意：若 {@link #readTrap} 同时为 true，A5 读陷阱会在“字段背离”后短暂写试探值并回填——
     * 那一段不是零写入，见 {@link HealthFieldProbe#probeSource} 的副作用边界。
     */
    public static boolean fieldReconcile = true;
    /**
     * 【CR88b · 底层手段 A5】读陷阱定位：A6 发现"API 与所有字段都不一致"时，用
     * "写试探值 → 读 getter 是否跟随 → 立即回填"定位 {@code getHealth()} 真正读取的字段/同步槽。
     * <b>只在背离时触发，且每个目标只探一次</b>；每个试探写后尝试回填并读回核对，回填失败计入
     * {@code TRAP_RESTORE_FAIL}；只探非 final 的数字字段并跳过时间/坐标类字段。默认开（观测写）。
     */
    public static boolean readTrap = true;
    /** 【CR88d · K5】事件取消镜像：只读记录关键事件被取消（不取消、不改事件）。默认开。 */
    public static boolean eventCancelAudit = true;
    /** 【CR88d · K6】datapack tag 哨兵：启动后只读扫描 replace:true + bypasses_* 的可疑 tags。默认开。 */
    public static boolean tagSentinel = true;
    /** 【CR88d · K7】Capability 审计：只读记录实体/物品上挂载的 capability。默认开。 */
    public static boolean capabilityAudit = true;
    /** 【CR88d · A10】引用身份校验扩展：只读比对玩家背包列表与同步数据 map 的对象身份。默认开。 */
    public static boolean identityAudit = true;
    /** 【CR88f · B6】关键入口探针：记录谁在调处决/接管/清场/对账登记（Java 层等价物，不插字节码）。默认开。 */
    public static boolean entryProbe = true;
    /** 【修299】默认改为 **true**：K 菜单豁免（菜单开着期间不回写、关闭即重基线）已消除误伤，
     *  因此回写可以安全默认打开——关键开关被外部改动会被当场写回（而不是只告警）。 */
    /** 【第32轮修291 · 取长补短】⑥世界覆盖渲染：帧末自绘覆盖层（状态条自证）。 */
    /** 【修303】在案类型的**实体渲染器哑火**（EntityRenderer 层：把在案类型的渲染器换成空渲染器 ⇒ 模型不画；出案自动还原）。 */
    public static boolean rendererMute = true;
    public static boolean swapOverlay = true;
    /** 【第32轮修291 · 取长补短】⑨超强制渲染：渲染层强制覆盖「假死死亡界面」。 */
    public static boolean superForceRender = true;
    /** 防踢 / 防断：**第三方**发起的踢出 / 断开 → 取消。 */
    public static boolean kickGuard = true;
    /** 防清包：**第三方**发起的清空背包 → 取消（背包被掉包时自动还原）。 */
    public static boolean invGuard = true;
    /** 表写回：tick 表 / 实体索引表被换掉 → 自动写回。 */
    public static boolean fixWorldTables = true;
    /** 总线写回：事件总线被换成假总线 → 写回真总线。 */
    public static boolean blockBusSwap = true;
    /** 游戏规则守护：关键 gamerule 被改 → 写回。 */
    public static boolean gameruleGuard = true;
    /** 属性守护：玩家基础属性（移速 / 攻击 / 血上限 / 攻速 / 护甲 / 攻距…）被改 → 写回。 */
    public static boolean attrGuard = true;
    /** 传送守护：第三方发起的「玩家传送」→ 取消（防被拉走 / 拉进虚空）。 */
    public static boolean teleportGuard = true;
    /** 方块保护：第三方（无玩家实体参与）的方块破坏 → 取消（防拆家；装了机械 mod 请自行关闭）。 */
    public static boolean blockGuard = true;
    /** 反注入（字节码还原）：agent 侧缓存「基准字节码」，被注入/重定义时还原。 */
    public static boolean restoreClasses = true;
    /** 类指针守护：关键对象（玩家/世界）的类被换（类指针劫持）→ 告警 + 记录。 */
    public static boolean klassGuard = true;
    /**
     * 【修412】类指针**还原**：把被换成第三方子类的关键对象，类指针改回原版类（默认开）。
     *
     * <p>四道安全闸（详见 KlassGuard#checkStrict）：①仅第三方类 ②仅“原版类的子类” ③仅 6 处客户端指针
     * ④同一位置最多 3 次（防拉锯）。关掉它则只告警不还原。
     */
    public static boolean klassGuardRestore = true;
    /** 字段回溯：玩家经验 / 等级被清零 → 回滚到快照。 */
    public static boolean fieldRollback = true;
    /** 实体列表守护：世界的实体管理器 / tick 表字段被换 → 写回。 */
    public static boolean entityListGuard = true;
    /** 坐标守护：同维度异常大位移（第三方拉人）→ 拉回原位。 */
    public static boolean positionGuard = true;
    /** 靶向·其他实体：范围斩同时清除铠甲架 / 画 / 矿车 / 船等非生物实体。 */
    public static boolean attackOtherEntities = true;
    /** 靶向·经验球：右键顺手清除经验球。 */
    public static boolean clearOrbs = true;
    /** 靶向·方块实体：右键清除周围「第三方方块实体」所在的方块。 */
    public static boolean attackBlockEntities = true;
    /** 靶向·粒子：屏蔽全部粒子（客户端；默认关）。 */
    public static boolean blockParticles = false;
    /** 佩剑守护：背包里的剑被第三方清除 → 重建。 */
    public static boolean swordGuard = true;
    /** 数据包守护：拦「强制传送」包（客户端；防被服务端 / 对手拉走）。 */
    public static boolean packetGuard = true;
    /** 靶向·代码根除：清除「非原版」实体（类名非 net.minecraft 的实体）。 */
    public static boolean purgeForeignEntities = true;
    /** 靶向·代码根除：摧毁「非原版」方块（类名非 net.minecraft 的方块，半径 ≤8）。 */
    public static boolean purgeForeignBlocks = true;
    /** 持剑领域：持剑时每 2 秒自动净化周围 16 格的 mod 实体 / 方块实体（默认关）。 */
    public static boolean fieldPurge = false;
    /** 【第31轮修12】槽位级背包回溯：某槽被第三方物品顶替（三条铁证齐）→ 写回原物品（默认开）。 */
    public static boolean slotRollback = true;
    /** 【第31轮修14】虚空出生平台守护：接管原版 void_start_platform（修坐标溢出） + 平台缺失时兜底补齐（默认开）。 */
    /** 【修275】虚空放行：持剑玩家跳虚空 = 主动下坠——四层救援/免死全部让路（可跳下虚空）。 */
    public static boolean voidDescent = true;
    /** 【修275】击杀播报：被剑消灭的生物在聊天栏公告（随机概念级裁决词）。 */
    public static boolean killNotify = true;
    public static boolean voidPlatformFix = true;
    /** 【第31轮修14】虚空出生平台半径（格；原版 16 → 33×33。世界生成期最多按 24 用，更大靠加载后兜底）。 */
    public static int voidPlatformRadius = 16;
    /** 【修459 总档位】力度总闸门：0=观测 1=常规(默认) 2=强硬 3=锁死（关键防线地板只升不降）。
     *  学「回响物语2.0.0」的八开关体系：**只提高、不降低**，不碰你手动关掉的普通功能开关。
     *  <p>【2026-10-21 · 默认档】默认从 2 降到 1，并把地板默认关掉；要极限请显式选「极限档」。 */
    public static int counterLevel = 1;
    /** 【第31轮修19】「移动体检」诊断：每秒打一行 客户端/服务端 状态（定位"动不了"用；默认开，查完可关）。 */
    public static boolean moveDiag = true;
    /** 【第31轮修22】虚空救援：超平坦/虚空世界里「半空卡死 4 秒」或「掉出平台」→ 自动拉回平台面。 */
    public static boolean voidRescue = true;
    /** 【第31轮修23】位置追踪器：谁在改客户端玩家的坐标（打调用栈；自带上限，不刷屏）。 */
    public static boolean posTrace = true;
    /** 【第31轮修25】客户端玩家包围盒自愈：发现"零尺寸包围盒"就重建（零尺寸会让 collide() 吃掉位移）。 */
    public static boolean fixPlayerBox = true;
    /** 【第31轮修26】客户端位置补写：游戏自身没推进位置（位移≈0 但速度明显）时，用 final 的 setPosRaw 自己推进。 */
    public static boolean fixPlayerPos = true;

    // ------------------------------------------------------------------ 硬实力（剑）
    /** 无穷湮灭：处决一个目标后，自动波及半径内的其他敌人。 */
    public static boolean chainKill = true;
    /** 无穷湮灭半径（格）。 */
    public static double chainRange = 4.0D;
    /** 斩杀闪电：手动处决时目标位置出现（纯视觉、不引燃）闪电。 */
    public static boolean slayLightning = true;
    /** 【修310】击杀闪电降量①：概率（0-100，默认 35 ⇒ 约三分之一的击杀才劈；100=每次都劈）。 */
    public static int slayLightningPercent = 35;
    /** 【修310】击杀闪电降量②：全局时间节流（毫秒，默认 1200 ⇒ 连杀时最多 1.2 秒一道）。 */
    public static int slayLightningMinMs = 1200;
    /** 【修447】击杀闪电照「永爱之刃」形态：每次击杀都劈 + 多道彩虹环绕（忽略概率/节流/去重）。 */
    public static boolean slayLightningLikeForever = true;
    /** 【修447】「永爱形态」的道数（环绕目标，默认 3，间隔 120°）。 */
    public static int slayLightningBurstCount = 1;
    /** 【修449】击杀闪电是否“都劈在同一个点”（默认 true＝照永爱实测形态；false＝环绕散开）。 */
    public static boolean slayLightningSamePoint = true;
    /** 【修447】击杀后「类型按住」时长（毫秒，默认 30 分钟 ⇒ 复活型目标本局内回不来）。 */
    /** 【审查 P0-1】**收尾类型连坐总开关**（默认 false）。
     *  关掉时：`KillFinish` 只清同 UUID 的重复幽灵，不做"全维度同 class 摘除"，也不写类型档案。
     *  打开时：仍受 `StoreSentinel` 的原版闸（`typeConsecrate` + 非 net.minecraft）约束。 */
    public static boolean killFinishTypeSweep = false;

    /** 【兼容补丁】**omnimobs 同步数据 accessor 兼容层**（默认 **关**）。
     *  实测"替它分配 accessor"会撞 id（`Duplicate id value for 15`）⇒ 主修复改为
     *  **agent 侧把那 4 个 handler 封成空方法**（见 agent 的 `omnimobsHandlerSeal`）。
     *  本开关保留作实验用途：开 = commonSetup 里尝试补建（可能撞 id，慎用）。 */
    public static boolean omnimobsCompat = false;

    public static long killFinishHoldMs = 1800000L;
    /** 友军保护：自动斩杀（范围斩 / 连锁 / 清扫）跳过动物、村民、傀儡、水生 / 环境生物、已驯服宠物与命名生物。 */
    public static boolean safeSlay = true;
    /** 击杀回满血：每处决一个目标，攻击者立刻回满生命。 */
    public static boolean lifesteal = true;
    /** 攻击距离加成（格；0=关）。 */
    public static double reachBonus = 2.0D;
    /** 移动速度加成（+x%；0=关）。 */
    public static double speedBonus = 0.25D;
    /** 范围斩 / 清扫单次上限（默认 64；极限档显式拉到 256）。 */
    public static int sweepLimit = 64;
    /** 不死必杀：被处决但没死透的目标 → 每 0.4 秒补刀一次、最多 8 次，直到真正从实体表消失。 */
    /** 攻击零冷却：持剑时攻击蓄力始终满格（刀刀满伤害）。 */
    public static boolean zeroCooldown = true;
    /** 类型追猎（复活压制）：被处决过的实体类型，60 秒内在处置点附近出现的新个体 → 直接拦截。 */
    public static boolean typeHunt = true;
    /** 类型追猎半径（格）。 */
    public static double typeHuntRadius = 64.0D;
    /** 碰剑者死：金身挡下伤害时，反杀攻击者（非玩家生物）。 */
    public static boolean reflectSlay = true;
    /** 免饥饿：持剑时饥饿值恒满。 */
    public static boolean hungerFree = true;

    // ------------------------------------------------------------------ 接管：法则
    /** 时间停滞：daylightCycle=false（关掉恢复）。 */
    public static boolean lockTime = false;
    /** 天气锁晴：停止天气循环 + 清当前雨 / 雷暴。 */
    public static boolean lockWeather = false;
    /** 禁止刷怪：doMobSpawning=false。 */
    public static boolean noMobSpawn = false;
    // ===== 第31轮修32 / 【接手轮 2026-10-16 补回真开关】：可配置的「MC 系统」（gamerule 级）=====
    //  历史坑：这些键名在配置文件里**一直存在**（用户文件里就有），但字段曾被删过 ⇒
    //  WorldLaws.applySystemRules 里九个 sysRule 全传 `on=false` ⇒ 整块是**死代码**（界面也点不动、
    //  配置反向覆盖还会把它们列为「孤儿键」）。这里按用户决策**补回真字段**：
    //   · 九个"改造类"默认 false = 与"此前全关"的现状一致（打开才动手）；
    //   · sysAllowSpawn 默认 **true** —— 它对应的是原来**无条件执行**的那一步「强制允许刷怪」，
    //     默认 true 才能保持既有行为不变（关掉它 = 不再强制，交还给世界原本的规则）。
    /** 死亡不掉落（keepInventory=true）。 */
    public static boolean sysKeepInventory = false;
    /** 生物不破坏地形（mobGriefing=false）。 */
    public static boolean sysNoMobGriefing = false;
    /** **允许刷怪**：强制 doMobSpawning=true（noMobSpawn 优先）。默认 true。 */
    public static boolean sysAllowSpawn = true;
    /** 关闭摔落伤害（fallDamage=false）。 */
    public static boolean sysNoFallDamage = false;
    /** 关闭自然回血（naturalRegeneration=false）。 */
    public static boolean sysNoRegen = false;
    /** 关闭火蔓延（doFireTick=false）。 */
    public static boolean sysNoFireTick = false;
    /** 关闭幻翼（doInsomnia=false）。 */
    public static boolean sysNoInsomnia = false;
    /** 立即重生（doImmediateRespawn=true）。 */
    public static boolean sysImmediateRespawn = false;
    /** 生物不掉落（doMobLoot=false）。 */
    public static boolean sysNoMobLoot = false;
    /** 藤蔓不蔓延（doVinesSpread=false）。 */
    public static boolean sysNoVinesSpread = false;
    /** 拾取光环：持剑时自动吸收周围 8 格掉落物。 */
    public static boolean haloPickup = false;
    // ------------------------------------------------------------------ 第31轮修32：表现
    /** 命中粒子效果（默认关：用户要求「剑击中不再有粒子效果」）。 */
    public static boolean hitParticles = false;
    /** 【第31轮修34】暴击粒子（**保留**：用户要求「只保留暴击粒子」）。 */
    public static boolean critParticles = true;
    /** 【第31轮修35】斩杀闪电配色（OFF = 原版白闪电；其余为主题色）。
     *  <p>用户反馈"彩色闪电是指颜色"（功能没坏、颜色不对）⇒ 改成可选，默认 {@link LightningColor#CYAN_VIOLET}
     *  （青→紫→品红，最像"魔法闪电"，不含红/绿/黄）。 */
    public enum LightningColor {
        OFF, CYAN_VIOLET, VIOLET, BLUE, GOLD, RED, RAINBOW
    }

    public static LightningColor lightningColor = LightningColor.CYAN_VIOLET;
    /** 【第31轮修34】**假玩家也打**：目标若是 Player 但**不是真玩家**（没有连接 / 不在玩家列表）→ 当普通怪物处理。 */
    public static boolean attackFakePlayers = true;
    // ------------------------------------------------------------------ 第31轮修33：通用压制/反击
    /** **通用压制击杀**：被处决却没死透的实体 → 压制期内持续按"阶梯"处理（不认名字，只认 UUID）。 */
    public static boolean suppressKill = true;
    /** 压制期秒数（超时自动放行）。 */
    public static int suppressSeconds = 12;
    /** 【车45AV · 修543】**拆线程开关**（默认关）：开＝旧行为（每 10 秒扫线程名含 ssthread/supersteve 的线程并 interrupt）；关＝**只记账不打断**（去掉对手线程反复重建的 churn）。 */
    public static boolean threadChop = false;
    /** 【车45AV · 修544】**强制生成通道**（默认关）：开＝右键手持「蛋」绕过 use 链直连服务端 `addFreshEntity`（修487 车24 的调试通道，现按用户要求停用）。 */
    public static boolean forceSpawnRescue = false;

    /**
     * 【第31轮修56】**压制到"真的消失"为止**（默认开）。
     * <p>原来压制期是固定秒数（{@link #suppressSeconds}），到点就放手 —— 实测对手会在放手后又冒出来。
     * 开了本项：压制期"过期"后不放手，而是**每轮续 3 秒**，直到连续 3 秒完全看不到它
     * （= 真消失）才报"压制成功"并放行；上限 10 分钟（防止永久锁死名单）。
     */
    public static boolean suppressUntilGone = true;
    /** **反击阶梯**：谁对我造成过伤害 → 也进压制名单（谁打我我打谁）。 */
    public static boolean retaliateLadder = true;
    /**
     * 【第32轮修83/84】**类型连坐**（默认开）：专治"越打越多 / 怎么都杀不死"的那种类型。
     * <p>判据依然客观：**这个类型是我们亲手处决过、且反复复活/复制的**（不认名字、不认 mod、无名单）。
     * <p>命中后：该类型进入"类型清场"——全维度全灭 + 「加入世界」直接拒绝 + 每 tick 清理，
     * 5 分钟内持续有效（每次命中自动续期）；60 秒内被清 8 次仍在刷 ⇒ 立刻连坐（不必等阶梯爬到 L5）。
     */
    public static boolean typeConsecrate = true;
    /** 【车45FE-E · 修622】类型“自动连坐”总闸（关 ⇒ 只有手动点名才会进类型清场）。 */
    public static boolean typeAutoBan = true;

    // 【接手轮 · 2026-10-17】反幻想境界两条破法（README_mod.md:102-107 写明、代码却缺失的部分）：
    //   他们的代理容器**覆盖了 remove/clear** ⇒ 调 remove 等于没调，只能"整体换容器"；
    //   他们的守护线程每 50ms 把实体重建回来 ⇒ 必须**先关开关再动表**。
    /** 反境界·总开关（关 ⇒ 两条破法都不做，回到 2026-10-17 之前的行为）。 */
    public static boolean boundaryPurge = true;
    /** 破法①：把对手代理容器整体换成裸容器，并在复制时剔除目标。
     *  【审查 P0-1 · 2026-10-17】**默认关闭**：实机反编译证据表明换掉 byId/byUuid/knownUuids/ChunkMap/tick 表后，
     *  对手每 tick 的 `restoreProxy` 会把这些表重建成"**只含八云紫**" ⇒ 同维度其它实体从分区/查找表消失、
     *  停止 tick、存档后永久丢失（数据丢失级）。重写为"旁路删 + 仅定向换 section"之前不要打开。 */
    public static boolean boundarySwapContainers = false;
    /** 破法③：把它们守护线程管理的 4 个静态开关置 false + interrupt 线程。 */
    public static boolean boundaryGuardianOff = true;
    /** 破法③b：清空 YukariList.YUKARI_BACKUP（复活备份表）。 */
    public static boolean boundaryClearBackup = true;

    /** 【审查 P0-2】**客户端副本除名**（默认关）：对手 `EntityMixin` 无条件 cancel
     *  `setRemoved/discard/remove/onRemovedFromWorld` ⇒ 走这些 API 是**空操作**（还会让自证造假）。
     *  重写为"直删客户端 EntityLookup/section 并验证后计数"之前不要打开。 */
    public static boolean boundaryClientPurge = false;
    /** 【修622】类型清场时长（秒，5~1800；旧版是 5 分钟 + 命中续期）。 */
    public static int typeSweepSeconds = 90;
    /** 【修622】是否允许把**原版**类型拉进类型清场（默认关：原版生物永不被自动禁生成）。 */
    /** 【修623】是否允许“封印原版类型”（默认 false：原版普通生物不被生成封印拦住）。 */
    /** 【车45FE-F · 修623】追踪/分区对齐器：把“在世界上但没被追踪”的实体重新接上追踪与分区。 */
    public static boolean trackHeal = true;
    /** 【车45FE-G · 修624】冻结即打断：客户端停摆时对“多证据第三方线程”`interrupt()`（默认开）。 */
    public static boolean freezeChop = true;
    /** 【修625】掉落物/经验“亲取”兜底（不依赖分区扫描；默认开）。 */
    public static boolean pickupHeal = true;
    /**
     * 【第32轮修85】**语义击杀**（学 Secret 的 coremod 手段）：被我们**亲手处决过**（或类型被连坐）的实体，
     * 在 {@code getHealth()=0 / isAlive()=false / isDeadOrDying()=true} 上统一汇报"已死"——
     * 原版 AI、渲染、以及对手自己的"保护 / 复活"逻辑都会认为它死了。
     * <p>只对"我们亲手处置过"的生效（客观判据），玩家绝不受影响；我们自己读写目标时自动放行。
     */
    public static boolean semanticKill = true;
    /**
     * 【第32轮修89】**命令解锁**（默认开）：第三方 mod 有可能在你敲命令时把命令整个取消
     * （实测：pig2mod 在"服务器负载重 / 命令来自其它模组"时会 {@code setCanceled(true)}，
     * {@code /say} 等会直接"没反应"）。开着：我们在**最低优先级**再查一次，把被取消的命令恢复。
     */
    /**
     * 【第32轮修90】**顽固清扫**（默认开）：被处决/被连坐的目标，除常规手段外再做三件事：
     * ①把"数值等于旧血量"的字段改写 0（血藏在自己字段里也改）②它自己类的 boolean 旗标全置 false
     * ③把它从自己类的静态存活名单里摘掉。学 ArcaneVortex 的 Traversal/SetAllBooleanField/Pig2Remover 组合拳；
     * 只扫 mod 自己的类层级（不动原版字段），玩家永远跳过。
     */
    public static boolean stubbornScrub = true;

    // ------------------------------------------------------------------ 接管：世界
    /** 死亡保护：死后物品 / 经验不掉（keepInventory 强制；关掉恢复原值）。 */
    public static boolean noDeathPenalty = true;
    /** 区块护航：玩家周围 3×3 区块定期保活（世界更新不掉线）。 */
    public static boolean chunkHeartbeat = true;
    /** 掉落物永生：掉落物不再随时间消失（age 归零）。 */

    // ------------------------------------------------------------------ 接管：神剑
    /** 满配附魔：剑自动补满附魔（9 种 10 级）。 */
    public static boolean swordEnchants = false; // 【第31轮修77】默认关：附魔光效会挡住剑身星空
    /** 【P3 · 2026-10-20】剑的“面板基础伤害加成”（原写死 999）。
     *  <p>【2026-10-21 · 默认档】默认 20：明显强于原版剑，但不再一刀 999；极限档显式给 999。 */
    public static double swordTierDamage = 20.0D;
    /**
     * 【第32轮修83】**剑可以被附魔**：关掉「满配附魔」时**不再清掉**玩家自己附的魔（默认 true）。
     * <p>修77 为了不被 glint 挡住星空，把剑上的附魔一并清掉了 —— 那会导致「附魔台上附了魔，一进背包就没了」。
     * 现在：附魔一律保留（照常生效），只是**默认不显示 glint**（见 {@link #swordGlint}）。
     */
    public static boolean swordKeepEnchants = true;
    /** 【第32轮修83】附魔光效（glint）：默认 **false** —— 光效会盖在剑身星空上（用户此前反馈「星空被挡住」）。 */
    public static boolean swordGlint = false;
    /** 永不磨损：剑的耐久始终满。 */
    public static boolean unbreakableSword = true;
    /** 【第32轮修101】剑·底层重定义：剑 = 全能工具（∞挖掘速度 + 一切方块都是"正确工具"⇒都可挖掉）。学「永爱之刃2.2」。 */
    public static boolean swordOmniTool = true;
    /** 【第32轮修101】剑·自我本源：掉出去的剑不销毁（防爆/防火/防仙人掌；加入世界即免疫 + 每 2 秒维护）。学「永爱之刃2.2」的物品永存。 */
    public static boolean swordDropGuard = true;
    /** 【第32轮修101】剑·因果断绝：持剑时把附近射来的箭/投掷物原路弹回（算你的）。学「永爱之刃2.2」的 ArrowReflector。 */
    public static boolean swordArrowReflect = true;
    /** 【第32轮修102】剑·锁定目标：持剑 + 潜行时自动锁定 12 格内最近敌人并把视角平滑拧过去。学「永爱之刃2.2」的 LockOnManager。 */
    public static boolean swordLockOn = true;
    /** 【第32轮修102】剑·跳跃无敌帧：跳跃后 10 tick 内免伤（受击事件层取消）。学「永爱之刃2.2」的 Untouchable。 */
    public static boolean swordJumpGuard = true;
    /** 【第32轮修102】剑·处决必掉：处决「写 0 血仍读回 > 0」的架空目标时，手动补跑一遍掉落表 + 经验（专治「死了不掉东西」）。学「永爱之刃2.2」的 forceDropLoot。 */
    public static boolean swordForceDrop = true;
    /** 【第32轮修104】剑·光束轨迹：处决命中时从玩家到目标画一道粒子光束 + 命中环（学「超现实幻想」的群星·终途；纯表现，自动节流）。 */
    public static boolean swordBeamFx = true;
    /** 【第32轮修104】剑·掉落/经验倍率（1~5）：处决必掉补跑时按倍率抽 N 次 + 经验×N（只作用于「补跑」部分；1=关）。学「超现实幻想」的 ×5。 */
    public static int swordDropMultiplier = 1;
    /** 【第32轮修104】剑·信息归寂：用剑挖掉的方块 → 掉落直接飞进背包（学「超现实幻想」的 STARLIGHT_RE）。 */
    public static boolean swordDigPickup = true;
    /** 【第32轮修105】幽灵渲染隐藏：被处决过的目标名字若还在客户端渲染（残留/被重加），取消它的实体渲染 + 名牌（学「超现实幻想」的 RenderHideHandler）。 */
    public static boolean ghostRenderHide = true;
    /** 【车45FE · 修621】全体实体客户端副本守望（服务端侧补发）；默认开。 */
    public static boolean clientCopyWatch = true;
    /** 【第32轮修105】清自定义同步数据：处决时把目标「非原版」的 int/float 同步数据值写 0 并广播（学「超现实幻想」的 clearExternalEntityData）。 */
    public static boolean scrubCustomData = true;
    /** 【第32轮修106】剑·命中碎片：处决/命中时从目标身上炸出一圈碎片粒子（学「DiexvDream」体素剑的 Shard 碎片爆散；自动节流）。 */
    public static boolean swordShardFx = true;
    /** 【第32轮修106】剑·守卫光球：持剑时长出 3 颗光球环绕你，每 2 秒自动处决 10 格内最近的敌人（学「DiexvDream」暮光剑的 5 魔法球）。 */
    public static boolean swordGuardOrb = true;
    /** 【第32轮修107】血量哨兵：带剑时，血量被外部异常改写（≤0 但没死 / NaN / 越界）→ 立即回满 + 记账（学「DiexvDream」的防打击体系思路）。 */
    public static boolean swordBloodSentinel = true;
    /**
     * 【第32轮修114】剑 · 蓄力时序删去斩（默认开）：持剑**按住右键** = 举剑（原版格挡姿态）+ 把周围
     * 非玩家实体「停住」（tick 短路 → AI / 物理 / 全部代码停摆）；**松开** = 发动形而上否决。
     * 潜行时按住 = 同样时序删去，松开 = 含玩家的连坐处决（PVP）。关掉则恢复旧「按下即斩」。
     */
    public static boolean swordStall = true;
    /** 【第32轮修114】时序删去半径（格）：按住右键时被「停住」的范围。 */
    public static double swordStallRadius = 16.0D;
    /** 【第32轮修114】最长蓄力（秒）：按住右键最多停多久，到点自动发动。 */
    public static double swordStallSeconds = 60.0D;
    /**
     * 【第32轮修135】剑 · 时序删去格挡「防砍」（学「永爱之刃」Guard，默认开）：
     * 时序删去举剑中被**正面**攻击 → 取消伤害 + 弹刀演出（音效 / 横扫粒子 / 挥手）
     * + 把攻击者「停住」（普通 1.5 秒；衔尾裁决 3 秒）。
     */
    public static boolean swordParry = true;
    /** 【第32轮修135】格挡冻结（秒）：普通格挡把攻击者停住多久（完美 = 双倍）。 */
    public static double swordParryFreezeSeconds = 1.5D;
    /** 【第32轮修135】衔尾裁决窗口（秒）：进入时序删去后这么久内被攻击 = 衔尾裁决（双倍冻结 + 1 秒无敌）。 */
    public static double swordParryJustSeconds = 0.6D;
    /** 【第32轮修171/183】蓄力举剑（默认开）：按住右键时把剑举到身前的“格挡姿态”客户端动画；关 = 不出姿态（格挡机制本身保留）。 */
    public static boolean swordBlockAnim = true;
    /** 【第32轮修183】被击弹刀脉冲（默认关）：举剑时被正面攻击 → 剑向上猛挑一下的演出；关 = 无被击动画。 */
    public static boolean swordParryPulse = false;
    /** 【第32轮修188】剑自恢复（默认开）：剑被清/丢失（附近无掉落）→ 1 秒内补发一把。 */
    public static boolean swordRefill = true;
    /** 持剑光环：力量 / 速度 / 抗性 / 夜视 / 幸运（无粒子）。 */
    public static boolean buffAura = true;

    // ------------------------------------------------------------------ 视觉
    /** 华丽 UI 总开关（终端 · 全息风）。 */
    public static boolean fancyUi = true;
    /**
     * 【第32轮修93】**MC 原版界面风格**（默认 **true**）：控制台用原版控件皮肤——
     * 按钮/开关/滑条/页签全部回退到原版绘制（扁平灰按钮），行背景不再画圆角/霓虹/渐变，顶栏不再用玻璃面板。
     * <p>关掉它 = 回到「终端·全息」皮肤（圆角 + 青蓝描边）。
     */
    public static boolean vanillaUi = true;
    /**
     * 【2026-10-29 · 修647】**婉月皮肤**（默认 **true**）：整张控制台换成参照物那套
     * 「纯白圆角面板 + 深色文字 + 胶囊页签 + 圆角开关/滑条」，并**优先于** {@code vanillaUi}
     * （理由见 {@link com.terminalbane.client.ui.WanyueSkin} 类注释：新版本装上去就该看见新界面，
     * 不能被上一轮留下的 {@code vanillaUi=true} 悄悄挡掉）。
     * <p>关掉它 = 回到原版控件皮肤（{@code vanillaUi}）或终端·全息皮肤。
     */
    public static boolean wanyueUi = true;
    /**
     * 【修649】**婉月皮肤的文字放大档位**（0..3 ⇒ 1.00 / 1.15 / 1.30 / 1.45，默认 1）。
     *
     * <p>起因：用户 2026-10-29 截图反馈“看不清”。参照物是 PC 界面（0.66 面板 + 9px 字），
     * 照搬到 6 寸手机上字偏小。改面板比例会破坏“像不像参照物”，所以只放大字、不动几何。</p>
     *
     * <p>只影响婉月皮肤；旧皮肤的绘制不经过 {@code WanyueSkin.text}，不受它影响。</p>
     */
    public static int wanyueTextScale = 1;
    /**
     * 【第32轮修86】**流畅模式**（默认 **true**）：界面/提示卡保留静态外观，砍掉"每帧都在烧 GPU"的部分——
     * <ul>
     *   <li>提示卡：旋转背景三份 → **1 张静态小图**；双环采样 72 步/半环 → **28 步**；描边渐变换成纯色；分隔线 32 段 → 12 段；</li>
     *   <li>所有渐变换成纯色底板（{@link com.terminalbane.client.ui.RoundedRectRenderer} 内部统一退化）。</li>
     * </ul>
     * 想要满特效：把它关掉即可（回到修85 之前的画法）。
     */
    public static boolean uiSmooth = true;
    /** 剑的华丽渲染（cosmic 三层：贴图 + 辉光 + 星空）。 */
    public static boolean fancySword = true;
    /** 【2026-10-21】星空物品皮肤：3D 剑体使用 `stredgeuniverse_star.png`（绿黑星尘），关掉回原蓝色贴图。 */
    public static boolean starSwordSkin = true;
    /** 【修264 主攻】断罪补显条：HUD 快捷栏被吞槽时帧末层自绘补显（GUI 有剑/HUD 空的保底）。 */
    public static boolean hudRescue = true;
    /** 【修247】着色器懒加载：只注册当前配置真用得上的（剑层按 fancySword、剑闪电按 swordLightning、雷 shader 按 hitLightningUseType）；false=全量注册。 */
    public static boolean shaderLazyLoad = true;
    /** 【第31轮修70】剑身闪电层（仿 ArcaneVortex 的剑闪电；贴图当 mask，电弧由 core shader 算）。 */
    public static boolean swordLightning = true;
    /** 【第31轮修75】剑身“深空底”：把剑体本身画成星空（照它家 cosmic_neo 的 mask 画法）。 */
    public static boolean swordSpace = true;
    /** 【第31轮修70】鼠标悬停渲染：物品格上的旋转电弧光环 + 提示卡外圈光环。 */
    public static boolean swordHoverArc = true;
    /** 【第31轮修71】命中即劈闪电（仿 ArcaneVortex 的 FoxBlade#summonLightningBolts）。 */
    /** 【第31轮修72】提示卡背景的“星空/宇宙底纹”（仿 ArcaneVortex 的 cosmic 层；GUI 里程序化画）。 */
    public static boolean tooltipCosmic = true;
    public static boolean hitLightning = true;
    /** 【第31轮修71】每次命中召唤几道（1~8）；【第32轮修137】完全照永爱 = 每次 1 道。 */
    public static int hitLightningCount = 1;
    /** 【第31轮修71】闪电是否只做视觉（true=不造成伤害、不点火/下雨天也不引雷）。 */
    public static boolean hitLightningVisualOnly = true;
    /** 【第31轮修74】命中闪电的配色（useType）：0=主题色 1=青白 2=紫罗兰；【第32轮修138】3=动态彩虹（shader）4=金色（shader，照抄永爱 cosmic_gold）。 */
    public static int hitLightningUseType = 3;
    /**
     * 【第32轮修137】命中雷电的连闪次数（完全照抄「永爱之刃」= 30，0=原版 1~3 次）：
     * 30 次连闪约 1.8 秒爆完（每 tick 换一次形状的"狂闪"）。
     */
    public static int hitLightningFlashes = 30;

    // ------------------------------------------------------------------ 攻击 / 防御（剑本体）
    // 【CR85z · 2026-10-24】★这几个字段必须是 volatile★：
    //   写入方是**客户端线程**（K 菜单的 setter / AutoPages 反射写），读取方是**服务端线程**
    //   （tick、mixin handler、SwordSweep）。没有 volatile 就没有 happens-before ⇒
    //   "界面上拨了、服务端还是旧值"（或反过来），而这类错**不会报任何异常**。
    //   只给"服务端热路径真的会读"的这一撮加，不是给 301 个键都加（那会把每个读都变成屏障）。
    /** 左键直接处决（onLeftClickEntity → 一刀必杀）。 */
    public static volatile boolean leftClickKill = true;

    /**
     * 【CR85s · 2026-10-23】左键攻击方式（K → 攻击页可一键切换）。
     *
     * <ul>
     *   <li>{@code EXECUTE}：全链处决（拆甲 → 死卡 → 破壁 → 真伤 → 写血 → die → 移除/除名），现状；</li>
     *   <li>{@code HEALTH_ONLY}：**只改血** —— 只写血量（原版 setHealth + 行为指纹血量字段），
     *       不 die()、不除名、不拆甲、不发死亡事件。用来区分「打不死」卡在哪：
     *       ① 血压根没写进去（改血后 getHealth 仍高）② 血写进去了但目标死不了（isAlive/die 被架空）。</li>
     * </ul>
     */
    public static volatile LeftClickMode leftClickMode = LeftClickMode.EXECUTE;

    /**
     * 【CR85x3 · 2026-10-24】血量**读写接管**（单一真值源）：
     * 打开后，被「只改血·钉死」起钉的实体，其 getHealth/setHealth/heal/isAlive/isDeadOrDying
     * 全部改走 {@link HealthTakeover} 的同一张表；关闭时完全走旧路径。
     */
    public static volatile boolean healthTakeover = false;

    /**
     * 【CR86a · 2026-10-24】**一局一行**的会话摘要（写 {@code FCL/terminalbane-digest.txt}）。
     *
     * <p>为什么要有：本工程有 28 个自证类，但**没有一个回答"这一局比上一局好还是坏"**。
     * 实机证据：{@code lag-ledger.txt} 最后一条停在 10-09（tick 均 50ms / 峰 262~544ms），
     * 半个月没人看 —— 数字不被人盯就等于没有。现在每 60 秒追加一行，
     * {@code tools/verify-claims.py} / {@code tools/session-digest.py} 直接读它做 Δ。
     *
     * <p>默认 **true**：它只写一行文本（每 60 秒），不改任何游戏行为，且写盘失败只记一次。
     */
    public static volatile boolean sessionDigest = true;

    /** 左键攻击方式（见 {@link #leftClickMode}）。 */
    public enum LeftClickMode {
        /** 全链处决（现状）。 */
        EXECUTE,
        /** 只改血：写一次血，只用于观测（不 die/不除名）。 */
        HEALTH_ONLY,
        /** 只改血·钉死：每 tick（服务端 tick 末）把血钉回 0，连续 20+ tick ⇒ 走原版 deathTime 机制被移除。 */
        HEALTH_PIN
    }
    /** 【2026-10-21 · 评审 P0-2】攻击总闸：false ⇒ 左键/右键/蓄力/自瞄/连锁/死卡全部让路（原版行为）。
     *  <p>这是 {@code MetaSwitches.combat(false)} 真正落地的键；只关其中一个子键不会误伤其它路径。 */
    /** 【CR85e · 可见性】总闸一律 volatile：TAB 里切完，mixin/包闸/tick 线程下一次读就必须看见（不再是"改了半天没生效"）。 */
    public static volatile boolean combatMaster = true;

    /**
     * 【修402 · 取长补短剑】我方「全返回（All-Return）」开关。
     * <p>开关方式：**潜行（Shift）+ 左键** 在持剑时切换开/关（与 entityeraser 的 Shift+左键 同位）。
     * 开启后：普通左键命中目标 ⇒ 把该**实例**换成“所有方法空返回”的副本（{@link com.terminalbane.core.AllReturn}），
     * 不杀死、不改对手的类、绕开对手 transformer。默认关（避免误伤与意外）。
     */
    public static boolean allReturnEnabled = false;

    /** 【修402】全返回档位：1=只压 void（隐蔽） 3=所有方法（彻底）。 */
    public static int allReturnLevel = 1;
    /** 【第32轮修139】左键击中**任何实体**（含掉落物 / 经验球 / 船等原版"打不到"的目标）→ 清除 + 雷电（学「永爱之刃」左键）。 */
    public static boolean leftClickHitAny = true;
    /** 【第32轮修139】时序删去斩·净场动画：松开右键时清空全屏粒子（照抄「永爱之刃」右键松开的 attackParticle 效果）。 */
    public static boolean swordStallClearFx = true;
    /** 【第32轮修144】把剑渲染成「永爱之刃」的3D刀模型（blade.obj）；false=回退原版贴图剑。 */
    public static boolean bladeObjModel = false; // 【第32轮修186】外观回退“抄永爱之前”（true=3D刀）
    /** 【第32轮修146】右键按住（蓄力中）·永爱式全清：500 格内目标逐 tick 处决（学「永爱之刃」onUseTick）。 */
    public static boolean swordYaHoldPurge = true;
    /** 【第32轮修146】右键按住·永爱式全清的执行间隔（tick；1=每 tick，照永爱）。 */
    public static int swordYaHoldPurgeInterval = 1;
    /** 【第32轮修146】右键按住·永爱式全清的单次上限（保险阀）。 */
    public static int swordYaHoldPurgeLimit = 200;
    /** 【第32轮修146】右键按住·粒子净空（照抄「永爱之刃」按住期间每 tick clearParticles）。 */
    public static boolean swordYaHoldClearFx = true;
    /** 【第32轮修146】左键挥剑·100 格广播攻击包（照抄「永爱之刃」onEntitySwing）。 */
    public static boolean swordSwingBroadcast = true;
    /** 【P1 · 2026-10-19】挥剑广播的最大半径（格）。原实现写死 100 格且对**所有**活体发包，
     *  单机是刷屏、多人是必踢；现在只对最近的一小批目标发，并且只在单机生效。 */
    public static double swordSwingBroadcastRange = 32.0D;
    /** 【P1 · 2026-10-19】挥剑广播的单次最多目标数（保险阀；原实现无上限）。 */
    public static int swordSwingBroadcastMax = 16;
    /** 【P1 · 2026-10-19】蓄力全清的最大半径（格）。原实现写死 500 格 = 每 tick 对全维度实体做 AABB 查询，
     *  是已知“卡 tick”事故的同族风险；默认收到 32 格，需要更远时自己调大（极限档 256）。 */
    public static double swordYaHoldPurgeRadius = 32.0D;
    /** 【P1 · 2026-10-19】蓄力全清每 tick 的时间预算（ms）。到点就收手，剩下的留给下一 tick（防单 tick 卡死）。 */
    public static int swordPurgeBudgetMs = 2;
    /** 【P1 · 2026-10-19 · 对照模式】剑只当普通武器：不处决、不免疫、不免死、不补剑、不加光环。
     *  <p>用途：研究台做 A/B 对照时必须能“正常死、正常挨打”，否则任何测试都在“打不死的靶子”上做，
     *  分不清是对手扛住了还是自己不会死。默认关。 */
    public static volatile boolean labMode = false;

    // ------------------------------------------------------------------ 2026-10-19 晚 · 加强档（D1/D2）
    /** 【D1】剑契：最后一次确认“身上有剑”后，**额外**维持金身多少秒（剑被清后不再瞬间裸奔）。0=关。 */
    public static double swordPactSeconds = 20.0D;
    /** 【D1】剑契总开关：关掉即退回“只看背包里有没有剑”。 */
    public static boolean swordPact = true;
    /** 【CR85 · 取长补短】剑契·本局绑定：拿过一次剑 ⇒ 本局一直算“自己人”（HMB FunnyP 的等价物）。
     *  <p>默认开；关掉退回“最后持剑 N 秒”的旧行为。 */
    public static boolean swordPactSticky = true;
    /** 【CR85】右键点实体也走处决入口（HMB 的“任何交互都是入口”）；关掉右键只走原版交互。 */
    public static boolean swordInteractKill = true;
    /** 【CR85】收尾·硬移除：补移除包 / EntityLeaveLevelEvent / 假玩家血量包（HMB 的收尾冗余）。 */
    public static boolean killFinishHard = true;
    /** 【CR85】收尾·伪造死亡事件：只在非玩家目标上 post LivingDeathEvent（默认关：会惊动其他模组）。 */
    public static boolean killFinishEcho = false;
    /** 【D2】防御档位：0=金身（全免疫）；1=护盾池（默认，可被打穿，破盾有脆弱期）；2=不免疫（普通武器）。 */
    public static int damageMode = 1;
    /** 【D2】护盾池上限（点）。仅在 damageMode=1 生效；默认 80，极限档仍可调高。 */
    public static double shieldPoints = 80.0D;
    /** 【D2】护盾每秒回复（点/秒）。 */
    public static double shieldRegen = 12.0D;
    /** 【D2】破盾后的脆弱期（秒）：这期间金身/护盾**都不生效**，伤害按原版结算。 */
    public static double shieldBreakSeconds = 2.0D;
    /** 【D2】破盾后多久开始回盾（秒）。 */
    public static double shieldRefillSeconds = 5.0D;
    /** 【第32轮修153】剑·绝对观测（学「DiexvDream」激光技能）：持剑且 32 格内有敌 → 每 3 秒自瞄一发（粒子柱 + 处决）。 */
    public static boolean swordLaserBeam = true;
    /** 【第32轮修153】剑·公理改写（学「DiexvDream」风暴虹吸护盾）：处决充能 → 满 200 激活 10 秒（吸收 + 风暴回击 + 粒子环）。 */
    public static boolean swordStormShield = true;
    /** 【第32轮修154】攻击者账本（学 diexv AttackerKill 的记账面）：记录“谁攻击了我方玩家”（情报，供体检显示）。 */
    public static boolean attackerLedger = true;
    /** 【第32轮修154】玩家数据写守卫（学 diexv 血量劫持的反面）：第三方写“我方玩家的同步数据” → 取消 + 记账。 */
    public static volatile boolean dataWriteGuard = true;
    /** 【2026-10-21】HMB 对手攻击兼容：允许 `com.hnhn.hmb.*` 的“写玩家血量”通过（否则 HMB 剑的攻击/回血会被 dataWriteGuard 全拦，测试对手时表现为“没效果”）。 */
    public static boolean hmbAttackCompat = true;
    /** 【车45CY · 修573】同步槽类型守卫：任何写入者的值类型与槽位声明类型不符 ⇒ 拒写 + 取证；并把已写歪的槽按声明类型复位。 */
    public static boolean syncTypeGuard = true;
    /** 【车45CZ · 修574】Boss 条点名闸：服务端 ServerBossEvent#addPlayer 命中「我方已处决过的目标名」⇒ 取消 + 记账 + 重加取证。 */
    public static boolean bossBarGate = true;
    /** 【车45DE · 修577】写入者取证（观测面）：移除/槽位/包/属性/效果五个 choke point 采样「第三方写入者类#方法:行」；默认 true。 */
    public static boolean writerTrace = true;
    /** 【车45DH · 修579】客户端直发包闸·扩包型：在案类型的 同步数据/装备 包 ⇒ 客户端取消；默认 true。 */
    public static boolean clientDirectGate = true;
    /** 【车45DK · 修582】内存降载闸（LoadShed）总开关：堆≥90% 自动降载（跳重活）、<80% 恢复；默认 true。 */
    public static boolean loadShedEnabled = true;
    /** 【车45DO · 修585】反制链 AntiRecur：嫌疑板同源复发（30min 内 ≥3）⇒ 写入「建议点名」；默认 true。 */
    public static boolean antiRecur = true;
    /** 【车45DQ · 修587】P5 自证行快照对账：每 300s 采「mod 自证串＋agent 成绩单」快照，与上一份 diff（面消失/疑归零）；默认 true。 */
    /** 【车45DU · 修588】服务端收包闸（审计档）：抓进程内伪造的 Serverbound 包（6 handler）；默认 true。 */
    public static boolean serverPacketGate = true;
    /** 【车45DU · 修588】收包闸·拒：为 true 时对可取消的包 handler 直接取消（默认 false=只审计）。 */
    public static boolean serverPacketGateBlock = false;
    /** 【车45DW · 修590】跨局对账：写/读 store-last 快照＋启动对账（历史在案/ drill 比对）；默认 true。 */
    public static boolean crossSession = true;
    /** 【车45DW · 修590】出包对偶闸：抓进程内伪造的 Serverbound 包（只审计）；默认 true。 */
    public static boolean outboundGate = true;
    /** 命中暴击表现（击退 + 粒子 + 音效）。 */
    public static boolean critEffect = true;
    /** 暴击表现强度。 */
    public enum CritStrength {
        LOW, MID, HIGH
    }

    public static CritStrength critStrength = CritStrength.MID;
    /** 右键范围斩杀半径（普通目标；默认 16，极限档 64）。 */
    public static double attackRange = 16.0D;

    /**
     * 【第31轮修49】**剑自带判定**：不依赖原版命中判定。
     * <p>左键挥剑（`LivingEntity.swing`）或右键斩杀半径扫描落空时，
     * 我们自己在服务端按**视线 ±60° 圆锥 + 半径**找最近的可处决生物并直接处决。
     * <p>用来治"对手让自己选不中"（不可拾取 / 空判定箱 / 取消 hurt）⇒「剑打不中她」。
     */
    public static boolean swordSweep = true;

    /** 【修332-F】All-return 备刀（**高危，默认关**）：清场在案类型时，额外对实体做「换 Twin 类 ＋ 方法体封印」
     *  （{@code AllReturn.silence(entity)}）。
     *  <p>历史结论（第30~31轮实测）：A 路线（换对手**实体**的类）会被 {@code checkcast} / {@code instanceof} /
     *  {@code EntityType} 反查撕碎 ⇒ 当时选了 B 路线（{@code allReturnStructural}，改 void/boolean 方法体）。
     *  本开关只是把**备刀接上线**：只在「常规清场清不掉」时手动开；开了若崩，关掉即恢复（不动 jar、不动存档）。 */
    public static boolean allReturnSwap = false;

    /** 【修340-W10 命令守卫】非玩家发起的危险命令（/clear、/kill、/tp、/attribute、/gamemode…）且目标含选择器
     *  ⇒ 告警（命令层是绕开所有 Java 防线的官方后门）。默认开：只告警，不拦。 */
    public static boolean commandGuard = true;

    /** 【修340-W10】上面命中时是否**直接拦截**该命令（默认 false：防误伤命令方块机关 / 正常玩法）。 */
    public static boolean commandGuardBlock = false;

    /** 【修626-AU · 1】致命命令按目标拦截（默认开）：非玩家来源、指向我方玩家的致死/缴械命令 ⇒ 一律取消。 */
    public static boolean lethalCommandBlock = true;
    /** 【修626-AU · 1】视为"致命"的命令（逗号分隔；留空用内置表）。 */
    public static String lethalCommands = "kill,clear,damage,attribute,effect,spreadplayers,data,execute";
    /** 【修626-AU · 3】"刚持剑"宽限（毫秒，默认 5000）：换手/开背包期间仍免疫死亡。 */
    public static int wardHoldGraceMs = 5000;

    /** 【修626-AV】假玩家的血量（默认 40）。 */
    public static int fakeHolderHealth = 40;
    /** 【修626-AV】假玩家名字前缀（默认「假·」，后接你的名字）。 */
    public static String fakeHolderName = "假·";
    /** 【修626-AV】假玩家是否无敌（默认关：默认可以被打死，方便当活靶测试对手）。 */
    public static boolean fakeHolderInvulnerable = false;
    /** 【修626-AX】真·假玩家是否进玩家列表（默认开 ⇒ 客户端能看见）。 */
    public static boolean fakeHolderVisible = true;

    /** 【修344-W13 属性基线】玩家 max_health 的 base 值被改 ⇒ 还原为基线（默认开）。
     *  <p>红队第四轮 W13：我方「补血到满」用的是 {@code getMaxHealth()} ⇒ 若基线被改小（如 1），金身形同虚设。
     *  若你的整合包里确有「合法改血量」的 mod，请把本项关掉（改成只告警）。 */
    public static boolean attrBaselineFix = true;

    /** 【修346-W9 自动换回】发现「冒充我方剑」的冒牌货（注册名或显示名与我方剑一致，但**不是**我们的物品类）
     *  ⇒ **自动换回真剑**（原来只告警 ⇒ 玩家会一直带着"看起来是剑但金身不生效"的假剑）。
     *  <p>判据收窄到「注册名含 bane_sword / 显示名与我方剑一致」⇒ 普通铁剑或其它 mod 的剑**不在判据内**（零误伤）。 */
    public static boolean swordIdentityFix = true;

    /** 【修353-W20 游戏模式守卫】你的游戏模式被**改成别的**（尤其 SPECTATOR／ADVENTURE ⇒ 剑直接失效）
     *  ⇒ 自动**还原为首次见到的基线模式**（默认开）。关掉＝只告警。 */
    public static boolean modeGuardFix = true;

    /** 【修357-W23】服务端侧核心对象守护（`ServerPlayer.connection` / `gameMode` 被掉包 ⇒ 反换回）。 */
    public static boolean serverObjectGuard = true;

    /** 【修358-W24】玩家 abilities 基线（`invulnerable`／`mayfly`／`instabuild`／行走·飞行速度被改 ⇒ 还原）。
     *  ★这条的实战价值：`invulnerable=true` 让处决免伤、`flying=true` 把虚空救援骗开。默认开。 */
    public static boolean abilityBaselineFix = true;

    /** 【修359-W25】区块 / 读世界守护（区块源被掉包、玩家所在区块读不到 ⇒ 告警 ＋ 强制加载兜底）。 */
    public static boolean worldReadGuard = true;

    /** 【修360-W26】光照哨兵（**露天**却天空光 &lt; 4 ⇒ 物理不可能 ⇒ 疑光照被抹，触发重算）。 */
    public static boolean lightSentry = true;

    /** 【修361-W27】渲染管线对象守护（`gameRenderer`／`levelRenderer`／`entityRenderDispatcher`／`window`
     *  被掉包 ⇒ 反换回；**对象层**，不含 shader/pipeline 战）。 */
    public static boolean renderObjectGuard = true;

    /** 【修362-W28】输入 / 画面守卫（`keyAttack` 等被换 ⇒ 剑不能用；`fov`／`renderDistance`／
     *  `mouseSensitivity`／`gamma` 越界 ⇒ 夹回合法值）。 */
    public static boolean inputFaceGuard = true;

    /** 【修363-W29】容器 / 物品栏对象守护（`Inventory`／`InventoryMenu` 被掉包 ⇒ 补剑/回滚/强同步
     *  会「调用成功但无效」）。 */
    public static boolean containerObjectGuard = true;

    /** 【修364-W30】世界生成守护（种子被改／生成器被掉包 ⇒ 只告警，不强行还原）。 */
    public static boolean worldGenGuard = true;

    /** 【修368-W34】玩家实例身份守护（同 UUID 的 ServerPlayer 实例被换、两 API 互校不一致 ⇒ 告警）。
     *  <p>注：W31（守卫异常率）与 W32（自愈抖动）是**纯观测**（用现成计数，零侵入），
     *  没有独立开关——它们只在 {@code GuardPulse.audit} 里采样，不改任何行为。 */
    public static boolean playerIdentityGuard = true;

    /** 自带判定的半径（格）。 */
    public static double sweepRange = 6.0D;
    /** 右键范围斩杀半径（强敌：Enemy / 高血生物；默认 64，极限档 128）。 */
    public static double specialRange = 64.0D;
    /** 潜行 + 松开右键：大范围连坐处决。 */
    public static boolean sneakReleaseSweep = true;
    /** 右键顺手清除半径内的掉落物。 */
    public static boolean rightClickClearItems = true;
    /** 防御总开关（带剑时：免伤 / 免死 / 回血 / 清负面…）。 */
    public static volatile boolean defenseEnabled = true;

    /** 【修626-CS43 · 2026-10-13】**配置守卫开关**（默认 true）。
     *  <p>为 false 时：{@link ConfigGuard} 不再"发现文件被改就写回启动快照"——
     *  即**允许在游戏运行中直接编辑 config/terminalbane.properties 并让它生效**。
     *  <p>为什么需要：守卫本意是防对手改我方开关，但它也把我方自己的改动**静默回滚**
     *  （实测：A/B 期间改的两个键被写回，导致实验结论无效）。做实验/改配置时请关掉它。 */
    public static boolean configGuard = true;

    /** 【修626-CS43 · 2026-10-13】**档位"地板"总开关**（默认 true = 不启用强制地板）。
     *  <p>为 true 时：{@link CounterLevel} 的强制地板（HARD_FLOOR 43 键 + LOCK_EXTRA）**不生效**
     *  ——即**配置文件里怎么写就怎么生效**（此前 counterLevel≥2 时 43 个键会被强拉回 true，
     *  在文件里改 false 无效，是 A/B 失效的主因之一）。
     *  <p>【2026-10-21 · 默认档】改为默认 true：默认不再偷偷把 43 个键拉回 true；
     *  想要旧行为（档位地板）请显式把本键设 false。 */
    public static boolean counterFloorOff = true;
    /** 带着剑免疫一切伤害（虚空除外）。 */
    public static boolean immuneDamage = true;
    /** 带着剑免疫死亡。 */
    public static boolean immuneDeath = true;
    /** 每 tick 回血速度（0 = 不回）。 */
    public static float regenPerTick = 0.5F;
    /** 持续清掉负面效果。 */
    public static boolean clearEffects = true;
    /** 免摔 / 免燃 / 免溺水。 */
    public static boolean fallFireImmune = true;
    /** 【车45EH ·修598】持剑神躯（参照「全知之刃」ProtectList）：总开关。 */
    public static boolean holderWard = true;
    /** 【车45EH ·修598】读取层锚定：血量读作≥1 / isAlive=true / isDeadOrDying=false / 死亡计时恒 0。 */
    public static boolean holderWardRead = true;
    /** 【车45EH ·修598】移除层：玩家的 setRemoved / setLevelCallback 一律取消（正常死亡 KILLED 放行）。 */
    public static boolean holderWardNoRemove = true;
    /** 【车45EH ·修598】硬免疫：isInvulnerableTo=true（连 /kill 也免疫；虚空仍放行）。 */
    public static boolean holderWardInvuln = true;
    /** 【车45EI ·修599】攻击端·拆甲窗口（读取层）：处决时让目标的 isInvulnerableTo／isDeadOrDying 失效 6~8 秒。 */
    /** 【车45EI ·修599】攻击端 · 拆甲窗口（读取层）：处决时让目标的 isInvulnerableTo／isDeadOrDying 失效 6~8 秒。 */
    public static boolean armorBreak = true;
    /** 【车45EJ ·修600】防御端①：护体自证 + 阶梯自愈（挂钩静默 ⇒ 兜底 + 请求 agent 按需重转换）。 */
    /** 【车45EJ ·修600】防御端②：神躯级免死 + 死亡界面/重生链反制（强关界面 + 逃生复活）。 */
    public static boolean wardDeathGuard = true;
    /** 【车45EJ ·修600】防御端④：存档层 · 档案哨兵（玩家关键档案基线 + 异常告警）。 */
    public static boolean profileSentinel = true;
    /** 【车45EL ·修601】除根编排：对点名根包生成/执行 7 链除根单（一键除根；人按）。 */
    public static boolean exterminate = true;
    /** 【车45EL ·修601】相机守卫：无输入被迫转向 ⇒ 告警。 */
    public static boolean cameraGuard = true;
    /** 【车45EL ·修601】相机守卫·写回：告警时把视角写回上一帧（默认关）。 */
    public static boolean cameraGuardRestore = false;
    /** 【车45EL ·修601】存档层写入者取证：NbtIo／playerdata 写侧（只取证不拦）。 */
    public static boolean archiveWriterTrace = true;
    /** 【车45EM ·修602】QoS二期：巡检簇超阈自动降非核心（保命核心集照跑）。 */
    public static boolean qosAuto = true;
    /** 【车45EM ·修602】连击穿透档：同一挥内 3 拍（每拍清帧，配强制伤核心循环）。 */
    public static boolean comboPierce = true;
    /** 【车45EM ·修602】伤害底牌：全 bypass 伤害类型 tb_death_card（无敌/护甲/抗性/冷却）。 */
    public static boolean deathCard = true;
    /** 【车45EM ·修602 / 修605】傀儡/宠物轻神躯：读取层+移除层外扩（默认开；含剑御傀儡）。 */
    public static boolean puppetWard = true;

    /** 【修626-M】我方剑→我方傀儡 豁免（默认开）：让自家剑能打傀儡（测试/清场用）。 */
    public static boolean puppetSwordHit = true;
    /** 【修626-M】傀儡掉入虚空 ⇒ 自动拉回地面（默认开）。 */
    public static boolean puppetVoidRescue = true;
    /** 【修626-P】掉落物去重兜底（默认开）：治"每防一次清包地上就多一份掉落物"。 */
    public static boolean dropDedupe = true;
    /** 【修626-R】召唤页：只看非原版（其他模组）的生物（默认开）。 */
    public static boolean spawnOnlyModded = true;

    /** 【修626-V C1】记忆与世界对账（默认开）：定期摘掉"已不在世界清单"的记忆引用。 */
    public static boolean memoryReconcile = true;

    /** 【修626-X E2】agent 点名对手的命名空间提示（逗号分隔）——包闸用它给"对手的实体"记账。 */
    public static String agentDrillHint = "fantasy_boundary,forever_love_sword,chaoswither,omnimobs,supersteve";

    /** 【修626-CS · 2026-10-12】**Mixin 裁决开关**：受管 mixin 逐项关闭（逗号分隔的 id 子串）。
     *  <p>为什么要有：mod 侧 55 个 mixin 过去只在 safeMode 下整体跳过（0/1 两档），没有逐项闸门，
     *  出了事只能"全关"或"全开"。现在写成例如 {@code LivingWard,ServerPacketGate} 就能
     *  **只关掉那一项**（该项回到原版语义），其余照旧；台账记 {@code mixinGateOff}。
     *  <p>默认空 = 全部照旧（行为与加这个开关之前完全一致）。id 见 {@link MixinGate#allow(String)} 的传参。 */
    // 【CR85z】volatile：MixinGate.ensureLoaded() 在**服务端/渲染线程的每个 handler** 里读它，
    //   写方是客户端 UI 线程。非 volatile 时"拨了不生效"会表现为**随机**的（取决于 CPU 缓存），最难查。
    public static volatile String mixinGateOff = "";

    /** 【修626-CS12 · 2026-10-12】**冻结动画纹理**（默认 false）。
     *  <p>定因：低帧快照显示 Render thread 卡在 `TextureManager.tick → TextureAtlas.cycleAnimationFrames
     *  → AnimatedTexture.tick → NativeImage.upload → glTexSubImage2D`（GL 转译层 MobileGlues）。
     *  打开后 → 动画贴图（水/岩浆/火焰/传送门/模组动画）不再逐帧上传，全部静止。
     *  <p>本键**只影响客户端观感**，不参与任何攻防判定。 */
    public static boolean freezeAnimatedTextures = false;

    /** 【修626-Y F1】背包外抛拦截（默认开）：只拦"第三方替神躯/傀儡清包"，玩家自己按 Q 不受影响。 */
    public static boolean inventorySpillGate = true;
    /** 【修626-Y E3】线程收敛退避（默认开）：同名第三方线程 10 秒内已动手 2 次 ⇒ 只记账不再掐。 */
    public static boolean threadChurnBackoff = true;

    /** 【修626-AT · 2】线程退避的例外阈值：同名线程累计被动手 ≥ 此值 ⇒ **不再退避**（该掐继续掐）。 */
    public static int threadChurnHardActs = 3;
    /** 【修626-AT · 2】线程退避例外名单（逗号分隔的子串；留空则只靠阈值与点名）。 */
    public static String threadChurnNoBackoffTokens = "";

    /** 【修626-AD】玩家传送闸（默认开）：只拦"第三方 mod 代码在移动你"，原版/我方/命令一律放行。 */
    public static boolean playerTpGate = true;

    /** 【修626-AE】清屏模式（J 键开关，默认关）：拦一切**非原版界面**与第三方 HUD 叠加层。 */
    public static boolean screenPurge = false;
    /** 【修626-AE】清屏模式是否**连原版 HUD 一起藏**（默认关；开了就是真正的干净屏幕）。 */
    public static boolean screenPurgeHideHud = false;

    /** 【修626-AI】拦截后清包（默认开）：拦下第三方动你背包的行为后，把**它的物品**从你背包清出去。 */
    public static boolean itemQuarantine = true;

    /** 【修626-AJ】"死亡物品"自动清除（默认开）：剑持有者背包里带死亡特征的物品自动清掉。 */
    /** 【修626-AN】容器结构化枚举（默认开）：把目标从 Level 的所有集合/映射字段里摘掉。 */
    public static boolean containerSweep = true;
    /** 【修626-AS C】静态根枚举（默认开）：扫点名 jar 里各类的**静态**集合/映射，把目标摘掉。 */
    public static boolean containerStaticScan = true;
    /** 【修626-AS B】自定义网络包闸（默认开）：点名对手/含我方实体 UUID 的自定义包一律拒收。 */
    public static boolean customPayloadGate = true;
    /** 【修626-AY F5】自定义包闸每秒最多检查几个包（默认 20；超出只计数）。 */
    public static int payloadGatePerSec = 20;

    /** 【修626-AY F2】是否信任公开目录里的"削弱我们"的文件（拆弹/豁免名单）。默认 true（保留人手写的用法），
     *  但每次使用都会告警 + 记账；设 false 则只认私有目录那份（更严）。 */
    public static boolean trustPublicFlags = true;

    /** 【修626-BI · 3】**安全模式**：所有主动干预（清包/摘容器/收尾/清屏/语义击杀）全部只记录不执行 ——
     *  "无论如何先能进游戏"的兜底（agent 侧同名开关负责字节层）。 */
    public static volatile boolean safeMode = false;

    /** 【修626-BN · 合并】特效档位：把 ~15 个"纯观感"键合成一个。
     *  <b>-1 = 不干预</b>（保持你现有各项设置）；0 = 全关（原版观感）；1 = 少；2 = 标准；3 = 全套。 */
    public static int fxLevel = -1;

    /** 【修626-BL】mixin 分类开关（**下次启动生效**）：攻 / 防 / 观测三类可分别关闭。
     *  未分类的 mixin（core）不受这三项影响，只有安全模式能整体跳过。 */
    // 【CR85z】volatile：MixinGate.tierAllows() 在运行期逐 handler 读（见 docs/53 §3.5 只做了一半）
    public static volatile boolean mixinAttack = true;
    public static volatile boolean mixinDefense = true;
    public static volatile boolean mixinObserve = true;
    /** 【2026-10-21 · 拦截档位】0=只观测（攻/防不干预，观测保留）；1=只防御（攻不干预）；2=标准（攻+防+观测）。
     *  运行期闸门由 {@code MixinGate.allow} 按类别即时判定；类别注入开关仍受启动期决定。 */
    public static volatile int interceptionTier = 2;

    /** 拦截档位名称（UI/自检用）。 */
    public static String interceptionTierLabel() {
        int t = interceptionTier;
        return t <= 0 ? "0 观测" : (t == 1 ? "1 防御" : "2 标准");
    }

    /** 切拦截档位：只改 mixin 类别开关，不动剑/防御/世界修复。 */
    public static void applyInterceptionTier(int tier) {
        interceptionTier = Math.max(0, Math.min(2, tier));
        mixinAttack = interceptionTier >= 2;
        mixinDefense = interceptionTier >= 1;
        mixinObserve = true;
        save();
    }
    /** 【修626-AP】深层容器遍历深度（默认 2；1 = 只做浅层）。 */
    public static int containerSweepDepth = 2;

    public static boolean deathItemSweep = true;
    /** 【修626-AJ】自动清除扫描周期（毫秒，默认 1000）。 */
    public static int deathItemSweepMs = 1000;
    /** 【修626-AJ】名字特征（逗号分隔；留空用内置默认表）。 */
    public static String deathItemTokens = "";
    /** 【修626-AJ】"已被抓过"的物品类/包（拦截时自动学习并持久化）。 */
    public static String deathItemOffenders = "";
    /** 【车45ES ·修609】傀儡哨兵：登记剑御傀儡，被清场/移除后自动重建（默认开；关闭=不再记录/重建）。 */
    public static boolean wardenKeeper = true;
    /** 【车45EY ·修615】卡顿归因台账：tick 间隔 / 帧率 / 堆 / 最近重活（写 FCL/terminalbane-lag-ledger.txt）。 */
    public static boolean lagLedger = true;
    /** 【车45EZ ·修616】傀儡锚定（挡第三方对剑御傀儡的瞬移 + 超距自动回传；默认开）。 */
    public static boolean puppetAnchor = true;
    /** 【车45EM ·修602】受击自动反制：谁打你 ⇒ 短窗拆甲＋建议点名（默认只建议）。 */
    public static boolean hitCounter = true;

    // ── 【CR85h · roadmap 4.1】读写实现搬到 BaneConfigIO（本类只留字段与对外 API）。
    public static void load() {
        BaneConfigIO.load();
    }

    public static void save() {
        BaneConfigIO.save();
    }

    private BaneConfig() {
    }

    static File file() {
        try {
            return FMLPaths.CONFIGDIR.get().resolve("terminalbane.properties").toFile();
        } catch (Throwable ignored) {
            return new File("config/terminalbane.properties");
        }
    }

    /** 启动时读回配置（文件不存在就用默认值）。 */
    // ===== 【第32轮修223】配置守卫（**令牌机制已于 2026-10-16 整体删除**）=====
    // 历史做法（已废）：关键防线键若被改成 false 而没有有效令牌 ⇒ 保留 true。
    // 为什么废：令牌与被守护的键**在同一个文件里** ⇒ 能改键的人必然能照抄令牌，等于没有防护；
    //   而且代码三条分支最终都返回文件值（复核原文：两分支都返回文件值 ⇒ 空壳，仅 println）。
    // 现在的做法：文件值一律采信，降级时打告警（见 readGuardBool / isGuardKey）。
    // 背景：配置文件在公开可写目录（/storage/emulated/0/FCL/.minecraft/config），
    // 对手只要把它改成 storeSentinel=false / nativeDeny=false / refSweep=false 就能**一次关掉全部新防线**。

    /** 关键防线键（true→false = 降级；**降级一律采信，但会打告警**）。 */
    private static final String[] GUARD_BOOL_KEYS = {
            // 【接手轮 · 复核 P2】原第一项是 "codeDefense" —— 本类**没有这个字段**（反射永远失败），
            //   属死项：既守不住任何东西，还会让 agent 的反射哨兵每次误报「疑被 reflectstrip」。已删。
            "storeSentinel", "storePersist", "storeObserve", "lifeSourceTrace",
            "idlePatrol", "refSweep", "resourceSentry", "nativeDeny"
    };

    /** 【车45EE ·修595】是否「关键防线键」（降级会被**告警点名**的 must-on 集合）。 */
    public static boolean isGuardBoolKey(String name) {
        try {
            if (name != null) {
                for (int i = 0; i < GUARD_BOOL_KEYS.length; i++) {
                    if (GUARD_BOOL_KEYS[i].equals(name)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【第32轮修244 g3】**（随令牌机制一起作废）** 历史上这里派生过会话化盐。 */
    static String guardSalt() {
        try {
            String k = TbMac.mac("guardSalt");
            if (k != null && k.length() >= 16) {
                return k.substring(0, 24);
            }
        } catch (Throwable ignored) {
        }
        return null; // 桥不可达 ⇒ 调用方退回旧盐（并已在注释里标为降级态）
    }

    /** 守卫键读取：文件里写 false 但没有有效令牌 ⇒ 保留 true 并记一条。 */
    /**
     * 【接手轮 · 2026-10-16 · 用户决策：★删除令牌机制★】读「关键防线键」。
     *
     * <p><b>为什么删</b>：那个机制本来就是**空壳** —— 令牌（{@code tbGuardToken}）与被守护的键
     * **写在同一个文件里**，任何能改键的人都能把令牌照抄过去；而代码三条分支最终**都返回文件值**
     * （复核原文：「两分支都返回文件值 ⇒ 令牌守卫是空壳，仅 println」）。留着它的唯一效果是
     * 让注释与文档一直宣称「降级需令牌」，**给使用者虚假的安全感**。
     *
     * <p><b>现在的语义</b>：文件值**一律采信**（谁改都算数）；但关键防线键被关成 false 时，
     * 打一条**明确告警**（可见性留下，不再假装拦得住）。
     *
     * @param key 配置键名（同时用于告警文本）
     */
    static boolean readGuardBool(Properties properties, String key) {
        boolean v = BaneConfigIO.readBool(properties, key, true);
        if (!v) {
            System.out.println("[TerminalBane-配置审计] ★关键防线键被关闭：" + key
                    + "=false（已采信；本工程不再使用令牌机制 —— 见 readGuardBool 注释）");
        }
        return v;
    }

    /** 【修626-BN】"纯观感"成员键（由 fxLevel 统一控制；0=全关，3=全开）。 */
    private static final String[] FX_MEMBERS = {
            "critEffect", "critParticles", "hitParticles", "blockParticles", "clearOrbs",
            "swordGlint", "swordBeamFx", "swordShardFx", "swordHoverArc", "swordSpace",
            "fancySword", "fancyUi", "uiSmooth", "tooltipCosmic", "lightningColor",
            // 【接手轮 · 复核 P2】原来这里有 "screenFlashGuard" —— 它是 **agent 侧** AgentConfig 的字段
            //   （不是本类字段）⇒ fxLevel 批量设置永远命不中（死项，且无任何告警）。已删。
            "bladeObjModel", "shaderLazyLoad", "swapOverlay", "superForceRender"
    };

    /** 按档位批量设置观感成员（-1 = 不动）。 */
    static void applyFxLevel() {
        try {
            if (fxLevel < 0) {
                return;
            }
            boolean on = fxLevel >= 2;
            boolean extra = fxLevel >= 3;
            for (String name : FX_MEMBERS) {
                try {
                    java.lang.reflect.Field f = BaneConfig.class.getField(name);
                    if (f.getType() == boolean.class) {
                        // 1/2 档开"基础特效"，3 档再开"华丽附加"（swordSpace/fancy*/tooltipCosmic/superForceRender）
                        boolean fancy = name.startsWith("fancy") || name.equals("swordSpace")
                                || name.equals("tooltipCosmic") || name.equals("superForceRender")
                                || name.equals("shaderLazyLoad") || name.equals("swapOverlay")
                                || name.equals("screenFlashGuard");
                        f.setBoolean(null, fancy ? extra : on);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    

    /** 【2026-10-21 · CR72】旧上帝档识别与一次性迁移；纯内存，不落盘（由 load 决定是否 save）。
     *  <p>识别条件必须**同时**命中旧五个默认：damageMode=0、tier=999、范围 64/128、sweep=256。
     *  用户只要改过其中任何一个，就不算旧默认，不覆盖。
     *  @return true = 真的迁移了；false = 只补版本号 */
    public static boolean applyLegacyMigrationIfNeeded() {
        boolean legacyGod = damageMode == 0
                && swordTierDamage >= 999.0D
                && attackRange >= 64.0D
                && specialRange >= 128.0D
                && sweepLimit >= 256;
        if (!legacyGod) {
            configVersion = CURRENT_CONFIG_VERSION;
            return false;
        }
        damageMode = 1;
        shieldPoints = 80.0D;
        swordTierDamage = 20.0D;
        attackRange = 16.0D;
        specialRange = 64.0D;
        sweepLimit = 64;
        swordYaHoldPurgeRadius = 32.0D;
        swordSwingBroadcastRange = 16.0D;
        swordSwingBroadcastMax = 8;
        counterLevel = 1;
        counterFloorOff = true;
        configVersion = CURRENT_CONFIG_VERSION;
        lastMigrationNote = "检测到旧上帝档（0/999/64/128/256）⇒ 已切到实战档：护盾、伤害 20、范围 16/64/64、档位 1、地板关";
        return true;
    }

    /** 【车45ET · 修610】一次性开关归位标记（落盘；防重复归位）。 */

    /** 【车45FB ·修619】上次覆盖自检结果（缺失键数）。 */
    public static volatile int coverageMissing = -1;
    /** 【车45FB ·修619】上次覆盖自检的缺失键清单（诊断用）。 */
    public static volatile String coverageMissingKeys = "";
    /** 【车45FB ·修619】自检是否已跑过。 */
    private static boolean coverageChecked = false;

    /**
     * 【车45FB ·修619】配置覆盖自检：把「public static 原始/String 字段」与**配置文件里的键**对一遍，
     * 缺哪些就报哪些（只读文件、不改盘）。
     * <p>为什么需要：修619 定因的 19 个键就是「字段在、save/load 里没有」的静默漏网 —— 界面能点、
     * 保存无效、重启回默认。有了本自检，这类漏网**开机就会现形**。
     *
     * @return 缺失键数（-1 = 读不到文件）
     */
    public static int checkCoverage() {
        try {
            File f = file();
            if (f == null || !f.isFile()) {
                return coverageMissing = -1;
            }
            StringBuilder miss = new StringBuilder();
            int n = 0;
            for (java.lang.reflect.Field fd : BaneConfig.class.getFields()) {
                if (!java.lang.reflect.Modifier.isStatic(fd.getModifiers())) {
                    continue;
                }
                Class<?> t = fd.getType();
                if (!(t == boolean.class || t == int.class || t == long.class || t == float.class
                        || t == double.class || t == String.class)) {
                    continue;
                }
                String key = fd.getName();
                if ("coverageChecked".equals(key) || "coverageMissing".equals(key)
                        || "coverageMissingKeys".equals(key)) {
                    continue;
                }
                if (!hasKey(f, key)) {
                    n++;
                    if (miss.length() < 400) {
                        miss.append(miss.length() > 0 ? "," : "").append(key);
                    }
                }
            }
            coverageMissing = n;
            coverageMissingKeys = miss.toString();
            return n;
        } catch (Throwable t) {
            return coverageMissing = -1;
        }
    }

    /**
     * 【接手轮 · 2026-10-15】**反向覆盖自检**：文件里有、而**字段名单里没有**的键。
     *
     * <p>为什么需要它（实测，不是推测）：实机 `config/terminalbane.properties` 里有 **15 个键**
     * （`allowDowngrade` / `fix610Applied` / `immortalSlay` / `sealVanilla` / `typeBanVanilla` /
     * `sysNoMobGriefing` 等 10 个 `sys*`）在**两侧源码里都不存在** —— 拨它们完全没用，
     * 而界面与文档都不说。原来的 {@link #checkCoverage} 只查「字段→文件」方向
     * （每个字段都有键 ✓），**反方向从来没人查** ⇒ 这类"死行"可以一直躺在文件里。
     *
     * <p>口径与 {@link #checkCoverage} 同一套字段过滤；`tb` 前缀（令牌等非字段键）放行。
     * <p>**只汇报、不删行**：删用户的配置行是破坏性操作，交给人决定。
     *
     * @return 孤儿键个数（-1 = 读文件失败）
     */
    public static int orphanKeyCheck() {
        int n = 0;
        StringBuilder list = new StringBuilder();
        java.io.BufferedReader br = null;
        try {
            File f = file();   // 与本类其余地方同一口径（配置路径）
            if (f == null || !f.isFile()) {
                return -1;
            }
            // 字段名单（与 coverageCheck 同口径）
            java.util.Set<String> fields = new java.util.HashSet<String>();
            for (java.lang.reflect.Field fd : BaneConfig.class.getFields()) {
                if (!java.lang.reflect.Modifier.isStatic(fd.getModifiers())) {
                    continue;
                }
                Class<?> t = fd.getType();
                // 【接手轮 · 2026-10-16 · 修我自己的误报】★必须包含枚举类型★：
                //   本类有 readEnum(...) 读的键（如 lightningColor / critStrength / counterLevel），
                //   而这里原来只认 boolean/int/long/float/double/String ⇒ 枚举键全被判成"孤儿键"，
                //   于是自检日志点名了一批**真实存在**的字段（实测误报 2 个：lightningColor、critStrength）。
                //   检查工具喊狼来了，比不检查更糟——所以这里按"load() 真会读的类型"对齐。
                if (t == boolean.class || t == int.class || t == long.class || t == float.class
                        || t == double.class || t == String.class
                        || (t != null && t.isEnum())) {
                    fields.add(fd.getName());
                }
            }
            br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8));
            String l;
            while ((l = br.readLine()) != null) {
                int eq = l.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = l.substring(0, eq).trim();
                if (k.length() == 0 || k.startsWith("#") || k.startsWith("!") || k.startsWith("tb")) {
                    continue;   // tbGuardToken 之类的非字段键
                }
                if (fields.contains(k)) {
                    continue;
                }
                n++;
                if (list.length() < 300) {
                    list.append(list.length() > 0 ? "," : "").append(k);
                }
            }
            orphanMissingKeys = list.toString();
            orphanMissing = n;
            return n;
        } catch (Throwable t) {
            return -1;
        } finally {
            orphanMissingKeys = list.toString();
            try {
                if (br != null) {
                    br.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无补救动作 */
            }
        }
    }

    /** 【接手轮】反向覆盖自检的样本键（给日志用；与 {@link #orphanKeyCheck()} 同一次结果）。 */
    public static String orphanKeyList() {
        return orphanMissingKeys == null ? "" : orphanMissingKeys;
    }

    /** 【接手轮】反向覆盖自检的键数（-1 = 读文件失败）。 */
    public static int orphanKeyCount() {
        return orphanMissing;
    }

    /** 【接手轮】反向覆盖自检的样本键缓存。 */
    private static String orphanMissingKeys = "";
    /** 【接手轮】反向覆盖自检的键数缓存。 */
    private static int orphanMissing = -2;

    /** 【修619】配置文件里有没有这个键（`key=` 开头）。 */
    private static boolean hasKey(File f, String key) {
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8))) {
            String l;
            String want = key + "=";
            while ((l = br.readLine()) != null) {
                if (l.length() >= want.length() && l.startsWith(want)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【修619】首帧打一次覆盖自检（缺键就告警）。 */
    public static void coverageCheckOnce() {
        try {
            if (coverageChecked) {
                return;
            }
            coverageChecked = true;
            int n = checkCoverage();
            if (n > 0) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [修619 配置覆盖] 有 {} 个字段在配置文件中无键（改了不持久化/重启回默认）：{}",
                        n, coverageMissingKeys);
            } else if (n == 0) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                        "[TerminalBane] [修619 配置覆盖] 自检通过：所有开关/数值字段在配置文件里都有键 ✓");
            }
            // 【接手轮 · 2026-10-15】反向：文件里有、字段里没有的键（拨了没用；只汇报不删行）
            int orphan = orphanKeyCheck();
            if (orphan > 0) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [接手轮 配置反向覆盖] 文件里有 {} 个键不属于任何配置字段"
                                + " ⇒ 改它们**通常无效**（旧版遗留 / 已被合并或隐藏）：{}",
                        orphan, orphanKeyList());
            } else if (orphan == 0) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                        "[TerminalBane] [接手轮 配置反向覆盖] 自检通过：文件里没有多余的键 ✓");
            }
        } catch (Throwable ignored) {
        }
    }

    

    /** 写盘（GUI 每次改动后调用）。 */
    

    

    

    /** 【第31轮修14】读整数（虚空出生平台半径等）。 */
    
}