package com.terminalbane.client;

import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修704】**假玩家渲染器来源**：给在册假玩家保证一个**真的** PlayerRenderer，并写进渲染器表。
 *
 * <h2>修703 为什么静默失效（11-14 01:56–02:00 局实证）</h2>
 * <ul>
 *   <li>探测用反射 {@code getMethod("getRenderer", Entity.class)}：运行期方法名是 SRG（{@code m_114382_}）⇒ 恒 null；</li>
 *   <li>判 dispatcher 用“实例身份”：对手是**同一对象换类**（外部模组 每 32 渲染帧、对手模组同理），实例永远相等 ⇒ 永不动作；
 *       基线也只在“首次看到 vanilla 类”时才记 ⇒ 本局从头到尾没有基线；</li>
 *   <li>无基线/写回失败**一条日志都没有** ⇒ 模型看不见，日志也看不出为什么。</li>
 * </ul>
 *
 * <h2>修704 的策略（不再和对手争 dispatcher 的类）</h2>
 * <ol>
 *   <li>渲染器来源：直调 {@code getRenderer}（编译期 remap）→ 读 {@code playerRenderers(f_114363_)/renderers(f_114362_)} 表 →
 *       **自建** {@code new PlayerRenderer(new EntityRendererProvider.Context(...), slim)}；</li>
 *   <li>把渲染器写进两张表的玩家条目并**读回校验**（表可写：修398 已实证）；</li>
 *   <li>不替换 {@code Minecraft.entityRenderDispatcher} 字段、不做 klass 反换：对手每 0.5s 重申一次，
 *       争类只会把别的实体渲染一起搞坏；可见性由 {@link FakeHolderFallbackRender} 兜底保证；</li>
 *   <li>**任何“拿不到/写不进”都必须有 10 秒汇总日志**（修703 的教训：静默就是没修）。</li>
 * </ol>
 */
public final class FakeHolderRenderGuard {

    /** 从 dispatcher 直接拿到的渲染器次数。 */
    public static final AtomicLong FROM_DISPATCHER = new AtomicLong();
    /** 表里拿到的次数。 */
    public static final AtomicLong FROM_MAP = new AtomicLong();
    /** 自建 PlayerRenderer 次数。 */
    public static final AtomicLong SELF_BUILT = new AtomicLong();
    /** 写表成功/失败次数（失败=读回不一致）。 */
    public static final AtomicLong WRITE_OK = new AtomicLong();
    public static final AtomicLong WRITE_FAIL = new AtomicLong();
    /** 【修709】表是**不可变实现**（ImmutableMap）的次数；不再按每 250ms 计"写败"刷屏。 */
    public static final AtomicLong TABLE_READ_ONLY = new AtomicLong();
    /** 对手的 dispatcher 是否已经证明表不可写（缓存；每 30 秒重试一次，防对手恢复表后我们永不再写）。 */
    private static volatile boolean tableReadOnly;
    private static volatile long readOnlyLogMs;
    private static volatile long lastTableRetry;
    /** 一次都拿不到渲染器（不能画）。 */
    public static final AtomicLong NO_BASELINE = new AtomicLong();
    /** 检查轮次。 */
    public static final AtomicLong ROUNDS = new AtomicLong();

    /** 模型名 → 可用的 PlayerRenderer。 */
    private static final Map<String, EntityRenderer<?>> RENDERERS = new ConcurrentHashMap<String, EntityRenderer<?>>();
    private static volatile String lastNote = "-";
    private static long last;

    private FakeHolderRenderGuard() {
    }

    /** 客户端每帧（RenderTick START）调用；内部 250ms 节流。 */
    public static void tick() {
        try {
            if (!com.terminalbane.core.DefenseSeal.fakeHolderInvulnerable()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - last < 250L) {
                return;
            }
            last = now;
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            ROUNDS.incrementAndGet();
            List<Entity> fakes = FakeHolderRenderProbe.fakes(mc);
            if (fakes.isEmpty()) {
                return;
            }
            for (Entity e : fakes) {
                try {
                    EntityRenderer<?> renderer = rendererFor(mc, e);
                    if (renderer == null) {
                        NO_BASELINE.incrementAndGet();
                        continue;
                    }
                    if (writeInto(mc, e, renderer)) {
                        WRITE_OK.incrementAndGet();
                    } else {
                        WRITE_FAIL.incrementAndGet();
                    }
                } catch (Throwable t) {
                    SilentWatch.note("FakeHolderRenderGuard.one", t);
                }
            }
            GuardEvents.reportThrottled("fhRenderGuard704", "[修704 渲染宿主] " + line());
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderGuard.tick", t);
        }
    }

    /** 给兜底自绘用的渲染器（可能触发“自建”，但**不写表**）。 */
    public static EntityRenderer<?> playerRendererBaseline(Minecraft mc, Entity fake) {
        try {
            return rendererFor(mc, fake);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderGuard.baseline", t);
            return null;
        }
    }

    /** 取一个**真的** PlayerRenderer：直调 → 两张表 → 自建。 */
    private static EntityRenderer<?> rendererFor(Minecraft mc, Entity fake) {
        try {
            if (fake == null) {
                return null;
            }
            String model = modelName(fake);
            EntityRenderer<?> cached = model == null ? null : RENDERERS.get(model);
            if (cached instanceof PlayerRenderer) {
                return cached;
            }
            net.minecraft.client.renderer.entity.EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
            if (erd == null) {
                return null;
            }
            // ① 直调（编译期 remap 到 m_114382_，不是反射）
            try {
                EntityRenderer<?> direct = erd.getRenderer(fake);
                if (direct instanceof PlayerRenderer pr) {
                    FROM_DISPATCHER.incrementAndGet();
                    remember(model, pr);
                    return pr;
                }
            } catch (Throwable ignored) {
                /* 允许：对手的 dispatcher 覆写可能抛异常，落表/自建 */
            }
            // ② 两张表
            Object fromPlayerMap = mapGet(playerRenderers(erd), model);
            if (fromPlayerMap instanceof PlayerRenderer pr2) {
                FROM_MAP.incrementAndGet();
                remember(model, pr2);
                return pr2;
            }
            Object fromTypeMap = mapGet(renderers(erd), EntityType.PLAYER);
            if (fromTypeMap instanceof PlayerRenderer pr3) {
                FROM_MAP.incrementAndGet();
                remember(model, pr3);
                return pr3;
            }
            // ③ 自建（Context 的字段都能从 Minecraft 公开取到）
            Object built = buildPlayerRenderer(mc, model);
            if (built instanceof PlayerRenderer pr4) {
                SELF_BUILT.incrementAndGet();
                remember(model, pr4);
                return pr4;
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderGuard.rendererFor", t);
        }
        return null;
    }

    private static Object buildPlayerRenderer(Minecraft mc, String model) {
        try {
            boolean slim = "slim".equalsIgnoreCase(model);
            EntityRendererProvider.Context ctx = new EntityRendererProvider.Context(
                    mc.getEntityRenderDispatcher(),
                    mc.getItemRenderer(),
                    mc.getBlockRenderer(),
                    mc.gameRenderer.itemInHandRenderer,
                    mc.getResourceManager(),
                    mc.getEntityModels(),
                    mc.font);
            return new PlayerRenderer(ctx, slim);
        } catch (Throwable t) {
            lastNote = "自建 PlayerRenderer 失败：" + t.getClass().getSimpleName();
            SilentWatch.note("FakeHolderRenderGuard.build", t);
            return null;
        }
    }

    /** 写进两张表的玩家条目，并**读回校验**。 */
    private static boolean writeInto(Minecraft mc, Entity fake, EntityRenderer<?> renderer) {
        try {
            long now = TrustedClock.monoMillis();
            // 【修709】表被换成不可变实现时不再每轮抛异常：缓存 30 秒重试一次。
            if (tableReadOnly && now - lastTableRetry < 30_000L) {
                return false;
            }
            lastTableRetry = now;
            net.minecraft.client.renderer.entity.EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
            if (erd == null) {
                return false;
            }
            String model = modelName(fake);
            boolean ok = false;
            Map<Object, Object> pm = playerRenderers(erd);
            if (pm != null && model != null) {
                pm.put(model, renderer);
                ok = pm.get(model) == renderer;
            }
            Map<Object, Object> tm = renderers(erd);
            if (tm != null) {
                tm.put(EntityType.PLAYER, renderer);
                ok = ok || tm.get(EntityType.PLAYER) == renderer;
            }
            if (ok) {
                tableReadOnly = false;
            }
            return ok;
        } catch (UnsupportedOperationException ro) {
            // 【修709】本局实证（18:04:25）：外部模组/对手模组把自己的 dispatcher 表换成 ImmutableMap，
            //   pm.put 直接抛 UnsupportedOperationException；旧实现把它当普通异常吞掉并每次计 WRITE_FAIL
            //   ⇒ 写败从 5 涨到 238+，日志只看到“写败”却看不出根因。
            noteTableReadOnly();
            return false;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderGuard.write", t);
            return false;
        }
    }

    private static void noteTableReadOnly() {
        try {
            long now = TrustedClock.monoMillis();
            TABLE_READ_ONLY.incrementAndGet();
            boolean firstOrStale = !tableReadOnly || now - readOnlyLogMs >= 30_000L;
            tableReadOnly = true;
            if (firstOrStale) {
                readOnlyLogMs = now;
                GuardEvents.reportThrottled("fhRenderTableRO",
                        "[修704 渲染宿主] 对手的 dispatcher 渲染器表是**不可变实现**（ImmutableMap）"
                                + "⇒ 写表跳过，改走直调/兜底自绘｜" + line());
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderGuard.tableRO", t);
        }
    }

    private static void remember(String model, EntityRenderer<?> r) {
        try {
            if (model != null && r != null) {
                RENDERERS.put(model, r);
            }
        } catch (Throwable ignored) {
            /* 允许：缓存失败不影响本次使用 */
        }
    }

    private static String modelName(Entity e) {
        try {
            if (e instanceof AbstractClientPlayer p) {
                return p.getModelName();
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderGuard.model", t);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> playerRenderers(Object erd) {
        try {
            if (playerRenderersField == null) {
                playerRenderersField = field(erd.getClass(), "playerRenderers", "f_114363_");
            }
            Object v = playerRenderersField == null ? null : playerRenderersField.get(erd);
            return v instanceof Map ? (Map<Object, Object>) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static volatile Field playerRenderersField;

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> renderers(Object erd) {
        try {
            if (renderersField == null) {
                renderersField = field(erd.getClass(), "renderers", "f_114362_");
            }
            Object v = renderersField == null ? null : renderersField.get(erd);
            return v instanceof Map ? (Map<Object, Object>) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static volatile Field renderersField;

    private static Object mapGet(Map<Object, Object> map, Object key) {
        try {
            return map == null || key == null ? null : map.get(key);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field field(Class<?> start, String... names) {
        try {
            for (Class<?> c = start; c != null && c != Object.class; c = c.getSuperclass()) {
                for (String n : names) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f;
                    } catch (NoSuchFieldException ignored) {
                        /* 换下一个候选名/上一层 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderGuard.field", t);
        }
        return null;
    }

    /** 自证行（probe / GuardPulse 用）。 */
    public static String line() {
        return "渲染器=直调" + FROM_DISPATCHER.get() + "/表" + FROM_MAP.get() + "/自建" + SELF_BUILT.get()
                + "/写" + WRITE_OK.get() + "/写败" + WRITE_FAIL.get() + "/无" + NO_BASELINE.get()
                + (TABLE_READ_ONLY.get() > 0 ? "/表只读" + TABLE_READ_ONLY.get() : "")
                + (lastNote.equals("-") ? "" : "（" + lastNote + "）");
    }
}
