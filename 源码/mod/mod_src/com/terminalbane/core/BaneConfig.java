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

    /*
     * 【修1119】为什么 64 位字段（double/long）都加了 volatile：
     *
     * 本类的写入路径是 BaneBridge.onMain(...) ⇒ **主/服务端线程**；读取路径除了服务端 tick，
     * 还有渲染线程（半径/比例这类会被绘制用）。JLS 只保证 32 位以内的读写原子：
     * 在 **32 位 ART**（FCL 用户里占比不低）上，一个非 volatile 的 double 读是两次 32 位加载，
     * 可能读到"半个新值 + 半个旧值"——例如半径变成 4.9E-315 或 1.7E308，
     * 轻则画面错乱，重则一次 AABB 查询扫全维度（tick 直接崩）。
     * volatile 在这里的成本是每次读一条 acquire 屏障（ARM64 上就是普通 ldr），
     * 相对"读到一个离谱的半径"完全不值一提。
     *
     * int/boolean/String 仍是普通字段：它们本身原子，且写读基本都在主线程，
     * 真正的跨线程可见性问题只在少数 UI 回调上（那几条走 AgentBridge 的运行期回执自证）。
     */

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

    /** 客户端钩子总闸：false 时对第三方的渲染写回、HUD、输入与提示钩子早退。自有物品资源不受此开关控制。 */
    public static boolean clientHooks = true;
    /** 【2026-12-18 · 外部模组 P0-1】命令窗口隔离：命令执行期间 EntitySelector 失明（防 /kill @e 等找回实体）。 */
    public static volatile boolean commandWindowIsolation = true;
    /** 配置版本；v5 不再向盟友名单自动追加任何第三方条目。 */
    /**
     * 配置版本。
     * <p>v6（2026-12-01，审查修复）：把 7 个"不可逆/高危但默认开"的开关一次性归位为 false，
     * 并在启动日志里**逐项列出**（不静默改，见修966 的教训）。
     */
    public static final int CURRENT_CONFIG_VERSION = 8;
    public static int configVersion = CURRENT_CONFIG_VERSION;
    /**
     * 【审查P2-1】配置可见性边界：由主线程写配置的 toggle0() 在每次成功写入后自增；
     * 客户端渲染/ tick 侧每帧读一次本字段，即可对后续所有配置字段读建立 happens-before，
     * 避免给 258 个字段逐个加 volatile（ARM 弱内存序下"拨了开关没反应"的根因）。
     */
    public static volatile long CONFIG_EPOCH = 0L;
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
    /** 【第32轮修202】凋零音效静音：把第三方 Boss 借用的原版“凋零”声音周期性静音（客户端）。 */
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
    /** 【修690 D5】事件反取消：关键生存事件被第三方取消、而目标是我方受保护对象时，把取消**复位**。
     *  <p>为什么：Forge 默认不再把已取消事件投给 `receiveCanceled=false` 的监听器；
     *  对手在 HIGHEST 先 `setCanceled(true)` 就能让我们的事件层防线静默不执行。
     *  <p>只对我方受保护对象（`HolderWard.wardedNow` / 假玩家 / 傀儡）生效；真死要认，
     *  保护窗口外不复位。默认开；关法：eventUncancelGuard=false。 */
    public static boolean eventUncancelGuard = true;
    /** 【修690 A2】真值血量三路对账：处决/补刀判活时同时读 API / 字段 / 同步层，
     *  任一路 >0 就当活着；判死只认 `isRemoved` + 不在表。默认开。 */
    public static boolean trueHealth = true;
    /** 【修1248 通用做法】深层改血覆盖：对已判死目标扫 VarHandle/Capability/对象图/SavedData
     *  多路径写血（覆盖血不在标准同步槽的自定义 Boss）。默认开，全程 try/catch，只碰已判死目标。 */
    public static boolean deepHealthCoverage = true;
    /** 【修1248 通用做法】深层移除覆盖：逐个 RemovalReason 回调 + levelCallback.onRemove +
     *  fastutil 槽位删除，补强"移除被架空"的目标。默认开，只对非玩家、已确认除名目标。 */
    public static boolean deepRemovalCoverage = true;
    /** 【修1270 通用做法】自适应伤害：真伤按目标 maxHealth / 背包最大伤害动态放大，专治超高血量。默认开。 */
    public static boolean superStyleAdaptive = true;
    /** 【修1270 通用做法】自适应放大系数（倍率下限）。 */
    public static float superStyleAdaptiveGain = 1.0F;
    /** 【修1270 通用做法】受击反伤：目标被击中时同额伤害回敬攻击者（走 ForceHurt）。默认开。 */
    public static boolean superStyleReflect = true;
    /** 【修1270 通用做法】反伤倍率。 */
    public static float superStyleReflectRatio = 1.0F;
    /** 【修1270 通用做法】广域按比例削血：挥剑命中后对周围非我方活体按 maxHealth/60 削一轮。
     *  默认关——它会自动波及附近生物，研究/普通档按需开。 */
    public static boolean superStyleAreaDecay = false;
    /** 【修1270 通用做法】广域削血半径（格）。 */
    public static volatile double superStyleAreaRadius = 8.0D;
    /** 【修1271 重复项对比加强】广域一刀清零：学外部 外部工具.onEntitySwing 32格 AABB 一刀全处决。
     *  默认关——会扫范围内所有非我方活体，只对目标类/敌对实体生效，普通档勿开。 */
    public static boolean superStyleAreaExecute = false;
    /** 【修1271】广域一刀清零半径（格）。 */
    public static volatile double superStyleAreaExecuteRadius = 16.0D;
    /** 【修1272 学外部 killEntity 闭环】移除闭环：摘表后核验仍在表则同步重摘一轮。默认开。 */
    public static boolean superStyleRemovalLoop = true;
    /** 【修1274 通用做法生命实现】读回验证策略链：每步写血读回判定，失败降级下一策略。默认开。 */
    public static boolean readbackChain = true;
    /** 【修1274 通用做法生命实现】持续施压窗口：血量层按回填速率持续施压顽固目标。默认开。 */
    public static boolean sustainedPressure = true;
    /** 【修1274 通用做法生命实现 MAX_HEALTH / ECA】降上限策略：血钉上限时降 maxHealth。默认开。 */
    public static boolean maxHealthTactic = true;
    /** 【修1274 通用做法库】统一死亡裁决器 + 图腾封锁标记。默认开。 */
    public static boolean deathVerdict = true;
    /** 【修1270 通用做法】安全血钳制：受保护实体血量钳制在 [0, maxHealth - hurtOffset]。默认开。 */
    public static boolean superStyleClamp = true;
    /** 【修690 A3】死亡态硬写收尾：确认除名后补写 dead/deathTime/setLevelCallback(NULL)（只对非玩家）。默认开。 */
    public static boolean removedStateSeal = true;
    /** 【修690 A6】迭代面可见性对账：表里有、遍历看不见时以表为准（判死/收尾时用）。默认开。 */
    public static boolean iterationVisibility = true;
    /** 【修690 D6】同步读层守卫：受保护玩家的 DATA_HEALTH_ID/吸收槽被第三方读层改写时返回真值。默认开。 */
    public static boolean synchedReadGuard = true;
    /** 【CR88d · K6】datapack tag 哨兵：启动后只读扫描 replace:true + bypasses_* 的可疑 tags。默认开。 */
    public static boolean tagSentinel = true;
    /**
     * 【tbred-20261123 · B1】**tag 哨兵正向面**：按资源路径核对 4 个 {@code bypasses_*} 标签里
     * {@code terminalbane:tb_death_card} 还在不在（注册表直读 + 每包正文结构归因），
     * 并核对 {@code data/terminalbane/damage_type/tb_death_card.json} 是否被删/换。
     *
     * <p>audit-first：只写台账/嫌疑板/聊天，<b>不改数据包、不取消任何东西</b>。
     * 拿不到注册表时判「未核」并计入自证行，<b>不算通过</b>。默认开。
     */
    public static boolean tagSentinelPositive = true;
    /** 【CR88d · K7】Capability 审计：只读记录实体/物品上挂载的 capability。默认开。 */
    public static boolean capabilityAudit = true;
    /**
     * 【tbred-20261123 · B2】**Capability 分级**：在 {@code capabilityAudit} 记账之上，判
     * 「目标是不是我方保护对象 × provider 是不是能影响血量/伤害/移除的形态」⇒
     * {@code OBSERVE}（只台账）/ {@code SUSPECT}（进嫌疑板）/ {@code ADVISE}（再写「建议点名」）。
     *
     * <p>audit-first：**只建议不拒**（不取消 attach、不解挂）；关掉后回到旧记账口径（每 key 30 秒一条）。
     * 开关本身也在 {@code FieldIsolation} 守护名单里（被改成 false ⇒ 告警/回写）。默认开。
     */
    public static boolean capabilityAuditScore = true;
    /** 【tbred-20261123 · B3】事件投递与我方处理器入口的固定 10s 对账（只记账/提示，不取消、不重投）。 */
    public static boolean eventArbiter = true;
    /** 【CR88d · A10】引用身份校验扩展：只读比对玩家背包列表与同步数据 map 的对象身份。默认开。 */
    public static boolean identityAudit = true;
    /** 【CR88f · B6】关键入口探针：记录谁在调处决/接管/清场/对账登记（Java 层等价物，不插字节码）。默认开。 */
    public static boolean entryProbe = true;

    /** 【修1032】战斗诊断输出到聊天/指令栏（默认开）：[攻] 步骤链 + [防] 来源/类型/防御/结果。
     *  只发送不参与判据；按目标/来源节流 2.5s；只在服务端主线程 displayClientMessage。
     *  用户 21:29 局反馈"看不到打到哪一步/受到了什么攻击" ⇒ 开。 */
    public static boolean combatDiag = true;

    /** 【修1037 / 20261222 规则合规】难杀实体通用收容开关：按行为/会话停 tick、按对象身份逐层删键、世界身份核验。
     *  默认开；不针对任何具体第三方模组。 */
    public static boolean immortalCustody = true;

    /** 【修1114 / 20261222】已收容实体的**客户端渲染屏蔽**开关。
     *  <p>默认 true：看不见。理由：服务端收容后客户端副本仍可能画在眼前、
     *  还能被点中，让人误以为"没杀掉"，而且篡改型Boss一次渲染会被调用 50+ 次/秒。
     *  <p>设为 false：恢复可见（能看见模型/hitbox），但不会停止服务端收容——只影响"画不画"。
     *  想确认"它到底刷没刷出来"时临时关掉即可。 */
    public static boolean immortalRenderHide = true;
    /** 【修1116】**屏蔽所有模组生物渲染**（客户端，默认关）。
     *  <p>判据：实体注册命名空间不是 {@code minecraft}/{@code terminalbane}，或实体类来自 mods 目录；
     *  玩家与我方召唤物永不隐藏。只影响"画不画"，不动服务端实体、不影响碰撞/攻击。
     *  <p>入口：K 界面「视觉II」页 + APK 悬浮窗「隐模组」键（桥 {@code /tb/toggle}）。 */
    public static boolean hideModMobRender = false;
    /** 【修1120】**连"真死"的死亡界面也吞掉**（客户端 + 服务端，默认开）。
     *  <p>用户 2026-12-07 16:02：「把真的死亡界面也吞掉，持剑就是不死」。
     *  <p>判据只有一条：<b>此刻</b>手上/副手/背包里有 {@code terminalbane:bane_sword}。
     *  不看剑契/魂绑/最近持剑宽限（那些是"曾经有剑"），也不看服务端有没有下发真死包。
     *  <p>服务端半边：{@code ServerPlayer.die} 处无条件否决 + 血拉回 + 死亡位清零；
     *  客户端半边：{@code closeDeathScreen} 对原版 {@code DeathScreen} 与第三方接管屏一并关闭，
     *  {@code ClientHealthPin} 照常钉血、不自动重生。
     *  <p>关掉 = 恢复修1114 行为（服务端真死时死亡界面必须出现，保留重生入口）。 */
    public static boolean swallowRealDeath = true;
    /** 【修1139】金身档不允许死：damageMode=0 时，真人不要求"持剑"也否决死亡/不允许进入 REAL_DEAD。
     *  <p>背景：v57 起默认档已是金身档(0)，但修1120 的最强否决挂在 holding(sp) 上，
     *  金身档不持剑时 shouldBlockDeath 走不到最高闸、allowDeathProgress 会返回 REAL_DEAD ⇒ 全链让路。
     *  本开关让"档位"本身成为否决条件。保留合法出口：safeMode/labMode/用户手动移除假玩家/换维度。 */
    public static boolean goldenNoDeath = true;
    /** 【修1140】金身双影子一致性：持剑玩家的金身状态用随机 salt 异或的双影子字段存储，
     *  两路解码不一致 ⇒ 判为被篡改 ⇒ 改回基线（不覆盖真实死亡）。 */
    public static boolean goldenTwinGuard = true;
    /** 【修1141】函数体完整性证明：随机 challenge + 纯函数 mix 的 canary 心跳，
     *  检测保命核心方法体被改写（补 MethodSentinel 只查行为的盲区）。 */
    public static boolean bodyProofGuard = true;
    /** 【修1121】**封禁反复弹出的第三方界面**（客户端，默认开）。
     *  <p>2026-12-07 16:13 局：全知之刃脚本在物品 tick 里每 200ms 推一次自己的死亡界面，
     *  我们每 200ms 关一次 ⇒ 屏幕 4~5Hz 一开一关（用户："死亡界面一直闪"）。
     *  <p>判据：同一第三方界面类 5 秒内出现第 2 次，或持剑 + 5 秒内出现过死亡态时
     *  由 tick/脚本（非按键、非网络包）推屏 ⇒ **会话内封禁该类**：{@code setScreen} 取消、
     *  {@code ScreenEvent.Render.Pre} 不画、已挂在屏上的直接关掉。
     *  <p>只碰第三方界面；原版/Forge/Mojang/LWJGL/我方/盟友一律放行。重启客户端自动清空。
     *  <p>关掉 = 恢复原版行为（每 200ms 关一次，会继续闪）。 */
    public static boolean screenBanGuard = true;
    /** 【修1125】**看不见 = 选不中**（客户端，默认开）。
     *  <p>2026-12-07 20:10 局：悦灵被处决后客户端副本已摘除、模型与血条都不画了，
     *  玩家右键仍能对着那个位置发出交互包（服务端查无此人再丢掉）。
     *  根因是"渲染隐藏 / 血条隐藏"各自为政，没有一处管**准星拾取**：
     *  原版 {@code GameRenderer.pick} 只认 {@code isSpectator/isPickable}，
     *  不认识"我方判定为幽灵/已摘除"的副本。
     *  <p>本开关打开后：准星拾取（{@code GameRenderer.pick} 返回处）与
     *  {@code MultiPlayerGameMode.interact/interactAt/attack} 发包前，
     *  都按同一判据（已摘除 / 幽灵名或类型被压制 / 服务端无此实体）排除目标；
     *  玩家永久豁免，判据异常按可见放行。
     *  <p><b>刻意不含「屏蔽所有模组生物渲染」</b>：那个开关（v46）的产品语义是
     *  "画面不画、但还能盲打"，若也算进不可选中，一开它所有模组生物就打不到了。
     *  <p>关掉 = 恢复 v52 行为（看不见但仍能用原版射线选中它）。 */
    public static boolean pickInvisibleGuard = true;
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
    public static boolean klassGuard = false;
    /**
     * 【修412】类指针**还原**：把被换成第三方子类的关键对象，类指针改回原版类（默认开）。
     *
     * <p>四道安全闸（详见 KlassGuard#checkStrict）：①仅第三方类 ②仅“原版类的子类” ③仅 6 处客户端指针
     * ④同一位置最多 3 次（防拉锯）。关掉它则只告警不还原。
     */
    public static boolean klassGuardRestore = false;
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
    /**
     * 靶向·代码根除：清除「点名模组」的实体。
     * <p>【审查修复 P0-2 · 2026-12-01】默认由 true 改为 <b>false</b>：旧默认会在持剑时
     * 每 2 秒清掉周围 24 格内所有"非原版"实体，等于把整合包里别人养的宠物/村民/模组 Boss 一并抹掉。
     * 开启前必须同时在 {@link #purgeModBlacklist} 里点名目标模组。
     */
    public static boolean purgeForeignEntities = false;
    /**
     * 靶向·代码根除：摧毁「点名模组」的方块（半径 ≤16）。
     * <p>【审查修复 P0-2】默认由 true 改为 <b>false</b>；判据已从"类名非 net.minecraft"改为
     * "注册命名空间在黑名单内"。旧行为会把玩家用模组方块搭的建筑/机器每 3 秒拆一片，且不可逆。
     */
    public static boolean purgeForeignBlocks = false;
    /**
     * 【审查修复 P0-2】清场的**目标模组命名空间**，逗号分隔（例：{@code examplemod,anotheraddon}）。
     * <p>空字符串 = 不清任何模组（默认）。命名空间取自注册名（{@code ForgeRegistries} 的
     * {@code namespace}），不是类名前缀 —— 这样"是不是敌人"由用户点名，而不是"非我即敌"。
     */
    public static String purgeModBlacklist = "";

    /** 【审查修复 P0-2】{@code ns} 是否在 {@link #purgeModBlacklist} 内（大小写不敏感、容忍空格）。 */
    public static boolean purgeTargets(String ns) {
        try {
            if (ns == null || ns.isEmpty()) {
                return false;
            }
            String list = purgeModBlacklist;
            if (list == null || list.trim().isEmpty()) {
                return false;
            }
            for (String s : list.split(",")) {
                if (ns.equalsIgnoreCase(s.trim())) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }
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
     *  通用做法的八开关体系：**只提高、不降低**，不碰你手动关掉的普通功能开关。
     *  <p>【2026-10-21 · 默认档】默认从 2 降到 1，并把地板默认关掉；要极限请显式选「极限档」。 */
    public static int counterLevel = 1;
    /** 【第31轮修19】「移动体检」诊断：每秒打一行 客户端/服务端 状态（定位"动不了"用；默认开，查完可关）。 */
    public static boolean moveDiag = true;
    /** 【第31轮修22】虚空救援：超平坦/虚空世界里「半空卡死 4 秒」或「掉出平台」→ 自动拉回平台面。 */
    public static boolean voidRescue = true;
    /** 【修1143 · v59】禁止一切虚空拉回（默认开）：rescueFromVoid / y哨兵补满血 / 平台救援 全部早退，
     *  让没剑玩家能正常掉出世界死亡（用户 2026-12-09 21:45「不要虚空拉回了」）。持剑金身仍按档位否决死亡。
     *  设为 false 可恢复旧的拉回行为。 */
    public static boolean voidNoRescue = true;
    /** 【修1145 · v60】持我方剑可飞行（默认开）：持剑真人服务端授予飞行并同步客户端，剑离手即回收；
     *  与 AbilityBaseline 协调（持剑飞行豁免 mayfly/flying 还原）。关掉即恢复原版无飞行。 */
    public static boolean swordFlight = true;
    /** 【第31轮修23】位置追踪器：谁在改客户端玩家的坐标（打调用栈；自带上限，不刷屏）。 */
    public static boolean posTrace = true;
    /** 【第31轮修25】客户端玩家包围盒自愈：发现"零尺寸包围盒"就重建（零尺寸会让 collide() 吃掉位移）。 */
    public static boolean fixPlayerBox = true;
    /** 【第31轮修26】客户端位置补写：游戏自身没推进位置（位移≈0 但速度明显）时，用 final 的 setPosRaw 自己推进。 */
    public static boolean fixPlayerPos = true;
    /**
     * 【修1110】玩家漏 tick 补跑：{@code tickCount} 本 tick 没涨（实体 tick 段被第三方整体跳过）⇒ 当场补一次。
     * 双端都会做（客户端 {@code PlayerTickKeepaliveClient} / 服务端 {@code PlayerTickKeepaliveServer}）。
     * <p>12-05 16:43 局实证：对手把 {@code TimeDataHandler} 直接插进 {@code Minecraft/Level/ServerLevel}，
     * 玩家一进世界就"动不了"（坐标 3 分半一格没动、{@code move()} 0 次调用），但渲染与输入事件全正常。
     */
    public static boolean tickKeepalive = true;
    /**
     * 【修1110】卡死取证：位置 5 秒没变 ⇒ 强制在日志落一行「卡死现场」（含 玩家tick增量 / 世界tick增量 /
     * move 调用增量 / 输入轴 / 按键 / 界面 / 玩家类与实例 / 饥饿 / 死亡计时）。
     * <p>不受 {@code moveDiag} 开关影响（那局 {@code moveDiag} 是关的，才导致一条证据都没有）。
     */
    public static boolean tickForensics = true;

    // ------------------------------------------------------------------ 硬实力（剑）
    /** 无穷湮灭：处决一个目标后，自动波及半径内的其他敌人。 */
    public static boolean chainKill = true;
    /** 无穷湮灭半径（格）。 */
    public static volatile double chainRange = 4.0D;
    /** 斩杀闪电：手动处决时目标位置出现（纯视觉、不引燃）闪电。 */
    public static boolean slayLightning = true;
    /** 【修310】击杀闪电降量①：概率（0-100，默认 35 ⇒ 约三分之一的击杀才劈；100=每次都劈）。 */
    public static int slayLightningPercent = 35;
    /** 【修310】击杀闪电降量②：全局时间节流（毫秒，默认 1200 ⇒ 连杀时最多 1.2 秒一道）。 */
    public static int slayLightningMinMs = 1200;
    /** 【修447】击杀闪电照「外部模组」形态：每次击杀都劈 + 多道彩虹环绕（忽略概率/节流/去重）。 */
    public static boolean slayLightningBurst = true;
    /** 【修447】「对手模组形态」的道数（环绕目标，默认 3，间隔 120°）。 */
    public static int slayLightningBurstCount = 1;
    /** 【修449】击杀闪电是否“都劈在同一个点”（默认 true＝照对手模组实测形态；false＝环绕散开）。 */
    public static boolean slayLightningSamePoint = true;
    /** 【修447】击杀后「类型按住」时长（毫秒，默认 30 分钟 ⇒ 复活型目标本局内回不来）。 */
    /** 【审查 P0-1】**收尾类型连坐总开关**（默认 false）。
     *  关掉时：`KillFinish` 只清同 UUID 的重复幽灵，不做"全维度同 class 摘除"，也不写类型档案。
     *  打开时：仍受 `StoreSentinel` 的原版闸（`typeConsecrate` + 非 net.minecraft）约束。 */
    public static boolean killFinishTypeSweep = false;

    /** 【兼容补丁】**外部生物模组 同步数据 accessor 兼容层**（默认 **关**）。
     *  实测"替它分配 accessor"会撞 id（`Duplicate id value for 15`）⇒ 主修复改为
     *  **agent 侧把那 4 个 handler 封成空方法**（见 agent 的 `外部生物模组HandlerSeal`）。
     *  本开关保留作实验用途：开 = commonSetup 里尝试补建（可能撞 id，慎用）。 */
    public static boolean syncedDataCompat = false;

    public static volatile long killFinishHoldMs = 1800000L;
    /** 友军保护：自动斩杀（范围斩 / 连锁 / 清扫）跳过动物、村民、傀儡、水生 / 环境生物、已驯服宠物与命名生物。 */
    public static boolean safeSlay = true;
    /** 击杀回满血：每处决一个目标，攻击者立刻回满生命。 */
    public static boolean lifesteal = true;
    /** 攻击距离加成（格；0=关）。 */
    public static volatile double reachBonus = 2.0D;
    /** 移动速度加成（+x%；0=关）。 */
    public static volatile double speedBonus = 0.25D;
    /** 范围斩 / 清扫单次上限（默认 64；极限档显式拉到 256）。 */
    public static int sweepLimit = 64;
    /** 不死必杀：被处决但没死透的目标 → 每 0.4 秒补刀一次、最多 8 次，直到真正从实体表消失。 */
    /** 攻击零冷却：持剑时攻击蓄力始终满格（刀刀满伤害）。 */
    public static boolean zeroCooldown = true;
    /** 类型追猎（复活压制）：被处决过的实体类型，60 秒内在处置点附近出现的新个体 → 直接拦截。 */
    public static boolean typeHunt = true;
    /** 类型追猎半径（格）。 */
    public static volatile double typeHuntRadius = 64.0D;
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
    /** 【修1250】假玩家攻击默认开（用户要"真玩家和我方实体/靶子都能被剑攻击"）；关=不处理假玩家。 */
    public static boolean attackFakePlayers = true;
    /** 【修1250】是否允许攻击**真玩家**（默认开；左键/右键/连锁/命令都可命中真人）。关=真人免剑。 */
    public static boolean attackRealPlayers = true;

    // ---------------------------------------------------------------- 归零兽（审查修复 P0-4）
    /**
     * 归零兽单轮最多处理多少个目标。
     * <p>【审查修复 P0-4 · 2026-12-01】原来是硬编码 96（{@code MAX_TARGETS_PER_PULSE}），
     * 配合"每 20 tick 一轮、无总轮次上限"＝ 96 只/秒、全维度、且目标无法用 /kill 清除。
     * 现在改为可配置，默认 16。
     */
    public static int annihilateMaxPerPulse = 16;
    /**
     * 归零兽只清**敌对生物**（{@code Enemy}：僵尸/骷髅/苦力怕/敌方模组怪…），
     * 不碰动物、村民、宠物、商人（默认 true）。
     * <p>关掉它 = 回到"除玩家与我方外全清"的行为，请自行承担后果。
     */
    public static boolean annihilateHostileOnly = true;
    /**
     * 释放者离线超过该秒数 ⇒ 归零兽自动退场（默认 300 秒）。
     * <p>防"召出来的人退了、兽还在全维度清场且谁也清不掉"。设为 0 = 不自动退场。
     */
    public static int annihilateOwnerTimeoutSec = 300;

    /** 【修925】是否允许**降级换类攻击**（把目标 klass 换成父类，让它自己的防御方法失效）。 */
    public static boolean classDowngrade = false;
    /** 【修926】是否允许**孪生类替换**（换成我方孪生类：die 直接移除、isDeadOrDying 恒 true）。 */
    public static boolean classTwinSwap = false;

    /** 【修927】是否允许**按需 retransform**（请求 agent 立刻把对手类的方法整替成默认返回）。 */
    public static boolean onDemandSeal = true;
    /** 【修928】是否允许**按需 redefineClasses**（比 retransform 更硬，物理替换字节码）。 */
    public static boolean onDemandRedefine = true;

    /** 【修930】是否允许**堆扫描兜底**（找不到静态入口时遍历对象图找账本）。 */
    public static boolean heapHunt = true;

    /** 【修922】是否**自动填** agent 的「结构全返回」目标名单（只填名单，不替你开总开关）。
     *  <p>【20261225】全局全返回（{@link #allReturnEnabled}）/全局软空壳（{@link #echoSoftShell}）/agent 运行期
     *  allReturnAuto=true 时<b>不填</b>：避免把纯自动目标写进 structuralTargets 变成“显式目标”，
     *  绕过 agent 的“自动目标不剥读血/判死覆写”护栏。 */
    public static boolean allReturnAutoTargets = true;

    /** 【修1250】是否允许攻击**我方生物**（剑灵/召唤物/靶子；默认开）。注意：普通自家实体（归零兽/剑灵）
     *  仍需潜行才打（修969 防误杀）；TestDummy 测试靶永久豁免、直接可打。关=自家实体全免剑。 */
    public static boolean attackOwnEntities = true;
    // ------------------------------------------------------------------ 第31轮修33：通用压制/反击
    /** **通用压制击杀**：被处决却没死透的实体 → 压制期内持续按"阶梯"处理（不认名字，只认 UUID）。 */
    public static boolean suppressKill = true;
    /** 压制期秒数（超时自动放行）。 */
    public static int suppressSeconds = 12;
    /** 【车45AV · 修543】**拆线程开关**（默认关）：开＝旧行为（每 10 秒按可疑线程名扫描并 interrupt）；关＝**只记账不打断**（去掉对手线程反复重建的 churn）。 */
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
     * 【第32轮修85】**语义击杀**（借鉴通用做法 的 coremod 手段）：被我们**亲手处决过**（或类型被连坐）的实体，
     * 在 {@code getHealth()=0 / isAlive()=false / isDeadOrDying()=true} 上统一汇报"已死"——
     * 原版 AI、渲染、以及对手自己的"保护 / 复活"逻辑都会认为它死了。
     * <p>只对"我们亲手处置过"的生效（客观判据），玩家绝不受影响；我们自己读写目标时自动放行。
     */
    public static boolean semanticKill = true;
    /**
     * 【第32轮修89】**命令解锁**（默认开）：第三方 mod 有可能在你敲命令时把命令整个取消
     * （实测：外部模组mod 在"服务器负载重 / 命令来自其它模组"时会 {@code setCanceled(true)}，
     * {@code /say} 等会直接"没反应"）。开着：我们在**最低优先级**再查一次，把被取消的命令恢复。
     */
    /**
     * 【第32轮修90】**顽固清扫**（默认开）：被处决/被连坐的目标，除常规手段外再做三件事：
     * ①把"数值等于旧血量"的字段改写 0（血藏在自己字段里也改）②它自己类的 boolean 旗标全置 false
     * ③把它从自己类的静态存活名单里摘掉。通用做法：Traversal/SetAllBooleanField/外部实体Remover 组合拳；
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
    public static volatile double swordTierDamage = 20.0D;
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
    /** 【第32轮修101】剑·底层重定义：剑 = 全能工具（∞挖掘速度 + 一切方块都是"正确工具"⇒都可挖掉）。通用做法。 */
    public static boolean swordOmniTool = true;
    /** 剑·溢出属性：主手 five attributes 全部 +∞（攻击伤害/攻速/幸运/实体距离/方块距离，通用做法某剑类模组）。 */
    public static boolean swordOverflowAttributes = true;
    /** 【第32轮修101】剑·自我本源：掉出去的剑不销毁（防爆/防火/防仙人掌；加入世界即免疫 + 每 2 秒维护）。通用做法的物品永存。 */
    public static boolean swordDropGuard = true;
    /** 【第32轮修101】剑·因果断绝：持剑时把附近射来的箭/投掷物原路弹回（算你的）。通用做法的 ArrowReflector。 */
    public static boolean swordArrowReflect = true;
    /** 【第32轮修102】剑·锁定目标：持剑 + 潜行时自动锁定 12 格内最近敌人并把视角平滑拧过去。通用做法的 LockOnManager。 */
    public static boolean swordLockOn = true;
    /** 【第32轮修102】剑·跳跃无敌帧：跳跃后 10 tick 内免伤（受击事件层取消）。通用做法的 Untouchable。 */
    public static boolean swordJumpGuard = true;
    /** 【第32轮修102】剑·处决必掉：处决「写 0 血仍读回 > 0」的架空目标时，手动补跑一遍掉落表 + 经验（专治「死了不掉东西」）。通用做法的 forceDropLoot。 */
    public static boolean swordForceDrop = true;
    /** 【第32轮修104】剑·光束轨迹：处决命中时从玩家到目标画一道粒子光束 + 命中环（通用做法的外部武器·终途；纯表现，自动节流）。 */
    public static boolean swordBeamFx = true;
    /** 【第32轮修104】剑·掉落/经验倍率（1~5）：处决必掉补跑时按倍率抽 N 次 + 经验×N（只作用于「补跑」部分；1=关）。通用做法的 ×5。 */
    public static int swordDropMultiplier = 1;
    /** 【第32轮修104】剑·信息归寂：用剑挖掉的方块 → 掉落直接飞进背包（通用做法的 STARLIGHT_RE）。 */
    public static boolean swordDigPickup = true;
    /** 【第32轮修105】幽灵渲染隐藏：被处决过的目标名字若还在客户端渲染（残留/被重加），取消它的实体渲染 + 名牌（通用做法的 RenderHideHandler）。 */
    public static boolean ghostRenderHide = true;
    /** 【车45FE · 修621】全体实体客户端副本守望（服务端侧补发）；默认开。 */
    public static boolean clientCopyWatch = true;
    /** 【第32轮修105】清自定义同步数据：处决时把目标「非原版」的 int/float 同步数据值写 0 并广播（通用做法的 clearExternalEntityData）。 */
    public static boolean scrubCustomData = true;
    /** 【第32轮修106】剑·命中碎片：处决/命中时从目标身上炸出一圈碎片粒子（通用做法：外部防打击实现体素剑的 Shard 碎片爆散；自动节流）。 */
    public static boolean swordShardFx = true;
    /** 【第32轮修106】剑·守卫光球：持剑时长出 3 颗光球环绕你，每 2 秒自动处决 10 格内最近的敌人（通用做法：外部防打击实现暮光剑的 5 魔法球）。 */
    public static boolean swordGuardOrb = true;
    /** 【第32轮修107】血量哨兵：带剑时，血量被外部异常改写（≤0 但没死 / NaN / 越界）→ 立即回满 + 记账（通用做法：外部防打击实现的防打击体系思路）。 */
    public static boolean swordBloodSentinel = true;
    /**
     * 【第32轮修114】剑 · 蓄力时序删去斩（默认开）：持剑**按住右键** = 举剑（原版格挡姿态）+ 把周围
     * 非玩家实体「停住」（tick 短路 → AI / 物理 / 全部代码停摆）；**松开** = 发动形而上否决。
     * 潜行时按住 = 同样时序删去，松开 = 含玩家的连坐处决（PVP）。关掉则恢复旧「按下即斩」。
     */
    public static boolean swordStall = true;

    /** 【修960】时停期间是否冻结客户端视觉层（雨/云、光照更新、贴图动画、拾取动画、实体渲染插值）。
     *  <p>只影响观感，不改服务端 tick/攻防；默认开，卡顿时可关。 */
    public static volatile boolean swordStallVisualFreeze = true;

    /** 【修937】时停半径是否对齐攻击半径（外部审计：16 vs 64 的空间错配）。 */
    public static boolean stallMatchAttackRange = true;

    /** 【20261223 · 加强时停】时序删去是否冻结范围内的其它玩家（持剑者本人永不冻结；默认开）。
     *  关 = 只冻结非玩家实体（旧行为；避免误冻联机队友/其它玩家客户端）。 */
    public static boolean swordStallFreezePlayers = true;

    /** 【20261223 · 加强时停·参考 某剑类模组】时序删去是否冻结整个维度（默认开）。
     *  开 = 同维度内所有非持剑者实体（含远处 Boss/掉落物/箭/其它玩家）全部停 tick（与寂爱之刃时停同口径）；
     *  关 = 只冻结持剑者周围 swordStallRadius（或 specialRange）范围内的实体（旧半径模式）。 */
    public static boolean swordStallWholeDimension = true;

    /** 【修918】松开右键/切换武器后，时停再保持多久（毫秒）。 */
    public static int swordStallAfterSwitchMs = 4000;
    /**
     * 【654d】剑 · 右键全维度清除（默认开）：
     * 蓄力松开右键时，先按原逻辑做半径斩杀，再对**该维度所有已加载实体**（等价于
     * {@code /forge entity list} 能列出的）做分帧清除，含掉落物 / 箭 / 船 / 画 / 方块实体载体等非生物。
     * 真玩家与自家实体永不处理；关掉则退回原半径行为。
     */
    public static boolean swordRightClickAll = true;
    /** 【20261222 · 建议 7.6】剑释放（松开右键）是否跨维度清场：默认沿用历史行为 true；可关成只清当前维度。 */
    public static boolean swordReleaseCrossDimension = true;
    /** 【20261222 · 建议 7.6】剑释放单次快照上限（0 = 不设上限；默认 4096，防极端实体数拖死 tick）。 */
    public static int swordReleaseMaxTargets = 4096;
    /** 【20261222 · 建议 7.6】剑释放是否同时清掉落物/经验球。 */
    public static boolean swordReleaseClearItems = true;
    /** 【20261222 · 建议 7.6】剑释放是否同时清第三方方块实体载体。 */
    public static boolean swordReleaseClearBlockEntities = true;
    /**
     * 【654e】右键全维度清除·强度档（0=普通 / 1=强，默认 1）。
     * <p>普通 = 每个生物只调一次 {@link BaneCore#execute(Entity, Player)}，非生物 discard + purge，不复核；
     * 强 = 每批末复核（{@code isRemoved()/level.getEntity(id)==null}），未清除的目标升级到既有强杀链
     * （KillService.eraseAndReport → Suppressor.escalate → Suppressor.register），并汇总升级/失败数。
     */
    public static int swordRightClickPower = 1;
    /** 【第32轮修114】时序删去半径（格）：按住右键时被「停住」的范围。 */
    public static volatile double swordStallRadius = 16.0D;
    /** 【第32轮修114】最长蓄力（秒）：按住右键最多停多久，到点自动发动。 */
    public static volatile double swordStallSeconds = 300.0D;   // 【20261223】默认 60→300 秒；按住右键期间还会自动续期（不再到点失效）
    /**
     * 【第32轮修135】剑 · 时序删去格挡「防砍」（通用做法Guard，默认开）：
     * 时序删去举剑中被**正面**攻击 → 取消伤害 + 弹刀演出（音效 / 横扫粒子 / 挥手）
     * + 把攻击者「停住」（普通 1.5 秒；衔尾裁决 3 秒）。
     */
    public static boolean swordParry = true;
    /** 【第32轮修135】格挡冻结（秒）：普通格挡把攻击者停住多久（完美 = 双倍）。 */
    public static volatile double swordParryFreezeSeconds = 1.5D;
    /** 【第32轮修135】衔尾裁决窗口（秒）：进入时序删去后这么久内被攻击 = 衔尾裁决（双倍冻结 + 1 秒无敌）。 */
    public static volatile double swordParryJustSeconds = 0.6D;
    /** 【20261226】衔尾反击：完美格挡（衔尾裁决窗口内）时，对 16 格内的非玩家攻击者自动发动一次处决链。 */
    public static boolean swordParryRiposte = true;
    /** 【第32轮修171/183】蓄力举剑（默认开）：按住右键时把剑举到身前的“格挡姿态”客户端动画；关 = 不出姿态（格挡机制本身保留）。 */
    public static boolean swordBlockAnim = true;
    /** 【第32轮修183】被击弹刀脉冲（默认关）：举剑时被正面攻击 → 剑向上猛挑一下的演出；关 = 无被击动画。 */
    public static boolean swordParryPulse = false;
    /** 【第32轮修188】剑自恢复（默认开）：剑被清/丢失（附近无掉落）→ 1 秒内补发一把。 */
    public static boolean swordRefill = true;
    /**
     * 【学第三方模组 + funny · 按回去】剑在背包任意格时，每 tick + 独立 30ms 守护线程强行按回安全态：
     * 满血 20 / revive / dead=false / 死亡受伤计时归位 / canUpdate / invisible=false /
     * 清火补氧清摔落 / 饱食 20 / abilities invulnerable+mayfly+mayBuild+instabuild。
     * <p>三路驱动：① 剑自身 inventoryTick（不依赖 Forge 事件）② BaneGuard 玩家 tick
     * ③ 30ms 守护线程经 server.execute 回主线程（防事件总线被摘）。缺剑时复用 swordRefill 防复制补剑。
     * <p>安全/研究/防御总闸关/观察档自动让路；AbilityBaseline 在按回期间跳过 abilities 审计。
     * 不照搬改名/经验MAX/吸收MAX/换类等破坏性副作用。
     */
    public static volatile boolean swordPressBack = true;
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
     * 【修653】**现代控制台皮肤**（沿用 wanyueUi 键，默认 **true**）：
     * 「石墨底 + 青紫导航 + 清楚分组 + 手机大字」，并**优先于** {@code vanillaUi}
     * （理由见 {@link com.terminalbane.client.ui.WanyueSkin} 类注释：新版本装上去就该看见新界面，
     * 不能被上一轮留下的 {@code vanillaUi=true} 悄悄挡掉）。
     * <p>关掉它 = 回到原版控件皮肤（{@code vanillaUi}）或终端·全息皮肤。
     */
    public static boolean wanyueUi = true;
    /**
     * 【修653】**控制台文字放大档位**（0..3 ⇒ 1.00 / 1.15 / 1.30 / 1.45，新配置默认 2）。
     *
     * <p>手机优先：新配置用 1.30 倍，已保存的字号选择保持；布局为放大后的文字留出空间。</p>
     *
     * <p>只影响婉月皮肤；旧皮肤的绘制不经过 {@code WanyueSkin.text}，不受它影响。</p>
     */
    public static int wanyueTextScale = 2;

    // ========================================================== 【修651】界面配色（可调）
    //
    // 用户 2026-10-29 要求「让界面可以调节各种颜色」，并附了一份 AI 对当前截图的外观评价：
    //   ① 顶部状态栏（Mem/FPS）对比度极低、几乎看不清；
    //   ② 左侧菜单深灰字压浅灰底，对比度偏弱；
    //   ③ 字重太细、层级不明显（标题/副标题/正文/选项字号差不够）。
    // 前两条正是「颜色可调」要解决的：这些值原来是 WanyueSkin 里的 static final 常量，
    // 用户改不了，我也只能每次凭判断调 —— 所以改成配置项，界面里直接拖。
    //
    // 存储格式：**十进制 int，ARGB**（0xAARRGGBB）。选十进制而不是十六进制字符串，是因为
    // properties 里写 `0xFF2B3037` 这种会被当成字符串，而 Intent 解析不认前缀；十进制最省事。
    /** 【修653b】旧默认配色迁移的公开桥（实现留在 BaneConfigIO；这里只是同包转发，
     *  避免 client.ui 直接依赖包级可见的 IO 类，也避免 core→client 倒挂）。 */
    public static boolean migrateLegacyUiPalette(java.util.Properties properties) {
        return BaneConfigIO.migrateLegacyUiPalette(properties);
    }

    // 修653 默认石墨青紫；完整旧默认可迁移，任意一项自定义均保持（见 UiPalette.migrateLegacyDefaults）。

    /** 修653：石墨底，保留 ARGB 自定义。 */
    public static int uiPanelColor = 0xFA171B24;
    /** 安静但清楚的石墨描边。 */
    public static int uiPanelBorderColor = 0xFF3B465B;

    /** 主文字：冷白。 */
    public static int uiTextColor = 0xFFF1F5FC;
    /** 次文字：浅蓝灰。 */
    public static int uiTextDimColor = 0xFFC4CEDD;
    /** 辅助文字：仍保持深底可读。 */
    public static int uiTextMutedColor = 0xFF9AAAC0;

    /** 主操作：紫色，alpha 由控件给定。 */
    public static int uiAccentColor = 0x007363CD;

    /** 当前导航：青色暗底。 */
    public static int uiTabSelectedColor = 0xFF233F4B;
    /** 悬停导航。 */
    public static int uiTabHoverColor = 0xFF293345;

    /** 未开启轨道。 */
    public static int uiTrackColor = 0xFF48556B;
    /** 滑钮。 */
    public static int uiKnobColor = 0xFFF1F5FC;

    /** 状态/搜索容器底。 */
    public static int uiSearchColor = 0xFF222B39;


    /**
     * 【第32轮修86】**流畅模式**（默认 **true**）：界面/提示卡保留静态外观，砍掉"每帧都在烧 GPU"的部分——
     * <ul>
     *   <li>提示卡：旋转背景三份 → **1 张静态小图**；双环采样 72 步/半环 → **28 步**；描边渐变换成纯色；分隔线 32 段 → 12 段；</li>
     *   <li>所有渐变换成纯色底板（{@link com.terminalbane.client.ui.RoundedRectRenderer} 内部统一退化）。</li>
     * </ul>
     * 想要满特效：把它关掉即可（回到修85 之前的画法）。
     */
    public static boolean uiSmooth = true;
    /** BANE_SWORD 选择我方高分辨率星空与辉光贴图变体。 */
    public static boolean fancySword = true;
    /** 【修264 主攻】断罪补显条：HUD 快捷栏被吞槽时帧末层自绘补显（GUI 有剑/HUD 空的保底）。 */
    public static boolean hudRescue = true;
    /** 【修247】着色器懒加载：只注册当前配置真用得上的（剑层按 fancySword、剑闪电按 swordLightning、雷 shader 按 hitLightningUseType）；false=全量注册。 */
    public static boolean shaderLazyLoad = true;
    /** 【第31轮修70】剑身闪电层（仿 外部模组 的剑闪电；贴图当 mask，电弧由 core shader 算）。 */
    public static boolean swordLightning = true;
    /** 【第31轮修75】剑身“深空底”：把剑体本身画成星空（照它家 cosmic_neo 的 mask 画法）。 */
    public static boolean swordSpace = true;
    /** 【第31轮修70】鼠标悬停渲染：物品格上的旋转电弧光环 + 提示卡外圈光环。 */
    public static boolean swordHoverArc = true;
    /** 【第31轮修71】命中即劈闪电（仿 外部模组 的 FoxBlade#summonLightningBolts）。 */
    /** 【第31轮修72】提示卡背景的“星空/宇宙底纹”（仿 外部模组 的 cosmic 层；GUI 里程序化画）。 */
    public static boolean tooltipCosmic = true;
    public static boolean hitLightning = true;
    /** 【第31轮修71】每次命中召唤几道（1~8）；【第32轮修137】完全照对手模组 = 每次 1 道。 */
    public static int hitLightningCount = 1;
    /** 【第31轮修71】闪电是否只做视觉（true=不造成伤害、不点火/下雨天也不引雷）。 */
    public static boolean hitLightningVisualOnly = true;
    /** 【第31轮修74】命中闪电的配色（useType）：0=主题色 1=青白 2=紫罗兰；【第32轮修138】3=动态彩虹（shader）4=金色（shader，照抄对手模组 cosmic_gold）。 */
    public static int hitLightningUseType = 3;
    /**
     * 【第32轮修137】命中雷电的连闪次数（完全照抄「外部模组」= 30，0=原版 1~3 次）：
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
     *   <li>{@code HEALTH_CHANGE}：**改血** —— 命中即同时做 strike 全量写血与 strikePin 起钉/读锁，
     *       随后走完整处决链但跳过底层强摘；每 tick 持续写 0，读锁让 getHealth/isAlive 读取归零，
     *       死因按血量归零。旧的 HEALTH_ONLY（只写一次）/ HEALTH_PIN（只钉）已合并到本模式。</li>
     * </ul>
     */
    public static volatile LeftClickMode leftClickMode = LeftClickMode.EXECUTE;

    /**
     * 【CR85x3 · 2026-10-24】血量**读写接管**（单一真值源）：
     * 打开后，被「改血」起钉的实体，其 getHealth/setHealth/heal/isAlive/isDeadOrDying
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
        /**
         * 【20261224 · 统一改血】命中即做「strike 全量写血 + strikePin 起钉/读锁」：当刀全量写血落 0，
         * 并登记持续钉血（每 tick 写 0 + 读锁遮住 getHealth），随后走完整处决链但跳过底层强摘，
         * 使死因按血量归零。旧的 HEALTH_ONLY / HEALTH_PIN 已合并到本模式。
         */
        HEALTH_CHANGE;

        /**
         * 解析模式名（配置/旧桥 action 兼容）：{@code HEALTH_ONLY}/{@code HEALTH_PIN} 等旧名一律映射到
         * {@link #HEALTH_CHANGE}；无法识别返回 null。
         */
        public static LeftClickMode parse(String raw) {
            if (raw == null) {
                return null;
            }
            String s = raw.trim().toUpperCase(java.util.Locale.ROOT);
            if (s.isEmpty()) {
                return null;
            }
            if ("HEALTH_CHANGE".equals(s) || "HEALTH_ONLY".equals(s) || "HEALTH_PIN".equals(s)
                    || "HEALTH".equals(s) || "ONLY".equals(s) || "PIN".equals(s)) {
                return HEALTH_CHANGE;
            }
            if ("EXECUTE".equals(s) || "FULL".equals(s)) {
                return EXECUTE;
            }
            try {
                return LeftClickMode.valueOf(s);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
    /** 【2026-10-21 · 评审 P0-2】攻击总闸：false ⇒ 左键/右键/蓄力/自瞄/连锁/死卡全部让路（原版行为）。
     *  <p>这是 {@code MetaSwitches.combat(false)} 真正落地的键；只关其中一个子键不会误伤其它路径。 */
    /** 【CR85e · 可见性】总闸一律 volatile：TAB 里切完，mixin/包闸/tick 线程下一次读就必须看见（不再是"改了半天没生效"）。 */
    public static volatile boolean combatMaster = true;

    /**
     * 【修402 · 20261225 改回一键全局】我方「全局全返回（All-Return）」总开关。
     * <p>开关方式：控制器<b>右键</b> / G 键 / K 界面【常用】或【审计】页 —— <b>一键全局开/关</b>。
     * 开：对所有已加载外部模组类（含隐藏类，由 agent 清隐藏位后重转换）启用结构全返回；关：恢复被自动改写的类
     * 并清空显式 {@code structuralTargets}。本开关<b>不</b>通过 {@code echoSoftShell} 做全局（软空壳在全局拦截页单独开，
     * 关闭本开关时会把它清掉）。【20261227 热修】**默认关**：启动时只按配置文件同步（不再强制开启）；
     * 需要时玩家用 G / 控制器右键 / K 界面显式打开，下一局按该配置恢复。
     * 原因：全局自动全返回会把第三方 Mixin 插件/MixinExtras/渲染基建一起压平，导致字体/UI 异常与
     * 渲染优化模组的 WorldSlice 类加载失败（NoClassDefFoundError）；基础设施护栏见 agent 侧。
     * <p>单目标施放仍保留：控制器/剑左键命中时按 {@link #allReturnStructuralTargeting} 登记显式结构目标或走实例/回落。
     */
    public static volatile boolean allReturnEnabled = false;

    /**
     * 【20261223 · 通用全局拦截】全局软空壳（通用软空壳/全返回/敌方方法清理）：
     * 开 ⇒ agent allReturnAuto + structuralMode=ALL，对所有第三方 mod 类按结构全返回白名单封方法体；
     * 关 ⇒ 恢复 V,Z 模式并按原「全返回开关」状态恢复。默认关。
     */
    public static boolean echoSoftShell = false;

    /** 【20261223】全局全局 Mixin 处理器抹除（handler$/mixin$/foreign$，含原版宿主；agent globalMixinStrip）。默认关。 */
    public static boolean echoGlobalMixinStrip = false;

    /** 【20261223】全局全局事件闸门（每 500ms 摘除 EVENT_BUS 上非框架/非我方监听）。默认关。 */
    public static boolean echoGlobalEventGate = false;

    /** 【20261223】全局全局调用剥除一键预设（强制 reflectGuard/fileGuard/thread/exit/Unsafe 等基础守卫）。默认关。 */
    public static boolean echoGlobalCallStrip = false;

    /** 【20261223】处决时把目标实体类继承链上的所有实例 boolean 字段置 false（全局拦截 writeBooleanFields；较激进）。默认关。 */
    public static boolean scrubEntityBooleans = false;

    /** 【20261223】全局 datapack 空 key 守卫（DataPackRegistryEvent.NewRegistry 空 ResourceKey/Codec 直接跳过）。默认关。 */
    public static boolean echoDatapackNullGuard = false;

    // ===== 【20261224 · task-11】完整全局拦截（某外部实现 重构对等；默认开，可逐项关） =====
    /** 【20261224】通用 clinit 异常兜底：第三方类静态初始化（<clinit>）异常吞掉并继续加载。默认开。 */
    public static boolean echoClinitCatch = true;
    /** 【20261224】通用 FML 构造/事件异常兜底：全局吞掉 FML 构造/事件/方块烘焙（block-bake）异常并继续。默认开。 */
    public static boolean echoFmlSink = true;
    /** 【20261224】通用模型缺件兜底：客户端模型取不到/异常时回落空 ModelPart（ModelFallbackSupport）。默认开。 */
    public static boolean echoModelFallback = true;
    /** 【20261224】通用字段写入保护：agent 在第三方类里剥除对 MinecraftForge.EVENT_BUS 与 Entity.removalReason 的写入。默认开。 */
    public static boolean echoFieldProtect = true;
    /** 【20261224】通用循环观察：agent 周期性采样线程栈，对疑似死循环告警（杀线程默认关闭）。默认开。 */
    public static boolean echoLoopGuard = true;

    /** 【修402】全返回档位：1=只压 void（隐蔽） 2=void 优先托管父类/接口实现（AllSuper，修705） 3=所有方法（彻底） 4=合法全返回（所有重写方法回退父类/接口实现，学第三方模组 某外部实现）。 */
    public static int allReturnLevel = 1;

    /**
     * 【修710】全返回控制器（{@code terminalbane:allreturn_controller}）总开关，默认开。
     * <p>关掉后物品只剩“已被配置关闭”的提示，不切换开关、不施放——
     * 研究档需要一件“无副作用”的物品做 A/B 对照时用它；也会挡住误触。
     */
    public static volatile boolean allReturnControllerEnabled = true;

    /**
     * 【修711】控制器**左键实体**时的回落（默认开）。
     * <p>全返回对实体是禁用的（修426：换 Twin 类 ⇒ 渲染/序列化强转 CCE，2026-09-26 实机崩过）；
     * 关掉回落就只剩"不适用"提示，左键等于空放。开着则按修426 的原话「已交常规处决链」——
     * 调用 {@link com.terminalbane.core.BaneCore#execute} 走与剑同一条处决链（不换类、不崩）。
     */
    public static volatile boolean allReturnControllerEntityFallback = true;

    /**
     * 【新增 · 2026-12-13 / 加强版】背包**死亡物品**总开关（{@code terminalbane:death_tick_item}）。
     * <p>物品在背包里时把**持有者自己**打进死亡链（对标对手“第三方覆盖层物品”但更狠）；
     * 右键切换开关并落盘。只伤持有者，不打其他玩家/生物。**全档位生效**。
     */
    public static volatile boolean deathTickItemEnabled = true;

    /** 背包死亡物品的自伤周期（毫秒），默认 0 = 每次 tick 回调都触发。 */
    public static volatile long deathTickItemPeriodMs = 0L;

    /** 【加强】背包死亡物品禁止被玩家自己丢弃/清包丢掉（Q 与 dropAll），默认开。 */
    public static volatile boolean deathTickItemNoDrop = true;

    /**
     * 【修712·实验】**实体全返回实验开关**（默认 **false**，高危）。
     * <p>打开后控制器左键实体会把该类临时加进 {@link com.terminalbane.core.AllReturn} 的实验白名单，
     * 让 {@code silence()} 真正对实体换 Twin 类——用来复现/验证修426 的 CCE 结论。
     * <p>⚠ 换实体类会让渲染器/存档/网络序列化强转回原类 ⇒ 极可能**崩客户端**（2026-09-26 实崩）。
     * 只影响控制器这一条入口；剑/清场等路径仍受修426 硬闸。重启/退世界自动清空白名单。
     */
    public static volatile boolean allReturnEntityExperiment = false;

    /**
     * 【修713】**控制器左键实体 → 登记 agent「结构全返回」**（默认开）。
     * <p>不是换类（修426/712 已证会崩），而是把目标**类名**写进 agent 的 {@code structuralTargets}
     * 并打开 {@code allReturnStructural}：agent 对该类的 **void/boolean 方法**在字节码层恒返回默认值。
     * <p>代价（必须知道）：**类级** —— 同类所有实例一起哑火；位置/血量/UUID 这类返回值不动（所以不会出现
     * 23:22 局那种“服务器同步拿到 null 位置”的 NPE）。潜行 + 左键实体 = 撤销该类登记。
     */
    public static volatile boolean allReturnStructuralTargeting = true;
    /** 【第32轮修139】左键击中**任何实体**（含掉落物 / 经验球 / 船等原版"打不到"的目标）→ 清除 + 雷电（通用做法左键）。 */
    public static boolean leftClickHitAny = true;
    /** 【第32轮修139】时序删去斩·净场动画：松开右键时清空全屏粒子（照抄「外部模组」右键松开的 attackParticle 效果）。 */
    public static boolean swordStallClearFx = true;
    /** 兼容旧键：右键蓄力期间不再攻击，现行语义为松开右键才攻击；默认关闭避免误杀。 */
    public static boolean swordYaHoldPurge = false;
    /** 【第32轮修146】右键按住·对手模组式全清的单次上限（保险阀）。 */
    public static int swordYaHoldPurgeLimit = 200;
    /** 【第32轮修146】右键按住·粒子净空（照抄「外部模组」按住期间每 tick clearParticles）。 */
    public static boolean swordYaHoldClearFx = true;
    /** 【第32轮修146】左键挥剑·100 格广播攻击包（照抄「外部模组」onEntitySwing）。 */
    public static boolean swordSwingBroadcast = true;
    /** 【P1 · 2026-10-19】挥剑广播的最大半径（格）。原实现写死 100 格且对**所有**活体发包，
     *  单机是刷屏、多人是必踢；现在只对最近的一小批目标发，并且只在单机生效。 */
    public static volatile double swordSwingBroadcastRange = 32.0D;
    /** 【P1 · 2026-10-19】挥剑广播的单次最多目标数（保险阀；原实现无上限）。 */
    public static int swordSwingBroadcastMax = 16;
    /** 【P1 · 2026-10-19】蓄力全清的最大半径（格）。原实现写死 500 格 = 每 tick 对全维度实体做 AABB 查询，
     *  是已知“卡 tick”事故的同族风险；默认收到 32 格，需要更远时自己调大（极限档 256）。 */
    public static volatile double swordYaHoldPurgeRadius = 32.0D;
    /** 【P1 · 2026-10-19】蓄力全清每 tick 的时间预算（ms）。到点就收手，剩下的留给下一 tick（防单 tick 卡死）。 */
    public static int swordPurgeBudgetMs = 2;
    /** 【P1 · 2026-10-19 · 对照模式】剑只当普通武器：不处决、不免疫、不免死、不补剑、不加光环。
     *  <p>用途：研究台做 A/B 对照时必须能“正常死、正常挨打”，否则任何测试都在“打不死的靶子”上做，
     *  分不清是对手扛住了还是自己不会死。默认关。 */
    public static volatile boolean labMode = false;

    // ------------------------------------------------------------------ 2026-10-19 晚 · 加强档（D1/D2）
    /** 【D1】剑契：最后一次确认“身上有剑”后，**额外**维持金身多少秒（剑被清后不再瞬间裸奔）。0=关。 */
    public static volatile double swordPactSeconds = 20.0D;
    /** 【D1】剑契总开关：关掉即退回“只看背包里有没有剑”。 */
    public static boolean swordPact = true;
    /** 【CR85 · 取长补短】剑契·本局绑定：拿过一次剑 ⇒ 本局一直算“自己人”（外部模组 的等价物）。
     *  <p>默认开；关掉退回“最后持剑 N 秒”的旧行为。 */
    public static boolean swordPactSticky = true;
    /** 【CR85】右键点实体也走处决入口（外部模组 的“任何交互都是入口”）；关掉右键只走原版交互。 */
    public static boolean swordInteractKill = true;
    /** 【CR85】收尾·硬移除：补移除包 / EntityLeaveLevelEvent / 假玩家血量包（外部模组 的收尾冗余）。 */
    public static boolean killFinishHard = true;
    /** 【CR85】收尾·伪造死亡事件：只在非玩家目标上 post LivingDeathEvent（默认关：会惊动其他模组）。 */
    public static boolean killFinishEcho = false;
    /** 【D2·修1136】防御档位：0=金身（全免疫，默认）；1=护盾池（可被打穿，破盾有脆弱期）；2=不免疫（普通武器）。 */
    public static int damageMode = 0;
    /** 【D2】护盾池上限（点）。仅在 damageMode=1 生效；默认 80，极限档仍可调高。 */
    public static volatile double shieldPoints = 80.0D;
    /** 【D2】护盾每秒回复（点/秒）。 */
    public static volatile double shieldRegen = 12.0D;
    /** 【D2】破盾后的脆弱期（秒）：这期间金身/护盾**都不生效**，伤害按原版结算。 */
    public static volatile double shieldBreakSeconds = 2.0D;
    /** 【D2】破盾后多久开始回盾（秒）。 */
    public static volatile double shieldRefillSeconds = 5.0D;
    /** 【第32轮修153】剑·绝对观测（通用做法：外部防打击实现激光技能）：持剑且 32 格内有敌 → 每 3 秒自瞄一发（粒子柱 + 处决）。 */
    public static boolean swordLaserBeam = true;
    /** 【第32轮修153】剑·公理改写（通用做法：外部防打击实现风暴虹吸护盾）：处决充能 → 满 200 激活 10 秒（吸收 + 风暴回击 + 粒子环）。 */
    public static boolean swordStormShield = true;
    /** 【第32轮修154】攻击者账本（通用做法生命实现 AttackerKill 的记账面）：记录“谁攻击了我方玩家”（情报，供体检显示）。 */
    public static boolean attackerLedger = true;
    /** 【第32轮修154】玩家数据写守卫（通用做法生命实现 血量劫持的反面）：第三方写“我方玩家的同步数据” → 取消 + 记账。 */
    public static volatile boolean dataWriteGuard = true;
    /** 【修687】世界原点固定生成点闸：第三方实体被"空投"到 (0, 40..100, 0) 附近 ⇒ 拒绝加入世界。
     *  <p>为什么要有它（反编译实证，见 docs/74）：对手模组的生物蛋**不看鼠标位置**，
     *  永远在 {@code (0, 70 + yOffset, 0)} 生成召唤物（帕姆 = (0,67,0)）。正常生成蛋/召唤物
     *  都落在玩家眼前几格内，只有这种"固定坐标空投"会落在离所有玩家很远的原点柱上。
     *  <p>默认开。若你确实要在原点柱上生成第三方实体（做实验），把它关掉即可。 */
    public static volatile boolean anchorSpawnGuard = true;
    /** 【车45CY · 修573】同步槽类型守卫：任何写入者的值类型与槽位声明类型不符 ⇒ 拒写 + 取证；并把已写歪的槽按声明类型复位。 */
    public static boolean syncTypeGuard = true;
    /** 【车45CZ · 修574】Boss 条点名闸：服务端 ServerBossEvent#addPlayer 命中「我方已处决过的目标名」⇒ 取消 + 记账 + 重加取证。 */
    public static boolean bossBarGate = true;
    /** 【车45DE · 修577】写入者取证（观测面）：移除/槽位/包/属性/效果五个 choke point 采样「第三方写入者类#方法:行」；默认 true。 */
    public static boolean writerTrace = true;
    /** 【车45DH · 修579】客户端直发包闸·扩包型：在案类型的 同步数据/装备 包 ⇒ 客户端取消；默认 true。 */
    public static boolean clientDirectGate = true;
    /** 【修990】桥签名强制：true ⇒ /tb/toggle|mixin|exec|agent-cmd 必须带 X-TB-Sig（HMAC）。
     *  <p>【审查修复 P1-5】默认由 false 改为 true：原来"有 HMAC 机制但只记 WARN"，
     *  等于完整性保护形同虚设。// AGENT_CMD 与 EXEC（OP 级命令）无论此开关都强制签名。
     *  <p>旧版 APK（不签名）需要显式改回 false 才能继续用写面。 */
    public static boolean bridgeSigEnforce = true;
    /**
     * 【审查修复 P1-5 → 修1083 回归修正】token 兼容镜像：true ⇒ 除私有状态目录外，**额外**把
     * token 写到 {@code /storage/emulated/0/FCL/terminalbane-bridge.token}。
     * <p>【修1083 实机复盘（12-02 局）】P1-5 把 token 收进 FCL 私有目录后，APK（独立 uid）
     * **永远读不到** token ⇒ 只能用上一局的私有缓存 token（每局轮换）⇒ 连接恒 401 ——
     * 桥功能整体回归。FCL 环境下同机 App 只要有 AllFilesAccess 本来就能读整个
     * {@code /storage/emulated/0/FCL/}，token 单独藏私有目录挡不住真正的威胁，只挡得住
     * 自己的 APK。故默认改回 true；桥侧另有 HMAC 签名 + 命令白名单兜底。
     */
    public static boolean bridgeTokenLegacyMirror = true;
    /** 【修993】重手段只在遭遇战窗口内生效（类型清场/永久封杀/换类）。默认 false = 保持旧行为。 */
    public static boolean heavyOnlyInEncounter = false;
    /** 【修1001】我方剑·字段回溯模式：出手前恢复上次快照（对抗对手模组每刀回滚）。
     *  【修1090】默认改为开：回溯改成"并集补齐"（只补缺失、不删新增），不会再抹掉战斗中
     *  刚写入的封杀条目；基线在首个服务端 tick 就拍好，不会把对手回滚后的空状态当基线。 */
    public static boolean fieldBacktrack = true;

    /** 【修1098】字段锚：允许对实体拍字段底片并按需回滚（物品「回溯锚」的后端开关）。 */
    public static boolean fieldAnchor = true;
    /** 【修1098】字段锚：是否允许对玩家（含自己）操作。默认 false —— 错一次就是秒杀真人。 */
    public static boolean fieldAnchorSelf = false;
    /** 【修1098】字段锚：每个目标保留几代底片（1~5，超出夹取）。 */
    public static int fieldAnchorGens = 3;
    /**
     * 【修1099】字段锚严格回滚：true ⇒ 属性 base / NBT 数值键<b>双向</b>写回底片值（真正"回到原样"）；
     * false（默认）⇒ <b>只降不升</b>，当前值低于底片时保留。
     *
     * <p>默认必须为 false：{@link AttributePurge} 把 maxHealth 压到 0、
     * {@link NbtStateScrub} 把 revive/shield 清零，这两者都表现为"当前值 &lt; 底片值"。
     * 双向写回会把它们当成污染还原——等于按一次回滚就解掉自己的压制，和修1093 的
     * {@code ClassDowngrade} 自我抵消同族。
     */
    public static boolean fieldAnchorStrictRollback = false;
    /** 【修1098】因果戳：字段指纹与差异报告（只读，物品「因果戳」的后端开关）。 */
    public static boolean fieldStamp = true;

    /** 【修1003】写准入：是否对 MC/Forge 对象真拦（false＝只留证；我方对象始终拦）。 */
    public static boolean accessAclEnforceMc = false;

    /** 【修1009】客户端幽灵清理档位：true＝只依赖服务端移除包（不再手写客户端实体表）；false＝现状（主动摘）。 */
    public static boolean clientPurgeServerAuthoritative = false;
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
    public static volatile double attackRange = 16.0D;

    /**
     * 【第31轮修49】**剑自带判定**：不依赖原版命中判定。
     * <p>主手挥剑时服务端优先选取准星指向的可见碰撞箱，未直指则在 ±60° 视锥内补选。
     * 多部件生物按部位定位、按本体结算；扇形横扫由 swordSectorSweep 单独控制。
     * <p>用来治"对手让自己选不中"（不可拾取 / 空判定箱 / 取消 hurt）⇒「剑打不中她」。
     */
    public static boolean swordSweep = true;

    /** 【20261226】处决事务/租约/战斗黑匣子：同一对象多次命中合并为一个事务并做 1/5/20 tick 复核（默认开）。 */
    public static boolean executionTxn = true;
    /** 【20261226】事务合并/租约 TTL（毫秒；范围 1000~30000，默认 5000）。 */
    public static volatile int executionTxnTtlMs = 5000;
    /** 【20261226】剑右键事件门范围：false=只摘已交战对手根包的事件监听（默认更安全）；true=旧行为，摘全部第三方监听。 */
    public static boolean swordEventGateGlobal = false;

    /** 【2026-12-18 · 外部模组对照】挥剑扇形全处决（仿外部模组 onEntitySwing）：
     *  半径内、水平 ±10° 扇形中的所有可处决实体直接处决（不要求准星命中）。 */
    public static boolean swordSectorSweep = true;
    /** 扇形处决半径（格，默认 128；外部模组硬编码 128）。 */
    public static volatile double swordSectorRange = 128.0D;
    /** 扇形半角（度，默认 10；外部模组硬编码 10）。 */
    public static volatile double swordSectorAngle = 10.0D;
    /** 扇形单次最多命中目标数（保险阀，默认 128）。 */
    public static int swordSectorMax = 128;
    /** 【外部模组对照】剑=即时破方块：开始挖掘时直接破坏方块并掉落（服务端）。 */
    public static boolean swordBlockInstantBreak = true;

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

    // ================================================================== 【修662 · 2026-11-04】盟友 mod
    /** 【修662】**盟友 mod 名单**（逗号分隔；写 modid 或包名都认，点号/斜杠都行）。
     *  <p>命中者**整包放过**：我方不清它的实体/方块/物品、不拦它的界面与网络包、不给它挂渲染哑火、
     *  不把它当"第三方调用者"去拦（传送/踢人/方块保护那一整套来源判据都放行）。
     *  <p>与另外两张名单的区别（别混用）：
     *  <ul>
     *    <li>agent 侧 {@code drillTargets}（对练靶）：靶要留着看得见 ⇒ 只放过渲染/物品/界面，
     *        复活/守护/每tick 链**照打**（靶得能被打掉）；</li>
     *    <li>agent 侧 {@code neverTouch}（永不触碰）：装载器/配置/库/JDK ⇒ 碰了**游戏开不起来**；</li>
     *    <li><b>本键（盟友）</b>：用户显式声明"这是我的友军" ⇒ 连"扛不扛打"也不管。</li>
     *  </ul>
     *  <p>默认空：不预置任何第三方模组；由用户按需填写，清空即恢复拦截。
     *  （【修698】判据读 DefenseSeal 封条；save/load 会 refresh，第三方直接写字段不生效）。 */
    /** 【修1240】盟友名单：我方不拦这些 mod 的 Unsafe/类交换等调用。默认空。 */
    public static String allyMods = "";

    /** 【修626-AV】假玩家的血量（默认 40）。 */
    public static int fakeHolderHealth = 40;
    /** 【修626-AV】假玩家名字前缀（默认「假·」，后接你的名字）。 */
    public static String fakeHolderName = "假·";
    /** 【修662】**无限 NBT 获取器**开关（默认开）：用它能拿到任意注册名 + 任意 NBT 的物品。
     *  <p>关掉后物品仍在创造栏里，但右键只提示"已被配置关闭"（防止在别人的存档里被当成作弊工具）。 */
    public static boolean nbtSourceEnabled = true;
    /** 【修662】获取器单次给出的堆叠上限（1~64，默认 64）。 */
    public static int nbtSourceMaxCount = 64;

    // ===== 【修1226】可调防御靶子（TestDummy）=====
    /** 靶子生命上限（可调 1~10000）。 */
    public static int dummyHealth = 100;
    /** 靶子护甲值（可调 0~100）。 */
    public static int dummyArmor = 0;
    /** 靶子无敌（免伤）：开则任何伤害无效。 */
    public static boolean dummyInvulnerable = false;
    /** 靶子免死：血量归零也不死（维持 1 点）。 */
    public static boolean dummyNoDeath = false;
    /** 靶子击退免疫：开则不受击退/位移。 */
    public static boolean dummyKnockbackProof = true;
    /** 靶子自动回血（点/秒，0=关）。 */
    public static volatile double dummyRegen = 0.0D;
    /** 靶子隐身（客户端不可见，但仍可被击中）。 */
    public static boolean dummyInvisible = false;
    /** 靶子 namespaced 显示名后缀（留空=默认）。 */
    public static String dummyName = "";
    /** 【修1227】靶子剑御模式（默认关）：开则获得等价于持剑玩家的金身防御
     *  （血量按 dummyHealth 锁定 + 免死 + 免伤 + 清死亡态），用于对比"持剑玩家"和"普通靶"的抗打性。 */
    public static boolean dummySwordWard = false;
    /** 【修1227】靶子伤害记录（默认开）：每次被击记录 来源/数值/时间，右键靶子可查。 */
    public static boolean dummyDamageLog = true;
    /** 【修1227】靶子死亡播报（默认开）：死亡时向全场播报击杀者/伤害类型。 */
    public static boolean dummyDeathBroadcast = true;
    /** 【修1228】靶子受击自动播报（默认开）：每次被打在聊天栏逐条列出伤害数值/来源/类型。 */
    public static boolean dummyHitBroadcast = true;
    /** 【修1228】靶子量化统计（默认开）：受击播报附带本次会话累计/最大一击/连击/DPS/用时。 */
    public static boolean dummyStats = true;

        /** 【修626-AV】假玩家是否无敌（默认关：默认可以被打死，方便当活靶测试对手）。 */
    public static boolean fakeHolderInvulnerable = false;
    /** 【修626-AX】真·假玩家是否进玩家列表（默认开 ⇒ 客户端能看见）。 */
    public static boolean fakeHolderVisible = true;
    /** 【修1018】裸靶带剑免死（默认开）。
     *  <p>修1014 让"裸靶背包里放我方剑 ⇒ 吃持剑金身"在 HolderWard 层成立，但**死亡总闸**仍按
     *  "裸装可杀"放行（{@code allowDeathProgress} / {@code shouldBlockDeath} 修862 early-return）
     *  ⇒ 2026-11-29 11:57 局带剑裸靶被外部模组一刀击杀、修834 摘除。
     *  <p>打开后：我方登记裸靶 + 背包里有 {@code terminalbane:bane_sword} ⇒ 三处死亡入口都按"已武装"处理
     *  （空手裸靶仍能被打死，保留"放剑才有防御"的测试语义）。关掉=回到修1014 之前的行为。 */
    public static boolean bareSwordWard = true;

    /** 【修344-W13 属性基线】玩家 max_health 的 base 值被改 ⇒ 还原为基线（默认开）。
     *  <p>红队第四轮 W13：我方「补血到满」用的是 {@code getMaxHealth()} ⇒ 若基线被改小（如 1），金身形同虚设。
     *  若你的整合包里确有「合法改血量」的 mod，请把本项关掉（改成只告警）。 */
    public static boolean attrBaselineFix = true;

    /** 【修346-W9 自动换回】发现「冒充我方剑」的冒牌货（注册名或显示名与我方剑一致，但**不是**我们的物品类）
     *  ⇒ **自动换回真剑**（原来只告警 ⇒ 玩家会一直带着"看起来是剑但金身不生效"的假剑）。
     *  <p>判据收窄到「注册名含 bane_sword / 显示名与我方剑一致」⇒ 普通铁剑或其它 mod 的剑**不在判据内**（零误伤）。 */
    public static boolean swordIdentityFix = true;

    /** 【修1085 持剑抢回】主手/副手被**第三方剑**占据，且**背包里已经找不到我方剑**时，
     *  ⇒ 把手里那把换成真剑（默认开）。
     *  <p>12-03 局实锤：对手模组的多种武器/生成蛋轮番占住主手，
     *  它们是"像剑但不是我们的剑"的**真物品**（不是冒牌货）⇒ 修341-W9 只告警不替换 ⇒
     *  `带剑金身` 直接失效（免伤/免死/快速回血全没了），玩家被对手一刀带走。
     *  <p>闸：① 仅当**背包里没有任何我方剑**才抢（否则玩家只是在切武器）；
     *  ② {@code SwordStashGuard.looksStored}（开着容器/刚关容器/创造模式 ⇒ 不抢，防刷剑）。 */
    public static boolean swordIdentitySeize = true;

    /** 【修1086 结算独占】带剑玩家打第三方实体时，伤害数值由我方在事件链最后一环裁定
     *  （原始伤害 × 1.6 + 6 穿透；被 cancel/削零则强制解除并写回）。默认开。
     *  <p>这是"改血路线"的替代：不依赖对手 {@code getHealth()} 读数是否可信。 */
    public static boolean settlementTakeover = true;

    /** 【修1090 终态回放】处决链连续失败 3 次的目标，把"死亡终态字段组"原样回放到它身上
     *  （血先写 0 并验证，再写 dead/deathTime/hurtTime/invulnerableTime）。
     *  <p>这是字段回溯机制唯一的击杀用法：回溯的不是旧值，而是"死透"的快照。
     *  血写不动时自动放弃，绝不只置 dead（防"无敌化"）。默认开。 */
    public static boolean terminalReplay = true;

    /** 【修1086 回血封印】点名对手的 {@code LivingHealEvent} 一律取消（运行期通道，
     *  CFLH 字节码封印哑掉时仍有效）。默认开。 */
    public static boolean sealOpponentHeal = true;

    /** 【修1086 复活封印】点名对手的 {@code LivingDeathEvent} 被取消 ⇒ 驳回（治"取消死亡=无限复活"）。 */
    public static boolean sealOpponentRespawn = true;

    /** 【修1086 引用校验】每 tick 比对主/副手对象引用，抓"我方剑 → 第三方剑"的原地顶替。 */
    public static boolean slotPinpoint = true;

    /** 【修1086 处决队列】预算打满时按威胁度排队（重档 1/ tick、轻档 8/ tick），替代 FIFO。 */
    public static boolean executionQueue = true;

    /** 【修1086 线程观察】第三方线程默认**只记日志不打断**（12-03 局 Server thread 被打断
     *  ⇒ 2647ms/52 tick 卡顿，收益远小于代价）。需要时手动开。 */
    public static boolean threadInterrupt = false;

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
    public static volatile double sweepRange = 6.0D;
    /** 右键范围斩杀半径（强敌：Enemy / 高血生物；默认 64，极限档 128）。 */
    public static volatile double specialRange = 64.0D;
    /** 潜行 + 松开右键：大范围连坐处决。 */
    public static boolean sneakReleaseSweep = true;
    /** 右键顺手清除半径内的掉落物。 */
    public static boolean rightClickClearItems = true;
    /** 防御总开关（带剑时：免伤 / 免死 / 回血 / 清负面…）。 */
    public static volatile boolean defenseEnabled = true;
    /** 【外部模组对照 · Permanent Defense】名单护体：开启后真人的防御判定只看名单（不要求持剑）。 */
    public static boolean defenseWhitelistMode = false;
    /** 名单护体玩家名（逗号/分号/换行分隔）；仅 defenseWhitelistMode=true 时生效。 */
    public static String defenseWhitelist = "";

    /** 【修1061】BlockEntity 对象执法开关（默认关，与"只能由桥端点打开"的旧语义并存——
     *  配置文件写 true 也可常开。开起后每 2 秒扫玩家周围 4 区块内**点名前缀**的方块实体并移除）。 */
    public static volatile boolean objectPurgeEnabled = false;

    // ── 【修1067】复活粉碎 / BlockEntity 执法的可调参数（旧版硬编码，无法调优）──────────────
    /** 复活粉碎：每座"坟"最多粉碎次数（默认 3）。 */
    public static volatile int respawnCrusherMaxPerGrave = 3;
    /** 复活粉碎：每轮全服最多粉碎数（默认 4）。 */
    public static volatile int respawnCrusherMaxPerRound = 4;
    /** 复活粉碎：登记过期秒数（默认 300 = 5 分钟）。 */
    public static volatile long respawnCrusherTtlSec = 300L;
    /** 复活粉碎：原地复活扫描半径（格，默认 8）。 */
    public static volatile double respawnCrusherRadius = 8.0D;
    /** BlockEntity 执法：扫描半径（区块，默认 4 = 玩家周围 9x9）。 */
    public static volatile int objectPurgeRadiusChunks = 4;
    /** BlockEntity 执法：单轮最多移除数（默认 64）。 */
    public static volatile int objectPurgeMaxPerRound = 64;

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
    /** 【修692】受保护玩家血量恒 20（读 20 / 客户端原始槽 20 / 死亡计时 0）；用户 2026-11-10 明确要求。 */
    /** 【审查修复 P1-1】默认由 true 改为 false：真死时它会把客户端血量写回 20 并关掉死亡界面 ⇒ 软锁。 */
    public static boolean healthAlwaysFull = false;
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

    // ===== 【修737】通用做法 的四条处决收尾通道（默认开；都可单独关） =====
    /** 假死读数：处决目标接下来 N tick 的 getHealth 恒返回 0，让引擎自己走死亡流程。 */
    public static boolean fakeDeathRead = true;
    /** 假死读数维持 tick（20 tick = 1 秒）。 */
    public static int fakeDeathReadTicks = 60;
    /** 零碰撞箱：删不掉还站着的目标清零碰撞箱（抓不到人/点选不到）。 */
    public static boolean zeroBounds = true;
    /** 选择器隐形：处决目标对 /kill @e、execute as @e 等选择器不可见。 */
    public static boolean selectorHide = true;
    /** 选择器隐形的维持 tick。 */
    public static int selectorHideTicks = 200;
    /** 伤害轮换：一次处决里轮流打多种伤害类型（每段清无敌帧）。 */
    public static boolean damageRotation = true;
    // ===== 【v56 · 参考通用】新增攻击手段开关 =====
    /** 【修1130】全伤害类型遍历：在固定 6 种之后，再遍历 DAMAGE_TYPE 注册表每种各打一次（含第三方类型）。 */
    public static boolean allDamageTypes = true;
    /** 全类型遍历单发上限（防病态注册表拖慢 tick）。 */
    public static int allDamageTypesCap = 96;
    /** 【修1131】动态代理包 getter：用 Proxy 包住目标血量 getter 恒返回 0（配 ThreadLocal 防递归）。 */
    public static boolean proxyGetterLock = true;
    /** 【修1132】数据流斜率反解：双点采样推断 dataSource→getHealth 线性关系，反解致死写入值。 */
    public static boolean slopeLethalWrite = true;
    /** 斜率反解单次最多探测的字段数。 */
    public static int slopeProbeCap = 24;
    /** 【修1133】SavedData 持久化灭绝：击杀目标的类型/UUID 落盘，重启后仍禁生成/禁加入。 */
    public static boolean extinctionPersist = false;
    /** 【修1134】击杀状态机收尾：独立计时器 N tick 后统一 KILLED 清理（替代一次性收尾）。 */
    public static boolean killStateMachine = true;
    /** 状态机收尾的 tick 数。 */
    public static int killStateMachineTicks = 20;
    /** 【修1135】递归豁免：递归扫事件对象图识别持剑者并豁免（工程思想借鉴）。 */
    public static boolean recursiveHolderExempt = true;
    /** findSpecial 直调父类 die()：绕过子类对 die 的覆写（兜底，只对非玩家）。 */
    public static boolean specialDie = true;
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

    /** 【修756】研究台开关：主权封印（默认开）。关掉 = 所有主权封印短时否决失效。 */
    public static boolean sovereigntySealEnabled = true;
    /** 【修756】研究台开关：时间暂停 tick 冻结（默认开）。关掉 = TimeStop 不再冻结实体。 */
    public static boolean timeStopEnabled = true;
    /** 【修756】研究台开关：归零兽/巨像/树苗的主权光环（默认开）。 */
    public static boolean nullifierAuraEnabled = true;
    /** 【修756】研究台开关：归零兽·完全体是否可行动（默认开）。 */
    public static boolean nullifierPrimeEnabled = true;
    /** 【修756】研究台开关：归零兽·神是否可行动（默认开）。 */
    public static boolean nullifierGodEnabled = true;
    /** 【修756】研究台开关：危险研究物品（因果编辑/灵魂备份/绝对优先/口袋维度/时间暂停/规则笔，默认开）。 */
    public static boolean dangerousResearchEnabled = true;

    // ===== 【修1078】攻击链分段开关（默认全 true = 现状不变；K 界面「链路与档位」页逐段调） =====
    /** 剥保命壳：处决时 setInvulnerable(false)+清全部效果+吸收归 0。 */
    public static volatile boolean atkPeelShell = true;
    /** 破壁：CustomDefenseBreaker + PanelHealthBreaker（清自定义无敌墙/面板外血量）。 */
    public static volatile boolean atkWallBreak = true;
    /** 真伤轮：20000 真伤 + ForceHurt + DamageRotation 类型轮换。 */
    public static volatile boolean atkTrueDamage = true;
    /** 写血面：setHealth(0) + HealthFieldProbe + SyncHealthPin 兜底写血。 */
    public static volatile boolean atkHealthWrite = true;
    /** 强制死亡：forceDrops + die() + SpecialDie 绕覆写。 */
    public static volatile boolean atkForceDeath = true;
    /** 强制移除/底层除名：KillService.eraseAndReport + StoragePurger 强摘（关掉=目标只按原版死亡流程走）。 */
    public static volatile boolean atkForceErase = true;
    /** 压制登记：Suppressor.register（对"处决了却还活着"的目标每 100ms 阶梯补刀）。 */
    public static volatile boolean atkSuppressRegister = true;
    /** 【修1080】欠账补刀总闸：HurtLedger.owe（没打成的刀每 tick 记账，前 3 次重放真伤+写 0 血，之后硬摘）。
     *  关=不再欠账追杀——这是「全关链路做 A/B 对照」时最后一条链外杀伤路径；注意画像直杀/收尾清扫仍受各自开关管。 */
    public static volatile boolean atkLedgerOwe = true;

    // ===== 【修1078】防御链分段开关（默认全 true = 现状不变） =====
    /** 每 tick 清 10 种压制效果（中毒/凋零/饥饿/失明/黑暗/缓慢/虚弱/挖掘减速/反胃/漂浮）。 */
    public static volatile boolean defBadEffectsClear = true;
    /** 复活粉碎（修1059）：处决登记坟位，2 秒扫描原地复活的对手自动补刀。 */
    public static volatile boolean respawnCrusherEnabled = true;
    /** 全清哨兵（WipeSentinel）：实体总数骤降 ⇒ 点名 killAll 反击。 */
    public static volatile boolean wipeSentinelEnabled = true;
    /** 防御心跳（DefenseHeartbeat）：保护玩家血量/死亡时钟的周期体检与应急驱动。 */
    public static volatile boolean defHeartbeat = true;

    /** 【修626-V C1】记忆与世界对账（默认开）：定期摘掉"已不在世界清单"的记忆引用。 */
    public static boolean memoryReconcile = true;

    /**
     * 【修626-X E2 / 修1230 通用化】外部命名空间提示（逗号分隔）——包闸用它给"外部实体"记账。
     * 修1230 起默认留空：不再预置任何具体 mod 命名空间（通用化，默认不针对任何人）。
     * 需要时由用户在此自行填写命名空间；留空 = 该项不参与判据。
     */
    public static String agentDrillHint = "";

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
    /** 【修1087】清屏模式第四层：**抹掉整帧**（GameRenderer TAIL clear）。
     *  默认 **false** —— 实机事故（用户报障）：按 J 开清屏后世界画面被抹成黑，只剩 HUD；
     *  这不是"拦第三方"，是把玩家自己弄瞎。第四层只对付"GLSL 直接画屏"的对手，
     *  真需要时再单独开；关着时前三层（拦界面 / 关界面 / 拦叠加层）照常工作。 */
    public static boolean screenPurgeFrameClear = false;

    /** 【修1088】距离污染（默认开）：点名对手在自己的 tick 内算"它到玩家"的距离时，
     *  平方距离 +10000（100 格）⇒ 近战/远程/追击全部判"够不着"。渲染与同步不受影响。 */
    public static boolean distanceSpoof = true;
    /** 【修1088】属性压制（默认开）：点名对手的 ATTACK_DAMAGE / ARMOR / MOVEMENT_SPEED 归零，
     *  每 16 tick 复核。不碰血量——对手的回血/复活逻辑管不到属性。 */
    public static boolean attributeSuppress = true;
    /** 【修1088】AI 解除（默认开）：点名对手 setTarget(null) + setNoAi(true)，每 16 tick 复核。
     *  关掉后对手仍会追打，只保留距离污染。 */
    public static boolean aiDisarm = true;

    /** 【修1091】**属性清剿**（默认开）：点名对手的全部 AttributeModifier 清空，
     *  并把攻击/护甲/韧性/击退/移速等危险属性的 base 归零。
     *  为什么需要：只压 base 挡不住 ADDITION 型 modifier（+1000 攻击照样生效）。 */
    public static boolean attributePurge = true;
    /** 【修1091】**最大生命值归零**（默认开）：把点名对手的 MAX_HEALTH base 写成 0。
     *  效果：它任何 setHealth 都会被 clamp(0,0) 夹回 0 ⇒ 直接进死亡流程。
     *  只对点名对手生效；真玩家永不触碰。 */
    public static boolean attributeMaxHealthZero = true;
    /** 【修1091】**效果剥离**（默认开）：点名对手身上的 BENEFICIAL 药水效果全部移除
     *  （抗性/吸收/再生/生命提升/伤害提升）。它每 tick 重加也会被下一轮剥掉。 */
    public static boolean effectStrip = true;
    /** 【修1091】**NBT 状态键清洗**（默认开）：点名对手 persistentData 里
     *  revive/phase/shield/invuln 一类语义键的数值清零（tb.* 白名单跳过）。 */
    public static boolean nbtStateScrub = true;
    /** 【修1091】**Capability 侦察**（默认开，只读）：记录点名对手挂了哪些 capability、
     *  里面有哪些数值字段。只写日志，不改任何数据——先看清结构再决定清哪些。 */
    public static boolean capabilityRecon = true;
    /** 【修1091】**对手 tick 冻结**（默认开）：点名对手的 Entity.tick 直接短路，
     *  它的自愈/反击/复活逻辑一行都不跑。已死目标自动放行，尸体照常消失。 */
    public static boolean opponentTickFreeze = true;

    /** 【修626-AI】拦截后清包（默认开）：拦下第三方动你背包的行为后，把**它的物品**从你背包清出去。 */
    public static boolean itemQuarantine = true;
    /** 【修696c】清包保留名单（逗号/空白分隔，按物品显示名 contains）。
     *  用户 2026-11-11 明确要保留「外部模组」「外部武器」——它们被对方背包回填每 50ms 重塞，
     *  旧行为清一次塞一次、聊天/台账刷屏；保留后不再自动清，仍记账/可手动清空。 */
    public static String itemQuarantineKeep = "强制死亡";
    /**
     * 【修716】**写血守卫命中时是否清包**（默认 **false**）。
     * <p>11-15 09:59–10:00 局实证：对手 mod 每写一次血（被守卫拦下），
     * {@code LivingEntityHealthGateMixin} 就按“调用者”把它那一族的物品从背包全清掉——
     * 用户捡的第三方武器全被清。
     * <p>现在默认只在“它主动塞物品/清背包”的入口清（SpillGate/InventoryGuard/DeathItemSweep），
     * 单纯写血不再连带清背包；想恢复旧行为把它设 true。
     */
    public static volatile boolean itemQuarantineOnHealthWrite = false;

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
        // 【修1029·A7】档位同步：mod 切档后通知 agent 侧（TierAlign 取两侧更保守值）。
        //   best-effort：agent 未加载/旧版无此方法 ⇒ 只影响 agent 侧对齐，不影响 mod 档位生效。
        try {
            Class<?> ta = Class.forName("com.terminalbane.agent.TBAgent");
            ta.getMethod("setInterceptionTier", int.class).invoke(null, interceptionTier);
        } catch (Throwable t) {
            // 【修1063 接线留痕】旧版静默吞：接线失败（agent 未加载/旧版无此方法/OursOnly 拒绝）
            //   与"接线成功"在日志里长得一样，档位分叉无从查起。现在留痕（带因计数：首次 WARN+栈顶定因）。
            //   允许继续：agent 未加载时下一 tick TierAlign 仍取 min() 兜底。
            SilentWatch.count("tierSync.agentSide", t);
        }
    }
    /** 【修626-AP】深层容器遍历深度（默认 2；1 = 只做浅层）。 */
    public static int containerSweepDepth = 2;

    /**
     * 【修850】改血·**兜底**开关。
     *
     * <p>{@code false}（默认）= **纯改血**：只写血量，绝不碰 {@code deathTime}/{@code tickDeath}/{@code remove}。
     * 代价是遇到硬抗 deathTime 的目标杀不死。
     *
     * <p>{@code true} = 改血 + **超时兜底**：30 tick 还没被原版移除 ⇒ 设 deathTime=20 + tickDeath，
     * 仍不 removed 就 remove(KILLED)。
     */
    /** 【修852】持剑时准心对准生物显示血量（默认开）。 */
    public static boolean healthBarOnAim = true;

    /** 【20261225】**重复动作闸**（通用）：服务端 tick 持续过慢或日志洪泛时，采样服务端线程栈，
     *  把反复出现的“第三方最外层方法”交给 agent 精准哑火（{@code AgentSealRequest.sealTargets}）。
     *  不是点名某个 mod：任何来源在 mods 目录的类都可能被命中；默认开。 */
    public static boolean repeatActionBrake = true;

    /** 【20261225】**日志降噪闸**：在 Log4j2 根配置挂重复消息限流（ERROR/FATAL 全放行，
     *  第三方 INFO 4 条/5s、WARN 6 条/5s，我方 12 条/5s），另配全局每秒上限；默认开。 */
    public static boolean logNoiseFilter = true;

    /**
     * 【修857】剑的攻击模式。
     *
     * <p>{@code true} = **改血**：左键命中后只走 {@code HealthOnlyAttack.strikePin}（写血，不拆甲/不破壁/不除名）；
     * <p>{@code false}（默认）= **全链**：走 {@code BaneCore.execute} 完整处决链。
     */
    /**
     * 【修865】合并终端：**全局模式记忆**（换物品/重登不丢）。
     * 物品自己的 NBT 仍可覆盖（不同终端记不同模式），没有 NBT 时用这个值。
     */
    public static int terminalModeIndex = 0;

    /** 【修865】合并终端：上一次用过的模式（中键快速切回）。 */
    public static int terminalLastIndex = 0;

    /**
     * 【修877】剑·攻击模式（两态）。
     *
     * <ul>
     *   <li>{@code 0} = **全链**：拆甲→死卡→破壁→真伤→写血→die→除名（含底层强摘）；</li>
     *   <li>{@code 1} = **改血**：strike 全量写血 + 起钉/读锁 + 全链，但**跳过底层强摘**
     *       ⇒ 死因一定是血量归零；</li>
     *   <li>{@code 2} = 旧「钉死」档，兼容映射到 {@code 1}（改血）。</li>
     * </ul>
     *
     * <p>{@code swordHealthOnly} 保留为兼容项：{@code true} 等价于 {@code swordAttackMode > 0}。
     */
    public static int swordAttackMode = 0;

    /**
     * 【修878】把 APK 的旧键（swordAttackMode / swordHealthOnly）同步进 leftClickMode，
     * 让 K 界面与 APK 面板看到同一个开关。
     */
    public static void syncSwordMode() {
        try {
            int m = swordAttackMode;
            if (m <= 0 && swordHealthOnly) {
                m = 1;
            }
            // 【20261224】旧档位 2（钉死）与 1（改血）统一为改血：命中即全量写血 + 起钉/读锁。
            if (m == 2 || m == 1) {
                setLeftClickMode(LeftClickMode.HEALTH_CHANGE);
            }
        } catch (Throwable ignored) {
            // 允许：映射失败按原值走
        }
    }

    public static boolean swordHealthOnly = false;

    /**
     * 【20261224】切换左键模式并同步兼容键：改血 ⇒ swordAttackMode=1、swordHealthOnly=true；
     * 全链 ⇒ 两者归零。这样下次 {@link #syncSwordMode()} / 启动读取不会反向覆盖。
     */
    public static void setLeftClickMode(LeftClickMode mode) {
        leftClickMode = mode == null ? LeftClickMode.EXECUTE : mode;
        syncModeCompat();
    }

    /** 【20261224】按当前 leftClickMode 把兼容键 swordAttackMode/swordHealthOnly 同步到一致（供 UI/桥直接写字段后调用）。 */
    public static void syncModeCompat() {
        if (leftClickMode == LeftClickMode.HEALTH_CHANGE) {
            swordAttackMode = 1;
            swordHealthOnly = true;
        } else {
            swordAttackMode = 0;
            swordHealthOnly = false;
        }
    }

    /**
     * 【20261224】启动/保存时的模式归一：只要旧字段里任一项指向改血（HEALTH_CHANGE / swordAttackMode=1或2 /
     * swordHealthOnly=true），就统一成 HEALTH_CHANGE 且兼容键=1/true；否则统一 EXECUTE 且兼容键=0/false。
     */
    public static void normalizeHealthMode() {
        boolean change = leftClickMode == LeftClickMode.HEALTH_CHANGE
                || swordHealthOnly || swordAttackMode == 1 || swordAttackMode == 2;
        setLeftClickMode(change ? LeftClickMode.HEALTH_CHANGE : LeftClickMode.EXECUTE);
    }

    /**
     * 【20261224】桥/批量写单个模式键后的同步（兼容旧 APK）：
     * <ul>
     *   <li>leftClickMode=(旧名也接受) ⇒ setLeftClickMode；</li>
     *   <li>swordAttackMode=1/2 ⇒ HEALTH_CHANGE、swordAttackMode=1、swordHealthOnly=true；
     *       =0 且 swordHealthOnly 仍为 true ⇒ 保留 HEALTH_CHANGE（swordAttackMode 回 1）；否则 EXECUTE；</li>
     *   <li>swordHealthOnly=true ⇒ HEALTH_CHANGE；false ⇒ EXECUTE。</li>
     * </ul>
     */
    public static void normalizeModeKeyWrite(String key, String value) {
        try {
            if (key == null) {
                return;
            }
            if ("leftClickMode".equals(key)) {
                LeftClickMode parsed = LeftClickMode.parse(value);
                setLeftClickMode(parsed == null ? LeftClickMode.EXECUTE : parsed);
            } else if ("swordAttackMode".equals(key)) {
                int v = 0;
                try {
                    v = Integer.parseInt(value == null ? "0" : value.trim());
                } catch (Throwable ignored) {
                    v = 0;
                }
                if (v > 0) {
                    setLeftClickMode(LeftClickMode.HEALTH_CHANGE);
                } else if (swordHealthOnly) {
                    leftClickMode = LeftClickMode.HEALTH_CHANGE;
                    swordAttackMode = 1;
                    swordHealthOnly = true;
                } else {
                    setLeftClickMode(LeftClickMode.EXECUTE);
                }
            } else if ("swordHealthOnly".equals(key)) {
                boolean on = "true".equalsIgnoreCase(value) || "1".equals(value)
                        || "on".equalsIgnoreCase(value);
                setLeftClickMode(on ? LeftClickMode.HEALTH_CHANGE : LeftClickMode.EXECUTE);
            }
        } catch (Throwable ignored) {
            /* 允许：归一失败保持原模式 */
        }
    }

    /** 【修973】预置总攻（hardAssault/AssaultKit 扫表拆基础设施）是否允许。
     *  实机（11-27 20:18/20:20）：它扫对手 jar 的静态表时触发了一个从未初始化过的原版类，
     *  整个服务端 tick 卡 5.4~5.8 秒 —— 表现就是"拿剑对准生物就卡"。现在给它一个开关，
     *  APK 动作区可一键关掉；默认仍开（对真正难杀的目标它是最有效的一刀）。 */
    public static volatile boolean preemptAssault = true;

    /** 【修974】"全返回"实验白名单（逗号分隔的类名/包前缀）。
     *  原来 {@link com.terminalbane.core.AllReturn#allowExperiment} 只在内存里，**重启就清空** ⇒
     *  每次实测都要重新放行一遍。现在落盘，启动时恢复（用 {@code Class.forName(..., false, ...)} 不触发初始化）。 */
    public static volatile String allReturnExperimentClasses = "";

    /**
     * 【修1104】改血·强制死亡兜底：血写不进（getHealth 被覆写成常量，如超级史蒂夫 20.0）
     * 且 30 tick 未被原版移除时，是否走强死/移除兜底（而非"按模式约定不强杀"放弃）。
     * <p>12-12 局实证：默认 false 时打超级史蒂夫反复"按模式约定不强杀"，真死 0/复活 20 —— 能力都在，
     * 只是模式开关把兜底链关掉了。改默认 true；纯观测用户可在 APK 关掉。
     */
    public static boolean healthOnlyForce = true;

    /** 【修850】改血·写入深度：每 tick 写几轮（默认 2；对抗写回钩子）。 */
    public static int healthOnlyRounds = 2;

    /**
     * 【修1093·审查】方法哨兵的「写-读回」探针专用字段。
     * <p>不参与任何逻辑、**不加入 BaneConfigIO 的键表**（因此不会被读/写进配置文件）。
     * <p>为什么另开一个：修1092 的探针临时改的是 {@code healthOnlyRounds}，而它**确实参与**
     * 写血轮数判定（{@code HealthOnlyAttack} 每 tick 读它）；如果探针窗口内正好触发一次
     * {@code BaneConfig.save()}，那个 +1 会被写进配置文件永久留下。
     */
    public static int probeScratch = 0;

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

    // ── 【20261227 · 缺口补齐】对照笔记 03 的 C-A~C-F：全部新增键在此集中登记，默认保守可关。 ──
    /** C-A 自有注册项内存自愈（默认开）：只守我方注册的物品/实体类型，被删改时原地回写。 */
    public static boolean registrySelfHeal = true;
    /** C-A 注册表查询回退（默认开）：异常窗口内只对我方对象的查询返回快照，正常查询不受影响。 */
    public static boolean registryQueryFallback = true;
    /** C-B 锁剑模式（默认关）：受保护玩家不能把剑放入外部容器；内部流程走豁免。 */
    public static boolean swordLock = false;
    /** C-C 外部命令护栏（默认开）：非玩家来源的 /clear /give /kill 在受保护玩家在线时取消。 */
    public static boolean externalCommandGuard = true;
    /** C-C 外部命令护栏覆盖的根命令（逗号分隔，默认 clear,give,kill）。 */
    public static String externalCommandRoots = "clear,give,kill";
    /** C-C 外部命令护栏放行源（逗号分隔的命令源/实体名子串；留空=无放行）。 */
    public static String externalCommandGuardAllow = "";
    /** C-D 处决点封禁（默认开）：处决收尾登记邻接豁免、EntityType/精确类双匹配与下一 tick 扫尾。 */
    public static boolean killSiteSeal = true;
    /** C-D 处决点封禁半径（格，默认 12）。 */
    public static double killSiteSealRadius = 12.0D;
    /** C-D 处决点封禁时长（毫秒，默认 30000）。 */
    public static int killSiteSealTtlMs = 30000;
    /** C-D 每 tick 处决点扫尾最多送达处决链的目标数（默认 4）。 */
    public static int killSiteSealSweepPerTick = 4;
    /** C-E 处决后移除包节拍重播（默认开）：按服务端 tick 的 Fibonacci 间隔重播，仅对仍处 ERASED/幽灵名单的目标。 */
    public static boolean removalReplay = true;
    /** C-E 重播队列最多保留的目标数（默认 256）。 */
    public static int removalReplayMaxTargets = 256;
    /** C-E 每 tick 最多发送的移除包数（128 个 id 一片，默认 8 包/tick）。 */
    public static int removalReplayPacketsPerTick = 8;
    /** C-F 随身禁生场（默认开）：对场主半径内的已选类型停 tick / 拒绝加入。 */
    public static boolean spawnFieldGuard = true;
    /** C-F 附近活体类型扫描半径（格，默认 128）。 */
    public static int nearbyTypeScanRange = 128;
    /** C-F 随身禁生场半径（格，默认 128，随玩家移动）。 */
    public static int spawnFieldRadius = 128;
    /** C-F 随身禁生场按存档落盘（默认关；关=只在本局内存生效）。 */
    public static boolean nearbyTypeBanPersist = false;

    // ── 【20261228】物品归还上限护栏（ReturnPlaceGuard）
    /** 关背包归还护栏：防第三方包装列表导致归还循环无进展卡死（默认开）。 */
    public static boolean returnPlaceGuard = true;
    /** 单次归还最多尝试的"有效减量"循环数（默认 8；超过即把剩余掉在脚下）。 */
    public static int returnPlaceMaxLoops = 8;

    // ── 【CR85h · roadmap 4.1】读写实现搬到 BaneConfigIO（本类只留字段与对外 API）。
    /** 【修696】配置读写是公开写面：外部调用 load() 会重拍 DefenseSeal（封条失效）。
     *  内部（mod 构造 / UI / 测试）一律放行；外部拒绝并留证。 */
    private static boolean configCallerAllowed(String api) {
        if (CallerGuard.isInternalCaller("com.terminalbane.core.BaneConfig")) {
            return true;
        }
        // 【修952】桥的 HTTP 线程栈上有 com.sun.net.httpserver 帧，会被全栈判外部 ⇒ save 静默 return；
        //   这里只给 BaneBridge 一个显式入口：它已受 token + 白名单/封条键校验保护。
        if (CallerGuard.stackHasOurs("com.terminalbane.core.BaneBridge")) {
            return true;
        }
        // 【修1225】★K 界面保存被借刀拦截误伤★
        //   实机（2026-12-10 15:43:58）：点 K 界面保存 ⇒ "配置保存失败"，日志显示
        //   "外部调用 BaneConfig.save ⇒ 拒绝｜调用者=cpw.mods.modlauncher.LaunchServiceHandlerDecorator"。
        //   原因：FCL 启动器类从可写目录加载，isInternalCaller 的 spoofedFramework 把
        //   cpw.mods.* 白名单帧判成"冒充" ⇒ 往上找第一个真实帧=启动器 ⇒ 误拒。
        //   K 界面是我方 UI，其栈上必有 BaneConfigScreen ⇒ 显式放行（与 BaneBridge 同款入口）。
        if (CallerGuard.stackHasOurs("com.terminalbane.client.BaneConfigScreen")) {
            return true;
        }
        CallerGuard.report("BaneConfig." + api, "外部读写配置");
        return false;
    }

    public static void load() {
        if (!configCallerAllowed("load")) {
            return;
        }
        BaneConfigIO.load();
        // 【修906】配置基线快照（运行期被第三方改写会被 ConfigDriftGuard 还原）
        try {
            com.terminalbane.core.ConfigDriftGuard.snapshot();
        } catch (Throwable ignored) {
            /* 允许 */
        }
        // 【修1060】读回既有对手点名名单（追加语义：跨局不丢）
        try {
            com.terminalbane.core.OpponentLedger.loadExisting();
        } catch (Throwable ignored) {
            /* 允许：读不回按本局新学（同修1037 竞态口径，绝不连累加载） */
        }
        // 【修693】配置读取完成后：刷新死亡/护体封条 + 重拍字段哨兵基线。
        // 放在这里而不是 BaneConfigIO.load()：UI 夹具只编译 BaneConfigIO 的薄壳，不编译 core 守卫类。
        // 【修1037】★ModLauncher 启动竞态止血★：02:27 局崩在 `BaneConfig.load → DefenseSeal.refresh()`
        //   首次类加载，撞上 ModLauncher LaunchPluginHandler.computeLaunchPluginTransformerSet 的非线程安全
        //   迭代 ⇒ ConcurrentModificationException 直接让整个 mod 加载失败（3 次启动 1 次）。
        //   首次触达放到 ForkJoin/mod 构造线程上就是这个竞态；这里吞掉异常，最多"本次封条没刷新"，
        //   后续 tick 的 DefenseSeal 使用会自然刷新，绝不能让加载期竞态把整个 mod 干掉。
        try {
            DefenseSeal.refresh();
            StaticFieldSentinel.noteSelfWrite();
        } catch (Throwable t) {
            // 用 System.err（不加载日志门面/不引入新类加载路径），一行可 grep。
            System.err.println("[TerminalBane] 加载期封条刷新失败（ModLauncher 竞态，已忽略）："
                    + t.getClass().getName() + ": " + t.getMessage());
        }
    }

    /**
     * 【修990】返回**是否真的落盘**（旧版 void + 静默 return ⇒ 桥在 HTTP 线程调用时被 CallerGuard 拒，
     * 接口却回 `ok:true`，控制面在撒谎）。调用方可以忽略返回值，行为不变。
     */
    public static boolean save() {
        if (!configCallerAllowed("save")) {
            return false;
        }
        // 【修693】先把当前开关封进运行时权威快照，再落盘；外部改字段不调 refresh 就关不掉护体。
        DefenseSeal.refresh();
        StaticFieldSentinel.noteSelfWrite(); // 自写：重拍静态字段哨兵基线，避免把用户改开关当外部改写
        boolean ok = BaneConfigIO.save();
        // 【修906】我方合法改动（界面/命令）⇒ 刷新基线，避免被守卫误判
        // 【修1217】只有写盘成功才刷新：失败时内存是未落盘新值，若仍把它当基线，
        //   重启后磁盘旧值会被守卫还原，表现为"改了没保存/重启又回去"。
        if (ok) {
            try {
                com.terminalbane.core.ConfigDriftGuard.snapshot();
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        return ok;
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
            "shaderLazyLoad", "swapOverlay", "superForceRender"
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
        // 【审查修复 2026-12-01 · v6】不安全的默认值一次性归位。
        //   背景：purgeForeign* / classDowngrade / classTwinSwap / klassGuard* / healthAlwaysFull
        //   过去默认 true，会造成不可逆清场、JVM 级换类、真死软锁。只改代码默认值对**已有 config 文件无效**
        //   （旧文件里明确写着 true）⇒ 这里做一次性迁移。
        //   与修966 的教训一致：绝不静默 —— 每一项都写进 lastMigrationNote，由启动日志 WARN 出来。
        boolean safetyFlipped = false;
        if (configVersion < 6) {
            StringBuilder flipped = new StringBuilder();
            if (purgeForeignEntities) { purgeForeignEntities = false; flipped.append("purgeForeignEntities "); }
            if (purgeForeignBlocks) { purgeForeignBlocks = false; flipped.append("purgeForeignBlocks "); }
            if (classDowngrade) { classDowngrade = false; flipped.append("classDowngrade "); }
            if (classTwinSwap) { classTwinSwap = false; flipped.append("classTwinSwap "); }
            if (klassGuard) { klassGuard = false; flipped.append("klassGuard "); }
            if (klassGuardRestore) { klassGuardRestore = false; flipped.append("klassGuardRestore "); }
            if (healthAlwaysFull) { healthAlwaysFull = false; flipped.append("healthAlwaysFull "); }
            if (flipped.length() > 0) {
                safetyFlipped = true;
                lastMigrationNote = "v6 安全默认值：已关闭 " + flipped.toString().trim()
                        + "（这些开关会不可逆改世界 / 改写 JVM 对象头 / 让真死无法重生；"
                        + "确需使用请逐项手动改回 true）";
            }
        }
        boolean legacyGod = damageMode == 0
                && swordTierDamage >= 999.0D
                && attackRange >= 64.0D
                && specialRange >= 128.0D
                && sweepLimit >= 256;
        if (!legacyGod) {
            // 【修1136 · v7】默认防御档一次性切到金身档（damageMode=0）。
            //   背景：12-09 局用 参考实现的 Infinity/2.2E9 伤害实测，护盾档(1)靠「单发兜底+护盾池」
            //   硬扛，对抗绕过 setHealth 的改血手法风险面偏高；金身档(0)是 hurt HEAD 全免疫+读层钉，覆盖更完整。
            //   只改代码默认对已有 config 无效（旧文件明确写着 damageMode=1）⇒ 一次性迁移并写 note，由启动日志 WARN。
            //   一次性：version 升到 7 后不再触发，之后想用护盾档手动改回 1 即可。
            //   放在 !legacyGod 分支内，避免与"旧上帝档→实战档(档位1)"迁移冲突。
            boolean goldenFlipped = false;
            if (configVersion < 7 && damageMode == 1) {
                damageMode = 0;
                goldenFlipped = true;
                lastMigrationNote = (lastMigrationNote == null || lastMigrationNote.isEmpty() ? "" : lastMigrationNote + "；")
                        + "v7 默认防御档：护盾档(1) → 金身档(0)（v59 起持剑才金身、无剑可正常死亡；如需护盾档请手动改回 damageMode=1）";
            }
            // 【修1104 · v8】改血强制死亡兜底默认 true：老配置里 healthOnlyForce=false 会让
            // "改血"在血写不进（getHealth 恒 20，如超级史蒂夫）时 30 tick 后放弃、永不强杀
            // （12-12 局真死 0/复活 20）。一次性把 false 翻成 true；纯观测用户之后可手动改回 false。
            boolean forceFlipped = false;
            if (configVersion < 8 && !healthOnlyForce) {
                healthOnlyForce = true;
                forceFlipped = true;
                lastMigrationNote = (lastMigrationNote == null || lastMigrationNote.isEmpty() ? "" : lastMigrationNote + "；")
                        + "v8 改血强死兜底：healthOnlyForce false → true（血写不进时不再放弃，走走强死/移除链）；如需纯观测请手动改回 false";
            }
            // P1：旧配置没有明确该键时，蓄力阶段不应默认清场；迁移只修默认值，
            // 用户已经显式写出的值由 ConfigIO 保留。
            configVersion = CURRENT_CONFIG_VERSION;
            return safetyFlipped || goldenFlipped || forceFlipped;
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
        swordYaHoldPurge = false; // P1：按住只时停，松开才攻击
        configVersion = CURRENT_CONFIG_VERSION;
        lastMigrationNote = (lastMigrationNote == null || lastMigrationNote.isEmpty() ? "" : lastMigrationNote + "；")
                + "检测到旧上帝档（0/999/64/128/256）⇒ 已切到实战档：护盾、伤害 20、范围 16/64/64、档位 1、地板关";
        return true;
    }

    /** 【车45ET · 修610】一次性开关归位标记（落盘；防重复归位）。 */

    /** 【车45FB ·修619】上次覆盖自检结果（缺失键数）。 */
    public static volatile int coverageMissing = -1;
    /** 【车45FB ·修619】上次覆盖自检的缺失键清单（诊断用）。 */
    public static volatile String coverageMissingKeys = "";
    /** 【车45FB ·修619】自检是否已跑过。 */
    // 【修1020】一次性自检闩改 final 容器：旧写法是非 final 静态布尔，会被对手"每刀字段回滚"清成
    //   false ⇒ 同一局反复打印覆盖自检（11-29 11:57 局共 4 次）。
    private static final java.util.concurrent.atomic.AtomicBoolean COVERAGE_CHECKED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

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
            java.util.Set<String> keys = readKeys(f);
            if (keys == null) {
                return coverageMissing = -1;
            }
            StringBuilder miss = new StringBuilder();
            int n = 0;
            for (java.lang.reflect.Field fd : BaneConfig.class.getFields()) {
                if (!java.lang.reflect.Modifier.isStatic(fd.getModifiers())) {
                    continue;
                }
                // 【修697】static final 是常量（如 CURRENT_CONFIG_VERSION），不是配置键；
                //   旧口径把它当字段 ⇒ 每次开机都误报“有字段无键”，自检喊狼来了。
                if (java.lang.reflect.Modifier.isFinal(fd.getModifiers())) {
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
                if (!keys.contains(key)) {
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

    /**
     * 【修697】一次读完配置文件的键集合（旧实现每个字段都 open/read 一遍整文件，
     * ~1000 个字段 × 每字段一次文件读，启动期白付 I/O）。
     *
     * @return 键集合；null = 读文件失败
     */
    private static java.util.Set<String> readKeys(File f) {
        java.util.Set<String> keys = new java.util.HashSet<String>();
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new FileInputStream(f), java.nio.charset.StandardCharsets.UTF_8))) {
            String l;
            while ((l = br.readLine()) != null) {
                int eq = l.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                keys.add(l.substring(0, eq).trim());
            }
            return keys;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 【修619】首帧打一次覆盖自检（缺键就告警）。 */
    public static void coverageCheckOnce() {
        try {
            if (!COVERAGE_CHECKED.compareAndSet(false, true)) {
                return;
            }
            int n = checkCoverage();
            if (n > 0) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[TerminalBane] [修619 配置覆盖] 有 {} 个字段在配置文件中无键"
                                + "（若是刚新增的字段，保存一次后会写入；保存后仍在 ⇒ load/save 真漏键）：{}",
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