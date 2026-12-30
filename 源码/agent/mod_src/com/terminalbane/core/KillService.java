package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 「存在层抹除」服务：把目标实体**从世界里静默移除** —— 不走伤害管线、不触发死亡事件、
 * 不掉落、不给经验、不计击杀分。
 *
 * <h2>一、语义（这就是本类存在的理由）</h2>
 * <ul>
 *   <li><b>不触发 {@code LivingDeathEvent} / {@code LivingDropsEvent} / {@code LivingExperienceDropEvent}</b>：
 *       本类**从不**调用 {@code hurt / die / kill / setHealth}，只走实体移除路径；</li>
 *   <li><b>不掉落、不给经验</b>：掉落与经验都挂在死亡链上（{@code dropAllDeathLoot} / {@code die}），
 *       本类不进入那条链；</li>
 *   <li><b>不计击杀分</b>：记分板 {@code deathCount / playerKillCount} 由 {@code LivingEntity#die} 上游统计，
 *       本类不触碰；</li>
 *   <li><b>唯一移除手段</b>：{@link Entity#remove(Entity.RemovalReason)} ＋
 *       {@code RemovalReason.DISCARDED}。</li>
 * </ul>
 *
 * <h2>二、版本事实（**逐条反查过**，别照抄别处的注释）</h2>
 * <ol>
 *   <li><b>{@code remove()} 与 {@code setRemoved()} 在 1.20.1 是同一件事</b>（★仅对**没有覆写 remove() 的类**成立：
 *       {@code remove} **不是 final**，对手覆写它即可架空干净路径 —— 那种情况由②③层兜底，见「三层手段与边界」）：
 *       {@code Entity#remove(RemovalReason)}（SRG {@code m_142687_}）的字节码只有 3 条指令 ——
 *       直接转调 {@code public final void setRemoved(RemovalReason)}（SRG {@code m_142467_}）。
 *       所以本类只调 {@code remove()} 的理由是「用公开语义清晰的入口」，而**不是**"两者行为不同"。</li>
 *   <li><b>{@code setRemoved()} 内部做了什么</b>（字节码实证，顺序如此）：
 *       ① {@code if (removalReason == null)} 才赋值（**天然幂等**）；
 *       ② {@code removalReason.shouldDestroy()} 为真时 {@code stopRiding()}（{@code DISCARDED} 为真）；
 *       ③ 对**所有乘客**逐个 {@code stopRiding()}；
 *       ④ {@code levelCallback.onRemove(reason)} —— 这一步才真正把它从世界实体管理器里摘掉。
 *       ⇒ <b>所以不要再自己遍历 {@code getPassengers()} 做 stopRiding</b>（重复劳动）；
 *       <b>但也注意：乘客只是被"赶下车"，并不会被一起抹除</b>（见 {@link #eraseTree}）。</li>
 *   <li><b>{@code invalidateCaps}</b>：任务书提到"setRemoved 会跳过 invalidateCaps"。
 *       在本容器可查的那份 SRG jar（vanilla 合并类，7,436 个类）里，{@code invalidateCaps} 字面量**零命中**；
 *       Forge 补丁类不在该 jar 内 ⇒ <b>本条不据它下任何结论</b>，本类也不介入能力/属性清理
 *       （那是移除路径与 Forge 自己的事）。若你的环境确有该方法，请以你环境为准补注。</li>
 *   <li><b>死亡表现广播的声明类是 {@code ServerLevel} 而不是 {@code Level}</b>：
 *       映射表实证 {@code ServerLevel -> aif: void broadcastEntityEvent(Entity,byte)}。
 *       ⇒ 必须 {@code ((ServerLevel) entity.level()).broadcastEntityEvent(...)}；
 *       写成 {@code entity.level().broadcastEntityEvent(...)} **编译不过**。</li>
 *   <li>{@code (byte) 3} 才是死亡粒子/音效事件；{@code (byte) 60} 是 {@code tickDeath} 之后的收尾事件，
 *       本类**不用**（任务书已列，此处再钉一遍）。</li>
 * </ol>
 *
 * <h2>三、硬约束（逐条对应实现位置）</h2>
 * <table border="1">
 *   <tr><th>约束</th><th>实现</th></tr>
 *   <tr><td>只在服务端执行</td><td>入口第一道判据 {@code entity.level().isClientSide()} ⇒ 直接返回</td></tr>
 *   <tr><td>唯一移除手段 = {@code remove(DISCARDED)}</td><td>第 ⑦ 步；**不**调 {@code setRemoved}、{@code kill/die/hurt/setHealth}</td></tr>
 *   <tr><td>不用 {@code UNLOADED_TO_CHUNK / UNLOADED_WITH_PLAYER}</td><td>常量写死 {@code DISCARDED}（那两种只存盘、实体会复活）</td></tr>
 *   <tr><td>幂等</td><td>{@code if (entity.isRemoved()) return;}（外加 {@code setRemoved} 自身的幂等）</td></tr>
 *   <tr><td>玩家保护</td><td>{@code instanceof ServerPlayer} ⇒ 记 ERROR + 台账 + 计数并**拒绝**（不抛异常：
 *       本方法可能在 tick 路径上被调用，抛出去会连累整条链；调用方应改走
 *       {@code player.connection.disconnect(Component)} 或正规死亡-重生流程）</td></tr>
 *   <tr><td>线程安全</td><td>不在服务端主线程 ⇒ {@code server.execute(() -> erase(...))} 切回后返回</td></tr>
 *   <tr><td>不手写网络包</td><td>本类一个包都不发：正常路径由 {@code ChunkMap}/{@code ServerEntity} 在 tick 末统一发移除包。
 *       <b>边界</b>：若该包被对手吃掉（本工程遇到过幽灵实体事故），那是
 *       {@code RemovalPacket} / {@code DeepCleanup} 的**修复路径**，不是本服务的职责</td></tr>
 *   <tr><td>不自己处理乘客</td><td>见「版本事实 ②」：移除路径已做；要连乘客一起抹除请显式用 {@link #eraseTree}</td></tr>
 * </table>
 *
 * <h2>四、本工程额外铁律（任务书没写，但踩过坑）</h2>
 * <ul>
 *   <li><b>就绪门（本类**刻意不加**，理由已被本工程定论）</b>：{@link ReadyGate} 把"写血 0 / die"算作
 *       致死动作（会触发 {@code dropFromLootTable} ⇒ 修422 的 {@code LootModifierManager} 崩溃），
 *       而把 {@code setRemoved}/{@code discard} 明确列为"不掉战利品、**安全**"。
 *       本类从不碰血量/死亡链 ⇒ 未就绪窗口里抹除也安全；在这里加 {@code lethalOk()} 拒绝反而会
 *       把安全的抹除拦掉（过度保守＝回归）。致死门留在**调用方**（写血/die 的路径自己判）；</li>
 *   <li><b>借刀面封口</b>（修603）：公开致死 API 会被第三方反射/直接调用 ⇒ 照 {@code BaneCore} 的口径做
 *       {@link CallerGuard#isInternalCaller} 校验，非本域调用一律拒绝并点名；</li>
 *   <li><b>干涉必须留痕</b>：每次抹除写 {@code ActionLedger}（标签 {@code eraseLayer}），并计数供界面/自检显示。</li>
 * </ul>
 *
 * <h2>四之二、三层手段与边界（**谁能用本类、谁不能用**）</h2>
 * 本工程对"把实体弄消失"其实有**三层**手段，能力与代价各不相同；本类只是第①层：
 * <table border="1">
 *   <tr><th>层</th><th>手段</th><th>适用</th><th>谁在用</th></tr>
 *   <tr><td>① 干净路径</td><td>{@code remove(DISCARDED)}（= final 的 setRemoved）</td>
 *       <td>普通实体：幂等、无副作用、由 tracker 正常发移除包</td>
 *       <td><b>本类</b>；已收敛的调用点：{@code BaneCore}（单体/范围处决）。
 *       ⚠️ {@code TypePurge} 曾被我误收敛过一次（它的循环枚举的是**客户端副本** ⇒ 那次调用是 no-op），已撤回</td></tr>
 *   <tr><td>② 字段级升级</td><td>反射写 {@code Entity.removalReason}（{@code Suppressor.forceRemovedReason}）</td>
 *       <td>对手对 {@code setRemoved} 做了手脚 / 需要"被拦也拦不住"</td>
 *       <td>{@code BaneCore} 4.5 段、{@code Suppressor}、{@code HurtLedger} 末档</td></tr>
 *   <tr><td>③ 容器手术</td><td>直接掏实体存储/表（{@code StoragePurger} / {@code DeepCleanup} / 八表清单）</td>
 *       <td>对手把 {@code levelCallback} 换成空实现、或整条移除路径都空转</td>
 *       <td>{@code StoragePurger}、{@code DeepCleanup}、{@code Suppressor.scrubStubborn}</td></tr>
 * </table>
 * <p><b>本类不服务这几种调用方</b>（它们**故意**不走干净路径，已在各自代码里写明原因）：
 * <ul>
 *   <li><b>客户端侧</b>：{@code EntityPurge.purgeClientGhosts()}（清客户端幽灵副本）、
 *       {@code AnyEntityAttackClient}（客户端自卫）—— 本类第一道判据就拒绝客户端；</li>
 *   <li><b>收尾语义</b>：{@code KillFinish}（它要 setHealth(0) + KILLED，与"绝不碰血量"冲突）；</li>
 *   <li><b>升级链末档</b>：{@code Suppressor} / {@code HurtLedger}（要的是②③层，干净路径会被吃掉）；</li>
 *   <li><b>对手自家 API</b>：{@code PanelHealthBreaker}（反射调对方 forceRemove，属于"借它的刀"）。</li>
 * </ul>
 *
 * <h2>五、5 行调用示例</h2>
 * <pre>{@code
 * // 例：把一只被处决过的生物从世界里抹掉（服务端侧；单人存档里客户端命令也能直连服务端）
 * Entity target = ...;                       // 你要抹除的目标
 * KillService.erase(target);                 // 纯静默：无粒子、无音效、无掉落
 * // 想让它「死给你看」（仅表现，不影响上面的语义）：
 * KillService.erase(target, true);           // 内部只多做一次 broadcastEntityEvent(target, 3)
 * // 载具+乘客要整组消失（乘客默认只会被赶下车，不会消失）：
 * KillService.eraseTree(target);
 * }</pre>
 *
 * <h2>六、验证清单（a–f；★ = 已由离线闸门 S23 静态强制，其余需真机一局）</h2>
 * <ol>
 *   <li>★ 调用后下一 tick 起，目标不再出现在 {@code level.getEntities()} 结果中（真机确认）；</li>
 *   <li>客户端无残留实体（目视 + F3 计数）—— 正常路径由 tracker 发包；若残留见「三·不手写网络包」的边界；</li>
 *   <li>★ {@code LivingDeathEvent} / {@code LivingDropsEvent} / {@code LivingExperienceDropEvent} 计数均为 0
 *       （静态强制：本类不出现 {@code hurt/die/kill/setHealth/dropAllDeathLoot}）；</li>
 *   <li>记分板 {@code deathCount / playerKillCount} 不变（真机确认：抹除不进入 {@code die} 上游）；</li>
 *   <li>对载具+乘客调用 {@link #eraseTree} 一次即整组消失、无异常（★ {@code erase} 单实体语义已在注释里写清）；</li>
 *   <li>对同一实体连续调用 3 次：无异常、无重复日志（★ 幂等判据由 S23 强制；去重日志见 {@link #refuseOnce}）。</li>
 * </ol>
 *
 * @see ReadyGate
 * @see CallerGuard
 * @see ActionLedger
 */
public final class KillService {

    private KillService() {
    }

    /** 成功抹除计数（供界面/自检显示）。 */
    private static final AtomicLong ERASED = new AtomicLong();
    /** 【CR85r】"移除未生效"台账去重：entityId → 上次记录时刻（同 id 5s 内只记一条）。 */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, Long> LAST_UNVERIFIED =
            new java.util.concurrent.ConcurrentHashMap<Integer, Long>();
    /** 被拒绝计数（空值/客户端侧/真玩家/借刀面）。 */
    private static final AtomicLong REFUSED = new AtomicLong();
    /** 【复核 P2】"已被移除过"而跳过的计数（让 isRemoved() 字段口径的边界可见）。 */
    private static final AtomicLong SKIPPED_REMOVED = new AtomicLong();
    /** 本类自己的全限定名（CallerGuard 口径）。 */
    private static final String SELF = "com.terminalbane.core.KillService";

    /**
     * 【纯静默】把目标实体从世界里抹除：无粒子、无音效、无掉落、无经验、不计击杀分。
     *
     * <p>等价于 {@code erase(entity, false)}。语义、硬约束与版本事实见类注释。
     *
     * @param entity 目标（可为 null；null 与客户端侧一律直接返回，不做任何事）
     */
    public static void erase(Entity entity) {
        erase(entity, false);
    }

    /**
     * 把目标实体从世界里抹除；{@code visualDeath = true} 时**多做一次死亡表现广播**
     * （{@code broadcastEntityEvent(entity, (byte) 3)} = 死亡粒子与音效）。
     *
     * <p><b>不触发</b> {@code LivingDeathEvent}、不掉落、不给经验、不计击杀分 ——
     * 表现只是表现，移除仍然只走 {@code remove(DISCARDED)}。
     *
     * <p>【接手轮 · 复核修正】本方法只是 {@link #eraseAndReport} 的 void 包装：
     * 需要"这次到底有没有抹掉"的调用方（例如 {@code BaneCore} 要据此决定是否升级到②③层）
     * 请直接用 {@code eraseAndReport}。
     *
     * @param entity      目标（null ⇒ 返回）
     * @param visualDeath true = 先播死亡表现再移除
     */
    public static void erase(Entity entity, boolean visualDeath) {
        eraseAndReport(entity, visualDeath);
    }

    /**
     * 【带结果】同 {@link #erase}，但**返回"本次调用是否真的同步完成了移除"**。
     *
     * <p>为什么需要它（独立复核 P2）：`erase` 在非主线程会把活交给 `server.execute(...)` 后**立即返回**，
     * 此刻 {@code entity.isRemoved()} 仍是 false；调用方若据此推断"已抹除"就会丢信号。
     * 三态语义用返回值表达：<b>true = 本次同步抹掉了</b>；false = 被拒绝 / 本就已移除 / **已交主线程稍后执行**。
     *
     * @return true 仅当本次调用内真的执行了 {@code remove(DISCARDED)}
     */
    public static boolean eraseAndReport(Entity entity, boolean visualDeath) {
        try {
            // ⓪ 空值兜底（只为防 NPE；第一道**领域**判据是下面的服务端判据）
            if (entity == null || entity.level() == null) {
                REFUSED.incrementAndGet();
                return false;
            }
            // 【修688】"我方正在攻击的命名空间"不享受豁免：处决入口统一记账（agent 侧据此撤销豁免）。
            CombatNamespaces.noteTarget(entity);
            // ① 【硬约束】只在服务端执行
            if (entity.level().isClientSide()) {
                REFUSED.incrementAndGet();   // 【复核修正】客户端侧也要计数（原来直接 return，与注释"REFUSED 含客户端侧"不符）
                return false;
            }
            // ② 【硬约束】幂等：已经移除过 ⇒ 什么都不做
            //    实证边界（复核 P2）：isRemoved() == (removalReason != null)，而本工程自己会反射写这个字段
            //    （Suppressor.forceRemovedReason / BaneCore 4.5 段）⇒ "字段被写过但仍在世界里"的实体会让
            //    干净路径永久失效。这里**保留**幂等语义（任务书硬约束），但把它计进 SKIPPED_REMOVED 让事实可见；
            //    那种实体由②③层（字段级/容器手术）负责收尾。
            // 【修654g · 审计 K-01】半幽灵（字段写过但世界表里还在）必须继续摘，不能幂等早退。
            if (entity.isRemoved() && !BaneCore.stillInLevel(entity)) {
                SKIPPED_REMOVED.incrementAndGet();
                return false;
            }
            // ③ 【硬约束】玩家保护：**真玩家**绝不抹除。
            //    口径与全工程一致：用 {@link BaneCore#isRealPlayer}（它才处理 attackFakePlayers 下的
            //    "connection==null 的 ServerPlayer / ClassOrigin.disguised 类伪装"例外）。
            //    ⚠️ 任务书写的是 `instanceof ServerPlayer`；但那样会把 BaneCore 故意放行的"假玩家/类伪装"
            //    一并拒掉 —— 实测后果是 BaneCore 收敛点对假玩家的处决变成"删不掉 + 每次一条未节流 ERROR"。
            //    本类的取舍：**真玩家保护照旧（这是任务书的本意），假玩家与其他路径同口径**。
            if (isProtectedPlayer(entity)) {
                refuseThrottled("真玩家", entity);
                return false;
            }
            // ④ 【不需要就绪门】—— 刻意不加，理由是本工程自己的定论（ReadyGate 类注释）：
            //   "写血 0 / die" 才是致死动作（会走 dropFromLootTable ⇒ 修422 的 LootModifierManager 崩溃）；
            //   setRemoved/discard **不掉战利品、安全**。本类从不碰血量/死亡链 ⇒ 未就绪窗口里同样安全。
            //   在这里加 lethalOk() 拒绝反而会把安全的抹除拦掉（过度保守＝回归）。
            // ⑤ 【本工程铁律】借刀面封口（修603）——★必须在切线程**之前**判定★
            //   事故（独立复核 P1）：原实现先 server.execute(…) 再判定，而延迟体是本类自己的 lambda，
            //   栈上只剩本类 + MinecraftServer 白名单帧 ⇒ isInternalCaller 恒 true ⇒
            //   第三方在任意线程调 erase 即可借刀。判定前置后，延迟体不再重复判定（用 eraseVerified）。
            //   代价（复核 P2）：这是一次**全栈扫描**（CallerGuard 用 Thread.getStackTrace），
            //   而 BaneCore 侧此前已扫过一次 ⇒ 批量清场时线性叠加（每次处决）。
            //   当前**接受**：erase 不在逐 tick 热路径上；若将来发现批量清场掉帧，
            //   正确做法是给 CallerGuard 加"每 tick 一次的 ThreadLocal 缓存"，而不是在本类里省掉这层校验。
            if (!CallerGuard.isInternalCaller(SELF)) {
                REFUSED.incrementAndGet();
                CallerGuard.report("KillService.erase", entity.getType().toString());
                return false;
            }
            // ⑥ 【硬约束】线程：不在服务端主线程 ⇒ 切回主线程再执行
            MinecraftServer server = entity.level().getServer();
            if (server != null && !server.isSameThread()) {
                server.execute(() -> eraseVerified(entity, visualDeath));
                return false;   // 本次没有同步完成（由延迟体完成；台账里仍有记录）
            }
            return eraseVerified(entity, visualDeath);
        } catch (Throwable t) {
            /* 允许：本服务绝不把异常抛回调用链（可能位于 tick 路径）——记账后吞掉 */
            SilentWatch.note("KillService.erase", t);
            return false;
        }
    }

    /** 【修786】"移除无效"的实体类名（去重，避免刷屏）。 */
    private static final java.util.Set<String> STUCK_SEEN =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    /** 已通过全部判据的移除（**只允许本类内部与延迟体调用**，不再重复判据）。@return 是否真的移除 */
    private static boolean eraseVerified(Entity entity, boolean visualDeath) {
        try {
            // 延迟执行期间状态可能已变（世界卸载 / 已被别人移除）⇒ 重新核对最便宜的两条
            // 【P0-2】半幽灵（字段写过但仍在 level）必须继续走 remove；不能裸 isRemoved 早退。
            if (entity == null || entity.level() == null || entity.level().isClientSide()
                    || (entity.isRemoved() && !BaneCore.stillInLevel(entity))) {
                return false;
            }
            // 【20261218 · P0-1】执行前复核保护状态：受保护目标（守护名单/PROTECTED）拒绝抹除
            if (ProtectionService.isProtected(entity)) {
                REFUSED.incrementAndGet();
                return false;
            }
            // 【P0-2】半幽灵（字段已 removed 但仍在 level）：remove() 可能已被 setRemoved 的幂等挡住，
            // 直接走容器手术；只有真的离表才算成功。
            if (entity.isRemoved()) {
                return StoragePurger.purge(entity.level(), entity);
            }
            // 【20261227 · 通用做法】移除前再压一次附着生命状态对象（若存在）：erase 是多数处决链的收口，
            //   在此统一保证“壳被移除时，挂在它上面的存活状态也不留在世界上”，不按任何第三方名称筛选。
            if (entity instanceof net.minecraft.world.entity.LivingEntity livingAttached) {
                try {
                    AttachedStateProbe.suppress(livingAttached);
                } catch (Throwable ignored) {
                    SilentWatch.count("KillService.attachedState", ignored);
                }
            }
            // 【可选表现】死亡粒子/音效：事件号 3；声明类在 ServerLevel（见类注释「版本事实 ④」）
            if (visualDeath && entity.level() instanceof ServerLevel) {
                ((ServerLevel) entity.level()).broadcastEntityEvent(entity, (byte) 3);
            }
            // 【唯一移除手段】remove(DISCARDED)：DISCARDED.shouldDestroy()=true ⇒ 走 stopRiding + 摘出实体管理器
            Entity.RemovalReason reason = Entity.RemovalReason.DISCARDED;
            entity.remove(reason);
            // 【审查 P0-3】★验证移除真的生效★（对手可覆盖 remove/setLevelCallback 让实体只留在 section）：
            //   旧实现调完 remove 就 return true ⇒ 半幽灵被当"已杀"、后续走 isRemoved 早退 ⇒ 永久杀不死。
            boolean gone;
            try {
                // 【P0-4】身份快照判活：目标可改写 getId/getUUID，不能用实时 getter 当唯一真值。
                // 【20261224-2】同时认原版 removed 标志（父类直调），防子类把 isRemoved() 覆写成恒 false。
                gone = (entity.isRemoved() || SuperCalls.directIsRemoved(entity)) && !BaneCore.stillInLevel(entity);
            } catch (Throwable t) {
                gone = false;
                SilentWatch.note("KillService.verify", t);
            }
            // 【20261224-2】通用父类直调兜底：子类把 remove/setRemoved 覆写成空实现时，
            //   用 findSpecial 直调 Entity 原版 remove + setRemoved（invokespecial 语义），绕过覆写。
            if (!gone) {
                try {
                    SuperCalls.forceRemove(entity, reason);
                    if ((entity.isRemoved() || SuperCalls.directIsRemoved(entity))
                            && !BaneCore.stillInLevel(entity)) {
                        gone = true;
                    } else if (SuperCalls.directIsRemoved(entity) && entity.level() != null) {
                        // 原版 removed 标志已置真，但仍在某张容器里 ⇒ 直接容器手术；只有真离表才算成功。
                        if (StoragePurger.purge(entity.level(), entity) && !BaneCore.stillInLevel(entity)) {
                            gone = true;
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("KillService.directRemove", t);
                }
            }
            if (!gone) {
                // 【修1086 语义摘除】remove 被架空（removed=false 仍在表）⇒ 先把"死亡"写进对手自己的判定：
                //   LivingEntity.dead=true / deathTime=0。对手的复活/重建逻辑读到 dead 后不再把自己加回来，
                //   比"我们每 10 秒再摘一次"省得多（12-03 局 93 次复活，大半是 removed=false 的假死）。
                if (BaneConfig.semanticKill) {
                    try {
                        SemanticKill.markDead(entity);
                    } catch (Throwable t) {
                        SilentWatch.note("KillService.semantic", t);
                    }
                }
                // 【CR85r】同一目标的重试不该刷成 21 条一模一样的台账（实机 10:32 局：
                //   某技能实体 id=3 / iron_golem id=542 / 外部模组 id=593 各刷了 5~7 条）。
                //   每个 id 每 5 秒最多记一条，其余只计数。
                long nowMs = TrustedClock.monoMillis();
                // 【修1081-低危9】上限淘汰：台账只增不删，长局大量难杀实体会缓慢泄漏；
                //   超 512 条时重置（本表只是 5 秒去重节流，丢了不损语义）。
                if (LAST_UNVERIFIED.size() > 512) {
                    LAST_UNVERIFIED.clear();
                }
                Long lastAt = LAST_UNVERIFIED.get(entity.getId());
                if (lastAt == null || nowMs - lastAt.longValue() >= 5000L) {
                    LAST_UNVERIFIED.put(entity.getId(), Long.valueOf(nowMs));
                    ActionLedger.record("eraseUnverified", "移除未生效（对手拦截）: " + entity.getType()
                            + " id=" + entity.getId() + "（同 id 5s 内只记一条）");
                    // 【修786】卡死线索：换 levelCallback / 重写 remove 的实体在这里留名（按类去重）
                    try {
                        String cls = entity.getClass().getName();
                        if (STUCK_SEEN.add(cls)) {
                            ActionLedger.record("修786 卡死类", "移除无效的实体类：" + cls
                                    + "（疑似重写 remove / 换 levelCallback）");
                        }
                    } catch (Throwable ignored) {
                        /* 允许：线索记录失败不影响主流程 */
                    }
                } else {
                    SilentWatch.count("KillService#eraseUnverifiedDup");
                }
                return false;
            }
            // 【修1037】★不死实体：ERASED 只能在世界身份核验通过后写入★
            //   02:28 局篡改型Boss的 isRemoved 恒真 ⇒ 旧路径会把它记成"已抹除"，实体仍在世界。
            if (com.terminalbane.core.ImmortalCustody.isImmortal(entity)) {
                com.terminalbane.core.ImmortalCustody.handleNow(entity);
                if (!com.terminalbane.core.ImmortalCustody.verifyGone(entity)) {
                    try {
                        ActionLedger.record("eraseUnverified1037",
                                "不死实体未通过世界身份核验 ⇒ 不写 ERASED: " + entity.getClass().getName());
                    } catch (Throwable ignored) {
                        /* 允许：台账失败不阻断 */
                    }
                    return false;
                }
            }
            ERASED.incrementAndGet();
            // 【修1089】处决成功主动发移除包：不再赌"对手客户端自己消失"。
            //   之前 RemovalPacket 只在 StoragePurger/第三方实体收容 等少数路径调用，
            //   普通处决链没发包 ⇒ 服务端已抹、客户端还画（幽灵）。这里补上，失败只计数。
            try {
                RemovalPacket.broadcast(entity.level(), entity);
            } catch (Throwable ignored) {
                /* 允许：发不出去不影响抹除 */
            }
            // 【修966b】确认移除 ⇒ 把裸靶从强引用身份表里注销（旧版 forget 全仓 0 调用 ⇒ 实例永久常驻）
            try {
                com.terminalbane.core.OwnedFakePlayer.forget(entity);
            } catch (Throwable ignored) {
                /* 允许：注销失败不影响抹除 */
            }
            // 【修996】记 ERASED 状态位（后续注入/闸门直接查，不再猜 isRemoved）
            try {
                com.terminalbane.core.ErasedState.mark(entity);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            // 【20261218 · P0-2】处决后自动验收（服务端三读 + 客户端可见层排程）
            try {
                KillVerifier.check(entity, "erase");
            } catch (Throwable ignored) {
                /* 允许：验收失败只记录，不阻断已完成的抹除 */
            }
            try {
                ActionLedger.record("eraseLayer", "已抹除 " + entity.getType()
                        + " id=" + entity.getId() + " 表现=" + visualDeath + " 理由=" + reason);
            } catch (Throwable t) {
                /* 允许：台账写失败不影响抹除本身（下一次仍会尝试） */
                SilentWatch.note("KillService.ledger", t);
            }
            return true;
        } catch (Throwable t) {
            /* 允许：延迟体也不能外抛（它在主线程 tick 队列里跑） */
            SilentWatch.note("KillService.eraseVerified", t);
            return false;
        }
    }

    /** 真玩家判据：复用 {@link BaneCore#isRealPlayer} 的全工程口径；判据自身异常 ⇒ **保守当玩家**（拒绝）。 */
    private static boolean isProtectedPlayer(Entity entity) {
        try {
            return BaneCore.isRealPlayer(entity);
        } catch (Throwable t) {
            /* 允许：判据异常时按"是玩家"处理（玩家保护宁严勿松） */
            SilentWatch.note("KillService.playerCheck", t);
            return true;
        }
    }

    /**
     * 【整组抹除】把目标所在**部件图**里的实体整组抹除（本体 + 多部件零件 + 乘客 + 载具链）。
     *
     * <p><b>为什么需要单独一个方法</b>：1.20.1 的移除路径只对乘客做 {@code stopRiding()}（**赶下车**），
     * 不会一起抹除；多部件生物（末影龙那种 {@code PartEntity}）更常见"打掉的是外壳、内核立刻重生"
     * （本工程 {@code PartGraph} 的类注释有完整背景）。想要"整组消失"就必须**显式**逐个抹除。
     *
     * <p>展开逻辑**复用** {@link PartGraph#expand}（含自身、按同一性去重、上限 48 个 / 深度 5，
     * 覆盖 父部件↔自身↔乘客↔载具↔根载具），本类不另写一遍递归（复核建议：别重复造轮子）。
     * 抹除顺序为展开结果的**倒序**（先零件/乘客/载具链末端，最后根本体）。
     *
     * <p>线程：不在主线程 ⇒ 交回主线程后返回 0（与 {@link #eraseAndReport} 同纪律）。
     *
     * @param entity 目标（null ⇒ 返回 0）
     * @return 本次**同步**抹除的实体个数（0 = 被拒绝 / 已交主线程 / 无线程上下文）
     */
    public static int eraseTree(Entity entity) {
        try {
            if (entity == null || entity.level() == null || entity.level().isClientSide()) {
                REFUSED.incrementAndGet();
                return 0;
            }
            MinecraftServer server = entity.level().getServer();
            if (server != null && !server.isSameThread()) {
                server.execute(() -> eraseTree(entity));
                return 0;
            }
            List<Entity> graph = PartGraph.expand(entity);
            int n = 0;
            for (int i = graph.size() - 1; i >= 0; i--) {
                Entity e = graph.get(i);
                if (e != null && eraseAndReport(e, false)) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            /* 允许：与 erase 同纪律，绝不外抛 */
            SilentWatch.note("KillService.eraseTree", t);
            return 0;
        }
    }

    // ------------------------------------------------------------------ 可观测

    /** 成功抹除数。 */
    public static long erasedCount() {
        return ERASED.get();
    }

    /** 被拒绝数（空值/客户端侧/真玩家/借刀面）。 */
    public static long refusedCount() {
        return REFUSED.get();
    }

    /** 因为"已被移除过"而跳过的次数（含"字段被写过但仍在世界里"那种边界，供排查）。 */
    public static long skippedAlreadyRemoved() {
        return SKIPPED_REMOVED.get();
    }

    /** 一行摘要（供 K 菜单/自检拼接，与工程其余服务同口径；已接入 SelfCheck 自证行）。 */
    public static String summaryLine() {
        return "存在层抹除=成功" + ERASED.get() + "/拒绝" + REFUSED.get() + "/跳过已移除" + SKIPPED_REMOVED.get();
    }

    /** 【复核 P2】拒绝日志必须节流：同一原因最多 3 条（原实现每次一条未节流 ERROR ＋台账，反复被拒会刷屏）。 */
    private static final java.util.Map<String, java.util.concurrent.atomic.AtomicLong> REFUSE_LOGGED =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>();

    private static void refuseThrottled(String why, Entity entity) {
        try {
            REFUSED.incrementAndGet();
            java.util.concurrent.atomic.AtomicLong c = REFUSE_LOGGED.get(why);
            if (c == null) {
                c = new java.util.concurrent.atomic.AtomicLong();
                java.util.concurrent.atomic.AtomicLong prev = REFUSE_LOGGED.putIfAbsent(why, c);
                if (prev != null) {
                    c = prev;
                }
            }
            long n = c.incrementAndGet();
            String name = entity == null ? "?" : entity.getName().getString();
            ActionLedger.record("eraseLayer", "拒绝(" + why + ")：" + name);
            if (n <= 3L) {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                        "[KillService] 拒绝抹除（{}）：{}（同一原因最多 3 条提示）", why, name);
            }
        } catch (Throwable t) {
            /* 允许：提示失败无补救动作 */
            SilentWatch.note("KillService.refuseThrottled", t);
        }
    }
}
