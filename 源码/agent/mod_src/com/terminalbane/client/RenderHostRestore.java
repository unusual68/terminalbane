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
    /** 【修1251】renderers Map 字段句柄缓存（每帧守护用，避免重复扫字段表）。 */
    private static volatile Field renderersMapField;
    private static volatile EntityRenderer<?> cachedPlayerRenderer;
    private static volatile long lastMs;
    /** 【修1102】渲染器缺失审计的节流锚点（60 秒一轮）。 */
    private static volatile long lastAuditMs = 0L;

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

    /**
     * 【修1251】**渲染器表内容守护**（每帧、renderLevel HEAD 调用）：对手（某内容模组 等）会把
     * `EntityRenderDispatcher.renderers` 整表换成 ImmutableMap，并把**其它模组的全部实体渲染器**
     * 换成一个共享的空渲染器 `MyHelperRender0`。旧守护只看“键在不在”，不看“值是不是被涂空”，
     * 且遇到不可变新表 `put` 失败 ⇒ 生物全部不画（仍可被选中/击杀）。
     *
     * <p>这里保存首见时的原渲染器（按类型），逐帧对账：某类型当前渲染器为 null、缺失或**类被换掉**
     * ⇒ 用新 HashMap 复制当前表、写回原渲染器、再把新表写回字段（字段非 final）。保底不碰
     * “类没变、只是资源重载新建实例”的合法替换；新注册的类型会并入基线。
     */
    public static void enforceBeforeRender() {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            EntityRenderDispatcher d = mc.getEntityRenderDispatcher();
            if (d == null) {
                return;
            }
            Field mf = renderersFieldOf();
            if (mf == null) {
                return;
            }
            Object inst = mf.get(d);
            if (!(inst instanceof Map)) {
                return;
            }
            @SuppressWarnings("unchecked")
            Map<EntityType<?>, EntityRenderer<?>> map = (Map<EntityType<?>, EntityRenderer<?>>) inst;
            repairRendererMap(d, mf, inst, map);
        } catch (Throwable ignored) {
            /* 允许：渲染前守护失败不能连累渲染线程 */
        }
    }

    private static Field renderersFieldOf() {
        Field f = renderersMapField;
        if (f != null) {
            return f;
        }
        try {
            f = fieldOfType(EntityRenderDispatcher.class, Map.class);
            if (f != null) {
                f.setAccessible(true);
                renderersMapField = f;
            }
        } catch (Throwable ignored) {
        }
        return f;
    }

    /**
     * 对账并修复渲染器表；首见时只建立基线。修复成功时返回写回的新表，否则返回 null。
     */
    private static Map<EntityType<?>, EntityRenderer<?>> repairRendererMap(
            EntityRenderDispatcher d, Field mapField, Object inst,
            Map<EntityType<?>, EntityRenderer<?>> map) {
        try {
            if (map == null) {
                return null;
            }
            if (cachedMap == null || cachedMapInstance == null) {
                cachedMapInstance = inst;
                cachedMap = new HashMap<EntityType<?>, EntityRenderer<?>>(map);
                return null;
            }
            HashMap<EntityType<?>, EntityRenderer<?>> fixed = null;
            int restored = 0;
            StringBuilder sample = new StringBuilder();
            for (Map.Entry<EntityType<?>, EntityRenderer<?>> en : cachedMap.entrySet()) {
                EntityType<?> k = en.getKey();
                EntityRenderer<?> orig = en.getValue();
                if (k == null || orig == null) {
                    continue;
                }
                EntityRenderer<?> cur = map.get(k);
                boolean missing = !map.containsKey(k);
                boolean replaced = cur != null && cur.getClass() != orig.getClass();
                if (!missing && cur != null && !replaced) {
                    continue;
                }
                if (fixed == null) {
                    fixed = new HashMap<EntityType<?>, EntityRenderer<?>>(map);
                }
                fixed.put(k, orig);
                restored++;
                if (restored <= 4) {
                    sample.append(k).append(':')
                            .append(cur == null ? "null" : cur.getClass().getSimpleName())
                            .append("→").append(orig.getClass().getSimpleName()).append(' ');
                }
            }
            if (fixed == null) {
                return null;
            }
            // 新注册（基线里没有）的类型原样保留，并并入基线（只增不改原值）。
            for (Map.Entry<EntityType<?>, EntityRenderer<?>> en : fixed.entrySet()) {
                if (en.getKey() != null && en.getValue() != null && !cachedMap.containsKey(en.getKey())) {
                    cachedMap.put(en.getKey(), en.getValue());
                }
            }
            if (writeField(mapField, d, fixed, "渲染器表条目恢复")) {
                cachedMapInstance = fixed;
                ENTRY_REVERTS.addAndGet(restored);
                GuardEvents.reportThrottled("renderval1251",
                        "[修1251 渲染器恢复] 其它模组的实体渲染器被换成空渲染器/被删 ⇒ 已恢复 "
                                + restored + " 项（新表=" + (inst == null ? "null" : inst.getClass().getName())
                                + "）｜例：" + sample);
                return fixed;
            }
            GuardEvents.reportThrottled("renderval1251fail",
                    "[修1251 渲染器恢复] 恢复 " + restored + " 项失败（renderers 字段写不回）｜例：" + sample);
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 每 2 秒一轮（由 PlayerRendererRestore 的同一 ticker 驱动）。 */
    public static void tick() {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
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
            Field mapField = renderersFieldOf();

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
                // 【修1251】先做“按类型还原被涂空的渲染器值”（含 ImmutableMap 换表）；修好后本地 inst/map 跟着换。
                Map<EntityType<?>, EntityRenderer<?>> fixed1251 = repairRendererMap(d, mapField, inst, map);
                if (fixed1251 != null) {
                    inst = fixed1251;
                    map = fixed1251;
                }
                if (cachedMapInstance == null) {
                    cachedMapInstance = inst;
                    cachedMap = new HashMap<EntityType<?>, EntityRenderer<?>>(map);
                } else {
                    if (inst != cachedMapInstance) {
                        // 【修1102】★合并式接管，不再"整表写回"★
                        //   病根（12-03 22:21 局）：旧实现把字段写回**首见实例**，然后 `map = cachedMap`
                        //   ⇒ 新表里**第三方新注册的渲染器条目全丢** ⇒ 那些实体查不到 renderer
                        //   ⇒ 客户端不渲染（用户看到"有些模组生物看不见"）。本局 10 秒内换表 6 次。
                        //   现在：以**新表**为准，只把"旧快照里有、新表缺"的条目补回去
                        //   （对手删我们的条目 ⇒ 补回；对手/资源包新增条目 ⇒ 原样保留）。
                        int restored1102 = 0;
                        try {
                            java.util.List<EntityType<?>> lackK = new java.util.ArrayList<EntityType<?>>();
                            java.util.List<EntityRenderer<?>> lackV = new java.util.ArrayList<EntityRenderer<?>>();
                            for (Map.Entry<EntityType<?>, EntityRenderer<?>> en : cachedMap.entrySet()) {
                                EntityType<?> k = en.getKey();
                                if (k == null || en.getValue() == null) {
                                    continue;
                                }
                                if (!map.containsKey(k)) {
                                    lackK.add(k);
                                    lackV.add(en.getValue());
                                }
                            }
                            for (int i = 0; i < lackK.size(); i++) {
                                try {
                                    map.put(lackK.get(i), lackV.get(i));
                                    restored1102++;
                                } catch (Throwable ignored) {
                                    /* 允许：单条失败不影响其它 */
                                }
                            }
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                        // 取证：新表比旧快照多了什么（对手新注册 / 资源重载都会走到这里）
                        int nAdded1102 = 0;
                        StringBuilder addedName1102 = new StringBuilder();
                        try {
                            for (EntityType<?> k : new java.util.ArrayList<EntityType<?>>(map.keySet())) {
                                if (k != null && !cachedMap.containsKey(k)) {
                                    nAdded1102++;
                                    if (nAdded1102 <= 6) {
                                        addedName1102.append(k).append(' ');
                                    }
                                }
                            }
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                        MAP_REVERTS.incrementAndGet();
                        // 【20261222 · P0-1c】渲染器表被换 ⇒ 扫活跃自愈根包里谁在写这个字段
                        try {
                            com.terminalbane.core.KeepAliveSever.scanFieldWritersAllRoots(
                                    "net/minecraft/client/renderer/entity/EntityRenderDispatcher#f_114362_",
                                    "渲染器表被换");
                        } catch (Throwable ignored) {
                        }
                        GuardEvents.reportThrottled("rendermap398",
                                "[修398 渲染宿主] renderers 表实例被换（新表="
                                        + (inst == null ? "null" : inst.getClass().getName()) + "）"
                                        + "｜补齐旧渲染器 " + restored1102 + " 项｜新表新增 " + nAdded1102 + " 项"
                                        + (nAdded1102 > 0 ? "（" + addedName1102 + "）" : "")
                                        + " ⇒ 以新表为准（合并式接管，不再整表写回）");
                        cachedMapInstance = inst;
                        // 【修1251】合并基线：已有类型的原渲染器优先保留（别让一次被涂空的 map 覆盖掉原值），
                        // 只接纳新注册的类型；这样即使本帧没修成，下一帧仍能还原。
                        HashMap<EntityType<?>, EntityRenderer<?>> nextBase =
                                new HashMap<EntityType<?>, EntityRenderer<?>>(map);
                        for (Map.Entry<EntityType<?>, EntityRenderer<?>> en : cachedMap.entrySet()) {
                            if (en.getKey() != null && en.getValue() != null && nextBase.containsKey(en.getKey())) {
                                nextBase.put(en.getKey(), en.getValue());
                            }
                        }
                        cachedMap = nextBase;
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

            // ④ 【修1102】渲染器缺失审计：每 60 秒一次，直接点名"哪些实体类型查不到 renderer"
            //   用户报"有些模组生物看不见渲染"时，这一条能直接把类型列出来，不用再猜。
            try {
                if (now - lastAuditMs >= 60_000L) {
                    lastAuditMs = now;
                    auditMissingRenderers(mc, map);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修1102】遍历客户端世界里"正在渲染"的实体，列出 {@code renderers} 表里没有对应条目的类型。 */
    private static void auditMissingRenderers(Minecraft mc,
                                              Map<EntityType<?>, EntityRenderer<?>> map) {
        if (mc == null || mc.level == null || map == null) {
            return;
        }
        java.util.LinkedHashSet<EntityType<?>> miss = new java.util.LinkedHashSet<EntityType<?>>();
        try {
            for (net.minecraft.world.entity.Entity e : mc.level.entitiesForRendering()) {
                if (e == null) {
                    continue;
                }
                EntityType<?> t = e.getType();
                // 【修1107】玩家不查 renderers map：原版 EntityRenderDispatcher.getRenderer 对
                //   AbstractClientPlayer 走 instanceof 分支（playerRenderers），EntityType.PLAYER
                //   **本来就不在 renderers map 里** ⇒ 场景里有玩家就每分钟误报一条
                //   （12-04 局实证 8 条「entity.minecraft.player 查不到渲染器」）。
                if (e instanceof net.minecraft.world.entity.player.Player) {
                    continue;
                }
                if (t != null && !map.containsKey(t)) {
                    miss.add(t);
                }
            }
        } catch (Throwable t) {
            return; // 遍历期间实体表变动（并发）⇒ 下轮再说
        }
        if (miss.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (EntityType<?> t : miss) {
            if (i++ >= 8) {
                sb.append("…");
                break;
            }
            sb.append(t).append(' ');
        }
        GuardEvents.reportThrottled("rendermiss1102",
                "[修1102 渲染审计] 客户端世界里 " + miss.size() + " 类实体**查不到渲染器**（不渲染＝看不见）："
                        + sb);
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