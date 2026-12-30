package com.terminalbane.core;

import com.terminalbane.core.ledger.ModuleIndex;
import com.terminalbane.core.ledger.Reflect;
import net.minecraft.world.entity.Entity;

import java.util.HashMap;
import java.util.Map;

/**
 * 【20261222 · 规则合规】通用“面板外血量”破防：只依据 {@link PanelDivergenceProbe} 的
 * 读数背离判据与目标模组自己的结构索引（静态 Map 血表），不写死任何第三方包名、类名、
 * 字段名或删除工具方法。只做“把静态血表里该实体的血量条目写 0/摘除”，不调用目标模组私有删除链。
 */
public final class PanelHealthBreaker {

    private PanelHealthBreaker() {
    }

    /** 额外前缀（可注入）；默认不预设任何厂商前缀。 */
    public static volatile String[] EXTRA_PREFIXES = new String[0];

    /** 【20261223-5】按目标节流的"通用静态血表扫描"：旧实现每次 writeZero/改血都遍历整个 jar 的类/hooks，
     *  钉血每 tick 调多次 ⇒ 单段 2977ms + 大量反射垃圾（GC 抖动）。2.5 秒一轮对"写 0"足够。 */
    private static final java.util.Map<String, Long> PANEL_AT =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final long PANEL_MIN_MS = 2500L;

    /** 是否属于“面板外血量”目标（读数背离或显式配置前缀）。 */
    static boolean isPanelHealthTarget(String className) {
        if (className == null) {
            return false;
        }
        if (PanelDivergenceProbe.isOffPanelClass(className)) {
            return true;
        }
        String[] extra = EXTRA_PREFIXES;
        if (extra != null) {
            for (String p : extra) {
                if (p != null && p.length() > 0 && className.startsWith(p)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 通用静态血表清理：在目标模组的结构索引里找“静态 Map 字段”，
     * 把键为该实体/UUID/运行时 id 的 Number 条目按原类型写零，非 Number 条目摘除。
     */
    private static boolean genericStrike(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            String pkey;
            try {
                java.util.UUID pu = e.getUUID();
                pkey = pu == null ? String.valueOf(System.identityHashCode(e)) : pu.toString();
            } catch (Throwable t) {
                pkey = String.valueOf(System.identityHashCode(e));
            }
            long pnow = TrustedClock.monoMillis();
            Long plast = PANEL_AT.get(pkey);
            if (plast != null && pnow - plast.longValue() < PANEL_MIN_MS) {
                return false;
            }
            if (PANEL_AT.size() > 256) {
                PANEL_AT.clear();
            }
            PANEL_AT.put(pkey, Long.valueOf(pnow));
            ModuleIndex.JarModel jm = ModuleIndex.of(e);
            if (jm == null) {
                return false;
            }
            boolean fired = false;
            Map<String, Integer> typeTally = new HashMap<String, Integer>();
            for (ModuleIndex.ClassModel cm : jm.classes) {
                if (cm.ref == null) {
                    continue;
                }
                for (ModuleIndex.Hook h : cm.hooks) {
                    if (h.kind != 0 || !Map.class.isAssignableFrom(h.rawType)) {
                        continue;
                    }
                    Object v = Reflect.staticField(cm.ref, h.member);
                    if (!(v instanceof Map<?, ?> raw)) {
                        continue;
                    }
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> m = (Map<Object, Object>) raw;
                    for (Object k : new Object[]{e, e.getUUID(), Integer.valueOf(e.getId()),
                            String.valueOf(e.getId())}) {
                        try {
                            if (!m.containsKey(k)) {
                                continue;
                            }
                            Object old = m.get(k);
                            if (old instanceof Number) {
                                Object z = NumZero.zeroLike(old);
                                if (z != null) {
                                    m.put(k, z);
                                    fired = true;
                                    typeTally.merge(NumZero.typeName(old), Integer.valueOf(1), Integer::sum);
                                }
                            } else {
                                m.remove(k);
                                fired = true;
                            }
                        } catch (Throwable ignored) {
                            /* 换下一个键 */
                        }
                    }
                }
            }
            if (fired) {
                GuardEvents.reportThrottled("panelHealthGeneric:" + e.getUUID(),
                        "[通用血表] 已在静态血表里把目标血量条目清零/摘除｜"
                                + e.getName().getString()
                                + (typeTally.isEmpty() ? "" : "｜写回类型=" + typeTally));
            }
            return fired;
        } catch (Throwable t) {
            SilentWatch.note("PanelHealthBreaker.genericStrike", t);
            return false;
        }
    }

    /** 完整破防入口：只走通用静态血表清理；真玩家（除自伤窗口）不碰。 */
    public static void strike(Entity e) {
        try {
            if (e == null || (BaneCore.isRealPlayer(e) && !SelfKillPass.active(e))) {
                return;
            }
            genericStrike(e);
        } catch (Throwable ignored) {
            /* 允许：旁路失败不影响主链 */
        }
    }

    /** 改血版本：同样走通用静态血表清理，不触发任何目标模组删除/自毁链。 */
    public static boolean zeroHealthOnly(Entity e) {
        try {
            if (e == null || (BaneCore.isRealPlayer(e) && !SelfKillPass.active(e))) {
                return false;
            }
            return genericStrike(e);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 兼容旧调用：不再按具体模组类型修表，统一返回 0（类型保护已由 NumZero 写入时保证）。 */
    public static int repairHealthMapTypes(Iterable<? extends Entity> entities) {
        return 0;
    }

    /** 兼容旧调用：客户端残影统一由 ClientGhostDrop 通用路径处理。 */
    public static boolean clientDelete(Entity e) {
        return false;
    }
}
