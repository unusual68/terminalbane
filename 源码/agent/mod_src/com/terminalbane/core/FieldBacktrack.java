package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1001】我方剑的"字段回溯"模式（对象：外部模组的 FieldModificationManager）。
 *
 * <p>对手的做法（已逆向确认）：把**全场静态非 final 字段**拍一次快照，剑一砍中就
 * {@code restoreAllField()} 把我们的静态状态全拉回加载时（空的）——我们的封杀/擦除/队列
 * 全被抹掉。本类做对称的事：
 *
 * <ol>
 *   <li><b>回溯</b>：剑每次命中前，把"上一次命中后"的静态状态恢复一遍，再拍新快照
 *       ⇒ 对手在两次出手之间做的回滚会被我们覆盖回来，且不会吞掉我们自己的新状态。</li>
 * </ol>
 *
 * <p>快照放在 {@link ThreadLocal} 里：对手只扫静态 {@code Field}，摸不到 ThreadLocal 内部的堆对象。
 */
public final class FieldBacktrack {

    /** 只守着"会被对手回滚、且回滚后会直接影响杀伤链"的类。 */
    private static final String[] GUARD = {
            "com.terminalbane.core.Suppressor",
            "com.terminalbane.core.HardBan",
            "com.terminalbane.core.ErasedState",
            "com.terminalbane.core.GhostRegistry",
            "com.terminalbane.core.Encounter",
            "com.terminalbane.core.RenderHazard",
            "com.terminalbane.core.TypePurge"
    };

    private static final ThreadLocal<Map<Field, Object>> SNAP =
            ThreadLocal.withInitial(HashMap::new);
    private static final AtomicLong REASSERT = new AtomicLong();
    private static final AtomicLong FIELDS = new AtomicLong();

    private FieldBacktrack() {
    }

    /** 剑命中前调用：先回溯上次快照，再把这次新写入的条目并进快照。 */
    public static void onSwordHit() {
        if (!BaneConfig.fieldBacktrack) {
            return;
        }
        try {
            // 【修1090】首刀保护：以前 SNAP 为空时 restore() 是空操作，紧接着 reopenSnapshot()
            //   把**对手刚回滚后的空状态**拍成基线 ⇒ 从此守的就是错的值。
            //   现在基线在首个服务端 tick（prime）就拍好；这里只补拍"还没拍过"的极端情况。
            if (SNAP.get().isEmpty()) {
                reopenSnapshot();
            }
            restore();
            mergeSnapshot();
            REASSERT.incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许：回溯失败不影响出刀 */
        }
    }

    /**
     * 【修1090】首个服务端 tick 拍基线：必须发生在任何战斗之前。
     * 幂等，重复调用不会覆盖已有基线。
     */
    public static void prime() {
        if (!BaneConfig.fieldBacktrack) {
            return;
        }
        try {
            if (SNAP.get().isEmpty()) {
                reopenSnapshot();
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 拍快照（每次出手后刷新一次）。 */
    private static void reopenSnapshot() {
        try {
            Map<Field, Object> fresh = new HashMap<Field, Object>();
            for (String cn : GUARD) {
                Class<?> c = Class.forName(cn, false, FieldBacktrack.class.getClassLoader());
                for (Field f : c.getDeclaredFields()) {
                    int m = f.getModifiers();
                    if (!Modifier.isStatic(m) || Modifier.isFinal(m)) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object v = f.get(null);
                        fresh.put(f, copy(v));
                    } catch (Throwable ignored) {
                        /* 允许：单字段失败跳过 */
                    }
                }
            }
            SNAP.set(fresh);
            FIELDS.set(fresh.size());
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /**
     * 【修1090】把当前状态**并进**快照，而不是替换快照。
     *
     * <p>旧版 {@code reopenSnapshot()} 是"清空重拍"：两次出刀之间我们新写进去的封杀条目、
     * 新登记的幽灵，在下一刀会被自己的回溯抹掉——等于替对手完成了一次 restoreAllField。
     * 现在容器只合并不删除；布尔量保留基线（抵抗被拨回 false）；数字取较大值（计数器只增）。
     */
    private static void mergeSnapshot() {
        try {
            Map<Field, Object> snap = SNAP.get();
            for (String cn : GUARD) {
                Class<?> c = Class.forName(cn, false, FieldBacktrack.class.getClassLoader());
                for (Field f : c.getDeclaredFields()) {
                    int m = f.getModifiers();
                    if (!Modifier.isStatic(m) || Modifier.isFinal(m)) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                        Object cur = f.get(null);
                        Object old = snap.get(f);
                        if (old == null) {
                            snap.put(f, copy(cur));
                            continue;
                        }
                        if (old instanceof Map && cur instanceof Map) {
                            for (Object k : ((Map) cur).keySet()) {
                                if (!((Map) old).containsKey(k)) {
                                    ((Map) old).put(k, ((Map) cur).get(k));
                                }
                            }
                        } else if (old instanceof Set && cur instanceof Set) {
                            ((Set) old).addAll((Set) cur);
                        } else if (old instanceof List && cur instanceof List) {
                            for (Object o : (List) cur) {
                                if (!((List) old).contains(o)) {
                                    ((List) old).add(o);
                                }
                            }
                        } else if (old instanceof Boolean) {
                            // 保留基线：对手最常见的动作就是把 true 拨成 false
                        } else if (old instanceof Integer && cur instanceof Integer) {
                            if (((Integer) cur).intValue() > ((Integer) old).intValue()) {
                                snap.put(f, cur);
                            }
                        } else if (old instanceof Long && cur instanceof Long) {
                            if (((Long) cur).longValue() > ((Long) old).longValue()) {
                                snap.put(f, cur);
                            }
                        }
                    } catch (Throwable ignored) {
                        /* 允许：单字段失败跳过 */
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 把上一次快照写回去（保持容器对象身份：clear+addAll/putAll）。 */
    private static void restore() {
        Map<Field, Object> snap = SNAP.get();
        if (snap.isEmpty()) {
            return;
        }
        for (Map.Entry<Field, Object> en : snap.entrySet()) {
            Field f = en.getKey();
            try {
                int m = f.getModifiers();
                if (!Modifier.isStatic(m)) {
                    continue;
                }
                Object want = copy(en.getValue());
                f.setAccessible(true);
                Object cur = null;
                try {
                    cur = f.get(null);
                } catch (Throwable ignored) {
                    /* 允许：拿不到旧值就直接 set */
                }
                if (cur instanceof Map && want instanceof Map) {
                    // 【修1090】只补缺失键，不 clear：战斗中我们刚写进去的封杀条目不能被自己抹掉。
                    for (Object k : ((Map) want).keySet()) {
                        if (!((Map) cur).containsKey(k)) {
                            ((Map) cur).put(k, ((Map) want).get(k));
                        }
                    }
                } else if (cur instanceof Set && want instanceof Set) {
                    ((Set) cur).addAll((Set) want);
                } else if (cur instanceof List && want instanceof List) {
                    for (Object o : (List) want) {
                        if (!((List) cur).contains(o)) {
                            ((List) cur).add(o);
                        }
                    }
                } else if (Modifier.isFinal(m)) {
                    // final 且不是容器：不硬写（避免把对手的"final 硬写"路数抄成新事故）
                } else {
                    f.set(null, want);
                }
            } catch (Throwable ignored) {
                /* 允许：单字段失败跳过 */
            }
        }
    }

    /** 深拷贝"可回溯"的值：容器拷一层（对手也只做到这一层）。 */
    private static Object copy(Object v) {
        try {
            if (v instanceof Map<?, ?> m) {
                return new LinkedHashMap<Object, Object>(m);
            }
            if (v instanceof Set<?> s) {
                return new HashSet<Object>(s);
            }
            if (v instanceof List<?> l) {
                return new ArrayList<Object>(l);
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return v;
    }

    public static String line() {
        return "字段回溯=" + (BaneConfig.fieldBacktrack ? "开" : "关") + "/回溯" + REASSERT.get()
                + "/守" + FIELDS.get();
    }
}
