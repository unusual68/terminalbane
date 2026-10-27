package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.mojang.blaze3d.vertex.PoseStack;
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TypePurge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * 【修303 ·「在案类型的实体渲染器」哑火】—— 直接让**模型不画**（EntityRenderer 层）。
 *
 * <p>背景（猫的模型有三条渲染通道，本车治第①条）：
 * <ol>
 *   <li><b>实体渲染器</b>（EntityRenderer，由 EntityRenderDispatcher 的 renderers 表分发）—— 本类；</li>
 *   <li>渲染事件回调（RenderLevelStageEvent 等，不走实体系统）—— 修302 已治；</li>
 *   <li>coremod 注入原版渲染链（对手 jar 的 {@code RenderLevelMethodVisitor} 往原版渲染方法里插
 *       {@code CoreModHooks.renderAfterEntities}）—— 归「反注入·字节码还原」面（检测见修303 报告）。</li>
 * </ol>
 *
 * <p>做法：把**在案类型**（{@link TypePurge} 类型清场名单未过期）的 {@link EntityType} 对应渲染器
 * 换成**空渲染器**（render 什么都不做）⇒ 模型立刻不画；类型**出案后自动还原**原渲染器。
 * 兜底再加一手：把该类型在客户端的实体 {@code setInvisible(true)}（防对手把渲染器分发绕开）。
 *
 * <p>判据：{@code EntityType.getBaseClass().getName()} 与在案类型名（同一命名空间，都是类名）直接比对
 * —— 客观、精确、**不点名任何对手**。
 *
 * <p>开关：{@code rendererMute}（默认开）。诚实边界：全部走反射（字段名双尝试），失败只记一行。
 */
public final class InCaseRendererMute {

    private static long last;
    private static boolean warned;
    private static long muted;
    /** 【车45ET · 修610】渲染哑火自检节流（60 秒一条）。 */
    private static long lastSelfCheck610;
    private static Field renderersField;

    // ------------------------------------------------------------------ 【CR88n】渲染拦截主通道
    //
    // 2026-10-27 起，「让在案类型的模型不画」由 mixin InCaseRenderMuteMixin 在
    // EntityRenderDispatcher.render 的 HEAD 直接 cancel 完成 —— 不需要 Context、不碰渲染器表。
    // 本类原来的「换空渲染器」退化为**可选兜底**（造不出来也不会再有副作用，见 blankRenderer 的 failed 标记）。

    /** 【CR88n】渲染拦截判据的缓存（每秒刷新一次，避免每个实体每帧都建 HashSet）。 */
    private static volatile java.util.Set<String> IN_CASE_CACHE = java.util.Collections.emptySet();
    private static volatile long IN_CASE_CACHE_AT = 0L;
    /** 【CR88n】本秒是否真的拦到过（只用于把「防线是否生效」写进日志，不做判据）。 */
    private static long mutedThisSecond;

    /**
     * 【CR88n】渲染拦截判据：这个实体现在该不该**整个跳过绘制**。
     *
     * <p>由 {@code InCaseRenderMuteMixin} 在渲染线程每帧调用，因此这里必须**便宜**：
     * 一次 volatile 读 + 一次 Set.contains（缓存 1 秒刷新）。
     *
     * <p>刻意**不**判断 {@code rendererMute} 之外的任何开关——调用方已经过 MixinGate。
     * 但 {@code clientHooks} 与 {@code rendererMute} 仍在这里判，保证「关了就是真关」。
     *
     * @return true = 调用方应 cancel 本次渲染
     */
    public static boolean shouldMuteRender(net.minecraft.world.entity.Entity entity) {
        try {
            if (entity == null) {
                return false;
            }
            if (!BaneConfig.clientHooks || !BaneConfig.rendererMute) {
                return false;
            }
            String cn = entity.getClass().getName();
            if (cn.startsWith("com.terminalbane")) {
                return false; // 永不哑火自己
            }
            // 【CR88p · 2026-10-27】★判据改为「统一渲染哑火名单」★
            //   实机铁证（18:49 局）：泰坦被处决后只进了幽灵链（按 UUID），
            //   而这里原先只读 TypePurge.inCaseTypes()（按类名）⇒ 拦下 0 次、模型继续画。
            //   现在两条链都汇进 RenderMuteRegistry，渲染侧只读那一份：
            //     · 类型清场（TypePurge.sweepType）→ 登记
            //     · 幽灵登记（GhostRegistry.rememberGhost）→ 登记
            //   RenderMuteRegistry 内部是 ConcurrentHashMap + 到期自摘，热路径只需一次 get。
            if (com.terminalbane.core.RenderMuteRegistry.isMuted(cn)) {
                mutedThisSecond++;
                return true;
            }
            // 兜底：仍认 TypePurge 的在案类型（1 秒缓存快照）。
            //   保留它的理由：sweepType 在 ModeGate.skip（安全模式/研究档）下**不写** RenderMuteRegistry，
            //   但那种情况下渲染哑火本身也该让路 —— 而这里读到的是**已经写进 TypePurge 的历史条目**，
            //   属于「安全模式前就在案、现在还没到期」的情形，应当继续哑火到自然失效。
            java.util.Set<String> inCase = inCaseCached();
            if (inCase.contains(cn)) {
                mutedThisSecond++;
                return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【CR88n】在案类型集合的 1 秒缓存（渲染线程热路径；避免每帧新建 HashSet）。 */
    private static java.util.Set<String> inCaseCached() {
        long now = TrustedClock.monoMillis();
        if (now - IN_CASE_CACHE_AT > 1000L) {
            IN_CASE_CACHE_AT = now;
            try {
                IN_CASE_CACHE = TypePurge.inCaseTypes();
            } catch (Throwable ignored) {
                // 允许：读不到就沿用旧快照（宁可少拦一帧，也不要抛到渲染线程）
            }
        }
        return IN_CASE_CACHE;
    }

    /** 【CR88p】把集合压成「样例1, 样例2(+N)」这种短串（日志用，避免刷屏）。 */
    private static String sampleOf(java.util.Set<String> set) {
        try {
            if (set == null || set.isEmpty()) {
                return "空";
            }
            java.util.Iterator<String> it = set.iterator();
            String first = it.hasNext() ? simpleOf(it.next()) : "-";
            int extra = set.size() - 1;
            return extra > 0 ? (first + " 等" + extra + "个") : first;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 取类简名（全限定名最后一段）。 */
    private static String simpleOf(String cn) {
        if (cn == null) {
            return "-";
        }
        int i = cn.lastIndexOf('.');
        return i > 0 ? cn.substring(i + 1) : cn;
    }

    /** 原渲染器备份（type → 原渲染器），用于出案还原。 */
    private static final Map<Object, Object> ORIGINAL = new HashMap<Object, Object>();
    /** 【车45CU ·修571】被我们标成不可见的实体（出案 / 解禁时**必须**复原，否则永久隐形）。 */
    private static final Map<Object, Boolean> MADE_INVISIBLE =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Boolean>());
    /** 空渲染器实例（首个构造成功后缓存复用）。 */
    private static EntityRenderer<Entity> mute;
    /** 【CR88n】空渲染器**造不出来**的永久标记（避免每 tick 重跑整套反射）。 */
    private static volatile boolean blankFailed;

    private InCaseRendererMute() {
    }

    /** 客户端 tick 调用（内部 1 秒节流）。 */
    public static void tick() {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
        try {
            long now = TrustedClock.monoMillis();
            // 【车45EM ·修602】对手侧优先降：资源告警/降载/隐忍期，渲染哑火周期 1s→250ms（只降对手，不降保命链）
            long cycle = (com.terminalbane.core.LoadShed.active() || com.terminalbane.core.Qos.active()) ? 250L : 1000L;
            if (now - last < cycle) {
                return;
            }
            last = now;
            // 【车45CU ·修571】★还原不再依赖开关★：只要手上有“哑火中”的状态就先尝试还原
            //   （旧行为：rendererMute=false / clientHooks=false / level==null 都会直接 return
            //    ⇒ 换空渲染器与 setInvisible(true) **永久残留** ⇒ “解禁了但生物渲染没回来”）
            if (!ORIGINAL.isEmpty() || !MADE_INVISIBLE.isEmpty()) {
                restoreAll();
            }
            if (!BaneConfig.rendererMute) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            Set<String> inCase = TypePurge.inCaseTypes();
            if (inCase.isEmpty()) {
                // 【CR88n · 2026-10-27】去重：本方法开头已经 restoreAll() 过一次（ORIGINAL/MADE_INVISIBLE
                //   非空时），这里再调一次纯属重复反射（要重拿 renderers 表、重比一遍在案集合）。
                //   保留语义：此时 ORIGINAL 与 MADE_INVISIBLE 都已为空，什么都不用做。
                return;
            }
            Object dispatcher = mc.getEntityRenderDispatcher();
            if (dispatcher == null) {
                return;
            }
            Map<Object, Object> map = renderersMap(dispatcher);
            if (map == null) {
                if (!warned) {
                    warned = true;
                    GuardEvents.reportThrottled("rendermute0",
                            "【修303 渲染器哑火】枚举不到 EntityRenderDispatcher.renderers（字段名变更）⇒ 本轮空转");
                }
                return;
            }
            int hits = 0;
            int hitsByClass = 0;
            int hitsByName = 0;
            int ctxMissing = 0;
            int hidden = 0;
            int swapped = 0;
            for (Object key : new java.util.ArrayList<Object>(map.keySet())) {
                try {
                    if (!(key instanceof EntityType)) {
                        continue;
                    }
                    EntityType<?> type = (EntityType<?>) key;
                    String cn = baseClassName(type);
                    // 【修303b · 2026-10-22】**两段式匹配**（实机 19:48:44 自检：在案=flashfur...Silverlight，
                    //   表内样例基类=net.minecraft.world.entity.Entity ⇒ 直接比类名永远 0 命中）。
                    //   ① 直接比具体类名（原逻辑，通用注册的类型走这里）；
                    //   ② 基类被"泛化"成 Entity/Mob/LivingEntity 时，改用**注册名末段 vs 类简名**归一化比对
                    //      （omnimobs:silverlight ↔ Silverlight），并在自检里分开计数，避免"改好了也看不出来"。
                    int how = matchKind(cn, type, inCase);
                    if (how == 0) {
                        continue;
                    }
                    if (how == 2) {
                        hitsByName++;
                    } else {
                        hitsByClass++;
                    }
                    hits++;
                    Object cur = map.get(key);
                    if (!(cur instanceof EntityRenderer)) {
                        continue;
                    }
                    if (cur == mute) {
                        continue;
                    }
                    if (!ORIGINAL.containsKey(key)) {
                        ORIGINAL.put(key, cur);
                    }
                    EntityRenderer<Entity> blank = blankRenderer(cur);
                    if (blank == null) {
                        // 【修303c · 22:36 实机】命中到了但"换 0 个"：blankRenderer 需要 EntityRendererProvider.Context，
                        //   而对手的渲染器拿不到 context 字段 ⇒ 构造不出来。这里**明说原因**，别再让"命中 N/换 0"看起来像没干活；
                        //   真正的隐藏交给下面的隐身旁路（entitiesForRendering 里逐个 setInvisible）。
                        ctxMissing++;
                        continue;
                    }
                    map.put(key, blank);
                    swapped++;
                    muted++;
                } catch (Throwable ignored) {
                }
            }
            // 【CR88n · 2026-10-27】日志口径改写：
            //   旧日志把「换空渲染器」当主通道报，而它**一直是 0**（mcreator 渲染器没有 Context 字段），
            //   读者只看到「命中 1 / 换 0 个」，无法判断防线到底有没有在干活。
            //   现在主通道是 InCaseRenderMuteMixin（EntityRenderDispatcher.render 的 HEAD cancel），
            //   日志改成报「本秒实际拦下多少次渲染」，并注明空渲染器只是可选兜底。
            // 【CR88p】日志同时报「统一名单」与「在案类型」两个来源，方便一眼看出是哪条链在生效。
            if (mutedThisSecond > 0 || swapped > 0 || muted <= 3 || muted % 20 == 0) {
                GuardEvents.reportThrottled("rendermute:" + hits,
                        "【修303 渲染哑火】统一名单 " + com.terminalbane.core.RenderMuteRegistry.size()
                                + " 条｜在案类型命中 " + hits + " 个（类名" + hitsByClass + "/注册名" + hitsByName + "）"
                                + "｜主通道(mixin)本秒拦下 " + mutedThisSecond + " 次渲染"
                                + "｜空渲染器兜底 换 " + swapped + " 个"
                                + (ctxMissing > 0 ? "（" + ctxMissing + " 个造不出空渲染器"
                                + (blankFailed ? "，已停止重试" : "") + "）" : "")
                                + "（模型不再绘制，出案后自动恢复）");
                mutedThisSecond = 0L;
            }
            // 【车45ET · 修610】★自检（60 秒一条）★：把"为什么命中 0"摊开——
            //   表规模 / 其中 EntityType 键数 / 在案数 / 键与在案的**样例**（类名直接可比对）。
            //   背景：历史上本类一直空转（在案非空却"命中 0"），而 rendererMute 开关又常被关掉 ⇒ 无从判读。
            try {
                if (now - lastSelfCheck610 > 60_000L) {
                    lastSelfCheck610 = now;
                    int typeKeys = 0;
                    String keySample = null;
                    String notTypeKey = "-";
                    for (Object k : map.keySet()) {
                        if (!(k instanceof EntityType)) {
                            notTypeKey = (k == null ? "null" : k.getClass().getName());
                            continue;
                        }
                        typeKeys++;
                        if (keySample == null) {
                            keySample = baseClassName((EntityType<?>) k);
                        }
                    }
                    String inCaseSample = inCase.isEmpty() ? "-" : inCase.iterator().next();
                    GuardEvents.reportThrottled("rendermute610selfcheck",
                            "【修610 渲染哑火自检】表 " + map.size() + " 项（EntityType 键 " + typeKeys + " 个）"
                                    + "｜统一名单 " + com.terminalbane.core.RenderMuteRegistry.size() + " 条"
                                    + "（" + sampleOf(com.terminalbane.core.RenderMuteRegistry.snapshot()) + "）"
                                    + "｜在案 "
                                    + inCase.size() + " 个（样例=" + inCaseSample + "）｜命中 " + hits
                                    + "（类名" + hitsByClass + "/注册名" + hitsByName + "）"
                                    + " / 换 " + swapped + "｜表内样例类=" + keySample
                                    + "｜非EntityType键样例=" + notTypeKey);
                }
            } catch (Throwable ignored) {
            }
            // 兜底：把在案类型在客户端的实体标成不可见（防对手绕开渲染器分发）
            try {
                for (Entity e : mc.level.entitiesForRendering()) {
                    if (e == null || e == mc.player || e.isInvisible()) {
                        continue;
                    }
                    String cn = e.getClass().getName();
                    if (cn.startsWith("com.terminalbane")) {
                        continue;
                    }
                    if (inCase.contains(cn)) {
                        e.setInvisible(true);
                        hidden++;
                        MADE_INVISIBLE.put(e, Boolean.TRUE); // 【车45CU ·修571】记账，出案/解禁时复原
                    }
                }
            } catch (Throwable ignored) {
            }
            // 出案还原
            restoreAll();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【车45CU ·修571】解禁时**立刻**还原（供 K 菜单「清除禁生成」调用，不等客户端 1s 节流）。
     * @return 本次“哑火中 / 被隐形”的条目数（供日志判读）
     */
    public static int forceRestore() {
        int n = 0;
        try {
            n = ORIGINAL.size() + MADE_INVISIBLE.size();
            // 【CR88p】「解禁」必须同时清统一渲染名单，否则幽灵链登记的类型会继续哑火到 10 分钟到期。
            int muted = com.terminalbane.core.RenderMuteRegistry.size();
            com.terminalbane.core.RenderMuteRegistry.clear();
            n += muted;
            last = 0L; // 让下一次 tick 也能立即跑
            restoreAll();
            GuardEvents.reportThrottled("rendermute_force571",
                    "【修571 解禁】已强制还原渲染器/可见性 " + n + " 项（留在案 " + ORIGINAL.size() + " 项）");
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 出案（不再在案）的类型 ⇒ 把原渲染器换回去。 */
    private static void restoreAll() {
        try {
            if (ORIGINAL.isEmpty()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            Object dispatcher = mc.getEntityRenderDispatcher();
            if (dispatcher == null) {
                return;
            }
            Map<Object, Object> map = renderersMap(dispatcher);
            if (map == null) {
                return;
            }
            Set<String> inCase = TypePurge.inCaseTypes();
            java.util.List<Object> done = new java.util.ArrayList<Object>();
            for (Map.Entry<Object, Object> en : ORIGINAL.entrySet()) {
                try {
                    Object key = en.getKey();
                    String cn = (key instanceof EntityType) ? baseClassName((EntityType<?>) key) : null;
                    if (cn != null && inCase.contains(cn)) {
                        continue; // 仍在案：保持哑火
                    }
                    map.put(key, en.getValue());
                    done.add(key);
                } catch (Throwable ignored) {
                }
            }
            for (Object k : done) {
                ORIGINAL.remove(k);
            }
            // 【车45CU ·修571】可见性复原：把我们标过、且**已不在案**的实体恢复可见
            try {
                java.util.List<Object> vis = new java.util.ArrayList<Object>();
                for (Object o : new java.util.ArrayList<Object>(MADE_INVISIBLE.keySet())) {
                    if (!(o instanceof Entity)) {
                        vis.add(o);
                        continue;
                    }
                    Entity e = (Entity) o;
                    if (inCase.contains(e.getClass().getName())) {
                        continue; // 仍在案：保持不可见
                    }
                    try {
                        e.setInvisible(false);
                    } catch (Throwable ignored) {
                    }
                    vis.add(o);
                }
                for (Object o : vis) {
                    MADE_INVISIBLE.remove(o);
                }
                if (!vis.isEmpty()) {
                    GuardEvents.reportThrottled("rendermute_vis571",
                            "【修303/修571 渲染器哑火】已复原可见性 " + vis.size() + " 个实体");
                }
            } catch (Throwable ignored) {
            }
            if (!done.isEmpty()) {
                GuardEvents.reportThrottled("rendermute_restore",
                        "【修303 渲染器哑火】已出案 ⇒ 原渲染器已还原 " + done.size() + " 个");
            }
        } catch (Throwable ignored) {
        }
    }

    /** EntityType 的实体类名（用于与在案类型名比对）。 */
    /**
     * 【修303b】匹配方式：0=不命中 / 1=具体类名 / 2=注册名末段 vs 类简名（泛化基类兜底）。
     *
     * <p>为什么需要第 2 段：很多模组用 {@code EntityType.Builder.of(...)} 但把实体类藏在泛型里，
     * {@code getBaseClass()} 返回 {@code Entity}/{@code Mob} ⇒ 只比类名永远不命中（实机 0/4 就是这样）。
     * 第 2 段只在基类确实被泛化时启用，且要求**末段与简名归一化后完全相等**，
     * 不会像 {@code isAssignableFrom} 那样把整张 144 项的表都算命中。
     */
    private static int matchKind(String baseName, EntityType<?> type, Set<String> inCase) {
        try {
            if (baseName != null && inCase.contains(baseName)) {
                return 1;
            }
            String base = baseName == null ? "" : baseName;
            boolean generic = "net.minecraft.world.entity.Entity".equals(base)
                    || "net.minecraft.world.entity.LivingEntity".equals(base)
                    || "net.minecraft.world.entity.Mob".equals(base)
                    || base.isEmpty();
            if (!generic) {
                return 0;
            }
            String idPath = null;
            try {
                net.minecraft.resources.ResourceLocation rl =
                        net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(type);
                idPath = rl == null ? null : rl.getPath();
            } catch (Throwable ignored) {
            }
            if (idPath == null || idPath.isEmpty()) {
                return 0;
            }
            String idNorm = normalize(idPath);
            for (String cn : inCase) {
                if (cn == null || cn.isEmpty()) {
                    continue;
                }
                String simple = cn.substring(cn.lastIndexOf('.') + 1);
                if (idNorm.equals(normalize(simple))) {
                    return 2;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** 归一化：小写 + 去下划线/连字符/空格（omni_flashfur ↔ OmniFlashfur 视为同一）。 */
    private static String normalize(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '_' || c == '-' || c == ' ') {
                continue;
            }
            sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    private static String baseClassName(EntityType<?> type) {
        try {
            Class<?> c = type.getBaseClass();
            return c == null ? null : c.getName();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【车45EV · 修612】把 renderers 分发表**暴露**给「傀儡渲染守卫」（{@code client/PuppetRenderGuard}）用：
     * 对手若把我们傀儡类型的渲染器换掉/抹掉，守卫据基线写回。
     *
     * @return 分发表；拿不到返回 {@code null}（调用方保守跳过）
     */
    public static Map<Object, Object> renderersTableFor(Object dispatcher) {
        try {
            return renderersMap(dispatcher);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 反射拿 EntityRenderDispatcher 的 renderers 表（字段名双尝试：Mojmap / SRG）。 */
    private static Map<Object, Object> renderersMap(Object dispatcher) {
        try {
            if (renderersField == null) {
                Field f = null;
                // 【修325】★关键修正：1.20.1 的 SRG 名是 **f_114362_**（实测铁证：pig2mod 的代码直接读
            // `Minecraft.m_91087_().m_91290_().f_114362_` = EntityRenderDispatcher.renderers）。
            // 原来只有 {"renderers", "f_114190_"} ⇒ **两个都不匹配** ⇒ 本类**一直空转**（日志实证：
            // `【修303 渲染器哑火】枚举不到 EntityRenderDispatcher.renderers（字段名变更）⇒ 本轮空转`）
            // ⇒ 超级史蒂夫等“在案类型”的**渲染器从未被换成空渲染器** ⇒ 模型一直画（剑打不掉渲染的真凶）。
            for (String n : new String[]{"renderers", "f_114362_", "f_114190_"}) {
                    try {
                        f = dispatcher.getClass().getDeclaredField(n);
                        break;
                    } catch (Throwable ignored) {
                    }
                }
                if (f == null) {
                    // 【修325】字段名全不匹配时的**类型兜底**：沿类链找「类型是 Map」且**唯一**的字段 ⇒ 直接用，
                    // 下次对手/版本改 SRG 名也不会再空转（不唯一就不猜）。
                    f = mapFieldOf(dispatcher.getClass());
                }
                if (f == null) {
                    return null;
                }
                f.setAccessible(true);
                renderersField = f;
            }
            Object v = renderersField.get(dispatcher);
            if (v instanceof Map<?, ?>) {
                @SuppressWarnings("unchecked")
                Map<Object, Object> m = (Map<Object, Object>) v;
                return m;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【修325】沿类链找「类型是 Map」的唯一字段（找不到或不止一个 ⇒ null，不猜）。 */
    private static Field mapFieldOf(Class<?> c) {
        try {
            Field hit = null;
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if (!Map.class.isAssignableFrom(f.getType())) {
                        continue;
                    }
                    if (hit != null) {
                        return null;
                    }
                    hit = f;
                }
            }
            return hit;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 造一个「空渲染器」：复用现有渲染器的 {@code EntityRendererProvider.Context} 构造，
     * render() 空实现 ⇒ 什么都不画。失败返回 null（调用方跳过）。
     */
    private static EntityRenderer<Entity> blankRenderer(Object anyRenderer) {
        try {
            if (mute != null) {
                return mute;
            }
            // 【CR88n · 2026-10-27】★失败也记账★
            //   旧行为：造不出来就 return null，而 mute 仍是 null ⇒ 下一次 tick 又把整套反射重跑一遍。
            //   实机表现就是日志每 10 秒一条「命中 N / 换 0 个」，而反射（逐父类逐字段 getDeclaredField +
            //   setAccessible + 异常构造）在渲染主线程的 tick 里白跑。现在失败一次就永久记住，
            //   不再重试（真要重试就把 rendererMute 关掉再打开，见 resetBlankFailure）。
            if (blankFailed) {
                return null;
            }
            EntityRendererProvider.Context ctx = null;
            try {
                Field cf = null;
                Class<?> rc = anyRenderer.getClass();
                while (rc != null && cf == null) {
                    for (String n : new String[]{"context", "f_114478_"}) {
                        try {
                            cf = rc.getDeclaredField(n);
                            break;
                        } catch (Throwable ignored) {
                        }
                    }
                    rc = rc.getSuperclass();
                }
                if (cf != null) {
                    cf.setAccessible(true);
                    Object cv = cf.get(anyRenderer);
                    if (cv instanceof EntityRendererProvider.Context) {
                        ctx = (EntityRendererProvider.Context) cv;
                    }
                }
            } catch (Throwable ignored) {
            }
            final ResourceLocation tex = new ResourceLocation("minecraft", "textures/misc/white.png");
            if (ctx == null) {
                blankFailed = true;   // 【CR88n】永久记住：对手渲染器不带 Context，别再重试
                return null;
            }
            if (ctx != null) {
                mute = new EntityRenderer<Entity>(ctx) {
                    @Override
                    public void render(Entity entity, float f1, float f2, PoseStack pose, MultiBufferSource buf, int light) {
                        // 【修303】空实现：在案类型的模型不再绘制
                    }

                    @Override
                    public ResourceLocation getTextureLocation(Entity entity) {
                        return tex;
                    }
                };
            }
            return mute;
        } catch (Throwable t) {
            return null;
        }
    }
}