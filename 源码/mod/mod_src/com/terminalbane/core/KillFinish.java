package com.terminalbane.core;

import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修447 · 「对手模组式收尾」】把击杀的最后一段做成对手模组靶 {@code 外部收尾} 的样子。
 *
 * <p><b>学谁（字节码实证）</b>：对手模组 killEntity 的收尾段动到这些结构 ——
 * {@code EntitySection.f_156827_}(ClassInstanceMultiMap)、{@code EntityLookup.f_156807_/f_156808_}、
 * {@code PersistentEntitySectionManager.f_157491_/f_157494_}、{@code ChunkEntities.f_156787_}、
 * {@code ServerLevel.f_143243_/f_143246_}、{@code ClientLevel.f_171630_}，
 * 并把目标的**体态归零**（{@code deltaMovement / Pose.DYING / 位置与碰撞箱重置}）+ 走 {@code RemovalReason.KILLED}。
 *
 * <p><b>我方差在哪</b>：表摘除我们已有（{@code StoragePurger} 十表 + 深度遍历，修431/433），
 * 但收尾少两步：① 体态归零（摘掉后它仍可能“站着”，观感像没死）；② **同 UUID / 同类型的其它实例**没一起清
 * （复活型对手会留着**重复 UUID** 的幽灵 ⇒ 玩家看到“没杀掉”）。
 *
 * <p>本类做这两步 + 把「类型按住」时长抬到 {@link BaneConfig#killFinishHoldMs}（默认 30 分钟），
 * 让复活型目标在本局内回不来。全程 try/catch，任何一步失败都不影响主链路。
 */
public final class KillFinish {

    /** 收尾次数。 */
    public static final AtomicLong FINISHED = new AtomicLong();
    /** 连带清掉的重复实例数。 */
    public static final AtomicLong DUP_CLEARED = new AtomicLong();
    /** 【修1051】收尾日志节流：同一目标 1 秒最多 1 条。
     *  <p>12-01 22:23 局实证：死循环把这里刷了 786 条（每秒 ~11 条），全在 Server thread 上做磁盘 IO，
     *  本身就是 tick 停摆的放大器。现在只保留"每目标每秒 1 条"，行尾带累计次数，取证信息不丢。 */
    private static final java.util.Map<java.util.UUID, Long> LAST_LOG_AT =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();
    private static final long LOG_GAP_MS = 1000L;

    /** 【CR85】伪造死亡事件时的递归闸（避免我们自己的 onDeath 再调回 finish）。 */
    private static final ThreadLocal<Boolean> ECHO = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static boolean isEchoing() {
        try {
            return Boolean.TRUE.equals(ECHO.get());
        } catch (Throwable t) {
            return false;
        }
    }

    private KillFinish() {
    }

    /**
     * 【CR85f · roadmap 4.3 收窄】这个目标需不需要我们补发"硬移除"（移除包 + 离开事件）？
     *
     * <p>判据：真服务端玩家（假玩家也是 {@link ServerPlayer}）或幽灵候选。
     * **普通生物不补** —— 原版 {@code remove()} 自己会广播移除包，补发只是重复流量。
     */
    private static boolean needsHardRemoval(Entity e) {
        if (e == null) {
            return false;
        }
        if (e instanceof ServerPlayer) {
            return true;
        }
        try {
            return GhostRegistry.isGhostCandidate(e);
        } catch (Throwable t) {
            SilentWatch.count("KillFinish.needsHardRemoval", t);
            return true; // 判据坏了就按老行为：宁可多补一包，也不要漏掉幽灵
        }
    }

    /** 一刀收尾：体态归零 → 类型按住 → 同 UUID / 同类型全清。 */
    public static void finish(Entity target) {
        // 【2026-12-13】自伤会话内全档位做收尾
        if (ModeGate.observationOnly() && !(target != null && SelfKillPass.active(target))) {
            ActionLedger.record("safeMode", "安全模式：跳过收尾"); return;
        }
        if (target == null) {
            return;
        }
        // 【修1285】掉落物/经验球不是对手：绝不做"对手模组式收尾"（体态归零/类型按住/永久封杀）。
        //   以前剑扇形判定扫到圆石会走到这里，打出 修902 永久封杀 + 修906 空间封杀。
        if (target instanceof net.minecraft.world.entity.item.ItemEntity
                || target instanceof net.minecraft.world.entity.ExperienceOrb) {
            return;
        }
        // 【P0-5/K-02】真玩家绝不进入收尾；乘客玩家在下面部件图循环里再排一次。
        // 【2026-12-16】自伤会话也不再例外：收尾会改游戏模式/发摘除包/血量包，对真玩家是破坏性的。
        if (!AttackScope.isAttackTarget(target)
                && target instanceof Player && (BaneCore.isRealPlayer((Player) target)
                || BaneCore.isStructuralRealPlayer(target))) {
            return;
        }
        // 【车45ET · 修610】自家实体（剑御傀儡 / 自研闪电）绝不做"对手模组式收尾"
        //   —— 旧版会把 SwordWarden 体态归零 + `类型按住 1800000ms`（日志 14:11:30 铁证）⇒ 自家傀儡被自家按死
        if (!AttackScope.isAttackTarget(target) && ClassOrigin.isSelfClass(target.getClass())) {
            return;
        }
        // 【修1039】通用血条清理：**失败也尝试**（用户 13:51 局"打完屏幕上方还有血条"）。
        //   登记进 BossBarPurge ⇒ 立即清 render 表/服务端 BossEvent + 60 秒补清；客户端 overlay 由
        //   EntityPurgeClient.janitorBossBars 每秒按名单清并打 `[血条] 已清理：X`。
        try {
            com.terminalbane.core.BossBarPurge.noteDead(target);
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#105", ignored);
            /* 允许：血条清理失败不影响收尾 */
        }
        // 【修1037】已知不死对手：不用"对手模组式收尾"（类型按住/体态归零对它们无效，反而制造假成功）。
        //   先走对象身份收容；世界身份核验不通过 ⇒ 不写任何"已死"状态，留给收容链下轮续做。
        if (com.terminalbane.core.ImmortalCustody.isImmortal(target)) {
            com.terminalbane.core.ImmortalCustody.handleNow(target);
            if (!com.terminalbane.core.ImmortalCustody.verifyGone(target)) {
                ActionLedger.record("killFinishDefer1037",
                        "不死对手未通过世界身份核验 ⇒ 跳过同类收尾");
                return;
            }
        }
        // 【修626-T】半幽灵闸：目标已不在世界实体清单（`@e`/`forge entity list` 搜不到），但我们还拿着它
        //   ⇒ 不再做"收尾输出"（否则就是一遍遍打幽灵：闪电 + 抹消文案 + 类型按住反复触发），
        //   改为**全容器摘除 + 解除按住**，让我们的记忆与世界的真实状态对齐。
        try {
            if (com.terminalbane.core.GhostGate.isHalfGhost(target)) {
                com.terminalbane.core.GhostGate.finishHalfGhost(target);
                return;
            }
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#126", ignored);
        }
        // 【修626-AP · C】部件图：多部件生物/载具链 —— 打死外壳内核会重生 ⇒ **整图一起处理**
        try {
            java.util.List<net.minecraft.world.entity.Entity> graph =
                    com.terminalbane.core.PartGraph.expand(target);
            if (graph.size() > 1) {
                int done = 0;
                for (net.minecraft.world.entity.Entity g : graph) {
                    if (g == null || g == target) {
                        continue;
                    }
                    // 【只排除自己】部件图不再跳过玩家/真玩家；只跳过攻击者本人。
                    if (AttackScope.isAttacker(g)) {
                        continue;
                    }
                    if (!AttackScope.isAttackTarget(g) && g instanceof Player
                            && (BaneCore.isRealPlayer((Player) g)
                            || BaneCore.isStructuralRealPlayer(g))) {
                        continue;
                    }
                    try {
                        // 【修1080】部件图存储强摘挂 atkForceErase：收尾的幽灵清扫对常规移除开关让步
                        //   （关=不摘存储；移除包/血量归零等其余收尾照常）——否则「关=不摘实体存储」承诺被打破。
                        if (com.terminalbane.core.BaneConfig.atkForceErase) {
                            com.terminalbane.core.StoragePurger.purge(g.level(), g);
                        }
                    } catch (Throwable ignored) {
                        SilentWatch.count("killFinish#144", ignored);
                    }
                    try {
                        // 【修1105】就绪门（修422 纪律补齐）：未就绪时跳过写血 0（die→loot 崩溃链），
                        //   discard/KILLED 移除不掉战利品，照常收尾。
                        if (g instanceof net.minecraft.world.entity.LivingEntity le
                                && com.terminalbane.core.ReadyGate.lethalOk()) {
                            le.setHealth(0.0F);
                        } else if (g instanceof net.minecraft.world.entity.LivingEntity) {
                            com.terminalbane.core.ReadyGate.noteBlocked();
                        }
                        // 【接手轮·为何这里**不用** KillService】本类走"体态归零 + KILLED"的收尾语义
                        //   （上面还 setHealth(0)），与 KillService 的"绝不碰血量/不触发死亡链"是两套策略。
                        g.discard();
                        g.remove(net.minecraft.world.entity.Entity.RemovalReason.KILLED);
                        done++;
                    } catch (Throwable ignored) {
                        SilentWatch.count("killFinish#155", ignored);
                    }
                }
                com.terminalbane.core.ActionLedger.record("partGraph",
                        "部件图收尾：" + target.getClass().getSimpleName() + " 的图共 " + graph.size()
                                + " 个实体，额外处理 " + done + " 个（部件/乘客/载具）");
            }
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#162", ignored);
        }
        // ① 体态归零（对手模组 killEntity 的收尾动作）
        try {
            target.setDeltaMovement(0.0D, 0.0D, 0.0D);
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#167", ignored);
        }
        try {
            if (target instanceof LivingEntity le) {
                // 【接手轮 · 复核 P1-2】★自家写血必须开 bypass★：本工程的 {@code LivingEntityHealthGateMixin}
                //   会 cancel 掉"被压制实体"的 setHealth —— 而目标在我们处决流程里**早已进压制名单**，
                //   于是这里的"体态归零 / 血量归零"一直是空操作（收尾血量根本没归零）。
                //   {@code Suppressor.escalate} 早就是这个写法（enterBypass/exitBypass 包住）。
                boolean semPrev = Suppressor.enterBypassFast();
                try {
                    le.setPose(Pose.DYING);
                    // 【修1105】就绪门（修422 纪律补齐）：未就绪只做体态归零，血量归零留给就绪后的补刀链
                    if (com.terminalbane.core.ReadyGate.lethalOk()) {
                        le.setHealth(0.0F);
                    } else {
                        com.terminalbane.core.ReadyGate.noteBlocked();
                    }
                } finally {
                    Suppressor.exitBypass(semPrev);
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#183", ignored);
        }
        try {
            if (target instanceof Mob m) {
                m.setNoAi(true);
            }
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#189", ignored);
        }
        // ② 类型按住（按类名，与既有「类型连坐」同一口径，只是时长可配）
        String type = null;
        try {
            type = target.getClass().getName();
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#195", ignored);
        }
        long hold = Math.max(0L, BaneConfig.killFinishHoldMs);
        // 【审查 P0-1】★类型连坐/类型档案默认关闭★：一次普通击杀不该让"全世界同类"消失。
        //   旧行为（对**所有**目标做全维度同 class 摘除 + 30 分钟类型档案）已确认会：
        //   ① 杀一只牛=全世界的牛消失；② 该类型 NBT 加载被拒 ⇒ 重进存档后永久消失。
        //   要恢复旧行为请显式开 `killFinishTypeSweep`（仍受 StoreSentinel 的原版闸约束）。
        if (type != null && hold > 0L && BaneConfig.killFinishTypeSweep) {
            try {
                TypePurge.sweepType(type, hold);
            } catch (Throwable ignored) {
                SilentWatch.count("killFinish#205", ignored);
            }
        }
        // ③ 同 UUID / 同类型的其它实例（复活的重复幽灵）一起清
        int n = 0;
        int scanned = 0;   // 【审查 P0-1】同 UUID 幽灵清扫上限
        // 【修1046】★前置闸：没被移除的目标不做全维度清扫★
        //   12-01 局实证：`【修447 对手模组式收尾】` 一局打了 953 次，而这里**无条件**
        //   `for (ServerLevel) for (copyAll(getAllEntities()))` —— 3 个维度 × 数千实体 × 列表复制，
        //   953 次 ⇒ 服务端单 tick 卡到 56 秒（`服务端已 56 秒没有 tick`），
        //   玩家移动包积压、整局"能看见但动不了"。
        //   目标还在世界里 = 这一刀本来就没成，扫"同 UUID 的重复幽灵"毫无意义（它自己就是那个东西）。
        boolean goneForSweep = false;
        try {
            goneForSweep = target.isRemoved();
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#220", ignored);
        }
        try {
            if (!goneForSweep) {
                ActionLedger.record("killFinishSkip1046", "目标未移除 ⇒ 跳过全维度同 UUID 清扫（防 tick 停摆）");
            } else {
                MinecraftServer srv = target.getServer();
                String t2 = type;
                if (srv != null) {
                    for (ServerLevel lv : srv.getAllLevels()) {
                        // 【接手轮 · 复核 P1】`getAllEntities()` 返回的是**活视图**（底层 byId 的 values），
                        //   而下面会调 StoragePurger.purge 从同一张表删键 ⇒ 迭代未定义（fastutil 非 fail-fast，
                        //   不抛 CME 但**可能漏清同类型的重复实例**）。先快照再遍历（本文件/仓库既有写法）。
                        for (Entity e : com.terminalbane.core.StoragePurger.copyAll(lv.getAllEntities())) {
                            if (e == null || e == target || e instanceof Player) {
                                continue;
                            }
                            boolean same = false;
                            try {
                                same = e.getUUID().equals(target.getUUID());
                            } catch (Throwable ignored) {
                                SilentWatch.count("killFinish#240", ignored);
                            }
                            // 【审查 P0-1】只清**同 UUID** 的重复幽灵；按 class 名连坐会跨维度清光同类型
                            //   （旧代码：杀一只牛 ⇒ 全世界的牛消失）。真要类型连坐请走 killFinishTypeSweep。
                            if (!same) {
                                continue;
                            }
                            if (++scanned > 8) {
                                ActionLedger.record("killFinishCap", "同 UUID 幽灵清扫超过 8 个，已达上限");
                                break;
                            }
                            try {
                                // 【修1080】同 UUID 幽灵清扫的存储强摘同样挂 atkForceErase（移除包仍广播）。
                                if (com.terminalbane.core.BaneConfig.atkForceErase) {
                                    StoragePurger.purge(lv, e);
                                }
                            } catch (Throwable ignored) {
                                SilentWatch.count("killFinish#253", ignored);
                            }
                            try {
                                RemovalPacket.broadcast(lv, e);
                            } catch (Throwable ignored) {
                                SilentWatch.count("killFinish#257", ignored);
                            }
                            try {
                                GhostRegistry.rememberGhost(e);
                            } catch (Throwable ignored) {
                                SilentWatch.count("killFinish#261", ignored);
                            }
                            n++;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("killFinish#268", ignored);
        }
        if (n > 0) {
            DUP_CLEARED.addAndGet(n);
        }
        // 【CR85 · 取长补短】外部模组 的收尾冗余：移除包 + 离开事件 + 假玩家血量/经验包。
        //   只在服务端、且 killFinishHard 开时做；真玩家在上面就被保护链拦掉了，这里再加一道保险。
        // 【CR85f · roadmap 4.3 收窄】只对「原版移除包不够用」的目标发：假玩家/幽灵实体。
        //   普通生物被 remove 时原版自己会播移除包，我们再补一份纯属重复流量（实机 tick 里的白工）。
        if (BaneConfig.killFinishHard && needsHardRemoval(target)) {
            try {
                Level lv = target.level();
                if (lv != null && !lv.isClientSide()) {
                    RemovalPacket.broadcast(lv, target);
                    MinecraftForge.EVENT_BUS.post(new EntityLeaveLevelEvent(target, lv));
                }
            } catch (Throwable t) {
                SilentWatch.note("KillFinish.hardRemove", t);
            }
            try {
                if (target instanceof ServerPlayer sp && sp.connection != null) {
                    sp.setGameMode(GameType.SURVIVAL);
                    sp.connection.send(new ClientboundSetHealthPacket(0.0F, 0, 0.0F));
                    sp.connection.send(new ClientboundSetExperiencePacket(0.0F, 0, 0));
                }
            } catch (Throwable t) {
                SilentWatch.note("KillFinish.hardPackets", t);
            }
        }
        // 【CR85】可选：伪造一次死亡事件，让只监听 LivingDeathEvent 的模组也走收尾。
        //   默认关；只对非玩家目标；ECHO 闸防止我们自己的 onDeath 递归。
        if (BaneConfig.killFinishEcho && target instanceof LivingEntity le
                && (!(target instanceof Player) || AttackScope.isAttackTarget(target))) {
            ECHO.set(Boolean.TRUE);
            try {
                MinecraftForge.EVENT_BUS.post(new LivingDeathEvent(le, le.damageSources().genericKill()));
            } catch (Throwable t) {
                SilentWatch.note("KillFinish.echoDeath", t);
            } finally {
                ECHO.set(Boolean.FALSE);
            }
        }
        // 【20261227 · 缺口补齐 C-D】统一处决点记录：所有处决收尾路径共用一份（邻接豁免/预检/下一 tick 扫尾）。
        try {
            KillSiteSeal.arm(target);
            KillQuarantine.add(target, "处决收尾");
        } catch (Throwable t) {
            SilentWatch.note("KillFinish.killSite", t);
        }
        long seq = FINISHED.incrementAndGet();
        // 【修1051】节流：同目标 1s 内只打一条（死循环/连续挥剑时不再把日志本身变成卡顿源）
        boolean shout = true;
        try {
            java.util.UUID id = target.getUUID();
            long nowMs = TrustedClock.monoMillis();
            Long last = LAST_LOG_AT.get(id);
            if (last != null && nowMs - last.longValue() < LOG_GAP_MS) {
                shout = false;
            } else {
                LAST_LOG_AT.put(id, Long.valueOf(nowMs));
                if (LAST_LOG_AT.size() > 256) {
                    LAST_LOG_AT.clear();
                }
            }
        } catch (Throwable ignored) {
            shout = true;
        }
        if (shout) {
            try {
                org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                        "[TerminalBane] 【修447 同类收尾】{}：体态归零 ·同UUID/同类型再清 {} 个 ·类型按住 {}ms ·第{}次",
                        target.getName().getString(), n, hold, seq);
            } catch (Throwable ignored) {
                SilentWatch.count("killFinish#332", ignored);
            }
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "收尾=" + FINISHED.get() + "/再清" + DUP_CLEARED.get();
    }
}