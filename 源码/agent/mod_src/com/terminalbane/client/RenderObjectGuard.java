package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修361-W27 · 渲染管线对象守护（**对象层**）】（红队第九轮 W27）
 *
 * <p>推演结论：{@code Minecraft.levelRenderer} / {@code gameRenderer} / {@code entityRenderDispatcher}
 * 在全工程**零命中**——{@link ClientObjectGuard} 只守本地玩家 / 世界 / 字体（＋三张表），
 * 这三个**渲染器对象本身没人守**。对手把它们换成伪造实例后，画面会黑 / 不画实体 / 不画 HUD，
 * 而游戏逻辑照跑。
 *
 * <p>刀法（两类判据，每 2 秒）：
 * <ol>
 *   <li>**类不符**（被换成伪造子类）⇒ {@link com.terminalbane.core.BaneGuard#tryUnswap} 尝试反换回；</li>
 *   <li>**实例身份变化**（同类型但换成另一个实例）⇒ 只记账告警（这几个字段多为 final，不强写）。</li>
 * </ol>
 *
 * <p>**诚实边界**：更深的 {@code RenderSystem.setShader} / pipeline / 清屏重定向在 Java 层没有可靠判据
 * （成本高、误报多）⇒ 本类**不吹**能防 shader 战，只守「对象被掉包」这一层；
 * 渲染是否还活着由 {@code GuardPulse.HUD_FIX}（每帧金丝雀）＋ {@code ClientSentry}（客户端冻结哨兵）间接观测。
 */
public final class RenderObjectGuard {

    private static final AtomicLong SWAPS = new AtomicLong();
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";
    private static Object baseGameRenderer;
    private static Object baseLevelRenderer;
    private static Object baseDispatcher;
    private static Object baseWindow;

    private RenderObjectGuard() {
    }

    /** 客户端每 tick 调用（内部 2 秒节流）。 */
    public static void tick() {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            if (!com.terminalbane.core.BaneConfig.renderObjectGuard) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < 2000L) {
                return;
            }
            lastCheck = now;
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            String hit = null;
            // ---- ① 游戏渲染器（GameRenderer）----
            try {
                Object gr = mc.gameRenderer;
                if (gr != null && gr.getClass() != net.minecraft.client.renderer.GameRenderer.class) {
                    hit = app(hit, "gameRenderer=" + gr.getClass().getName());
                    com.terminalbane.core.BaneGuard.tryUnswap(gr, net.minecraft.client.renderer.GameRenderer.class);
                } else if (gr != null) {
                    if (baseGameRenderer == null) {
                        baseGameRenderer = gr;
                    } else if (gr != baseGameRenderer) {
                        hit = app(hit, "gameRenderer 实例被换（同类型）");
                    }
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("RenderObjectGuard.game", t);
            }
            // ---- ② 世界渲染器（LevelRenderer）----
            try {
                Object lr = mc.levelRenderer;
                if (lr != null && lr.getClass() != net.minecraft.client.renderer.LevelRenderer.class) {
                    hit = app(hit, "levelRenderer=" + lr.getClass().getName());
                    com.terminalbane.core.BaneGuard.tryUnswap(lr, net.minecraft.client.renderer.LevelRenderer.class);
                } else if (lr != null) {
                    if (baseLevelRenderer == null) {
                        baseLevelRenderer = lr;
                    } else if (lr != baseLevelRenderer) {
                        hit = app(hit, "levelRenderer 实例被换（同类型）");
                    }
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("RenderObjectGuard.level", t);
            }
            // ---- ③ 实体渲染分发器（EntityRenderDispatcher；1.20.1 该字段是 private ⇒ 反射）----
            //   【修376】★SRG 候选名★：运行期字段名是 `f_90994_`（反射字符串不重映射）
            //   —— 原来只有官方名 ⇒ fieldOf 恒返 null ⇒ **这一项静默失效**（与修374 StateProbe 同款坑）。
            try {
                Object erd = fieldOf(mc, "entityRenderDispatcher", "f_90994_");
                if (erd != null && erd.getClass() != net.minecraft.client.renderer.entity.EntityRenderDispatcher.class) {
                    hit = app(hit, "entityRenderDispatcher=" + erd.getClass().getName());
                    com.terminalbane.core.BaneGuard.tryUnswap(erd,
                            net.minecraft.client.renderer.entity.EntityRenderDispatcher.class);
                } else if (erd != null) {
                    if (baseDispatcher == null) {
                        baseDispatcher = erd;
                    } else if (erd != baseDispatcher) {
                        hit = app(hit, "entityRenderDispatcher 实例被换（同类型）");
                    }
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("RenderObjectGuard.erd", t);
            }
            // ---- ④ 窗口对象（Window：被换 ⇒ 尺寸/缩放全乱）----
            try {
                Object w = mc.getWindow();
                if (w != null && w.getClass() != com.mojang.blaze3d.platform.Window.class) {
                    hit = app(hit, "window=" + w.getClass().getName());
                    com.terminalbane.core.BaneGuard.tryUnswap(w, com.mojang.blaze3d.platform.Window.class);
                } else if (w != null) {
                    if (baseWindow == null) {
                        baseWindow = w;
                    } else if (w != baseWindow) {
                        hit = app(hit, "window 实例被换（同类型）");
                    }
                }
            } catch (Throwable t) {
                com.terminalbane.core.SilentWatch.note("RenderObjectGuard.window", t);
            }
            if (hit != null) {
                SWAPS.incrementAndGet();
                lastNote = hit;
                com.terminalbane.core.GuardEvents.reportThrottled("renderobj361",
                        "[修361-W27 渲染对象守护] 渲染管线对象被掉包 ⇒ 已尝试反换回：" + hit
                                + "（否则画面黑 / 不画实体，但逻辑照跑）");
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("RenderObjectGuard.tick", t);
        }
    }

    /** 反射读实例字段（1.20.1 的 private 字段：{@code entityRenderDispatcher}／SRG {@code f_90994_}）。 */
    private static Object fieldOf(Object obj, String... names) {
        if (obj == null) {
            return null;
        }
        for (int i = 0; i < names.length; i++) {
            for (Class<?> c = obj.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(names[i]);
                    f.setAccessible(true);
                    return f.get(obj);
                } catch (NoSuchFieldException nsf) {
                    continue;
                } catch (Throwable t) {
                    return null;
                }
            }
        }
        return null;
    }

    private static String app(String hit, String add) {
        return hit == null ? add : hit + "; " + add;
    }

    /** 被掉包累计次数。 */
    public static long swaps() {
        return SWAPS.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = SWAPS.get();
            if (n == 0L) {
                return "渲染对象=正常";
            }
            return "渲染对象被换=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "渲染对象=?";
        }
    }
}