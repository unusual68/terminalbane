package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【修852】持剑时准心对准生物 ⇒ 显示它的血量。
 *
 * <p>只在<b>手里拿着我方剑</b>时出现（{@code BaneGuard.holding}），避免平时刷屏。
 * 画在准心下方，一条背景 + 一条血量条 + 数字 {@code 12.5/20}。
 *
 * <p>★注册方式★：**不能**用 {@code @Mod.EventBusSubscriber}（修848 踩过：
 * FML 的注解自动注册会 `getDeclaredConstructor().newInstance()` 去算 listenerList，
 * 而 {@code RenderGuiEvent.Post} 没有无参构造器 ⇒ 启动期崩）。
 * 这里由 `TerminalBaneMod` 用 `safeRegister` 手动注册。
 */
public final class HealthBarOverlay {

    private HealthBarOverlay() {
    }

    @SubscribeEvent
    public static void onGuiPost(RenderGuiEvent.Post event) {
        try {
            if (!BaneConfig.healthBarOnAim) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) {
                return;
            }
            if (mc.options != null && mc.options.hideGui) {
                return;
            }
            // 只在持剑时显示（我方剑）
            if (!com.terminalbane.core.BaneGuard.holding(mc.player)) {
                return;
            }
            // 【20261225】不再用 modelHidden / ServerEntityRoster 把血条收起：
            //   ① 用户明确要求能看 某实体模组 / 真终端 / 八云紫 的血量，它们常被标记为在案/幽灵；
            //   ② 原版 mc.hitResult 的实体拾取距离只有 3~5 格，这几只 Boss 体积大/位置高，准星
            //      往往先命中空气或方块 ⇒ 永远等不到 EntityHitResult。
            //   现在：mc.hitResult 命中就用它；否则用我方“宽距准星射线”在 32 格内选最靠近视线的活体。
            LivingEntity le = pickAimTarget(mc);
            if (le == null || le.isRemoved()) {
                if (le != null) {
                    STALE.incrementAndGet();
                }
                return;
            }
            draw(event.getGuiGraphics(), mc, le);
            DRAWN.incrementAndGet();
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("HealthBarOverlay.onGuiPost", t);
        }
    }

    /**
     * 【20261225】准心目标选择：
     * <ol>
     *   <li>优先用原版 {@code mc.hitResult}（准星正对、且在 3~5 格拾取距离内）；</li>
     *   <li>否则做我方宽距射线：从眼睛沿视线取 32 格，对所有活体包围盒（外扩 0.35 格）做线段相交，
     *       取交点离眼睛最近的那一个。这样大体积/远处/浮空的 Boss（SS、真终端、八云紫）也能读数。</li>
     * </ol>
     * 只做只读几何判断，不改实体/不写字段、不受 modelHidden/服务器名册影响。
     */
    private static LivingEntity pickAimTarget(Minecraft mc) {
        try {
            if (mc == null || mc.player == null || mc.level == null) {
                return null;
            }
            if (mc.hitResult instanceof EntityHitResult ehr) {
                Entity hit = ehr.getEntity();
                if (hit instanceof LivingEntity le && usable(le)) {
                    return le;
                }
            }
            final double range = 32.0D;
            net.minecraft.world.phys.Vec3 eye = mc.player.getEyePosition(1.0F);
            net.minecraft.world.phys.Vec3 end = eye.add(mc.player.getViewVector(1.0F).scale(range));
            LivingEntity best = null;
            double bestDist = Double.MAX_VALUE;
            for (Entity e : mc.level.getEntities(mc.player,
                    mc.player.getBoundingBox().inflate(range),
                    e -> e != mc.player && usable(e))) {
                try {
                    java.util.Optional<net.minecraft.world.phys.Vec3> hit =
                            e.getBoundingBox().inflate(0.35D).clip(eye, end);
                    if (hit.isEmpty()) {
                        continue;
                    }
                    double d = hit.get().distanceToSqr(eye);
                    if (d < bestDist && e instanceof LivingEntity le) {
                        bestDist = d;
                        best = le;
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个实体包围盒异常不阻塞其余 */
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 【20261225】可显示血条的目标：活体、未 removed，且**不在** 10 分钟幽灵名单 / 最近清除名单里。
     * 超级史蒂夫被打死后客户端残留副本即使还能被准星射线扫到，也不会再显示“血量回满”；
     * 只排除“我们明确判定为幽灵”的实体，不再排除 ServerEntityRoster/模型隐藏（保留上一轮可见性修复）。
     */
    private static boolean usable(Entity e) {
        try {
            if (!(e instanceof LivingEntity le) || le.isRemoved()) {
                return false;
            }
            if (com.terminalbane.core.Suppressor.isClientGhostOnly(le)
                    || com.terminalbane.core.BaneCore.isRecentlyPurged(le)) {
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void draw(GuiGraphics gg, Minecraft mc, LivingEntity le) {
        float hp = le.getHealth();
        float maxRaw = le.getMaxHealth();
        // 【20261225】服务端真实血量短时镜像优先（单人内置服同 JVM）：某实体模组 的函数血/锁血目标
        //   客户端同步值可能还是满血；服务端改血写入后这里显示服务端认定的 0 / 锁状态。
        boolean lockedHint = false;
        try {
            com.terminalbane.core.HealthHints.Entry hint = com.terminalbane.core.HealthHints.get(le);
            if (hint != null) {
                hp = hint.hp;
                if (hint.max > 0.0F) {
                    maxRaw = hint.max;
                }
                lockedHint = hint.locked;
            }
        } catch (Throwable ignored) {
            /* 允许：读不到镜像就退回客户端血量 */
        }
        boolean valid = Float.isFinite(hp) && Float.isFinite(maxRaw) && maxRaw > 0.0F;
        float max = valid ? maxRaw : 1.0F;
        String name = le.getName().getString();
        String text = label(name, hp, maxRaw, valid);
        int w = 120;
        int h = 6;
        // 【修853】按用户要求画在**屏幕上方**（水平居中，距顶 14px）
        int x = (mc.getWindow().getGuiScaledWidth() - w) / 2;
        int y = 14;

        // 名称 + 数字
        gg.drawString(mc.font, text, x + (w - mc.font.width(text)) / 2, y - 11, 0xFFFFFFFF, true);
        // 背景条
        gg.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xC0000000);
        // 血量条
        int fill = (int) (w * Math.max(0.0F, Math.min(1.0F, hp / max)));
        int color = hp / max > 0.5F ? 0xFF35D07F : (hp / max > 0.25F ? 0xFFFFC53D : 0xFFFF4D4F);
        if (fill > 0) {
            gg.fill(x, y, x + fill, y + h, color);
        }
        // 钉住标记（改血模式正在写这个目标）
        try {
            if (lockedHint || com.terminalbane.core.HealthTakeover.pinned(le)) {
                gg.drawString(mc.font, "PIN", x + w + 3, y - 1, 0xFFFFC53D, true);
            }
        } catch (Throwable ignored) {
            /* 允许：状态读不到就不画标记 */
        }
    }

    // 仅复用最后一条格式化文本，不持有实体，也不缓存字体宽度或命中结果。
    private record Label(String name, float hp, float max, String text) {}
    private static volatile Label lastLabel;

    private static String label(String name, float hp, float max, boolean valid) {
        Label prev = lastLabel;
        if (prev != null && hp == prev.hp && max == prev.max && java.util.Objects.equals(name, prev.name)) {
            return prev.text;
        }
        String text = name + "  " + (valid ? trim(hp) + "/" + trim(max) : "?");
        lastLabel = new Label(name, hp, max, text);
        return text;
    }

    private static String trim(float v) {
        return v == Math.floor(v) ? String.valueOf((int) v) : String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    public static final java.util.concurrent.atomic.AtomicLong DRAWN =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修1117】目标已移除而被拦下的次数（残留命中）。 */
    public static final java.util.concurrent.atomic.AtomicLong STALE =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修1117】目标被渲染层隐藏而收起的次数。 */
    public static final java.util.concurrent.atomic.AtomicLong MUTED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修1118】服务端不存在的客户端幽灵被拦下的次数。 */
    public static final java.util.concurrent.atomic.AtomicLong PHANTOM =
            new java.util.concurrent.atomic.AtomicLong();

    public static String line() {
        return "血条绘制 " + DRAWN.get() + " 次｜已移除拦下 " + STALE.get()
                + "｜随模型收起 " + MUTED.get() + "｜服务端无此实体 " + PHANTOM.get();
    }
}
