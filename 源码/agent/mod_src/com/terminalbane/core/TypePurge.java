package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** 【第32轮修245 拆巨石】类型清场域（原 Suppressor 55-176）：TYPE_SWEEP/TYPE_HITS + noteTypeHit/sweepType/typeBanned/sweepTypes。 */
public final class TypePurge {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");
    private TypePurge() {
    }
    // ==================================================================================
    // 【第32轮修83】**类型连坐**：对「反复复活 / 怎么都杀不死」的目标，
    // 从"按 UUID 追着杀"升级为"按**类型**清场"（客观判据 = 这个类型是**我们亲手处决过的**，
    // 依然不认名字、不认 mod、没有任何名单）。
    // ==================================================================================

    /** 类型清场名单：类名 → 到期时刻 ms。 */
    static final Map<String, Long> TYPE_SWEEP = new ConcurrentHashMap<>();
    /** 名单上限（防无限增长）。 */
    static final int TYPE_SWEEP_MAX = 64;
    /** 每次扫描、每个类型最多处理多少个实例（防卡顿）。 */
    static final int TYPE_SWEEP_PER_PASS = 6; // 【车45AV · 修541】24 → 6：单轮清场上限降载（原来一轮最多动 24 只）
    /** 类型清场时长（每次命中自动续期）。 */
    /** 【车45FE-E · 修622】类型清场时长（秒）：默认 90s，配置键 `typeSweepSeconds`（5~1800）。 */
    static long sweepMs() {
        long sec = BaneConfig.typeSweepSeconds;
        if (sec < 5L) {
            sec = 5L;
        }
        if (sec > 1800L) {
            sec = 1800L;
        }
        return sec * 1000L;
    }
    /** 【修622】兼容旧引用（历史 5 分钟常量）。 */
    static final long TYPE_SWEEP_MS = 300_000L;

    /**
     * 【第32轮修84】类型 → [窗口内命中次数, 窗口起点 ms]。
     * <p>用来识别「**越打越多**」的类型：短时间被清掉很多次还在刷 ⇒ 立刻连坐（不必等阶梯慢慢爬到 L5）。
     */
    static final Map<String, long[]> TYPE_HITS = new ConcurrentHashMap<>();
    /** 窗口内被清掉这么多次还在刷 ⇒ 直接连坐。 */
    private static final int TYPE_HITS_TO_BAN = 8;
    /** 统计窗口。 */
    private static final long TYPE_HIT_WINDOW_MS = 60_000L;

    /** 【第32轮修84】记一次"这个类型又被清掉一次"，达到阈值就立刻连坐。
     *  【修653】返回是否真的计入（原版/关闭/异常 ⇒ false），调用方据此决定去重占位。 */
    static boolean noteTypeHit(String cls, long now) {
        try {
            cls = Suppressor.normType(cls);
            // 【车45FE-E · 修622】原版类型**永不自动入案**；自动连坐可整体关闭（`typeAutoBan`）
            if (!BaneConfig.typeAutoBan || isVanillaType(cls)) {
                return false;
            }
            // 【修653】安全/研究模式只观测：类型计数与升级都是干预，必须让路。
            if (ModeGate.skip("TypePurge.noteTypeHit")) {
                return false;
            }
            long[] st = TYPE_HITS.computeIfAbsent(cls, k -> new long[]{0L, now});
            if (now - st[1] > TYPE_HIT_WINDOW_MS) {
                st[0] = 0L;
                st[1] = now;
            }
            st[0]++;
            if (st[0] >= TYPE_HITS_TO_BAN && !TYPE_SWEEP.containsKey(cls)) {
                if (BaneConfig.typeConsecrate) {
                    LOG.info("[TerminalBane] 类型连坐（越打越多）：60 秒内已清 {} 次仍在刷 ⇒ {} 进入类型清场",
                            st[0], cls);
                }
                sweepType(cls, TYPE_SWEEP_MS);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【车45FE-E · 修622】带实体上下文的入案判定：**只有“复活型 / 复刷”**目标才允许自动入案。
     * <p>证据（2026-10-04 14:21~14:22 实机）：用户只是打了猪，同类型被清满 8 次就自动连坐 ⇒
     * `已拒绝生成（类型清场 · net.minecraft.world.entity.animal.Pig / 某内容模组.外部模组mod.entity.外部实体）`
     * ⇒ 原版与模组生物一起被禁生成、无渲染无碰撞箱无追踪。普通生物不该因“被打”就被整类封禁。
     */
    static boolean noteTypeHit(net.minecraft.world.entity.Entity e, long now) {
        try {
            if (e == null) {
                return false;
            }
            String cls = Suppressor.normType(e.getClass().getName());
            if (!BaneConfig.typeAutoBan || isVanillaType(cls) || ClassOrigin.isSelfType(cls)
                    || ModeGate.skip("TypePurge.noteTypeHit")) {
                return false;
            }
            // 【修653】复刷证据必须来自**本次登记之前**的历史；调用方现在先判再 register。
            if (!Suppressor.isReviverLikely(e) && !repeater(e)) {
                return false; // 【修622】普通生物（非复活型、非复刷）永不自动入案
            }
            return noteTypeHit(cls, now);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修622】复刷证据：这个 UUID 之前被我们亲手清掉过、还在 10 分钟幽灵名单里。 */
    private static boolean repeater(net.minecraft.world.entity.Entity e) {
        try {
            Long until = GhostRegistry.GHOSTS.get(e.getUUID());
            return until != null && until.longValue() > TrustedClock.monoMillis();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修622】原版/框架类型判定（原版生物永不被自动禁生成）。 */
    public static boolean isVanillaType(String cls) {
        try {
            if (cls == null) {
                return false;
            }
            String c = cls.trim();
            // 【修662】盟友 mod 的类型按"原版"同等对待 ⇒ 永不被自动连坐/类型清场。
            //   语义提醒：这里返回 true 的含义是"不参与自动禁生成"，正是盟友要的。
            if (AllyMods.isAlly(c)) {
                return true;
            }
            return c.startsWith("net.minecraft.") || c.startsWith("net.minecraftforge.")
                    || c.startsWith("com.mojang.") || c.startsWith("java.") || c.startsWith("javax.");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修622】在案类型条数（自证行用）。 */
    public static int inCaseCount() {
        try {
            long now = TrustedClock.monoMillis();
            int n = 0;
            for (java.util.Map.Entry<String, Long> en : TYPE_SWEEP.entrySet()) {
                if (en.getValue() != null && en.getValue().longValue() > now) {
                    n++;
                }
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 【第32轮修83】把某类型拉进清场名单。 */
    public static void sweepType(String className, long ms) {
        // 【修993】类型连坐属重手：遭遇战闸关着时一律不扫（历史事故：修622 把整类猪禁生）
        if (!com.terminalbane.core.Encounter.heavyAllowed()) {
            return;
        }
        EntryProbe.enter("TypePurge.sweepType");
        try {
            // 【CR88c 评审修复】安全模式/研究档只观测：类型清场是主动干预，必须让路。
            if (ModeGate.skip("TypePurge.sweepType")) {
                return;
            }
            // 【修343-W12】调用者来源判定：把某类型拉进清场名单 = 攻击性操作 ⇒ 只允许我方自己调
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.TypePurge")) {
                CallerGuard.report("TypePurge.sweepType", "type=" + className);
                return;
            }
            className = Suppressor.normType(className);
            if (className == null || className.isEmpty() || !BaneConfig.typeConsecrate) {
                return;
            }
            // 【车45ET · 修610】自家类型永不进"类型清场/类型按住"名单
            //（14:11:30 日志铁证：`【修447 对手模组式收尾】元设定权柄 · 剑御傀儡：…类型按住 1800000ms`
            //  ⇒ SwordWarden 被自家按了 30 分钟 ⇒ 傀儡反复被清 + 自家自研闪电同遭）
            if (ClassOrigin.isSelfType(className)) {
                return;
            }
            // 【车45FE-E · 修622】原版类型**永不**进类型清场（要封原版得单独开 `false`）
            if (isVanillaType(className) && !false) {
                return;
            }
            if (TYPE_SWEEP.size() > TYPE_SWEEP_MAX) {
                long now = TrustedClock.monoMillis();
                TYPE_SWEEP.entrySet().removeIf(e -> e.getValue() == null || e.getValue() < now);
            }
            long until244 = TrustedClock.monoMillis() + Math.max(1000L, ms);
            Long prev244 = TYPE_SWEEP.get(className);
            if (prev244 != null && prev244.longValue() > TrustedClock.monoMillis()) {
                return; // 【车45FE-E ·修622】★不续期★：已在案就不延长 ⇒ 到点自然解禁（旧版会“命中续期”变永久禁牧）
            }
            TYPE_SWEEP.put(className, until244);
            // 【CR88p · 2026-10-27】类型清场也同步登记到**统一渲染哑火名单**。
            //   两条链（类型清场 / 幽灵登记）从此共用一份判据，渲染侧只读那一份。
            //   时长对齐：渲染哑火与类型清场同到期，到点自然恢复绘制。
            // 【修909】★渲染哑火与"类型在案"解耦★
            //   实机（01:18 局）：用剑打死一只生物后，**新生成**的同类全部看不见 —— 因为这里
            //   按"类型在案时长"（默认 5 分钟，KillFeed 有几条是 30/60 分钟）给整类上了渲染哑火。
            //   渲染哑火的本意只是"遮住被打死的那个鬼影"，8 秒足够；此后新生成的同类必须立刻可见。
            RenderMuteRegistry.mute(className, Math.min(8_000L,
                    Math.max(1_000L, until244 - TrustedClock.monoMillis())));
            StoreSentinel.persistType(className, until244 - TrustedClock.monoMillis()); // 【第32轮修214】类型清场写档
        } catch (Throwable ignored) {
        }
    }

    /** 【修303】列出当前**在案**（未过期）的类型名快照，供客户端「在案类型渲染器哑火」用。
     *  与 {@link #typeBanned(String)} 不同：这里直接给全量集合，方便一次遍历比对。 */
    public static java.util.Set<String> inCaseTypes() {
        // 【CR88n · 2026-10-27】★加缓存★
        //   调用方：InCaseRendererMute.tick()（每秒 ≥1 次）、restoreAll()、以及**渲染线程每帧**
        //   经 shouldMuteRender() → inCaseCached()。旧实现每次都新建 HashSet 并全量遍历
        //   TYPE_SWEEP（在案类型可能几十上百条）⇒ 长局里是持续的分配与 CPU。
        //   现在 500ms 内的重复调用直接返回同一份**不可变快照**；写路径不经过这里。
        long now = TrustedClock.monoMillis();
        java.util.Set<String> cached = IN_CASE_SNAPSHOT;
        if (cached != null && now - IN_CASE_SNAPSHOT_AT < 500L) {
            return cached;
        }
        java.util.Set<String> out = new java.util.HashSet<String>();
        try {
            for (java.util.Map.Entry<String, Long> e : TYPE_SWEEP.entrySet()) {
                Long until = e.getValue();
                if (until != null && until >= now && e.getKey() != null) {
                    out.add(e.getKey());
                }
            }
        } catch (Throwable ignored) {
        }
        java.util.Set<String> snap = java.util.Collections.unmodifiableSet(out);
        IN_CASE_SNAPSHOT = snap;
        IN_CASE_SNAPSHOT_AT = now;
        return snap;
    }

    /** 【CR88n】inCaseTypes 的 500ms 快照（不可变，可安全跨线程读）。 */
    private static volatile java.util.Set<String> IN_CASE_SNAPSHOT;
    private static volatile long IN_CASE_SNAPSHOT_AT;

    /**
     * 【修328】清除「禁生成」名单（**全部解禁**）—— 供 K 菜单「清除禁生成」按钮。
     * <p>用途：打完之后想恢复正常（被误禁/想放回来的生物能重新生成、渲染与可见性 1~2 秒内自动还原）。
     * @return 实际清掉的类型条数
     */
    public static int clearInCase() {
        try {
            Suppressor.clearSeals(); // 【修623】顺手清空“生成封印”（否则解禁了那一片还是放不出生物）
            int n = TYPE_SWEEP.size();
            TYPE_SWEEP.clear();
            try {
                TYPE_HITS.clear();
            } catch (Throwable ignored) {
            }
            // 【车45CU ·修571】★真正解禁三件套★（以前只清内存名单 ⇒ 病根所在）：
            //   ① 清**持久化类型档案**（`StoreSentinel.Q_TYPE` + 重写档案文件）——
            //      否则下次载入世界/重启会把类型**回灌**回名单（修214 的落盘）⇒ “解禁了但渲染没回来”；
            //   ② 立刻**还原渲染器/可见性**（不等客户端 1s 节流）——
            //      换空渲染器与 `setInvisible(true)` 的复原以前只靠 tick 自己发现，
            //      一旦 `rendererMute/clientHooks` 被关或 `level==null` 就**永久残留**；
            //   ③ 日志写清楚，便于判读“到底解禁了几个”。
            int np = 0;
            try {
                np = StoreSentinel.clearPersistedTypes();
            } catch (Throwable ignored) {
            }
            int nr = 0;
            try {
                // 【修903】改成"请求客户端下一 tick 还原"：从服务端线程直调 renderer 注册表会被吞异常
                com.terminalbane.client.InCaseRendererMute.requestRestore();
                nr = 1;
            } catch (Throwable ignored) {
            }
            if (n > 0) {
                LOG.info("[TerminalBane] [修328 清除禁生成] 已解禁 {} 个类型（可重新生成）；"
                        + "档案清 {} 条 · 渲染/可见性还原 {} 项【修571】", n, np, nr);
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 【车45ET · 修610】清掉名单里**自家类型**（历史误入：`com.terminalbane.*`）。
     * <p>为什么要它：旧判据把自家类当"第三方"⇒ SwordWarden / TerminalBolt 被"首刀总攻 + 类型按住"写进名单，
     * 之后每轮 {@code sweepTypes} 都会把傀儡当目标清、{@code typeBanned} 还会拒绝它重新加入世界。
     * 本车起名单收口已堵，这里再**清一次存量**（含持久化档案），保证开局就是干净状态。
     *
     * @return 清掉的条数（>0 会写一条日志）
     */
    /**
     * 【修1283】把**原版/框架类型**从"类型清场"里清掉（含跨局档案回灌来的）。
     * <p>掉落物被钉进这份名单的后果不是在案 5 分钟，而是：生成闸门直接拒收 ItemEntity ⇒
     * 玩家从开局起就捡不到任何东西（只有绕过闸门的生成路径还能出现）。
     *
     * @return 清掉的条数
     */
    public static int clearBenignTypes() {
        int n = 0;
        try {
            java.util.List<String> bad = new java.util.ArrayList<String>();
            for (String k : TYPE_SWEEP.keySet()) {
                if (Suppressor.isVanillaTypeName(k)) {
                    bad.add(k);
                }
            }
            for (String k : bad) {
                TYPE_SWEEP.remove(k);
                n++;
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    public static int clearSelfTypes() {
        int n = 0;
        try {
            java.util.List<String> bad = new java.util.ArrayList<String>();
            for (String k : TYPE_SWEEP.keySet()) {
                if (ClassOrigin.isSelfType(k)) {
                    bad.add(k);
                }
            }
            for (String k : bad) {
                TYPE_SWEEP.remove(k);
                n++;
            }
            if (n > 0) {
                LOG.info("[TerminalBane] [车45ET 修610] 已从「类型清场」名单里摘除自家类型 {} 条（{}）", n, bad);
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 【第32轮修83】该类型是否在清场名单里（未过期）—— 供"拒绝加入世界"判定用。 */
    /** 【修626-AB】公开的宽松判据：内部先按我们的归一化口径处理（给 mixin/其他包调用）。 */
    public static boolean typeBannedLoose(String className) {
        try {
            if (className == null || className.length() == 0) {
                return false;
            }
            if (typeBanned(className)) {
                return true;
            }
            String n = Suppressor.normType(className);
            return n != null && !n.equals(className) && typeBanned(n);
        } catch (Throwable t) {
            /* 【修633】★这里原来直接 return false（= 放行）★
               本方法是「该类型是否在清场名单里」的**宽松判据**，被 mixin 用来拒绝实体加入世界。
               判据自身异常时返回 false = 让目标进世界 = **防线静默失效**，且不留任何痕迹
               （正是 2026-10-28 全量排查找出的三处之一）。
               现在：记账 + 保守方向（**按在案处理**，宁严勿松 —— 与 KillService.isProtectedPlayer 同口径）。
               代价：判据自身坏掉时可能误拒一个正常类型；但这只会在判据真的抛异常时发生，
               而那时游戏本身已经不正常了，宁可多拒也不要放行。 */
            SilentWatch.note("TypePurge.typeBannedLoose", t);
            // 【修1244】fail-closed 保留（判据坏掉时宁严勿松），但对盟友 mod 的命名空间
            //   例外放行：盟友是用户明确信任、整体不当对手的 mod，判据异常不该连坐它，
            //   否则玩家正常放置的盟友生物会被拒入世界。非盟友仍按在案处理。
            try {
                String csv = BaneConfig.allyMods;
                String n = className == null ? "" : className.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
                if (csv != null && n.length() > 0) {
                    for (String raw : csv.split("[,;\\s]+")) {
                        String p = raw == null ? "" : raw.trim().replace('/', '.').toLowerCase(java.util.Locale.ROOT);
                        if (p.length() >= 4 && !p.contains("terminalbane")
                                && (n.startsWith(p) || n.contains("." + p + ".") || n.endsWith("." + p))) {
                            return false;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return true;
        }
    }

    public static boolean typeBanned(String className) {
        try {
            className = Suppressor.normType(className);
            // 【车45ET · 修610】自家类型永不算"被禁"（防自家傀儡被拒绝加入世界）
            if (ClassOrigin.isSelfType(className)) {
                return false;
            }
            if (className == null || TYPE_SWEEP.isEmpty() || !BaneConfig.suppressKill
                    || !BaneConfig.typeConsecrate) {
                return false;
            }
            Long until = TYPE_SWEEP.get(className);
            if (until == null) {
                return false;
            }
            if (until < TrustedClock.monoMillis()) {
                TYPE_SWEEP.remove(className);
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【第32轮修83】类型级代码根除：把名单里每个类型的实例按**重手段**处理一遍（每次扫描有上限）。 */
    /** 【修452】客户端半边：名单内类型在 {@code ClientLevel} 也按掉（否则服务端清了、你眼里它还在站）。 */
    private static final java.util.concurrent.atomic.AtomicLong CLIENT_SWEPT =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile long lastClientLog = 0L;

    /** 【修453】改 public：由客户端 tick（ClientHalf）调用，避免跨线程碰客户端对象。 */
    public static void sweepTypesClient(long now) {
        try {
            if (TYPE_SWEEP.isEmpty()) {
                return;
            }
            int done = 0;
            for (Entity e : StoragePurger.copyAll(ClientReflect.clientEntities())) { // 【CR75】反射取客户端实体表
                if (done >= TYPE_SWEEP_PER_PASS) {
                    break;
                }
                if (e == null || e instanceof net.minecraft.world.entity.player.Player) {
                    continue;
                }
                // 【车45ET · 修610】自家实体（傀儡/自研闪电）不在客户端被"类型清场"按掉
                if (ClassOrigin.isSelfClass(e.getClass())) {
                    continue;
                }
                String cn = Suppressor.normType(e.getClass().getName());
                Long until = TYPE_SWEEP.get(cn);
                if (until == null || until.longValue() < now) {
                    continue;
                }
                done++;
                try {
                    // 【接手轮 · 复核修正】上一版把这里"收敛"成 KillService.erase(e) —— **错了**：
                    //   本循环枚举的是 `mc.level`（ClientLevel.entitiesForRendering()）= **客户端副本**，
                    //   而 KillService 的第一道判据就是"客户端侧直接返回" ⇒ 那次调用是**纯 no-op**，
                    //   真正的移除一直靠下一行的 discard()。恢复原样，并写明口径：
                    //   **客户端副本的移除不走 KillService**（那是 EntityPurge.purgeClientGhosts 那条链）。
                    e.setRemoved(Entity.RemovalReason.KILLED);
                } catch (Throwable ignored) {
                }
                try {
                    e.discard();
                } catch (Throwable ignored) {
                }
                CLIENT_SWEPT.incrementAndGet();
                if (now - lastClientLog > 1500L) {
                    lastClientLog = now;
                    org.slf4j.LoggerFactory.getLogger("TerminalBane").info(
                            "[TerminalBane] 【修452 类型清场·客户端】{} ⇒ 已按掉客户端幽灵 {} 个（服务端与客户端同时清，才不会再“站着”）",
                            cn, done);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "类型清场=" + TYPE_SWEEP.size() + "｜客户端清=" + CLIENT_SWEPT.get();
    }

    static void sweepTypes(MinecraftServer server, long now) {
        if (TYPE_SWEEP.isEmpty()) {
            return;
        }
        // 【修1034 · 预算】类型清场每轮给 3ms 硬预算（超时下一 tick 继续；不再无界遍历全维度实体）
        TimeBudget.beginScope(TimeBudget.DEFAULT_MS);
        try {
        for (Map.Entry<String, Long> te : TYPE_SWEEP.entrySet()) {
            if (TimeBudget.scopeExpired()) {
                TimeBudget.trip("TypePurge.sweepTypes");
                break;
            }
            String cls = te.getKey();
            Long until = te.getValue();
            if (until == null || until < now) {
                TYPE_SWEEP.remove(cls);
                continue;
            }
            int done = 0;
            for (ServerLevel lv : server.getAllLevels()) {
                if (done >= TYPE_SWEEP_PER_PASS) {
                    break;
                }
                try {
                    for (Entity e : StoragePurger.copyAll(lv.getEntities().getAll())) { // 【修242 b5】快照化
                        if (done >= TYPE_SWEEP_PER_PASS) {
                            break;
                        }
                        if (e == null || BaneCore.isRealPlayer(e)) {
                            continue;
                        }
                        // 【车45ET · 修610】自家实体永不做"类型清场"的目标（硬闸，与 sweepType 收口成对）
                        if (ClassOrigin.isSelfClass(e.getClass())) {
                            continue;
                        }
                        if (!cls.equals(Suppressor.normType(e.getClass().getName()))) {
                            continue;
                        }
                        done++;
                        noteTypeHit(e, now); // 【修622】带实体上下文（只有复活型/复刷才自动入案）
                        if (Suppressor.rateLimit("sweep:" + e.getUUID(), 1000L)) {
                            Suppressor.escalate(e, 6, true); // 类型命中 → 直接上重手段（不再从 L1 慢慢爬）；【修207】同目标 1s 限流
                        }
                        sweepType(cls, sweepMs()); // 【修622】不再续期（已在案则直接返回）
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        } finally {
            TimeBudget.endScope();
        }
            // 【修453】客户端半边改由客户端 tick 执行（ClientHalf 调 sweepTypesClient）
    }

    static int clear() {
        try {
            int n = TYPE_SWEEP.size();
            TYPE_SWEEP.clear();
            try {
                TYPE_HITS.clear();
            } catch (Throwable ignored) {
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
