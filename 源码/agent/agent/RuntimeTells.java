package com.terminalbane.agent;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【CR86a · 2026-10-24】**运行时痕迹扫描**（从 TBAgent 里拆出来的第三块）。
 *
 * <p>扫的是"只在运行期才看得见"的三类东西，全部**只读、只记账**，不改任何字节
 * （除"伪仪器"那条会让封印立即落地，那是 BaneTransformer 的事）：
 * <ol>
 *   <li><b>动态 attach 入口</b>（攻防 #8）：`com.sun.tools.attach` 类被加载 ⇒ 可能有二次 agent
 *       重获 Instrumentation ⇒ {@link Tripwire} 拉闸；</li>
 *   <li><b>运行时伪仪器</b>：接口形状像 `ClassFileTransformer` 的第三方类；</li>
 *   <li><b>隐藏类 / Lambda 哨兵</b>：`defineHiddenClass` 与 lambdas 可藏逻辑，类名不可预期。</li>
 * </ol>
 *
 * <p><b>降噪纪律</b>（每条都是被日志刷屏逼出来的）：
 * <ul>
 *   <li>【修292】原版 / Forge / 启动器 / 我方类**一律不进本扫描**：对框架类做多余探测会触发
 *       Forge 的事件处理器构建 ⇒ 在非游戏类加载上下文里必然 CNFE ⇒ 就是每局
 *       「Could not find parent … / An error occurred building event handler」的来源；</li>
 *   <li>【修250】来源判定走 {@link ClassOrigin}（libraries/versions 正经居所不算可疑），
 *       不再裸看 `/sdcard`（FCL 下恒真，曾刷 2434 行）；</li>
 *   <li>【修424】隐藏类按**每分钟一行聚合**，明细折叠；</li>
 *   <li>lambda 明细限 8 条，之后只计数。</li>
 * </ul>
 *
 * <p>【CR85z】先跳过 {@link IsolationCopies} 的副本：副本是"只定义未初始化"的空壳，
 * 把它当"已加载的 attach 入口"会造成**误报 Tripwire**。
 */
final class RuntimeTells {

    /** 【修250】已计数的可疑合成类（去重，防周期扫描反复计数）+ 明细条数（限 8）。 */
    private static final Set<String> LAMBDA_SEEN = ConcurrentHashMap.newKeySet();
    private static volatile int lambdaDetails = 0;

    /** 【修424】隐藏类哨兵聚合（每分钟一行）。 */
    private static final Set<String> HIDDEN_OWNERS =
            java.util.Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static volatile long hiddenAggMs = 0L;

    private RuntimeTells() {
    }

    /** 扫一轮（由运行期看门狗每 2 轮调一次）。 */
    static void scanOnce() {
        try {
            java.lang.instrument.Instrumentation in = TBAgent.instRef();
            if (in == null) {
                return;
            }
            for (Class<?> c : in.getAllLoadedClasses()) {
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本别冒充"已加载的 attach 入口"
                    continue;
                }
                String n;
                try {
                    n = c.getName();
                } catch (Throwable ignored) {
                    continue;
                }
                if (n == null) {
                    continue;
                }
                // 【修292】框架/我方一律不扫（原因见类注释）
                if (n.startsWith("net.minecraft.") || n.startsWith("net.minecraftforge.")
                        || n.startsWith("cpw.mods.") || n.startsWith("com.terminalbane.")) {
                    continue;
                }
                if (n.startsWith("com.sun.tools.attach") || n.startsWith("sun.tools.attach")) {
                    Tripwire.trip("检出动态 attach 入口类已加载：" + n
                            + "（攻防 #8：二次 agent 可重获 Instrumentation）");
                    return;
                }
                pseudoInstrument(c, n);
                hiddenClass(c, n);
                lambdaSentinel(c, n);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RuntimeTells");
        }
    }

    /** 伪仪器：形状判定由 BaneTransformer 负责，这里只负责"发现即让它落地"。 */
    private static void pseudoInstrument(Class<?> c, String n) {
        try {
            if (BaneTransformer.markPseudoInstrumentRuntime(c)) {
                java.util.List<String> one = new java.util.ArrayList<String>();
                one.add(n.replace('.', '/'));
                TBAgent.retrofitClassesByNames(one); // 让伪仪器封印立即落地
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RuntimeTells");
        }
    }

    /**
     * 【修386-W36】隐藏类哨兵：`defineHiddenClass` 定义的类名带 `/0x…` 后缀、不在任何 jar 里。
     *
     * <p>红队第十二轮解剖：外部模组有 `LookupTransformer$DefineHiddenClassAdapter` + `DynamicTransformer`
     * ⇒ 这条通道原本只被修244 的 lambda 哨兵顺带看到，现在单独记账 + 点名 owner。
     */
    private static void hiddenClass(Class<?> c, String n) {
        try {
            AgentConfig cfg = TBAgent.liveCfg();
            if (cfg != null && !cfg.hiddenClassLog) {
                return;
            }
            if (!n.contains("/0x")) {
                return;
            }
            String owner = n.substring(0, n.indexOf("/0x"));
            if (!suspicious(c, n)) {
                return;
            }
            AgentLog.count("hidden386");
            HIDDEN_OWNERS.add(owner);
            long now = TrustedClock.monoMillis();
            if (now - hiddenAggMs > 60000L) {
                hiddenAggMs = now;
                AgentLog.info("[修386-W36 隐藏类] 近 1 分钟第三方 defineHiddenClass 创建" +
                        " 示例：" + owner + "（hidden 类名 " + n + "）" +
                        "｜本分钟涉及 owner 数=" + HIDDEN_OWNERS.size() +
                        "（细节已折叠，只报示例）");
                HIDDEN_OWNERS.clear();
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RuntimeTells");
        }
    }

    /**
     * 【修244 e3 / 修250】Lambda 哨兵：合成 lambda/hidden 类（lambda 入口可藏逻辑、类名不可预期）。
     *
     * <p>修250 把判据换成 {@link ClassOrigin}：老判据裸看 `/sdcard` 在 FCL 下恒真
     * ⇒ 原版/Forge/我方的合成类全被点名「第三方」刷屏 2434 行。
     */
    private static void lambdaSentinel(Class<?> c, String n) {
        try {
            AgentConfig cfg = TBAgent.liveCfg();
            if (cfg != null && !cfg.lambdaSentinel) {
                return;
            }
            if (!(n.contains("$$Lambda") || n.contains("/0x"))) {
                return;
            }
            if (!suspicious(c, n)) {
                return;
            }
            if (!LAMBDA_SEEN.add(n) || LAMBDA_SEEN.size() > 4096) {
                return;
            }
            AgentLog.count("lambda244");
            if (lambdaDetails < 8) {
                lambdaDetails++;
                java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
                String loc = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString();
                AgentLog.info("[修244 e3] Lambda 哨兵：可疑合成类 " + n
                        + "（lambda/hidden 入口可藏逻辑）来源=" + loc);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:RuntimeTells");
        }
    }

    /** 共同判据：来自 mods/可写目录，且不是框架/加载器/我方。 */
    private static boolean suspicious(Class<?> c, String n) {
        if (n.startsWith("com.terminalbane.")) {
            return false;
        }
        if (CallFix.isFrameworkClass(n)) {
            return false;
        }
        if (BaneTransformer.isLoaderInfra(n.replace('.', '/'))) {
            return false;
        }
        try {
            java.security.ProtectionDomain pd = c.getProtectionDomain();
            return ClassOrigin.fromMods(pd) || ClassOrigin.fromWritable(pd);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 自证行。 */
    static String line() {
        return "运行期痕迹=隐藏owner" + HIDDEN_OWNERS.size() + "/可疑合成类" + LAMBDA_SEEN.size()
                + "/明细" + lambdaDetails;
    }
}
