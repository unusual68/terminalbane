package com.terminalbane.client;

import com.terminalbane.TerminalBaneMod;
import com.terminalbane.core.Reentry;
import com.terminalbane.core.RawEntity;
import com.terminalbane.core.RawIdentity;
import com.terminalbane.core.SilentWatch;
import com.terminalbane.entity.AnnihilationBeast;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntitySection;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.level.entity.TransientEntitySectionManager;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 【修725】客户端归零兽锚：清掉旧副本 + 把活副本补回 ClientLevel 三表。
 *
 * <p>本局实证（01:37）：对手模组之剑/狐狸剑打归零兽后，客户端同时留着 id=4/id=1738/id=1830 三份副本；
 * 旧副本 {@code removed=是/rr=DISCARDED/pos=NaN}，却仍出现在 {@code entitiesForRendering()}，
 * 被渲染裁决/兜底自绘当成归零兽；而活副本 id=1830 的 {@code byId/byUuid} 都是 MISS
 * （对手模组把客户端表掏空），于是 {@code get=diff}、碰撞箱/交互对不上。
 *
 * <p>做法：
 * <ol>
 *   <li>服务端 {@link AnnihilationBeast#clientViews()} 是权威：单机同 JVM，客户端直接读；</li>
 *   <li>客户端副本的 UUID/id 不在活名单、且已进移除态或坐标 NaN ⇒ 用 Reentry 包裹后
 *       {@code ClientLevel.removeEntity}（否则我们自己的 BeastWard 会拦掉清场）；</li>
 *   <li>活副本在 byId/byUuid/段/tick 里缺哪个补哪个；找不到客户端副本就按服务端身份新建一个
 *       （同一 UUID/id/type/坐标），保证渲染和碰撞箱有对象；</li>
 *   <li>无单机服务端（专用服）时不动作，避免用空名单误删。</li>
 * </ol>
 */
public final class BeastClientAnchor {

    private static long lastLogMs;
    private static final Set<String> LOGGED = new HashSet<String>();
    /** 【修727】id → 已创建的客户端镜像，避免“建了却没进列表”时每帧新建一只造成泄漏。 */
    private static final java.util.Map<Integer, Entity> GHOSTS = new java.util.HashMap<Integer, Entity>();

    private BeastClientAnchor() {
    }

    /** 渲染帧 START 调用（内部 50ms 节流）。 */
    public static void tick() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null || mc.player == null) {
                return;
            }
            if (mc.getSingleplayerServer() == null) {
                return; // 专用服：客户端读不到服务端 ACTIVE，别用空名单误删
            }
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastLogMs < 50L) {
                return;
            }
            lastLogMs = now;
            ClientLevel level = mc.level;
            List<AnnihilationBeast.ClientView> views = AnnihilationBeast.clientViews();
            // 【修728】只镜像与本客户端同维度的兽：服务端把 level 改到别的维度时，
            //   旧逻辑仍会在主世界画一只“服务端已经不在这个维度”的幽灵。
            if (!views.isEmpty()) {
                List<AnnihilationBeast.ClientView> sameDim = new ArrayList<AnnihilationBeast.ClientView>();
                net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> here = level.dimension();
                for (AnnihilationBeast.ClientView v : views) {
                    if (v.dimension != null && v.dimension.equals(here)) {
                        sameDim.add(v);
                    }
                }
                views = sameDim;
            }
            if (views.size() > 8) {
                views = views.subList(0, 8); // 单机正常只有 1～2 只；防止身份抖动时无限建镜像
            }
            Set<Integer> liveIds = new HashSet<Integer>();
            Set<UUID> liveUuids = new HashSet<UUID>();
            for (AnnihilationBeast.ClientView v : views) {
                liveIds.add(v.id);
                if (v.uuid != null) {
                    liveUuids.add(v.uuid);
                }
            }
            List<Entity> clients = new ArrayList<Entity>();
            for (Entity e : level.entitiesForRendering()) {
                if (e instanceof AnnihilationBeast) {
                    clients.add(e);
                }
            }
            // ① 清旧副本：不在活名单，且已经进移除态/坐标坏掉 ⇒ 允许它真正消失
            for (Entity e : clients) {
                int id = RawIdentity.rawId(e);
                UUID uuid = RawIdentity.rawUuid(e);
                boolean live = liveIds.contains(id) || (uuid != null && liveUuids.contains(uuid));
                // 【修727】服务端 healthy 名单是权威：不在名单就清（不再要求“已移除/NaN”，
                // 否则全知把 id 改来改去会留下一串“看着活着”的旧客户端副本）。
                if (!live) {
                    removeClient(level, e);
                }
            }
            GHOSTS.keySet().retainAll(liveIds);
            // ② 活副本：缺客户端对象就复用已建镜像/新建，缺表就补
            for (AnnihilationBeast.ClientView v : views) {
                Entity found = findClient(level, v);
                if (found == null) {
                    Entity cached = GHOSTS.get(v.id);
                    if (cached != null && cached.level() == level) {
                        found = cached;
                        ensureTables(level, found, v);
                    }
                }
                if (found == null) {
                    found = createGhost(level, v);
                    if (found != null) {
                        GHOSTS.put(v.id, found);
                    }
                }
                if (found != null) {
                    ensureTables(level, found, v);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BeastClientAnchor.tick", t);
        }
    }

    /** 兜底自绘/守卫用：这个客户端副本是否值得画（旧副本不画）。 */
    public static boolean isRenderable(Entity e) {
        try {
            if (!(e instanceof AnnihilationBeast)) {
                return false;
            }
            if (RawEntity.removal(e) != null) {
                return false;
            }
            if (!RawEntity.posFinite(e)) {
                return false;
            }
            // 单机：必须能在服务端活名单里找到；专用服没名单，放行。
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getSingleplayerServer() != null) {
                return AnnihilationBeast.isLiveEntity(e);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Entity findClient(ClientLevel level, AnnihilationBeast.ClientView v) {
        for (Entity e : level.entitiesForRendering()) {
            if (!(e instanceof AnnihilationBeast)) {
                continue;
            }
            int id = RawIdentity.rawId(e);
            UUID uuid = RawIdentity.rawUuid(e);
            if (id == v.id || (uuid != null && uuid.equals(v.uuid))) {
                return e;
            }
        }
        return null;
    }

    private static Entity createGhost(ClientLevel level, AnnihilationBeast.ClientView v) {
        try {
            EntityType<? extends net.minecraft.world.entity.monster.Monster> type =
                    TerminalBaneMod.ANNIHILATION_BEAST.get();
            if (type == null) {
                return null;
            }
            AnnihilationBeast ghost = new AnnihilationBeast(type, level);
            ghost.adoptClientIdentity(v.uuid, v.id, type, v.x, v.y, v.z, v.yRot, v.xRot);
            Reentry.enter();
            try {
                level.putNonPlayerEntity(v.id, ghost);
            } finally {
                Reentry.exit();
            }
            if (level.getEntity(v.id) != ghost) {
                insertDirect(level, ghost);
            }
            logOnce("create:" + v.id, "[修725 客户端锚] 客户端缺活副本 ⇒ 已按服务端身份新建 id=" + v.id
                    + " uuid=" + v.uuid);
            return ghost;
        } catch (Throwable t) {
            SilentWatch.note("BeastClientAnchor.createGhost", t);
            return null;
        }
    }

    private static void removeClient(ClientLevel level, Entity e) {
        try {
            int id = RawIdentity.rawId(e);
            Reentry.enter();
            try {
                level.removeEntity(id, Entity.RemovalReason.DISCARDED);
            } finally {
                Reentry.exit();
            }
            logOnce("remove:" + id, "[修725 客户端锚] 清掉旧归零兽副本 id=" + id
                    + "（removal=" + RawEntity.removal(e) + "）");
        } catch (Throwable t) {
            SilentWatch.note("BeastClientAnchor.removeClient", t);
        }
    }

    private static void ensureTables(ClientLevel level, Entity e, AnnihilationBeast.ClientView v) {
        try {
            // 【修728】先修“可见的活副本”本身：坐标被对手模组写到 -999/NaN、碰撞箱被清零、
            //   移除态被同步进来 —— 这三样都不会因为 byId 补好了而自己恢复。
            enforceLive(level, e, v);
            if (level.getEntity(v.id) == e && e.getUUID() != null && e.getUUID().equals(v.uuid)) {
                return;
            }
            // 先清掉旧的移除态（客户端副本可能被对手模组/服务端移除包写过）
            if (RawEntity.removal(e) != null) {
                Reentry.enter();
                try {
                    RawEntity.clearRemoval(e);
                } finally {
                    Reentry.exit();
                }
            }
            if (level.getEntity(v.id) != e) {
                insertDirect(level, e);
            }
            if (level.getEntity(v.id) != e) {
                // 表被换/拒收：用 putNonPlayerEntity 再试一次
                Reentry.enter();
                try {
                    level.removeEntity(v.id, Entity.RemovalReason.DISCARDED);
                    level.putNonPlayerEntity(v.id, e);
                } finally {
                    Reentry.exit();
                }
            }
            logOnce("repair:" + v.id, "[修725 客户端锚] 活副本补表 id=" + v.id
                    + "（" + (level.getEntity(v.id) == e ? "已同实例" : "仍不健康") + "）");
        } catch (Throwable t) {
            SilentWatch.note("BeastClientAnchor.ensureTables", t);
        }
    }

    /**
     * 【修728】客户端活副本的可见状态拉回服务端权威值。
     *
     * <p>本局（15:14–15:17）实证：对手模组的 ItemStars/VanillaEvent 把客户端副本
     * {@code moveTo(-999,-999,-999)}，随后原版段管理器报
     * {@code wasn't found in section ... (destroying due to DISCARDED)}；
     * 旧锚只在“身份/表缺失”时动手，坐标/移除态/碰撞箱坏了都不管 ⇒ 渲染与碰撞箱消失。
     */
    private static void enforceLive(ClientLevel level, Entity e, AnnihilationBeast.ClientView v) {
        try {
            if (!(e instanceof AnnihilationBeast beast) || v == null || v.type == null) {
                return;
            }
            if (RawEntity.removal(e) != null) {
                Reentry.enter();
                try {
                    RawEntity.clearRemoval(e);
                } finally {
                    Reentry.exit();
                }
                logOnce("rm:" + v.id, "[修728 客户端锚] 客户端副本被写移除态 ⇒ 已清回 id=" + v.id);
            }
            double[] p = RawEntity.pos(e);
            boolean bad = p == null || !RawEntity.posFinite(p[0], p[1], p[2])
                    || dist2(p[0], p[1], p[2], v.x, v.y, v.z) > 64.0D * 64.0D;
            if (bad) {
                Reentry.enter();
                try {
                    RawEntity.forcePos(e, v.x, v.y, v.z);
                    RawIdentity.restoreBox(e, v.type.getDimensions(), v.x, v.y, v.z);
                } finally {
                    Reentry.exit();
                }
                beast.syncClientPose(v.x, v.y, v.z);
                logOnce("pos:" + v.id, "[修728 客户端锚] 客户端副本坐标被改（"
                        + (p == null ? "?" : (p[0] + "," + p[1] + "," + p[2])) + "）⇒ 已拉回 id=" + v.id);
            } else {
                beast.syncClientPose(p[0], p[1], p[2]);
            }
            if (!RawIdentity.boxOk(e)) {
                Reentry.enter();
                try {
                    RawIdentity.restoreBox(e, v.type.getDimensions(), v.x, v.y, v.z);
                } finally {
                    Reentry.exit();
                }
                logOnce("box:" + v.id, "[修728 客户端锚] 客户端副本碰撞箱退化（零体积/NaN）⇒ 已重建 id=" + v.id);
            }
            // 【修729】回调里的段与实体当前段对不上时重绑：否则原版段管理器每帧
            //   "wasn't found in section ... (moving to ...)"，选择器/碰撞箱会间歇性丢。
            try {
                Object mgr = field(level, "entityStorage", "f_171631_");
                Object storage = mgr == null ? null : field(mgr, "sectionStorage", "f_157638_");
                if (mgr != null && storage != null) {
                    com.terminalbane.core.CallbackGuard.repair(mgr, storage, e);
                }
            } catch (Throwable t) {
                SilentWatch.note("BeastClientAnchor.realign", t);
            }
        } catch (Throwable t) {
            SilentWatch.note("BeastClientAnchor.enforceLive", t);
        }
    }

    private static double dist2(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    /** 直插 ClientLevel 的三表 + 段 + tick（不走可能被换的 ClientLevel 方法）。 */
    private static void insertDirect(ClientLevel level, Entity e) {
        try {
            Object manager = field(level, "entityStorage", "f_171631_");
            if (manager == null) {
                return;
            }
            // 【修728】字段修正：TransientEntitySectionManager 的 EntityLookup 是 f_157637_，
            //   旧代码写的是 f_157493_（PersistentEntitySectionManager.permanentStorage）⇒ 客户端
            //   byId/byUuid 从来没被真正补过；段存储/适配器同理。
            Object lookup = field(manager, "entityStorage", "f_157637_");
            Object storage = field(manager, "sectionStorage", "f_157638_");
            Object tick = field(level, "tickingEntities", "f_171630_");
            Object getter = field(manager, "entityGetter", "f_157640_");
            com.terminalbane.core.EntitySurface.alignAdapter(getter, lookup, storage);
            if (lookup != null) {
                Object byId = field(lookup, "byId", "f_156807_");
                Object byUuid = field(lookup, "byUuid", "f_156808_");
                if (byId instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap<?> map) {
                    @SuppressWarnings("unchecked")
                    it.unimi.dsi.fastutil.ints.Int2ObjectMap<Object> m =
                            (it.unimi.dsi.fastutil.ints.Int2ObjectMap<Object>) map;
                    m.put(RawIdentity.rawId(e), e);
                }
                if (byUuid instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> m = (Map<Object, Object>) map;
                    UUID u = RawIdentity.rawUuid(e);
                    if (u != null) {
                        m.put(u, e);
                    }
                }
            }
            // 段容器的 add 可能是“静默拒收”的代理：按实例验证，必要时换回原版 ClassInstanceMultiMap。
            com.terminalbane.core.EntitySurface.ensureSection(storage, e, Entity.class);
            if (tick instanceof EntityTickList t) {
                if (!t.contains(e)) {
                    t.add(e);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BeastClientAnchor.insertDirect", t);
        }
    }

    private static Object field(Object owner, String... names) {
        try {
            if (owner == null) {
                return null;
            }
            for (String n : names) {
                for (Class<?> c = owner.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField(n);
                        f.setAccessible(true);
                        return f.get(owner);
                    } catch (NoSuchFieldException ignored) {
                        /* 换下一个候选名/上一层 */
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BeastClientAnchor.field", t);
        }
        return null;
    }

    private static void logOnce(String key, String msg) {
        try {
            if (LOGGED.size() > 64) {
                LOGGED.clear();
            }
            if (LOGGED.add(key)) {
                com.terminalbane.core.GuardEvents.reportThrottled("beastClient:" + key, msg);
            }
        } catch (Throwable ignored) {
            /* 允许：日志失败不影响锚 */
        }
    }
}
