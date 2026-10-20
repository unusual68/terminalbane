package com.terminalbane.client;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.entity.EntityType;

/**
 * 【修398 · ②遗留待办评估落地】渲染宿主写回 —— 「该写回哪一个靶」的实证结论。
 *
 * <h3>本轮实证（javap 直读 S RG 环境真实修饰符）</h3>
 * <pre>
 *   Minecraft.f_90994_ (entityRenderDispatcher)        private final  ❌ 无 setter
 *   Minecraft.f_91060_ (LevelRenderer)                 public  final  ❌
 *   Minecraft.f_91063_ (GameRenderer)                  public  final  ❌
 *   GameRenderer.f_109055_ (itemInHandRenderer)        public  final  ❌
 *   EntityRenderDispatcher.f_234577_ (itemInHandRenderer) private final ❌
 *   EntityRenderDispatcher.f_173995_ (itemRenderer)     private final  ❌
 *   ★ EntityRenderDispatcher.f_114362_ (renderers Map)  private **非 final** ✅
 * </pre>
 * ⇒ **结论 1（关键）**：修392/393 的表里那三个「外层靶」全是 final ⇒ 我们此前的“字段写回”
 * 对它们**实际只会落进“final 只记账”分支**（等于没写回）；**真正可写、且能真正影响渲染结果的靶**
 * 是 {@code EntityRenderDispatcher} 内部那张 **renderers Map（非 final）** ——
 * 对手把玩家渲染器换成自己的实现，本质上是**替换/注册这张 map 里的条目**。
 *
 * <h3>JDK17 写 final 字段的可行性（本机实证，JDK 17.0.20）</h3>
 * <pre>
 *   ① 反射 Field.set + setAccessible(true)   ⇒ 成功（读到新值）
 *   ② Unsafe.objectFieldOffset + putObject  ⇒ 成功
 *   ③ 写后读回自证                          ⇒ 一致
 * </pre>
 * ⇒ **结论 2**：final 并非不可写；但**风险在“写了算不算数”**：
 * final 字段的语义让 JIT 有权把读取提升/缓存（“构造后不变”假设）⇒ 热点路径上可能**看不到**写回值。
 * 因此本类对 final 靶的策略是：**默认只记账**（{@link #ENABLE_FINAL_WRITE}=false）；
 * 若确需写回，必须①写后**立即读回自证**②只做**一次性**写（越早越好）③记台账供事后复核。
 *
 * <h3>本类刀法（默认开启的那部分：非 final 真靶）</h3>
 * <ol>
 *   <li><b>map 实例守护</b>：首见缓存 `renderers` 的**Map 实例**；之后若实例被换（对手常用“换壳 map”）
 *       ⇒ 写回缓存实例（与修192/193「对象被掉包 ⇒ 反换回」同款）；</li>
 *   <li><b>条目守护</b>：若 `EntityType.PLAYER` 的渲染器被换成**非 PlayerRenderer 的第三方实现**
 *       ⇒ 写回缓存里的原版渲染器（只认“我方首见的那个 vanilla 实例”，不猜不造）；</li>
 *   <li><b>final 靶</b>：只统计“与首见不一致”的次数并记账（若 {@link #ENABLE_FINAL_WRITE} 打开才写）。</li>
 * </ol>
 */
public final class RenderHostRestore {

    /** 【评估结论】final 靶写回默认**关闭**（技术可行但 JIT 可见性有风险；需要时再打开）。 */
    public static final boolean ENABLE_FINAL_WRITE = false;

    private static volatile Map<EntityType<?>, EntityRenderer<?>> cachedMap;
    private static volatile Object cachedMapInstance;
    private static volatile EntityRenderer<?> cachedPlayerRenderer;
    private static volatile long lastMs;

    private static final AtomicLong MAP_REVERTS = new AtomicLong();
    private static final AtomicLong ENTRY_REVERTS = new AtomicLong();
    private static final AtomicLong FINAL_DRIFT = new AtomicLong();
    private static final AtomicLong WRITES_OK = new AtomicLong();
    private static final AtomicLong WRITES_FAIL = new AtomicLong();
    private static volatile String lastNote = "";

    private RenderHostRestore() {
    }

    /** 按**类型**找字段（铁律⑥：不靠字段名 ⇒ 免疫 SRG）。 */
    @SuppressWarnings("unchecked")
    private static Field fieldOfType(Class<?> owner, Class<?> type) {
        try {
            for (Field f : owner.getDeclaredFields()) {
                if (f.getType() == type) {
                    return f;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 反射写 + **读回自证**（写不回/读不回都算失败，绝不假装成功）。 */
    private static boolean writeField(Field f, Object target, Object value, String what) {
        try {
            if (f == null || target == null) {
                return false;
            }
            if (Modifier.isFinal(f.getModifiers()) && !ENABLE_FINAL_WRITE) {
                return false; // final 靶默认不动手（评估结论）
            }
            f.setAccessible(true);
            f.set(target, value);
            Object back = f.get(target);
            if (back != value) {
                WRITES_FAIL.incrementAndGet();
                lastNote = what + "（读回不一致）";
                return false;
            }
            WRITES_OK.incrementAndGet();
            lastNote = what;
            return true;
        } catch (Throwable t) {
            WRITES_FAIL.incrementAndGet();
            lastNote = what + "（" + t.getClass().getSimpleName() + "）";
            return false;
        }
    }

    /** 每 2 秒一轮（由 PlayerRendererRestore 的同一 ticker 驱动）。 */
    public static void tick() {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 2000L) {
                return;
            }
            lastMs = now;
            EntityRenderDispatcher d = mc.getEntityRenderDispatcher();
            if (d == null) {
                return;
            }
            Field mapField = fieldOfType(EntityRenderDispatcher.class, Map.class);

            // ① map 实例守护（非 final ⇒ 敢写）
            Object inst = null;
            Map<EntityType<?>, EntityRenderer<?>> map = null;
            try {
                if (mapField != null) {
                    mapField.setAccessible(true);
                    inst = mapField.get(d);
                    if (inst instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<EntityType<?>, EntityRenderer<?>> m = (Map<EntityType<?>, EntityRenderer<?>>) inst;
                        map = m;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (map != null) {
                if (cachedMapInstance == null) {
                    cachedMapInstance = inst;
                    cachedMap = new HashMap<EntityType<?>, EntityRenderer<?>>(map);
                } else {
                    if (inst != cachedMapInstance) {
                        if (writeField(mapField, d, cachedMapInstance, "map实例反换回")) {
                            MAP_REVERTS.incrementAndGet();
                            GuardEvents.reportThrottled("rendermap398",
                                    "[修398 渲染宿主] EntityRenderDispatcher 的 renderers **map 实例被换**"
                                            + " ⇒ 已写回首见实例（同修192/193 反换回口径）");
                        }
                        map = cachedMap;
                    } else {
                        // ② 条目守护：只认“首见时的原版玩家渲染器”
                        EntityRenderer<?> cur = map.get(EntityType.PLAYER);
                        if (cachedPlayerRenderer == null) {
                            if (cur instanceof PlayerRenderer) {
                                cachedPlayerRenderer = cur;
                            }
                        } else if (cur != cachedPlayerRenderer) {
                            // 只有当替换者是“第三方实现”（非 net.minecraft.*）才回写；
                            // 原版换原版（例如重载资源重建）只记账。
                            boolean thirdParty = cur != null
                                    && !cur.getClass().getName().startsWith("net.minecraft.");
                            if (!thirdParty) {
                                lastNote = "玩家渲染器被换成 " + (cur == null ? "null" : cur.getClass().getName());
                            } else {
                                try {
                                    map.put(EntityType.PLAYER, cachedPlayerRenderer);
                                    ENTRY_REVERTS.incrementAndGet();
                                    lastNote = "玩家渲染器回写";
                                    GuardEvents.reportThrottled("renderentry398",
                                            "[修398 渲染宿主] 玩家渲染器被换成第三方实现 "
                                                    + cur.getClass().getName() + " ⇒ 已写回首见原版渲染器");
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    }
                }
            }

            // ③ final 靶：只记账（默认不写）；清单来自 javap 实证
            try {
                Field f = fieldOfType(Minecraft.class, EntityRenderDispatcher.class);
                if (f != null && f.get(mc) != d) {
                    FINAL_DRIFT.incrementAndGet();
                    lastNote = "mc.entityRenderDispatcher 与 getter 不一致";
                    GuardEvents.reportThrottled("renderfinal398",
                            "[修398 渲染宿主] ⚠ Minecraft.entityRenderDispatcher（**final**）与 getter 不一致"
                                    + " ⇒ final 靶（默认只记账；ENABLE_FINAL_WRITE=" + ENABLE_FINAL_WRITE + "）");
                }
            } catch (Throwable ignored) {
            }
            try {
                GameRenderer gr = mc.gameRenderer;
                Field f = fieldOfType(GameRenderer.class, net.minecraft.client.renderer.ItemInHandRenderer.class);
                if (gr != null && f != null) {
                    f.setAccessible(true);
                    Object first = null; // 只在“实例被换”时才可见差异：与 getter 比
                    Object held = f.get(gr);
                    if (held instanceof net.minecraft.client.renderer.ItemInHandRenderer
                            && held.getClass() != net.minecraft.client.renderer.ItemInHandRenderer.class) {
                        FINAL_DRIFT.incrementAndGet();
                        lastNote = "itemInHandRenderer 是第三方子类";
                        GuardEvents.reportThrottled("renderfinalih398",
                                "[修398 渲染宿主] ⚠ GameRenderer.itemInHandRenderer（**final**）实际类型为 "
                                        + held.getClass().getName() + "（第三方子类）⇒ final 靶只记账");
                    }
                    if (first == null) {
                        // 占位（保持结构清晰）
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（core 侧反射读取）。 */
    public static String summary() {
        try {
            long m = MAP_REVERTS.get();
            long e = ENTRY_REVERTS.get();
            long fd = FINAL_DRIFT.get();
            if (m == 0 && e == 0 && fd == 0) {
                return "渲染宿主=正常（map守护中）";
            }
            return "渲染宿主=map反换回" + m + "/条目回写" + e + "/final漂移" + fd
                    + "（写" + WRITES_OK.get() + "失败" + WRITES_FAIL.get() + "，最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "渲染宿主=?";
        }
    }
}