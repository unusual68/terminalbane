package com.terminalbane.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BL · mod mixin 纳入决策链路】**每个我方 mixin 都有归属类别，可按类别单独关**。
 *
 * <p><b>为什么需要它</b>（这是我三轮评价里点出的最大架构缺口）：
 * mod 的 54 个 mixin **不走 agent 的干预决策中心** —— 它们直接在类加载期改目标类字节，
 * 于是"我在界面里关了一个开关，到底少改了几处字节"没人能回答。现在：
 * <ul>
 *   <li>每个 mixin 归入 {@code attack / defense / observe / core} 之一（见 {@link #CATEGORY}）；</li>
 *   <li>启动时按类别开关决定**注入与否**（配置 {@code mixinAttack/mixinDefense/mixinObserve}）；</li>
 *   <li>安全模式仍然一票否决（全跳过）；</li>
 *   <li>每条被跳过的 mixin 只记**样例日志**（避免又一次刷屏），计数进 {@link #summary()}；</li>
 *   <li>清单可导出成文档（`tools/gen-mixin-doc.py`）。</li>
 * </ul>
 * <b>类别开关的生效时机**：mixin 在类加载期注入 ⇒ 改了开关要**下一次启动**才生效（界面会写明）。
 */
public final class MixinPolicy {

    /** 类别：核心（永远保留，除非安全模式）/ 攻 / 防 / 观测。 */
    public static final String CORE = "core";
    public static final String ATTACK = "attack";
    public static final String DEFENSE = "defense";
    public static final String OBSERVE = "observe";

    /** mixin 简单类名 → 类别。未列出的默认 {@link #CORE}（宁可保留，也不静默关掉不认识的）。 */
    private static final Map<String, String> CATEGORY = new LinkedHashMap<String, String>();

    static {
        // ── 攻：直接作用于"让对手失效"的拦截 ──
        for (String s : new String[]{
                "EntityAddGuardMixin", "ServerBossEventGateMixin", "BossHealthOverlayGateMixin",
                "LivingWardMixin", "LivingSemanticsMixin", "ServerPacketGateMixin", "CustomPayloadAuditMixin",
                // ↓ 2026-10-11 逐个读源后补：冻结/拦截对手机器 + 我方进攻辅助
                "EntityTickGateMixin", "LivingEntityTickGateMixin", "ParticleFreezeMixin",
                "EntityLookupGuardMixin", "EntityTickListAddGuardMixin", "EntitySectionAddGuardMixin",
                "ClassInstanceMultiMapAddGuardMixin", "EntityManagerAddGuardMixin", "TransientEntityAddGuardMixin",
                "LevelFreezeMixin", "TickFreezeMixin", "ServerLevelFreezeMixin", "SpawnFreezeMixin",
                "ChunkLoadFreezeMixin", "TargetArmorBreakMixin",
                // 【CR85u】钉血 mixin：在 baseTick 死亡检查前把被钉目标的血写 0（进攻/处决辅助）
                "LivingEntityHealthPinMixin", "LivingEntityHealthTakeoverMixin",
                // 【CR88n · 2026-10-27】在案类型渲染哑火：让被清场/禁生成的目标**整个不画**。
                //   归「攻」——效果是让对手的实体在我方画面里失效（与封印同向），而不是保护我方。
                //   旧「换空渲染器」通道因拿不到 Context 一直是 0，这条 mixin 才是修303 的实际执行者。
                "InCaseRenderMuteMixin"}) {
            CATEGORY.put(s, ATTACK);
        }
        // ── 防：保护我方玩家/实体/物品/命令/位置 ──
        for (String s : new String[]{
                "KickGuardMixin", "InventoryGuardMixin", "InventoryDropAllGateMixin", "PlayerDropGateMixin",
                "LivingEntityHealthGateMixin", "DeathScreenGateMixin", "ClientDirectGateMixin",
                "SetPosTraceMixin", "SectionRemoveGuardPersistentMixin", "SectionRemoveGuardTransientMixin",
                // ↓ 2026-10-11 逐个读源后补：护我方（实体/数据/位置/包/粒子/世界溢出）
                "TeleportGuardMixin", "PacketGuardMixin", "SynchedEntityDataGuardMixin",
                "ServerCallbacksRemoveGuardMixin", "NbtLoadSentinelMixin", "EntityRemovedGuardMixin",
                "HolderWardEntityMixin", "MobWardMixin", "ParticleGuardMixin", "VoidPlatformMixin",
                // 【修 · 2026-10-20】DistanceManager.removePlayer 空集合护栏（防移动包 NPE / 区块追踪断）
                "DistanceRemoveGuardMixin"}) {
            CATEGORY.put(s, DEFENSE);
        }
        // ── 观测：只记账/只上报，不改变行为 ──
        for (String s : new String[]{
                "AttributeTraceMixin",
                // ↓ 2026-10-11 逐个读源后补：只记账/只上报（含明确写着"只审计"的出包闸）
                "EffectTraceMixin", "ConnectionSendTraceMixin", "DamageTraceMixin", "CommandTraceMixin",
                "PosTraceMixin", "ArchiveWriterTraceMixin", "ArchiveWriterTracePdsMixin",
                // 【D14 · 2026-10-22】手持渲染分段探针：只计数、不 cancel/setReturnValue ⇒ 观测类
                "MouseInputTraceMixin", "ClientOutboundGateMixin", "ItemInHandProbeMixin"}) {
            CATEGORY.put(s, OBSERVE);
        }
        // ── 核心：我方自身机制/稳定性护栏（不受三类开关影响，只有安全模式能整体跳过） ──
        for (String s : new String[]{
                // 【修626-CS14】动画纹理冻结：客户端帧率止血（治 Render thread 卡在 glTexSubImage2D），
                //   归 core（它同时受 freezeAnimatedTextures 与 MixinGate 控制；S11 要求每个 mixin 都有类别）
                "AnimatedTextureFreezeMixin",
                "LightningBoltColorMixin", "EntityTickListNullGuardMixin", "SwordSweepMixin"}) {
            CATEGORY.put(s, CORE);
        }
        // 其余（含 EntityTickGate 等未分类的）默认 CORE ⇒ 保留
    }

    public static final AtomicLong SKIPPED = new AtomicLong();
    public static final AtomicLong APPLIED = new AtomicLong();
    private static final java.util.Set<String> WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile Map<String, Boolean> switches = null;

    private MixinPolicy() {
    }

    public static String categoryOf(String mixinSimpleName) {
        try {
            String k = mixinSimpleName;
            int dot = k.lastIndexOf('.');
            if (dot >= 0) {
                k = k.substring(dot + 1);
            }
            String c = CATEGORY.get(k);
            return c == null ? CORE : c;
        } catch (Throwable t) {
            return CORE;
        }
    }

    /** 读配置里的类别开关（启动时读一次；读不到 ⇒ 全开）。 */
    private static Map<String, Boolean> switches() {
        Map<String, Boolean> m = switches;
        if (m != null) {
            return m;
        }
        Map<String, Boolean> out = new LinkedHashMap<String, Boolean>();
        out.put(ATTACK, Boolean.TRUE);
        out.put(DEFENSE, Boolean.TRUE);
        out.put(OBSERVE, Boolean.TRUE);
        try {
            File f = new File("/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties");
            if (f.isFile()) {
                for (String ln : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    String t = ln == null ? "" : ln.trim();
                    // 【修626-CS41 · 2026-10-13】★修真 bug★：原来这里只有 "mixinObserve" 一项，
                    //   于是 mixinAttack / mixinDefense 两个开关**从来没被读过** ⇒ 设为 false 完全无效，
                    //   24 个攻/冻结类 + 20 个防御类 mixin 一直照常注入（实机证据：关掉三类后
                    //   自检行仍是 `Mixin闸=放10444/拦0`）。三键一并读。
                    for (String k : new String[]{ "mixinAttack", "mixinDefense", "mixinObserve"}) {
                        if (t.startsWith(k + "=")) {
                            String cat = k.equals("mixinAttack") ? ATTACK : (k.equals("mixinDefense") ? DEFENSE : OBSERVE);
                            out.put(cat, t.toLowerCase(java.util.Locale.ROOT).contains("true"));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.note("MixinPolicy", ignored);
        }
        switches = out;
        return out;
    }

    /** 【决策】这个 mixin 该不该注入。 */
    public static boolean shouldApply(String mixinClassName) {
        try {
            if (SafeModeMixinPlugin.safeMode()) {
                note(mixinClassName, "安全模式");
                return false;
            }
            String cat = categoryOf(mixinClassName);
            if (CORE.equals(cat)) {
                APPLIED.incrementAndGet();
                return true;   // 核心一律保留（不静默关掉不认识的）
            }
            Boolean on = switches().get(cat);
            if (on != null && !on.booleanValue()) {
                note(mixinClassName, "类别 " + cat + " 已关闭");
                return false;
            }
            APPLIED.incrementAndGet();
            return true;
        } catch (Throwable t) {
            return true;   // 出错温和放行（mixin 装不上会报错，但不会静默失效）
        }
    }

    private static void note(String mixinClassName, String why) {
        try {
            SKIPPED.incrementAndGet();
            String k = mixinClassName;
            int dot = k.lastIndexOf('.');
            if (dot >= 0) {
                k = k.substring(dot + 1);
            }
            if (WARNED.add(k) && WARNED.size() <= 10) {
                System.out.println("[TerminalBane] [修626-BL mixin 决策] 跳过 " + k
                        + "（类别=" + categoryOf(mixinClassName) + "，" + why + "）");
            }
        } catch (Throwable ignored) {
            SilentWatch.note("MixinPolicy", ignored);
        }
    }

    /** 一行摘要（界面/日志）。 */
    public static String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append("mixin 决策=注入").append(APPLIED.get()).append("/跳过").append(SKIPPED.get());
        Map<String, Boolean> sw = switches();
        sb.append("（攻=").append(on(sw, ATTACK)).append(" 防=").append(on(sw, DEFENSE))
          .append(" 观测=").append(on(sw, OBSERVE)).append("；改类别开关**重启生效**）");
        return sb.toString();
    }

    private static String on(Map<String, Boolean> m, String k) {
        Boolean b = m.get(k);
        return b != null && b.booleanValue() ? "开" : "关";
    }

    /** 给文档生成器/界面用：全部类别映射。 */
    public static Map<String, String> all() {
        return new LinkedHashMap<String, String>(CATEGORY);
    }

    /** 类别开关是否在配置里被显式关掉（界面显示用）。 */
    public static boolean isCategoryOff(String cat) {
        Boolean b = switches().get(cat);
        return b != null && !b.booleanValue();
    }

    /**
     * 【接手轮 · 2026-10-15】**启动时的裁决记录**：这个 mixin 当时是不是被有意跳过的。
     *
     * <p><b>为什么不能只用 {@link #wouldSkip}</b>：类别开关标注"**重启生效**"，而 mixin 的注入发生在
     * 类加载期。若玩家**运行中**把 `mixinDefense` 从开拨到关，用 `wouldSkip` 去问会得到"会被跳过"——
     * 于是一个**本来是"该挂却没挂"的真失效**会被误判成"有意跳过"而被藏起来（假阴性）。
     * 本方法读的是**启动时真的跳过了谁**（{@link #note} 记下的名单），不受运行中改配置影响。
     *
     * @param mixinClassName 全限定名（点或斜杠都认）
     */
    public static boolean wasSkipped(String mixinClassName) {
        try {
            if (mixinClassName == null || mixinClassName.length() == 0) {
                return false;
            }
            String k = mixinClassName.replace('/', '.');
            int dot = k.lastIndexOf('.');
            if (dot >= 0) {
                k = k.substring(dot + 1);
            }
            return WARNED.contains(k);
        } catch (Throwable t) {
            return false;   // 判据异常 ⇒ 按"没跳过"（宁可报出来，也不把真失效藏起来）
        }
    }

    /** 【接手轮】启动时被有意跳过的**数量**（自检对账用；与 {@link #SKIPPED} 的区别：本值是集合大小，不重复计数）。 */
    public static int skippedAtStartupCount() {
        return WARNED.size();
    }

    /**
     * 【接手轮 · 2026-10-15】**纯查询**：这个 mixin 会不会被裁决**有意跳过**（安全模式 / 类别开关关）。
     *
     * <p>与 {@link #shouldApply} 同一套判据，但**不计数、不打印、不缓存** —— 专供自检对账用。
     * <p><b>为什么必须有个"纯"版本</b>：原来的自检只看"目标类里有没有那个 handler 方法"，
     * 而**被类别开关有意跳过的 mixin 当然没有 handler** ⇒ 一律被记成「mixin未挂(静默失败)」，
     * 汇总行还写「⚠ 未就位（这些功能是静默失效的）」。实测（2026-10-15 实机）：
     * 同一局里既有 `自检：16/75 项就位 … 静默失效` 又有 `[APPLIED] 已自证 2 个注入器`
     * —— 自检在**说谎**，而这正是本工程最怕的"记录不可信"。有意跳过 ≠ 失效，必须单列。
     *
     * <p>副作用说明：本方法**不**动 {@link #SKIPPED} / {@link #APPLIED}（自检问一次不能搅乱那张账）。
     * <p>⚠️ 自检对账请用 {@link #wasSkipped}（读启动时的真实裁决），不要用本方法 —— 运行中改类别开关
     * 会让本方法与"实际注入了没有"不一致。
     */
    public static boolean wouldSkip(String mixinClassName) {
        try {
            if (SafeModeMixinPlugin.safeMode()) {
                return true;
            }
            String cat = categoryOf(mixinClassName);
            if (CORE.equals(cat)) {
                return false;   // 核心一律保留（与 shouldApply 一致）
            }
            return isCategoryOff(cat);
        } catch (Throwable t) {
            return false;       // 判据异常 ⇒ 按"不会跳过"（与 shouldApply 的温和放行同口径）
        }
    }

    /** 【接手轮】跳过原因（人类可读，纯查询；不会被跳过时返回空串）。 */
    public static String skipReason(String mixinClassName) {
        try {
            if (SafeModeMixinPlugin.safeMode()) {
                return "安全模式";
            }
            String cat = categoryOf(mixinClassName);
            if (CORE.equals(cat)) {
                return "";
            }
            return isCategoryOff(cat) ? ("类别 " + cat + " 已关闭") : "";
        } catch (Throwable t) {
            return "";
        }
    }
}
