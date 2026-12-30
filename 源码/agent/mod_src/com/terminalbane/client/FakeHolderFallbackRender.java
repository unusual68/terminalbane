package com.terminalbane.client;

import com.terminalbane.core.FakeHolderSpawner;
import com.terminalbane.core.SilentWatch;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修703】**兜底自绘**：当原版这一帧没有把假玩家画出来时，用基线渲染器自己画一次。
 *
 * <h2>为什么（本局实证）</h2>
 * 表在、坐标有限、非隐身、第三方死亡名单 已清，模型仍不见；而没有一行日志能说明“渲染到底提交没提交”。
 * 与其继续猜是哪一层（shouldRender / 区块门 / 渲染器克隆 / 顶点源 / 事件取消），
 * 不如给一条**与这些门都无关**的兜底：只要实体还在客户端、我们还有基线渲染器，就保证它出画。
 *
 * <h2>刀法</h2>
 * <ol>
 *   <li>{@code RenderLivingEvent.Pre}（LOWEST + receiveCanceled）记下这一帧哪些在册假玩家
 *       真的走到了渲染事件：{@code RENDERED}（没被取消）/ {@code CANCELED}（被取消）；</li>
 *   <li>{@code RenderLevelStageEvent} AFTER_ENTITIES 时，**不在 RENDERED 里**的在册假玩家
 *       （= 没提交，或提交后被取消）用基线 {@code PlayerRenderer} 在关卡 PoseStack 上补画一次；</li>
 *   <li>正常渲染过的**不画**（防重影）；没有基线渲染器只记 {@code NO_BASELINE}，不硬造。</li>
 * </ol>
 *
 * <p>开关沿用 {@code fakeHolderInvulnerable}；只作用于在册假玩家（{@link FakeHolderRenderProbe#ours}）
 * 与在册归零兽（{@link FakeHolderRenderProbe#isBeast}）。
 *
 * <h2>【修709】为什么必须挂在事件总线上</h2>
 * 本类两处 {@code @SubscribeEvent} 在修703/704 里**从未注册**（既没有 {@code @Mod.EventBusSubscriber}，
 * 也没有任何 {@code EVENT_BUS.register}）。后果是本局（11-14 17:59–18:06）实证的：
 * {@code [修704 渲染裁决]} 永远写 {@code Pre=未到}、{@code 兜底=画0/无基线0/画败0}，
 * 假玩家被外部武器（ItemStars）打到 NaN/DISCARDED 后没有任何补画路径。
 */
@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID,
        value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class FakeHolderFallbackRender {

    /** 兜底自绘次数（自证）。 */
    public static final AtomicLong SELF_DRAW = new AtomicLong();
    /** 想画但没有基线渲染器的次数（自证；不硬造）。 */
    public static final AtomicLong NO_BASELINE = new AtomicLong();
    /** 补画抛出异常的次数（自证：不能静默）。 */
    public static final AtomicLong DRAW_FAIL = new AtomicLong();
    private static volatile boolean drawFailLogged;
    /** 本帧原版**画到了**（Pre 未取消）的实体 id。 */
    private static final Set<Integer> RENDERED = ConcurrentHashMap.newKeySet();
    /** 本帧 Pre 被取消的实体 id。 */
    private static final Set<Integer> CANCELED = ConcurrentHashMap.newKeySet();
    /** 上一帧 INFO 计数（判读用）。 */
    private static volatile long lastSeen;
    private static volatile long lastCanceled;
    private static volatile long lastSelfDraw;

    private FakeHolderFallbackRender() {
    }

    /** 由 ClientEvents 在 RenderTickEvent.START 调用：先让 probe 读上一帧，再清账。 */
    public static void beginFrame() {
        try {
            lastSeen = RENDERED.size() + CANCELED.size();
            lastCanceled = CANCELED.size();
            lastSelfDraw = SELF_DRAW.get();
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderFallbackRender.begin", t);
        }
        RENDERED.clear();
        CANCELED.clear();
    }

    /** 上一帧走到渲染事件的假玩家数。 */
    public static long frameSeen() {
        return lastSeen;
    }

    /** 上一帧渲染事件被取消的假玩家数。 */
    public static long frameCanceled() {
        return lastCanceled;
    }

    /** 上一帧开始时累计自绘次数（probe 判读用）。 */
    public static long frameSelfDraw() {
        return lastSelfDraw;
    }

    /** 这个实体上一帧有没有走到渲染事件（且没被取消）。 */
    public static boolean wasRendered(Entity e) {
        try {
            return e != null && RENDERED.contains(e.getId());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 这个实体上一帧渲染事件有没有被取消。 */
    public static boolean wasCanceled(Entity e) {
        try {
            return e != null && CANCELED.contains(e.getId());
        } catch (Throwable t) {
            return false;
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onRenderLivingPre(RenderLivingEvent.Pre event) {
        try {
            if (!com.terminalbane.core.DefenseSeal.fakeHolderInvulnerable() || event == null) {
                return;
            }
            Entity e = event.getEntity();
            if (!FakeHolderRenderProbe.watched(e)) {
                return;
            }
            int id = e.getId();
            if (event.isCanceled()) {
                CANCELED.add(Integer.valueOf(id));
                RENDERED.remove(Integer.valueOf(id));
            } else if (!CANCELED.contains(Integer.valueOf(id))) {
                RENDERED.add(Integer.valueOf(id));
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderFallbackRender.pre", t);
        }
    }

    @SubscribeEvent
    public static void onRenderStage(RenderLevelStageEvent event) {
        try {
            if (event == null || event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
                return;
            }
            if (!com.terminalbane.core.DefenseSeal.fakeHolderInvulnerable()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            if (FakeHolderSpawner.removing()) {
                return;
            }
            // 【修709】补画对象 = 在册假玩家 + 在册归零兽（两者都可能在原版渲染链里被静默吞掉）
            List<Entity> fakes = new ArrayList<Entity>(FakeHolderRenderProbe.fakes(mc));
            for (Entity b : FakeHolderRenderProbe.beasts(mc)) {
                if (b != null && !fakes.contains(b)) {
                    fakes.add(b);
                }
            }
            if (fakes.isEmpty()) {
                return;
            }
            MultiBufferSource.BufferSource buffer;
            try {
                buffer = mc.renderBuffers().bufferSource();
            } catch (Throwable t) {
                SilentWatch.note("FakeHolderFallbackRender.buffer", t);
                return;
            }
            PoseStack pose = event.getPoseStack();
            float partial = event.getPartialTick();
            for (Entity e : fakes) {
                try {
                    if (wasRendered(e)) {
                        continue; // 原版这一帧画到了 ⇒ 不重复画
                    }
                    boolean beast = FakeHolderRenderProbe.isBeast(e);
                    if (beast && !BeastClientAnchor.isRenderable(e)) {
                        continue; // 【修725】旧副本（removed/NaN）不画，等锚清掉
                    }
                    EntityRenderer<?> renderer = beast ? beastRenderer(mc, e)
                            : FakeHolderRenderGuard.playerRendererBaseline(mc, e);
                    if (renderer == null) {
                        NO_BASELINE.incrementAndGet();
                        com.terminalbane.core.GuardEvents.reportThrottled("fhFallbackNoBase",
                                "[修704 兜底自绘] 拿不到" + (beast ? "归零兽" : "假玩家")
                                        + "渲染器（直调/表/自建全失败）⇒ 本帧不画｜"
                                        + FakeHolderRenderGuard.line());
                        continue;
                    }
                    draw(mc, e, renderer, pose, buffer, partial, beast);
                } catch (Throwable t) {
                    DRAW_FAIL.incrementAndGet();
                    if (!drawFailLogged) {
                        drawFailLogged = true;
                        com.terminalbane.core.GuardEvents.reportThrottled("fhFallbackFail",
                                "[修704 兜底自绘] 补画抛异常（本局首次）：" + t);
                    }
                    SilentWatch.note("FakeHolderFallbackRender.one", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderFallbackRender.stage", t);
        }
    }

    /**
     * 【修709】归零兽的渲染器：从当前 dispatcher 直调取（已由 {@code AnnihilationBeastRenderer} 注册）。
     * 不缓存实例——对手会把 dispatcher/表换掉，缓存一个旧实例等于把旧渲染器钉死。
     */
    private static EntityRenderer<?> beastRenderer(Minecraft mc, Entity e) {
        try {
            net.minecraft.client.renderer.entity.EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
            if (erd == null) {
                return null;
            }
            EntityRenderer<?> r = erd.getRenderer(e);
            // 【修725】对手模组把 dispatcher 表换成 EmptyEntityRenderer 时，不能拿它兜底（画不出来）。
            if (!(r instanceof com.terminalbane.client.renderer.AnnihilationBeastRenderer)) {
                com.terminalbane.client.renderer.AnnihilationBeastRenderer own =
                        com.terminalbane.client.renderer.AnnihilationBeastRenderer.fallback();
                if (own != null) {
                    return own;
                }
            }
            return r;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderFallbackRender.beastRenderer", t);
            return null;
        }
    }

    /** 补画一次（camera 相对坐标 + 关卡 PoseStack；画完立刻 endBatch）。 */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void draw(Minecraft mc, Entity e, EntityRenderer renderer, PoseStack pose,
                             MultiBufferSource.BufferSource buffer, float partial, boolean beast) {
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        pose.pushPose();
        try {
            pose.translate(e.getX() - cam.x, e.getY() - cam.y, e.getZ() - cam.z);
            renderer.render(e, e.getYRot(), partial, pose, buffer, LightTexture.pack(15, 15));
            // 【修729】原版渲染被对手模组的 第三方渲染调度器 跳过时，F3+B 碰撞箱也会一起没有。
            //   兜底自绘既然已经接手模型，就把判定箱一起画出来（碰撞箱也是用户验收项）。
            if (mc.getEntityRenderDispatcher().shouldRenderHitBoxes()) {
                AABB box = e.getBoundingBox().move(-cam.x, -cam.y, -cam.z);
                LevelRenderer.renderLineBox(pose, buffer.getBuffer(RenderType.lines()), box,
                        1.0F, 0.0F, 0.0F, 1.0F);
            }
        } finally {
            pose.popPose();
        }
        try {
            buffer.endBatch();
        } catch (Throwable ignored) {
            /* 允许：flush 失败不影响“已经提交过顶点”这件事，下一帧还会补 */
        }
        long n = SELF_DRAW.incrementAndGet();
        com.terminalbane.core.GuardEvents.reportThrottled("fhFallbackDraw:" + (beast ? "beast" : "fake"),
                "[修704 兜底自绘] 原版这一帧没画" + (beast ? "归零兽" : "假玩家")
                        + " ⇒ 已补画（id=" + e.getId()
                        + "，renderer=" + renderer.getClass().getName() + "）｜累计=" + n);
    }

    /** 自证行。 */
    public static String line() {
        return "兜底自绘=画" + SELF_DRAW.get() + "/无基线" + NO_BASELINE.get() + "/画败" + DRAW_FAIL.get()
                + "｜上帧达" + lastSeen + "/取消" + lastCanceled;
    }
}
