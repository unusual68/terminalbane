package com.terminalbane.core;

import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修1016 · 身份三元组】把"这是谁"从**单源**（类名 / UUID 之一）改成**三取二**。
 *
 * <p>动机（11-29 10:55 局实锤）：对手模组把裸靶的 klass 指针换成 `ServerPlayer`、UUID 又换了一个，
 * 于是 `instanceof OwnedFakePlayer` 为假、UUID 查表也 miss ⇒ 我们把它当"真人"放行死亡。
 *
 * <p>本类给三条独立线索：**entity id**（换类/换 UUID 都不变）、**entity UUID**、**profile UUID**（档案）。
 * 任意两条对上即认人；类判据只当参考，不单独决定"是不是自己人"。
 */
public final class Identity {

    /** 一个实体的身份快照。 */
    public static final class Key {
        public final int id;
        public final UUID entityUuid;
        public final UUID profileUuid;
        public final String name;

        Key(int id, UUID entityUuid, UUID profileUuid, String name) {
            this.id = id;
            this.entityUuid = entityUuid;
            this.profileUuid = profileUuid;
            this.name = name;
        }
    }

    /** 已知的 UUID 别名对（entityUuid ↔ profileUuid），用于"换了 UUID 还认得"。 */
    private static final java.util.Map<UUID, Set<UUID>> ALIAS = new ConcurrentHashMap<UUID, Set<UUID>>();
    /** 【修1023】并查集/保根/退根兜底全部收进纯逻辑 {@link IdentityGraph}
     *  （旧实现在根变化后会让 CanonicalMap 已按旧根写入的键全部不可达——2026-11-29 审查 P0）。 */

    private Identity() {
    }

    public static Key of(Entity e) {
        if (e == null) {
            return null;
        }
        try {
            UUID eu = e.getUUID();
            UUID pu = null;
            if (e instanceof Player p) {
                try {
                    pu = p.getGameProfile() == null ? null : p.getGameProfile().getId();
                } catch (Throwable ignored) {
                    /* 允许：拿到不档案就当没有 */
                }
            }
            String nm = null;
            try {
                nm = e.getName().getString();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return new Key(e.getId(), eu, pu, nm);
        } catch (Throwable t) {
            SilentWatch.note("Identity.of", t);
            return null;
        }
    }

    /** 配对 UUID（任一方被换时，另一方仍可命中）。 */
    public static void alias(UUID a, UUID b) {
        try {
            if (a == null || b == null || a.equals(b)) {
                return;
            }
            ALIAS.computeIfAbsent(a, k -> ConcurrentHashMap.newKeySet()).add(b);
            ALIAS.computeIfAbsent(b, k -> ConcurrentHashMap.newKeySet()).add(a);
            IdentityGraph.alias(a, b);   // 【修1023】保根 + 退根兜底（不再让新 UUID 重根）
        } catch (Throwable t) {
            SilentWatch.note("Identity.alias", t);
        }
    }

    /** 【修1017/1023】规范 UUID：同一实体的所有别名归一到同一个键（写/查都用它）。 */
    public static UUID canonical(UUID id) {
        try {
            return IdentityGraph.canonical(id);
        } catch (Throwable t) {
            SilentWatch.note("Identity.canonical", t);
            return id;
        }
    }

    /**
     * 【修1023】读取侧：当前规范根 + 历史上被并入它的旧根（由 {@link IdentityGraph#readRoots} 给出）。
     * {@link CanonicalMap}/{@link CanonicalSet} 在当前根 miss 时用它兜底，保证换 UUID 后历史键仍可命中。
     */
    public static java.util.List<UUID> readRoots(UUID id) {
        try {
            return IdentityGraph.readRoots(id);
        } catch (Throwable t) {
            SilentWatch.note("Identity.readRoots", t);
            return java.util.Collections.singletonList(id);
        }
    }

    /** 两个 UUID 是不是同一实体（同一并查集根）。 */
    public static boolean sameGroup(UUID a, UUID b) {
        return IdentityGraph.sameGroup(a, b);
    }

    /** 这个 UUID 的所有已知别名（含自己）。 */
    public static Set<UUID> aliasesOf(UUID id) {
        if (id == null) {
            return Collections.emptySet();
        }
        Set<UUID> s = ALIAS.get(id);
        if (s == null) {
            return Collections.singleton(id);
        }
        Set<UUID> out = ConcurrentHashMap.newKeySet();
        out.add(id);
        out.addAll(s);
        return out;
    }

    /** 三取二：id / entityUuid / profileUuid 任意两条一致即认人。 */
    public static boolean same(Entity e, Key k) {
        if (e == null || k == null) {
            return false;
        }
        int hit = 0;
        try {
            if (e.getId() == k.id) {
                hit++;
            }
            UUID u = e.getUUID();
            if (u != null && (u.equals(k.entityUuid) || aliasesOf(k.entityUuid).contains(u))) {
                hit++;
            }
            if (e instanceof Player p && p.getGameProfile() != null) {
                UUID pu = p.getGameProfile().getId();
                if (pu != null && (pu.equals(k.profileUuid) || aliasesOf(k.profileUuid).contains(pu))) {
                    hit++;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("Identity.same", t);
            return false;
        }
        return hit >= 2;
    }

    public static String line() {
        return "身份别名=" + ALIAS.size() + "组｜" + IdentityGraph.line();
    }
}
