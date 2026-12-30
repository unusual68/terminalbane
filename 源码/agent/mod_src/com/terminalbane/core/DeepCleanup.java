package com.terminalbane.core;

import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.server.ServerLifecycleHooks;
import com.terminalbane.core.ledger.ModuleIndex;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.JarURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 【第32轮修96】**深度清理**：把被处决目标留下的"外围系统残留"清干净。
 * <p>
 * 背景（拆 外部生物模组-0.3.5 实证）：对手把「移除」整个架空了 —— {@code isRemoved()=false}、{@code setRemoved()} 空实现；
 * 并且它有自己的 **管理器静态名单**（模型每帧从静态名单直接渲染、用假实体画）、自己的 {@code ServerBossEvent}（血条）。
 * 我们绕过正常移除路径 ⇒ ①客户端实体副本还在（没人发移除包）②血条没人摘 ③静态名单还挂着目标 ⇒ **模型/血条残留**。
 * <p>
 * 本类只做三件客观、通用的事（**不含任何 mod 名字**，判据 = 字段值类型 / 容器 / 所在包）：
 * <ol>
 *   <li><b>补发实体移除包</b>（客户端副本 → 模型/判定箱立刻消失）；</li>
 *   <li><b>字段扫描（深度≤2）找 {@code net.minecraft.world.BossEvent}</b> → 摘掉它的所有观众（血条从客户端消失）；</li>
 *   <li><b>"同包类静态容器手术"</b>：把目标（及其一级引用对象）从**目标所在包**里任何静态 Collection/Map 中摘掉，
 *       且**保住其他元素** —— 对 ArrayList 系（含对手那种覆写 remove 的门禁子类）直接做底层元素手术（elementData/size/modCount），
 *       绕开被覆写的门禁方法。</li>
 * </ol>
 * 全部操作幂等、带节流、尽量 try/catch —— 失败只会"少清一点"，绝不影响主流程。
 */
public final class DeepCleanup {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane-DeepCleanup");

    /** 静态手术节流：key=side:uuid → 上次时刻（毫秒）。 */
    private static final Map<String, Long> LAST_SCRUB = new ConcurrentHashMap<>();
    private static final long SCRUB_MS = 30_000L;
    /** 【第32轮修97/99】诊断日志节流：key=side:uuid → 上次时刻。 */
    private static final Map<String, Long> LAST_DIAG = new ConcurrentHashMap<>();
    private static final long DIAG_MS = 15_000L;
    /** 【第32轮修98/99】全流程快节流：key=side:uuid → 上次时刻（**按 side 分开**，客户端/服务端互不挤占）。 */
    private static final Map<String, Long> LAST_FULL = new ConcurrentHashMap<>();
    /** 【第32轮修208】批量模式：PurgeKit 等批量清理时把逐实体日志折叠成汇总行。 */
    private static final ThreadLocal<Integer> BATCH = ThreadLocal.withInitial(() -> 0);

    public static void beginBatch() {
        BATCH.set(BATCH.get() + 1);
    }

    public static void endBatch() {
        BATCH.set(Math.max(0, BATCH.get() - 1));
    }

    public static boolean inBatch() {
        return BATCH.get() > 0;
    }
    private static final long FAST_MS = 2_500L;
    /** 【第32轮修98】包 → 类名列表缓存。 */
    private static final Map<String, List<String>> PKG_CACHE = new ConcurrentHashMap<>();
    private static final int MAX_TARGETS = 128;
    /** 类 → 字段数组（含父类），小缓存。 */
    private static final Map<Class<?>, Field[]> FIELD_CACHE = new ConcurrentHashMap<>();

    /** 框架/原版/JDK 前缀（只用于"不展开"判定；目标自己的类绝不在其中）。 */
    private static final String[] FW = {
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "net.minecraftforge.",
            "com.mojang.", "cpw.mods.", "org.spongepowered.", "org.slf4j.", "com.google.", "it.unimi.",
            "io.netty.", "org.apache.", "org.jetbrains.", "org.lwjgl.", "com.terminalbane."
    };

    private DeepCleanup() {
    }

    /**
     * 【修1081-M11】服务端主线程判据：ThreadLocal 清尾与静态集合手术只在服务端主线程做。
     * 单机双端同 JVM：客户端实体（isClientSide=true）或非服务端主线程 ⇒ 返回 false。
     */
    private static boolean serverMainThread(Entity e) {
        try {
            net.minecraft.server.MinecraftServer s =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            return s != null && s.isSameThread()
                    && e != null && e.level() != null && !e.level().isClientSide;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 入口：目标"已被我们从世界移除"之后调用（服务端成功路径 / 客户端幽灵清除都能调）。 */
    public static void onRemoved(Entity e) {
        // 【修1081-M11】ThreadLocal 清尾限服务端主线程：客户端幽灵清除路径（EntityPurgeClient）
        //   在渲染线程调进来时，ReferenceSweeper 反射摘**其它线程**（含服务端线程）的
        //   ThreadLocalMap 条目 ⇒ 与服务端线程并发写共享容器，有结构损坏风险。
        if (serverMainThread(e)) {
            ReferenceSweeper.sweep(e); // 【第32轮修218】引用面清尾（清 ThreadLocal 里的目标引用）
        }
        if (e == null) {
            return;
        }
        // 【第32轮修227】按类型 250ms 限频：同一类型在拉锯时会被反复清场，
        // 而“表早清空了”，重复做只是烧 CPU（会把服务端 tick 拖停）。
        // 【接手轮 · 复核 P2-12】限流键**按实体**（原来是按类名）：本方法是"清**这个实体**身上的容器"，
        //   按类名限流会让"同一类的第二个实体"在 250ms 内被整段跳过（漏清）。按实体后
        //   每个实体各自 250ms 一次，总量仍被实体数×调用频率约束（不会失控）。
        if (!Suppressor.rateLimit("dc:" + e.getId(), 250L)) {
            return;
        }
        // 【第32轮修98】原版/框架实体跳过（省开销）
        try {
            if (isFramework(e.getClass())) {
                return;
            }
        } catch (Throwable ignored) {
        }
        UUID selfId = null;
        try {
            selfId = e.getUUID();
        } catch (Throwable ignored) {
        }
        long nowMs = TrustedClock.monoMillis();
        // 【第32轮修99】节流 key 必须按 side 分开：单机里客户端/服务端同 JVM，
        // 若共用 key，客户端那条会把服务端（真正有核心对象的一侧）挤掉 —— 修98 实测踩坑。
        String idKey = (e.level() != null && !e.level().isClientSide ? "S:" : "C:")
                + (selfId == null ? "?" : selfId.toString());
        // 【第32轮修98】快节流：2.5 秒内同一目标同一侧只做一遍（压制循环会高频调用）
        try {
            Long f = LAST_FULL.get(idKey);
            if (f != null && nowMs - f < FAST_MS) {
                return;
            }
            if (LAST_FULL.size() > 256) {
                for (Map.Entry<String, Long> en : new ArrayList<>(LAST_FULL.entrySet())) {
                    if (en.getValue() == null || nowMs - en.getValue() > 600_000L) {
                        LAST_FULL.remove(en.getKey());
                    }
                }
            }
            LAST_FULL.put(idKey, nowMs);
        } catch (Throwable ignored) {
        }
        // 【第32轮修98】进入日志；【第32轮修206】via=；【第32轮修208】批量时折叠（由批量汇总行给出计数）
        if (!inBatch()) {
            try {
                String via = "";
                try {
                    StackTraceElement[] st = new Throwable().getStackTrace();
                    StringBuilder sb = new StringBuilder();
                    int n = 0;
                    for (StackTraceElement se : st) {
                        String cn2 = se.getClassName();
                        if (cn2.startsWith("java.") || cn2.startsWith("jdk.") || cn2.contains("DeepCleanup")) {
                            continue;
                        }
                        if (sb.length() > 0) {
                            sb.append('<');
                        }
                        sb.append(cn2.substring(cn2.lastIndexOf('.') + 1)).append('.').append(se.getMethodName());
                        if (++n >= 4) {
                            break;
                        }
                    }
                    via = sb.toString();
                } catch (Throwable ignored) {
                }
                // 【修282】降噪：进入行按类节流（同 DIAG_MS 窗口），其余并入完成行计数
                String enterKey282 = "enter:" + e.getClass().getName();
                Long elast282 = LAST_DIAG.get(enterKey282);
                long enow282 = TrustedClock.monoMillis();
                if (elast282 == null || enow282 - elast282 >= DIAG_MS) {
                    LAST_DIAG.put(enterKey282, enow282);
                    LOG.info("[TerminalBane] 深度清理进入：{}（{}）side={} via={}",
                            e.getClass().getName(), selfId, e.level() != null && !e.level().isClientSide, via);
                }
            } catch (Throwable ignored) {
            }
        }
        int targetsCount = 0;
        int barsFound = 0;
        int barsRemoved = 0;
        int classesFound = 0;
        int staticsRemoved = 0;
        // 【修1218】阶段耗时：首次遭遇实体的深清曾达数秒，必须能一眼看出卡在移除包/对象图/Boss/静态手术/自定义数据哪一段。
        long phaseStart = System.nanoTime();
        long sendNs = 0L;
        long collectNs = 0L;
        long barsNs = 0L;
        long scrubNs = 0L;
        long customNs = 0L;
        try {
            long t0 = System.nanoTime();
            sendRemovePacket(e);
            sendNs += System.nanoTime() - t0;
        } catch (Throwable ignored) {
        }
        List<Object> targets;
        try {
            long t0 = System.nanoTime();
            targets = collect(e);
            collectNs += System.nanoTime() - t0;
            targetsCount = targets.size();
        } catch (Throwable t) {
            try {
                LOG.warn("[TerminalBane] 深度清理：collect 异常：{}", String.valueOf(t));
            } catch (Throwable ignored) {
            }
            return;
        }
        try {
            long t0 = System.nanoTime();
            int[] bars = clearBossBars(targets, idKey.startsWith("S:"));
            barsNs += System.nanoTime() - t0;
            barsFound = bars[0];
            barsRemoved = bars[1];
        } catch (Throwable ignored) {
        }
        try {
            long now = TrustedClock.monoMillis();
            Long last = LAST_SCRUB.get(idKey);
            if (last == null || now - last >= SCRUB_MS) {
                if (LAST_SCRUB.size() > 256) {
                    for (Map.Entry<String, Long> en : new ArrayList<>(LAST_SCRUB.entrySet())) {
                        if (en.getValue() == null || now - en.getValue() > 600_000L) {
                            LAST_SCRUB.remove(en.getKey());
                        }
                    }
                }
                LAST_SCRUB.put(idKey, now);
                // 【修1081-M11】静态集合手术同样限服务端主线程：客户端线程改第三方静态集合
                //   与集合所属线程并发读写（CME/结构损坏）。客户端侧只清同步数据，不动静态表。
                if (serverMainThread(e)) {
                    long t0 = System.nanoTime();
                    // 【20261223-5】同包静态容器手术实测 550~571ms（单目标单次）⇒ 整个 tick 卡死。
                    //   加 12ms 硬预算：超时只做已完成的部分（容器手术本身按身份/带 guard，安全），
                    //   余下的下一个深清周期再做。
                    int[] sc;
                    TimeBudget.beginScope(12);
                    try {
                        sc = scrubStaticContainers(targets);
                    } finally {
                        TimeBudget.endScope();
                    }
                    scrubNs += System.nanoTime() - t0;
                    classesFound = sc[0];
                    staticsRemoved = sc[1];
                }
                // 【第32轮修108】清自定义同步数据并入本节流（原修105每轮 onRemoved 都跑，偏重；
                // 首个 30 秒窗口必过 ⇒ 处决当场照清，之后同目标 30 秒补一次）
                try {
                    long t0 = System.nanoTime();
                    scrubCustomData(e);
                    customNs += System.nanoTime() - t0;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        long totalMs = (System.nanoTime() - phaseStart) / 1_000_000L;
        long sendMs = sendNs / 1_000_000L;
        long collectMs = collectNs / 1_000_000L;
        long barsMs = barsNs / 1_000_000L;
        long scrubMs = scrubNs / 1_000_000L;
        long customMs = customNs / 1_000_000L;
        // 【第32轮修97/99】诊断日志（15 秒/侧节流）：实机测试时一眼看出"卡在哪一步"
        try {
            long now = TrustedClock.monoMillis();
            // 【修282】降噪：完成行 key 从 UUID 改类名（每实体一条 → 每类一条/窗口）
            Long last = LAST_DIAG.get(e.getClass().getName());
            if (!inBatch() && (last == null || now - last >= DIAG_MS)) {
                LAST_DIAG.put(e.getClass().getName(), now);
                // 【P1-2-2026-10-30 实机】这里原来把 "服务端侧" 打成 "移除包已发"（恒 true/false），
                //   被当成"包真的发出去了"的证据。改成如实标注 side，包发送结果另见 RemovalPacket 自己。
                LOG.info("[TerminalBane] 深度清理：{}（{}）| 对象图 {} | BossEvent {} 摘 {} | 同包类 {} 静态摘 {} | side={} | 耗时={}ms(移除包{} 对象图{} Boss{} 静态{} 自定{})",
                        e.getClass().getName(), idKey,
                        targetsCount, barsFound, barsRemoved, classesFound, staticsRemoved,
                        e.level() != null && !e.level().isClientSide ? "S" : "C",
                        totalMs, sendMs, collectMs, barsMs, scrubMs, customMs);
            }
        } catch (Throwable ignored) {
        }
        // 【修1218】慢深清独立告警（不被每类 15 秒的诊断节流吞掉）；批量模式只在批量汇总里体现。
        if (!inBatch() && totalMs >= 100L) {
            try {
                GuardEvents.reportThrottled("deepSlow:" + e.getClass().getName(),
                        "[修1218 深度清理耗时] 类=" + e.getClass().getName()
                                + "｜总=" + totalMs + "ms(移除包=" + sendMs + " 对象图=" + collectMs
                                + " Boss=" + barsMs + " 静态=" + scrubMs + " 自定=" + customMs
                                + ")｜对象图=" + targetsCount + "｜类=" + classesFound + "｜静态摘=" + staticsRemoved);
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ 【第32轮修105】清自定义同步数据（通用做法的 clearExternalEntityData）

    /**
     * 【第32轮修105】把目标「非原版」的 int/float 同步数据值写 0 并广播 ——
     * 专治「把防死标记 / 状态数字藏在自己自定义的 EntityDataAccessor 里」的目标。
     * <p>判据 = 结构（static EntityDataAccessor 字段 + 非原版槽位 + INT/FLOAT 类型），不认任何 mod 名字。
     */
    private static void scrubCustomData(Entity e) {
        try {
            if (!BaneConfig.scrubCustomData) {
                return;
            }
            if (e.level() == null || e.level().isClientSide) {
                return;
            }
            net.minecraft.network.syncher.SynchedEntityData data = e.getEntityData();
            int healthId = healthDataId();
            int cleared = 0;
            for (Class<?> c = e.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                // 【接手轮 · 复核 P2-5】必须跳过**原版/框架**类：本循环沿继承链向上走，会摸到
                //   Entity/LivingEntity 等声明的公共 data 槽（如 DATA_AIR_SUPPLY_ID / DATA_EFFECT_COLOR_ID /
                //   DATA_ARROW_COUNT_ID），把它们写 0 并广播 ⇒ 目标憋气/外观异常。
                //   判据复用本文件既有的 isFramework（:104 的同类过滤）。
                try {
                    if (isFramework(c)) {
                        continue;
                    }
                } catch (Throwable ignored) {
                    /* 允许：判据异常时保守**跳过**该类（宁少清一个第三方槽，不动原版槽） */
                    continue;
                }
                try {
                    for (Field f : c.getDeclaredFields()) {
                        if (!Modifier.isStatic(f.getModifiers())) {
                            continue;
                        }
                        if (!net.minecraft.network.syncher.EntityDataAccessor.class.isAssignableFrom(f.getType())) {
                            continue;
                        }
                        try {
                            f.setAccessible(true);
                            Object accObj = f.get(null);
                            if (!(accObj instanceof net.minecraft.network.syncher.EntityDataAccessor acc)) {
                                continue;
                            }
                            if (acc.getId() == healthId) {
                                continue; // 原版血量槽跳过（它归 Suppressor 的链路管）
                            }
                            net.minecraft.network.syncher.EntityDataSerializer<?> ser = acc.getSerializer();
                            if (ser == net.minecraft.network.syncher.EntityDataSerializers.INT) {
                                data.set(acc, Integer.valueOf(0), true);
                                cleared++;
                            } else if (ser == net.minecraft.network.syncher.EntityDataSerializers.FLOAT) {
                                data.set(acc, Float.valueOf(0.0F), true);
                                cleared++;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (cleared > 0 && e.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                try {
                    sl.getChunkSource().broadcastAndSend(e,
                            new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(
                                    e.getId(), data.getNonDefaultValues()));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 原版血量槽的 id（拿不到就返回 MIN_VALUE，即不排除任何槽）。 */
    private static int healthDataId() {
        try {
            for (String n : new String[]{"DATA_HEALTH_ID", "f_20961_"}) {
                try {
                    Field f = net.minecraft.world.entity.LivingEntity.class.getDeclaredField(n);
                    f.setAccessible(true);
                    Object acc = f.get(null);
                    if (acc instanceof net.minecraft.network.syncher.EntityDataAccessor) {
                        return ((net.minecraft.network.syncher.EntityDataAccessor) acc).getId();
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return Integer.MIN_VALUE;
    }

    // ------------------------------------------------------------------ ① 补发移除包

    private static void sendRemovePacket(Entity e) {
        try {
            if (e.level() == null || e.level().isClientSide) {
                return;
            }
            MinecraftServer srv = ServerLifecycleHooks.getCurrentServer();
            if (srv == null) {
                return;
            }
            ClientboundRemoveEntitiesPacket pkt = new ClientboundRemoveEntitiesPacket(new int[]{e.getId()});
            for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
                try {
                    sp.connection.send(pkt);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 收集"目标对象图"（深度 ≤ 2，只走非框架对象）

    private static List<Object> collect(Entity root) {
        List<Object> out = new ArrayList<>();
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<Object, Integer> depth = new IdentityHashMap<>();
        ArrayDeque<Object> queue = new ArrayDeque<>();
        queue.add(root);
        visited.add(root);
        depth.put(root, 0);
        while (!queue.isEmpty() && out.size() < MAX_TARGETS) {
            Object o = queue.poll();
            out.add(o);
            Integer d = depth.get(o);
            if (d == null || d >= 2) {
                continue;
            }
            for (Field f : fieldsOf(o.getClass())) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Object v;
                try {
                    f.setAccessible(true);
                    v = f.get(o);
                } catch (Throwable ignored) {
                    continue;
                }
                if (v == null || visited.contains(v)) {
                    continue;
                }
                Class<?> vc = v.getClass();
                if (vc.isPrimitive() || vc.isArray() || isFramework(vc)) {
                    continue;
                }
                visited.add(v);
                depth.put(v, d + 1);
                queue.add(v);
            }
        }
        return out;
    }

    private static volatile long fieldCacheEpoch = -1L;

    private static Field[] fieldsOf(Class<?> c) {
        // 【修1097】换类纪元变了 ⇒ 旧类的 Field 对新对象无效，整表丢弃
        long ep = SwapEpoch.get();
        if (ep != fieldCacheEpoch) {
            FIELD_CACHE.clear();
            fieldCacheEpoch = ep;
        }
        Field[] cached = FIELD_CACHE.get(c);
        if (cached != null) {
            return cached;
        }
        List<Field> list = new ArrayList<>();
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                for (Field f : k.getDeclaredFields()) {
                    list.add(f);
                }
            } catch (Throwable ignored) {
            }
        }
        Field[] arr = list.toArray(new Field[0]);
        if (FIELD_CACHE.size() < 512) {
            FIELD_CACHE.put(c, arr);
        }
        return arr;
    }

    private static boolean isFramework(Class<?> c) {
        String n = c.getName();
        if (n.startsWith("[")) {
            return true;
        }
        for (String p : FW) {
            if (n.startsWith(p)) {
                // 【P0-3 续】包名可被对手冒充：只有"来源确实不是 mods/"才算框架。
                try {
                    if (ClassOrigin.isSelfClass(c)) {
                        return true;
                    }
                    java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
                    String loc = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString();
                    String low = loc.toLowerCase(java.util.Locale.ROOT);
                    if (low.length() == 0) {
                        return true;   // bootstrap 类（无来源）确实是框架
                    }
                    return !low.contains("/mods/") && !low.contains("%2fmods%2f");
                } catch (Throwable t) {
                    return true;   // 判不出来按框架（保持旧行为，不误伤）
                }
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ ② 血条（BossEvent）：摘观众

    private static int[] clearBossBars(List<Object> targets, boolean serverSide) {
        Class<?> bossEvent;
        try {
            bossEvent = Class.forName("net.minecraft.world.BossEvent");
        } catch (Throwable t) {
            return new int[]{0, 0};
        }
        int found = 0;
        int cleared = 0;
        for (Object o : targets) {
            for (Field f : fieldsOf(o.getClass())) {
                Object v;
                try {
                    f.setAccessible(true);
                    v = f.get(o);
                } catch (Throwable ignored) {
                    continue;
                }
                if (v == null || !bossEvent.isInstance(v)) {
                    continue;
                }
                found++;
                if (removeBarViewers(v, serverSide)) {
                    cleared++;
                }
            }
        }
        return new int[]{found, cleared};
    }

    /**
     * 把一条 Boss 血条的所有观众摘掉。
     * <p>只按"形状"找方法：**无参 + 返回 void**（生产环境名字是 SRG，不能按名字硬找；
     * {@code ServerBossEvent} 里它 = removeAllPlayers）。优先名字含 remove/discard/clear 的形态。
     */
    /** 【接手轮 · 复核 P1-4】客户端血条按此路径清不掉的次数（可见化，避免「装作能清」）。 */
    private static final java.util.concurrent.atomic.AtomicLong CLIENT_BAR_UNSUPPORTED =
            new java.util.concurrent.atomic.AtomicLong();

    private static boolean removeBarViewers(Object bar, boolean serverSide) {
        // 【接手轮 · 复核 P1-4】★客户端这条路**本来就是清不掉的**，别再装作能清★：
        //   服务端 ServerBossEvent 有 removeAllPlayers（无参 void），而客户端那份是 LerpingBossEvent
        //   —— 它既没有"无参 void"的移除方法，也没有"无参返回集合"的方法（javap 实证）⇒ 下面按形状找
        //   永远找不到 ⇒ 恒返回 false。客户端血条的消失只能靠**服务端发的移除包**（ClientboundBossEventPacket）。
        //   这里显式说明并计数，免得后人以为"客户端半边在工作"。
        if (!serverSide) {
            CLIENT_BAR_UNSUPPORTED.incrementAndGet();
            return false;
        }
        boolean ok = false;
        List<Method> zeroArgVoid = new ArrayList<>();
        for (Method m : bar.getClass().getMethods()) {
            if (m.getParameterCount() == 0 && m.getReturnType() == void.class) {
                zeroArgVoid.add(m);
            }
        }
        if (zeroArgVoid.isEmpty()) {
            return false;
        }
        Method best = null;
        for (Method m : zeroArgVoid) {
            String n = m.getName().toLowerCase(Locale.ROOT);
            // 【20261223-4】只认已知删除方法（SRG/官方名）或名字含删义的方法；绝不"只有一个无参 void 就盲调"
            //   （ServerBossEvent 还有 addPlayer 等同参方法，盲调可能把观众加回来）。
            if ("m_7706_".equals(n) || "removeallplayers".equals(n)
                    || n.contains("remove") || n.contains("discard") || n.contains("clear") || n.contains("wipe")) {
                best = m;
                break;
            }
        }
        if (best != null) {
            try {
                best.setAccessible(true);
                best.invoke(bar);
                ok = true;
            } catch (Throwable ignored) {
            }
        }
        // 兜底②：0参+返回集合的 getter（getPlayers/m_8324_）+ 1参+void 的**移除**方法（removePlayer/m_6539_），逐个摘
        //   【20261223-4】原实现按"参数类型能接住玩家"盲调任意 1 参 void 方法，可能误调 addPlayer 把观众加回来。
        try {
            Method getter = null;
            for (Method m : bar.getClass().getMethods()) {
                if (m.getParameterCount() != 0) {
                    continue;
                }
                Class<?> rt = m.getReturnType();
                if (!Collection.class.isAssignableFrom(rt) && !Iterable.class.isAssignableFrom(rt)) {
                    continue;
                }
                String n = m.getName().toLowerCase(Locale.ROOT);
                if ("getplayers".equals(n) || "m_8324_".equals(n) || n.contains("player")) {
                    getter = m;
                    break;
                }
            }
            if (getter != null) {
                getter.setAccessible(true);
                Object players = getter.invoke(bar);
                if (players instanceof Collection) {
                    List<Object> snapshot = new ArrayList<>((Collection<?>) players);
                    List<Method> removers = new ArrayList<>();
                    for (Method m : bar.getClass().getMethods()) {
                        if (m.getParameterCount() != 1 || m.getReturnType() != void.class) {
                            continue;
                        }
                        String n = m.getName().toLowerCase(Locale.ROOT);
                        if (!("m_6539_".equals(n) || "removeplayer".equals(n)
                                || n.contains("remove") || n.contains("discard")
                                || n.contains("kick") || n.contains("del"))) {
                            continue;
                        }
                        Class<?> pt = m.getParameterTypes()[0];
                        for (Object p : snapshot) {
                            if (p != null && pt.isInstance(p)) {
                                removers.add(m);
                                break;
                            }
                        }
                    }
                    for (Method m : removers) {
                        Class<?> pt = m.getParameterTypes()[0];
                        int cnt = 0;
                        for (Object p : snapshot) {
                            if (p == null || !pt.isInstance(p)) {
                                continue;
                            }
                            try {
                                m.setAccessible(true);
                                m.invoke(bar, p);
                                cnt++;
                            } catch (Throwable ignored) {
                            }
                        }
                        if (cnt > 0) {
                            ok = true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 【第32轮修100】服务端：无论前面尝试如何，都给"所有玩家"点名补发这条 bar 的移除包（最硬保证）
        if (serverSide) {
            sendBarRemovePacket(bar);
            ok = true;
        }
        return ok;
    }

    /** 【第32轮修100】给所有玩家补发一条 Boss 条的"移除包"（按 bar 的 UUID 点名）。 */
    private static void sendBarRemovePacket(Object bar) {
        try {
            MinecraftServer srv = ServerLifecycleHooks.getCurrentServer();
            if (srv == null) {
                return;
            }
            java.util.UUID id = barId(bar);
            if (id == null) {
                return;
            }
            ClientboundBossEventPacket pkt = ClientboundBossEventPacket.createRemovePacket(id);
            for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
                try {
                    sp.connection.send(pkt);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 按"形状"找 bar 的 id：无参 + 返回 UUID。 */
    private static java.util.UUID barId(Object bar) {
        try {
            for (Method m : bar.getClass().getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == java.util.UUID.class) {
                    m.setAccessible(true);
                    Object r = m.invoke(bar);
                    if (r instanceof java.util.UUID) {
                        return (java.util.UUID) r;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------------------------ ③ 同包静态容器手术

    private static int[] scrubStaticContainers(List<Object> targets) {
        Set<String> pkgs = new LinkedHashSet<>();
        ClassLoader cl = null;
        Class<?> anchor = null;
        for (Object o : targets) {
            Class<?> c = o.getClass();
            if (isFramework(c)) {
                continue;
            }
            if (cl == null) {
                cl = c.getClassLoader();
            }
            if (anchor == null) {
                anchor = c;
            }
            String n = c.getName();
            int i = n.lastIndexOf('.');
            if (i > 0) {
                pkgs.add(n.substring(0, i));
            }
            if (pkgs.size() >= 4) {
                break;
            }
        }
        if (pkgs.isEmpty() || anchor == null) {
            return new int[]{0, 0};
        }
        Set<Class<?>> classes = new LinkedHashSet<>();
        for (String pkg : pkgs) {
            // 【修1218】优先复用后台预索引已加载的类引用：主线程不再重扫 jar、不再 Class.forName。
            List<Class<?>> warmed = ModuleIndex.cachedClassesInPackage(anchor, pkg);
            if (warmed != null && !warmed.isEmpty()) {
                for (Class<?> c : warmed) {
                    if (TimeBudget.scopeExpired()) {
                        TimeBudget.trip("DeepCleanup.warm");
                        break;
                    }
                    if (c != null) {
                        classes.add(c);
                    }
                    if (classes.size() >= 400) {
                        break;
                    }
                }
                if (classes.size() >= 400) {
                    break;
                }
                continue;
            }
            // 【20261223-6】不再同步枚举 jar/类：实测隐藏类目标一次 listClasses 花 551ms（且同包类=0），
            //   而这里虽有 12ms 预算却是在枚举完成后才检查。统一只吃后台 ModuleIndex 预索引（上面 warmed 分支）；
            //   没预索引就跳过同包静态手术，由 KeepAliveSever 的同来源静态扫描补位（不阻塞 tick）。
            if (classes.size() >= 400) {
                break;
            }
        }
        int removedTotal = 0;
        for (Class<?> c : classes) {
            if (TimeBudget.scopeExpired()) {
                TimeBudget.trip("DeepCleanup.classes");
                break;
            }
            Field[] fs;
            try {
                fs = c.getDeclaredFields();
            } catch (Throwable ignored) {
                continue;
            }
            for (Field f : fs) {
                if (TimeBudget.scopeExpired()) {
                    TimeBudget.trip("DeepCleanup.fields");
                    break;
                }
                if (!Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> t = f.getType();
                boolean coll = Collection.class.isAssignableFrom(t);
                boolean map = Map.class.isAssignableFrom(t);
                if (!coll && !map) {
                    continue;
                }
                Object v;
                try {
                    f.setAccessible(true);
                    v = f.get(null);
                } catch (Throwable ignored) {
                    continue;
                }
                if (v == null) {
                    continue;
                }
                int removed;
                try {
                    removed = coll
                            ? removeTargetsFromCollection((Collection<?>) v, targets)
                            : removeTargetsFromMap((Map<?, ?>) v, targets);
                } catch (Throwable ignored) {
                    continue;
                }
                if (removed > 0) {
                    removedTotal += removed;
                    LOG.info("[TerminalBane] 深度清理：静态名单摘人 → {}#{} 移除 {} 项",
                            c.getName(), f.getName(), removed);
                }
            }
        }
        return new int[]{classes.size(), removedTotal};
    }

    /** 从 classloader / 代码源 / mods 目录里枚举某个包下的类名。 */
    private static List<String> listClasses(Class<?> anchor, ClassLoader cl, String pkg) {
        String cacheKey = pkg + "@" + (cl == null ? "sys" : Integer.toHexString(System.identityHashCode(cl)));
        List<String> cached = PKG_CACHE.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        List<String> out = new ArrayList<>();
        // ⓪ mods 目录直扫（Forge 的类加载器不保证能枚举包资源 —— 这条最稳）
        try {
            java.io.File dir = net.minecraftforge.fml.loading.FMLPaths.MODSDIR.get().toFile();
            java.io.File[] jars = dir.listFiles();
            if (jars != null) {
                String jpath = pkg.replace('.', '/') + "/";
                String anchorFile = jpath + anchor.getSimpleName() + ".class";
                for (java.io.File jf : jars) {
                    if (!jf.getName().endsWith(".jar")) {
                        continue;
                    }
                    try (JarFile jar = new JarFile(jf)) {
                        if (jar.getEntry(anchorFile) == null) {
                            continue;
                        }
                        Enumeration<JarEntry> en = jar.entries();
                        int cnt = 0;
                        while (en.hasMoreElements() && cnt++ < 20000) {
                            String name = en.nextElement().getName();
                            if (!name.startsWith(jpath) || !name.endsWith(".class")) {
                                continue;
                            }
                            String rest = name.substring(jpath.length());
                            if (rest.indexOf('/') >= 0) {
                                continue;
                            }
                            out.add(pkg + "." + rest.substring(0, rest.length() - 6));
                        }
                        break;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (!out.isEmpty()) {
            if (PKG_CACHE.size() < 64) {
                PKG_CACHE.put(cacheKey, out);
            }
            return out;
        }
        // ① 代码源（mod 的 jar / 目录）——次选
        try {
            java.security.CodeSource cs = anchor.getProtectionDomain() == null
                    ? null : anchor.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                // 【20261223-3】union:/…%23N!/ 不是 file: 协议，toURI() 直接抛 ⇒ 用统一解析
                java.io.File f = JarPaths.fileOf(cs.getLocation());
                if (f != null && f.isFile()) {
                    try (JarFile jf = new JarFile(f)) {
                        String jpath = pkg.replace('.', '/') + "/";
                        Enumeration<JarEntry> en = jf.entries();
                        int cnt = 0;
                        while (en.hasMoreElements() && cnt++ < 20000) {
                            String name = en.nextElement().getName();
                            if (!name.startsWith(jpath) || !name.endsWith(".class")) {
                                continue;
                            }
                            String rest = name.substring(jpath.length());
                            if (rest.indexOf('/') >= 0) {
                                continue;
                            }
                            out.add(pkg + "." + rest.substring(0, rest.length() - 6));
                        }
                    }
                } else if (f != null && f.isDirectory()) {
                    java.io.File dir = new java.io.File(f, pkg.replace('.', '/'));
                    java.io.File[] fs = dir.listFiles();
                    if (fs != null) {
                        for (java.io.File c : fs) {
                            String nm = c.getName();
                            if (nm.endsWith(".class")) {
                                out.add(pkg + "." + nm.substring(0, nm.length() - 6));
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (!out.isEmpty()) {
            return out;
        }
        // ② classloader 资源（旧路径）
        String path = pkg.replace('.', '/') + "/";
        try {
            Enumeration<URL> urls = cl != null ? cl.getResources(path) : ClassLoader.getSystemResources(path);
            int guard = 0;
            while (urls != null && urls.hasMoreElements() && guard++ < 32) {
                URL u = urls.nextElement();
                String proto = u.getProtocol();
                if ("jar".equals(proto)) {
                    try {
                        JarURLConnection con = (JarURLConnection) u.openConnection();
                        con.setUseCaches(false);
                        try (JarFile jf = con.getJarFile()) {
                            Enumeration<JarEntry> en = jf.entries();
                            int cnt = 0;
                            while (en.hasMoreElements() && cnt++ < 4000) {
                                String name = en.nextElement().getName();
                                if (!name.startsWith(path) || !name.endsWith(".class")) {
                                    continue;
                                }
                                String rest = name.substring(path.length());
                                if (rest.indexOf('/') >= 0) {
                                    continue;
                                }
                                out.add(pkg + "." + rest.substring(0, rest.length() - 6));
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                } else if ("file".equals(proto)) {
                    try {
                        java.io.File dir = new java.io.File(u.toURI());
                        java.io.File[] fs = dir.listFiles();
                        if (fs != null) {
                            for (java.io.File f : fs) {
                                String nm = f.getName();
                                if (nm.endsWith(".class")) {
                                    out.add(pkg + "." + nm.substring(0, nm.length() - 6));
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int removeTargetsFromCollection(Collection<?> c, List<Object> targets) {
        boolean hit = false;
        try {
            int guard = 0;
            outer:
            for (Object x : c) {
                if ((++guard & 63) == 0 && TimeBudget.scopeExpired()) {
                    TimeBudget.trip("DeepCleanup.collScan");
                    break;
                }
                for (Object t : targets) {
                    if (x == t) {
                        hit = true;
                        break outer;
                    }
                }
            }
        } catch (Throwable ignored) {
            return 0;
        }
        if (!hit) {
            return 0;
        }
        if (c instanceof ArrayList) {
            int n = scrubArrayList((ArrayList<?>) c, targets);
            if (n > 0) {
                return n;
            }
            // 反射路径失败：小表退化"粗摘"（整表清零，仅当表很小且确实装了目标）
            try {
                if (c.size() <= 8 && UnsafeKit.zeroListSize(c)) {
                    return 1;
                }
            } catch (Throwable ignored) {
            }
            return 0;
        }
        int removed = 0;
        // 【20261223-3】第三方/代理 Collection 不直接调 c.remove（会被覆写的 remove/iterator 拦截，
        //   13:13 局代理 List 曾因此死循环刷 56 万行）⇒ 统一走 ObjectIdentityPurge 的安全就地删；
        //   JDK 容器才保留原路径。
        boolean foreign = ObjectIdentityPurge.isProxyContainer(c)
                || !(c.getClass().getName().startsWith("java.") || c.getClass().getName().startsWith("it.unimi."));
        for (Object t : targets) {
            try {
                if (foreign) {
                    removed += ObjectIdentityPurge.removeIdentityInPlace(c, t);
                } else if (c.remove(t)) {
                    removed++;
                }
            } catch (Throwable ignored) {
            }
        }
        return removed;
    }

    /**
     * **底层元素手术**：直接改 {@code ArrayList} 的 elementData / size / modCount，
     * 绕开对手对 remove/clear 等方法的覆写门禁（它们的 ProtectedArrayList 就是靠覆写拦人）。
     * 保住其他元素、维持原顺序。
     */
    private static int scrubArrayList(ArrayList<?> list, List<Object> targets) {
        Object[] arr = null;
        int size = -1;
        Field edField = null;
        Field szField = null;
        try {
            edField = findField(ArrayList.class, "elementData");
            szField = findField(ArrayList.class, "size");
            if (edField == null || szField == null) {
                return 0;
            }
            edField.setAccessible(true);
            szField.setAccessible(true);
            arr = (Object[]) edField.get(list);
            size = szField.getInt(list);
        } catch (Throwable ignored) {
            return 0;
        }
        if (arr == null || size <= 0) {
            return 0;
        }
        Object[] nw = new Object[Math.max(arr.length, 10)];
        int n = 0;
        for (int i = 0; i < size && i < arr.length; i++) {
            if ((i & 255) == 0 && TimeBudget.scopeExpired()) {
                return 0;   // 预算到：不改这张表（保持原样，下次再来）
            }
            Object v = arr[i];
            boolean drop = false;
            for (Object t : targets) {
                if (v == t) {
                    drop = true;
                    break;
                }
            }
            if (!drop) {
                nw[n++] = v;
            }
        }
        if (n == size) {
            return 0;
        }
        // 【接手轮 · 复核 P2-13】★先改 size，再换数组★（原来顺序相反）：
        //   原顺序是"先 elementData=nw、再 size=n" —— 若第二步失败，就留下 `size` 仍是旧值、
        //   而数组尾部已换成 null 的**半残状态**（列表里冒出 null 元素，消费方 NPE）。
        //   反过来：先 size=n（失败 ⇒ 数组从未被换过，列表完好；成功 ⇒ 至少语义自洽），
        //   再换数组（失败 ⇒ size 已缩到 n，列表里是旧内容的前 n 项，**不会出现 null**）⇒ 任何一步失败都不产生坏状态。
        boolean sizeOk = false;
        try {
            szField.setInt(list, n);
            sizeOk = true;
        } catch (Throwable ignored) {
        }
        if (!sizeOk) {
            try {
                sizeOk = UnsafeKit.setIntField(list, szField, n);
            } catch (Throwable ignored) {
            }
        }
        if (!sizeOk) {
            return 0;   // 数组没动过 ⇒ 列表保持原样（安全）
        }
        boolean ok = false;
        try {
            edField.set(list, nw);
            ok = true;
        } catch (Throwable ignored) {
        }
        if (!ok) {
            try {
                ok = UnsafeKit.setObjectField(list, edField, nw);
            } catch (Throwable ignored) {
            }
        }
        if (!ok) {
            // size 已经缩到 n，但数组仍是旧的 ⇒ 列表内容是"旧数组前 n 项"（可能含已删项，但**绝无 null**）
            return 0;
        }
        try {
            Field mc = findField(ArrayList.class, "modCount");
            if (mc != null) {
                mc.setAccessible(true);
                mc.setInt(list, mc.getInt(list) + 1);
            }
        } catch (Throwable ignored) {
        }
        return size - n;
    }

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static int removeTargetsFromMap(Map<?, ?> map, List<Object> targets) {
        // 【20261223-4】不再对第三方静态 Map 调 map.remove(k)（上一轮只修了 Collection 半边）：
        //   统一走 ObjectIdentityPurge 安全就地删（代理先拆委托字段、guard+size 校验），计数只看 size 变化。
        if (map == null || targets == null || targets.isEmpty()) {
            return 0;
        }
        try {
            int before = map.size();
            ObjectIdentityPurge.removeEntriesIfInPlace(map,
                    (k, v) -> holdsAnyIdentity(targets, k) || holdsAnyIdentity(targets, v));
            return Math.max(0, before - map.size());
        } catch (Throwable t) {
            SilentWatch.note("DeepCleanup.removeTargetsFromMap", t);
            return 0;
        }
    }

    private static boolean holdsAnyIdentity(List<Object> targets, Object o) {
        if (o == null) {
            return false;
        }
        for (int i = 0; i < targets.size(); i++) {
            if (targets.get(i) == o) {
                return true;
            }
        }
        return false;
    }
}
