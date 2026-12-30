package com.terminalbane.agent;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【车45DH · 修579】<b>渲染链注入封堵</b>（把「渲染第③条」从点名升级为可拦）。
 *
 * <p>配套 {@link RenderChainAudit}：后者在渲染/HUD 宿主的<b>运行期字节</b>里扫出「外部引用候选 token」，
 * 本类拿到 token 后按与 {@link OverwriteSeal} 相同的**目标侧**范式动手：
 * <ol>
 *   <li>从 token 推**根包**（两段；最小长度 8 校验同修222）；</li>
 *   <li>安装规则 {@code net/minecraft/,net/minecraftforge/,org/spongepowered/#<根包>|*|*=NEUTER}
 *       ⇒ <b>只在被改写的是原版/Forge 类时</b>，凡调用点 owner 含该根包 ⇒ 等长哑火
 *       （不碰对手自己内部的调用）；</li>
 *   <li>入队「主动补课」：后台线程对**已加载且引用了该源**的框架类做 retransform，让新规则即刻生效
 *       （同修221 模式，自带线程与队列）。</li>
 * </ol>
 *
 * <p>安全：根包最小长度/两段校验；上限 {@value #MAX} 个源；token 已过 RenderChainAudit 白名单；
 * 排除原版/常见库/我方前缀（双保险）。开关 {@code renderChainSeal}（默认 true）。
 */
public final class RenderChainSeal {

    private RenderChainSeal() {
    }

    /**
     * 【20261227】构造“目标侧自动规则”（= 原版/Forge 类里调用该注入源 ⇒ 等长哑火）。
     * <p>用 {@link CallFix#parseAuto(String)} 安装 ⇒ {@code skipInjectedBodies=true}：
     * 规则只处理原版/Forge 类**自身方法体**里的第三方调用（@Overwrite/coremod 场景），
     * **不进入** Mixin 注入生成的 handler$/mixin$/foreign$ 方法体内部。
     * <p>package-private：供自测/审计直接核对规则形态（安装路径不变）。
     */
    static CallFix ruleForRoot(String root) {
        return CallFix.parseAuto(TARGET_SIDE + "#" + root + "|*|*=NEUTER");
    }

    /** 已安装的注入源（根包 → 安装时刻 ms）。 */
    private static final Map<String, Long> INSTALLED = new ConcurrentHashMap<String, Long>();
    /** 注入源上限（防灌爆）。 */
    private static final int MAX = 16;
    /** 目标侧过滤：只有这些"被改写的类"才适用本规则。 */
    private static final String TARGET_SIDE =
            "net/minecraft/,net/minecraftforge/,org/spongepowered/";

    /**
     * 由 {@link RenderChainAudit} 命中 token 时调用。
     *
     * @param host   宿主类（点名用）
     * @param tokens 外部引用候选（已过白名单）
     */
    public static void sealAll(AgentConfig cfg, String host, java.util.Collection<String> tokens) {
        try {
            if (cfg == null || !cfg.renderChainSeal || tokens == null || tokens.isEmpty()) {
                return;
            }
            for (String t : tokens) {
                String root = rootOf(t);
                if (root == null) {
                    continue;
                }
                if (INSTALLED.containsKey(root) || INSTALLED.size() >= MAX) {
                    continue;
                }
                String rule = TARGET_SIDE + "#" + root + "|*|*=NEUTER";
                // 【20261227】这是**自动安装**的目标侧规则（parseAuto ⇒ skipInjectedBodies=true）：
                //   仍可处理原版/Forge 类**自身方法体**里的第三方调用（@Overwrite/coremod 场景），
                //   但不得进入 Mixin 注入生成的 handler$/mixin$/foreign$ 方法体内部（否则会把
                //   模组自己的 API 调用哑火成 null/0 ⇒ 20:43 NPE）。
                CallFix fx = ruleForRoot(root);
                if (fx == null || !fx.usable()) {
                    continue;
                }
                INSTALLED.put(root, Long.valueOf(System.currentTimeMillis()));
                cfg.callFixes.add(fx);
                AgentLog.info("[车45DH渲染链封堵] 源=" + root + "（宿主=" + host + "，token=" + t + "）"
                        + " → 已安装目标侧规则：" + rule
                        + "（原版/Forge 类里凡是调用它的地方 ⇒ 等长哑火；不碰它自己内部的调用）");
                // 【车45DK · 修582】喂嫌疑聚合板（P1）
                Suspects.note("渲染链", "已封目标侧规则 " + rule, root);
                // 【20261224】补课只针对该宿主类：不再全表扫描 + 批量重转换原版类（分配风暴/安全点停顿）。
                scheduleRetrofit(root, cfg, host);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 从 token 推「注入源根包」：取前两段（如 {@code com/evil/render/Hook} → {@code com/evil/}）。
     * 校验：至少两段、长度 ≥8（同修222，防 owner contains 误伤）；排除原版/库/我方前缀。
     */
    static String rootOf(String token) {
        try {
            if (token == null) {
                return null;
            }
            // 共享渲染库引用不是异常注入证据，不能由一个 token 扩大到整个根包。
            String s = token.replace('.', '/');
            if (RenderClassGuard.isSharedRenderClass(s) || AllReturnAuto.isSharedInfraPackage(s)) {
                return null;
            }
            String[] seg = s.split("/");
            if (seg.length < 2) {
                return null;
            }
            String root = seg[0] + "/" + seg[1] + "/";
            if (root.indexOf('/') < 0 || root.length() < 8) {
                return null;
            }
            String low = root.toLowerCase(Locale.ROOT);
            if (low.startsWith("net/minecraft") || low.startsWith("java/") || low.startsWith("javax/")
                    || low.startsWith("jdk/") || low.startsWith("sun/") || low.startsWith("com/mojang")
                    || low.startsWith("org/spongepowered") || low.startsWith("cpw/mods")
                    || low.startsWith("com/terminalbane") || low.startsWith("org/lwjgl")
                    || low.startsWith("it/unimi") || low.startsWith("io/netty")) {
                return null;
            }
            return root;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ================== 主动补课（同修221 模式：自带队列+守护线程） ==================
    /** 队列元素 = {root, hostDot}。只对宿主类补课，不再扫全部已加载类。 */
    private static final java.util.ArrayDeque<String[]> QUEUED = new java.util.ArrayDeque<String[]>();
    private static volatile Thread worker = null;

    private static void scheduleRetrofit(String root, AgentConfig cfg, String host) {
        try {
            if (cfg == null || !cfg.injectRetrofit || root == null || root.isEmpty()
                    || host == null || host.isEmpty()) {
                return;
            }
            String hostDot = host.replace('/', '.');
            synchronized (QUEUED) {
                if (QUEUED.size() >= 32) {
                    return;
                }
                for (String[] q : QUEUED) {
                    if (q != null && root.equals(q[0]) && hostDot.equals(q[1])) {
                        return;
                    }
                }
                QUEUED.addLast(new String[]{root, hostDot});
            }
            if (worker == null) {
                synchronized (RenderChainSeal.class) {
                    if (worker == null) {
                        worker = new Thread(new Runnable() {
                            public void run() {
                                TBAgent.applyGameContextLoader();
                                loop();
                            }
                        }, "terminalbane-renderseal-retrofit");
                        worker.setDaemon(true);
                        worker.start();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void loop() {
        while (true) {
            try {
                String[] item;
                synchronized (QUEUED) {
                    item = QUEUED.pollFirst();
                }
                if (item == null) {
                    Thread.sleep(1000L);
                    continue;
                }
                Thread.sleep(1500L);
                // 【20261224】堆压 ≥75% 时先欠着，避免在 GC 高压期再做重转换/类读取。
                if (heapHigh()) {
                    synchronized (QUEUED) {
                        QUEUED.addFirst(item);
                    }
                    Thread.sleep(5000L);
                    continue;
                }
                java.lang.instrument.Instrumentation inst = TBAgent.instRef();
                int n = inst == null ? 0 : RetrofitExec.injectHost(inst, item[1], item[0]);
                AgentLog.info("[车45DH渲染链封堵·补课] 源=" + item[0] + " 宿主=" + item[1]
                        + " → 只对宿主做 retransform " + n + " 次（不再全表扫描/批量重转换）");
                Thread.sleep(1000L);
            } catch (Throwable ignored) {
                try {
                    Thread.sleep(1000L);
                } catch (Throwable ignored2) {
                    /* 允许：忽略 */
                }
            }
        }
    }

    /** 粗判堆压：用于让补课线程在 GC 高压期让路。 */
    private static boolean heapHigh() {
        try {
            Runtime r = Runtime.getRuntime();
            long max = r.maxMemory();
            if (max <= 0L) {
                return false;
            }
            long used = r.totalMemory() - r.freeMemory();
            return used * 100L / max >= 75L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 已封堵的注入源数量。 */
    public static int size() {
        try {
            return INSTALLED.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }
}