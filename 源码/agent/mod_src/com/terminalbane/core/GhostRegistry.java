package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
/** 【第32轮修245 拆巨石】幽灵域（原 Suppressor 幽灵区）：GHOSTS/GHOST_NAMES + rememberGhost/isClientGhostOnly/isGhostCandidate/activeCount/ghostNames。
 *  【审查P1-5】两张 UUID 键表统一换 CanonicalMap：写/查/删一律走规范根，修掉原先 6 处 canonical/raw 口径不一致。 */
public final class GhostRegistry {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");
    static final CanonicalMap<String> GHOST_NAMES = new CanonicalMap<String>();
    private GhostRegistry() {
    }
    // ==================================================================================
    /**
     * 为什么需要它：我们是“绕过正常移除路径”直接把实体从容器里摘掉的 ⇒ 服务端<b>不会</b>发
     * {@code ClientboundRemoveEntitiesPacket} ⇒ 客户端那边她的**模型 / 判定箱**还在。
     * 而“压制成功”后 LIST 里就删了、seal 也只活 30~60 秒 ⇒ 客户端那一下没清掉就再也没人清。
     * 所以在**登记 / 阶梯处理**时把 UUID 记进这份 10 分钟的名单里，专供客户端清除用。
     */
    static final CanonicalMap<Long> GHOSTS = new CanonicalMap<Long>();

    /** 热路径快速判空。 */
    public static boolean quickEmpty() {
        return GHOSTS.isEmpty();
    }

    /** 记一个“客户端可能还留着”的幽灵（10 分钟兜底；最多 128 条）。 */
    public static void rememberGhost(Entity e) {
        try {
            if (e == null) {
                return;
            }
            // 【2026-12-16】真玩家不登记幽灵：客户端按 UUID 哑火渲染/摘除会把真人弄没。
            if (BaneCore.isRealPlayer(e)) {
                return;
            }
            // 【修1282】掉落物/经验球不登记幽灵：它们被"摘一次"就是永久消失，客户端摘除等于把玩家
            //   刚要捡的东西弄没（实机：能捡超级史蒂夫的掉落物，别的都捡不起来）。
            if (e instanceof net.minecraft.world.entity.item.ItemEntity
                    || e instanceof net.minecraft.world.entity.ExperienceOrb) {
                return;
            }
            String nm = "";
            try {
                nm = e.getName() == null ? "" : e.getName().getString();
            } catch (Throwable ignored) {
                /* 允许：名字取不到就只按 UUID 记 */
            }
            rememberGhost(e.getUUID(), nm);
            // 【修653】单体幽灵只登记 UUID，不能升级为整类哑火。
            // 否则处决一只后，新生成的同类（不同 UUID）也会十分钟不可见。
            // 渲染入口直接查 isRememberedGhost；显式类型清场仍走 TypePurge 的独立授权。
        } catch (Throwable ignored) {
            /* 允许：记幽灵失败不能影响击杀/清理 */
        }
    }

    /** 【2026-10-25 修 外部生命实现 残影】实体已 unload/取不到对象时，仍要能按 UUID 让客户端清残留。 */
    public static void rememberGhost(UUID id, String name) {
        try {
            if (id == null) {
                return;
            }
            if (GHOSTS.size() >= 128 && !GHOSTS.containsKey(id)) {
                long now = TrustedClock.monoMillis();
                GHOSTS.entrySet().removeIf(en -> en.getValue() == null || now > en.getValue());
                if (GHOSTS.size() >= 128) {
                    return;
                }
            }
            GHOSTS.put(id, TrustedClock.monoMillis() + 600_000L); // 【审查P1-5】CanonicalMap 内部自动 canonical
            // 【第32轮修100】顺手记下显示名（客户端 Boss 条清道夫用；去色码在读取时做）
            if (name != null && !name.isEmpty()) {
                GHOST_NAMES.put(id, name); // 【审查P1-5】原先 raw 写、读取侧 canonical ⇒ 名字取不到；现在统一规范键
            }
        } catch (Throwable ignored) {
            /* 允许：记幽灵失败不能影响击杀/清理 */
        }
    }

    /** 【2026-10-25】纯幽灵名单的未过期条数：客户端扫描闸门不能只看 Suppressor.LIST，
     *  否则“只走 HealthOnlyAttack 钉死、没进压制名单”的目标永远触发不了客户端清理。 */
    public static int ghostCount() {
        int n = 0;
        long now = TrustedClock.monoMillis();
        try {
            for (Map.Entry<UUID, Long> en : GHOSTS.entrySet()) {
                Long until = en.getValue();
                if (until != null && now <= until) {
                    n++;
                } else {
                    GHOSTS.remove(en.getKey());
                }
            }
        } catch (Throwable ignored) {
            /* 允许：条数读不到就按 0 处理，客户端最多少扫一轮 */
        }
        return n;
    }

    /** 【修653】精确单体渲染判据，不继承同类型/同位置生成封印。 */
    public static boolean isRememberedGhost(UUID id) {
        if (id == null) {
            return false;
        }
        Long until = GHOSTS.get(id); // 【审查P1-5】CanonicalMap 内部自动 canonical
        if (until == null) {
            return false;
        }
        if (TrustedClock.monoMillis() <= until.longValue()) {
            return true;
        }
        GHOSTS.remove(id, until);
        GHOST_NAMES.remove(id);
        return false;
    }

    /** 第31轮修64：客户端清幽灵的判据 = 压制名单 ∪ 生成封印 ∪ 幽灵名单。 */
    /**
     * 【第31轮修69】**客户端幽灵清除专用判据：只认 UUID**。
     * <p>★绝对不能用 {@link #isSuppressed}（它含“同类型 + 半径 12 格”的生成封印）——
     * 那会把**玩家附近同类型的正常生物**也从客户端世界摘掉 ⇒ 客户端“隐身”
     *（服务端还在跑：照样打你、照样有碰撞）。“生成封印”只该用于「拒绝生成 / 插入闸门」。
     */
    public static boolean isClientGhostOnly(Entity e) {
        try {
            if (e == null || !BaneConfig.suppressKill) {
                return false;
            }
            // 【2026-12-16】玩家实体不走幽灵清除（任何真人 UUID 都不该被客户端摘掉/哑火）。
            if (e instanceof net.minecraft.world.entity.player.Player) {
                return false;
            }
            long now = TrustedClock.monoMillis();
            if (Suppressor.uuidHit(e, now)) {
                return true; // ① 压制名单里就是它（按 UUID）
            }
            // 【第32轮修228】② **类型**在案（类型清场/连坐）⇒ 客户端也不该留着它。
            // 为什么必须加：对手（外部生物模组）在客户端自己重建，**UUID 是新的** ⇒ 只按 UUID 永远匹配不上，
            // 于是“服务端没了、客户端模型还在”。
            if (Suppressor.typeBanned(e.getClass().getName())) {
                return true;
            }
            UUID id = e.getUUID();
            Long until = id == null ? null : GHOSTS.get(id); // 【审查P1-5】原 raw 读，写侧 canonical ⇒ 查不到；现统一规范键
            if (until == null) {
                return false;
            }
            if (now <= until) {
                return true; // ② 10 分钟幽灵名单（登记/阶梯处理时记下的那个 UUID）
            }
            GHOSTS.remove(id);
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 【第31轮修64/69】旧判据 = 压制（含生成封印）∪ 幽灵名单。
     * <p>⚠️ 它含“同类型 + 同位置”，**只能用于「拒绝生成 / 插入闸门」**，
     * 不要用于客户端清除（会让正常生物隐身）。
     */
    public static boolean isGhostCandidate(Entity e) {
        if (Suppressor.isSuppressed(e)) {
            return true;
        }
        try {
            UUID id = e == null ? null : e.getUUID();
            Long until = id == null ? null : GHOSTS.get(id); // 【审查P1-5】统一规范键
            if (until == null) {
                return false;
            }
            if (TrustedClock.monoMillis() <= until) {
                return true;
            }
            GHOSTS.remove(id);
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 当前压制名单大小（供控制台显示）。 */
    public static int activeCount() {
        return Suppressor.LIST.size();
    }

    /** 【第32轮修100】当前仍有效的"幽灵名"（已去色码；供客户端 Boss 条清道夫按名移除残留血条）。 */
    public static java.util.List<String> ghostNames() {
        java.util.List<String> out = new ArrayList<>();
        try {
            long now = TrustedClock.monoMillis();
            for (Map.Entry<UUID, Long> en : GHOSTS.entrySet()) {
                if (en.getValue() != null && now <= en.getValue()) {
                    String nm = GHOST_NAMES.get(en.getKey());
                    if (nm != null && !nm.isEmpty()) {
                        String clean = stripColors(nm);
                        if (!clean.isEmpty()) {
                            out.add(clean);
                        }
                    }
                } else {
                    // 【第32轮修108】顺手清理过期条目（防名单无限增长）
                    try {
                        GHOSTS.remove(en.getKey());
                        GHOST_NAMES.remove(en.getKey());
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 去掉 § 色码并 trim。 */
    private static String stripColors(String s) {
        try {
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\u00a7') {
                    i++;
                    continue;
                }
                sb.append(c);
            }
            return sb.toString().trim();
        } catch (Throwable ignored) {
            return s;
        }
    }


    /** 【修245】清除幽灵域（换世界/退出）。 */
    static void clearGhosts() {
        GHOSTS.clear();
        GHOST_NAMES.clear();
    }
}
