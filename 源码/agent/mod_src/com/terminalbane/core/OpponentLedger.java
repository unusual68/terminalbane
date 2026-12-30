package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 【修1060】对抗实体类登记（攻击/防御盲区 A3+B1——本体系的最大对称缺口）。
 *
 * <h2>缺口是什么</h2>
 * agent 侧升级刀（修937 Unsafe 缓存清除）与防御体系都只对"点名对手"生效
 * （{@code sealClasses}/{@code drillTargets} 名单）；对手换 jar、改混淆包名后点名失效，
 * fail-closed 反而不清 ⇒ 未点名的对手保留 Unsafe 硬写能力：既打不到（升级刀落空），
 * 也防不住（它绕过 Java 层写血闸硬改内存）。
 *
 * <h2>做法</h2>
 * <ol>
 *   <li>玩家用剑处决谁，谁的类名就进 {@link #SEEN}（BaneCore.execute 顶层挂钩）；</li>
 *   <li>{@link #flush} 每 10 秒原子写 {@code config/terminalbane-opponents.txt}
 *       （tmp → rename，与 agent 修1050 配置同款安全写）；</li>
 *   <li>agent 侧同名类 {@code com.terminalbane.agent.OpponentLedger} 读该文件（5 秒缓存），
 *       把名单并入 {@code unsafeClearTargeted} 的点名判定——玩家实际打过谁，谁就是"点名对手"。</li>
 * </ol>
 *
 * <p>路径用 {@code FMLPaths.CONFIGDIR}（与 mod 配置同目录）；agent 侧按 TierAlign 同款
 * 固定路径读取（实机已验证该路径有效）。写失败静默留痕，绝不连累攻击链。
 */
public final class OpponentLedger {

    /** 名单上限（防膨胀；满员按登记序淘汰最旧——被淘汰的对手失去自动点名，会留痕）。
     *  【修1089】32 → 64：一局出现 33+ 个对手类时，第 33 个起会被静默踢出自动点名，
     *  实测多波次/多阶段 Boss 很容易越过 32。 */
    private static final int MAX = 64;
    /** flush 节流：10 秒。 */
    private static final long FLUSH_GAP_MS = 10_000L;

    /**
     * 【修1064】类名 → 登记序号（单调递增）。
     * 旧实现是 {@code Set} + 满员即静默 {@code return}：一局出现 32+ 个不同对手类时，
     * 第 33 个之后的对手**连痕都没有**地进不了自动点名。现在满员时淘汰**最早登记**的一条
     * （最久没打过的对手最可能已经不再是对手），并留痕一次。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> SEEN =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong SEQ =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile boolean evictWarned = false;

    private static volatile boolean dirty = false;
    private static volatile long lastFlushMs = 0L;

    // 【20261226】对手根包缓存：事件门只摘“已交战对手根包”的监听，不再一刀切摘全部第三方。
    private static final java.util.concurrent.atomic.AtomicLong SEEN_VERSION =
            new java.util.concurrent.atomic.AtomicLong();
    private static final Object ROOT_LOCK = new Object();
    private static volatile long ROOT_VER = -1L;
    private static volatile java.util.Set<String> ROOTS = java.util.Collections.emptySet();

    /**
     * 【修1216】落盘线程池：首次登记对手原来在游戏主线程直接 {@code getFD().sync()}，
     *   日志实证会造成 5 秒级 tick 空档（`[修1101 段空档] 5163ms 未执行`）。
     *   现在主线程只标 dirty + 投递任务，真正的 fsync 在单后台线程做；
     *   agent 侧 5 秒缓存仍然来得及读（一次写 <1ms）。
     */
    private static final java.util.concurrent.ExecutorService FLUSH_EXEC =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "tb-opponent-ledger-flush");
                    t.setDaemon(true);
                    return t;
                }
            });
    /** 合并重复投递：一次写盘在飞时不再排队第二次。 */
    private static final java.util.concurrent.atomic.AtomicBoolean FLUSH_PENDING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static volatile int flushFails = 0;

    private OpponentLedger() {
    }

    /**
     * 【修1093·审查】名单是否非空——给"每个实体 tick 都要问一次 isOpponent"的注入点做空集短路。
     * <p>没有这条时，{@code EntityTickGateMixin} 对每一个实体的每一次 tick 都要取类名 + 查表，
     * 一局上千实体、20 tick/s，全在做无意义的字符串匹配。
     */
    public static boolean active() {
        return !SEEN.isEmpty();
    }

    /** 【修1086】目标是否是已登记的"点名对手"（类名或其外部类名命中）。
     *  <p>用于结算独占/回血封印的运行期判据：只碰打过的第三方实体，不碰原版怪与其他模组的宠物。 */
    public static boolean isOpponent(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            String cls = e.getClass().getName();
            if (cls.startsWith("net.minecraft.") || cls.startsWith("com.terminalbane.")) {
                return false;
            }
            // 【本局修复】玩家未出手的实体不算对手：只有被剑/控制器/清场/处决链
            //   真正命中过的实体才进入 Engaged 名单。修1244 的状态否决只挡住了 Mob 无目标，
            //   超级史蒂夫这类“一出生就锁玩家”的 Boss 仍在 100 tick 后被压力层自动清血处决；
            //   加上主动交战门槛后，玩家刷出/放置的新实体不再自动死亡或冻结，直到玩家先动手。
            if (!Engagement.isEngaged(e)) {
                return false;
            }
            // 【修1238/1244】实例级否决：类级别点名是"曾经打过这一种类"，会连坐到
            //   后来由玩家自己放置、当前完全中立的同类实体（实测：刷怪蛋放出的 外部模组
            //   铁傀儡一出生就被封回血+终态移除而"掉血消失"）。
            // 【修1244】否决面从 Mob 扩到 LivingEntity：非 Mob 的第三方 Boss/宠物
            //   （外部实体 之类）也会因类级点名被连坐。通用判据：无 AI / 刚生成 /
            //   当前没有攻击目标的中立实例一律不算对手；真对手出手时 getTarget()!=null
            //   且已存活一段时间，不受影响。
            if (e instanceof net.minecraft.world.entity.LivingEntity le) {
                // 刚生成（<100 tick≈5秒）⇒ 玩家刚放的刷怪蛋生物，放行
                if (le.tickCount < 100) {
                    return false;
                }
                if (e instanceof net.minecraft.world.entity.Mob mob) {
                    if (mob.isNoAi()) {
                        return false;
                    }
                    // 当前没有把任何实体当攻击目标 ⇒ 中立，放行
                    if (mob.getTarget() == null) {
                        return false;
                    }
                }
            }
            for (String c = cls; c != null && c.length() > 0; ) {
                if (SEEN.containsKey(c)) {
                    return true;
                }
                int i = c.lastIndexOf('$');
                c = i > 0 ? c.substring(0, i) : null;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 处决链顶层登记（target 为玩家实际对抗的实体；异常全吞）。 */
    public static void note(Entity target) {
        try {
            if (target == null) {
                return;
            }
            String cls = target.getClass().getName(); // 完整类名（点号），agent 侧按前缀匹配
            if (cls == null || cls.length() == 0 || cls.startsWith("net.minecraft.")
                    || cls.startsWith("com.terminalbane.")) {
                return; // 原版实体与我方实体不是"对手点名"语义
            }
            if (SEEN.containsKey(cls)) {
                SEEN.put(cls, SEQ.incrementAndGet()); // 已登记：刷新序号（视为"最近仍在对抗"）
                return;
            }
            if (SEEN.size() >= MAX) {
                // 满员：按序号淘汰最旧（序号最小 = 最早登记）
                String oldest = null;
                long min = Long.MAX_VALUE;
                for (java.util.Map.Entry<String, Long> e : SEEN.entrySet()) {
                    Long v = e.getValue();
                    if (v != null && v < min) {
                        min = v;
                        oldest = e.getKey();
                    }
                }
                if (oldest != null && SEEN.remove(oldest) != null && !evictWarned) {
                    evictWarned = true;
                    GuardEvents.reportThrottled("oppLedgerEvict",
                            "[修1064 对手点名] 名单满 " + MAX + " 类，淘汰最早登记的 " + oldest
                                    + "（它失去 agent 自动点名；如仍是活跃对手请手写进配置 sealClasses）");
                }
                if (oldest != null) {
                    dirty = true;
                    SEEN_VERSION.incrementAndGet();
                }
            }
            if (SEEN.put(cls, SEQ.incrementAndGet()) == null) {
                dirty = true;
                SEEN_VERSION.incrementAndGet();
                // 同源联动：对手的包前缀喂给 BlockEntity 执法（修1061）
                ObjectPurge.learn(cls);
                // 【修1083】★立即写盘★：12-02 局实锤——note 后靠 GuardTicker 2s 周期 + 10s 节流落盘，
                //   agent 侧 5s 缓存首次读时文件还不存在（修1060 读失败 fail-closed），之后修1054
                //   统计"点名=0 类"贯穿全局 ⇒ 点名增强（Unsafe 点名清理/封印豁免撤销）整局哑火。
                //   对手点名是攻击链的事实输入 —— 【修1216】但 fsync 绝不能跑在游戏主线程，
                //   改为投递到单后台线程（tmp+rename 原子写，agent 5s 缓存仍来得及读）。
                requestFlush();
            }
        } catch (Throwable ignored) {
            /* 允许：登记失败只失去自动点名 */
        }
    }

    /** GuardTicker 周期调用（2 秒一次，内部 10 秒节流；有变更才写）。 */
    public static void flush() {
        try {
            if (!dirty) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastFlushMs < FLUSH_GAP_MS) {
                return;
            }
            lastFlushMs = now;
            requestFlush();
        } catch (Throwable t) {
            flushFails++;
            SilentWatch.note("OpponentLedger.flush", t);
        }
    }

    /** 【修1216】把落盘投递到后台线程；重复请求在飞时合并为一次。 */
    private static void requestFlush() {
        if (!FLUSH_PENDING.compareAndSet(false, true)) {
            return;
        }
        try {
            FLUSH_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        flushNow();
                    } finally {
                        FLUSH_PENDING.set(false);
                    }
                }
            });
        } catch (Throwable t) {
            FLUSH_PENDING.set(false);
            flushFails++;
            SilentWatch.note("OpponentLedger.requestFlush", t);
        }
    }

    /**
     * 【修1083】强制落盘（绕过 dirty/10s 节流；调用方自行保证频率——目前只有 note 首次登记时调）。
     * 成功留证一次（自证行），失败报警；写盘是攻击链输入，失败必须可见。
     */
    private static void flushNow() {
        try {
            Path dir;
            try {
                dir = net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get();
            } catch (Throwable t) {
                SilentWatch.note("OpponentLedger.configDir", t);
                return;
            }
            if (dir == null) {
                return;
            }
            File out = new File(dir.toFile(), "terminalbane-opponents.txt");
            File tmp = new File(dir.toFile(), "terminalbane-opponents.txt.tmp-tb");
            StringBuilder sb = new StringBuilder(256);
            sb.append("# 【修1060】对抗实体类登记（自动生成，agent 修937 点名判定会读它）\n");
            sb.append("# 每行一个完整类名；由玩家实际处决过的对手自动学习；重开局会追加不覆盖\n");
            List<String> sorted = new ArrayList<>(SEEN.keySet());
            java.util.Collections.sort(sorted);
            for (String n : sorted) {
                sb.append(n).append('\n');
            }
            byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = new FileOutputStream(tmp)) {
                os.write(bytes);
                os.flush();
                ((FileOutputStream) os).getFD().sync();
            }
            try {
                Files.move(tmp.toPath(), out.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicFailed) {
                // ATOMIC_MOVE 不被支持时退回普通替换
                Files.move(tmp.toPath(), out.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            dirty = false;
            lastFlushMs = TrustedClock.monoMillis();
            if (!writtenOnce) {
                writtenOnce = true;
                GuardEvents.reportThrottled("oppFlushOk",
                        "[修1083 对手点名] 已落盘 " + SEEN.size() + " 类 → " + out.getAbsolutePath()
                                + "（首次登记即写，agent 5s 内可读）");
            }
        } catch (Throwable t) {
            flushFails++;
            SilentWatch.note("OpponentLedger.flushNow", t);
            if (flushFails % 5 == 1) {
                GuardEvents.reportThrottled("oppFlushFail",
                        "[修1060 对手点名] 写 config/terminalbane-opponents.txt 失败（累计 "
                                + flushFails + " 次）⇒ agent 侧自动点名可能滞后：" + t);
            }
        }
    }

    // ==================== 【修1238】黑名单清理 ====================

    /**
     * 【修1238】清空对手黑名单（内存 + 配置文件）。清掉后所有内部类级别点名消失，
     * 误登记的第三方生物（如玩家自己放置的 外部模组 铁傀儡）不再被封回血/终态移除。
     *
     * @return 清掉的类数量
     */
    public static synchronized int clearAll() {
        int n = SEEN.size();
        SEEN.clear();
        SEEN_VERSION.incrementAndGet();
        SEQ.set(0L);
        dirty = true;
        writtenOnce = false;      // 让清空后的首次落盘也有自证
        evictWarned = false;
        flushNow();               // 立即落盘空名单，避免 10s 节流期内又被别处读回旧名单
        GuardEvents.report("[修1238 黑名单清理] 已清空对手名单 " + n + " 类（含配置文件）");
        return n;
    }

    /**
     * 【修1238】按关键字移除对手名单条目（类名 contains，大小写不敏感）。
     * 用于精准删某一类：传入指定命名空间只清该类，保留其他对手。
     *
     * @return 移除的类数量
     */
    public static synchronized int removeContaining(String keyword) {
        if (keyword == null || keyword.trim().isEmpty()) {
            return 0;
        }
        final String kw = keyword.trim().toLowerCase(java.util.Locale.ROOT);
        int n = 0;
        java.util.Iterator<String> it = SEEN.keySet().iterator();
        while (it.hasNext()) {
            String cls = it.next();
            if (cls != null && cls.toLowerCase(java.util.Locale.ROOT).contains(kw)) {
                it.remove();
                n++;
            }
        }
        if (n > 0) {
            dirty = true;
            writtenOnce = false;
            SEEN_VERSION.incrementAndGet();
            flushNow();
            GuardEvents.report("[修1238 黑名单清理] 按「" + keyword + "」移除 " + n + " 类");
        }
        return n;
    }

    /** 【修1083】写盘成功自证只打一次。 */
    private static volatile boolean writtenOnce = false;

    /** 开局不丢名单：加载阶段把既有文件读回内存（追加语义）。 */
    public static void loadExisting() {
        try {
            Path dir = net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get();
            if (dir == null) {
                return;
            }
            File f = new File(dir.toFile(), "terminalbane-opponents.txt");
            if (!f.isFile()) {
                return;
            }
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String s = line.trim();
                if (s.length() > 0 && !s.startsWith("#") && !s.contains(" ")) {
                    // 【修1064】登记序沿用文件序：文件是我们自己按类名排序写出的，
                    //   手工追加的行（最常见）天然排在后面 = 更新，符合 LRU 语义。
                    if (SEEN.size() < MAX) {
                        SEEN.put(s, SEQ.incrementAndGet());
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：读不回就按本局新通用做法*/
        }
        SEEN_VERSION.incrementAndGet();
    }

    /**
     * 【20261226】监听方/桥接方是否属于“已交战对手”的根包（例如 com.某状态模组 / 某外部实现 / mods.mmr）。
     * 事件门默认只摘这些来源的监听；盟友/引擎/未交战模组保持注册。
     */
    public static boolean ownerIsOpponent(String owner) {
        try {
            if (owner == null || owner.isEmpty() || isEngineOrSelf(owner)) {
                return false;
            }
            java.util.Set<String> roots = roots();
            return !roots.isEmpty() && roots.contains(rootOf(owner));
        } catch (Throwable t) {
            return false;
        }
    }

    private static java.util.Set<String> roots() {
        long ver = SEEN_VERSION.get();
        if (ver == ROOT_VER) {
            return ROOTS;
        }
        synchronized (ROOT_LOCK) {
            ver = SEEN_VERSION.get();
            if (ver == ROOT_VER) {
                return ROOTS;
            }
            java.util.Set<String> next = new java.util.HashSet<String>();
            for (String cls : SEEN.keySet()) {
                if (cls == null || isEngineOrSelf(cls)) {
                    continue;
                }
                String r = rootOf(cls);
                if (r != null) {
                    next.add(r);
                }
            }
            ROOTS = java.util.Collections.unmodifiableSet(next);
            ROOT_VER = ver;
            return ROOTS;
        }
    }

    /** 取类名的根包（前两段；lambda/内部类先归一化到外部类）。 */
    private static String rootOf(String name) {
        try {
            if (name == null) {
                return null;
            }
            String n = name;
            int lam = n.indexOf("$$Lambda");
            if (lam > 0) {
                n = n.substring(0, lam);
            }
            int d = n.lastIndexOf('$');
            if (d > 0) {
                n = n.substring(0, d);
            }
            int a = n.indexOf('.');
            if (a <= 0) {
                return null;
            }
            int b = n.indexOf('.', a + 1);
            if (b <= a + 1) {
                return null;
            }
            return n.substring(0, b);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isEngineOrSelf(String name) {
        return name.startsWith("net.minecraft.") || name.startsWith("net.minecraftforge.")
                || name.startsWith("cpw.mods.") || name.startsWith("com.mojang.")
                || name.startsWith("com.terminalbane.") || name.startsWith("com.tungsten.")
                || name.startsWith("org.spongepowered.") || name.startsWith("org.objectweb.")
                || name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("sun.") || name.startsWith("io.netty.") || name.startsWith("org.joml.");
    }

    /** 自证行片段（体检页）。 */
    public static String line() {
        return "对手点名=" + SEEN.size() + " 类｜写失败 " + flushFails;
    }
}
