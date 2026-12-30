package com.terminalbane.agent;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修220】**@Overwrite 形态封堵**（啃的最后一块硬骨头）。
 * <p>
 * 为什么难：我们的 Mixin 封印只认 sponge 生成的 {@code handler$<hash>$<modid>$<name>} **调用点**；
 * 而 {@code @Overwrite} / 合并方法 / 自研注入 **根本不产生 handler$** —— 它的方法体被**直接合并进目标类**，
 * 于是"封印方法体"和"哑火调用点"两条路第一次全空（修212 的封印第 4 天然短板；实测 othermod 的 11 个
 * Mixin 全是这个形态）。
 * <p>
 * 但换个角度看：**合并进去的方法体，必然留下"指向它自己 mod 的调用点/字段引用"**
 * （它的 handler 代码不可能全是原版 API，一定会调它自己的 util / 常量 / 静态方法）。
 * 这些调用点是**结构性的、不可消除的暴露面** —— 除非它把所有逻辑都手抄进原版方法里。
 * <p>
 * 所以封堵做法是**目标侧**的（很关键：不改对手类、也不动它内部逻辑，只切它在原版里的那只手）：
 * <ol>
 *   <li>由 {@link MixinShapeAudit} 认出"是 Mixin 却不带 handler$"的类（形态判据）；</li>
 *   <li>推出它的**注入源根包**（{@code …/mixin/MixinFoo} → {@code …/}）；</li>
 *   <li>安装一条**只作用于目标侧**的调用点规则：
 *     {@code net/minecraft/,net/minecraftforge/,org/spongepowered/#<根包>|*|*=NEUTER}
 *     ⇒ **只在被改写的是原版/Forge 类时**，凡调用点 owner 含该根包 ⇒ 等长哑火。</li>
 * </ol>
 * 安全性：① 原版自己不会调用第三方 mod 的类 —— 所以"原版类里出现该根包的调用点"本身就是**注入铁证**；
 * ② 规则带目标侧过滤 ⇒ **不切对手自己内部的调用**（它的正常功能不受影响，只是伸进原版的那只手被砍），
 * 也不影响其它 mod。上限定为 {@value #MAX} 个注入源，防灌爆。
 */
public final class OverwriteSeal {

    private OverwriteSeal() {
    }

    /** 已安装的注入源（根包 → 安装时刻 ms）。 */
    private static final Map<String, Long> INSTALLED = new ConcurrentHashMap<String, Long>();

    /** 注入源上限（防灌爆）。 */
    private static final int MAX = 24;

    /** 目标侧过滤：只有这些"被改写的类"才适用本规则。 */
    private static final String TARGET_SIDE =
            "net/minecraft/,net/minecraftforge/,org/spongepowered/";

    /**
     * 认出 @Overwrite 形态的 Mixin 时调用（由 BaneTransformer 在 Mixin 形态审计命中处调）。
     */
    public static void note(AgentConfig cfg, String mixinSlashName) {
        try {
            if (cfg == null || !cfg.overwriteSeal || mixinSlashName == null || mixinSlashName.isEmpty()) {
                return;
            }
            String root = rootOf(mixinSlashName);
            if (root == null || root.isEmpty()) {
                return;
            }
            // 【第32轮修222】最小长度校验：根包过短/过通用时，owner 的 contains 会命中大量无关类（误伤面）。
            // 至少要有 2 段包名（含 1 个斜杠）且长度 ≥8，否则**不安装**（宁可漏，不可误伤）。
            if (root.indexOf('/') < 0 || root.length() < 8) {
                AgentLog.info("[@Overwrite封堵] 跳过：注入源根包过短/过通用（" + root + "），"
                        + "owner contains 误伤面太大 ⇒ 不安装规则（形态已记录，可人工研判）");
                return;
            }
            if (INSTALLED.containsKey(root) || INSTALLED.size() >= MAX) {
                return;
            }
            // 规则：目标侧=原版/Forge；owner 含该注入源根包 → NEUTER（等长哑火）
            String rule = TARGET_SIDE + "#" + root + "|*|*=NEUTER";
            // 【20261227】自动安装的目标侧规则（parseAuto ⇒ 不进入 Mixin 注入方法体内部）
            CallFix fx = CallFix.parseAuto(rule);
            if (fx == null || !fx.usable()) {
                return;
            }
            INSTALLED.put(root, Long.valueOf(System.currentTimeMillis()));
            cfg.callFixes.add(fx);
            AgentLog.info("[@Overwrite封堵] 注入源=" + root + "（形态=Mixin 但不带 handler$）"
                    + " → 已安装目标侧规则：" + rule
                    + "（原版/Forge 类里凡是调用它的地方 ⇒ 等长哑火；不碰它自己内部的调用）");
            // 【第32轮修221】主动补课：规则对“**已经加载过**的目标类”不生效 —— 这里入队，
            // 后台线程稍后把这些目标类 retransform 一遍，让新规则落到它们身上。
            scheduleRetrofit(root, cfg);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 从 Mixin 类名推出"注入源根包"：
     * {@code net/example/othermod/mixin/MixinEntityTickList} → {@code net/example/othermod/}；
     * 若不在 mixin/core/asm 之类的子包里 → 退化为**类本身**（精确打击）。
     */
    static String rootOf(String slashName) {
        try {
            String[] seg = slashName.split("/");
            if (seg.length < 3) {
                return slashName;
            }
            String parent = seg[seg.length - 2].toLowerCase(Locale.ROOT);
            boolean inMixinPkg = "mixin".equals(parent) || "mixins".equals(parent)
                    || "core".equals(parent) || "asm".equals(parent) || "transformers".equals(parent);
            if (!inMixinPkg) {
                return slashName;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < seg.length - 2; i++) {
                sb.append(seg[i]).append('/');
            }
            return sb.length() == 0 ? slashName : sb.toString();
        } catch (Throwable ignored) {
            return slashName;
        }
    }


    // ==================================================================================
    // 【第32轮修221】**安装后主动补课**
    // ----------------------------------------------------------------------------------
    // 规则只对“**之后**被 transform 的类”生效；而对手的注入往往发生在很早（目标类早加载完了）。
    // 所以规则一装好就入队，后台线程稍后调 TBAgent.retrofitInjectTraces：
    //  它只挑“**真的引用了该注入源**”的已加载框架类（从类的资源字节里查）做 retransform，
    //  数量有上限（budget），并且走 TBAgent 的“自己发起”标记（跳过基线还原、不会被当成对手改写）。
    // ==================================================================================
    private static final java.util.Set<String> QUEUED =
            java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());
    private static volatile Thread worker = null;

    /** 入队一个待补课的注入源。 */
    private static void scheduleRetrofit(String root, AgentConfig cfg) {
        try {
            if (cfg == null || !cfg.injectRetrofit || root == null || root.isEmpty()) {
                return;
            }
            if (!QUEUED.add(root)) {
                return;
            }
            if (worker == null) {
                synchronized (OverwriteSeal.class) {
                    if (worker == null) {
                        worker = new Thread(new Runnable() {
                            public void run() {
                    // 【修399】先设 TCCL（否则 Forge 事件系统用 App loader 解析事件类 ⇒ 污染 eventbus ⇒ 启动崩）
                    TBAgent.applyGameContextLoader();
                                loop();
                            }
                        }, "terminalbane-inject-retrofit");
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
            String root = null;
            try {
                synchronized (QUEUED) {
                    java.util.Iterator<String> it = QUEUED.iterator();
                    if (it.hasNext()) {
                        root = it.next();
                        it.remove();
                    }
                }
                if (root == null) {
                    Thread.sleep(1000L);
                    continue;
                }
                Thread.sleep(1500L); // 等这一轮的 mixin 应用/类加载走完，再回头补课
                int n = TBAgent.retrofitInjectTraces(root, 12);
                AgentLog.info("[@Overwrite封堵·主动补课] " + root + " → 已对 " + n
                        + " 个“已加载且引用了该注入源”的框架类做 retransform（新规则即刻生效）");
            } catch (Throwable ignored) {
            }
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

    /** 统计一行。 */
    public static String summaryLine() {
        try {
            if (INSTALLED.isEmpty()) {
                return "无（未见过 @Overwrite 形态）";
            }
            StringBuilder sb = new StringBuilder();
            for (String k : INSTALLED.keySet()) {
                if (sb.length() > 0) {
                    sb.append('、');
                }
                sb.append(k);
                if (sb.length() > 120) {
                    break;
                }
            }
            return "注入源×" + INSTALLED.size() + "：" + sb;
        } catch (Throwable ignored) {
            return "不可用";
        }
    }
}