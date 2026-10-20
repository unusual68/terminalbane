package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EV · 修612】<b>傀儡渲染面加固</b>（客户端半边）——「面对其他模组的干扰，傀儡在屏幕上不消失」。
 *
 * <p>三面合一（都在客户端线程、1 秒节流做一次）：
 * <ol>
 *   <li><b>渲染器写回</b>：对手若把 {@code EntityRenderDispatcher.renderers} 表里**我们傀儡类型**的渲染器
 *       换成空渲染器/自家壳（"模型不画"最常见的一手）⇒ 按**首次见到的原版渲染器实例**（基线）写回。
 *       基线取不到（第一次看到的就是被换过的）就不猜、只记账（保守，同 {@code ItemInHandRestore} 口径）。</li>
 *   <li><b>隐形旗标归位</b>：对手给客户端副本打 {@code setInvisible(true)}（"看不见"最便宜的一手）
 *       ⇒ 每轮强制 {@code setInvisible(false)}。</li>
 *   <li><b>濒死/死亡动画归位</b>：对手在客户端副本上写成死（{@code dead/deathTime/hurtTime/hurtMarked}）
 *       ⇒ 原版 {@code tickDeath()} 到点会**自己把客户端副本摘掉**（服务端还在，你就永远看不到）⇒ 每轮归零。</li>
 * </ol>
 *
 * <p>与其它三层的分工：
 * <ul>
 *   <li>{@code core/WardenKeeper}（修609/611）：服务端本体登记 + 失联重建 + **客户端副本缺失时补发加入包**；</li>
 *   <li>{@code core/HolderWard#puppetLock}（修608）：{@code Entity.setRemoved} 全理由拦截（客户端半边同 JVM 同生效）；</li>
 *   <li>本类（修612）：客户端副本**还在、但"看得见性"被抹**的那一半。</li>
 * </ul>
 *
 * <p>开关：沿用 {@code wardenKeeper}（关掉 = 哨兵与渲染守卫一起停；保留逃生闸）。自证：{@code 傀儡渲染=护N/隐M/死K/还J}。
 */
public final class PuppetRenderGuard {

    /** 累计扫到的客户端傀儡副本数（判读用）。 */
    public static final AtomicLong SEEN = new AtomicLong();
    /** 被对手标成隐形 ⇒ 归位次数。 */
    public static final AtomicLong INVIS_FIXED = new AtomicLong();
    /** 濒死/死亡动画被归位次数。 */
    public static final AtomicLong DEATH_FIXED = new AtomicLong();
    /** 渲染器被换/被抹 ⇒ 按基线写回次数。 */
    public static final AtomicLong RENDERER_RESTORED = new AtomicLong();

    private static long last = 0L;
    private static long lastLog = 0L;
    /** 傀儡类型首个「正常渲染器实例」基线（拿不到就一直是 null ⇒ 只记账不写回）。 */
    private static Object baseline;
    private static boolean warnedNoType = false;

    private PuppetRenderGuard() {
    }

    /** 客户端 tick 调用（内部 1 秒节流）。 */
    public static void tick() {
        try {
            if (!BaneConfig.wardenKeeper) {
                return; // 逃生闸：跟「傀儡哨兵」同一把开关
            }
            long now = TrustedClock.monoMillis();
            if (now - last < 1000L) {
                return;
            }
            last = now;
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            // ① 客户端副本逐个归位（快照，防遍历期被别的模组反向操作）
            List<Entity> snapshot = new ArrayList<Entity>();
            try {
                for (Entity e : mc.level.entitiesForRendering()) {
                    snapshot.add(e);
                }
            } catch (Throwable ignored) {
            }
            for (Entity e : snapshot) {
                try {
                    if (!(e instanceof com.terminalbane.entity.SwordWarden w)) {
                        continue;
                    }
                    SEEN.incrementAndGet();
                    if (w.isInvisible()) {
                        w.setInvisible(false);
                        INVIS_FIXED.incrementAndGet();
                    }
                    if (w.tbReviveReset()) {
                        DEATH_FIXED.incrementAndGet();
                    }
                } catch (Throwable ignored) {
                }
            }
            // ② 渲染器写回（分发表）
            restoreRenderer(mc);
            // ③ 自证（60 秒一条，只在真有事件时打）
            if (now - lastLog > 60_000L
                    && (INVIS_FIXED.get() > 0 || DEATH_FIXED.get() > 0 || RENDERER_RESTORED.get() > 0)) {
                lastLog = now;
                GuardEvents.reportThrottled("puppetRender612",
                        "【修612 傀儡渲染守卫】" + line() + "（隐形/濒死/渲染器被抹 ⇒ 已归位）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 傀儡类型的渲染器被换/被抹 ⇒ 按基线写回。 */
    private static void restoreRenderer(Minecraft mc) {
        try {
            net.minecraft.world.entity.EntityType<?> type = null;
            try {
                type = com.terminalbane.TerminalBaneMod.SWORD_WARDEN.get();
            } catch (Throwable ignored) {
            }
            if (type == null) {
                if (!warnedNoType) {
                    warnedNoType = true;
                    GuardEvents.reportThrottled("puppetRender612type",
                            "【修612 傀儡渲染守卫】拿不到傀儡 EntityType ⇒ 渲染器写回本轮空转（只做隐形/濒死归位）");
                }
                return;
            }
            Object dispatcher = mc.getEntityRenderDispatcher();
            if (dispatcher == null) {
                return;
            }
            Map<Object, Object> table = InCaseRendererMute.renderersTableFor(dispatcher);
            if (table == null) {
                return;
            }
            Object cur = table.get(type);
            if (baseline == null) {
                // 首次：只把"看起来正常的渲染器实例"当基线（是匿名/合成/我方哑火器 ⇒ 不记，避免把对手壳当基线）
                if (cur instanceof EntityRenderer && !isBlankish(cur)) {
                    baseline = cur;
                }
                return;
            }
            if (cur == baseline) {
                return;
            }
            table.put(type, baseline);
            RENDERER_RESTORED.incrementAndGet();
        } catch (Throwable ignored) {
        }
    }

    /** 这个渲染器像不像"空壳"（匿名/合成类 / 我方哑火器）——用于首次基线时不误采纳。 */
    private static boolean isBlankish(Object renderer) {
        try {
            Class<?> c = renderer.getClass();
            if (c.isAnonymousClass() || c.isSynthetic()) {
                return true;
            }
            return c.getName().startsWith("com.terminalbane.client.InCaseRendererMute");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 自证行片段：`傀儡渲染=护N/隐M/死K/还J`（护=累计看到副本数 · 隐=隐形归位 · 死=濒死归位 · 还=渲染器写回）。 */
    public static String line() {
        return "傀儡渲染=护" + SEEN.get() + "/隐" + INVIS_FIXED.get()
                + "/死" + DEATH_FIXED.get() + "/还" + RENDERER_RESTORED.get();
    }
}