package com.terminalbane.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.terminalbane.core.DeathFxQueue;
import com.terminalbane.core.GhostRegistry;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】客户端死亡动画驱动器（时间驱动 + 渲染帧计数驱动）：
 * 改血命中/进入死亡态后，让被渲染的目标在约 20 tick（1000ms）内真正“闪红 + 倒地”：
 * <ul>
 *   <li>{@code LivingEntity.hurtTime/hurtDuration}（红闪；至少覆盖 500ms 或 {@link #HURT_MIN_FRAMES} 个渲染帧中较晚者，且不超过 1.2s 窗口）；</li>
 *   <li>{@code LivingEntity.deathTime} 按<b>真实时间 + 渲染帧数</b> 1→20：
 *       {@code want=min(时间公式, 1+已渲染帧数*3)}（每帧最多推进 3；低帧率下逐步倒地，不会首帧直接 20）；
 *       配合 {@code LivingEntityRenderer.setupRotations} 的 90° 倒地与 {@code getOverlayCoords} 的受伤/死亡 overlay；</li>
 *   <li>到 20 后再保持约 200ms（总窗口 1200ms = 24 tick）；未获服务端确认的误伤目标之后清掉强制状态并出名单；</li>
 *   <li>【20261225 修复】来源为 {@code serverDeathState}/{@code packet}（服务端确认死亡）的目标：
 *       窗口结束后<b>保持 deathTime=20 倒地直到 removed/幽灵清理（上限 12s）</b>，不再恢复成站立；
 *       1.2s 后若本窗口已渲染帧数不足 {@link #MIN_RENDER_FRAMES} 帧，继续推进/保持，帧数达标后才进入保持判定；</li>
 *   <li>名单按 <b>UUID</b> 记录（{@code entityId} 只做快速索引），来源 serverDeathState/swordClient/packet 等；重复触发幂等；</li>
 *   <li>渲染前由 {@code RenderLivingEvent.Pre}（{@link ClientDeathRender}）与 {@code EntityRenderDispatcher.render} 前
 *       （{@code HiddenVisualGuardMixin} → {@link #applyPreRender}）强制写字段，因此<b>不依赖实体 tick</b>、
 *       也不依赖服务端移除链；tick 仍可推进（兼容旧路径）且负责过期清理；</li>
 *   <li>【20261225 修复】{@code ClientDeathPoseMixin} 在 {@code LivingEntityRenderer.render} 调完 {@code setupRotations}
 *       之后调 {@link #applyAfterSetupRotations}：若第三方 Renderer 在 setupRotations 里清零/压低 deathTime，
 *       按原版公式补 Z 轴 90° 翻转并恢复 deathTime；同时替换 {@code getOverlayCoords} 调用，活动窗口内强制红 overlay；</li>
 *   <li>查找实体：{@code mc.level.getEntity(id)} 失败时按 UUID 扫 {@code entitiesForRendering()}，再回退到登记时
 *       保存的弱引用（客户端命中目标/上次渲染实体）——覆盖“被服务端很快移除/被隐藏但仍被渲染”的副本。</li>
 * </ul>
 *
 * <p><b>纯渲染边界（诚实口径）</b>：
 * <ul>
 *   <li>能覆盖：① 目标还在客户端实体表但 tick 冻结/不推进 deathTime；② 目标已 removed/不在实体表，
 *       但同实例仍被某个第三方渲染器或我方的兜底自绘（FakeHolderFallbackRender 等）用 {@code LivingEntityRenderer}
 *       或 {@code EntityRenderDispatcher} 画出来；③ 对手把同一个客户端实体对象拿进自己的纯渲染回调里读取
 *       hurtTime/deathTime（tick 会通过弱引用继续写字段）；④ 服务端 hp 包未到/被拦截时剑客户端分支已登记。</li>
 *   <li>盖不到：对手在渲染回调里<b>完全自建</b>的假模型（不进实体系统、我们拿不到对象）——没有可写的字段，
 *       也无从调用它的渲染方法；只能靠对方自己读取上述实体状态或由服务端权威包驱动游戏内实体。</li>
 *   <li>不覆盖：{@code ModRenderFilter}（hideModMobRender，用户显式要求永不画模组生物）与 {@code RenderHazard}
 *       的取消；它们仍在死亡动画之前生效。</li>
 * </ul>
 *
 * <p>只做视觉：不改血量/不取消/不补发移除；真移走由服务端死亡链与幽灵清理完成。本类只在客户端加载，
 * 服务端经 {@code core.DeathFxClientBridge} 反射调用（专用服 no-op）。
 */
public final class ClientDeathFx {

    /** deathTime 从 1 推进到 20 的时长（= 20 tick）。 */
    private static final long PROGRESS_MS = 1000L;
    /** 到 20 后再保持的时长（4 tick），随后清掉强制字段并出名单。 */
    private static final long HOLD_MS = 200L;
    private static final long ALIVE_MS = PROGRESS_MS + HOLD_MS;
    private static final long ALIVE_NANOS = ALIVE_MS * 1_000_000L;
    /**
     * 服务端确认死亡的目标在 1.2s 窗口结束后至少应已渲染的帧数（可配置常量）。
     * 低帧率下不足则继续推进/保持 deathTime 直到帧数达标；正常 fps 在 1.2s 内远多于该值，不增加时长。
     */
    private static final int MIN_RENDER_FRAMES = 6;
    /** 红闪至少覆盖的渲染帧数（与 500ms 取较晚者；仍受 1.2s 窗口与 isActive 约束）。 */
    private static final int HURT_MIN_FRAMES = 4;
    /** 低帧步进：deathTime 每渲染帧最多推进 3（上限 = 1+已渲染帧数*3）。 */
    private static final int FRAME_STEP = 3;
    /**
     * 【20261225】服务端已确认死亡（serverDeathState/packet）的目标：1.2s 动画窗口之后保持倒地，
     * 直到客户端 removed/幽灵清理（上限 12s）。覆盖 LOCK_GRACE_TICKS=20 的服务端宽限 + 卡顿（实测 2~4s）。
     */
    private static final long CONFIRMED_HOLD_MS = 12_000L;
    private static final long CONFIRMED_HOLD_NANOS = CONFIRMED_HOLD_MS * 1_000_000L;
    /** hurtTime 红闪持续时长（10 tick）。 */
    private static final long HURT_MS = 500L;
    /** 渲染路径顺带清理过期名单的节流（tick 冻结时仍能过期）。 */
    private static final long PRUNE_INTERVAL_NANOS = 200_000_000L;

    /** 一条死亡动画记录（按 UUID 唯一；开始时间/是否已开始/来源/原始字段值）。 */
    private static final class Fx {
        final UUID uuid;
        /** 本轮窗口起点；服务端确认死亡（首次）时会重启窗口，故非 final。 */
        volatile long startNanos;
        /** 本轮名单保持时长：普通 1200ms；服务端确认死亡后为 CONFIRMED_HOLD_NANOS（保持倒地直到移除）。 */
        volatile long aliveNanos = ALIVE_NANOS;
        /** true = 来源含 serverDeathState/packet（服务端确认死亡），finish 不得恢复成站立。 */
        volatile boolean serverConfirmed;
        volatile boolean holdLogged;
        volatile boolean poseFixLogged;
        /** 本窗口已渲染帧数（applyRender/applyPreRender/applyAfterSetupRotations 同一帧只计一次）。 */
        volatile int framesDone;
        volatile long lastCountFrame;
        volatile long lastCountNanos;
        /** 1.2s 窗口后因渲染帧数不足而延长（每 UUID 一次，供自证/计数）。 */
        volatile boolean lowFpsExtended;
        volatile int entityId;
        volatile String source;
        volatile String name;
        /** 仅客户端侧登记时保存的实体弱引用（服务端内置服登记的是服务端实体 → 不保存）。 */
        volatile WeakReference<Entity> entityRef;
        /** 最近一次成功施加动画的实体弱引用（过期清理时把误伤的目标恢复原状）。 */
        volatile WeakReference<LivingEntity> lastRef;
        /** 是否已经开始播放（首帧成功强制字段）。 */
        volatile boolean played;
        /** 是否已强制过字段（保存了 prev* 原值）。 */
        volatile boolean forced;
        /** 【20261225】我方剑登记的模拟死亡：动画结束后清除本地副本（待摘队列），而不是恢复站立。 */
        volatile boolean clearAfterDeath;
        /** 清除是否已排队（幂等）。 */
        volatile boolean clearQueued;
        /** 自定义渲染器（非 LivingEntityRenderer）是否由调度器施加了模拟死亡倾倒姿态。 */
        volatile boolean dispatchPose;
        volatile boolean loggedRender;
        volatile int prevDeathTime;
        volatile int prevHurtTime;
        volatile int prevHurtDuration;

        Fx(UUID uuid, int entityId, long startNanos, String source) {
            this.uuid = uuid;
            this.entityId = entityId;
            this.startNanos = startNanos;
            this.source = source;
        }
    }

    private static final Map<UUID, Fx> ACTIVE = new ConcurrentHashMap<UUID, Fx>();
    /** entityId → UUID 快速索引（仅作加速；最终以 UUID 为准，防 id 复用误伤）。 */
    private static final Map<Integer, UUID> BY_ID = new ConcurrentHashMap<Integer, UUID>();
    private static final AtomicLong STARTED = new AtomicLong();
    private static final AtomicLong PLAYED = new AtomicLong();
    private static final AtomicLong IDEMPOTENT = new AtomicLong();
    private static final AtomicLong APPLIED = new AtomicLong();
    private static final AtomicLong RENDER_HITS = new AtomicLong();
    private static final AtomicLong RENDER_ONLY = new AtomicLong();
    private static final AtomicLong CANCELED = new AtomicLong();
    private static final AtomicLong MISSING = new AtomicLong();
    private static final AtomicLong RESTORED = new AtomicLong();
    private static final AtomicLong LOW_FPS_EXTENDED = new AtomicLong();
    private static final AtomicLong RENDERED_FRAMES = new AtomicLong();
    /** 【20261225】模拟死亡完成后排入客户端清除队列的次数（渲染器插桩收尾）。 */
    private static final AtomicLong CLEARED = new AtomicLong();
    /**
     * 每个 RenderTick START 递增一次（frameTick）；用于同一渲染帧内
     * applyRender / applyPreRender / applyAfterSetupRotations 的帧计数去重。
     */
    private static volatile long renderFrameSeq;
    private static volatile long lastPruneNanos;

    private ClientDeathFx() {
    }

    // ------------------------------------------------------------------ 登记入口（线程安全）

    /**
     * 【20261225】登记一个死亡动画目标（幂等：同一 UUID 在窗口内重复触发不重置开始时间、不重播）。
     * 允许从内置服服务端线程经反射桥调用：只读取 id/UUID/名字；只有客户端侧实体才保存弱引用。
     */
    public static void begin(Entity e, String source) {
        try {
            if (e == null) {
                return;
            }
            Entity ref = e;
            try {
                if (e instanceof net.minecraftforge.entity.PartEntity<?> part) {
                    Entity parent = part.getParent();
                    if (parent != null) {
                        ref = parent;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.count("ClientDeathFx.begin.part", t);
            }
            UUID uuid = ref.getUUID();
            if (uuid == null) {
                return;
            }
            register(ref.getId(), uuid, source, ref, safeName(ref));
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.begin", t);
        }
    }

    /** 联机包（terminalbane:hp，deathFx=true）用：只有 entityId + UUID，没有实体引用。 */
    public static void beginRaw(int entityId, UUID uuid, String source) {
        try {
            if (uuid == null) {
                return;
            }
            register(entityId, uuid, source, null, null);
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.beginRaw", t);
        }
    }

    private static void register(int entityId, UUID uuid, String source, Entity ref, String name) {
        long now = System.nanoTime();
        String src = normalizeSource(source);
        Fx fx = ACTIVE.get(uuid);
        if (fx != null) {
            if (now - fx.startNanos < fx.aliveNanos) {
                mergeExisting(fx, entityId, src, ref, name, now);
                return;
            }
            // 上一轮已过期但尚未被 tick/渲染清理：只摘名单（不在此处写实体字段，可能来自服务端线程），再开新一轮
            drop(fx);
        }
        Fx fresh = new Fx(uuid, entityId, now, src);
        fresh.clearAfterDeath = src.toLowerCase(java.util.Locale.ROOT).contains("sword");
        if (isServerConfirmedSource(src)) {
            fresh.serverConfirmed = true;
            fresh.aliveNanos = CONFIRMED_HOLD_NANOS;
        }
        if (name != null && !name.isEmpty()) {
            fresh.name = name;
        }
        attachRef(fresh, ref);
        Fx prev = ACTIVE.putIfAbsent(uuid, fresh);
        if (prev != null) {
            mergeExisting(prev, entityId, src, ref, name, now);
            return;
        }
        if (entityId != 0) {
            BY_ID.put(Integer.valueOf(entityId), uuid);
        }
        STARTED.incrementAndGet();
    }

    private static void mergeExisting(Fx fx, int entityId, String src, Entity ref, String name, long now) {
        IDEMPOTENT.incrementAndGet();
        if (src != null && src.toLowerCase(java.util.Locale.ROOT).contains("sword")) {
            fx.clearAfterDeath = true;
        }
        boolean incomingConfirm = isServerConfirmedSource(src);
        boolean firstConfirm = incomingConfirm && !fx.serverConfirmed;
        if (firstConfirm) {
            // 【20261225】客户端 swordClient 先起跑、服务端死亡态/包后到：服务端确认时重启整段 1.2s 动画
            //   （重新触发闪红 + 完整倒地时间），之后进入“保持倒地直到移除”阶段。
            fx.serverConfirmed = true;
            fx.startNanos = now;
            fx.aliveNanos = CONFIRMED_HOLD_NANOS;
            fx.holdLogged = false;
            fx.framesDone = 0;
            fx.lastCountFrame = 0L;
            fx.lastCountNanos = 0L;
            fx.lowFpsExtended = false;
        } else if (incomingConfirm) {
            fx.aliveNanos = Math.max(fx.aliveNanos, CONFIRMED_HOLD_NANOS);
        }
        mergeSource(fx, src);
        if (firstConfirm) {
            reportConfirm(fx, name, src);
        }
        if (entityId != 0 && entityId != fx.entityId) {
            int old = fx.entityId;
            fx.entityId = entityId;
            BY_ID.put(Integer.valueOf(entityId), fx.uuid);
            if (old != 0) {
                BY_ID.remove(Integer.valueOf(old), fx.uuid);
            }
        }
        attachRef(fx, ref);
        if (name != null && !name.isEmpty() && (fx.name == null || fx.name.isEmpty())) {
            fx.name = name;
        }
    }

    private static void attachRef(Fx fx, Entity ref) {
        if (ref == null) {
            return;
        }
        try {
            // 只有客户端实体才能当渲染/驱动对象；内置服服务端线程登记的是服务端实体，不能当客户端实体用。
            if (ref.level() != null && ref.level().isClientSide()) {
                fx.entityRef = new WeakReference<Entity>(ref);
            }
        } catch (Throwable t) {
            SilentWatch.count("ClientDeathFx.attachRef", t);
        }
    }

    private static String normalizeSource(String source) {
        if (source == null || source.isEmpty()) {
            return "unknown";
        }
        return source;
    }

    /** 来源是否代表“服务端确认死亡”（内置服桥 serverDeathState / 联机包 packet，或合并后的组合来源）。 */
    private static boolean isServerConfirmedSource(String source) {
        return source != null && (source.contains("serverDeathState") || source.contains("packet"));
    }

    private static void mergeSource(Fx fx, String source) {
        if (source == null || source.isEmpty()) {
            return;
        }
        synchronized (fx) {
            String cur = fx.source;
            if (cur == null || cur.isEmpty()) {
                fx.source = source;
                return;
            }
            if (cur.contains(source)) {
                return;
            }
            fx.source = cur.length() + source.length() < 64 ? cur + "+" + source : cur;
        }
    }

    // ------------------------------------------------------------------ 入口：客户端 tick（兼容旧路径）

    /** 由客户端 tick 调用（END 阶段）；消费队列 + 按真实时间推进 + 过期清理。 */
    public static void tick(Minecraft mc) {
        try {
            if (mc == null || mc.level == null) {
                clear();
                return;
            }
            drainQueue();
            if (ACTIVE.isEmpty()) {
                return;
            }
            long now = System.nanoTime();
            Iterator<Map.Entry<UUID, Fx>> it = ACTIVE.entrySet().iterator();
            while (it.hasNext()) {
                Fx fx = it.next().getValue();
                if (now - fx.startNanos >= fx.aliveNanos) {
                    it.remove();
                    finish(fx, mc);
                    continue;
                }
                Entity e = lookup(mc, fx);
                if (fx.serverConfirmed && gone(fx, e)) {
                    it.remove();
                    finish(fx, mc);
                    continue;
                }
                if (e instanceof LivingEntity le) {
                    if (applyTo(fx, le, now)) {
                        APPLIED.incrementAndGet();
                        noteLowFpsIfDue(fx, le, now);
                        noteHoldIfDue(fx, le, now);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.tick", t);
        }
    }

    // ------------------------------------------------------------------ 入口：渲染前/渲染时驱动

    /**
     * 由 ClientEvents.onRenderTick(START) 调用（在 GameRenderer.render 之前、任何关卡/实体渲染之前）：
     * 每个渲染帧按真实时间推进名单内全部目标，不依赖实体 tick / 服务端移除链。
     * <p>覆盖：① 渲染回调里直接读取同一客户端实体 hurtTime/deathTime 的第三方纯渲染；
     * ② 不经过 RenderLivingEvent 的自定义 EntityRenderer。首次在渲染帧应用时按 UUID 节流打一条自证。
     */
    public static void frameTick() {
        try {
            // 每个渲染帧起点递增帧号；同一帧内各驱动点用它对帧计数去重。
            renderFrameSeq = renderFrameSeq + 1L;
            if (DeathFxQueue.hasPending()) {
                drainQueue();
            }
            if (ACTIVE.isEmpty()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            long now = System.nanoTime();
            for (Fx fx : ACTIVE.values()) {
                if (now - fx.startNanos >= fx.aliveNanos) {
                    finish(fx, mc);
                    continue;
                }
                Entity e = lookup(mc, fx);
                if (fx.serverConfirmed && gone(fx, e)) {
                    finish(fx, mc);
                    continue;
                }
                if (e instanceof LivingEntity le && applyTo(fx, le, now)) {
                    if (!fx.loggedRender) {
                        fx.loggedRender = true;
                        boolean inLevel = inLevelTables(mc, le);
                        reportFirst(fx, le, "渲染帧", inLevel);
                    }
                    noteLowFpsIfDue(fx, le, now);
                    noteHoldIfDue(fx, le, now);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.frameTick", t);
        }
    }

    /**
     * 渲染事件 {@code RenderLivingEvent.Pre} 入口（由 {@link ClientDeathRender} 调用）：
     * 对任何被渲染且 UUID 在名单里的 {@code LivingEntity} 强制写死亡动画字段，按真实时间推进。
     * 纯渲染/实体 tick 冻结/服务端先移除的情况都靠这一帧级驱动生效。
     */
    public static boolean applyRender(LivingEntity le) {
        try {
            if (le == null) {
                return false;
            }
            if (DeathFxQueue.hasPending()) {
                drainQueue();
            }
            long now = System.nanoTime();
            pruneIfDue(now);
            Fx fx = ACTIVE.get(le.getUUID());
            if (fx == null) {
                return false;
            }
            if (now - fx.startNanos >= fx.aliveNanos) {
                finish(fx, Minecraft.getInstance());
                return false;
            }
            if (fx.serverConfirmed && gone(fx, le)) {
                finish(fx, Minecraft.getInstance());
                return false;
            }
            if (!applyTo(fx, le, now)) {
                return false;
            }
            countRenderFrame(fx);
            RENDER_HITS.incrementAndGet();
            APPLIED.incrementAndGet();
            if (!fx.loggedRender) {
                fx.loggedRender = true;
                boolean inLevel = inLevelTables(Minecraft.getInstance(), le);
                reportFirst(fx, le, "RenderLivingEvent", inLevel);
            }
            noteLowFpsIfDue(fx, le, now);
            noteHoldIfDue(fx, le, now);
            return true;
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.applyRender", t);
            return false;
        }
    }

    /**
     * 在 {@code EntityRenderDispatcher.render} 之前（HiddenVisualGuardMixin）对任意实体强制字段：
     * 覆盖自定义 EntityRenderer（不经过 RenderLivingEvent）+ LivingEntityRenderer 双重保险。
     * 不重复计入“渲染命中”（由 RenderLivingEvent 计数），也不写日志。
     */
    public static void applyPreRender(Entity e) {
        try {
            if (!(e instanceof LivingEntity le) || ACTIVE.isEmpty()) {
                return;
            }
            if (DeathFxQueue.hasPending()) {
                drainQueue();
            }
            Fx fx = ACTIVE.get(le.getUUID());
            if (fx == null) {
                return;
            }
            long now = System.nanoTime();
            if (now - fx.startNanos >= fx.aliveNanos) {
                finish(fx, Minecraft.getInstance());
                return;
            }
            if (fx.serverConfirmed && gone(fx, le)) {
                finish(fx, Minecraft.getInstance());
                return;
            }
            if (applyTo(fx, le, now)) {
                countRenderFrame(fx);
                noteLowFpsIfDue(fx, le, now);
                noteHoldIfDue(fx, le, now);
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.applyPreRender", t);
        }
    }

    /**
     * 【20261225 · 渲染器插桩】在 {@code EntityRenderDispatcher} 真正调用目标渲染器之前（Redirect 包住
     * 渲染器 render）：对正在模拟死亡的目标做最后一层插桩。
     *
     * <p>普通 {@link LivingEntityRenderer} 子类已由 ClientDeathPoseMixin 在 setupRotations 后补倒地；
     * 本方法负责**不继承 LivingEntityRenderer 的自定义渲染器**：在调度器的实体原点 PoseStack 上直接做
     * 90° 死亡倾倒（按动画进度 0→90°），并计帧/推进；返回 true 表示本方法已 pushPose，调用方必须 pop。
     */
    public static boolean onDispatchRender(Entity entity, EntityRenderer<?> renderer, PoseStack poseStack) {
        try {
            if (!(entity instanceof LivingEntity le) || poseStack == null || ACTIVE.isEmpty()) {
                return false;
            }
            if (DeathFxQueue.hasPending()) {
                drainQueue();
            }
            Fx fx = ACTIVE.get(le.getUUID());
            if (fx == null) {
                return false;
            }
            long now = System.nanoTime();
            if (now - fx.startNanos >= fx.aliveNanos) {
                finish(fx, Minecraft.getInstance());
                return false;
            }
            if (fx.serverConfirmed && gone(fx, le)) {
                finish(fx, Minecraft.getInstance());
                return false;
            }
            applyTo(fx, le, now);
            if (!(renderer instanceof LivingEntityRenderer)) {
                float progress = Mth.clamp((float) (now - fx.startNanos) / (float) (PROGRESS_MS * 1_000_000L), 0.0F, 1.0F);
                poseStack.pushPose();
                poseStack.mulPose(Axis.ZP.rotationDegrees(90.0F * progress));
                fx.dispatchPose = true;
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.onDispatchRender", t);
        }
        return false;
    }

    /** 与 {@link #onDispatchRender} 配对：弹回姿态、给自定义渲染器计帧，并在动画结束时清除。 */
    public static void onDispatchRenderEnd(Entity entity, PoseStack poseStack) {
        try {
            if (!(entity instanceof LivingEntity le)) {
                return;
            }
            Fx fx = ACTIVE.get(le.getUUID());
            if (fx == null) {
                return;
            }
            if (fx.dispatchPose) {
                fx.dispatchPose = false;
                if (poseStack != null) {
                    poseStack.popPose();
                }
            }
            countRenderFrame(fx);
            long now = System.nanoTime();
            if (now - fx.startNanos >= fx.aliveNanos) {
                finish(fx, Minecraft.getInstance());
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.onDispatchRenderEnd", t);
        }
    }

    /**
     * 对任意实体应用死亡动画帧（兼容 API/诊断用）：按真实时间（nanoTime）推进；不计渲染命中。
     * @return true = 该实体在名单内且本次强制了动画字段
     */
    public static boolean applyFrame(Entity e, long nowNanos) {
        try {
            if (!(e instanceof LivingEntity le)) {
                return false;
            }
            Fx fx = ACTIVE.get(e.getUUID());
            if (fx == null) {
                return false;
            }
            if (nowNanos - fx.startNanos >= fx.aliveNanos) {
                finish(fx, Minecraft.getInstance());
                return false;
            }
            if (fx.serverConfirmed && gone(fx, le)) {
                finish(fx, Minecraft.getInstance());
                return false;
            }
            if (!applyTo(fx, le, nowNanos)) {
                return false;
            }
            APPLIED.incrementAndGet();
            noteLowFpsIfDue(fx, le, nowNanos);
            noteHoldIfDue(fx, le, nowNanos);
            return true;
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.applyFrame", t);
            return false;
        }
    }

    /** 兼容：未给时间戳时用当前 nanoTime。 */
    public static boolean applyFrame(Entity e) {
        return applyFrame(e, System.nanoTime());
    }

    /**
     * 【20261225 根因修复】由 {@code ClientDeathPoseMixin} 在 {@code LivingEntityRenderer.render} 调完
     * {@code setupRotations} 之后调用（早于 {@code getOverlayCoords} 与模型绘制）：
     * 若目标 Renderer 在 setupRotations 里把 deathTime 清零/压低，按原版公式补上缺失的
     * Z 轴死亡翻转，并把 deathTime 恢复到本帧进度值供 overlay 使用；对不篡改 deathTime 的 Renderer 差值=0，不重复旋转。
     */
    public static void applyAfterSetupRotations(LivingEntity le, PoseStack poseStack, float partialTicks) {
        try {
            if (le == null || poseStack == null || ACTIVE.isEmpty()) {
                return;
            }
            Fx fx = ACTIVE.get(le.getUUID());
            if (fx == null) {
                return;
            }
            long now = System.nanoTime();
            if (now - fx.startNanos >= fx.aliveNanos) {
                finish(fx, Minecraft.getInstance());
                return;
            }
            if (fx.serverConfirmed && gone(fx, le)) {
                finish(fx, Minecraft.getInstance());
                return;
            }
            long elapsed = Math.max(0L, now - fx.startNanos);
            int want = wantedDeathTime(fx, elapsed);
            int actual = le.deathTime; // setupRotations 之后、模型绘制之前的真实值（被清零时 = 0）
            float wantDeg = deathDegrees(want, partialTicks);
            float actualDeg = actual > 0 ? deathDegrees(actual, partialTicks) : 0.0F;
            if (wantDeg > actualDeg + 0.01F) {
                // 原版旋转是线性叠加：补差角 = 原版公式(want) - 原版公式(actual)，随后再恢复 deathTime。
                poseStack.mulPose(Axis.ZP.rotationDegrees(wantDeg - actualDeg));
                if (!fx.poseFixLogged) {
                    fx.poseFixLogged = true;
                    try {
                        String nm = fx.name == null || fx.name.isEmpty() ? safeName(le) : fx.name;
                        GuardEvents.reportThrottled("deathFxPoseFix:" + fx.uuid,
                                "[改血·纯渲染死亡动画] Renderer 在 setupRotations 清掉死亡态 ⇒ 已补原版 Z 轴翻转"
                                        + "｜目标=" + nm + "｜UUID=" + fx.uuid
                                        + "｜setup后deathTime=" + actual + "｜本帧want=" + want
                                        + "｜补角=" + String.format(java.util.Locale.ROOT, "%.1f°", wantDeg - actualDeg));
                    } catch (Throwable ignored) {
                        /* 允许：诊断日志失败不影响渲染 */
                    }
                }
            }
            if (!applyTo(fx, le, now)) {
                return;
            }
            countRenderFrame(fx);
            noteLowFpsIfDue(fx, le, now);
            noteHoldIfDue(fx, le, now);
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.applyAfterSetupRotations", t);
        }
    }

    /** 该实体当前是否处于死亡动画窗口内（供渲染隐藏门/幽灵清理让位；服务端确认死亡的目标保持到移除/上限）。 */
    public static boolean isActive(Entity e) {
        try {
            if (e == null || ACTIVE.isEmpty()) {
                return false;
            }
            Fx fx = ACTIVE.get(e.getUUID());
            if (fx == null) {
                return false;
            }
            long elapsed = System.nanoTime() - fx.startNanos;
            if (elapsed < ALIVE_NANOS) {
                return true;
            }
            if (!fx.serverConfirmed || elapsed >= fx.aliveNanos) {
                return false;
            }
            return !gone(fx, e);
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasActive() {
        return !ACTIVE.isEmpty();
    }

    /** 渲染事件被取消（目标仍处于动画窗口）时计数，供自证/排查。 */
    public static void noteCanceled() {
        CANCELED.incrementAndGet();
    }

    /** 只读计数行（GuardPulse 经反射调用；无副作用）。 */
    public static String line() {
        return "死亡动画=启动" + STARTED.get() + "/已播" + PLAYED.get()
                + "/幂等" + IDEMPOTENT.get()
                + "/帧" + APPLIED.get() + "/渲染" + RENDER_HITS.get()
                + "/纯渲染" + RENDER_ONLY.get() + "/取消" + CANCELED.get()
                + "/失联" + MISSING.get() + "/恢复" + RESTORED.get()
                + "/在动" + ACTIVE.size()
                + "/最少帧" + MIN_RENDER_FRAMES + "/红闪帧" + HURT_MIN_FRAMES
                + "/渲染帧" + RENDERED_FRAMES.get() + "/低帧延长" + LOW_FPS_EXTENDED.get()
                + "/清除" + CLEARED.get();
    }

    // ------------------------------------------------------------------ 内部：推进/清理

    /** 按真实时间把字段强制到当前进度；返回 false = 已过期/无效。 */
    private static boolean applyTo(Fx fx, LivingEntity le, long now) {
        long elapsed = now - fx.startNanos;
        if (elapsed < 0L) {
            elapsed = 0L;
        }
        if (elapsed >= fx.aliveNanos) {
            return false;
        }
        long elapsedMs = elapsed / 1_000_000L;
        if (!fx.forced) {
            fx.prevDeathTime = le.deathTime;
            fx.prevHurtTime = le.hurtTime;
            fx.prevHurtDuration = le.hurtDuration;
            fx.forced = true;
        }
        int want = wantedDeathTime(fx, elapsed);
        if (le.deathTime < want) {
            le.deathTime = want;
        }
        le.hurtDuration = 10;
        int effFrames = framesBeforeCurrent(fx);
        // 红闪：至少 500ms 或 HURT_MIN_FRAMES 个渲染帧中较晚者；但不超过 1.2s 窗口（低帧下也不拖到保持阶段）。
        boolean hurtWindow = elapsed < ALIVE_NANOS
                && (elapsedMs < HURT_MS || effFrames < HURT_MIN_FRAMES);
        if (hurtWindow) {
            int h = elapsedMs < HURT_MS ? (int) Math.max(1L, 10L - elapsedMs / 50L) : 1;
            if (le.hurtTime < h) {
                le.hurtTime = h;
            }
        } else if (le.hurtTime > 0) {
            le.hurtTime = 0;
        }
        if (fx.name == null || fx.name.isEmpty()) {
            fx.name = safeName(le);
        }
        WeakReference<LivingEntity> r = fx.lastRef;
        if (r == null || r.get() != le) {
            fx.lastRef = new WeakReference<LivingEntity>(le);
        }
        if (!fx.played) {
            fx.played = true;
            PLAYED.incrementAndGet();
        }
        return true;
    }

    /** 过期/撤下：出名单 + 清强制状态。真正死了/已移除的目标保留倒地姿态；仍活着的误伤目标恢复原 deathTime。 */
    private static void finish(Fx fx, Minecraft mc) {
        drop(fx);
        if (!fx.forced) {
            return;
        }
        // 同一 UUID 在清理前已开新一轮动画（过期后再次命中）：旧轮不得把新轮字段恢复掉。
        Fx newer = ACTIVE.get(fx.uuid);
        if (newer != null && newer != fx) {
            return;
        }
        try {
            LivingEntity le = lastEntity(fx, mc);
            if (le == null) {
                MISSING.incrementAndGet();
                return;
            }
            le.hurtTime = 0;
            // 【20261225 · 渲染器插桩收尾】我方剑登记的模拟死亡：动画/保持窗口结束 ⇒ 排入客户端待摘队列
            //   （Clear：PendingClientDrops.offer → 客户端 tick 按对象身份摘除 + 渲染隐藏门立即挡掉），
            //   不再恢复成站立；覆盖自定义渲染器不响应死亡字段、服务端移除包慢/丢的窗口。
            if (fx.clearAfterDeath && fx.played) {
                boolean queued = false;
                try {
                    queued = PendingClientDrops.offer(le);
                } catch (Throwable t) {
                    SilentWatch.count("ClientDeathFx.clearOffer", t);
                }
                if (queued) {
                    fx.clearQueued = true;
                    CLEARED.incrementAndGet();
                    GuardEvents.reportThrottled("deathFxClear:" + fx.uuid,
                            "[改血·渲染死亡] 模拟死亡完成 ⇒ 已排入客户端清除：" + fx.name
                                    + "｜来源=" + fx.source + "｜帧=" + fx.framesDone + "/" + MIN_RENDER_FRAMES
                                    + "｜服务端确认=" + fx.serverConfirmed);
                }
                if (le.deathTime < 20) {
                    le.deathTime = 20;
                }
                return;
            }
            if (fx.serverConfirmed) {
                // 【20261225】服务端已确认死亡（serverDeathState/packet）：绝不恢复成站立；正常路径由
                //   tick/frameTick 在 removed/幽灵清理时摘名单，这里是超时/清场兜底：保持 deathTime=20。
                if (le.deathTime < 20) {
                    le.deathTime = 20;
                }
                return;
            }
            boolean deadLike = le.isRemoved() || le.isDeadOrDying();
            if (!deadLike) {
                // 误伤（服务端没真死/只是纯视觉）：清掉强制倒地状态，避免目标永久躺地上。
                le.deathTime = Math.max(0, fx.prevDeathTime);
                if (fx.prevHurtDuration > 0) {
                    le.hurtDuration = fx.prevHurtDuration;
                } else {
                    le.hurtDuration = 10;
                }
                RESTORED.incrementAndGet();
            }
            // deadLike：保留当前 deathTime（通常已是 20）交给原版移除/幽灵清理。
        } catch (Throwable t) {
            SilentWatch.count("ClientDeathFx.finish", t);
        }
    }

    private static LivingEntity lastEntity(Fx fx, Minecraft mc) {
        try {
            WeakReference<LivingEntity> lr = fx.lastRef;
            LivingEntity le = lr == null ? null : lr.get();
            if (le != null && fx.uuid.equals(le.getUUID())) {
                return le;
            }
            WeakReference<Entity> er = fx.entityRef;
            Entity e = er == null ? null : er.get();
            if (e instanceof LivingEntity l2 && fx.uuid.equals(l2.getUUID())) {
                return l2;
            }
            if (mc != null) {
                Entity found = lookup(mc, fx);
                if (found instanceof LivingEntity l3 && fx.uuid.equals(l3.getUUID())) {
                    return l3;
                }
            }
        } catch (Throwable t) {
            SilentWatch.count("ClientDeathFx.lastEntity", t);
        }
        return null;
    }

    private static void drop(Fx fx) {
        ACTIVE.remove(fx.uuid, fx);
        int id = fx.entityId;
        if (id != 0) {
            BY_ID.remove(Integer.valueOf(id), fx.uuid);
        }
    }

    /** 清空名单（退出世界/切换维度时由 tick 调）；不写实体字段。 */
    private static void clear() {
        ACTIVE.clear();
        BY_ID.clear();
    }

    private static void pruneIfDue(long now) {
        if (ACTIVE.isEmpty()) {
            return;
        }
        long last = lastPruneNanos;
        if (last != 0L && now - last < PRUNE_INTERVAL_NANOS) {
            return;
        }
        lastPruneNanos = now;
        for (Fx fx : ACTIVE.values()) {
            if (now - fx.startNanos >= fx.aliveNanos) {
                finish(fx, Minecraft.getInstance());
            }
        }
    }

    private static void drainQueue() {
        try {
            DeathFxQueue.Req r;
            while ((r = DeathFxQueue.poll()) != null) {
                if (r.uuid != null) {
                    beginRaw(r.entityId, r.uuid, r.source);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.drainQueue", t);
        }
    }

    // ------------------------------------------------------------------ 查找实体（id → 渲染表扫描 → 弱引用）

    private static Entity lookup(Minecraft mc, Fx fx) {
        Entity found = null;
        // ① entityId 快速路径
        if (mc != null && mc.level != null) {
            int id = fx.entityId;
            if (id != 0) {
                try {
                    Entity byId = mc.level.getEntity(id);
                    if (matches(byId, fx)) {
                        found = byId;
                    }
                } catch (Throwable t) {
                    SilentWatch.count("ClientDeathFx.lookup.id", t);
                }
            }
        }
        // ② 弱引用快路径（已 removed/纯渲染残留常在此命中，避免每帧扫描渲染表）
        if (found == null) {
            Entity ref = refEntity(fx);
            if (ref != null && !removed(ref)) {
                found = ref;
            }
        }
        // ③ 按 UUID 扫客户端渲染表（getEntity 失败/副本不在 byId 表）
        if (found == null && mc != null && mc.level != null) {
            try {
                for (Entity en : mc.level.entitiesForRendering()) {
                    if (matches(en, fx)) {
                        found = en;
                        break;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.count("ClientDeathFx.lookup.scan", t);
            }
        }
        // ④ 弱引用兜底（即使已 removed 仍返回，供纯渲染残留继续写字段）
        if (found == null) {
            found = refEntity(fx);
        }
        if (found != null) {
            syncFound(fx, found);
        }
        return found;
    }

    private static Entity refEntity(Fx fx) {
        try {
            WeakReference<Entity> er = fx.entityRef;
            Entity e = er == null ? null : er.get();
            if (matches(e, fx)) {
                return e;
            }
            WeakReference<LivingEntity> lr = fx.lastRef;
            Entity l = lr == null ? null : lr.get();
            if (matches(l, fx)) {
                return l;
            }
        } catch (Throwable t) {
            SilentWatch.count("ClientDeathFx.refEntity", t);
        }
        return null;
    }

    private static boolean removed(Entity e) {
        try {
            return e == null || e.isRemoved();
        } catch (Throwable t) {
            return true;
        }
    }

    private static boolean matches(Entity e, Fx fx) {
        return e != null && fx != null && fx.uuid != null && fx.uuid.equals(e.getUUID());
    }

    private static void syncFound(Fx fx, Entity found) {
        try {
            int id = found.getId();
            if (id != 0 && id != fx.entityId) {
                int old = fx.entityId;
                fx.entityId = id;
                BY_ID.put(Integer.valueOf(id), fx.uuid);
                if (old != 0) {
                    BY_ID.remove(Integer.valueOf(old), fx.uuid);
                }
            }
            if (fx.name == null || fx.name.isEmpty()) {
                fx.name = safeName(found);
            }
        } catch (Throwable t) {
            SilentWatch.count("ClientDeathFx.syncFound", t);
        }
    }

    private static boolean inLevelTables(Minecraft mc, Entity le) {
        try {
            if (mc == null || mc.level == null || le == null) {
                return false;
            }
            ClientLevel level = mc.level;
            try {
                if (level.getEntity(le.getId()) == le) {
                    return true;
                }
            } catch (Throwable t) {
                SilentWatch.count("ClientDeathFx.inLevel.id", t);
            }
            try {
                for (Entity en : level.entitiesForRendering()) {
                    if (en == le) {
                        return true;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.count("ClientDeathFx.inLevel.scan", t);
            }
        } catch (Throwable t) {
            SilentWatch.count("ClientDeathFx.inLevel", t);
        }
        return false;
    }

    private static String safeName(Entity e) {
        try {
            if (e == null) {
                return "?";
            }
            net.minecraft.network.chat.Component n = e.getName();
            String s = n == null ? null : n.getString();
            if (s != null && !s.isEmpty()) {
                return s;
            }
            return e.getType().toShortString();
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 服务端确认死亡的目标是否已从客户端移除/进入幽灵名单（保持阶段结束；e=null 时仅看幽灵名单，避免过早丢弃）。 */
    private static boolean gone(Fx fx, Entity e) {
        if (fx == null || !fx.serverConfirmed) {
            return false;
        }
        try {
            if (e == null) {
                return GhostRegistry.isRememberedGhost(fx.uuid);
            }
            if (e.isRemoved()) {
                return true;
            }
            return GhostRegistry.isRememberedGhost(fx.uuid);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 服务端确认死亡的目标：1.2s 且已渲染帧数达标后进入保持判定；未确认目标仍按 1.2s。 */
    private static boolean animationComplete(Fx fx, long now) {
        if (fx == null) {
            return true;
        }
        if (now - fx.startNanos < ALIVE_NANOS) {
            return false;
        }
        if (!fx.serverConfirmed) {
            return true;
        }
        return fx.framesDone >= MIN_RENDER_FRAMES;
    }

    /**
     * 本帧（尚未计入当前帧）已渲染的帧数：在同一渲染帧内，applyPreRender 先计数、applyRender /
     * applyAfterSetupRotations 后调用时，用 lastCountFrame 判断并扣掉当前帧，保证同一帧内 want/hurt 判定一致。
     */
    private static int framesBeforeCurrent(Fx fx) {
        int f = fx.framesDone;
        long fid = renderFrameSeq;
        if (fid > 0L && fx.lastCountFrame == fid) {
            f = Math.max(0, f - 1);
        }
        return f;
    }

    /**
     * 死亡时间步进：{@code want = min(按时间公式, 1 + 已渲染帧数*FRAME_STEP)}，夹在 1..20。
     * <ul>
     *   <li>时间公式：{@code min(20, 1 + elapsedMs/50)}（与原实现一致；正常 fps 约 1s 到 20）；</li>
     *   <li>帧步进：每渲染帧最多 +3，低帧率下逐步倒地（不会一帧直接从 1 跳到 20）。</li>
     * </ul>
     */
    private static int wantedDeathTime(Fx fx, long elapsedNanos) {
        long elapsedMs = Math.max(0L, elapsedNanos) / 1_000_000L;
        int byTime = (int) Math.min(20L, 1L + elapsedMs / 50L);
        int byFrames = 1 + framesBeforeCurrent(fx) * FRAME_STEP;
        int want = Math.min(byTime, byFrames);
        if (want < 1) {
            want = 1;
        }
        if (want > 20) {
            want = 20;
        }
        return want;
    }

    /**
     * 记一帧（applyRender / applyPreRender / applyAfterSetupRotations 共用；同一 renderFrameSeq 只计一次）。
     * frameTick 未运行（帧号=0）时退化为 4ms 时间窗去重，避免同一次 render 的三个驱动点重复计数。
     */
    private static void countRenderFrame(Fx fx) {
        try {
            if (fx == null) {
                return;
            }
            long fid = renderFrameSeq;
            if (fid > 0L) {
                if (fx.lastCountFrame == fid) {
                    return;
                }
                fx.lastCountFrame = fid;
                fx.framesDone++;
                fx.lastCountNanos = System.nanoTime();
                RENDERED_FRAMES.incrementAndGet();
                return;
            }
            long now = System.nanoTime();
            if (now - fx.lastCountNanos < 4_000_000L) {
                return;
            }
            fx.lastCountNanos = now;
            fx.framesDone++;
            RENDERED_FRAMES.incrementAndGet();
        } catch (Throwable t) {
            SilentWatch.count("ClientDeathFx.countRenderFrame", t);
        }
    }

    /** 低帧延长自证：serverConfirmed 目标 1.2s 后帧数仍不足 MIN_RENDER_FRAMES 时打一条（每 UUID 一次）。 */
    private static void noteLowFpsIfDue(Fx fx, LivingEntity le, long now) {
        try {
            if (fx == null || fx.lowFpsExtended || !fx.serverConfirmed || fx.holdLogged) {
                return;
            }
            long elapsed = now - fx.startNanos;
            if (elapsed < ALIVE_NANOS || fx.framesDone >= MIN_RENDER_FRAMES) {
                return;
            }
            fx.lowFpsExtended = true;
            LOW_FPS_EXTENDED.incrementAndGet();
            String nm = fx.name == null || fx.name.isEmpty() ? safeName(le) : fx.name;
            GuardEvents.reportThrottled("deathFxLowFps:" + fx.uuid,
                    "[改血·纯渲染死亡动画] 低帧延长：1.2s 窗口后仅渲染 " + fx.framesDone + " 帧（少于最少 "
                            + MIN_RENDER_FRAMES + " 帧）⇒ 继续推进/保持 deathTime 直到帧数达标｜目标=" + nm
                            + "｜UUID=" + fx.uuid
                            + "｜已渲染帧=" + fx.framesDone
                            + "｜最少帧=" + MIN_RENDER_FRAMES
                            + "｜deathTime=" + le.deathTime
                            + "｜已用ms=" + (elapsed / 1_000_000L));
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.noteLowFpsIfDue", t);
        }
    }

    /** 服务端确认死亡的目标在“1.2s 且已渲染帧数达标”后打一条“保持倒地”自证（每 UUID 一次）。 */
    private static void noteHoldIfDue(Fx fx, LivingEntity le, long now) {
        try {
            if (fx == null || fx.holdLogged || !animationComplete(fx, now)) {
                return;
            }
            fx.holdLogged = true;
            String nm = fx.name == null || fx.name.isEmpty() ? safeName(le) : fx.name;
            GuardEvents.reportThrottled("deathFxHold:" + fx.uuid,
                    "[改血·纯渲染死亡动画] 已过 1.2s 窗口（帧数达标）⇒ 服务端确认死亡，保持倒地直到移除｜目标=" + nm
                            + "｜来源=" + fx.source
                            + "｜UUID=" + fx.uuid
                            + "｜deathTime=" + le.deathTime
                            + "｜hurtTime=" + le.hurtTime
                            + "｜已渲染帧=" + fx.framesDone
                            + "｜最少帧=" + MIN_RENDER_FRAMES
                            + "｜低帧延长=" + (fx.lowFpsExtended ? "是" : "否"));
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.noteHoldIfDue", t);
        }
    }

    /** 原版 LivingEntityRenderer.setupRotations 的死亡翻转角（deathTime 0→20，getFlipDegrees 默认 90°）。 */
    private static float deathDegrees(int deathTime, float partialTicks) {
        try {
            float f = ((float) deathTime + partialTicks - 1.0F) / 20.0F * 1.6F;
            if (f < 0.0F) {
                f = 0.0F;
            }
            f = Mth.sqrt(f);
            if (f > 1.0F) {
                f = 1.0F;
            }
            return f * 90.0F;
        } catch (Throwable t) {
            return 0.0F;
        }
    }

    /** 服务端确认到达（swordClient 合并到 serverDeathState/packet）时留一条自证。 */
    private static void reportConfirm(Fx fx, String fallbackName, String src) {
        try {
            String nm = fx.name != null && !fx.name.isEmpty() ? fx.name
                    : (fallbackName != null && !fallbackName.isEmpty() ? fallbackName : "?");
            GuardEvents.reportThrottled("deathFxConfirm:" + fx.uuid,
                    "[改血·纯渲染死亡动画] 服务端确认死亡 ⇒ 重启窗口并保持倒地｜目标=" + nm
                            + "｜新来源=" + src
                            + "｜合并来源=" + fx.source
                            + "｜UUID=" + fx.uuid
                            + "｜服务端确认=是");
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.reportConfirm", t);
        }
    }

    /** 首次在渲染帧命中：按目标 UUID 节流一条自证（实体存在=是否仍在客户端实体表；否 ⇒ 纯渲染路径）。 */
    private static void reportFirst(Fx fx, LivingEntity le, String driver, boolean inLevel) {
        try {
            if (!inLevel) {
                RENDER_ONLY.incrementAndGet();
            }
            String nm = fx.name == null || fx.name.isEmpty() ? safeName(le) : fx.name;
            GuardEvents.reportThrottled("deathFxRender:" + fx.uuid,
                    "[改血·纯渲染死亡动画] 目标=" + nm
                            + "｜来源=" + fx.source
                            + "｜实体存在=" + (inLevel ? "是" : "否")
                            + "｜驱动=" + driver
                            + "｜UUID=" + fx.uuid
                            + "｜deathTime=" + le.deathTime
                            + "｜hurtTime=" + le.hurtTime
                            + "｜纯渲染目标=" + RENDER_ONLY.get()
                            + "｜已渲染帧=" + fx.framesDone
                            + "｜最少帧=" + MIN_RENDER_FRAMES
                            + "｜红闪帧=" + HURT_MIN_FRAMES);
        } catch (Throwable t) {
            SilentWatch.note("ClientDeathFx.reportFirst", t);
        }
    }
}
