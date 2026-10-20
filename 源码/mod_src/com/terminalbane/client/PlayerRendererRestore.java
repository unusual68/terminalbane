package com.terminalbane.client;

import java.util.concurrent.atomic.AtomicLong;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【修390】真 3D 手持恢复（绕「渲染链读空 / 事件被取消 / 渲染器被接管」三层接管）。
 *
 * <p><b>javap 校正过的两个事实（本车踩坑，记在这）</b>：
 * <ol>
 *   <li>{@code EntityRenderDispatcher} 在 1.20.1 **没有公开的 register(...)**（渲染器注册表私有，
 *       且 SRG 环境下反射字段名不可用——铁律⑤）⇒ 运行时“写回原版玩家渲染器”这条路走不通；
 *       要真写回得靠 agent 侧字节改写（下一车）。本类改为**只检测+记账**；</li>
 *   <li>第一人称手持渲染走 {@code GameRenderer → ItemInHandRenderer}（不是 PlayerRenderer）⇒ 对手吞手持
 *       的重点在 **RenderHandEvent 层**或 {@code ItemInHandRenderer}（实机证据：事件里 {@code item=空}
 *       而客户端快捷栏有剑）。</li>
 * </ol>
 *
 * <p><b>本类刀法（“绕过”而非“硬写回”）</b>：
 * <ol>
 *   <li><b>双探针</b>：{@code HIGHEST} 记录事件到达；{@code LOWEST} 查 {@code isCanceled()}
 *       与「事件 stack 空但背包选中槽有真物」；</li>
 *   <li><b>不信事件里的 stack</b>：兜底绘制**改从客户端 Inventory 选中槽取真物**
 *       （判据用注册名/`Items.AIR`，不看 `isEmpty()`——治“假空”）；</li>
 *   <li><b>兜底触发</b>：①事件被取消 或 ②“读空”（实机症状）⇒ 在
 *       {@code RenderLevelStageEvent.AFTER_ENTITIES} 的相机空间自绘
 *       （`ItemRenderer.renderStatic` + `FIRST_PERSON_RIGHT_HAND`）；</li>
 *   <li><b>玩家渲染器检测</b>：每 2 秒看 dispatcher 给玩家的渲染器是不是原版 {@code PlayerRenderer}，
 *       不是 ⇒ 记账＋告警（第三视角/手模异常的证据面）。</li>
 * </ol>
 *
 * <p><b>诚实边界</b>：兜底自绘是**近似姿态**（相机前方右下），只为“看得见手里有什么”；
 * 真·写回原版渲染路径需 agent 字节改写（下一车：把“继承 PlayerRenderer/GameRenderer 的接管类”的
 * override 改写成 {@code super.xxx(...)} 转发）。
 */
@Mod.EventBusSubscriber(modid = com.terminalbane.TerminalBaneMod.MODID,
        value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class PlayerRendererRestore {

    private static final AtomicLong REPLACED = new AtomicLong();
    private static final AtomicLong CANCELS = new AtomicLong();
    private static final AtomicLong MISMATCH = new AtomicLong();
    private static final AtomicLong FALLBACK_FRAMES = new AtomicLong();
    /** 【修394】因为画错坐标空间而被**抑制**的兜底帧数（原神绘制请求）。 */
    private static final AtomicLong FALLBACK_SUPPRESSED = new AtomicLong();
    private static volatile long lastCheckMs;
    private static volatile String lastName = "";
    private static volatile boolean handEventSeen;
    private static volatile boolean needFallback;
    /** 【修394】“事件空而背包有物”的连续帧计数（去抖用）。 */
    private static volatile int MISMATCH_STREAK;
    /** 【修394】3D 兜底绘制开关：**默认关**（实测它画在世界坐标空间 ⇒ 产物固定不动、多出一个模型）；
     *  故意用非 final 字段：避免 `if(常量)` 导致后续代码被判 unreachable。 */
    private static volatile boolean ENABLE_3D_FALLBACK = false;

    private PlayerRendererRestore() {
    }

    private static boolean nonEmpty(ItemStack st) {
        try {
            return st != null && st.getItem() != Items.AIR
                    && !"air".equals(String.valueOf(BuiltInRegistries.ITEM.getKey(st.getItem()).getPath()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 从客户端背包取“真·选中槽物品”（判据不信 isEmpty）。 */
    private static ItemStack realSelected() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return null;
            }
            Inventory inv = mc.player.getInventory();
            if (inv == null) {
                return null;
            }
            ItemStack st = inv.getItem(inv.selected);
            return nonEmpty(st) ? st : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 检测①：玩家渲染器被替换（**只记账**，写回需 agent 字节改写）。 */
    @SubscribeEvent
    public static void onClientTick(net.minecraftforge.event.TickEvent.ClientTickEvent event) {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        try {
            if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null || mc.player == null) {
                return;
            }
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastCheckMs < 10_000L) {   // 【修626-CS29】2s → 10s：指纹=对 258 个字段反射取值，属周期性固定开销
                return;
            }
            lastCheckMs = now;
            // 【修392】顺手驱动「手持渲染器字段写回」（同一个 2 秒 ticker）
            try {
                ItemInHandRestore.tick();
            } catch (Throwable ignored) {
            }
            // 【修395-W49】顺手驱动「死亡界面/界面接管」只记账
            try {
                DeathScreenWatch.tick();
            } catch (Throwable ignored) {
            }
            // 【修398·②】渲染宿主写回（非 final 真靶：renderers map 实例/条目守护；final 靶默认只记账）
            try {
                RenderHostRestore.tick();
            } catch (Throwable ignored) {
            }
            // 【修397-W56】配置指纹：首轮建基线，其后每轮复核（防对手关我方开关 ⇒ 静默失效）
            try {
                com.terminalbane.core.ConfigFingerprint.snapshot(com.terminalbane.core.BaneConfig.class);
                com.terminalbane.core.ConfigFingerprint.verify(com.terminalbane.core.BaneConfig.class);
            } catch (Throwable ignored) {
            }
            EntityRenderDispatcher d = mc.getEntityRenderDispatcher();
            if (d == null) {
                return;
            }
            Object r = null;
            try {
                r = d.getRenderer(mc.player);
            } catch (Throwable ignored) {
            }
            if (r == null) {
                return;
            }
            String cn = r.getClass().getName();
            if ("net.minecraft.client.renderer.entity.player.PlayerRenderer".equals(cn)) {
                return;
            }
            long n = REPLACED.incrementAndGet();
            lastName = cn;
            GuardEvents.reportThrottled("prr390",
                    "[修390 玩家渲染器检测] dispatcher 给玩家用的是 " + cn + "（非原版 PlayerRenderer，第 " + n
                            + " 次）⇒ 第三视角/手模可能被接管；本 mod 无公开 API 可不重启写回"
                            + "（SRG 下反射字段名不可用）⇒ 待 agent 侧字节改写");
        } catch (Throwable ignored) {
        }
    }

    /** 探针①（HIGHEST）：事件到达。 */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onRenderHandEarly(RenderHandEvent event) {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        try {
            handEventSeen = true;
        } catch (Throwable ignored) {
        }
    }

    /** 探针②（LOWEST）：判定是否需要兜底（被取消 或 事件 stack 空而背包有真物）。 */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onRenderHandLate(RenderHandEvent event) {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        try {
            boolean canceled = event.isCanceled();
            boolean eventHasItem = nonEmpty(event.getItemStack());
            // 【车45BF ·修550】只有「事件说空」时才去读背包真物（原来每帧都读：getItem + 注册表键查询）
            ItemStack real = eventHasItem ? null : realSelected();
            boolean mismatch = !eventHasItem && real != null;
            // 【修394】去抖：连续 ≥20 帧都“事件空、背包有物”才算“读空”（帧级噪声不触发）
            if (mismatch) {
                MISMATCH_STREAK++;
            } else {
                MISMATCH_STREAK = 0;
            }
            mismatch = MISMATCH_STREAK >= 20;
            if (canceled || mismatch) {
                needFallback = true;
                if (canceled) {
                    CANCELS.incrementAndGet();
                }
                if (mismatch) {
                    long n = MISMATCH.incrementAndGet();
                    GuardEvents.reportThrottled("rh390mismatch",
                            "[修390 手持读空] RenderHandEvent 给的物品为空，但背包选中槽有 "
                                    + safeName(real) + "（第 " + n + " 次）⇒ 判“渲染链读空/被吞”"
                                    + "（不信事件里的 stack，改从背包取真物自绘）");
                }
            } else {
                needFallback = false;
            }
        } catch (Throwable ignored) {
        }
    }

    /** ★绕过：在相机空间自己把手持物画出来（用背包真物）。 */
    @SubscribeEvent
    public static void onLevelStage(RenderLevelStageEvent event) {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        try {
            // 【修394】★ 3D 兜底绘制**已停用**（只保留探针与计数）★
            //  实机铁证（11:45~11:46 局）：`3D手持=读空1402次 兜底1382帧` ⇒ 兜底每帧都在画，
            //  产物「多出一个剑模型、转动视角不动」——即我们的 translate 落在**错误坐标空间**
            //  （世界固定而非相机空间）。在把相机数学搞对之前，**绝不画**（宁可看不到，不要画错）。
            //  正路：修391 接管反转（删 override）+ 修392/393 字段写回（恢复原版手持渲染路径）。
            if (!ENABLE_3D_FALLBACK) {
                if (needFallback) {
                    FALLBACK_SUPPRESSED.incrementAndGet();
                }
                return;
            }
            if (!BaneConfig.hudRescue || !needFallback) {
                return;
            }
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.options == null || mc.options.hideGui) {
                return;
            }
            ItemStack held = realSelected();
            if (held == null) {
                return;
            }
            PoseStack ps = event.getPoseStack();
            MultiBufferSource.BufferSource buf = mc.renderBuffers().bufferSource();
            ps.pushPose();
            ps.translate(0.56D, -0.52D, -0.40D);
            ps.mulPose(Axis.YP.rotationDegrees(-172.0F));
            ps.mulPose(Axis.XP.rotationDegrees(6.0F));
            try {
                // javap 实测：ItemRenderer 有一版签名是
                //   renderStatic(LivingEntity, ItemStack, ItemDisplayContext, boolean, PoseStack,
                //                MultiBufferSource, Level, int light, int overlay, int seed)
                // ——正好适合“实体手持物”的自绘（不需要自己取 BakedModel）。
                mc.getItemRenderer().renderStatic(mc.player, held,
                        ItemDisplayContext.FIRST_PERSON_RIGHT_HAND, false, ps, buf, mc.level,
                        LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, mc.player.getId());
                buf.endBatch();
                FALLBACK_FRAMES.incrementAndGet();
            } catch (Throwable ignored) {
            }
            ps.popPose();
        } catch (Throwable ignored) {
        }
    }

    private static String safeName(ItemStack st) {
        try {
            return String.valueOf(BuiltInRegistries.ITEM.getKey(st.getItem()).getPath());
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 一行摘要（core 侧反射读取）。 */
    public static String summary() {
        try {
            long r = REPLACED.get();
            long c = CANCELS.get();
            long m = MISMATCH.get();
            long f = FALLBACK_FRAMES.get();
            if (r == 0 && c == 0 && m == 0) {
                return "3D手持=" + (handEventSeen ? "链正常" : "未见事件");
            }
            StringBuilder sb = new StringBuilder("3D手持=");
            if (r > 0) {
                sb.append("渲染器被换").append(r).append("次(").append(shortName()).append(") ");
            }
            if (c > 0) {
                sb.append("事件被取消").append(c).append(" ");
            }
            if (m > 0) {
                long sup = FALLBACK_SUPPRESSED.get();
                sb.append("读空").append(m).append("次 兜底已停用").append(sup > 0 ? ("（抑制" + sup + "帧）") : "")
                        .append(f > 0 ? (" 历史绘制" + f + "帧") : "");
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return "3D手持=?";
        }
    }

    private static String shortName() {
        try {
            String n = lastName;
            return n == null || n.isEmpty() ? "?" : n.substring(n.lastIndexOf('.') + 1);
        } catch (Throwable t) {
            return "?";
        }
    }
}