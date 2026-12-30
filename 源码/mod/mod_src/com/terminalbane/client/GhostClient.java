package com.terminalbane.client;

import java.util.Map;
import java.util.UUID;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;

/**
 * 【修945 / 修947】**客户端幻影**：把裸靶子显示出来（不依赖原版 PlayerInfo 链）。
 *
 * <p>做法：用 `RemotePlayer` 在客户端造一个"同 uuid / 同 entity id / 同坐标"的玩家实体塞进
 * `ClientLevel`。它的渲染走原版玩家渲染器（没有皮肤就用默认），瞄准/左键命中按 entity id 走，
 * 服务端解析到的仍是真裸靶子。
 *
 * <p>【修947】旧实现错在哪（01:27:25 那局，日志 `[修945 客户端幻影] 已生成` 之后照样看不见）：
 * <ol>
 *   <li>它反射调的是 `ClientLevel.m_104639_(Entity)` —— SRG 映射实测这个号是
 *       **tickNonPassenger（tick 分发）**，不是 addEntity（`srg_to_official_1.20.1.tsrg` 实测：
 *       `m_104639_ (Lnet/minecraft/world/entity/Entity;)V tickNonPassenger`）。调它只会 tick 一个
 *       根本没进世界的实体，**不会写 entityStorage** ⇒ 渲染遍历永远看不到它。
 *       反射 invoke 不抛异常 ⇒ 旧日志写"已生成"，是假自证。</li>
 *   <li>真正的入表口：`m_104739_(int, Entity)` = **private** addEntity、
 *       `m_104630_(int, AbstractClientPlayer)` = **public** addPlayer（原版
 *       `ClientPacketListener.handleAddPlayer` 最后一句就是 `level.addPlayer(id, rp)`，javap 实测）。</li>
 *   <li>进了实体表也还要看渲染集合：`ClientLevel.entitiesForRendering()` = `getEntities().getAll()`
 *       = `entityStorage` 的那一份（javap 实测），`LevelRenderer` 渲染实体时正是遍历它。
 *       所以"入表=是、渲染表=否"仍然是看不见。</li>
 * </ol>
 *
 * <p>本版：入表用**直调 public API**（`ClientLevel.addPlayer`，失败再 `putNonPlayerEntity`，
 * 最后兜底直插 `TransientEntitySectionStorage` 的登记口），入完**当场回读三项**再落日志：
 * `入表` / `渲染表` / `渲染器`，三项全"是"才写 `会画=是`。
 */
public final class GhostClient {

    private static final Map<Integer, RemotePlayer> GHOSTS =
            new java.util.concurrent.ConcurrentHashMap<Integer, RemotePlayer>();
    private static final java.util.concurrent.atomic.AtomicLong SPAWNED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修947】最后一次自证结论（`/tbk fake info` 之类可以直接读）。 */
    private static volatile String LAST = "-";

    private GhostClient() {
    }

    public static void spawn(UUID uuid, String name, int entityId,
                             double x, double y, double z, float yaw, float pitch) {
        try {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc == null ? null : mc.level;
            if (level == null || uuid == null) {
                return;
            }
            String nm = (name == null || name.isEmpty()) ? "裸靶子" : name;

            // ① 同 id 的实体已经在表里（原版 AddPlayer 成功，或上一次幻影还在）⇒ 只同步坐标，再复核渲染三项
            Entity present = null;
            try {
                present = level.getEntity(entityId);
            } catch (Throwable ignored) {
                /* 允许：取表失败按"没入表"处理 */
            }
            if (present != null && !present.isRemoved() && uuid.equals(present.getUUID())) {
                try {
                    present.moveTo(x, y, z, yaw, pitch);
                    present.setOldPosAndRot();
                    // 【修947】原版链路建出来的副本如果被别的模组写成隐形，这里拉回来 ——
                    //   "入表=是但隐形=是"同样是看不见，不能只报不修。
                    if (present.isInvisible()) {
                        present.setInvisible(false);
                    }
                } catch (Throwable ignored) {
                    /* 允许：坐标同步失败不影响"它已经在表里"这个事实 */
                }
                if (present instanceof RemotePlayer rp0) {
                    GHOSTS.put(Integer.valueOf(entityId), rp0);
                }
                report(mc, level, entityId, present, "沿用已有实体", uuid);
                return;
            }
            // 【修952】同 id 但 uuid 不同（对手换 uuid / 旧幻影）⇒ 先摘掉旧实体，否则它会永久留在
            //   ClientLevel 的实体表/渲染表里（只从 GHOSTS map 删没用）。
            if (present != null && !present.isRemoved()) {
                try {
                    level.removeEntity(entityId, Entity.RemovalReason.DISCARDED);
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("GhostClient.removeStale", t);
                }
            }

            // ② 自建一份客户端副本（位置/朝向与 AddPlayer 那时的服务端一致）
            RemotePlayer rp = GHOSTS.get(Integer.valueOf(entityId));
            if (rp == null || rp.isRemoved() || rp.level() != level || !uuid.equals(rp.getUUID())) {
                if (rp != null && !rp.isRemoved() && level.getEntity(entityId) == rp) {
                    try {
                        level.removeEntity(entityId, Entity.RemovalReason.DISCARDED);
                    } catch (Throwable ignored) {
                        /* 允许：旧幻影摘除失败不影响新实例入表 */
                    }
                }
                GHOSTS.remove(Integer.valueOf(entityId));
                rp = new RemotePlayer(level, new GameProfile(uuid, nm));
            }
            rp.setId(entityId);
            rp.moveTo(x, y, z, yaw, pitch);
            rp.setOldPosAndRot();
            try {
                if (rp.isInvisible()) {
                    rp.setInvisible(false);
                }
            } catch (Throwable ignored) {
                /* 允许：隐形位复位失败不影响入表 */
            }

            // ③ 入表：第一选择就是原版 handleAddPlayer 的那一句（直调，编译期映射，运行期由 reobf 落 SRG）
            boolean ok = false;
            String how = "addPlayer";
            try {
                level.addPlayer(entityId, rp);
                ok = level.getEntity(entityId) == rp;
            } catch (Throwable t) {
                com.terminalbane.core.GuardEvents.reportThrottled("ghostAdd947a:" + entityId,
                        "[修947 客户端幻影] addPlayer 抛异常｜id=" + entityId
                                + "｜" + t.getClass().getSimpleName() + "：" + t.getMessage());
            }
            if (!ok) {
                // addPlayer 与 putNonPlayerEntity 共用同一段私有 addEntity；这里换"非玩家口"再试一次
                // （有些模组只替换/拦其中一口）
                how = "putNonPlayerEntity";
                try {
                    level.putNonPlayerEntity(entityId, rp);
                    ok = level.getEntity(entityId) == rp;
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("GhostClient.putNonPlayerEntity", t);
                }
            }
            if (!ok) {
                // 最后兜底：绕开 EntityJoinLevelEvent，直接落 entityStorage 的登记口
                how = "直插entityStorage";
                ok = rawStorageInsert(level, rp);
            }
            if (ok) {
                GHOSTS.put(Integer.valueOf(entityId), rp);
                SPAWNED.incrementAndGet();
            }
            Entity now = null;
            try {
                now = level.getEntity(entityId);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            report(mc, level, entityId, now == null ? rp : now, ok ? how : "入表失败", uuid);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("GhostClient.spawn", t);
        }
    }

    /**
     * 【修947】三项回读，回答"客户端到底有没有这个实体、会不会渲染"。
     *
     * <ul>
     *   <li>**入表**：`level.getEntity(id) == 实例`（entityStorage 的 byId）；</li>
     *   <li>**渲染表**：`level.entitiesForRendering()` 里有它 —— `LevelRenderer` 渲染实体就遍历这一份；</li>
     *   <li>**渲染器**：`EntityRenderDispatcher.getRenderer(e)` 非空（`RemotePlayer` 应拿到 PlayerRenderer）。</li>
     * </ul>
     * 三项全"是"且没隐形，才写 `会画=是`。任何一项"否"都不算修好。
     */
    private static void report(Minecraft mc, ClientLevel level, int entityId, Entity e,
                               String how, UUID want) {
        boolean inTable = false;
        boolean inRender = false;
        boolean hasRenderer = false;
        boolean inPlayers = false;
        boolean invisible = true;
        String rendererName = "-";
        try {
            inTable = e != null && level.getEntity(entityId) == e;
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            if (e != null) {
                for (Entity other : level.entitiesForRendering()) {
                    if (other == e) {
                        inRender = true;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：渲染表读不到就按"否"报，不猜 */
        }
        try {
            EntityRenderDispatcher d = mc == null ? null : mc.getEntityRenderDispatcher();
            if (d != null && e != null) {
                Object r = d.getRenderer(e);
                hasRenderer = r != null;
                rendererName = r == null ? "-" : r.getClass().getSimpleName();
            }
        } catch (Throwable t) {
            rendererName = "异常:" + t.getClass().getSimpleName();
        }
        try {
            inPlayers = e != null && level.players().contains(e);
        } catch (Throwable ignored) {
            /* 允许 */
        }
        try {
            invisible = e != null && e.isInvisible();
        } catch (Throwable ignored) {
            /* 允许 */
        }
        boolean willDraw = inTable && inRender && hasRenderer && !invisible;
        String msg = "[修947 客户端幻影] 入表=" + yn(inTable)
                + "｜渲染表=" + yn(inRender)
                + "｜渲染器=" + (hasRenderer ? rendererName : "无")
                + "｜会画=" + yn(willDraw)
                + "｜玩家表=" + yn(inPlayers)
                + "｜隐形=" + yn(invisible)
                + "｜id=" + entityId
                + "｜uuid=" + (e == null ? "?" : String.valueOf(e.getUUID()))
                + "｜包uuid=" + String.valueOf(want)
                + "｜来源=" + how
                + "｜坐标=" + posOf(e);
        LAST = msg;
        // key 带上三个布尔：状态一变就立刻落一行（不会因为 10s 节流把"变成是"吞掉）
        com.terminalbane.core.GuardEvents.reportThrottled(
                "ghost947:" + entityId + ":" + inTable + ":" + inRender + ":" + hasRenderer, msg);
    }

    /**
     * 【修947】最后兜底：直接把实体塞进 `ClientLevel.entityStorage` 的登记口。
     *
     * <p>为什么要这一层：原版 `ClientLevel.addPlayer → 私有 addEntity` 第一步就发
     * `EntityJoinLevelEvent`，被别的模组取消时方法**静默 return**（没有返回值、没有日志）
     * ⇒ 前两步"没抛异常"但其实没入表。真正的登记收口是
     * `TransientEntitySectionManager.m_157653_(EntityAccess)`（本模组 `TransientEntityAddGuardMixin`
     * 就挂在这里，并且对 `RemotePlayer` 明确放行）。
     */
    private static boolean rawStorageInsert(ClientLevel level, Entity e) {
        try {
            if (level == null || e == null) {
                return false;
            }
            Object storage = null;
            for (Class<?> k = ClientLevel.class; k != null && storage == null; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    try {
                        f.setAccessible(true);
                        Object v = f.get(level);
                        if (v != null && v.getClass().getName().contains("TransientEntitySectionManager")) {
                            storage = v;
                            break;
                        }
                    } catch (Throwable ignored) {
                        /* 允许：单个字段读不到就继续找 */
                    }
                }
            }
            if (storage == null) {
                return false;
            }
            for (java.lang.reflect.Method m : storage.getClass().getMethods()) {
                if (m.getParameterCount() != 1) {
                    continue;
                }
                if (!"m_157653_".equals(m.getName()) && !"addEntity".equals(m.getName())) {
                    continue;
                }
                if (!m.getParameterTypes()[0].isAssignableFrom(e.getClass())) {
                    continue;
                }
                m.setAccessible(true);
                m.invoke(storage, e);
                return level.getEntity(e.getId()) == e;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("GhostClient.rawStorageInsert", t);
        }
        return false;
    }

    private static String yn(boolean v) {
        return v ? "是" : "否";
    }

    private static String posOf(Entity e) {
        try {
            return e == null ? "?" : String.format(java.util.Locale.ROOT, "%.1f,%.1f,%.1f",
                    e.getX(), e.getY(), e.getZ());
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 由读屏/自证调用：当前在册幻影数。 */
    public static int count() {
        int n = 0;
        for (RemotePlayer rp : GHOSTS.values()) {
            if (rp != null && !rp.isRemoved()) {
                n++;
            }
        }
        return n;
    }

    /** 【修947】最近一次自证结论（原样返回日志行）。 */
    public static String lastLine() {
        return LAST;
    }

    public static String line() {
        return "客户端幻影=生成" + SPAWNED.get() + "/在册" + count();
    }
}
