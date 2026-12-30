package com.terminalbane.client;

import com.terminalbane.core.CallbackGuard;
import com.terminalbane.core.FakeHolderSpawner;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.RawEntity;
import com.terminalbane.core.SilentWatch;
import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.UnsafeKit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.ChunkStatus;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修704】**渲染裁决取证**：一行回答“这一帧提交了没有、被哪道门挡了”。
 *
 * <p>修703 的 probe 有两个判据写错：① 反射官方名（运行期是 SRG）⇒ {@code renderer=- / rendered=-}；
 * ② 把 {@code byId} 与 {@code byUuid} 合成一个布尔 ⇒ UUID 被换就误报 {@code 表=MISS}。
 * 本版：渲染器改**直调**、表拆开、并补上 {@code should=}（用 {@code levelRenderer.getFrustum()} 真判一次）、
 * {@code 回调=}（段回调是不是原版）、{@code 兜底=}（补画/无基线）以及**归零兽**客户端实例。
 *
 * <p>只读：不修任何东西。
 */
public final class FakeHolderRenderProbe {

    /** 取证轮次（自证）。 */
    public static final AtomicLong ROUNDS = new AtomicLong();
    /** 归零兽探测轮次（自证：证明 beast 也被看过）。 */
    public static final AtomicLong BEAST_ROUNDS = new AtomicLong();
    private static volatile String verdict = "-";
    private static volatile Field renderedField;
    private static volatile boolean renderedResolved;
    private static long last;

    private FakeHolderRenderProbe() {
    }

    /** 客户端每帧调用（内部 2 秒节流）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - last < 2000L) {
                return;
            }
            last = now;
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null || mc.player == null) {
                return;
            }
            if (FakeHolderSpawner.removing()) {
                return;
            }
            List<Entity> fakes = fakes(mc);
            if (!fakes.isEmpty()) {
                ROUNDS.incrementAndGet();
                for (Entity e : fakes) {
                    try {
                        GuardEvents.reportThrottled("fhRenderProbe:" + e.getId(),
                                "[修704 渲染裁决] " + probe(mc, e, "假玩家"));
                    } catch (Throwable t) {
                        SilentWatch.note("FakeHolderRenderProbe.one", t);
                    }
                }
            }
            List<Entity> beasts = beasts(mc);
            if (!beasts.isEmpty()) {
                BEAST_ROUNDS.incrementAndGet();
                for (Entity e : beasts) {
                    try {
                        GuardEvents.reportThrottled("beastRenderProbe:" + e.getId(),
                                "[修704 渲染裁决] " + probe(mc, e, "归零兽"));
                    } catch (Throwable t) {
                        SilentWatch.note("FakeHolderRenderProbe.beast", t);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderProbe.tick", t);
        }
    }

    /** 当前在册假玩家的客户端实例（按引用去重）。 */
    public static List<Entity> fakes(Minecraft mc) {
        List<Entity> out = new ArrayList<Entity>();
        try {
            if (mc == null || mc.level == null) {
                return out;
            }
            ClientLevel lv = mc.level;
            IdentityHashMap<Entity, Boolean> seen = new IdentityHashMap<Entity, Boolean>();
            for (AbstractClientPlayer p : lv.players()) {
                if (p != null && ours(p) && seen.put(p, Boolean.TRUE) == null) {
                    out.add(p);
                }
            }
            for (Entity e : lv.entitiesForRendering()) {
                if (e != null && ours(e) && seen.put(e, Boolean.TRUE) == null) {
                    out.add(e);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderProbe.fakes", t);
        }
        return out;
    }

    /** 客户端归零兽实例（单人/本地服务端里 activeCount>0 才探测，避免退场后刷屏）。 */
    public static List<Entity> beasts(Minecraft mc) {
        List<Entity> out = new ArrayList<Entity>();
        try {
            if (mc == null || mc.level == null) {
                return out;
            }
            if (com.terminalbane.entity.AnnihilationBeast.activeCount() <= 0) {
                return out; // 已退场：不再探测（否则“用户送走了但它还在客户端”会被误报成问题）
            }
            for (Entity e : mc.level.entitiesForRendering()) {
                if (e != null && isBeast(e)) {
                    out.add(e);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderProbe.beasts", t);
        }
        return out;
    }

    /** 是不是我方在册假玩家（真·假玩家 + 外观假人）。 */
    public static boolean ours(Entity e) {
        try {
            if (e == null || e.getUUID() == null) {
                return false;
            }
            return FakeHolderSpawner.isSpawned(e.getUUID()) || FakeHolderSpawner.isSpawnedVisual(e.getUUID());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 探针要看的对象：在册假玩家 + 归零兽。 */
    public static boolean watched(Entity e) {
        return ours(e) || isBeast(e);
    }

    public static boolean isBeast(Entity e) {
        try {
            return e != null && "com.terminalbane.entity.AnnihilationBeast".equals(e.getClass().getName());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 一行取证。 */
    private static String probe(Minecraft mc, Entity e, String kind) {
        StringBuilder b = new StringBuilder(360);
        b.append("[").append(kind).append("] id=").append(e.getId()).append(" class=").append(e.getClass().getName());
        // ① 表/列表
        b.append("｜表=").append(inTable(mc, e));
        b.append("｜列表=").append(inRendering(mc, e) ? "in" : "OUT");
        b.append("｜get=").append(sameById(mc, e));
        // ② 坐标 / 移除态 / 可见性 / 第三方死亡名单
        double[] p = pos(e);
        b.append("｜pos=").append(num(p[0])).append(',').append(num(p[1])).append(',').append(num(p[2]));
        b.append('/').append(finite(p) ? "ok" : "BAD");
        b.append("｜removed=").append(str(e.isRemoved())).append("/rr=").append(rr(e));
        b.append("｜隐=").append(e.isInvisible() ? "隐" : "显");
        b.append("｜死单=").append(deathList(e));
        // ③ 区块门
        try {
            BlockPos bp = e.blockPosition();
            b.append("｜块=").append(bp.getX()).append(',').append(bp.getY()).append(',').append(bp.getZ());
            b.append("｜越界=").append(mc.level.isOutsideBuildHeight(bp.getY()));
            int cx = bp.getX() >> 4;
            int cz = bp.getZ() >> 4;
            b.append("｜区块=").append(mc.level.getChunk(cx, cz, ChunkStatus.FULL, false) != null);
        } catch (Throwable t) {
            b.append("｜区块=?");
        }
        // ④ 宿主 + 段回调
        b.append("｜宿主=").append(host(mc, e));
        b.append("｜回调=").append(CallbackGuard.callbackClass(e));
        // ⑤ 事件 / 兜底（上一帧）
        b.append("｜Pre=").append(FakeHolderFallbackRender.wasRendered(e) ? "提交" : "未到")
                .append('/').append(FakeHolderFallbackRender.wasCanceled(e) ? "取消" : "未取消");
        b.append("｜兜底=画").append(FakeHolderFallbackRender.SELF_DRAW.get())
                .append("/无基线").append(FakeHolderFallbackRender.NO_BASELINE.get())
                .append("/画败").append(FakeHolderFallbackRender.DRAW_FAIL.get());
        b.append("｜守护=").append(FakeHolderRenderGuard.line());
        // ⑥ 只读第三方判据（类存在才采）
        String line = b.toString();
        verdict = verdictOf(mc, e);
        return line + "｜判读=" + verdict;
    }

    /** 把“这一帧到底怎么了”归成一个可读结论（给下一局一眼定位）。 */
    private static String verdictOf(Minecraft mc, Entity e) {
        try {
            if (!inRendering(mc, e)) {
                return "未提交（不在 entitiesForRendering）";
            }
            if (FakeHolderFallbackRender.wasCanceled(e)) {
                return "提交被否决（RenderLivingEvent.Pre 被取消）";
            }
            if (!FakeHolderFallbackRender.wasRendered(e)) {
                return "未提交（渲染事件没到达 ⇒ 被 shouldRender/区块门挡；兜底自绘应已接手）";
            }
            return "提交了（原版已画；若仍不可见则查渲染器/顶点源/贴图）";
        } catch (Throwable t) {
            return "判读失败";
        }
    }

    /**
     * 表：byId / byUuid 分开报（修703 把两者合并 ⇒ UUID 被换就误报 MISS）。
     *
     * <p>【修709】修704 把这两个字段直接读在 {@code entityStorage}（{@code TransientEntitySectionManager}）上，
     * 但 {@code byId/byUuid} 实际在它的 {@code visibleEntityStorage}（{@code EntityLookup}，{@code f_157494_}）里。
     * {@code getDeclaredField} 找不到 ⇒ 返回 null ⇒ **每局都误报 MISS**；
     * 而同一行的 {@code get=same} 走 {@code ClientLevel.getEntity(id)} 查的正是同一张 byId 表
     * （本局 18:01:49–18:06 同时出现 {@code byId=MISS} 与 {@code get=same}，自相矛盾）。
     */
    private static String inTable(Minecraft mc, Entity e) {
        try {
            Object mgr = field(mc.level, "f_171631_", "entityStorage");
            if (mgr == null) {
                return "?mgr";
            }
            // 【修728】ClientLevel 的 entityStorage 是 TransientEntitySectionManager：
            //   byId/byUuid 在它的 f_157637_(entityStorage) 里；旧代码读 f_157494_
            //   （那是 PersistentEntitySectionManager.visibleEntityStorage）⇒ 每局误报 MISS。
            Object lookup = field(mgr, "f_157637_", "entityStorage");
            if (lookup == null) {
                lookup = field(mgr, "f_157494_", "visibleEntityStorage");
            }
            if (lookup == null) {
                lookup = mgr; // 兼容某些版本的直接字段布局；拿不到就退回旧路径（宁可读到 MISS 也不丢整行）
            }
            Object byId = field(lookup, "byId", "f_156807_");
            Object byUuid = field(lookup, "byUuid", "f_156808_");
            boolean idOk = byId instanceof Map && ((Map<?, ?>) byId).get(Integer.valueOf(e.getId())) == e;
            boolean uuidOk = byUuid instanceof Map && ((Map<?, ?>) byUuid).get(e.getUUID()) == e;
            return "byId=" + (idOk ? "ok" : "MISS") + "/byUuid=" + (uuidOk ? "ok" : "MISS");
        } catch (Throwable t) {
            return "?";
        }
    }

    private static boolean inRendering(Minecraft mc, Entity e) {
        try {
            for (Entity x : mc.level.entitiesForRendering()) {
                if (x == e) {
                    return true;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderRenderProbe.inRendering", t);
        }
        return false;
    }

    private static String sameById(Minecraft mc, Entity e) {
        try {
            return mc.level.getEntity(e.getId()) == e ? "same" : "diff";
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String rr(Entity e) {
        try {
            Object r = RawEntity.removal(e);
            return r == null ? "null" : String.valueOf(r);
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String deathList(Entity e) {
        try {
            return com.terminalbane.core.KillStateTable.isErased(e) ? "死" : "活";
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String host(Minecraft mc, Entity e) {
        try {
            net.minecraft.client.renderer.entity.EntityRenderDispatcher erd = mc.getEntityRenderDispatcher();
            String dispCls = erd == null ? "null" : erd.getClass().getName();
            String r = "-";
            try {
                // 直调（编译期 remap 到 m_114382_）；修703 用反射官方名恒 null
                Object renderer = erd == null ? null : erd.getRenderer(e);
                r = renderer == null ? "null" : renderer.getClass().getName();
            } catch (Throwable ignored) {
                /* 允许：渲染器判读失败只写 ? */
            }
            StringBuilder b = new StringBuilder(200);
            b.append("disp=").append(dispCls).append("｜renderer=").append(r);
            b.append("｜lr=").append(mc.levelRenderer == null ? "null" : mc.levelRenderer.getClass().getName());
            b.append("｜gr=").append(mc.gameRenderer == null ? "null" : mc.gameRenderer.getClass().getName());
            b.append("｜mc=").append(mc.getClass().getName());
            b.append("｜conn=").append(mc.getConnection() == null ? "null" : mc.getConnection().getClass().getName());
            b.append("｜buffer=").append(bufferClass(mc));
            b.append("｜should=").append(shouldRender(mc, erd, e));
            b.append("｜rendered=").append(renderedEntities(mc));
            return b.toString();
        } catch (Throwable t) {
            return "宿主?";
        }
    }

    /** 用当前帧的 frustum 真判一次 {@code shouldRender}（把“被 shouldRender 挡”与“事件被取消”分开）。 */
    private static String shouldRender(Minecraft mc, net.minecraft.client.renderer.entity.EntityRenderDispatcher erd, Entity e) {
        try {
            if (erd == null || mc.levelRenderer == null) {
                return "?";
            }
            net.minecraft.client.renderer.culling.Frustum frustum = mc.levelRenderer.getFrustum();
            if (frustum == null) {
                return "?frustum";
            }
            double[] p = pos(e);
            return erd.shouldRender(e, frustum, p[0], p[1], p[2]) ? "true" : "false";
        } catch (Throwable t) {
            return "err:" + t.getClass().getSimpleName();
        }
    }

    private static String bufferClass(Minecraft mc) {
        try {
            Object b = mc.renderBuffers().bufferSource();
            return b == null ? "null" : b.getClass().getName();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String renderedEntities(Minecraft mc) {
        try {
            if (!renderedResolved) {
                renderedResolved = true;
                for (String n : new String[]{"renderedEntities", "f_109597_"}) {
                    try {
                        Field f = mc.levelRenderer.getClass().getDeclaredField(n);
                        f.setAccessible(true);
                        renderedField = f;
                        break;
                    } catch (Throwable ignored) {
                        /* 试下一个候选名 */
                    }
                }
            }
            if (renderedField == null) {
                return "-";
            }
            return String.valueOf(renderedField.getInt(mc.levelRenderer));
        } catch (Throwable t) {
            return "?";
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
            SilentWatch.note("FakeHolderRenderProbe.field", t);
        }
        return null;
    }

    private static double[] pos(Entity e) {
        try {
            return new double[]{e.getX(), e.getY(), e.getZ()};
        } catch (Throwable t) {
            return new double[]{Double.NaN, Double.NaN, Double.NaN};
        }
    }

    private static boolean finite(double[] p) {
        return p != null && Double.isFinite(p[0]) && Double.isFinite(p[1]) && Double.isFinite(p[2]);
    }

    private static String num(double v) {
        return Double.isFinite(v) ? String.format("%.1f", v) : String.valueOf(v);
    }

    private static String str(boolean b) {
        return b ? "是" : "否";
    }

    /** 自证行（GuardPulse 用）。 */
    public static String line() {
        return "渲染裁决=轮" + ROUNDS.get() + "/兽" + BEAST_ROUNDS.get()
                + (verdict.equals("-") ? "" : "（" + verdict + "）");
    }
}
