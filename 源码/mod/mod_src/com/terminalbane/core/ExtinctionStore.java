package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【v56 · 修1133 · 参考通用 ExtinctionSavedData】持久化灭绝名单。
 *
 * <p><b>对手原理</b>：对手用 {@code ExtinctionSavedData}（Minecraft SavedData）把
 * "禁止某实体类型生成 / 禁止某玩家加入" 落盘持久化——重启后仍然生效，重生/ rejooin 都被拒。
 *
 * <p><b>我方实现</b>：不直接依赖 SavedData API（跨端/签名风险），改为与 {@link HardBan} 同款的
 * 轻量文件落盘（Android FCL 环境已验证可用），存两类：
 * <ul>
 *   <li>{@code TYPES}：实体类型的 ResourceLocation 字符串（如 {@code minecraft:zombie}）⇒ 禁止再生成；</li>
 *   <li>{@code PLAYERS}：玩家 UUID ⇒ 拒绝加入（仅当被显式标记，默认不启用）。</li>
 * </ul>
 * 文件：{@code <user.dir>/config/terminalbane-extinction.txt}，每行 {@code TAB} 分隔。
 *
 * <p><b>纪律</b>：
 * <ul>
 *   <li>默认关闭（{@link BaneConfig#extinctionPersist}=false）——持久化灭绝是重手，误判代价高，
 *       与 HardBan 的"10 分钟自动解封"不同，这里需用户显式开启才落盘；</li>
 *   <li>开关打开后，只有"经处决链确认击杀"的目标才会被标记（由 BaneCore 调用 {@link #markType(Entity, String)}）；</li>
 *   <li>玩家加入拒绝需二次开关确认，且不写玩家名字只写 UUID；</li>
 *   <li>提供 {@link #clear()} 供 APK「清黑名单」兜底；整段 try/catch，落盘失败仍内存生效。</li>
 * </ul>
 */
public final class ExtinctionStore {

    private static final Set<String> TYPES = ConcurrentHashMap.newKeySet();
    /**
     * 【C-F 附近扫描】显式全局禁生类型（手动确认）：独立于 extinctionPersist 的内存集合，
     * {@link #isExtinct(Entity)} / {@link #isExtinctQuiet(Entity)} 始终检查，不受 extinctionPersist 关闭影响。
     * extinctionPersist 开启时同时写入原 TYPES 并落盘；{@link #clear()} 一并清空。
     */
    private static final Set<String> MANUAL_TYPES = ConcurrentHashMap.newKeySet();
    /** 显式禁生入口被拒绝的非法 key 次数（空/自有命名空间/玩家/含空白）。 */
    private static final AtomicLong MANUAL_INVALID = new AtomicLong();
    /** 【20261222 · 建议 7.5】服务端同步来的灭绝类型镜像（只存内存，即使本地 extinctionPersist=false 也生效）。 */
    private static final Set<String> REMOTE_TYPES = ConcurrentHashMap.newKeySet();
    /** 【20261222 · P1-5】类/命名空间/包级灭绝（默认不自动启用，只由显式调用标记）。 */
    private static final Set<String> CLASSES = ConcurrentHashMap.newKeySet();
    private static final Set<String> NAMESPACES = ConcurrentHashMap.newKeySet();
    private static final Set<String> PACKAGES = ConcurrentHashMap.newKeySet();
    private static final Set<String> REMOTE_CLASSES = ConcurrentHashMap.newKeySet();
    /**
     * 【20261222 · P0-2】自愈类灭绝：与 extinctionPersist 独立、始终生效（内存），
     * 24h TTL，落盘到独立文件 {@code config/terminalbane-selfheal.txt}；{@link #clear()}（/tbk unban）清空。
     * 只由 {@link NeutralizeSession} 在确认自愈收容成功时写入，普通击杀不会进来。
     */
    private static final Map<String, Long> SELF_CLASSES = new ConcurrentHashMap<String, Long>();
    private static final long SELFHEAL_TTL_MS = 24L * 60L * 60L * 1000L;
    private static volatile boolean selfLoaded = false;
    private static final Set<String> REMOTE_NAMESPACES = ConcurrentHashMap.newKeySet();
    private static final Set<String> REMOTE_PACKAGES = ConcurrentHashMap.newKeySet();
    private static final Set<java.util.UUID> PLAYERS = new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Boolean>().keySet();
    private static final AtomicLong MARKED = new AtomicLong();
    private static final AtomicLong BLOCKED = new AtomicLong();
    private static volatile boolean loaded = false;

    private ExtinctionStore() {
    }

    private static String file() {
        try {
            return System.getProperty("user.dir", ".") + "/config/terminalbane-extinction.txt";
        } catch (Throwable t) {
            return "./config/terminalbane-extinction.txt";
        }
    }

    /** 标记一个实体"类型灭绝"：落盘 + 内存。仅当总开关打开。 */
    public static void markType(Entity e, String why) {
        if (e == null || !BaneConfig.extinctionPersist) {
            return;
        }
        try {
            if (BaneCore.isRealPlayer(e) || ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) {
                return;
            }
            String key = typeKey(e);
            if (key == null || !TYPES.add(key)) {
                return;
            }
            MARKED.incrementAndGet();
            append("TYPE", key, why);
            GuardEvents.reportThrottled("extinction:" + key,
                    "[修1133 灭绝] 类型 " + key + " 已落盘灭绝｜" + (why == null ? "-" : why));
        } catch (Throwable t) {
            SilentWatch.note("ExtinctionStore.markType", t);
        }
    }

    /**
     * 【C-F 附近扫描】显式全局禁生入口：按实体类型 key（如 {@code minecraft:zombie}）加入。
     *
     * <p>与 {@link #markType(Entity, String)} 的区别：不要求 extinctionPersist；成功加入独立
     * {@code MANUAL_TYPES} 内存集合，{@link #isExtinct(Entity)} 始终命中；extinctionPersist 开启时
     * 同时加入原 TYPES 并 append("TYPE",...) 落盘。只由玩家显式确认（附近扫描预览 → 确认全局禁生）调用。</p>
     *
     * <p>校验：非空、去除首尾空白并转小写；拒绝含空白/控制字符、terminalbane 命名空间、玩家类型。
     * 整个方法 try/catch；失败 fail-safe 返回 false 并计数+限流日志。</p>
     *
     * @return true 表示本次确实新增（内存或落盘任一新增）；false 表示已存在或非法 key
     */
    public static boolean markTypeKey(String typeKey, String why) {
        try {
            String key = normalizeManualTypeKey(typeKey);
            if (key == null) {
                long n = MANUAL_INVALID.incrementAndGet();
                GuardEvents.reportThrottled("extinction.manual.invalid",
                        "[C-F 显式禁生] 拒绝非法类型 key（第 " + n + " 次）");
                return false;
            }
            boolean added = MANUAL_TYPES.add(key);
            if (BaneConfig.extinctionPersist) {
                loadOnce();
                if (TYPES.add(key)) {
                    append("TYPE", key, why);
                    added = true;
                }
            }
            if (added) {
                MARKED.incrementAndGet();
                GuardEvents.reportThrottled("extinctionManual:" + key,
                        "[C-F 显式禁生] 类型 " + key + " 已加入全局禁生"
                                + (BaneConfig.extinctionPersist ? "（内存+落盘）" : "（仅内存，extinctionPersist 关）")
                                + "｜" + (why == null ? "-" : why));
            }
            return added;
        } catch (Throwable t) {
            SilentWatch.note("ExtinctionStore.markTypeKey", t);
            return false;
        }
    }

    /** 【C-F】显式禁生 key 归一化+校验：空/含空白/自有命名空间/玩家 ⇒ null。 */
    private static String normalizeManualTypeKey(String typeKey) {
        try {
            if (typeKey == null) {
                return null;
            }
            String k = typeKey.trim().toLowerCase(Locale.ROOT);
            if (k.isEmpty() || k.length() > 192) {
                return null;
            }
            for (int i = 0; i < k.length(); i++) {
                char c = k.charAt(i);
                if (c <= ' ' || c == 127) {
                    return null;
                }
            }
            if (k.startsWith("terminalbane:") || "terminalbane".equals(k)) {
                return null;
            }
            if ("player".equals(k) || k.endsWith(":player")) {
                return null;
            }
            return k;
        } catch (Throwable t) {
            SilentWatch.note("ExtinctionStore.normalizeManualTypeKey", t);
            return null;
        }
    }

    /** 【C-F】当前显式禁生（内存）类型数量（供摘要/自测）。 */
    public static int manualTypeCount() {
        return MANUAL_TYPES.size();
    }

    /** 【20261222 · P1-5】按类灭绝（类名白名单）。仅显式调用，自动跳过原版/我方/盟友。 */
    public static void markClass(Entity e, String why) {
        if (e == null || !BaneConfig.extinctionPersist) return;
        try {
            if (BaneCore.isRealPlayer(e) || ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) return;
            String k = e.getClass().getName();
            if (k == null || k.startsWith("net.minecraft.") || k.startsWith("com.terminalbane.")) return;
            if (CLASSES.add(k)) {
                MARKED.incrementAndGet();
                append("CLASS", k, why);
            }
        } catch (Throwable t) { SilentWatch.note("ExtinctionStore.markClass", t); }
    }

    /**
     * 【20261222 · P0-2】自愈类灭绝：不依赖 {@code extinctionPersist}，始终内存生效 + 独立文件落盘（24h TTL）。
     * 由 {@link NeutralizeSession#mark} 在自愈收容成功时调用；普通击杀不会调用。
     */
    public static void markSelfHealClass(Entity e, String why) {
        try {
            if (e == null) {
                return;
            }
            if (BaneCore.isRealPlayer(e) || ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) {
                return;
            }
            markSelfHealClass(e.getClass().getName(), why);
        } catch (Throwable t) {
            SilentWatch.note("ExtinctionStore.markSelfHealClass", t);
        }
    }

    /** 按类名版本（回挂再中和路径没有实体实例时用；仍拒绝原版/我方类名）。 */
    public static void markSelfHealClass(String k, String why) {
        try {
            if (k == null || k.isEmpty() || k.startsWith("net.minecraft.") || k.startsWith("com.terminalbane.")) {
                return;
            }
            loadSelfHealOnce();
            long now = System.currentTimeMillis();
            long exp = now + SELFHEAL_TTL_MS;
            Long prev = SELF_CLASSES.put(k, Long.valueOf(exp));
            if (prev == null || prev.longValue() < now) {
                MARKED.incrementAndGet();
                appendSelfHeal("CLASS", k, exp, why);
                GuardEvents.reportThrottled("selfhealExt:" + k,
                        "[P0-2 自愈灭绝] 类 " + k + " 已记入自愈类灭绝（24h；/tbk unban 可清）｜"
                                + (why == null ? "-" : why));
            }
            if (BaneConfig.extinctionPersist && CLASSES.add(k)) {
                append("CLASS", k, (why == null ? "-" : why) + "（自愈）");
            }
        } catch (Throwable t) {
            SilentWatch.note("ExtinctionStore.markSelfHealClass", t);
        }
    }

    private static boolean selfLive(String cls) {
        if (cls == null) {
            return false;
        }
        Long exp = SELF_CLASSES.get(cls);
        if (exp == null) {
            return false;
        }
        if (exp.longValue() <= System.currentTimeMillis()) {
            SELF_CLASSES.remove(cls, exp);
            return false;
        }
        return true;
    }

    private static String selfHealFile() {
        try {
            return System.getProperty("user.dir", ".") + "/config/terminalbane-selfheal.txt";
        } catch (Throwable t) {
            return "./config/terminalbane-selfheal.txt";
        }
    }

    private static void appendSelfHeal(String kind, String key, long exp, String why) {
        try {
            java.io.File f = new java.io.File(selfHealFile());
            java.io.File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
                w.write(kind + "\t" + key + "\t" + exp + "\t" + (why == null ? "-" : why) + "\n");
            }
        } catch (Throwable t) {
            SilentWatch.count("ExtinctionStore#appendSelfHeal", t);
        }
    }

    private static void loadSelfHealOnce() {
        if (selfLoaded) {
            return;
        }
        selfLoaded = true;
        try {
            java.io.File f = new java.io.File(selfHealFile());
            if (!f.isFile()) {
                return;
            }
            long now = System.currentTimeMillis();
            for (String ln : java.nio.file.Files.readAllLines(f.toPath())) {
                if (ln == null || ln.isEmpty()) {
                    continue;
                }
                String[] parts = ln.split("\t");
                if (parts.length < 3 || !"CLASS".equals(parts[0].trim())) {
                    continue;
                }
                try {
                    long exp = Long.parseLong(parts[2].trim());
                    if (exp > now) {
                        SELF_CLASSES.put(parts[1].trim(), Long.valueOf(exp));
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【20261222 · P1-5】按命名空间灭绝（如某模组全部实体）。原版/我方命名空间拒绝加入。 */
    public static void markNamespace(Entity e, String why) {
        if (e == null || !BaneConfig.extinctionPersist) return;
        try {
            if (BaneCore.isRealPlayer(e) || ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) return;
            String ns = namespaceOf(e);
            if (ns == null || ns.isEmpty() || "minecraft".equals(ns) || "terminalbane".equals(ns)) return;
            if (NAMESPACES.add(ns)) {
                MARKED.incrementAndGet();
                append("NAMESPACE", ns, why);
            }
        } catch (Throwable t) { SilentWatch.note("ExtinctionStore.markNamespace", t); }
    }

    /** 【20261222 · P1-5】按 Java 包灭绝（第三方模组包）。原版/我方包拒绝加入。 */
    public static void markPackage(Entity e, String why) {
        if (e == null || !BaneConfig.extinctionPersist) return;
        try {
            if (BaneCore.isRealPlayer(e) || ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) return;
            String pkg = packageOf(e);
            if (pkg == null || pkg.isEmpty() || pkg.startsWith("net.minecraft") || pkg.startsWith("com.terminalbane")) return;
            if (PACKAGES.add(pkg)) {
                MARKED.incrementAndGet();
                append("PACKAGE", pkg, why);
            }
        } catch (Throwable t) { SilentWatch.note("ExtinctionStore.markPackage", t); }
    }

    private static String namespaceOf(Entity e) {
        try {
            String k = typeKey(e);
            if (k == null) return null;
            int i = k.indexOf(':');
            return i > 0 ? k.substring(0, i) : k;
        } catch (Throwable ignored) { return null; }
    }

    private static String packageOf(Entity e) {
        try {
            Package p = e.getClass().getPackage();
            return p == null ? null : p.getName();
        } catch (Throwable ignored) { return null; }
    }

    /** 标记一个玩家 UUID 拒绝加入（需显式调用，默认处决链不调用）。 */
    public static void markPlayer(java.util.UUID id, String why) {
        if (id == null || !BaneConfig.extinctionPersist) {
            return;
        }
        try {
            if (!PLAYERS.add(id)) {
                return;
            }
            MARKED.incrementAndGet();
            append("PLAYER", id.toString(), why);
        } catch (Throwable t) {
            SilentWatch.note("ExtinctionStore.markPlayer", t);
        }
    }

    /** 某实体是否已灭绝（按类型）。 */
    public static boolean isExtinct(Entity e) {
        if (e == null) {
            return false;
        }
        loadSelfHealOnce();
        boolean local = BaneConfig.extinctionPersist;
        if (local) {
            loadOnce();
        }
        try {
            if (matchesExtinct(e, local)) {
                BLOCKED.incrementAndGet();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 是否存在任何灭绝类型（本地开关关闭但收到服务端镜像时也算有）。 */
    public static boolean hasAnyType() {
        loadSelfHealOnce();
        if (!MANUAL_TYPES.isEmpty() || !REMOTE_TYPES.isEmpty() || !REMOTE_CLASSES.isEmpty()
                || !REMOTE_NAMESPACES.isEmpty() || !REMOTE_PACKAGES.isEmpty()) {
            return true;
        }
        if (!SELF_CLASSES.isEmpty()) {
            for (String k : new java.util.ArrayList<String>(SELF_CLASSES.keySet())) {
                if (selfLive(k)) {
                    return true;
                }
            }
        }
        if (!BaneConfig.extinctionPersist) {
            return false;
        }
        loadOnce();
        return !TYPES.isEmpty() || !CLASSES.isEmpty() || !NAMESPACES.isEmpty() || !PACKAGES.isEmpty();
    }

    /** 只读查询（不累加 BLOCKED 计数），供渲染/读面过滤热路径使用。 */
    public static boolean isExtinctQuiet(Entity e) {
        if (e == null) {
            return false;
        }
        loadSelfHealOnce();
        boolean local = BaneConfig.extinctionPersist;
        if (local) {
            loadOnce();
        }
        try {
            return matchesExtinct(e, local);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 某 UUID 是否被拒绝加入。 */
    public static boolean isPlayerBanned(java.util.UUID id) {
        if (id == null || !BaneConfig.extinctionPersist) {
            return false;
        }
        loadOnce();
        boolean hit = PLAYERS.contains(id);
        if (hit) {
            BLOCKED.incrementAndGet();
        }
        return hit;
    }

    /** 【20261222 · P1-5】统一匹配：类型/类/命名空间/包（远端镜像 + 本地持久）。 */
    private static boolean matchesExtinct(Entity e, boolean local) {
        try {
            String key = typeKey(e);
            String cls = e.getClass().getName();
            String pkg = packageOf(e);
            String ns = namespaceOf(e);
            if (key != null && (MANUAL_TYPES.contains(key) || REMOTE_TYPES.contains(key)
                    || (local && TYPES.contains(key)))) return true;
            if (cls != null && (REMOTE_CLASSES.contains(cls) || (local && CLASSES.contains(cls)) || selfLive(cls))) return true;
            if (ns != null && (REMOTE_NAMESPACES.contains(ns) || (local && NAMESPACES.contains(ns)))) return true;
            if (pkg != null && (REMOTE_PACKAGES.contains(pkg) || (local && PACKAGES.contains(pkg)))) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String typeKey(Entity e) {
        try {
            var rl = net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(e.getType());
            return rl == null ? null : rl.toString().toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            try {
                return e.getType().toString().toLowerCase(Locale.ROOT);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static void append(String kind, String key, String why) {
        try {
            java.io.File f = new java.io.File(file());
            java.io.File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
                w.write(kind + "\t" + key + "\t" + (why == null ? "-" : why) + "\n");
            }
        } catch (Throwable t) {
            SilentWatch.count("ExtinctionStore#append", t);
        }
    }

    private static void loadOnce() {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            java.io.File f = new java.io.File(file());
            if (!f.isFile()) {
                return;
            }
            for (String ln : java.nio.file.Files.readAllLines(f.toPath())) {
                if (ln == null || ln.isEmpty()) {
                    continue;
                }
                String[] parts = ln.split("\t");
                if (parts.length < 2) {
                    continue;
                }
                try {
                    String kind = parts[0].trim();
                    if ("TYPE".equals(kind)) {
                        TYPES.add(parts[1].trim().toLowerCase(Locale.ROOT));
                    } else if ("CLASS".equals(kind)) {
                        CLASSES.add(parts[1].trim());
                    } else if ("NAMESPACE".equals(kind)) {
                        NAMESPACES.add(parts[1].trim().toLowerCase(Locale.ROOT));
                    } else if ("PACKAGE".equals(kind)) {
                        PACKAGES.add(parts[1].trim());
                    } else if ("PLAYER".equals(kind)) {
                        PLAYERS.add(java.util.UUID.fromString(parts[1].trim()));
                    }
                } catch (Throwable ignored) {
                    /* 坏行跳过 */
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【20261222 · 建议 7.5】服务端生成可同步类型集合（本地持久 + 远端镜像）。 */
    public static java.util.List<String> snapshotTypes() {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            loadSelfHealOnce();
            for (String k : new java.util.ArrayList<String>(SELF_CLASSES.keySet())) {
                if (selfLive(k)) {
                    out.add("class:" + k);
                }
            }
            for (String x : MANUAL_TYPES) {
                if (!out.contains(x)) out.add(x);
            }
            if (BaneConfig.extinctionPersist) {
                loadOnce();
                for (String x : TYPES) {
                    if (!MANUAL_TYPES.contains(x)) out.add(x);
                }
                for (String x : CLASSES) out.add("class:" + x);
                for (String x : NAMESPACES) out.add("ns:" + x);
                for (String x : PACKAGES) out.add("pkg:" + x);
            }
            out.addAll(REMOTE_TYPES);
            for (String x : REMOTE_CLASSES) out.add("class:" + x);
            for (String x : REMOTE_NAMESPACES) out.add("ns:" + x);
            for (String x : REMOTE_PACKAGES) out.add("pkg:" + x);
        } catch (Throwable t) {
            SilentWatch.note("ExtinctionStore.snapshotTypes", t);
        }
        return out;
    }

    /** 【20261222 · 建议 7.5】客户端应用服务端全量类型快照（只存内存）。 */
    public static void applyRemoteTypes(java.util.Collection<String> types) {
        try {
            REMOTE_TYPES.clear();
            REMOTE_CLASSES.clear();
            REMOTE_NAMESPACES.clear();
            REMOTE_PACKAGES.clear();
            if (types != null) {
                for (String t : types) {
                    if (t == null) continue;
                    String s = t.trim();
                    if (s.isEmpty()) continue;
                    if (s.startsWith("class:")) {
                        if (s.length() > 6) REMOTE_CLASSES.add(s.substring(6));
                    } else if (s.startsWith("ns:")) {
                        if (s.length() > 3) REMOTE_NAMESPACES.add(s.substring(3).toLowerCase(Locale.ROOT));
                    } else if (s.startsWith("pkg:")) {
                        if (s.length() > 4) REMOTE_PACKAGES.add(s.substring(4));
                    } else {
                        REMOTE_TYPES.add(s.toLowerCase(Locale.ROOT));
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ExtinctionStore.applyRemoteTypes", t);
        }
    }

    public static void clearRemote() {
        try {
            REMOTE_TYPES.clear();
            REMOTE_CLASSES.clear();
            REMOTE_NAMESPACES.clear();
            REMOTE_PACKAGES.clear();
        } catch (Throwable ignored) {
        }
    }

    public static int remoteCount() {
        return REMOTE_TYPES.size() + REMOTE_CLASSES.size() + REMOTE_NAMESPACES.size() + REMOTE_PACKAGES.size();
    }

    /** 清空灭绝名单（APK 清黑名单兜底）。@return 清掉的条数 */
    public static int clear() {
        loadSelfHealOnce();
        int n = TYPES.size() + MANUAL_TYPES.size() + PLAYERS.size() + REMOTE_TYPES.size()
                + CLASSES.size() + NAMESPACES.size() + PACKAGES.size()
                + REMOTE_CLASSES.size() + REMOTE_NAMESPACES.size() + REMOTE_PACKAGES.size()
                + SELF_CLASSES.size();
        try {
            SELF_CLASSES.clear();
            try {
                new java.io.File(selfHealFile()).delete();
            } catch (Throwable ignored) {
            }
            TYPES.clear();
            MANUAL_TYPES.clear();
            REMOTE_TYPES.clear();
            CLASSES.clear();
            NAMESPACES.clear();
            PACKAGES.clear();
            REMOTE_CLASSES.clear();
            REMOTE_NAMESPACES.clear();
            REMOTE_PACKAGES.clear();
            PLAYERS.clear();
            new java.io.File(file()).delete();
        } catch (Throwable ignored) {
        }
        if (n > 0) {
            GuardEvents.reportThrottled("extinctionClear",
                    "[修1133 清灭绝] 已清 " + n + " 条");
        }
        return n;
    }

    public static String line() {
        loadSelfHealOnce();
        loadOnce();
        int sh = 0;
        for (String k : new java.util.ArrayList<String>(SELF_CLASSES.keySet())) {
            if (selfLive(k)) {
                sh++;
            }
        }
        return "灭绝=类型" + TYPES.size() + "/手动" + MANUAL_TYPES.size() + "/类" + CLASSES.size()
                + "/自愈类" + sh
                + "/命名空间" + NAMESPACES.size() + "/包" + PACKAGES.size()
                + "/玩家" + PLAYERS.size()
                + "/标" + MARKED.get() + "/拦" + BLOCKED.get()
                + "/远端" + remoteCount()
                + (BaneConfig.extinctionPersist ? "" : "(关)");
    }
}
