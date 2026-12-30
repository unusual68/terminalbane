package com.terminalbane.core;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【C-F 附近活体类型扫描 · 预览/勾选/确认】。
 *
 * <p><b>做什么</b>：{@link #scan(ServerPlayer)} 在服务端线程扫描场主周围
 * {@link BaneConfig#nearbyTypeScanRange} 格（钳制 16..256）的活体，按实体类型注册名分组计数
 * （最多 64 类，数量降序/名称升序；实体检查上限 1024），生成每个玩家一份内存预览
 * （上限 32 份，覆盖旧预览）。非原版类型默认勾选，原版类型默认不勾选、需要显式点选。</p>
 *
 * <p>预览确认分两条显式路径：</p>
 * <ul>
 *   <li>{@link #confirmField(ServerPlayer)}：写入本玩家的随身禁生场（{@link SpawnField#addTypes}）；</li>
 *   <li>{@link #confirmGlobal(ServerPlayer)}：逐个 {@link ExtinctionStore#markTypeKey(String, String)}
 *       （显式全局禁生；默认只在内存生效，extinctionPersist 开时才落盘）。</li>
 * </ul>
 *
 * <p><b>边界</b>：扫描跳过玩家、我方类、盟友、已移除/已死实体；不点名任何第三方，只用
 * MC 公开注册表查询（{@code BuiltInRegistries.ENTITY_TYPE}）与自有内存状态。
 * 一切入口 try/catch + {@link SilentWatch}；业务失败 fail-safe 并计数 + {@link GuardEvents#reportThrottled}。</p>
 */
public final class NearbyTypeField {

    /** 最多保留类型数（数量降序/名称升序截断）。 */
    public static final int MAX_TYPES = 64;
    /** 单次扫描检查的实体上限。 */
    public static final int MAX_SCAN_ENTITIES = 1024;
    /** 每个玩家一份预览，最多保留的玩家预览数。 */
    public static final int MAX_PREVIEWS = 32;
    private static final int MIN_SCAN_RANGE = 16;
    private static final int MAX_SCAN_RANGE = 256;

    /** 玩家 UUID → 当前预览（服务端扫描写入、界面线程读快照）。 */
    private static final Map<UUID, StoredPreview> PREVIEWS = new ConcurrentHashMap<UUID, StoredPreview>();

    private static final AtomicLong SCANS = new AtomicLong();
    private static final AtomicLong TOGGLES = new AtomicLong();
    private static final AtomicLong FIELD_CONFIRMS = new AtomicLong();
    private static final AtomicLong GLOBAL_CONFIRMS = new AtomicLong();
    private static final AtomicLong GLOBAL_ADDED = new AtomicLong();
    private static final AtomicLong FAILS = new AtomicLong();

    private NearbyTypeField() {
    }

    // ------------------------------------------------------------------ 对外数据对象

    /** 预览中的一行（不可变快照；selected 为当前勾选状态）。 */
    public static final class Row {
        public final String typeKey;
        public final String displayName;
        public final boolean vanilla;
        public final int count;
        public final boolean selected;

        Row(String typeKey, String displayName, boolean vanilla, int count, boolean selected) {
            this.typeKey = typeKey;
            this.displayName = displayName;
            this.vanilla = vanilla;
            this.count = count;
            this.selected = selected;
        }
    }

    /** 不可变预览快照（供界面渲染）。 */
    public static final class Preview {
        public final long scannedAtMs;
        public final int radius;
        public final String dimension;
        public final int scannedEntities;
        public final int totalTypes;
        public final List<Row> rows;
        public final int selectedCount;

        Preview(long scannedAtMs, int radius, String dimension, int scannedEntities, int totalTypes,
                List<Row> rows, int selectedCount) {
            this.scannedAtMs = scannedAtMs;
            this.radius = radius;
            this.dimension = dimension;
            this.scannedEntities = scannedEntities;
            this.totalTypes = totalTypes;
            this.rows = rows;
            this.selectedCount = selectedCount;
        }
    }

    /** 内部行（未带 selected）。 */
    static final class BaseRow {
        final String typeKey;
        final String displayName;
        final boolean vanilla;
        final int count;

        BaseRow(String typeKey, String displayName, boolean vanilla, int count) {
            this.typeKey = typeKey;
            this.displayName = displayName;
            this.vanilla = vanilla;
            this.count = count;
        }
    }

    /** 内部可变预览（选中集合并发安全，界面线程读快照）。 */
    static final class StoredPreview {
        final long scannedAtMs;
        final int radius;
        final String dimension;
        final int scannedEntities;
        final int totalTypes;
        final List<BaseRow> rows;
        final Set<String> selected;

        StoredPreview(long scannedAtMs, int radius, String dimension, int scannedEntities, int totalTypes,
                      List<BaseRow> rows, Set<String> selected) {
            this.scannedAtMs = scannedAtMs;
            this.radius = radius;
            this.dimension = dimension;
            this.scannedEntities = scannedEntities;
            this.totalTypes = totalTypes;
            this.rows = rows;
            this.selected = selected == null ? ConcurrentHashMap.newKeySet() : selected;
        }
    }

    // ------------------------------------------------------------------ 纯逻辑（可离线自测）

    /** 扫描半径钳制（配置默认 128，允许 16..256）。 */
    static int clampScanRange(int value) {
        return Math.max(MIN_SCAN_RANGE, Math.min(MAX_SCAN_RANGE, value));
    }

    /** 默认选中策略：非原版默认勾选，原版默认不勾选（需显式点选）。 */
    static boolean defaultSelected(boolean vanilla) {
        return !vanilla;
    }

    /** 扫描目标过滤纯判据：玩家 / 我方类 / 盟友 / 已移除 / 已死 一律跳过。 */
    static boolean keepScanTarget(boolean isPlayer, boolean selfClass, boolean ally, boolean removed, boolean dead) {
        return !isPlayer && !selfClass && !ally && !removed && !dead;
    }

    /** 类型 key 是否原版命名空间（{@code minecraft:*}）。 */
    static boolean isVanillaKey(String typeKey) {
        try {
            if (typeKey == null) {
                return false;
            }
            String k = typeKey.trim().toLowerCase(Locale.ROOT);
            int i = k.indexOf(':');
            return i > 0 && "minecraft".equals(k.substring(0, i));
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.isVanillaKey", t);
            return false;
        }
    }

    /**
     * 纯排行：归一化合并计数 → 过滤非法 key → 按数量降序、类型名升序 → 截断 {@link #MAX_TYPES}。
     * 返回不可变列表。
     */
    static List<BaseRow> buildRows(Map<String, Integer> rawCounts, Map<String, String> displayNames) {
        try {
            Map<String, Integer> merged = new HashMap<String, Integer>();
            if (rawCounts != null) {
                for (Map.Entry<String, Integer> en : rawCounts.entrySet()) {
                    String k = SpawnField.normalizeTypeKey(en.getKey());
                    Integer c = en.getValue();
                    if (k == null || c == null || c.intValue() <= 0) {
                        continue;
                    }
                    Integer prev = merged.get(k);
                    merged.put(k, prev == null ? c : Integer.valueOf(prev.intValue() + c.intValue()));
                }
            }
            List<BaseRow> rows = new ArrayList<BaseRow>();
            for (Map.Entry<String, Integer> en : merged.entrySet()) {
                String key = en.getKey();
                String name = displayNames == null ? null : displayNames.get(key);
                if (name == null || name.trim().isEmpty()) {
                    name = key;
                }
                rows.add(new BaseRow(key, cleanName(name), isVanillaKey(key), en.getValue().intValue()));
            }
            rows.sort(new Comparator<BaseRow>() {
                @Override
                public int compare(BaseRow a, BaseRow b) {
                    int c = Integer.compare(b.count, a.count);
                    return c != 0 ? c : a.typeKey.compareTo(b.typeKey);
                }
            });
            if (rows.size() > MAX_TYPES) {
                rows = new ArrayList<BaseRow>(rows.subList(0, MAX_TYPES));
            }
            return Collections.unmodifiableList(rows);
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.buildRows", t);
            return Collections.emptyList();
        }
    }

    /** 纯切换：仅当 key 在当前预览行内才允许切换；返回切换后的选中状态。 */
    static boolean toggleIn(StoredPreview preview, String rawKey) {
        try {
            if (preview == null) {
                return false;
            }
            String key = SpawnField.normalizeTypeKey(rawKey);
            if (key == null) {
                return false;
            }
            boolean present = false;
            for (BaseRow r : preview.rows) {
                if (r.typeKey.equals(key)) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                return false;
            }
            synchronized (preview.selected) {
                if (preview.selected.contains(key)) {
                    preview.selected.remove(key);
                    return false;
                }
                preview.selected.add(key);
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.toggleIn", t);
            return false;
        }
    }

    /** 纯快照：内部预览 → 不可变快照。 */
    static Preview snapshot(StoredPreview sp) {
        try {
            if (sp == null) {
                return null;
            }
            List<Row> rows = new ArrayList<Row>(sp.rows.size());
            int selectedCount = 0;
            for (BaseRow r : sp.rows) {
                boolean sel = sp.selected.contains(r.typeKey);
                if (sel) {
                    selectedCount++;
                }
                rows.add(new Row(r.typeKey, r.displayName, r.vanilla, r.count, sel));
            }
            return new Preview(sp.scannedAtMs, sp.radius, sp.dimension, sp.scannedEntities, sp.totalTypes,
                    Collections.unmodifiableList(rows), selectedCount);
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.snapshot", t);
            return null;
        }
    }

    private static String cleanName(String name) {
        try {
            if (name == null) {
                return "";
            }
            String s = name.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
            if (s.length() > 48) {
                s = s.substring(0, 48);
            }
            return s;
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.cleanName", t);
            return "";
        }
    }

    // ------------------------------------------------------------------ 扫描 / 预览 / 勾选

    /**
     * 服务端线程扫描玩家附近活体类型并生成预览（覆盖该玩家旧预览；总预览数上限 32，超限淘汰最旧）。
     *
     * @return 不可变预览快照；玩家无效/非服务端线程/扫描异常返回 null
     */
    public static Preview scan(ServerPlayer player) {
        try {
            if (player == null) {
                return null;
            }
            if (!onServerThread(player)) {
                FAILS.incrementAndGet();
                GuardEvents.reportThrottled("nearbyScan.notServer",
                        "[C-F 附近扫描] 拒绝扫描：不在服务端线程或玩家无效");
                return null;
            }
            final int radius = clampScanRange(BaneConfig.nearbyTypeScanRange);
            final int[] examined = {0};
            final int[] failed = {0};
            List<LivingEntity> targets;
            try {
                targets = player.level().getEntitiesOfClass(LivingEntity.class,
                        player.getBoundingBox().inflate(radius),
                        e -> {
                            try {
                                if (e == null || examined[0] >= MAX_SCAN_ENTITIES) {
                                    return false;
                                }
                                examined[0]++;
                                boolean self = ClassOrigin.isSelfClass(e.getClass());
                                boolean ally = AllyMods.isAllyEntity(e);
                                boolean removed = e.isRemoved();
                                boolean dead = e.isDeadOrDying() || e.getHealth() <= 0.0F;
                                return keepScanTarget(e instanceof Player, self, ally, removed, dead);
                            } catch (Throwable t) {
                                failed[0]++;
                                SilentWatch.note("NearbyTypeField.scanFilter", t);
                                return false;
                            }
                        });
            } catch (Throwable t) {
                FAILS.incrementAndGet();
                SilentWatch.note("NearbyTypeField.scanQuery", t);
                GuardEvents.reportThrottled("nearbyScan.queryFail",
                        "[C-F 附近扫描] 附近实体查询失败（已放弃本次扫描）");
                return null;
            }
            Map<String, Integer> counts = new HashMap<String, Integer>();
            Map<String, String> names = new HashMap<String, String>();
            int skipped = failed[0];
            if (targets != null) {
                for (LivingEntity e : targets) {
                    try {
                        ResourceLocation rl = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
                        if (rl == null) {
                            skipped++;
                            continue;
                        }
                        String key = SpawnField.normalizeTypeKey(rl.toString());
                        if (key == null) {
                            skipped++;
                            continue;
                        }
                        Integer prev = counts.get(key);
                        counts.put(key, prev == null ? Integer.valueOf(1) : Integer.valueOf(prev.intValue() + 1));
                        if (!names.containsKey(key)) {
                            String disp = null;
                            try {
                                disp = e.getType().getDescription().getString();
                            } catch (Throwable ignored) {
                                SilentWatch.count("NearbyTypeField.scanName");
                            }
                            names.put(key, disp == null ? key : disp);
                        }
                    } catch (Throwable t) {
                        skipped++;
                        SilentWatch.note("NearbyTypeField.scanCount", t);
                    }
                }
            }
            List<BaseRow> rows = buildRows(counts, names);
            Set<String> selected = ConcurrentHashMap.newKeySet();
            for (BaseRow r : rows) {
                if (defaultSelected(r.vanilla)) {
                    selected.add(r.typeKey);
                }
            }
            String dim = dimKey(player);
            StoredPreview sp = new StoredPreview(System.currentTimeMillis(), radius,
                    dim == null ? "?" : dim, examined[0], counts.size(), rows, selected);
            putPreview(player.getUUID(), sp);
            SCANS.incrementAndGet();
            GuardEvents.reportThrottled("nearbyScan",
                    "[C-F 附近扫描] 半径 " + radius + "｜检查实体 " + examined[0]
                            + "｜发现类型 " + counts.size() + "（显示 " + rows.size() + "）"
                            + "｜默认勾选 " + selected.size() + (skipped > 0 ? "｜跳过 " + skipped : ""));
            return snapshot(sp);
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            SilentWatch.note("NearbyTypeField.scan", t);
            return null;
        }
    }

    /** 返回该玩家当前预览的不可变快照（无预览返回 null）。 */
    public static Preview preview(UUID player) {
        try {
            if (player == null) {
                return null;
            }
            StoredPreview sp = PREVIEWS.get(player);
            return sp == null ? null : snapshot(sp);
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.preview", t);
            return null;
        }
    }

    /**
     * 切换该玩家预览中某类型的勾选状态（仅当该类型在当前预览行内）。
     * 由界面通过服务端线程回调调用。
     *
     * @return 切换后的选中状态（类型不存在/非法/预览不存在时返回 false）
     */
    public static boolean toggle(UUID player, String typeKey) {
        try {
            if (player == null) {
                return false;
            }
            StoredPreview sp = PREVIEWS.get(player);
            if (sp == null) {
                FAILS.incrementAndGet();
                GuardEvents.reportThrottled("nearbyToggle.miss",
                        "[C-F 附近扫描] 切换失败：该玩家没有扫描预览（请先扫描）");
                return false;
            }
            String key = SpawnField.normalizeTypeKey(typeKey);
            boolean present = false;
            if (key != null) {
                for (BaseRow r : sp.rows) {
                    if (r.typeKey.equals(key)) {
                        present = true;
                        break;
                    }
                }
            }
            if (!present) {
                FAILS.incrementAndGet();
                GuardEvents.reportThrottled("nearbyToggle.miss",
                        "[C-F 附近扫描] 切换失败：类型不在当前预览内");
                return false;
            }
            boolean now = toggleIn(sp, key);
            TOGGLES.incrementAndGet();
            return now;
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.toggle", t);
            return false;
        }
    }

    /** 当前已勾选的类型 key（排序后不可变列表；无预览返回空列表）。 */
    public static List<String> selectedKeys(UUID player) {
        try {
            if (player == null) {
                return Collections.emptyList();
            }
            StoredPreview sp = PREVIEWS.get(player);
            if (sp == null) {
                return Collections.emptyList();
            }
            List<String> out;
            synchronized (sp.selected) {
                out = new ArrayList<String>(sp.selected);
            }
            Collections.sort(out);
            return Collections.unmodifiableList(out);
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.selectedKeys", t);
            return Collections.emptyList();
        }
    }

    /** 清除该玩家预览。@return 是否确实清掉了一份预览 */
    public static boolean clearPreview(UUID player) {
        try {
            if (player == null) {
                return false;
            }
            return PREVIEWS.remove(player) != null;
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.clearPreview", t);
            return false;
        }
    }

    /** 清空全部预览（自测/重置用）。 */
    public static int clearAllPreviews() {
        try {
            int n = PREVIEWS.size();
            PREVIEWS.clear();
            return n;
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.clearAllPreviews", t);
            return 0;
        }
    }

    // ------------------------------------------------------------------ 确认

    /**
     * 服务端：把当前勾选类型写入该玩家的随身禁生场（{@link SpawnField#addTypes}）。
     *
     * @return 新增到随身场的类型数；无勾选返回 0；失败（玩家无效/非服务端线程/异常）返回 -1
     */
    public static int confirmField(ServerPlayer player) {
        try {
            if (player == null || !onServerThread(player)) {
                FAILS.incrementAndGet();
                GuardEvents.reportThrottled("nearbyField.fail",
                        "[C-F 附近扫描] 确认随身场失败：不在服务端线程或玩家无效");
                return -1;
            }
            List<String> keys = selectedKeys(player.getUUID());
            if (keys.isEmpty()) {
                GuardEvents.reportThrottled("nearbyField.empty",
                        "[C-F 附近扫描] 确认随身场：未勾选任何类型（原版类型需手动勾选）");
                return 0;
            }
            int added = SpawnField.addTypes(player, keys);
            FIELD_CONFIRMS.incrementAndGet();
            GuardEvents.reportThrottled("nearbyField.confirm",
                    "[C-F 附近扫描] 已确认随身禁生场：勾选 " + keys.size() + " 类，新增 " + added
                            + " 类｜" + SpawnField.line());
            return added;
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            SilentWatch.note("NearbyTypeField.confirmField", t);
            return -1;
        }
    }

    /**
     * 服务端：把当前勾选类型逐个写入显式全局禁生（{@link ExtinctionStore#markTypeKey}），
     * 原因固定 {@code 附近扫描确认}。默认只在内存生效；extinctionPersist 开时才落盘。
     *
     * @return 本次新增的全局禁生类型数；无勾选返回 0；失败返回 -1
     */
    public static int confirmGlobal(ServerPlayer player) {
        try {
            if (player == null || !onServerThread(player)) {
                FAILS.incrementAndGet();
                GuardEvents.reportThrottled("nearbyGlobal.fail",
                        "[C-F 附近扫描] 确认全局禁生失败：不在服务端线程或玩家无效");
                return -1;
            }
            List<String> keys = selectedKeys(player.getUUID());
            if (keys.isEmpty()) {
                GuardEvents.reportThrottled("nearbyGlobal.empty",
                        "[C-F 附近扫描] 确认全局禁生：未勾选任何类型（原版类型需手动勾选）");
                return 0;
            }
            int added = 0;
            for (String key : keys) {
                if (ExtinctionStore.markTypeKey(key, "附近扫描确认")) {
                    added++;
                }
            }
            GLOBAL_CONFIRMS.incrementAndGet();
            GLOBAL_ADDED.addAndGet(added);
            GuardEvents.reportThrottled("nearbyGlobal.confirm",
                    "[C-F 附近扫描] 已确认显式全局禁生：勾选 " + keys.size() + " 类，新增 " + added
                            + " 类（" + (BaneConfig.extinctionPersist ? "落盘" : "仅内存") + "）");
            return added;
        } catch (Throwable t) {
            FAILS.incrementAndGet();
            SilentWatch.note("NearbyTypeField.confirmGlobal", t);
            return -1;
        }
    }

    /** 摘要行：预览数/扫描/切换/确认场/确认全局/失败计数。 */
    public static String line() {
        try {
            return "附近扫描=预览" + PREVIEWS.size() + "/扫描" + SCANS.get()
                    + "/切换" + TOGGLES.get()
                    + "/确认场" + FIELD_CONFIRMS.get()
                    + "/确认全局" + GLOBAL_CONFIRMS.get()
                    + "/全局新增" + GLOBAL_ADDED.get()
                    + "/失败" + FAILS.get();
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.line", t);
            return "附近扫描=?";
        }
    }

    /** 清空全部预览与计数（自测/重置用）。 */
    public static void reset() {
        try {
            PREVIEWS.clear();
            SCANS.set(0L);
            TOGGLES.set(0L);
            FIELD_CONFIRMS.set(0L);
            GLOBAL_CONFIRMS.set(0L);
            GLOBAL_ADDED.set(0L);
            FAILS.set(0L);
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.reset", t);
        }
    }

    // ------------------------------------------------------------------ 内部

    private static boolean onServerThread(ServerPlayer player) {
        try {
            if (player == null || !(player.level() instanceof ServerLevel)) {
                return false;
            }
            MinecraftServer srv = player.getServer();
            return srv != null && srv.isSameThread();
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.onServerThread", t);
            return false;
        }
    }

    private static String dimKey(ServerPlayer player) {
        try {
            if (player == null || player.level() == null) {
                return null;
            }
            ResourceLocation rl = player.level().dimension().location();
            return rl == null ? null : rl.toString();
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.dimKey", t);
            return null;
        }
    }

    private static void putPreview(UUID playerId, StoredPreview sp) {
        try {
            if (playerId == null || sp == null) {
                return;
            }
            synchronized (PREVIEWS) {
                if (!PREVIEWS.containsKey(playerId) && PREVIEWS.size() >= MAX_PREVIEWS) {
                    UUID oldest = null;
                    long oldestAt = Long.MAX_VALUE;
                    for (Map.Entry<UUID, StoredPreview> en : PREVIEWS.entrySet()) {
                        long at = en.getValue().scannedAtMs;
                        if (at < oldestAt) {
                            oldestAt = at;
                            oldest = en.getKey();
                        }
                    }
                    if (oldest != null) {
                        PREVIEWS.remove(oldest);
                    }
                }
                PREVIEWS.put(playerId, sp);
            }
        } catch (Throwable t) {
            SilentWatch.note("NearbyTypeField.putPreview", t);
        }
    }
}
