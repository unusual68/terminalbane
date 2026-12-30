package com.terminalbane.client;

import com.terminalbane.core.DefenseSeal;
import com.terminalbane.core.FakeHolderSpawner;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修699】假玩家的**客户端同实例锚**。
 *
 * <p>11-12 11:35 局实证：服务端假玩家 id=636/实血=40 一直在，客户端也拦到了一次
 * {@code client-detach}（caller=ItemStars），但画面模型没了；之后没有任何客户端回插日志。
 * 现有 {@link LocalPlayerReinsert} 只处理本地玩家，假玩家没有等价兜底。
 *
 * <p>本类每客户端 tick：
 * <ol>
 *   <li>扫 {@code ClientLevel.entities()}，把 UUID 命中 {@link FakeHolderSpawner#isSpawned} /
 *       {@link FakeHolderSpawner#isSpawnedVisual} 的**客户端实例**记下来（不 new、不换 UUID）；</li>
 *   <li>三表（byId/byUuid/section）缺哪张就把**同一实例**放回；</li>
 *   <li>顺手把假玩家 UUID/类从对手模组 第三方死亡名单 里摘掉（只在单人/本地服务端做类摘除）。</li>
 * </ol>
 *
 * <p>边界：只能回插“曾经捕获过的同一实例”；从未收到过的实例不能凭空创建（不复活/不换新）。
 * 显式清理（{@code FakeHolderSpawner.removing()}）让路。
 */
public final class FakeHolderClientAnchor {

    private static final com.terminalbane.core.CanonicalMap<Entity> SEEN = new com.terminalbane.core.CanonicalMap<Entity>();
    private static final Map<UUID, double[]> LAST_GOOD = new ConcurrentHashMap<UUID, double[]>();
    public static final AtomicLong CAPTURED = new AtomicLong();
    public static final AtomicLong REINSERTED = new AtomicLong();
    public static final AtomicLong DEATHLIST = new AtomicLong();
    public static final AtomicLong POSFIX = new AtomicLong();
    public static final AtomicLong INVIS = new AtomicLong();
    public static final AtomicLong RENDER_PIN = new AtomicLong();
    public static final AtomicLong MISS = new AtomicLong();
    /** 【修709】清客户端 removalReason 的次数（removed=是/原因 DISCARDED 会让原版跟踪把它当已移除）。 */
    public static final AtomicLong CLEARED = new AtomicLong();
    private static final AtomicLong TICKS = new AtomicLong();
    private static volatile String last = "-";

    private FakeHolderClientAnchor() {
    }

    /** 由 ClientEvents 每客户端 tick 调用（END 阶段，负责捕获/第三方死亡名单/重插）。 */
    public static void tick() {
        repair(false);
    }

    /** 【修702】由 ClientEvents 在 RenderTickEvent.START 调用：渲染帧前把坐标钉住。 */
    public static void pinForRender() {
        repair(true);
    }

    private static void repair(boolean forRender) {
        try {
            if (!DefenseSeal.clientHooks()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) {
                return;
            }
            if (FakeHolderSpawner.removing()) {
                SEEN.clear();
                return;
            }
            ClientLevel lv = mc.level;
            long n = forRender ? TICKS.get() : TICKS.incrementAndGet();
            // ① 捕获：只在 END tick 做；渲染帧前不做重活。
            if (!forRender) {
            try {
                for (Entity e : lv.entitiesForRendering()) {
                    if (e == null) {
                        continue;
                    }
                    UUID id = e.getUUID();
                    if (id == null) {
                        continue;
                    }
                    if (FakeHolderSpawner.clientAnchored(e)) {   // 【修1033 · D4】含已武装裸靶
                        Entity prev = SEEN.put(id, e);
                        if (prev != e) {
                            CAPTURED.incrementAndGet();
                            last = "捕获 id=" + e.getId() + " uuid=" + id;
                        }
                    }
                }
                // 【修700】假玩家也可能只出现在玩家列表、不在 entitiesForRendering 里
                for (AbstractClientPlayer p : lv.players()) {
                    if (p == null) {
                        continue;
                    }
                    UUID id = p.getUUID();
                    if (id != null && FakeHolderSpawner.clientAnchored(p)) {   // 【修1033 · D4】
                        Entity prev = SEEN.put(id, p);
                        if (prev != p) {
                            CAPTURED.incrementAndGet();
                            last = "捕获(玩家列表) id=" + p.getId() + " uuid=" + id;
                        }
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("FakeHolderClientAnchor.capture", t);
            }
            }
            // ② 回插：缺表就把同一实例放回
            for (Map.Entry<UUID, Entity> en : SEEN.entrySet()) {
                try {
                    UUID id = en.getKey();
                    Entity e = en.getValue();
                    if (id == null || e == null || e.level() != lv) {
                        continue;
                    }
                    if (!FakeHolderSpawner.clientAnchored(e)) {   // 【修1033 · D4】含已武装裸靶
                        SEEN.remove(id);
                        continue;
                    }
                    if (e.isRemoved()) {
                        try {
                            e.setRemoved(null);   // 同实例恢复；不 new、不换 UUID
                        } catch (Throwable ignored) {
                            /* 允许：清不掉 removalReason 也继续尝试补表 */
                        }
                        // 【修709】本局实证（18:04:37–18:06）：setRemoved(null) 之后 RawEntity 直读仍是
                        //   DISCARDED（对手每 tick 直写），removed=是 一直挂着；原版跟踪/渲染会按"已移除"
                        //   处理，单靠回插表解决不了。这里做**字段直写 + 读回**，仍不 new/不换实例。
                        try {
                            if (com.terminalbane.core.RawEntity.removal(e) != null
                                    && com.terminalbane.core.RawEntity.clearRemoval(e)) {
                                long c = CLEARED.incrementAndGet();
                                last = "清移除态 id=" + e.getId() + " uuid=" + id;
                                GuardEvents.reportThrottled("fakeHolderRemoved:" + id,
                                        "【修709 假玩家客户端锚】客户端移除态清回 null（原理由直读）"
                                                + "｜id=" + e.getId() + "｜累计=" + c);
                            }
                        } catch (Throwable t) {
                            SilentWatch.note("FakeHolderClientAnchor.clearRemoval", t);
                        }
                    }
                    // 【修700】坐标是模型消失的第二条根因：表在、坐标 NaN 一样不渲染。
                    boolean changed = fixPosition(e, lv, id);
                    if (e.isInvisible()) {
                        e.setInvisible(false);
                        changed = true;
                        INVIS.incrementAndGet();
                        last = "清隐身 id=" + e.getId() + " uuid=" + id;
                        GuardEvents.reportThrottled("fakeHolderInvis:" + id,
                                "【修700 假玩家客户端锚】假玩家被置隐身 ⇒ 已恢复可见｜id=" + e.getId());
                    }
                    if (LocalPlayerReinsert.reinsertEntity(e, lv)) {
                        changed = true;
                        long c = REINSERTED.incrementAndGet();
                        last = "回插 id=" + e.getId() + " uuid=" + id;
                        GuardEvents.reportThrottled("fakeHolderClientAnchor:" + id,
                                "【修699 假玩家客户端锚】客户端实体表缺项 ⇒ 已把同一实例放回（不 new/不换 UUID）"
                                        + "｜id=" + e.getId() + "｜累计=" + c);
                    }
                    if (forRender && changed) {
                        RENDER_PIN.incrementAndGet();
                        last = "渲染前钉住 id=" + e.getId() + " uuid=" + id;
                        GuardEvents.reportThrottled("fakeHolderRenderPin:" + id,
                                "【修702 假玩家客户端锚】渲染帧前坐标/可见性已钉住｜id=" + e.getId()
                                        + "｜uuid=" + id);
                    }
                        // 【修704】段回调：对手在客户端副本上装自己的 levelCallback（01:56 局实证）⇒ 只记账；
                        //   客户端实体表仍由上面的 reinsertEntity 每 tick 补回。
                        try {
                            if (!com.terminalbane.core.CallbackGuard.callbackOk(e)) {
                                GuardEvents.reportThrottled("fakeClientCallback:" + id,
                                        "[修704 段回调] 假玩家客户端 levelCallback="
                                                + com.terminalbane.core.CallbackGuard.callbackClass(e)
                                                + "（非原版；客户端只记账，表仍每 tick 补）｜id=" + e.getId());
                            }
                        } catch (Throwable t) {
                            SilentWatch.note("FakeHolderClientAnchor.callback", t);
                        }
                } catch (Throwable t) {
                    MISS.incrementAndGet();
                    SilentWatch.note("FakeHolderClientAnchor.entry", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderClientAnchor.tick", t);
        }
    }

    /** 【修700】坐标恢复：优先服务端同 UUID 实例，其次上次好坐标，最后本地玩家附近。 */
    private static boolean fixPosition(Entity e, ClientLevel lv, UUID id) {
        try {
            double x = e.getX();
            double y = e.getY();
            double z = e.getZ();
            if (sane(x, y, z)) {
                LAST_GOOD.put(id, new double[]{x, y, z});
                return false;
            }
            double[] fb = LAST_GOOD.get(id);
            if (fb == null) {
                fb = serverPos(id);
            }
            if (fb == null && Minecraft.getInstance().player != null) {
                var p = Minecraft.getInstance().player;
                fb = new double[]{p.getX(), p.getY(), p.getZ()};
            }
            if (fb == null) {
                return false;
            }
            e.moveTo(fb[0], fb[1], fb[2], e.getYRot(), e.getXRot());
            LAST_GOOD.put(id, new double[]{fb[0], fb[1], fb[2]});
            POSFIX.incrementAndGet();
            last = "坐标复原 id=" + e.getId() + " uuid=" + id;
            GuardEvents.reportThrottled("fakeHolderPos:" + id,
                    "【修700 假玩家客户端锚】客户端坐标非法（NaN/哨兵）⇒ 已回安全坐标 ("
                            + String.format("%.1f", fb[0]) + "," + String.format("%.1f", fb[1])
                            + "," + String.format("%.1f", fb[2]) + ")｜id=" + e.getId());
            return true;
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderClientAnchor.fixPosition", t);
            return false;
        }
    }

    private static boolean sane(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && !(Math.abs(x + 999.0D) < 0.01D
                && Math.abs(y + 999.0D) < 0.01D
                && Math.abs(z + 999.0D) < 0.01D);
    }

    private static double[] serverPos(UUID id) {
        try {
            // 【修1033 · D4】裸靶不在 onlineSnapshot（只含 SPAWNED）⇒ 用 byUuid 三表兜底
            ServerPlayer sp = FakeHolderSpawner.byUuid(id);
            if (sp != null) {
                return new double[]{sp.getX(), sp.getY(), sp.getZ()};
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderClientAnchor.serverPos", t);
        }
        return null;
    }

    /** 自证行（GuardPulse 用）。 */
    public static String line() {
        return "假玩家客户端锚=捕" + CAPTURED.get() + "/插" + REINSERTED.get()
                + "/位" + POSFIX.get() + "/隐" + INVIS.get() + "/渲染钉" + RENDER_PIN.get()
                + "/死单" + DEATHLIST.get() + "/失" + MISS.get() + "（" + last + "）";
    }

    /** 测试/诊断用。 */
    public static int seenCount() {
        return SEEN.size();
    }
}
