package com.terminalbane.core.ledger;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修914】**断守卫适配器**（把"守卫集合"这件事通用化）。
 *
 * <p>对应形状：某类里有静态 {@code Set/Map/Collection}（字段或无参方法），里面装的是实体 id
 * 或"被硬移除"名单。原实现是点名 ds 的 `hardRemoved()`；现在只要**结构像**就写进去：
 * <ul>
 *   <li>{@code Set} ⇒ 把目标 id（Integer/Long/String/UUID/Entity 五型）加进去；</li>
 *   <li>{@code Map}（追踪表）⇒ 把目标键摘掉；</li>
 *   <li>{@code Collection} ⇒ 遍历元素，仅按公开实体身份匹配目标，不解析第三方隐藏对象。</li>
 * </ul>
 * 写完再 `setRemoved(DISCARDED)` + 清理容器，避免守卫下个 tick 把它重挂回来。
 */
public final class GuardSetAdapter implements LedgerAdapter {

    @Override
    public String name() {
        return "guard-set";
    }

    @Override
    public int priority() {
        return 10;
    }

    @Override
    public boolean applies(Entity target) {
        // 【修917】永不对"玩家/我方实体/我方 jar"出手（14:52 那局它把裸靶子自己摘掉了）
        if (!LedgerRegistry.mayTouch(target)) {
            return false;
        }
        ModuleIndex.JarModel m = ModuleIndex.of(target);
        if (m == null || !m.hasHooks()) {
            return false;
        }
        for (ModuleIndex.ClassModel c : m.classes) {
            for (ModuleIndex.Hook h : c.hooks) {
                if (h.kind == 0 || h.kind == 1) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean writeHealth(Entity target, float value, Player actor) {
        return false;   // 断守卫不改血
    }

    @Override
    public boolean kill(Entity target, Player actor) {
        ModuleIndex.JarModel m = ModuleIndex.of(target);
        if (m == null) {
            return false;
        }
        boolean fired = false;
        for (ModuleIndex.ClassModel c : m.classes) {
            if (c.ref == null || !Reflect.allowed(c.ref)) {
                continue;
            }
            for (ModuleIndex.Hook h : c.hooks) {
                // 【修1027 · P2-6】只写"语义上像守卫名单"的成员（11-27 P1-7 未闭环）：
                //   ModuleIndex 会把目标 jar 里任意 static Set/Collection/Map 都列成 hook，
                //   旧实现命中就写 ⇒ 往"已生成表/缓存/追踪表"里塞 id 或实例（误删/泄漏/重复处理），
                //   台账"已写入守卫名单"在多数命中里是假的。这里按成员名/类名收窄；判不了就不写。
                if (!guardLikeName(h.member, c.name)) {
                    continue;
                }
                try {
                    Object container = h.kind == 0
                            ? Reflect.staticField(c.ref, h.member)
                            : Reflect.callStatic(c.ref, h.member, null);
                    if (container instanceof Set<?> raw) {
                        @SuppressWarnings("unchecked")
                        Set<Object> set = (Set<Object>) raw;
                        // 【修917】只写元素类型匹配的 id（未知类型不写，防 ClassCastException 崩服）
                        if (Reflect.addId(set, target, h.elemType)) {
                            fired = true;
                        }
                    } else if (container instanceof Map<?, ?> rawMap) {
                        @SuppressWarnings("unchecked")
                        Map<Object, Object> map = (Map<Object, Object>) rawMap;
                        if (Reflect.removeId(map, target, h.elemType)) {
                            fired = true;
                        }
                    }
                } catch (Throwable ignored) {
                    /* 单个钩子失败不影响其它 */
                }
            }
        }
        if (fired) {
            try {
                target.setRemoved(Entity.RemovalReason.DISCARDED);
                if (target.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                    com.terminalbane.core.StoragePurger.purge(sl, target);
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            com.terminalbane.core.GuardEvents.reportThrottled("ledgerGuard:" + target.getUUID(),
                    "[修914 适配] guard-set 命中 ⇒ 已写入守卫名单并摘除｜目标="
                            + target.getName().getString());
            try {
                com.terminalbane.core.ActionLedger.cause("修914 通用适配", "guard-set",
                        target.getName().getString() + " id=" + target.getId());
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        return fired;
    }

    /** 【修1027】成员名/类名是否像"守卫/免疫/白名单/豁免"名单（保守放行 + 命中即写）。 */
    private static boolean guardLikeName(String member, String className) {
        try {
            String m = member == null ? "" : member.toLowerCase(java.util.Locale.ROOT);
            String c = className == null ? "" : className.toLowerCase(java.util.Locale.ROOT);
            String[] words = {"guard", "immune", "immun", "protect", "whitelist", "white_list",
                    "allowlist", "allow_list", "bypass", "exempt", "blacklist", "black_list",
                    "ignore", "held", "filter"};
            for (String w : words) {
                if (m.contains(w) || c.contains(w)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("GuardSetAdapter.guardLikeName", t);
            return false;   // 判不了 ⇒ 不写（宁可少写，不误写无关集合）
        }
    }

}
