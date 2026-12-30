package com.terminalbane.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;

/**
 * 【修1140】**断保活源**——除链走完 7 级还在表里，说明问题不在"删"，在"被上游造回来"。
 *
 * <h2>12-12 局的实证链条</h2>
 * <pre>
 * 12:56:58 【总攻】复活型目标 外部实体/0x…d83148
 * 12:57:00 【保活源定位】某内容模组.外部模组mod.MyHelper#removeTheEnemiesInTheClientLevel 重建目标（累计 5 次）
 * 12:57:00 [修240 g1] 可信通道登记保活源：某内容模组.外部模组mod.MyHelper#removeTheEnemiesInTheClientLevel
 * 12:57:00 [修240 g1] 保活源名单签名缺失/校验失败 ⇒ 只审计不装载断链规则（fail-secure）
 * 12:57:31 [修899 攻防互馈] 击杀失败 ⇒ 防御加护 60 秒｜原因=击杀回访=复活（还在世界且没被移除）
 * </pre>
 * 也就是说：<b>源已经找到了，名字也已经送到 agent 了，但断链规则从未装载</b>
 * （{@code installAllRules} 只在启动期跑一次，那时 mod 还没定位到任何承载物）。
 *
 * <h2>本类负责的三件事</h2>
 * <ol>
 *   <li><b>立刻推</b>：不等 {@link LifeSourceTrace} 的"8 次/60 秒"阈值，除链耗尽本身就是强证据 ⇒
 *       把该类型已知的承载物条目当场经可信通道推给 agent（{@link TbMac#submit}，不过文件/不过 HMAC）；</li>
 *   <li><b>回执</b>：推送后同一承载物<b>还在重建</b>就计数；连续 3 次说明断链没生效（规则没装/装错/不是真源），
 *       记 {@code [修1140 断源·无效]} 并把该承载物标成"假源"，避免下一局继续在它身上耗；</li>
 *   <li><b>兜底</b>：没有承载物证据时（它在自己 tick 里回填），记一条"无上游"，
 *       让日志能区分"源没找到"和"源找到了但断不掉"——这两种的下一步完全不同。</li>
 * </ol>
 */
public final class KeepAliveSever {

    /** 已推送条目数。 */
    public static final AtomicLong PUSHED = new AtomicLong();
    /** 推送后仍在重建的次数（断链没生效的证据）。 */
    public static final AtomicLong INEFFECTIVE = new AtomicLong();
    /** 判定为"假源"的承载物数。 */
    public static final AtomicLong FALSE_SOURCE = new AtomicLong();
    /** 无上游证据（目标自己回填）的判定次数。 */
    public static final AtomicLong NO_UPSTREAM = new AtomicLong();

    /** 推送后仍重建 ≥ 这么多次 ⇒ 判"断链无效"。
     *  <p>【修1150】3 → 2：旧值 3 在数学上达不到 —— 调用方 {@code LifeSourceTrace} 把
     *  {@code noteRebuild} 写在 120 秒播报节流之后，同一承载物 2 分钟只调一次，判"假源"要连续 3 次
     *  ⇒ 单局内永远触发不了（日志 {@code 无效0/假源0} 就是这么来的，不是断链有效）。
     *  调用方已改成每次命中都调，这里再把阈值降到 2：装规则 + retransform 有 3 秒宽限，
     *  宽限过后还连着两次重建，就足够说明不是真源。 */
    private static final int INEFFECTIVE_HIT = 2;

    /** 承载物 → 推送时刻。 */
    private static final Map<String, Long> PUSH_AT = new ConcurrentHashMap<String, Long>();
    /** 承载物 → 推送后重建次数。 */
    private static final Map<String, AtomicLong> AFTER = new ConcurrentHashMap<String, AtomicLong>();
    /** 已判"假源"的承载物（不再重复推、不再重复报）。 */
    private static final Map<String, Long> DEAD = new ConcurrentHashMap<String, Long>();
    /** 【20261222 · P0-1c】核心字段写入扫描的请求去重：root|fieldSpecs → 上次请求时刻。 */
    private static final Map<String, Long> FIELD_SCAN_AT = new ConcurrentHashMap<String, Long>();
    /** 【20261222】已发出的字段写入扫描请求数（doctor 用）。 */
    public static final AtomicLong FIELD_SCANS = new AtomicLong();

    private KeepAliveSever() {
    }

    /**
     * 除链耗尽时调用：把这个类型已知的承载物立刻推给 agent。
     *
     * @return 推送条数
     */
    public static int noteExhausted(Entity target) {
        try {
            if (target == null) {
                return 0;
            }
            String type = target.getClass().getName();
            List<String> cs = LifeSourceTrace.carriersFor(type);
            if (cs.isEmpty()) {
                NO_UPSTREAM.incrementAndGet();
                GuardEvents.reportThrottled("sever:noUp:" + type,
                        "[修1140 断源] 无上游证据：类=" + type
                                + " ⇒ 没有任何承载物被观测到在重建它（多半是它自己 tick 里回填）"
                                + "｜下一步：查它自己的 tick/读血覆写，不再查承载物");
                return 0;
            }
            int n = 0;
            for (String c : cs) {
                if (push(c, "除链耗尽")) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            SilentWatch.note("KeepAliveSever.noteExhausted", t);
            return 0;
        }
    }

    /**
     * 把一条 {@code 类#方法} 承载物推给 agent（可信通道，不经文件/不过 HMAC）。
     *
     * @return true = 本次真的推了（去重：同一承载物 30 秒内不重复推）
     */
    public static boolean push(String carrier, String why) {
        try {
            if (carrier == null || carrier.isEmpty()) {
                return false;
            }
            int h = carrier.indexOf('#');
            String owner = h > 0 ? carrier.substring(0, h) : carrier;
            if (!LifeSourceTrace.isCarrierNameAllowed(owner)) {
                return false;   // 引导/加载器/库包永不推（会把启动期 retransform 打崩）
            }
            if (DEAD.containsKey(carrier)) {
                return false;   // 已判假源：别再浪费一次 retransform
            }
            long now = TrustedClock.monoMillis();
            Long last = PUSH_AT.get(carrier);
            if (last != null && now - last.longValue() < 30_000L) {
                return false;
            }
            PUSH_AT.put(carrier, Long.valueOf(now));
            AFTER.put(carrier, new AtomicLong());
            TbMac.submit(carrier);   // 【修1140】agent 侧 submitTrusted：当场登记 + 立刻装规则 + retransform
            long n = PUSHED.incrementAndGet();
            GuardEvents.reportThrottled("sever:push:" + carrier,
                    "[修1140 断源] 已推送承载物 " + carrier + "（原因=" + why + "，累计 " + n
                            + "）⇒ agent 应立即装方法级哑火规则并 retransform 该类");
            // 【20261222】同一个重建者的“每 tick 防御/复活动作”（如 *Defence 方法）往往不经过实体加入闸门
            //   （它直接重建实体表/换总线），只哑火加入调用点掐不干净 ⇒ 顺带把同类的这类方法一起推给 agent。
            //   判据是方法名行为特征（*defence/*defense 结尾、respawn/revive 等），不点名任何模组/类。
            if (h > 0) {
                for (String sib : siblingReviveMethods(owner)) {
                    if (sib.equals(carrier) || DEAD.containsKey(sib)) {
                        continue;
                    }
                    Long ls = PUSH_AT.get(sib);
                    if (ls != null && now - ls.longValue() < 30_000L) {
                        continue;
                    }
                    PUSH_AT.put(sib, Long.valueOf(now));
                    AFTER.put(sib, new AtomicLong());
                    TbMac.submit(sib);
                    GuardEvents.reportThrottled("sever:sib:" + sib,
                            "[修1140 断源·同源] 连带推送复活动作 " + sib + "（与 " + carrier + " 同一重建者）");
                }
            }
            return true;
        } catch (Throwable t) {
            SilentWatch.note("KeepAliveSever.push", t);
            return false;
        }
    }

    /**
     * 【20261222】同一承载物类里的“复活/防御”型静态方法（行为特征，不点名模组）：
     * 名字以 defence/defense 结尾（如 {@code cwDefence}），或含 respawn/revive/resummon/reincarnate/regenerate。
     * 这些方法通常由 78ms 线程/每 tick 直接调用，不经过实体加入闸门，只掐 summon 调用点不够。
     */
    private static List<String> siblingReviveMethods(String ownerDot) {
        List<String> out = new ArrayList<String>();
        try {
            if (ownerDot == null || ownerDot.isEmpty()) {
                return out;
            }
            Class<?> c = Class.forName(ownerDot, false, KeepAliveSever.class.getClassLoader());
            java.lang.reflect.Method[] ms = c.getDeclaredMethods();
            for (java.lang.reflect.Method m : ms) {
                if (m == null || !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                String mn = m.getName();
                String low = mn.toLowerCase(java.util.Locale.ROOT);
                boolean hit = low.endsWith("defence") || low.endsWith("defense")
                        || low.contains("respawn") || low.contains("revive") || low.contains("resummon")
                        || low.contains("reincarnate") || low.contains("regenerate");
                if (hit) {
                    out.add(ownerDot + "#" + mn);
                    if (out.size() >= 4) {
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 【20261222 · P0-1c】核心字段写入者静态扫描：对当前所有活跃自愈会话根包请求 agent 扫描字段写入方法。
     * 典型 fieldSpecs：{@code net/minecraftforge/common/MinecraftForge#EVENT_BUS}、
     * {@code net/minecraft/client/multiplayer/ClientLevel#f_171631_}、
     * {@code net/minecraft/world/level/entity/TransientEntitySectionManager#f_157637_}、
     * {@code net/minecraft/client/renderer/entity/EntityRenderDispatcher#f_114362_}。
     * 命中方法会由 agent 自动加进断源（调用点 + 方法体哑火），不依赖方法名启发式。
     */
    public static void scanFieldWritersAllRoots(String fieldSpecsCsv, String why) {
        try {
            java.util.List<String> roots = NeutralizeSession.activeRoots();
            for (String root : roots) {
                requestFieldScan(root, fieldSpecsCsv, why);
            }
        } catch (Throwable t) {
            SilentWatch.note("KeepAliveSever.scanFieldWritersAllRoots", t);
        }
    }

    /** 对指定根包请求一次字段写入扫描（同 key 30 秒去重）。 */
    public static void requestFieldScan(String rootPkg, String fieldSpecsCsv, String why) {
        try {
            if (rootPkg == null || rootPkg.isEmpty() || fieldSpecsCsv == null || fieldSpecsCsv.isEmpty()) {
                return;
            }
            String key = rootPkg + "|" + fieldSpecsCsv;
            long now = TrustedClock.monoMillis();
            Long last = FIELD_SCAN_AT.get(key);
            if (last != null && now - last.longValue() < 30_000L) {
                return;
            }
            // 【20261223-5】堆压力高时跳过这次 agent 侧重扫描（它会在 agent 里扫类/找写入者并触发断链安装，
            //   上一局 16:25:18 在堆 82~86% 时发出该请求，1 秒后 JVM GC 线程 SIGSEGV）。不记 FIELD_SCAN_AT，
            //   等堆回落后由周期任务自动重试。
            try {
                Runtime rt = Runtime.getRuntime();
                long mx = rt.maxMemory();
                long used = rt.totalMemory() - rt.freeMemory();
                if (mx > 0L && used * 100L / mx >= 78L) {
                    GuardEvents.reportThrottled("fieldscanHeap:" + rootPkg,
                            "[P0-1 字段写入者] 堆占用 " + (used * 100L / mx) + "% 偏高 ⇒ 本次跳过重扫描（避开 GC 抖动/崩溃），稍后重试");
                    return;
                }
            } catch (Throwable ignored) {
            }
            if (FIELD_SCAN_AT.size() > 128) {
                FIELD_SCAN_AT.clear();
            }
            FIELD_SCAN_AT.put(key, Long.valueOf(now));
            FIELD_SCANS.incrementAndGet();
            TbMac.scanFieldWriters(rootPkg, fieldSpecsCsv);
            GuardEvents.reportThrottled("fieldscan:" + key,
                    "[P0-1 字段写入者] 请求扫描：根=" + rootPkg + " 字段=" + fieldSpecsCsv
                            + "（" + (why == null ? "-" : why) + "）");
        } catch (Throwable t) {
            SilentWatch.note("KeepAliveSever.requestFieldScan", t);
        }
    }

    /**
     * 核心字段组合（事件总线 / 客户端实体存储与 tick 表 / 服务端段管理器与 lookup/tick 表 / 渲染器表）。
     * <p>【20261222 · 扩圈】补服务端 PersistentEntitySectionManager（f_157491_/f_157494_/f_157495_/f_157496_）、
     * ServerLevel（f_143243_/f_143244_/f_143246_）、ClientLevel tick 表 f_171630_、玩家渲染器表 f_114363_；
     * 这些字段名都是原版映射常量，不涉及任何第三方身份。
     */
    public static final String CORE_FIELD_SPECS =
            "net/minecraftforge/common/MinecraftForge#EVENT_BUS"
                    + ";net/minecraft/client/multiplayer/ClientLevel#f_171631_"
                    + ";net/minecraft/client/multiplayer/ClientLevel#f_171630_"
                    + ";net/minecraft/world/level/entity/TransientEntitySectionManager#f_157637_"
                    + ";net/minecraft/world/level/entity/TransientEntitySectionManager#f_157638_"
                    + ";net/minecraft/world/level/entity/PersistentEntitySectionManager#f_157491_"
                    + ";net/minecraft/world/level/entity/PersistentEntitySectionManager#f_157494_"
                    + ";net/minecraft/world/level/entity/PersistentEntitySectionManager#f_157495_"
                    + ";net/minecraft/world/level/entity/PersistentEntitySectionManager#f_157496_"
                    + ";net/minecraft/server/level/ServerLevel#f_143243_"
                    + ";net/minecraft/server/level/ServerLevel#f_143244_"
                    + ";net/minecraft/server/level/ServerLevel#f_143246_"
                    + ";net/minecraft/client/renderer/entity/EntityRenderDispatcher#f_114362_"
                    + ";net/minecraft/client/renderer/entity/EntityRenderDispatcher#f_114363_";

    /** 承载物又重建了一次（{@link LifeSourceTrace} 每次判定命中时调）：用来验"断链到底有没有用"。 */
    public static void noteRebuild(String carrier) {
        try {
            if (carrier == null) {
                return;
            }
            Long at = PUSH_AT.get(carrier);
            if (at == null) {
                return;   // 没推过 = 不是"推送后仍重建"，不计数
            }
            // 推送后 3 秒内的重建不算：agent 装规则 + retransform 本身要时间，
            // 把"还没装上就被重建"计成"断链无效"会误判真源。
            if (TrustedClock.monoMillis() - at.longValue() < 3000L) {
                return;
            }
            AtomicLong c = AFTER.get(carrier);
            if (c == null) {
                return;
            }
            long n = c.incrementAndGet();
            if (n < INEFFECTIVE_HIT) {
                return;
            }
            if (DEAD.putIfAbsent(carrier, Long.valueOf(TrustedClock.monoMillis())) != null) {
                return;
            }
            INEFFECTIVE.incrementAndGet();
            FALSE_SOURCE.incrementAndGet();
            String owner = carrier.indexOf('#') > 0 ? carrier.substring(0, carrier.indexOf('#')) : carrier;
            GuardEvents.reportThrottled("sever:dead:" + carrier,
                    "[修1140 断源·无效] 承载物 " + carrier + " 在推送后仍重建 " + n
                            + " 次 ⇒ 断链没生效（规则未装 / 不是真源 / 它在别的类里重建）"
                            + "｜已标假源，本局不再在它身上耗；下一步查 " + owner + " 的调用者");
        } catch (Throwable t) {
            SilentWatch.note("KeepAliveSever.noteRebuild", t);
        }
    }

    // ==================================================================================
    // 【20261223】通用断保活：扫第三方类静态 Map/Set/List，按目标身份移除备份条目
    // ==================================================================================

    /** 已扫描的静态字段数 / 摘掉的备份条目数 / 扫描过的已初始化类数（自证用）。 */
    public static final AtomicLong STATIC_SCANNED = new AtomicLong();
    public static final AtomicLong STATIC_PURGED = new AtomicLong();
    public static final AtomicLong STATIC_CLASSES = new AtomicLong();
    /** codeSource(或 loader) → 候选类数组（只列同一 jar/目录；按需加载，不初始化）。 */
    private static final Map<String, Class<?>[]> STATIC_CANDIDATES =
            new ConcurrentHashMap<String, Class<?>[]>();
    /** 同一目标两次静态清扫最小间隔（ms）。【20261223-6】500→1500：实测 4 分钟累计扫 7087 类/18243 字段
     *  （69 次 L7 反复扫整 jar）——太重；目标不在静态表里时高频重扫纯烧 CPU。 */
    private static final long STATIC_GAP_MS = 1500L;
    private static final Map<String, Long> STATIC_LAST = new ConcurrentHashMap<String, Long>();
    /** 【20261223-7】单次静态清扫的硬预算（ms）。23:05 局实测：matchesTarget 对任意对象
     *  {@code getMethods()/toString()} + 无限递归字段扫描把服务端线程卡死 136 秒（停摆栈全在
     *  KeepAliveSever#matchesTarget）。静态扫描现在必须 ≤20ms，超时立即放弃剩余类/字段。 */
    private static final long STATIC_BUDGET_MS = 20L;
    /** 类 → 无参返回 UUID 的取值方法（只探测一次；没有就记哨兵）。绝不再对每个对象 getMethods()。 */
    private static final Map<Class<?>, Object> UUID_GETTER = new ConcurrentHashMap<Class<?>, Object>();
    private static final Object NO_UUID_GETTER = new Object();
    /** sun.misc.Unsafe.shouldBeInitialized：只扫**已经初始化**的类，绝不因读静态字段触发类初始化。 */
    private static Object UNSAFE_OBJ;
    private static java.lang.reflect.Method SHOULD_BE_INIT;

    static {
        try {
            Class<?> uc = Class.forName("sun.misc.Unsafe", false, KeepAliveSever.class.getClassLoader());
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            UNSAFE_OBJ = uf.get(null);
            SHOULD_BE_INIT = uc.getMethod("shouldBeInitialized", Class.class);
        } catch (Throwable ignored) {
            /* 允许：Unsafe 不可用 ⇒ 静态清扫自动禁用（宁可不扫，不触发类初始化） */
        }
    }

    private static boolean classInitialized(Class<?> c) {
        try {
            if (UNSAFE_OBJ == null || SHOULD_BE_INIT == null || c == null) {
                return false;
            }
            Object r = SHOULD_BE_INIT.invoke(UNSAFE_OBJ, c);
            return Boolean.FALSE.equals(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【20261223】**清静态备份持有者**：扫目标类所在 jar（同一来源、已初始化）的第三方类，遍历其静态
     * Map/Set/List（含一层持有者对象的容器字段），把键/值/元素按目标身份（UUID 字符串 / UUID / 实体对象 /
     * 目标 NBT 身份）命中的条目**就地移除**并打日志。全程只删匹配目标的条目，不动其它条目、不换容器。
     * <p>判据纯行为/来源：不写任何 mod/类名；静态表只按内容匹配目标。
     *
     * @return 摘掉的条目总数
     */
    public static int purgeStaticHolders(Entity target, String why) {
        if (target == null) {
            return 0;
        }
        try {
            java.util.UUID u = null;
            String us = "";
            try {
                u = target.getUUID();
                us = u == null ? "" : u.toString().toLowerCase(java.util.Locale.ROOT);
            } catch (Throwable ignored) {
            }
            if (u == null || us.isEmpty()) {
                return 0;
            }
            // 【20261223-7】只对第三方来源（mods/可写目录/伪装类，含隐藏类沿父类链）做静态清扫。
            //   实测 OrbSweep/ExecutionQueue 清原版经验球也会走到这里 ⇒ 枚举原版 jar 最多 1200 个类并反射
            //   扫静态字段，单次 1s+（GT:OrbSweep 峰 1010ms / GT:ExecQueue 峰 1495ms）。原版实体没有
            //   第三方静态备份表，直接跳过。
            if (!foreignSource(target.getClass())) {
                return 0;
            }
            String key = us + "|" + target.getClass().getName();
            long now = TrustedClock.monoMillis();
            Long last = STATIC_LAST.get(key);
            if (last != null && now - last.longValue() < STATIC_GAP_MS) {
                return 0;
            }
            if (STATIC_LAST.size() > 256) {
                STATIC_LAST.clear();
            }
            STATIC_LAST.put(key, Long.valueOf(now));
            Class<?>[] candidates = staticCandidates(target.getClass());
            int total = 0;
            int _scanGuard = 0;
            long deadline = TimeBudget.deadline((int) STATIC_BUDGET_MS);
            StringBuilder detail = new StringBuilder();
            for (Class<?> c : candidates) {
                if (overdue(deadline)) {
                    TimeBudget.trip("KeepAliveSever.static");
                    break;
                }
                if (c == null || !classInitialized(c) || ClassOrigin.isSelfClass(c)) {
                    continue;
                }
                STATIC_CLASSES.incrementAndGet();
                for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                    java.lang.reflect.Field[] fs;
                    try {
                        fs = k.getDeclaredFields();
                    } catch (Throwable ignored) {
                        continue;
                    }
                    for (java.lang.reflect.Field f : fs) {
                        if (overdue(deadline)) {
                            TimeBudget.trip("KeepAliveSever.static.fields");
                            break;
                        }
                        if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())
                                || f.getType().isPrimitive()) {
                            continue;
                        }
                        Object v;
                        try {
                            f.setAccessible(true);
                            v = f.get(null);
                        } catch (Throwable ignored) {
                            continue;
                        }
                        if (v == null) {
                            continue;
                        }
                        STATIC_SCANNED.incrementAndGet();
                        int n = purgeStaticValue(v, target, u, us, 0, deadline);
                        if (n > 0) {
                            total += n;
                            if (detail.length() < 240) {
                                if (detail.length() > 0) {
                                    detail.append("｜");
                                }
                                detail.append(c.getSimpleName()).append('#').append(f.getName()).append('×').append(n);
                            }
                        }
                    }
                }
            }
            if (total > 0) {
                STATIC_PURGED.addAndGet(total);
                GuardEvents.reportThrottled("staticPurge:" + target.getClass().getName(),
                        "[20261223 断保活·静态] 已从静态持有者摘掉 " + total + " 条目标备份（"
                                + (why == null ? "-" : why) + "）｜" + detail);
            }
            return total;
        } catch (Throwable t) {
            SilentWatch.note("KeepAliveSever.purgeStaticHolders", t);
            return 0;
        }
    }

    /** 目标是否来自第三方（含隐藏类沿父类链；纯来源判定，不写任何类名）。 */
    private static boolean foreignSource(Class<?> start) {
        try {
            for (Class<?> k = start; k != null && k != Object.class; k = k.getSuperclass()) {
                if (ClassOrigin.isSelfClass(k)) {
                    return false;
                }
                if (ClassOrigin.fromMods(k) || ClassOrigin.fromWritable(k)
                        || ClassOrigin.disguised(k.getName(), k)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 本调用是否已超预算（自身预算或外层 TimeBudget 作用域到期都算）。 */
    private static boolean overdue(long deadline) {
        return TimeBudget.scopeExpired() || TimeBudget.expired(deadline);
    }

    /** 静态字段值：容器就按身份删匹配条目；非容器对象向内看一层非静态容器字段。 */
    private static int purgeStaticValue(Object v, Entity target, java.util.UUID u, String us, int depth, long deadline) {
        if (v == null || depth > 1 || overdue(deadline)) {
            return 0;
        }
        if (v instanceof Map || v instanceof Collection || v instanceof it.unimi.dsi.fastutil.ints.Int2ObjectMap) {
            return purgeContainerMatching(v, target, u, us, deadline);
        }
        String cn = v.getClass().getName();
        if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                || cn.startsWith("sun.") || cn.startsWith("org.slf4j.") || cn.startsWith("com.google.")) {
            return 0;
        }
        if (v instanceof Entity) {
            return 0;
        }
        int n = 0;
        for (Class<?> k = v.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            if (k.getName().startsWith("java.")) {
                break;
            }
            java.lang.reflect.Field[] fs;
            try {
                fs = k.getDeclaredFields();
            } catch (Throwable ignored) {
                continue;
            }
            for (java.lang.reflect.Field f : fs) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object fv = f.get(v);
                    if (fv != null) {
                        n += purgeStaticValue(fv, target, u, us, depth + 1, deadline);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return n;
    }

    private static int purgeContainerMatching(Object c, Entity target, java.util.UUID u, String us, long deadline) {
        // 【20261223-4】统一走 ObjectIdentityPurge 的安全就地删：
        //   - 第三方 Map/Int2ObjectMap：先拆委托字段，再退到带 guard+size 校验的迭代器（不调 removeIf/clear）；
        //   - 第三方 Collection：ArrayList 原字段手术 / 委托字段 / guard+size 校验迭代器；
        //   - 返回以 size 变化为准，不信被覆写的返回值。
        try {
            if (c instanceof Map<?, ?> map) {
                return ObjectIdentityPurge.removeEntriesIfInPlace(map,
                        (k, v) -> !overdue(deadline)
                                && (matchesTarget(k, target, u, us, 0, deadline)
                                || matchesTarget(v, target, u, us, 0, deadline)));
            }
            if (c instanceof Collection<?> col) {
                return ObjectIdentityPurge.removeElementsIfInPlace(col,
                        o -> !overdue(deadline) && matchesTarget(o, target, u, us, 0, deadline));
            }
        } catch (Throwable t) {
            SilentWatch.note("KeepAliveSever.purgeContainerMatching", t);
        }
        return 0;
    }

    /** 值是否"就是这个目标"：对象身份 / UUID / UUID 字符串 / 实体 UUID / 持有者字段。
     *  <p>【20261223-7】旧实现对每个非 JDK 对象调 {@code getMethods()} + {@code String.valueOf()}（任意
     *  toString），再无限递归字段；23:05 局服务端停摆栈全在这里（Method#copy / ImmutableMap#toString /
     *  StateDefinition#toString）。现在：UUID getter 每类只探测一次并缓存；绝不 toString；字段只看
     *  一层、最多 48 个、每步查 deadline。 */
    private static boolean matchesTarget(Object o, Entity target, java.util.UUID u, String us, int depth, long deadline) {
        if (o == null || overdue(deadline)) {
            return false;
        }
        try {
            if (o == target) {
                return true;
            }
            if (o instanceof java.util.UUID id) {
                return id.equals(u);
            }
            if (o instanceof CharSequence cs) {
                String s = cs.toString().trim();
                if (s.length() > 512) {
                    return false;
                }
                String low = s.toLowerCase(java.util.Locale.ROOT);
                if (low.equals(us) || low.replace("-", "").equals(us.replace("-", ""))) {
                    return true;
                }
                if (low.length() >= 32 && us.length() >= 32 && low.contains(us)) {
                    return true;
                }
                // 备份/名单也可能按实体类型名做键（"modid:xxx"）：目标类简名（≥4 字符）精确命中或作后缀命中。
                String simple = target.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
                if (simple.length() >= 4 && (low.equals(simple) || low.endsWith(":" + simple))) {
                    return true;
                }
                return false;
            }
            if (o instanceof Entity e) {
                java.util.UUID eu = e.getUUID();
                return eu != null && eu.equals(u);
            }
            String cn = o.getClass().getName();
            if (cn.startsWith("java.") || cn.startsWith("javax.") || cn.startsWith("jdk.")
                    || cn.startsWith("sun.") || cn.startsWith("[")) {
                return false;
            }
            // 无参返回 UUID 的取值方法（备份记录/持有者对象）：每类只探测一次并缓存，不再对每个对象 getMethods()
            java.lang.reflect.Method gm = uuidGetter(o.getClass());
            if (gm != null) {
                try {
                    Object rv = gm.invoke(o);
                    if (u.equals(rv)) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (depth < 1) {
                int seen = 0;
                for (Class<?> k = o.getClass(); k != null && k != Object.class && seen < 48; k = k.getSuperclass()) {
                    String kn = k.getName();
                    if (kn.startsWith("java.") || kn.startsWith("javax.") || kn.startsWith("jdk.")
                            || kn.startsWith("sun.")) {
                        break;
                    }
                    java.lang.reflect.Field[] fs;
                    try {
                        fs = k.getDeclaredFields();
                    } catch (Throwable ignored) {
                        continue;
                    }
                    for (java.lang.reflect.Field f : fs) {
                        if (++seen > 48 || overdue(deadline)) {
                            return false;
                        }
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                                || f.getType().isPrimitive()) {
                            continue;
                        }
                        try {
                            f.setAccessible(true);
                            if (matchesTarget(f.get(o), target, u, us, depth + 1, deadline)) {
                                return true;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 每类只探测一次"无参返回 UUID"的取值方法；没有就记哨兵。 */
    private static java.lang.reflect.Method uuidGetter(Class<?> k) {
        try {
            Object c = UUID_GETTER.get(k);
            if (c != null) {
                return c == NO_UUID_GETTER ? null : (java.lang.reflect.Method) c;
            }
            java.lang.reflect.Method found = null;
            for (java.lang.reflect.Method m : k.getMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == java.util.UUID.class
                        && !java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    found = m;
                    break;
                }
            }
            if (UUID_GETTER.size() > 512) {
                UUID_GETTER.clear();
            }
            UUID_GETTER.put(k, found == null ? NO_UUID_GETTER : found);
            return found;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 【20261223-3】把 CodeSource 位置解析成真实文件/目录：兼容 ModLauncher securejar 的
     * union:/.../mods/xxx.jar%23127!/ 形式（%23 后是 union 装载序号，!/ 后是内部路径）。
     */
    private static java.io.File jarFileOf(java.net.URL loc) {
        if (loc == null) {
            return null;
        }
        try {
            java.io.File f = new java.io.File(loc.toURI());
            if (f.exists()) {
                return f;
            }
        } catch (Throwable ignored) {
            /* union: 等非 file: 协议 ⇒ 走字符串解析 */
        }
        try {
            String s = loc.toString();
            int bang = s.indexOf("!/");
            if (bang > 0) {
                s = s.substring(0, bang);
            }
            int hash = s.indexOf("%23");
            if (hash > 0) {
                s = s.substring(0, hash);
            }
            hash = s.lastIndexOf('#');
            if (hash > 0) {
                s = s.substring(0, hash);
            }
            int colon = s.indexOf(':');
            if (colon > 0 && colon < 12) {
                s = s.substring(colon + 1);
            }
            String dec = java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
            java.io.File f = new java.io.File(dec);
            if (f.exists()) {
                return f;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 目标类同来源（同一 jar/目录）里的候选类；不初始化、不触发类加载副作用。 */
    private static Class<?>[] staticCandidates(Class<?> anchor) {
        try {
            String key = "?";
            // 【20261223-6】JVMTI 隐藏类（某实体模组实体/0x…）自身没有可用的 CodeSource ⇒ 旧实现直接返回空，
            //   整个同来源静态表（SSUtil.SS_INSTANCES 等"复活登记/实体保管"表）从来没被扫过。
            //   改为：自身拿不到就沿父类链找第一个有 CodeSource 的祖先（隐藏类的父类在对手 jar 里）。
            Class<?> use = anchor;
            java.net.URL loc = null;
            while (use != null && use != Object.class && loc == null) {
                try {
                    java.security.ProtectionDomain pd = use.getProtectionDomain();
                    java.security.CodeSource cs = pd == null ? null : pd.getCodeSource();
                    loc = cs == null ? null : cs.getLocation();
                } catch (Throwable ignored) {
                    loc = null;
                }
                if (loc == null) {
                    use = use.getSuperclass();
                }
            }
            if (loc == null) {
                GuardEvents.reportThrottled("staticCandNoCs:" + anchor.getName(),
                        "[20261223-3 断保活·静态] 目标及父类都无 CodeSource（隐藏类/动态类）⇒ 无法扫静态备份｜" + anchor.getName());
                return new Class<?>[0];
            }
            if (use != null && use != anchor) {
                GuardEvents.reportThrottled("staticCandSuper:" + anchor.getName(),
                        "[20261223-6 断保活·静态] " + anchor.getSimpleName() + " 无 CodeSource ⇒ 回退父类 "
                                + use.getSimpleName() + " 的来源枚举静态持有者");
            }
            key = loc.toExternalForm();
            Class<?>[] cached = STATIC_CANDIDATES.get(key);
            if (cached != null) {
                return cached;
            }
            List<Class<?>> out = new ArrayList<Class<?>>();
            List<String> names = new ArrayList<String>();
            try {
                // 【20261223-3】ModLauncher securejar 的 CodeSource 是 union:/...jar%23N!/ 形式，
                //   new File(loc.toURI()) 必失败 ⇒ 旧实现候选类=0（13:49 局车A/B 自证“静态扫(类0·字段0·摘0)”）。
                //   这里解析 union:/…%23N!/ 得到真实 jar 路径后再枚举同来源类。
                java.io.File f = jarFileOf(loc);
                if (f == null) {
                    GuardEvents.reportThrottled("staticCandUrl:" + key,
                            "[20261223-3 断保活·静态] CodeSource 无法解析为文件：" + key);
                }
                if (f != null && f.isFile() && f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
                    java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f);
                    try {
                        java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zf.entries();
                        while (en.hasMoreElements() && names.size() < 1200) {
                            String n = en.nextElement().getName();
                            if (n.endsWith(".class") && !n.startsWith("META-INF/")
                                    && !n.endsWith("module-info.class")) {
                                names.add(n.substring(0, n.length() - 6).replace('/', '.'));
                            }
                        }
                    } finally {
                        zf.close();
                    }
                } else if (f != null && f.isDirectory()) {
                    java.util.ArrayDeque<java.io.File> stack = new java.util.ArrayDeque<java.io.File>();
                    stack.add(f);
                    int guard = 0;
                    while (!stack.isEmpty() && names.size() < 1200 && guard++ < 4000) {
                        java.io.File d = stack.poll();
                        java.io.File[] fs = d == null ? null : d.listFiles();
                        if (fs == null) {
                            continue;
                        }
                        for (java.io.File ch : fs) {
                            if (ch == null) {
                                continue;
                            }
                            if (ch.isDirectory()) {
                                stack.add(ch);
                            } else if (ch.getName().endsWith(".class")) {
                                String rel = f.toURI().relativize(ch.toURI()).getPath();
                                names.add(rel.substring(0, rel.length() - 6).replace('/', '.').replace("%20", " "));
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (names.isEmpty()) {
                GuardEvents.reportThrottled("staticCandEmpty:" + key,
                        "[20261223-3 断保活·静态] 同来源候选类=0（CodeSource=" + key + "）⇒ 无法扫静态备份");
            }
            ClassLoader loader = use != null && use != anchor ? use.getClassLoader() : anchor.getClassLoader();
            for (String n : names) {
                try {
                    Class<?> k = Class.forName(n, false, loader);
                    if (!k.isInterface() && !k.isAnnotation()) {
                        out.add(k);
                    }
                } catch (Throwable ignored) {
                }
            }
            Class<?>[] arr = out.toArray(new Class<?>[0]);
            if (STATIC_CANDIDATES.size() > 16) {
                STATIC_CANDIDATES.clear();
            }
            STATIC_CANDIDATES.put(key, arr);
            return arr;
        } catch (Throwable t) {
            SilentWatch.note("KeepAliveSever.staticCandidates", t);
            return new Class<?>[0];
        }
    }

    /** 该类型当前已知的承载物（体检/诊断用）。 */
    public static List<String> carriersOf(String type) {
        try {
            return LifeSourceTrace.carriersFor(type);
        } catch (Throwable t) {
            return new ArrayList<String>();
        }
    }

    /** 字段写入扫描自证行（doctor 用）。 */
    public static String fieldScanLine() {
        return "字段写入扫描=请求" + FIELD_SCANS.get() + "/键" + FIELD_SCAN_AT.size();
    }

    /** 自证行。 */
    public static String line() {
        return "断源=推" + PUSHED.get() + "/无效" + INEFFECTIVE.get()
                + "/假源" + FALSE_SOURCE.get() + "/无上游" + NO_UPSTREAM.get()
                + "/静态扫(类" + STATIC_CLASSES.get() + "·字段" + STATIC_SCANNED.get()
                + "·摘" + STATIC_PURGED.get() + ")"
                + (DEAD.isEmpty() ? "" : "（已判假源 " + DEAD.size() + " 个）");
    }

    /** 【修1150】该承载物是否已被判"假源"（本局不再在它身上耗）。 */
    public static boolean isFalseSource(String carrier) {
        return carrier != null && DEAD.containsKey(carrier);
    }
}
