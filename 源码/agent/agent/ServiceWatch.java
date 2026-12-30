package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修460 · 取长补短之刀A（agent 侧）：服务表自证 + 被摘找回】。
 *
 * <p>对手实证：「外部模组」的 {@code 外部加载清理器.detachThirdPartyServiceJars()} /
 * {@code excludeThirdPartyMods()} 会**把第三方从加载体系里摘掉**（服务 jar 被 detach、mod 不被加载）。
 * 被摘之后是"静默失效"：没有异常、没有日志，只是桥/封印不再工作。
 *
 * <p>本类做两件事（全结构判据，不点名任何 mod）：
 * <ol>
 *   <li><b>服务表基线</b>：用 {@code getAllLoadedClasses()} 数出"实现了 {@code ITransformationService}
 *       （modlauncher 的加载服务接口）的类"的集合（按类名判接口，跨类加载器也成立）⇒ 基线；
 *       之后每 30s 复查：**数量减少** ⇒ 台账点名"服务被摘/被卸载"；</li>
 *   <li><b>被摘找回</b>：一旦发现服务减少（或由 {@link ReflectSentry} 报桥失效）⇒
 *       调 {@code TBAgent.retrofitClassesByNames(BaneTransformer.VANILLA_WATCH)} **把原版类上的桥/改写重新铺一遍**
 *       （这是"摘了就补"的最小可用形态）。</li>
 *   <li><b>【20261225 事故修复】已禁用“每 10 分钟无条件补课”</b>：11:56 局 11:54:33 的定期自愈把 43 个原版承载物
 *       整批 retransform，其中 10 个 VerifyError，ClientPacketListener 重转后被 某内容模组 的 Mixin handler 打崩
 *       （每移动/传送/移除包 NPE，客户端残影堆积/命中盒错位）。现在只有**真的发现服务类减少**才补课，且 120s 冷却；
 *       不再由时钟无条件触发。</li>
 * </ol>
 */
public final class ServiceWatch {

    /** 当前服务类数。 */
    public static final AtomicLong SERVICES = new AtomicLong();
    /** 服务数减少（疑似被摘）次数。 */
    public static final AtomicLong DETACHED = new AtomicLong();
    /** 触发补课（找回）次数。 */
    public static final AtomicLong REPAIRS = new AtomicLong();

    private static final long TICK_MS = 30000L;
    /** 【20261225】一次“被摘找回”后的最小冷却（原来这里还有一个 10 分钟无条件补课 SELF_HEAL_MS，已删除）。 */
    private static final long REPAIR_MIN_GAP_MS = 120000L;

    private static volatile boolean started = false;
    private static volatile int baseline = -1;
    /** 【修465】服务类**名单**基线（不再只看数量：能点名「谁不见了」）。 */
    private static volatile java.util.Set<String> baseNames = null;
    private static volatile long lastRepairMs = 0L;

    private ServiceWatch() {
    }

    public static void start(final Instrumentation inst, final AgentConfig cfg) {
        if (started) {
            return;
        }
        started = true;
        ThreadGuard.runLoop("servicewatch", new Runnable() {
            @Override
            public void run() {
                while (true) {
                    try {
                        Thread.sleep(LoadShed.period(TICK_MS)); // 【修468】降载放大
                    } catch (InterruptedException ie) {
                        return;
                    }
                    try {
                        tick(inst, cfg);
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        AgentLog.info("[修460 服务表] 已接线（每 30s 复查 modlauncher 服务类；减少 ⇒ 点名 + 补课找回）");
    }

    private static void tick(Instrumentation inst, AgentConfig cfg) {
        // 【修465】取**名单**（不是数量）
        java.util.Set<String> names = serviceClassNames(inst);
        int n = names.size();
        SERVICES.set(n);
        if (n <= 0) {
            // 【修463 补可视】以前这里静默 return ⇒ 看不出它到底跑没跑
            AgentLog.throttled("sw-nosvc", "[修460 服务表] 复查第 " + SERVICES.get()
                    + " 轮：尚未见到 modlauncher 服务类（可能尚未加载完）");
            return;
        }
        if (baseline < 0) {
            baseline = n;
            baseNames = names;
            AgentLog.info("[修460 服务表] 基线：modlauncher 服务类 " + n + " 个（名单已记档）");
            return;
        }
        // 【修465】点名：谁不见了（ServiceGuard / Excluder 类手法会**精确摘某一个**，看数量看不出来）
        java.util.Set<String> gone = new java.util.HashSet<String>(baseNames);
        gone.removeAll(names);
        if (!gone.isEmpty()) {
            DETACHED.incrementAndGet();
            AgentLog.warn("[修460 服务表] 服务类**减少 " + gone.size() + " 个**：" + gone
                    + " ⇒ 疑被对手摘掉/卸载（detachThirdPartyServiceJars / ServiceGuard 类手法）；立即补课找回");
            repair("服务被摘");
        }
        java.util.Set<String> added = new java.util.HashSet<String>(names);
        added.removeAll(baseNames);
        if (!added.isEmpty()) {
            AgentLog.info("[修460 服务表] 服务类新增 " + added.size() + " 个（审计）：" + added);
        }
        baseline = n;
        baseNames = names;
        // 【20261225 事故修复】这里原来有：
        //   if (CounterLevel.atLeast(CounterLevel.HARD) && now - lastRepairMs > SELF_HEAL_MS) repair("定期自愈");
        // 每 10 分钟无条件把 VANILLA_WATCH 43 个原版承载物整批 retransform。
        // 11:56 局 11:54:33 正是它触发：10 个 VerifyError + ClientPacketListener 重转后 某内容模组 Mixin handler 每包 NPE。
        // 现在不再有时钟触发的无条件补课；只有“服务类真的减少”（上面 gone 非空）才走 repair()。
    }

    /** 把原版类上的桥/改写重新铺一遍（"被摘找回"）。只在服务表真的减少时调用；120s 冷却。 */
    static void repair(String why) {
        try {
            long now = TrustedClock.monoMillis();
            if (lastRepairMs != 0L && now - lastRepairMs < REPAIR_MIN_GAP_MS) {
                AgentLog.info("[修460 找回] 冷却中（距上次 " + (now - lastRepairMs) + "ms < " + REPAIR_MIN_GAP_MS
                        + "ms）⇒ 本次不重复整批补课（原因：" + why + "）");
                return;
            }
            // 【20261225 第二轮 · 通用安全闸】已就绪（world=1）后绝不再整批重转原版承载物。
            //   11:54/11:56 两次事故都发生在世界运行中：43 类批量 retransform（含 ClientPacketListener 等
            //   第三方 Mixin handler 宿主）把客户端包处理打崩，10 个类 VerifyError。L1 已重挂 transformer，
            //   之后的新加载类会正常走管线；已在内存的类若缺桥，交由增量补课/下局恢复，不再以“整批重转”赌稳定。
            if (TBAgent.gameReadyConfirmed()) {
                AgentLog.warn("[修460 找回] 已就绪（world=1）⇒ 跳过整批原版类重转（原因：" + why
                        + "；防第三方 Mixin 宿主被打崩）。L1 重挂/增量补课仍生效；已加载类的桥缺失留待下局恢复");
                return;
            }
            lastRepairMs = now;
            int ok = TBAgent.retrofitClassesByNames(BaneTransformer.VANILLA_WATCH);
            REPAIRS.incrementAndGet();
            AgentLog.info("[修460 找回] 已补课原版类 " + ok + "/" + BaneTransformer.VANILLA_WATCH.size()
                    + "（原因：" + why + "；累计 " + REPAIRS.get() + " 次）");
        } catch (Throwable t) {
            AgentLog.warn("[修460 找回] 补课失败：" + t);
        }
    }

    /** 数"实现了 modlauncher 加载服务接口"的已加载类。 */
    private static int countServiceClasses(Instrumentation inst) {
        int n = 0;
        try {
            Class<?>[] all = inst == null ? null : inst.getAllLoadedClasses();
            if (all == null) {
                return 0;
            }
            Set<String> seen = new HashSet<String>();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isInterface() || c.isPrimitive() || c.isArray()) {
                    continue;
                }
                if (implementsLoadService(c) && seen.add(c.getName())) {
                    n++;
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 【修465】服务类**名单**（比数量敏感得多）。 */
    private static java.util.Set<String> serviceClassNames(Instrumentation inst) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        try {
            Class<?>[] all = inst == null ? null : inst.getAllLoadedClasses();
            if (all == null) {
                return out;
            }
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isInterface() || c.isPrimitive() || c.isArray()) {
                    continue;
                }
                if (implementsLoadService(c)) {
                    out.add(c.getName());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 结构判据：接口链里出现 ITransformationService（不看是哪一家）。 */
    private static boolean implementsLoadService(Class<?> c) {
        try {
            Class<?> k = c;
            while (k != null) {
                Class<?>[] ifs = k.getInterfaces();
                for (int i = 0; i < ifs.length; i++) {
                    Class<?> f = ifs[i];
                    if (f == null) {
                        continue;
                    }
                    String n = f.getName();
                    if (n != null && n.endsWith("ITransformationService")) {
                        return true;
                    }
                    if (implementsLoadService(f)) {
                        return true;
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 自证行片段。 */
    public static String line() {
        return "服务表(agent)=" + SERVICES.get() + "/摘" + DETACHED.get() + "/补" + REPAIRS.get();
    }
}