package com.terminalbane.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityAccess;

/**
 * 【20261222 · 建议 7.1】处决目标的**身份锚点**：按对象身份 + UUID 保存强引用。
 *
 * <p>对手模组会过滤读面（getEntities/getAllEntities/按 UUID 查表返回空）或重建实体表，
 * 只靠“查表看不见”会把残影误判成已死，也无法在服务端观察窗里找到漏网实例。锚点只在
 * {@link ErasedState#mark} / {@link NeutralizeSession} 成功时登记，TTL 10 分钟、全局上限
 * {@value #MAX}；它是**复核与再收容的线索**，绝不把锚点本身当成“还在世界里”的判据
 * （是否仍在表里仍由 {@link EntityTablePurge#directPresent} / {@link BaneCore#stillInLevel} 决定）。</p>
 */
public final class EntityAnchors {

    private static final long TTL_MS = 10L * 60L * 1000L;
    private static final int MAX = 2048;

    public static final class Anchor {
        public final Entity entity;
        public final EntityAccess access;
        public final UUID uuid;
        public final int entityId;
        public final String dim;
        public final String className;
        public final long capturedAtMs;
        public final long untilMs;

        Anchor(Entity entity, UUID uuid, int entityId, String dim, String className, long now) {
            this.entity = entity;
            this.access = entity;
            this.uuid = uuid;
            this.entityId = entityId;
            this.dim = dim;
            this.className = className;
            this.capturedAtMs = now;
            this.untilMs = now + TTL_MS;
        }
    }

    private static final Map<UUID, Anchor> BY_UUID = new ConcurrentHashMap<UUID, Anchor>();
    /** IdentityHashMap：不调用目标可能被覆写的 equals/hashCode。 */
    private static final IdentityHashMap<Entity, Anchor> BY_IDENTITY = new IdentityHashMap<Entity, Anchor>();
    private static volatile long lastCaptureMs;

    private EntityAnchors() {
    }

    /** 登记/刷新一个实体锚点；任何异常吞掉（锚点只是复核线索，不能影响处决链）。 */
    public static void capture(Entity e) {
        try {
            if (e == null) {
                return;
            }
            UUID raw = null;
            try {
                raw = e.getUUID();
            } catch (Throwable ignored) {
                /* 允许：UUID 被篡改时只保留身份表 */
            }
            UUID key = raw == null ? null : Identity.canonical(raw);
            int id = -1;
            try {
                id = e.getId();
            } catch (Throwable ignored) {
            }
            String dim = "";
            try {
                dim = e.level() == null ? "" : e.level().dimension().location().toString();
            } catch (Throwable ignored) {
            }
            long now = TrustedClock.monoMillis();
            Anchor a = new Anchor(e, key, id, dim, e.getClass().getName(), now);
            synchronized (BY_IDENTITY) {
                pruneLocked(now);
                if (key != null) {
                    BY_UUID.put(key, a);
                }
                BY_IDENTITY.put(e, a);
                if (BY_IDENTITY.size() > MAX) {
                    trimLocked(now);
                }
            }
            lastCaptureMs = now;
        } catch (Throwable t) {
            SilentWatch.note("EntityAnchors.capture", t);
        }
    }

    /** 当前未过期锚点快照（返回新列表；实体强引用仍由 Anchor 持有）。 */
    public static List<Anchor> snapshot() {
        List<Anchor> out = new ArrayList<Anchor>();
        try {
            long now = TrustedClock.monoMillis();
            synchronized (BY_IDENTITY) {
                pruneLocked(now);
                out.addAll(BY_IDENTITY.values());
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityAnchors.snapshot", t);
        }
        return out;
    }

    public static Anchor get(UUID id) {
        try {
            if (id == null) {
                return null;
            }
            Anchor a = BY_UUID.get(Identity.canonical(id));
            if (a == null) {
                return null;
            }
            if (TrustedClock.monoMillis() > a.untilMs) {
                forget(id, a.entity);
                return null;
            }
            return a;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 按身份（而不是 equals）判断是否是已登记锚点。 */
    public static boolean isRemembered(Entity e) {
        if (e == null) {
            return false;
        }
        synchronized (BY_IDENTITY) {
            return BY_IDENTITY.containsKey(e);
        }
    }

    public static void forget(UUID id, Entity entity) {
        try {
            if (id != null) {
                BY_UUID.remove(Identity.canonical(id));
            }
            if (entity != null) {
                synchronized (BY_IDENTITY) {
                    BY_IDENTITY.remove(entity);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void forget(Entity e) {
        if (e == null) {
            return;
        }
        try {
            UUID id = e.getUUID();
            forget(id, e);
        } catch (Throwable ignored) {
            synchronized (BY_IDENTITY) {
                BY_IDENTITY.remove(e);
            }
        }
    }

    public static void clearAll() {
        try {
            BY_UUID.clear();
            synchronized (BY_IDENTITY) {
                BY_IDENTITY.clear();
            }
        } catch (Throwable ignored) {
        }
    }

    public static int prune() {
        synchronized (BY_IDENTITY) {
            pruneLocked(TrustedClock.monoMillis());
            return BY_IDENTITY.size();
        }
    }

    public static int size() {
        synchronized (BY_IDENTITY) {
            return BY_IDENTITY.size();
        }
    }

    private static void pruneLocked(long now) {
        Iterator<Map.Entry<Entity, Anchor>> it = BY_IDENTITY.entrySet().iterator();
        while (it.hasNext()) {
            Anchor a = it.next().getValue();
            if (a == null || now > a.untilMs) {
                it.remove();
                if (a != null && a.uuid != null) {
                    BY_UUID.remove(a.uuid, a);
                }
            }
        }
    }

    private static void trimLocked(long now) {
        // 先删过期，再按最旧删除到上限。
        pruneLocked(now);
        while (BY_IDENTITY.size() > MAX) {
            Iterator<Map.Entry<Entity, Anchor>> it = BY_IDENTITY.entrySet().iterator();
            if (!it.hasNext()) {
                break;
            }
            Map.Entry<Entity, Anchor> en = it.next();
            it.remove();
            Anchor a = en.getValue();
            if (a != null && a.uuid != null) {
                BY_UUID.remove(a.uuid, a);
            }
        }
    }

    public static String line() {
        return "锚点=" + size() + "/上限" + MAX
                + "｜最近登记=" + (lastCaptureMs == 0L ? "-" : String.valueOf(lastCaptureMs));
    }
}
