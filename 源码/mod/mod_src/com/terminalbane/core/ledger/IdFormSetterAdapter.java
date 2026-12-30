package com.terminalbane.core.ledger;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.Map;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修943/修947】**"实体 + 数值" 型血量写入器**（反编译实证：绿虫子 / accelerator 的 ICU）。
 *
 * <p>实机反编译（`accelerator_mod` 0.0.6f，`com.pillow.accelerator.common.main.map.ICU`）：
 * <pre>
 * public static float obtaining(Entity, int, Form, float)   // ★是 getter★：读三个 blob 投票，参数 float 只是缺省值
 * public static void  preInit(Entity, float max, float health)  // ★无守卫的真写入器★：重建三个 blob
 * public static void  altering(Entity, float, long token)    // 半守卫：StackGuard 只允许 ICU/GreenSilverfish 直呼
 * public static long  getToken(Entity)
 * </pre>
 *
 * <p>【修947 的血案】旧实现把 {@code obtaining} 当 setter 调 ⇒ 它**只读不写**，
 * 返回后值没变，但适配器照样打"已写入" ⇒ 假成功。现在：
 * <ol>
 *   <li>只认**真写入器**：`(Entity, float max, float health)` 的 preInit 形状，或 `(Entity, float, long token)` 的 altering 形状；</li>
 *   <li>写后**读回校验**（`getHealth()`，绿虫子重写过它，读的就是 ICU 存储）；读回不等于目标值 ⇒ 返回 false，不许假成功；</li>
 *   <li>`obtaining` 只用于读回，绝不作为写入路径；</li>
 *   <li>不写死任何模组名 —— 全部按参数形状 + 方法名词根找。</li>
 * </ol>
 */
public final class IdFormSetterAdapter implements LedgerAdapter {

    private static final java.util.concurrent.atomic.AtomicLong HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    /** 按目标类缓存"用哪个方法写"（找不到也缓存，避免每次攻击都扫 jar）。 */
    private static final Map<Class<?>, Plan> PLANS =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, Plan>();

    private static volatile long plansEpoch = -1L;

    private static void freshen() {
        // 【修1097】换类后旧类的 Method 对不上新对象 ⇒ 计划表整体失效重建
        long ep = com.terminalbane.core.SwapEpoch.get();
        if (ep != plansEpoch) {
            PLANS.clear();
            plansEpoch = ep;
        }
    }

    /** 一次解析出来的写入计划。 */
    private static final class Plan {
        static final Plan NONE = new Plan(null, null, null);
        /** (Entity, float max, float health) —— preInit 形状。 */
        final Method init;
        /** (Entity, float value, long token) —— altering 形状。 */
        final Method alter;
        /** (Entity) -> long —— getToken 形状。 */
        final Method token;

        Plan(Method init, Method alter, Method token) {
            this.init = init;
            this.alter = alter;
            this.token = token;
        }
    }

    @Override
    public String name() {
        return "id-form-setter";
    }

    @Override
    public int priority() {
        return 27;
    }

    @Override
    public boolean applies(Entity target) {
        try {
            return LedgerRegistry.mayTouch(target) && plan(target) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean writeHealth(Entity target, float value, Player actor) {
        return apply(target, Math.max(0.0F, value), false);
    }

    @Override
    public boolean kill(Entity target, Player actor) {
        boolean ok = apply(target, 0.0F, true);
        if (ok) {
            try {
                target.setRemoved(Entity.RemovalReason.DISCARDED);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        }
        return ok;
    }

    // ── 解析 ────────────────────────────────────────────────────────

    private static Plan plan(Entity target) {
        if (target == null) {
            return null;
        }
        Class<?> c = target.getClass();
        freshen();   // 【修1097】换类纪元校验
        Plan cached = PLANS.get(c);
        if (cached != null) {
            return cached == Plan.NONE ? null : cached;
        }
        Plan p = scan(target);
        PLANS.put(c, p == null ? Plan.NONE : p);
        return p;
    }

    private static Plan scan(Entity target) {
        try {
            ModuleIndex.JarModel m = ModuleIndex.of(target);
            if (m == null) {
                return null;
            }
            Method init = null;
            int initScore = 0;
            Method alter = null;
            int alterScore = 0;
            Method token = null;
            int tokenScore = 0;
            for (ModuleIndex.ClassModel cm : m.classes) {
                if (cm.ref == null || !Reflect.allowed(cm.ref)) {
                    continue;
                }
                Method[] methods;
                try {
                    methods = cm.ref.getDeclaredMethods();
                } catch (Throwable t) {
                    // 【修954】一个类的签名解析失败（缺可选依赖/客户端类）不许拖垮整包扫描。
                    continue;
                }
                for (Method mm : methods) {
                    if (!Modifier.isStatic(mm.getModifiers())) {
                        continue;
                    }
                    Class<?>[] pt = mm.getParameterTypes();
                    if (pt.length == 3 && accepts(pt[0], target) && isFloat(pt[1]) && isFloat(pt[2])) {
                        int sc = score(mm.getName(), "preinit", "init", "set", "restore", "write", "apply", "health");
                        if (sc > initScore) {
                            initScore = sc;
                            init = mm;
                        }
                    } else if (pt.length == 3 && accepts(pt[0], target) && isFloat(pt[1]) && isLong(pt[2])) {
                        int sc = score(mm.getName(), "alter", "force", "set", "write", "apply", "update", "damage");
                        if (sc > alterScore) {
                            alterScore = sc;
                            alter = mm;
                        }
                    } else if (pt.length == 1 && accepts(pt[0], target) && isLong(mm.getReturnType())) {
                        int sc = score(mm.getName(), "token", "key", "secret", "sign");
                        if (sc > tokenScore) {
                            tokenScore = sc;
                            token = mm;
                        }
                    }
                }
            }
            // 【修959】ModuleIndex 的 inspect 可能因一个类的签名解析失败而漏掉 ICU/写入器；
            //   主扫描没有结果时，绕过 ClassModel 直接扫 jar 里的 .class（只做一次，PLANS 缓存）。
            if (init == null && alter == null && m.dir != null) {
                int scanned = 0;
                try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(m.dir)) {
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                    while (en.hasMoreElements() && scanned < 2000) {
                        String path = en.nextElement().getName();
                        if (!path.endsWith(".class") || path.contains("$")) {
                            continue;
                        }
                        scanned++;
                        Class<?> c;
                        try {
                            c = Class.forName(path.substring(0, path.length() - 6).replace('/', '.'),
                                    false, target.getClass().getClassLoader());
                        } catch (Throwable ignored) {
                            continue;
                        }
                        if (!Reflect.allowed(c)) {
                            continue;
                        }
                        Method[] methods;
                        try {
                            methods = c.getDeclaredMethods();
                        } catch (Throwable ignored) {
                            continue;
                        }
                        for (Method mm : methods) {
                            if (!Modifier.isStatic(mm.getModifiers())) {
                                continue;
                            }
                            Class<?>[] pt = mm.getParameterTypes();
                            if (pt.length == 3 && accepts(pt[0], target) && isFloat(pt[1]) && isFloat(pt[2])) {
                                int sc = score(mm.getName(), "preinit", "init", "set", "restore", "write", "apply", "health");
                                if (sc > initScore) {
                                    initScore = sc;
                                    init = mm;
                                }
                            } else if (pt.length == 3 && accepts(pt[0], target) && isFloat(pt[1]) && isLong(pt[2])) {
                                int sc = score(mm.getName(), "alter", "force", "set", "write", "apply", "update", "damage");
                                if (sc > alterScore) {
                                    alterScore = sc;
                                    alter = mm;
                                }
                            } else if (pt.length == 1 && accepts(pt[0], target) && isLong(mm.getReturnType())) {
                                int sc = score(mm.getName(), "token", "key", "secret", "sign");
                                if (sc > tokenScore) {
                                    tokenScore = sc;
                                    token = mm;
                                }
                            }
                        }
                    }
                } catch (Throwable t) {
                    // 【修998】降级不能静默：带上目标类与异常，后续"打不死"才有第一现场
                    com.terminalbane.core.SilentWatch.note("IdFormSetterAdapter.jarFallback", t);
                    try {
                        com.terminalbane.core.GuardEvents.reportThrottled(
                                "idFormJarMiss:" + target.getClass().getName(),
                                "[修998 id-form兜底] 直扫 jar 失败（本次降级）｜类="
                                        + target.getClass().getName() + "｜" + t);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
                if (init != null || alter != null) {
                    com.terminalbane.core.GuardEvents.reportThrottled(
                            "idFormFallback:" + target.getClass().getName(),
                            "[修959 id-form兜底] 主索引未命中 ⇒ 直扫 jar 命中写入器｜类="
                                    + target.getClass().getSimpleName() + "｜jar 类数=" + scanned
                                    + "｜init=" + (init == null ? "-" : init.getDeclaringClass().getSimpleName() + "#" + init.getName()));
                }
            }
            // 只认**名字像写入器**的方法：随机 (Entity,float,float) 方法不许碰
            if (init != null && initScore <= 0) {
                init = null;
            }
            if (alter != null && alterScore <= 0) {
                alter = null;
            }
            if (init == null && alter == null) {
                com.terminalbane.core.GuardEvents.reportThrottled(
                        "idFormNoPlan:" + target.getClass().getName(),
                        "[修954 形态设置器] 无写入器｜类=" + target.getClass().getSimpleName()
                                + "｜索引类数=" + m.classes.size());
                return null;
            }
            return new Plan(init, alter, token);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("IdFormSetterAdapter.scan", t);
            return null;
        }
    }

    private static boolean accepts(Class<?> p0, Entity target) {
        return p0 == Object.class || p0.isAssignableFrom(target.getClass());
    }

    private static boolean isFloat(Class<?> t) {
        return t == float.class || t == Float.class;
    }

    private static boolean isLong(Class<?> t) {
        return t == long.class || t == Long.class;
    }

    /** 名字词根打分：越靠前越像写入器；0 = 不像（不许当写入器）。 */
    private static int score(String n, String... keys) {
        String s = String.valueOf(n).toLowerCase(Locale.ROOT);
        for (int i = 0; i < keys.length; i++) {
            if (s.contains(keys[i])) {
                return 100 - i * 10;
            }
        }
        return 0;
    }

    // ── 写入 ────────────────────────────────────────────────────────

    private static boolean apply(Entity target, float value, boolean kill) {
        try {
            Plan p = plan(target);
            if (p == null) {
                return false;
            }
            float max = maxOf(target);
            float want = Math.max(0.0F, value);
            String how = null;
            float read = -1.0F;

            if (p.init != null) {
                try {
                    p.init.setAccessible(true);
                    // 实测参数序：preInit(entity, maxHealth, health)
                    p.init.invoke(null, target, Float.valueOf(max), Float.valueOf(want));
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("IdFormSetterAdapter.preInit", t);
                }
                read = readHealth(target);
                if (close(read, want, max)) {
                    how = "preInit(max=" + max + ",cur=" + want + ")";
                }
            }

            if (how == null && p.alter != null) {
                long tok = tokenOf(p, target);
                try {
                    p.alter.setAccessible(true);
                    p.alter.invoke(null, target, Float.valueOf(want), Long.valueOf(tok));
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("IdFormSetterAdapter.altering", t);
                }
                read = readHealth(target);
                if (close(read, want, max)) {
                    how = "altering(token=" + tok + ")";
                }
            }

            if (how == null) {
                // ★不许假成功★：读回没到目标值就交回主链，由其它适配器/直杀接手
                com.terminalbane.core.GuardEvents.reportThrottled("idFormFail:" + target.getClass().getName(),
                        "[修947 形态设置器] 未生效｜" + target.getClass().getSimpleName()
                                + "→" + want + "｜候选=" + describe(p) + "｜读回=" + read);
                return false;
            }

            HITS.incrementAndGet();
            last = target.getClass().getSimpleName() + "→" + want + "（" + how + "，读回=" + read + "）";
            com.terminalbane.core.GuardEvents.reportThrottled("idForm:" + target.getUUID(),
                    "[修947 形态设置器] 已写入｜" + last);
            try {
                com.terminalbane.core.ActionLedger.cause("修947 形态设置器", kill ? "处决" : "写入", last);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return true;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("IdFormSetterAdapter.apply", t);
            return false;
        }
    }

    private static long tokenOf(Plan p, Entity target) {
        if (p.token == null) {
            return 0L;
        }
        try {
            p.token.setAccessible(true);
            Object v = p.token.invoke(null, target);
            return v instanceof Number n ? n.longValue() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static float maxOf(Entity target) {
        try {
            if (target instanceof LivingEntity le) {
                float m = le.getMaxHealth();
                if (m > 0.0F && !Float.isNaN(m) && !Float.isInfinite(m)) {
                    return m;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return 20.0F;
    }

    private static float readHealth(Entity target) {
        try {
            if (target instanceof LivingEntity le) {
                return le.getHealth();
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return -1.0F;
    }

    /** 读回比对：目标值 0 时允许"已被摘除"；否则 0.01 容差（有些实现会钳到上限）。 */
    private static boolean close(float read, float want, float max) {
        if (read < 0.0F) {
            return false;
        }
        float expect = Math.min(want, max);
        return Math.abs(read - expect) <= 0.01F;
    }

    private static String describe(Plan p) {
        return (p.init == null ? "" : p.init.getName() + "/") + (p.alter == null ? "" : p.alter.getName());
    }

    public static String line() {
        return "形态设置器=" + HITS.get() + "（末次 " + last + "）";
    }
}
