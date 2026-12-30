package com.terminalbane.core;

import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45ES · 修609】<b>剑御傀儡哨兵 / 自动重建</b>（WardenKeeper）——针对「全清场式 wipe」。
 *
 * <p>为什么需要：修608 的 `puppetLock` 只拦 `Entity.setRemoved`（**方法级**）；对手/神器用
 * **直接表/分区手术或 AoE 清场**（实测：无尽混沌神剑**右键**清场，实体总数 73→1）绕过它 ⇒ 傀儡被一并抹掉。
 *
 * <p>做法（每 1s 自节流）：扫所有 ServerLevel 的实体：
 * <ol>
 *   <li>发现 `com.terminalbane.entity.SwordWarden` ⇒ **登记**（UUID+维度+坐标，上限 64）；</li>
 *   <li>记录里的傀儡**不见了** ⇒ 台账 + 聊天告警，并**按记录坐标自动重建**（坐标不可用则退化到首个玩家身旁）；
 *       重建件是**新实体**（新 UUID）。</li>
 * </ol>
 *
 * <p>自证行：`傀儡哨兵=记N/失M/重K`。开关：`wardenKeeper`（关掉=不再记录/重建）。
 * 诚实边界：重建是“事后补偿”（最快 1s 内回来），不阻止清场本身。
 */
public final class WardenKeeper {

    public static final AtomicLong SEEN = new AtomicLong();
    public static final AtomicLong LOST = new AtomicLong();
    public static final AtomicLong REBUILDS = new AtomicLong();

    /** UUID → {dim, x, y, z, lastSeenMs, rebuildMarkMs}。 */
    private static final Map<UUID, String[]> REC = new LinkedHashMap<UUID, String[]>();
    /** 【修626-M】傀儡虚空救援次数（自证）。 */
    public static final AtomicLong VOID_RESCUES = new AtomicLong();

    private static volatile long lastTickMs = 0L;
    private static volatile long lastRebuildMs = 0L;
    /** 【车45ET · 修610】"防御开关没开"提示只打一次。 */
    private static boolean warnedNoWard610 = false;

    // ==================================================================================
    // 【车45EU · 修611】客户端副本补发（"服务端活着但你屏幕上没有它"）
    // ----------------------------------------------------------------------------------
    // 现场（2026-10-03 14:34~14:35）：外家全清场把**客户端那一半**按掉了（同一秒
    // `服务端 82→2` ＋ `客户端实体总数 41→2`），而服务端本体被我们的移除闸保住 ⇒ 服务端
    // 从没发过"移除包"，也就**永远不会再补发一次"加入/追踪"包** ⇒ 客户端副本永久缺失：
    // 你看不到它（连判定箱都没有），但服务端它一直在（实体计数 =1、`傀儡哨兵` 零重建）。
    // 做法：客户端每 1s 上报"我现在看得到哪些傀儡 UUID"，服务端对**在册但客户端没有**的傀儡
    // **补发一次 `ClientboundAddEntityPacket` + 数据包**（每 UUID ≥5s 一次，且只在傀儡附近有玩家时发）。
    // ==================================================================================

    /** 【修611】补发次数（自证）。 */
    public static final AtomicLong CLIENT_RESENDS = new AtomicLong();
    /** 【修611】客户端最近一次"看得见"的傀儡 UUID 集合（客户端 tick 刷新；服务端侧只读）。 */
    private static volatile Set<UUID> CLIENT_SEEN = java.util.Collections.emptySet();
    /** 【修611】客户端最近一次上报时刻（>3s 无上报 ⇒ 视为"客户端没在跑"，本轮不补发）。 */
    private static volatile long lastClientReportMs = 0L;
    private static volatile long lastClientScanMs = 0L;

    // ==================================================================================
    // 【车45FE · 修621】全体实体「客户端副本守望」
    // ----------------------------------------------------------------------------------
    // 现场（2026-10-04 13:10~13:12）：用户报「生物的渲染和碰撞箱都没了，能 /say @e 搜索到，剑也打不到」。
    // 同刻日志：① 服务端 `Entity Pig[...] wasn't found in section ... (moving to ...)` 连刷；
    //          ② 台账 `客户端实体=1`（= `mc.level.entitiesForRendering()`，**正是渲染器遍历的那张表**）。
    // ⇒ 服务端实体还在（选择器找得到、能 /tp），但**客户端那份不在渲染表里** ⇒ 无模型 / 无判定箱 / 剑打不到。
    // 修611 用“客户端上报缺失 ⇒ 服务端补发加入包”治好了傀儡的同款症状；本车把它**推广到全体实体**：
    //   客户端每秒上报“我现在看得见的实体网络 id 集合”；服务端对**玩家附近、客户端却没有**的实体补发
    //   `ClientboundAddEntityPacket` + `ClientboundSetEntityDataPacket`（每实体 ≥1.5s、每轮 ≤32）。
    // 补发会走客户端 `ClientLevel.addEntity`：同名网络 id 的旧副本先被摘、再重新登记进空间分区 ⇒
    // 顺带**修好“实体在内存里却不在渲染表”那种分区错位**（这正是“看得见计数=1”的机制）。
    // ==================================================================================
    /** 【修621】客户端最近一次“看得见”的实体网络 id 集合（客户端 tick 刷新，服务端只读）。 */
    private static volatile Set<Integer> CLIENT_IDS = java.util.Collections.emptySet();
    /** 【修621】客户端渲染表里的实体数（诊断：1 ≈ 整个客户端只剩一个实体）。 */
    public static volatile int CLIENT_TOTAL = -1;
    /** 【修621】全体补发次数 / 反复失败数（同一实体补 ≥5 次仍缺）。 */
    public static final AtomicLong ALL_RESENDS = new AtomicLong();
    public static final AtomicLong ALL_RESEND_FAILS = new AtomicLong();
    /** 【修621】每网络 id 的补发节流 + 失败计数。 */
    private static final Map<Integer, Long> LAST_RESEND_ID =
            new java.util.concurrent.ConcurrentHashMap<Integer, Long>();
    private static final Map<Integer, Integer> RESEND_TRIES =
            new java.util.concurrent.ConcurrentHashMap<Integer, Integer>();

    /**
     * 【接手轮 · 复核 P2-7】per-id 表的**上限**。
     *
     * <p>为什么需要：`LAST_RESEND_ID` 以前**全文件没有任何 remove**（复核用 grep 实证），
     * `RESEND_TRIES` 也只在「客户端已经看得见」这一条路径上清 —— 于是每个出现过的网络 id
     * 都会永久留一个槽：长时间游戏里这就是**无界增长**（实体 id 会一直涨）。
     * 超过上限就整表清空（很少发生；代价只是清空后重新累积节流窗口，不会丢功能）。
     */
    private static final int PER_ID_MAP_CAP = 4096;
    private static long lastAllLogMs = 0L;
    /** 【修624】冻结/解冻状态 + 解冻后的“不节流”窗口。 */
    private static volatile boolean wasFrozen624 = false;
    private static volatile long burstUntil624 = 0L;
    /** 【修621c】客户端探针（渲染表 / 实体 id 表 / 分区数）——分辨“包没到”还是“到了没进渲染表”。 */
    public static volatile String CLIENT_PROBE = "-";

    // ==================================================================================
    // 【车45FE-D · 修621d】无追踪情况下的「自补同步」
    // ----------------------------------------------------------------------------------
    // 现场（2026-10-04 14:0x，修621c 验收）：**模型和碰撞箱回来了、但生物不动也打不中**。
    // 原因：修621c 的直连补发只是把副本“塞”进客户端，而服务端那头**没有追踪**这个实体
    // （`ChunkMap.entityMap` 里没有它 ⇒ `ServerEntity.sendChanges` 不会给它发任何位置/朝向/速度）
    // ⇒ 客户端副本永远停在补发那一刻的位置 ⇒ 看着不动；且服务端实体早走到别处 ⇒ 客户端射线指中的位置
    // 与服务端判定位置不一致 ⇒ 「打不中」。
    // 本段做法：对「客户端已有副本、但服务端没追踪」的那批实体，我们**自己按 ~10Hz 补同步**：
    //   `ClientboundTeleportEntityPacket`（绝对方位）+ `ClientboundRotateHeadPacket` + `ClientboundSetEntityMotionPacket`
    //   每秒再补一份 `ClientboundSetEntityDataPacket`（血量等状态）。
    // 这样生物会动、位置与服务端一致 ⇒ 打得到；等追踪面修回来后本段自动清空（客户端上报“看得见”即出队）。
    // ==================================================================================
    /** 【修621d】“客户端已有副本、服务端却没追踪”的实体网络 id（客户端上报看得见即出队）。 */
    private static final Set<Integer> SYNC_IDS =
            java.util.concurrent.ConcurrentHashMap.<Integer>newKeySet();
    private static final Map<Integer, Long> LAST_SYNC =
            new java.util.concurrent.ConcurrentHashMap<Integer, Long>();
    /** 【修621d】自补同步发出的包数（自证）。 */
    public static final AtomicLong SYNC_PACKETS = new AtomicLong();
    private static long lastSyncPass = 0L;
    private static long lastSyncDataMs = 0L;
    /** 【修621d】服务端追踪表（`ChunkMap.entityMap`）规模探针。 */
    public static volatile String SERVER_TRACK_PROBE = "-";
    private static long lastTrackProbe = 0L;
    /** 【修611】每 UUID 的补发节流。 */
    private static final Map<UUID, Long> LAST_RESEND = new java.util.concurrent.ConcurrentHashMap<UUID, Long>();

    // ==================================================================================
    // 【车45EV · 修612】可见性哨兵（客户端半边）—— 直接抓"闪一下出现"的机制
    // ----------------------------------------------------------------------------------
    // 现场（2026-10-03 14:50~14:52）：用户报「不把准心对准傀儡时，有时会闪一下出现傀儡」，
    // 而日志里同时存在三条链路：
    //   ① 服务端：`EndlessChaosSwordRemove#removeEntity:43` 走 setRemoved ⇒ 被【同伴守卫】拦下；
    //      但 14:51:26 `傀儡哨兵` 仍报"已消失 ⇒ 已重建" ⇒ **另有绕过 setRemoved 的路径**真的摘掉了它；
    //   ② 客户端：`mio.Wrapper` 反复对客户端副本 remove(DISCARDED) ⇒ 也被拦（Render thread）；
    //   ③ 外家 wipe 会直写状态位（dead / deathTime / 血量同步值）⇒ 模型姿态/可见性可能被瞬间改写。
    // 本哨兵每 250ms 采样一次客户端副本的**可见性事实**（在不在 / 隐形标记 / 死亡位 / 已移除），
    // **只在状态发生变化时**记一行（≤1 行/700ms）⇒ 下一次"闪"会连同机制一起落进日志。
    // 顺手自愈：客户端副本被置成隐形 ⇒ 就地复原（计数），不再"看不见却查不出为什么"。
    // ==================================================================================

    /** 【修612】客户端副本「有 → 无」次数（=闪走）。 */
    public static final AtomicLong BLINK_GONE = new AtomicLong();
    /** 【修612】客户端副本「无 → 有」次数（=闪回）。 */
    public static final AtomicLong BLINK_BACK = new AtomicLong();
    /** 【修612】检出客户端副本处于**隐形**的次数。 */
    public static final AtomicLong INVIS_HIDDEN = new AtomicLong();
    /** 【修612】我们把隐形复原回来的次数。 */
    public static final AtomicLong INVIS_FIXED = new AtomicLong();
    /** 【修612】上一次采样的客户端副本集合（用于 有↔无 判定）。 */
    private static volatile Set<UUID> LAST_CLIENT_SEEN = java.util.Collections.emptySet();
    private static volatile long lastBlinkLogMs = 0L;
    private static volatile long lastStateLogMs = 0L;

    /**
     * 【修611】客户端半边（客户端 tick 调用；**只在客户端线程碰客户端对象**）。
     * 扫一遍客户端世界里"看得见的傀儡"，把 UUID 集合摆给服务端侧读。
     */
    public static void clientTick() {
        try {
            if (!BaneConfig.wardenKeeper) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastClientScanMs < 1000L) {
                return;
            }
            lastClientScanMs = now;
            Set<UUID> seen = new HashSet<UUID>();
            // 【车45FE · 修621】同时收“全体实体”的网络 id 名录（服务端据此对所有实体补发副本）
            Set<Integer> ids = new HashSet<Integer>();
            int total = 0;
            try {
                for (Entity e : ClientReflect.clientEntities()) {
                        if (e == null) {
                            continue;
                        }
                        total++;
                        try {
                            ids.add(Integer.valueOf(e.getId()));
                        } catch (Throwable ignored) {
                        }
                        String cn = e.getClass().getName();
                        // 【审查 P1-4】必须是我方 codeSource（否则第三方伪造同名类可污染存活集合）
                        if (cn.startsWith("com.terminalbane.entity.SwordWarden")
                                && ClassOrigin.isSelfClass(e.getClass())) {
                            seen.add(e.getUUID());
                        }
                    }
            } catch (Throwable ignored) {
            }
            CLIENT_IDS = ids;
            CLIENT_TOTAL = total;
            CLIENT_SEEN = seen;
            // 【修621c】渲染表很空时才探针（健康态零开销）
            if (total <= 3) {
                CLIENT_PROBE = probeClient();
            } else {
                CLIENT_PROBE = "渲染表=" + total;
            }
            lastClientReportMs = now;
        } catch (Throwable ignored) {
        }
    }

    private WardenKeeper() {
    }

    public static void tick(MinecraftServer server) {
        try {
            // 【perf653】**玩家侧修复链**只在有玩家时跑：TrackHeal/PickupHeal/DropDedupe/
            //   MemoryReconcile/DeathItemSweep/syncUntracked 的消费者都是在线玩家（追踪包、拾取、
            //   客户端副本、背包清理）。原实现世界加载后首个 tick 会把这一串子类全部首次加载并各扫
            //   一遍世界 —— 实机 02:17:00 首 tick 的 QoS 记账是 15361ms（当时无玩家，登录在 22s 后）。
            //   傀儡本体扫描/重建仍照常（见下），所以服务端傀儡保护不因无人而停。
            boolean hasPlayers = true;
            if (server == null) {
                return;
            }
            try {
                hasPlayers = server.getPlayerList() != null
                        && !server.getPlayerList().getPlayers().isEmpty();
            } catch (Throwable ignored) {
                // 读不到玩家列表时按“有人”处理，保持原行为（宁多跑，不漏保护）
            }
            if (hasPlayers) {
                // 【perf653】给每个子扫描单独记 QoS：下一局「傀儡链」若仍然高，能直接看出是哪一段。
                long tSync = System.nanoTime();
                // 【修621d】自补同步（每 tick 进来；内部自带 100ms 节流 + 空集零开销）
                syncUntracked(server);
                com.terminalbane.core.Qos.note("自补同步", tSync);
                long tTrack = System.nanoTime();
                // 【修623】追踪/分区对齐器（自带 5s 节流）
                TrackHeal.tick(server, TrustedClock.monoMillis());
                com.terminalbane.core.Qos.note("追踪修复", tTrack);
                long tPick = System.nanoTime();
                // 【修625】掉落物/经验“亲取”兜底（自带 500ms 节流）
                PickupHeal.tick(server, TrustedClock.monoMillis());
                com.terminalbane.core.Qos.note("拾取修复", tPick);
                long tDrop = System.nanoTime();
                // 【修626-P】掉落物去重兜底（自带 1s 节流）：治"每防一次清包地上就多一份掉落物"
                DropDedupe.tick(server);
                com.terminalbane.core.Qos.note("掉落去重", tDrop);
                long tMem = System.nanoTime();
                // 【修626-V C1】记忆与世界对账（自带 3s 节流）：摘掉"已不在世界"的幽灵引用
                MemoryReconcile.tick(server);
                com.terminalbane.core.Qos.note("记忆对账", tMem);
                long tDeath = System.nanoTime();
                // 【修626-AJ】剑持有者背包里的"死亡物品"自动清除（每秒一轮）
                DeathItemSweep.tick(server);
                com.terminalbane.core.Qos.note("死亡物品", tDeath);
            }
            if (!BaneConfig.wardenKeeper || server == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastTickMs < 1000L) {
                return;
            }
            lastTickMs = now;
            long tWardenScan = System.nanoTime();
            Set<UUID> alive = new HashSet<UUID>();
            // 【perf653】一次快照喂两条链：傀儡登记 + 客副补发。原来两条链各自
            //   StoragePurger.copyAll(getAllEntities()) 一遍（每秒 2 次全量拷贝 + 2 次全量遍历）；
            //   现在每秒 1 次拷贝、1 次遍历，且扫描傀儡不再为每个实体做一次 getClass().getName() + 字符串前缀比较。
            List<LevelSnapshot> snapshots = new ArrayList<LevelSnapshot>();
            for (ServerLevel lv : server.getAllLevels()) {
                try {
                    String dim = lv.dimension().location().toString();
                    List<Entity> snapshot = StoragePurger.copyAll(lv.getAllEntities());
                    snapshots.add(new LevelSnapshot(lv, snapshot));
                    for (Entity e : snapshot) {
                        try {
                            if (e == null) {
                                continue;
                            }
                            // 【审查 P1-4】只认我方类（防借刀生成真傀儡）：instanceof 比
                            //   getClass().getName().startsWith 更严格（同名假类不再命中），
                            //   且省掉每个实体的字符串前缀比较。ClassOrigin 仍保留作为第二道来源校验。
                            if (!(e instanceof com.terminalbane.entity.SwordWarden)
                                    || !ClassOrigin.isSelfClass(e.getClass())) {
                                continue;
                            }
                            // 【修626-M · 2026-10-11】傀儡掉入虚空 ⇒ **拉回地面**（用户指令）。
                            //   判据：y < 该维度最低建筑高度（掉出世界）；落点：同 X/Z 的地表上方，
                            //   若地表取不到则退到该维度最低高度+2。开关：puppetVoidRescue。
                            //   注：玩家自己的 /tp 把傀儡放回来属于我方帧 ⇒ CompanionAnchor 的写入闸照常放行。
                            if (BaneConfig.puppetVoidRescue && e.getY() < lv.getMinBuildHeight() + 1) {
                                try {
                                    double vx = e.getX();
                                    double vz = e.getZ();
                                    int bx = (int) Math.floor(vx);
                                    int bz = (int) Math.floor(vz);
                                    int surface = lv.getHeight(
                                            net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, bx, bz);
                                    double vy = Math.max(surface + 1.0D, lv.getMinBuildHeight() + 2.0D);
                                    e.teleportTo(lv, vx, vy, vz,
                                            java.util.Set.of(), e.getYRot(), e.getXRot());
                                    VOID_RESCUES.incrementAndGet();
                                    com.terminalbane.core.GuardEvents.reportThrottled("puppet-void:" + e.getUUID(),
                                            "【傀儡虚空救援】已把剑御傀儡拉回地面：y " + ((int) e.getY())
                                                    + " → " + ((int) vy) + " @ " + dim);
                                } catch (Throwable ignored) {
                                }
                            }
                            UUID id = e.getUUID();
                            alive.add(id);
                            String[] r = REC.get(id);
                            if (r == null) {
                                SEEN.incrementAndGet();
                                if (REC.size() > 64) {
                                    Iterator<UUID> it = REC.keySet().iterator();
                                    if (it.hasNext()) {
                                        it.next();
                                        it.remove();
                                    }
                                }
                                REC.put(id, new String[]{dim, String.valueOf(e.getX()), String.valueOf(e.getY()),
                                        String.valueOf(e.getZ()), String.valueOf(now), "0"});
                                GuardEvents.reportThrottled("wk-seen",
                                        "【傀儡哨兵】已登记剑御傀儡（记 " + SEEN.get() + "）");
                            } else {
                                r[0] = dim;
                                r[1] = String.valueOf(e.getX());
                                r[2] = String.valueOf(e.getY());
                                r[3] = String.valueOf(e.getZ());
                                r[4] = String.valueOf(now);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            // 失联检查
            List<UUID> gone = new ArrayList<UUID>();
            for (Map.Entry<UUID, String[]> en : REC.entrySet()) {
                if (!alive.contains(en.getKey())) {
                    gone.add(en.getKey());
                }
            }
            for (UUID id : gone) {
                String[] r = REC.get(id);
                if (r == null) {
                    continue;
                }
                if (now - Long.parseLong(r[4]) < 1500L) {
                    continue; // 刚见过不久，给观察窗
                }
                LOST.incrementAndGet();
                REC.remove(id);
                // 全局重建冷却（防 ping-pong）
                if (now - lastRebuildMs < 3000L) {
                    continue;
                }
                try {
                    ServerLevel lv = null;
                    try {
                        lv = server.getLevel(ResourceKey.create(
                                net.minecraft.core.registries.Registries.DIMENSION,
                                new ResourceLocation(r[0])));
                    } catch (Throwable ignored) {
                    }
                    if (lv == null) {
                        lv = server.overworld();
                    }
                    double x = Double.parseDouble(r[1]);
                    double y = Double.parseDouble(r[2]);
                    double z = Double.parseDouble(r[3]);
                    net.minecraft.world.entity.EntityType<com.terminalbane.entity.SwordWarden> type =
                            com.terminalbane.TerminalBaneMod.SWORD_WARDEN.get();
                    com.terminalbane.entity.SwordWarden w = type.create(lv);
                    if (w == null) {
                        continue;
                    }
                    boolean okPos = false;
                    try {
                        okPos = lv.hasChunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4);
                    } catch (Throwable ignored) {
                    }
                    if (!okPos) {
                        try {
                            List<net.minecraft.server.level.ServerPlayer> ps = server.getPlayerList().getPlayers();
                            if (!ps.isEmpty()) {
                                net.minecraft.server.level.ServerPlayer p0 = ps.get(0);
                                lv = p0.serverLevel();
                                x = p0.getX() + 2.0D;
                                y = p0.getY();
                                z = p0.getZ();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    w.moveTo(x, y, z, w.getYRot(), w.getXRot());
                    lv.addFreshEntity(w);
                    lastRebuildMs = now;
                    UUID nid = w.getUUID();
                    REC.put(nid, new String[]{lv.dimension().location().toString(), String.valueOf(x),
                            String.valueOf(y), String.valueOf(z), String.valueOf(now), String.valueOf(now)});
                    REBUILDS.incrementAndGet();
                    GuardEvents.report("【傀儡哨兵】记录中的剑御傀儡已消失（疑被清场/移除）⇒ 已重建 ×"
                            + REBUILDS.get() + "（原位置 " + r[0] + "）");
                    // 【车45ET · 修610】防御未开就重建 = 治标不治本 ⇒ 明说一次（以后不再刷）
                    if (!BaneConfig.puppetWard && !warnedNoWard610) {
                        warnedNoWard610 = true;
                        GuardEvents.report("【傀儡哨兵 · 修610】提示：「傀儡/宠物轻神躯」当前是**关**的 ⇒ 傀儡只靠重建续命，"
                                + "仍会被别的模组抹掉。要硬抗请在 K 菜单「神躯」页打开（或 terminalbane.properties 里 puppetWard=true）。");
                    }
                } catch (Throwable t) {
                    SilentWatch.note("WardenKeeper.rebuild", t);
                }
            }
            if (hasPlayers) {
                // 【车45EU · 修611】客户端副本补发（服务端侧；判据与节流见方法头）
                resendMissingClientCopies(server, now);
                // 【车45FE · 修621】全体实体客副守望（修611 的推广版）：复用本轮快照，不再二次全量拷贝
                resendMissingClientCopiesAll(server, now, snapshots);
            }
            com.terminalbane.core.Qos.note("傀儡扫描", tWardenScan);
        } catch (Throwable ignored) {
        }
    }

    /** 【修611】对"在册但客户端看不见"的傀儡补发 加入包 + 数据包。 */
    private static void resendMissingClientCopies(MinecraftServer server, long now) {
        try {
            Set<UUID> seen = CLIENT_SEEN;
            if (seen == null) {
                return;
            }
            if (now - lastClientReportMs > 3000L) {
                return; // 客户端没在跑（暂停 / 未进世界）⇒ 不补，免得凭空造副本
            }
            for (Map.Entry<UUID, String[]> en : new ArrayList<Map.Entry<UUID, String[]>>(REC.entrySet())) {
                try {
                    UUID id = en.getKey();
                    String[] r = en.getValue();
                    if (id == null || r == null || seen.contains(id)) {
                        continue;
                    }
                    Long last = LAST_RESEND.get(id);
                    // 【车45EV ·修612】节流 5s → 2s：让"客户端副本丢失"在 1~2 秒内就补回来
                    if (last != null && now - last.longValue() < 2000L) {
                        continue;
                    }
                    ServerLevel lv = dimLevel(server, r[0]);
                    if (lv == null) {
                        continue;
                    }
                    Entity e = findById(lv, id);
                    if (e == null) {
                        continue; // 本体真没了 ⇒ 交给「失联 → 重建」那条链
                    }
                    if (!nearAnyPlayer(lv, e, 128.0D)) {
                        continue; // 玩家不在附近 ⇒ 客户端本来就不该有它
                    }
                    LAST_RESEND.put(id, Long.valueOf(now));
                    lv.getChunkSource().broadcastAndSend(e,
                            new net.minecraft.network.protocol.game.ClientboundAddEntityPacket(e));
                    lv.getChunkSource().broadcastAndSend(e,
                            new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(
                                    e.getId(), e.getEntityData().getNonDefaultValues()));
                    CLIENT_RESENDS.incrementAndGet();
                    GuardEvents.reportThrottled("wardenResend611:" + id,
                            "【傀儡哨兵 · 修611】客户端副本缺失 ⇒ 已补发加入包（累计 " + CLIENT_RESENDS.get() + " 次）");
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【车45FE · 修621】全体实体客户端副本补发（见文件头“客副守望”注释）。
     * <p>判据：对每个维度里**玩家 128 格内**的实体，若它的**网络 id 不在客户端最近上报的渲染表**里
     * ⇒ 补一份 `ClientboundAddEntityPacket` + `ClientboundSetEntityDataPacket`。
     * 节流：每实体 ≥1.5s、每轮（1s）≤32 个；同一实体补满 5 次仍缺 ⇒ 记一条 WARN 并带闸门分因账。
     */
    private static void resendMissingClientCopiesAll(MinecraftServer server, long now,
                                                     List<LevelSnapshot> snapshots) {
        try {
            if (!BaneConfig.clientCopyWatch) {
                return;
            }
            // 【修624】客户端冻结期间不判“副本缺失”（否则把“客户端忙/在加载”误当“副本丢”⇒ 空转发包）
            if (ClientSentry.frozen()) {
                wasFrozen624 = true;
                return;
            }
            if (wasFrozen624) {
                wasFrozen624 = false;
                burstUntil624 = now + 3000L; // 解冻 ⇒ 强制 3 秒“不节流”全量补发
                GuardEvents.reportThrottled("burst624", "【修624 解冻补发】客户端已恢复 ⇒ 本轮不节流，强制补一轮副本");
            }
            Set<Integer> ids = CLIENT_IDS;
            if (ids == null || now - lastClientReportMs > 3000L) {
                return;
            }
            probeServerTrack(server, now); // 【修621d】追踪表规模（0 = 一个都没追踪）
            int budget = 32;
            int missing = 0;
            int sent = 0;
            if (snapshots == null) {
                return;
            }
            for (LevelSnapshot snap : snapshots) {
                try {
                    ServerLevel lv = snap.level;
                    for (Entity e : snap.entities) {
                        try {
                            if (e == null || e.isRemoved()
                                    || e instanceof net.minecraft.world.entity.player.Player) {
                                continue; // 玩家不需要补（客户端自己那份由登录/传送链管）
                            }
                            // 【P0-2026-10-30 实机】已被我方判定为幽灵/在案类型的实体，
                            //   绝不能再补 AddEntity —— 否则和 EntityPurgeClient 形成“越清越复活”的拉锯。
                            if (GhostRegistry.isRememberedGhost(e.getUUID())
                                    || TypePurge.typeBanned(e.getClass().getName())) {
                                continue;
                            }
                            if (!nearAnyPlayer(lv, e, 128.0D)) {
                                continue; // 玩家不在附近 ⇒ 客户端本来就不该有它
                            }
                            int id = e.getId();
                            Integer box = Integer.valueOf(id);
                            if (ids.contains(box)) {
                                RESEND_TRIES.remove(box);
                                LAST_RESEND_ID.remove(box); // 【接手轮 · 复核 P2-7】顺手清节流时间戳
                                SYNC_IDS.remove(box); // 【修621d】客户端已经看得见 ⇒ 不再自补同步
                                continue;
                            }
                            missing++;
                            if (budget <= 0) {
                                continue;
                            }
                            Long last = LAST_RESEND_ID.get(box);
                            if (now > burstUntil624 && last != null && now - last.longValue() < 1500L) {
                                continue;
                            }
                            if (LAST_RESEND_ID.size() > PER_ID_MAP_CAP) {
                                // 超上限：整表清一次（保住"不会无界增长"这条底线）
                                LAST_RESEND_ID.clear();
                                RESEND_TRIES.clear();
                                GuardEvents.report("【接手轮】补发节流表超上限("
                                        + PER_ID_MAP_CAP + ") ⇒ 已清空重置（防无界增长）");
                            }
                            LAST_RESEND_ID.put(box, Long.valueOf(now));
                            Integer prev = RESEND_TRIES.get(box);
                            int tries = (prev == null ? 0 : prev.intValue()) + 1;
                            RESEND_TRIES.put(box, Integer.valueOf(tries));
                            if (tries == 5) {
                                ALL_RESEND_FAILS.incrementAndGet();
                                GuardEvents.report("【修621 客副守望】实体 " + id + "（" + e.getClass().getName()
                                        + "）补发 5 次仍不在客户端渲染表 ⇒ 疑被“自家闸门/外家”抹掉；"
                                        + Suppressor.gateRejectLine());
                            }
                            // 【修621c】不再走 `broadcastAndSend` —— 它只发给“服务端认为已追踪”的玩家；
                            // 本事故正是“没追踪/没 seenBy ⇒ 静默不发” ⇒ 改**直连发到玩家连接**，绕过追踪表。
                            net.minecraft.network.protocol.game.ClientboundAddEntityPacket addPkt =
                                    new net.minecraft.network.protocol.game.ClientboundAddEntityPacket(e);
                            net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket dataPkt =
                                    new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(
                                            id, e.getEntityData().getNonDefaultValues());
                            for (net.minecraft.server.level.ServerPlayer sp : lv.players()) {
                                try {
                                    if (sp == null || sp.connection == null || sp.level() != lv) {
                                        continue;
                                    }
                                    if (sp.distanceToSqr(e) > 128.0D * 128.0D) {
                                        continue;
                                    }
                                    sp.connection.send(addPkt);
                                    sp.connection.send(dataPkt);
                                } catch (Throwable ignored) {
                                }
                            }
                            ALL_RESENDS.incrementAndGet();
                            SYNC_IDS.add(box); // 【修621d】直连补发过的实体 ⇒ 纳入自补同步（服务端多半没追踪它）
                            budget--;
                            sent++;
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (now - lastAllLogMs > 30000L && (missing > 0 || sent > 0)) {
                lastAllLogMs = now;
                GuardEvents.reportThrottled("ccw621",
                        "【修621 客副守望】客户端渲染表实体=" + CLIENT_TOTAL + "｜本轮缺=" + missing
                                + " 已补=" + sent + "（累计补 " + ALL_RESENDS.get() + "/反复失败 "
                                + ALL_RESEND_FAILS.get() + "）｜客端" + CLIENT_PROBE + "｜服务端追踪表=" + SERVER_TRACK_PROBE + " 自补同步=" + SYNC_PACKETS.get() + "｜" + TrackHeal.line() + "/" + PickupHeal.line() + "｜" + Suppressor.gateRejectLine());
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修621d】探服务端 `ChunkMap.entityMap`（追踪表）规模：`0` = 一个都没追踪（冻结/打不中的根）。 */
    private static String probeServerTrack(MinecraftServer server, long now) {
        try {
            if (now - lastTrackProbe < 5000L) {
                return SERVER_TRACK_PROBE;
            }
            lastTrackProbe = now;
            StringBuilder sb = new StringBuilder();
            for (ServerLevel lv : server.getAllLevels()) {
                try {
                    Object cm = fieldOfTypeName(lv.getChunkSource(), "ChunkMap");
                    Object map = cm == null ? null : fieldOfTypeName(cm, "Int2ObjectMap");
                    if (sb.length() > 0) {
                        sb.append('+');
                    }
                    if (map instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> im) {
                        sb.append(im.size());
                    } else {
                        sb.append('?');
                    }
                } catch (Throwable ignored) {
                }
            }
            SERVER_TRACK_PROBE = sb.length() == 0 ? "-" : sb.toString();
        } catch (Throwable ignored) {
        }
        return SERVER_TRACK_PROBE;
    }

    /** 【修621d】对“客户端有副本、服务端没追踪”的实体自补位置/朝向/速度（~10Hz、每实体 100ms 节流）。 */
    public static void syncUntracked(MinecraftServer server) {
        try {
            if (!BaneConfig.clientCopyWatch || server == null) {
                return;
            }
            if (SYNC_IDS.isEmpty()) {
                return;
            }
            if (ClientSentry.frozen()) {
                return; // 【修624】客户端冻着 ⇒ 补同步没意义（位置还在变，等解冻后一次补上）
            }
            long now = TrustedClock.monoMillis();
            if (now - lastSyncPass < 100L) {
                return;
            }
            lastSyncPass = now;
            boolean sendData = false;
            if (now - lastSyncDataMs > 1000L) {
                lastSyncDataMs = now;
                sendData = true;
            }
            for (ServerLevel lv : server.getAllLevels()) {
                try {
                    // 【perf653】原来是 10Hz 全量 copyAll(getAllEntities())，只为了找 SYNC_IDS 里
                    //   那几个网络 id ⇒ O(全世界)。改成按 id 直接索引：O(|SYNC_IDS|×维度数)。
                    //   语义不变：getEntity(int) 返回的仍是该维度内同 id 的实体；找不到就下一维度。
                    for (Integer box : SYNC_IDS) {
                        try {
                            if (box == null) {
                                continue;
                            }
                            Entity e = lv.getEntity(box.intValue());
                            if (e == null || e.isRemoved()
                                    || e instanceof net.minecraft.world.entity.player.Player) {
                                continue;
                            }
                            // 【P1-2026-10-30】旧补发链也要跳过已判幽灵/在案类型（否则"越清越复活"）。
                            if (GhostRegistry.isRememberedGhost(e.getUUID())
                                    || TypePurge.typeBanned(e.getClass().getName())) {
                                continue;
                            }
                            if (!nearAnyPlayer(lv, e, 128.0D)) {
                                continue;
                            }
                            Long last = LAST_SYNC.get(box);
                            if (last != null && now - last.longValue() < 100L) {
                                continue;
                            }
                            LAST_SYNC.put(box, Long.valueOf(now));
                            net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket tp =
                                    new net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket(e);
                            net.minecraft.network.protocol.game.ClientboundRotateHeadPacket rh =
                                    new net.minecraft.network.protocol.game.ClientboundRotateHeadPacket(
                                            e, (byte) ((int) (e.getYHeadRot() * 256.0F / 360.0F)));
                            net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket mo =
                                    new net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket(e);
                            net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket dt = sendData
                                    ? new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(
                                            e.getId(), e.getEntityData().getNonDefaultValues())
                                    : null;
                            for (net.minecraft.server.level.ServerPlayer sp : lv.players()) {
                                try {
                                    if (sp == null || sp.connection == null || sp.level() != lv) {
                                        continue;
                                    }
                                    if (sp.distanceToSqr(e) > 128.0D * 128.0D) {
                                        continue;
                                    }
                                    sp.connection.send(tp);
                                    sp.connection.send(rh);
                                    sp.connection.send(mo);
                                    if (dt != null) {
                                        sp.connection.send(dt);
                                    }
                                    SYNC_PACKETS.addAndGet(dt == null ? 3L : 4L);
                                } catch (Throwable ignored) {
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修621c】客户端探针：`渲染表` / `实体 id 表`（ClientLevel 的 Int2ObjectMap）/ `sections`（分区数）。 */
    private static String probeClient() {
        try {
            Object level = ClientReflect.level();
            if (level == null) {
                return "-";
            }
            StringBuilder sb = new StringBuilder("渲染表=");
            sb.append(CLIENT_TOTAL);
            try {
                for (Class<?> c = level.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                        if (!it.unimi.dsi.fastutil.ints.Int2ObjectMap.class.isAssignableFrom(f.getType())) {
                            continue;
                        }
                        try {
                            f.setAccessible(true);
                            Object v = f.get(level);
                            if (v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> m) {
                                sb.append("/实体id表=").append(m.size());
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            try {
                Object storage = fieldOfTypeName(level, "EntitySectionManager");
                Object sect = storage == null ? null : fieldOfTypeName(storage, "EntitySectionStorage");
                Object map = sect == null ? null : fieldOfTypeName(sect, "Long2ObjectMap");
                if (map instanceof it.unimi.dsi.fastutil.longs.Long2ObjectMap<?> lm) {
                    sb.append("/sections=").append(lm.size());
                }
            } catch (Throwable ignored) {
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /** 【修621c】取“字段类型名包含 part”的第一个字段值（浅层反射，够用）。 */
    private static Object fieldOfTypeName(Object holder, String part) {
        try {
            if (holder == null) {
                return null;
            }
            for (Class<?> c = holder.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.getType().getName().contains(part)) {
                        f.setAccessible(true);
                        return f.get(holder);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【修611】按维度 id 拿 ServerLevel（拿不到退化主世界）。 */
    private static ServerLevel dimLevel(MinecraftServer server, String dim) {
        try {
            ServerLevel lv = server.getLevel(ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION, new ResourceLocation(dim)));
            return lv != null ? lv : server.overworld();
        } catch (Throwable t) {
            return server.overworld();
        }
    }

    /** 【修611】在维度里按 UUID 找实体。【perf653】改 O(1) 索引查找，不再为每个缺失傀儡全扫世界。 */
    private static Entity findById(ServerLevel lv, UUID id) {
        try {
            return lv.getEntities().get(id);
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【修611】该实体附近（radius 内）有没有玩家。 */
    private static boolean nearAnyPlayer(ServerLevel lv, Entity e, double radius) {
        try {
            for (net.minecraft.server.level.ServerPlayer p : lv.players()) {
                if (p != null && p.distanceToSqr(e) <= radius * radius) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 自证行片段。 */
    public static String line() {
        String pr = "";
        // 【车45EV ·修612】傀儡渲染守卫（客户端半边）计数；类加载失败就只报哨兵
        try {
            pr = "｜" + com.terminalbane.client.PuppetRenderGuard.line();
        } catch (Throwable ignored) {
        }
        return "傀儡哨兵=记" + SEEN.get() + "/失" + LOST.get() + "/重" + REBUILDS.get()
                + "/客补" + CLIENT_RESENDS.get() + pr; // 【车45EU ·修611】客户端副本补发次数
    }

    /** 【perf653】一维度的实体快照：同一轮 1s 扫描内复用，避免两条链各拷贝一次。 */
    private static final class LevelSnapshot {
        final ServerLevel level;
        final List<Entity> entities;

        LevelSnapshot(ServerLevel level, List<Entity> entities) {
            this.level = level;
            this.entities = entities;
        }
    }
}
