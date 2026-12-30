package com.terminalbane.core;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.LevelResource;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【C-F 附近活体类型扫描 · 随身禁生场】服务端内存状态 + 可选按存档持久化。
 *
 * <p><b>做什么</b>：给每个玩家维护一个「随身场」——场主当前维度 + 当前坐标 + 半径 + 一组实体类型 key。
 * 只在场主在线且同维度时生效：</p>
 * <ul>
 *   <li>{@link #reject(Entity)}：实体加入世界前命中（同维、距离 ≤ 场半径、类型 ∈ 场类型）⇒ 拒绝加入；</li>
 *   <li>{@link #isSuppressed(Entity)}：已存在活体每 tick 命中同判据 ⇒ 冻结 tick；</li>
 *   <li>{@link #tickServer(MinecraftServer)}：由 GuardTicker 每 tick 调用，跟随在线玩家坐标、清理离线/换维场，
 *       并在 {@link BaneConfig#nearbyTypeBanPersist} 开启时按存档读写场文件。</li>
 * </ul>
 *
 * <p><b>边界</b>：永远跳过玩家、我方类（{@link ClassOrigin#isSelfClass(Class)}）、盟友
 * （{@link AllyMods#isAllyEntity(Entity)}）、已移除/已死实体；拒绝加入额外跳过掉落物/经验球。
 * {@link BaneConfig#spawnFieldGuard} 关闭时效果不生效，但内存/持久化数据继续维护。
 * 本类只使用 MC/Forge 公开 API 与自有状态（UUID/维度/坐标/类型 key），不点名任何第三方。</p>
 *
 * <p><b>持久化</b>：文件 {@code <user.dir>/config/terminalbane-spawnfield-<hash>.txt}，hash 取世界根目录
 * 规范化路径的 SHA-256 前 16 位十六进制；每行 {@code playerUuid TAB dim TAB typeCsv}（类型已排序）。
 * 存档载入的场先进入 {@code PENDING} 等待场主上线并确认同维后才激活，避免离线期间按旧坐标误拦。</p>
 *
 * <p>所有入口 try/catch + {@link SilentWatch} 留痕，业务失败 fail-safe 且计数 + {@link GuardEvents#reportThrottled}。</p>
 */
public final class SpawnField {

    /** 最多保存/生效的玩家场数量。 */
    public static final int MAX_FIELDS = 32;
    /** 单个场最多覆盖的类型数。 */
    public static final int MAX_TYPES = 256;
    private static final int MIN_RADIUS = 8;
    private static final int MAX_RADIUS = 256;
    private static final int MAX_KEY_LENGTH = 192;

    /** 在线生效的随身场（热路径只看这里）。 */
    private static final Map<UUID, Field> FIELDS = new ConcurrentHashMap<UUID, Field>();
    /** 从存档载入、等待场主上线并同维激活的场（不参与拒入/冻结）。 */
    private static final Map<UUID, Field> PENDING = new ConcurrentHashMap<UUID, Field>();

    private static final AtomicLong ADDED_TYPES = new AtomicLong();
    private static final AtomicLong FIELD_UPDATES = new AtomicLong();
    private static final AtomicLong REJECTED = new AtomicLong();
    private static final AtomicLong SUPPRESSED = new AtomicLong();
    private static final AtomicLong DROPS = new AtomicLong();
    private static final AtomicLong EVICTED = new AtomicLong();
    private static final AtomicLong CLEARS = new AtomicLong();
    private static final AtomicLong INVALID = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();
    private static final AtomicLong IO_FAIL = new AtomicLong();

    /** 当前已加载的存档路径键（仅持久化开启时非空）。 */
    private static volatile String loadedWorldKey;
    /** 内存场与磁盘不一致（待下次 tick 落盘）。 */
    private static volatile boolean dirty;

    private SpawnField() {
    }

    // ------------------------------------------------------------------ 数据对象

    /** 一个玩家的随身场。坐标/半径/维度在 tick 中跟随在线场主更新。 */
    public static final class Field {
        private final UUID playerUuid;
        private volatile String dim;
        private volatile double x;
        private volatile double y;
        private volatile double z;
        private volatile int radius;
        private final Set<String> types = ConcurrentHashMap.newKeySet();
        private final long armedAt;

        Field(UUID playerUuid, String dim, double x, double y, double z, int radius, long armedAt,
              Collection<String> types) {
            this.playerUuid = playerUuid;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.radius = clampRadius(radius);
            this.armedAt = armedAt;
            if (types != null) {
                for (String raw : types) {
                    String k = normalizeTypeKey(raw);
                    if (k != null) {
                        this.types.add(k);
                    }
                    if (this.types.size() >= MAX_TYPES) {
                        break;
                    }
                }
            }
        }

        public UUID playerUuid() {
            return playerUuid;
        }

        public String dim() {
            return dim;
        }

        public double x() {
            return x;
        }

        public double y() {
            return y;
        }

        public double z() {
            return z;
        }

        public int radius() {
            return radius;
        }

        public Set<String> types() {
            return Collections.unmodifiableSet(types);
        }

        public int typeCount() {
            return types.size();
        }

        public long armedAt() {
            return armedAt;
        }

        @Override
        public String toString() {
            return "Field{" + playerUuid + "@" + dim + "," + (int) x + "," + (int) y + "," + (int) z
                    + " r=" + radius + " types=" + types.size() + "}";
        }
    }

    // ------------------------------------------------------------------ 纯逻辑（可离线自测）

    /**
     * 实体类型 key 归一化+校验：去首尾空白、转小写；拒绝空、超长、含空白/控制字符、
     * 自有命名空间（{@code terminalbane:*}）与玩家类型（{@code *:player}）。
     */
    static String normalizeTypeKey(String raw) {
        try {
            if (raw == null) {
                return null;
            }
            String k = raw.trim().toLowerCase(Locale.ROOT);
            if (k.isEmpty() || k.length() > MAX_KEY_LENGTH) {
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
            SilentWatch.note("SpawnField.normalizeTypeKey", t);
            return null;
        }
    }

    static String normalizeDim(String raw) {
        try {
            if (raw == null) {
                return null;
            }
            String d = raw.trim();
            if (d.isEmpty() || d.length() > 256) {
                return null;
            }
            for (int i = 0; i < d.length(); i++) {
                char c = d.charAt(i);
                if (c <= ' ' || c == 127) {
                    return null;
                }
            }
            return d;
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.normalizeDim", t);
            return null;
        }
    }

    /** 场半径钳制（默认配置 128，允许 8..256）。 */
    static int clampRadius(int value) {
        return Math.max(MIN_RADIUS, Math.min(MAX_RADIUS, value));
    }

    /** 纯匹配：同维度 + 类型命中 + 三维距离 ≤ 半径。 */
    static boolean hits(String entityTypeKey, String entityDim,
                        double ex, double ey, double ez,
                        String fieldDim, double fx, double fy, double fz,
                        int radius, Set<String> types) {
        try {
            if (entityTypeKey == null || entityDim == null || fieldDim == null || types == null) {
                return false;
            }
            if (!entityDim.equals(fieldDim) || !types.contains(entityTypeKey)) {
                return false;
            }
            double r = Math.max(0, radius);
            double dx = ex - fx;
            double dy = ey - fy;
            double dz = ez - fz;
            return dx * dx + dy * dy + dz * dz <= r * r;
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.hits", t);
            return false;
        }
    }

    /** 换维判据：存档/活跃场的维度与玩家当前维度不同 ⇒ 清理。 */
    static boolean shouldDropForDim(String fieldDim, String playerDim) {
        return fieldDim == null || playerDim == null || !fieldDim.equals(playerDim);
    }

    /** 活跃场保留判据：场主在线且同维度才保留/跟随；离线或换维 ⇒ 清理。 */
    static boolean shouldKeepField(boolean ownerOnline, String fieldDim, String playerDim) {
        return ownerOnline && !shouldDropForDim(fieldDim, playerDim);
    }

    /** 持久化行编码：{@code playerUuid TAB dim TAB typeCsv}；非法/空类型返回 null。 */
    static String encodeFieldLine(UUID playerUuid, String dim, Collection<String> types) {
        try {
            if (playerUuid == null) {
                return null;
            }
            String d = normalizeDim(dim);
            if (d == null) {
                return null;
            }
            TreeSet<String> sorted = new TreeSet<String>();
            if (types != null) {
                for (String raw : types) {
                    String k = normalizeTypeKey(raw);
                    if (k != null) {
                        sorted.add(k);
                    }
                    if (sorted.size() >= MAX_TYPES) {
                        break;
                    }
                }
            }
            if (sorted.isEmpty()) {
                return null;
            }
            return playerUuid.toString() + "\t" + d + "\t" + String.join(",", sorted);
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.encodeFieldLine", t);
            return null;
        }
    }

    /** 持久化行解析（坏行返回 null，不抛异常）。 */
    static Field parseFieldLine(String line, int fallbackRadius) {
        try {
            if (line == null) {
                return null;
            }
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) {
                return null;
            }
            String[] parts = s.split("\t", -1);
            if (parts.length < 3) {
                return null;
            }
            UUID id;
            try {
                id = UUID.fromString(parts[0].trim());
            } catch (Throwable badUuid) {
                SilentWatch.count("SpawnField.parseFieldLine.badUuid", badUuid);
                return null;
            }
            String dim = normalizeDim(parts[1]);
            if (dim == null) {
                return null;
            }
            String csv = parts[2].trim();
            if (csv.isEmpty()) {
                return null;
            }
            LinkedHashSet<String> types = new LinkedHashSet<String>();
            for (String raw : csv.split(",", -1)) {
                String k = normalizeTypeKey(raw);
                if (k != null) {
                    types.add(k);
                }
                if (types.size() >= MAX_TYPES) {
                    break;
                }
            }
            if (types.isEmpty()) {
                return null;
            }
            return new Field(id, dim, 0.0D, 0.0D, 0.0D, clampRadius(fallbackRadius),
                    TrustedClock.monoMillis(), types);
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.parseFieldLine", t);
            return null;
        }
    }

    /** 世界路径键 → 场文件名（SHA-256 前 16 位十六进制；失败回退 hashCode）。 */
    static String fileNameFor(String worldKey) {
        String hash;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((worldKey == null ? "" : worldKey).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8 && i < digest.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            hash = sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.fileNameFor.hash", t);
            hash = Integer.toHexString(String.valueOf(worldKey).hashCode());
        }
        return "terminalbane-spawnfield-" + hash + ".txt";
    }

    // ------------------------------------------------------------------ 场维护 API

    /**
     * 服务端：为玩家创建/更新随身场（位置=当前坐标、维度=当前维度、半径=钳制配置、类型并集）。
     * 最多 {@link #MAX_FIELDS} 个玩家场，超限淘汰最旧场。
     *
     * @return 本次新增的类型数（已存在/非法 key 不计；失败返回 0）
     */
    public static int addTypes(ServerPlayer player, Collection<String> typeKeys) {
        try {
            if (player == null || typeKeys == null) {
                return 0;
            }
            if (!onServerThread(player)) {
                INVALID.incrementAndGet();
                GuardEvents.reportThrottled("spawnfield.add.notServer",
                        "[C-F 随身禁生场] 拒绝写入：不在服务端线程或玩家无效");
                return 0;
            }
            LinkedHashSet<String> incoming = new LinkedHashSet<String>();
            int invalid = 0;
            for (String raw : typeKeys) {
                String k = normalizeTypeKey(raw);
                if (k == null) {
                    invalid++;
                    continue;
                }
                incoming.add(k);
                if (incoming.size() >= MAX_TYPES) {
                    break;
                }
            }
            if (invalid > 0) {
                long n = INVALID.addAndGet(invalid);
                GuardEvents.reportThrottled("spawnfield.invalid",
                        "[C-F 随身禁生场] 忽略非法类型 key " + invalid + " 个（累计 " + n + "）");
            }
            if (incoming.isEmpty()) {
                return 0;
            }
            MinecraftServer server = null;
            try {
                server = player.getServer();
            } catch (Throwable t) {
                SilentWatch.note("SpawnField.addTypes.server", t);
            }
            if (BaneConfig.nearbyTypeBanPersist && server != null) {
                ensureWorld(server);
            }
            String dim = dimKey(player);
            if (dim == null) {
                INVALID.incrementAndGet();
                GuardEvents.reportThrottled("spawnfield.add.noDim", "[C-F 随身禁生场] 取不到玩家维度，已放弃写入");
                return 0;
            }
            double x = player.getX();
            double y = player.getY();
            double z = player.getZ();
            int radius = clampRadius(BaneConfig.spawnFieldRadius);
            UUID id = player.getUUID();
            Field field = FIELDS.get(id);
            if (field == null) {
                Field pending = PENDING.remove(id);
                if (pending != null) {
                    field = pending;
                    field.dim = dim;
                    field.x = x;
                    field.y = y;
                    field.z = z;
                    field.radius = radius;
                    FIELDS.put(id, field);
                } else {
                    ensureRoomForNewField(id);
                    // 先建空类型集，再由下面的并集循环统一计数（否则新建场的类型会被重复计为 0 新增）。
                    field = new Field(id, dim, x, y, z, radius, TrustedClock.monoMillis(),
                            java.util.Collections.<String>emptyList());
                    FIELDS.put(id, field);
                }
            } else {
                field.dim = dim;
                field.x = x;
                field.y = y;
                field.z = z;
                field.radius = radius;
            }
            int added = 0;
            for (String k : incoming) {
                if (field.types.size() >= MAX_TYPES) {
                    break;
                }
                if (field.types.add(k)) {
                    added++;
                }
            }
            FIELD_UPDATES.incrementAndGet();
            ADDED_TYPES.addAndGet(added);
            dirty = true;
            if (BaneConfig.nearbyTypeBanPersist && loadedWorldKey != null) {
                if (saveForWorld(loadedWorldKey)) {
                    dirty = false;
                }
            }
            GuardEvents.reportThrottled("spawnfield.add",
                    "[C-F 随身禁生场] 玩家 " + shortId(id) + " 随身场更新：新增 " + added + " 类｜" + line());
            return added;
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.addTypes", t);
            return 0;
        }
    }

    /** 清除某玩家的场（活跃或待上线）；持久化开启时落盘。@return 是否确实清掉了场 */
    public static boolean clear(UUID player) {
        try {
            if (player == null) {
                return false;
            }
            Field active = FIELDS.remove(player);
            Field pending = PENDING.remove(player);
            if (active == null && pending == null) {
                MISSES.incrementAndGet();
                GuardEvents.reportThrottled("spawnfield.clear.miss",
                        "[C-F 随身禁生场] 清除请求：该玩家没有随身场");
                return false;
            }
            CLEARS.incrementAndGet();
            dirty = true;
            if (BaneConfig.nearbyTypeBanPersist && loadedWorldKey != null) {
                if (saveForWorld(loadedWorldKey)) {
                    dirty = false;
                }
            }
            GuardEvents.reportThrottled("spawnfield.clear",
                    "[C-F 随身禁生场] 已清除玩家 " + shortId(player) + " 的随身场｜" + line());
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.clear", t);
            return false;
        }
    }

    /** 清除全部随身场；持久化开启时把空状态落盘。@return 清掉的场数 */
    public static int clearAll() {
        try {
            int n = FIELDS.size() + PENDING.size();
            FIELDS.clear();
            PENDING.clear();
            CLEARS.incrementAndGet();
            dirty = true;
            if (BaneConfig.nearbyTypeBanPersist && loadedWorldKey != null) {
                if (saveForWorld(loadedWorldKey)) {
                    dirty = false;
                }
            }
            GuardEvents.reportThrottled("spawnfield.clearAll",
                    "[C-F 随身禁生场] 已清除全部随身场（" + n + " 个）");
            return n;
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.clearAll", t);
            return 0;
        }
    }

    /**
     * 服务端每 tick（GuardTicker 调用）：维护随身场。
     * <ol>
     *   <li>持久化开启时按当前世界路径加载/切换场文件（换世界先保存旧世界再加载新存档）；</li>
     *   <li>存档载入的待上线场：在线且同维 → 激活并跟随；在线但异维 → 丢弃；离线 → 留待上线；</li>
     *   <li>活跃场：离线 → 移除；在线但换维 → 移除；在线同维 → 更新坐标与半径；</li>
     *   <li>空场 O(1) 早退；有变更且持久化开启时落盘。</li>
     * </ol>
     * 开关关闭时效果不生效，但这里仍维护内存数据与离线/换维清理。
     */
    public static void tickServer(MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            if (!server.isSameThread()) {
                SilentWatch.count("SpawnField.tickServer.notServerThread");
                return;
            }
            boolean persist = BaneConfig.nearbyTypeBanPersist;
            if (persist) {
                String worldKey = worldKeyOf(server);
                if (worldKey != null) {
                    String prev = loadedWorldKey;
                    if (prev == null) {
                        loadForWorld(worldKey);
                        loadedWorldKey = worldKey;
                        if (!FIELDS.isEmpty()) {
                            dirty = true;   // 首次开启落盘：把本局已建的内存场也写进当前存档文件
                        }
                    } else if (!prev.equals(worldKey)) {
                        saveForWorld(prev);
                        FIELDS.clear();
                        PENDING.clear();
                        dirty = false;
                        loadForWorld(worldKey);
                        loadedWorldKey = worldKey;
                        GuardEvents.reportThrottled("spawnfield.world",
                                "[C-F 随身禁生场] 切换存档：已切换场文件并载入待上线场");
                    }
                }
            } else {
                loadedWorldKey = null;
                dirty = false;
            }
            boolean persistOn = persist && loadedWorldKey != null;
            if (FIELDS.isEmpty() && PENDING.isEmpty() && !(persistOn && dirty)) {
                return;
            }
            List<ServerPlayer> players = null;
            try {
                if (server.getPlayerList() != null) {
                    players = server.getPlayerList().getPlayers();
                }
            } catch (Throwable t) {
                SilentWatch.note("SpawnField.tickServer.players", t);
            }
            if (players == null) {
                players = Collections.emptyList();
            }
            Map<UUID, ServerPlayer> online = new HashMap<UUID, ServerPlayer>();
            for (ServerPlayer p : players) {
                if (p != null) {
                    online.put(p.getUUID(), p);
                }
            }
            boolean changed = false;
            // 1) 存档载入的待上线场：上线且同维才激活
            for (Field pending : new ArrayList<Field>(PENDING.values())) {
                UUID id = pending.playerUuid;
                ServerPlayer p = online.get(id);
                if (p == null) {
                    continue;
                }
                String pDim = dimKey(p);
                if (shouldDropForDim(pending.dim, pDim)) {
                    PENDING.remove(id);
                    DROPS.incrementAndGet();
                    changed = true;
                    GuardEvents.reportThrottled("spawnfield.pending.dropDim",
                            "[C-F 随身禁生场] 玩家 " + shortId(id) + " 上线维度变化：丢弃存档中的场");
                    continue;
                }
                PENDING.remove(id);
                pending.dim = pDim;
                pending.x = p.getX();
                pending.y = p.getY();
                pending.z = p.getZ();
                pending.radius = clampRadius(BaneConfig.spawnFieldRadius);
                FIELDS.put(id, pending);
                changed = true;
                GuardEvents.reportThrottled("spawnfield.activate",
                        "[C-F 随身禁生场] 玩家 " + shortId(id) + " 上线：按存档恢复场（"
                                + pending.types.size() + " 类）");
            }
            // 2) 活跃场：离线/换维清理，在线同维跟随
            for (Field field : new ArrayList<Field>(FIELDS.values())) {
                UUID id = field.playerUuid;
                ServerPlayer p = online.get(id);
                if (p == null) {
                    FIELDS.remove(id);
                    DROPS.incrementAndGet();
                    changed = true;
                    GuardEvents.reportThrottled("spawnfield.offline",
                            "[C-F 随身禁生场] 玩家 " + shortId(id) + " 离线：移除随身场");
                    continue;
                }
                String pDim = dimKey(p);
                if (shouldDropForDim(field.dim, pDim)) {
                    FIELDS.remove(id);
                    DROPS.incrementAndGet();
                    changed = true;
                    GuardEvents.reportThrottled("spawnfield.dropDim",
                            "[C-F 随身禁生场] 玩家 " + shortId(id) + " 换维：移除随身场");
                    continue;
                }
                field.x = p.getX();
                field.y = p.getY();
                field.z = p.getZ();
                field.radius = clampRadius(BaneConfig.spawnFieldRadius);
            }
            if (changed) {
                dirty = true;
            }
            if (persistOn && dirty) {
                if (saveForWorld(loadedWorldKey)) {
                    dirty = false;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.tickServer", t);
        }
    }

    /** 热路径快速判空：没有任何活跃随身场时直接返回 false。 */
    public static boolean any() {
        return !FIELDS.isEmpty();
    }

    /**
     * 实体加入前判据（服务端、开关开、场非空）：跳过玩家/我方/盟友/掉落物/经验球/已移除/已死；
     * 同维度 + 距离 ≤ 场半径 + 类型命中 ⇒ true（计数 + 节流日志）。
     */
    public static boolean reject(Entity e) {
        if (FIELDS.isEmpty() || !BaneConfig.spawnFieldGuard) {
            return false;
        }
        try {
            if (e == null || e instanceof Player) {
                return false;
            }
            if (e instanceof ItemEntity || e instanceof ExperienceOrb) {
                return false;
            }
            if (e.isRemoved()) {
                return false;
            }
            if (e instanceof LivingEntity living
                    && (living.isDeadOrDying() || living.getHealth() <= 0.0F)) {
                return false;
            }
            if (!(e.level() instanceof ServerLevel)) {
                return false;
            }
            if (ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) {
                return false;
            }
            if (!hitAnyField(e)) {
                return false;
            }
            long n = REJECTED.incrementAndGet();
            GuardEvents.reportThrottled("spawnfield.reject",
                    "[C-F 随身禁生场] 拒绝加入：类型=" + typeKeyOf(e) + "｜累计拦截=" + n
                            + "｜活跃场=" + FIELDS.size());
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.reject", t);
            return false;
        }
    }

    /**
     * tick 冻结判据（活体、非玩家、非我方/盟友、未 removed、同维度/距离/类型命中）。
     * 热路径第一步 fields.isEmpty()；服务端 + 开关开才生效。
     */
    public static boolean isSuppressed(Entity e) {
        if (FIELDS.isEmpty() || !BaneConfig.spawnFieldGuard) {
            return false;
        }
        try {
            if (e == null || e instanceof Player) {
                return false;
            }
            if (!(e instanceof LivingEntity living)) {
                return false;
            }
            if (e.isRemoved() || living.isDeadOrDying() || living.getHealth() <= 0.0F) {
                return false;
            }
            if (!(e.level() instanceof ServerLevel)) {
                return false;
            }
            if (ClassOrigin.isSelfClass(e.getClass()) || AllyMods.isAllyEntity(e)) {
                return false;
            }
            if (!hitAnyField(e)) {
                return false;
            }
            long n = SUPPRESSED.incrementAndGet();
            GuardEvents.reportThrottled("spawnfield.suppress",
                    "[C-F 随身禁生场] 冻结 tick：类型=" + typeKeyOf(e) + "｜累计冻结=" + n
                            + "｜活跃场=" + FIELDS.size());
            return true;
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.isSuppressed", t);
            return false;
        }
    }

    /** 状态摘要：场数 / 覆盖类型 / 拦截 / 冻结计数（+ 待上线/更新/清理/淘汰/非法/IO失败）。 */
    public static String line() {
        try {
            Set<String> covered = new LinkedHashSet<String>();
            for (Field f : FIELDS.values()) {
                covered.addAll(f.types);
            }
            return "随身禁生场=场" + FIELDS.size()
                    + (PENDING.isEmpty() ? "" : "/待上线" + PENDING.size())
                    + "/覆盖类型" + covered.size()
                    + "/拦截" + REJECTED.get()
                    + "/冻结" + SUPPRESSED.get()
                    + "/更新" + FIELD_UPDATES.get()
                    + "/清理" + DROPS.get()
                    + "/淘汰" + EVICTED.get()
                    + "/未命中" + MISSES.get()
                    + "/非法" + INVALID.get()
                    + "/IO失败" + IO_FAIL.get()
                    + (BaneConfig.spawnFieldGuard ? "" : "(关)");
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.line", t);
            return "随身禁生场=?";
        }
    }

    /** 清空内存场与计数（不删存档文件、不落盘）。供自测/会话重置。 */
    public static void reset() {
        try {
            FIELDS.clear();
            PENDING.clear();
            loadedWorldKey = null;
            dirty = false;
            ADDED_TYPES.set(0L);
            FIELD_UPDATES.set(0L);
            REJECTED.set(0L);
            SUPPRESSED.set(0L);
            DROPS.set(0L);
            EVICTED.set(0L);
            CLEARS.set(0L);
            INVALID.set(0L);
            MISSES.set(0L);
            IO_FAIL.set(0L);
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.reset", t);
        }
    }

    /** 活跃场数量（只读）。 */
    public static int fieldCount() {
        return FIELDS.size();
    }

    /** 待上线（存档载入）场数量（只读）。 */
    public static int pendingCount() {
        return PENDING.size();
    }

    // ------------------------------------------------------------------ 内部：匹配/线程/世界/持久化

    private static boolean onServerThread(ServerPlayer player) {
        try {
            if (player == null || !(player.level() instanceof ServerLevel)) {
                return false;
            }
            MinecraftServer srv = player.getServer();
            return srv != null && srv.isSameThread();
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.onServerThread", t);
            return false;
        }
    }

    private static String dimKey(Entity e) {
        try {
            if (e == null || e.level() == null) {
                return null;
            }
            ResourceLocation rl = e.level().dimension().location();
            return rl == null ? null : rl.toString();
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.dimKey", t);
            return null;
        }
    }

    private static String typeKeyOf(Entity e) {
        try {
            if (e == null) {
                return null;
            }
            ResourceLocation rl = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
            return rl == null ? null : rl.toString().toLowerCase(Locale.ROOT);
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.typeKeyOf", t);
            return null;
        }
    }

    private static boolean hitAnyField(Entity e) {
        String dim = dimKey(e);
        if (dim == null) {
            return false;
        }
        String key = typeKeyOf(e);
        if (key == null) {
            return false;
        }
        double ex = e.getX();
        double ey = e.getY();
        double ez = e.getZ();
        for (Field f : FIELDS.values()) {
            if (hits(key, dim, ex, ey, ez, f.dim, f.x, f.y, f.z, f.radius, f.types)) {
                return true;
            }
        }
        return false;
    }

    private static void ensureRoomForNewField(UUID incoming) {
        try {
            while (FIELDS.size() + PENDING.size() >= MAX_FIELDS) {
                UUID oldest = null;
                long oldestAt = Long.MAX_VALUE;
                boolean active = false;
                for (Field f : FIELDS.values()) {
                    if (incoming != null && incoming.equals(f.playerUuid)) {
                        continue;
                    }
                    if (f.armedAt < oldestAt) {
                        oldestAt = f.armedAt;
                        oldest = f.playerUuid;
                        active = true;
                    }
                }
                for (Field f : PENDING.values()) {
                    if (incoming != null && incoming.equals(f.playerUuid)) {
                        continue;
                    }
                    if (f.armedAt < oldestAt) {
                        oldestAt = f.armedAt;
                        oldest = f.playerUuid;
                        active = false;
                    }
                }
                if (oldest == null) {
                    break;
                }
                if (active) {
                    FIELDS.remove(oldest);
                } else {
                    PENDING.remove(oldest);
                }
                EVICTED.incrementAndGet();
                DROPS.incrementAndGet();
                GuardEvents.reportThrottled("spawnfield.evict",
                        "[C-F 随身禁生场] 达到上限 " + MAX_FIELDS + " 个玩家场：淘汰最旧场 "
                                + shortId(oldest));
            }
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.ensureRoomForNewField", t);
        }
    }

    private static String worldKeyOf(MinecraftServer server) {
        try {
            if (server == null) {
                return null;
            }
            java.nio.file.Path root = server.getWorldPath(LevelResource.ROOT);
            return root == null ? null : root.toAbsolutePath().normalize().toString();
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.worldKeyOf", t);
            return null;
        }
    }

    private static File fileFor(String worldKey) {
        try {
            if (worldKey == null) {
                return null;
            }
            File dir = new File(System.getProperty("user.dir", "."), "config");
            return new File(dir, fileNameFor(worldKey));
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.fileFor", t);
            return null;
        }
    }

    /** 在写入/修改前确保当前世界文件已载入（避免覆盖其他玩家的待上线场）。 */
    private static void ensureWorld(MinecraftServer server) {
        try {
            if (!BaneConfig.nearbyTypeBanPersist || server == null) {
                return;
            }
            if (!server.isSameThread()) {
                return;
            }
            String key = worldKeyOf(server);
            if (key == null) {
                return;
            }
            String prev = loadedWorldKey;
            if (prev == null) {
                loadForWorld(key);
                loadedWorldKey = key;
            } else if (!prev.equals(key)) {
                saveForWorld(prev);
                FIELDS.clear();
                PENDING.clear();
                dirty = false;
                loadForWorld(key);
                loadedWorldKey = key;
            }
        } catch (Throwable t) {
            SilentWatch.note("SpawnField.ensureWorld", t);
        }
    }

    private static void loadForWorld(String worldKey) {
        try {
            if (!BaneConfig.nearbyTypeBanPersist || worldKey == null) {
                return;
            }
            File f = fileFor(worldKey);
            if (f == null || !f.isFile()) {
                return;
            }
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            int loaded = 0;
            for (String line : lines) {
                if (FIELDS.size() + PENDING.size() >= MAX_FIELDS) {
                    break;
                }
                Field parsed = parseFieldLine(line, BaneConfig.spawnFieldRadius);
                if (parsed == null) {
                    continue;
                }
                UUID id = parsed.playerUuid;
                if (FIELDS.containsKey(id) || PENDING.containsKey(id)) {
                    continue;
                }
                PENDING.put(id, parsed);
                loaded++;
            }
            if (loaded > 0) {
                GuardEvents.reportThrottled("spawnfield.load",
                        "[C-F 随身禁生场] 已从当前存档场文件载入 " + loaded + " 个待上线场");
            }
        } catch (Throwable t) {
            IO_FAIL.incrementAndGet();
            SilentWatch.note("SpawnField.loadForWorld", t);
            GuardEvents.reportThrottled("spawnfield.io",
                    "[C-F 随身禁生场] 读取场文件失败（已忽略，内存场继续生效）");
        }
    }

    private static boolean saveForWorld(String worldKey) {
        try {
            if (!BaneConfig.nearbyTypeBanPersist || worldKey == null) {
                return false;
            }
            File f = fileFor(worldKey);
            if (f == null) {
                return false;
            }
            File parent = f.getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            TreeMap<String, String> lines = new TreeMap<String, String>();
            for (Field field : FIELDS.values()) {
                String ln = encodeFieldLine(field.playerUuid, field.dim, field.types);
                if (ln != null) {
                    lines.put(field.playerUuid.toString(), ln);
                }
            }
            for (Field field : PENDING.values()) {
                String id = field.playerUuid.toString();
                if (lines.containsKey(id)) {
                    continue;
                }
                String ln = encodeFieldLine(field.playerUuid, field.dim, field.types);
                if (ln != null) {
                    lines.put(id, ln);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (String ln : lines.values()) {
                sb.append(ln).append('\n');
            }
            File tmp = new File(parent, f.getName() + ".tmp");
            Files.write(tmp.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp.toPath(), f.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicUnsupported) {
                SilentWatch.count("SpawnField.saveForWorld.atomicFallback", atomicUnsupported);
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Throwable t) {
            IO_FAIL.incrementAndGet();
            SilentWatch.note("SpawnField.saveForWorld", t);
            GuardEvents.reportThrottled("spawnfield.io",
                    "[C-F 随身禁生场] 写场文件失败（内存场仍生效）");
            return false;
        }
    }

    private static String shortId(UUID id) {
        try {
            String s = String.valueOf(id);
            return s.length() <= 8 ? s : s.substring(0, 8);
        } catch (Throwable t) {
            SilentWatch.count("SpawnField.shortId");
            return "?";
        }
    }
}
