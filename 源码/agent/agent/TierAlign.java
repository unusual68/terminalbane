package com.terminalbane.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;

/**
 * 【修1024】拦截档位对齐（mod ↔ agent）：审查 A7 指出两侧档位会分叉——mod 的界面按钮只改
 * {@code BaneConfig.interceptionTier}（设备实测 0 观测），agent 自己的 properties 却是 1（标准/全量）
 * ⇒ 用户以为"全局观测"，agent 仍在字节层封印/改调用点；而 agent 侧 1 与 2 档行为原本完全相同。
 *
 * <p>本类做两件事：
 * <ol>
 *   <li><b>启动/运行期对账</b>：读 mod 侧配置文件里的 {@code interceptionTier}——
 *       【修1097 起】**读到即以其为准**（mod 配置是用户唯一可见可改的入口；旧版取"两侧更保守的一档"
 *       导致 UI 切到 2 档后生效值仍是 agent 的 1 档，主动判据整局不开）。读不到 mod 配置时退回
 *       agent 自己的值（不会把用户锁死）；要恢复"agent 保守优先"，把 {@code tierAlignWithMod} 关掉。</li>
 *   <li><b>1/2 档语义差异</b>：1 档（防御）允许封显式名单/原版宿主，但**不做**自动追封第三方类
 *       （行为追封/结构全返回/指纹追封属"主动让对手失效"）；2 档才放开。{@link #allowsAutoOffense}。</li>
 * </ol>
 *
 * <p><b>契约状态（修1063 更新）</b>：mod 侧 {@code BaneConfig.applyInterceptionTier} 已在切档后
 * 反射调用 {@code TBAgent.setInterceptionTier}（修1029 接线，接线失败会在 mod 日志留
 * {@code tierSync.agentSide} 留痕）——本类的"取更保守一侧"保留为**兜底**（agent 未加载/旧 mod 场景）。
 */
final class TierAlign {

    private static final String DEFAULT_MOD_CONFIG =
            "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties";
    /** mod 配置文件缓存 5 秒（UI 切档后文件 mtime 立即变，5s 内生效）。 */
    private static final long CACHE_MS = 5000L;

    private static volatile int modTier = -1;
    private static volatile long modReadAt = 0L;
    private static volatile String modSource = "未读";
    private static volatile long lastReconcileCfg = 0L;
    private static volatile String lastReconcile = "未对账";
    /** 【修1070】"mod 配置找不到"提示的节流（10 分钟一次）。 */
    private static volatile long lastNoneWarnMs = 0L;

    private TierAlign() {
    }

    /** 生效档位 = mod 配置可读时**以 mod 为准**；读不到才退回 agent 自己的值。 */
    static int effectiveTier(AgentConfig cfg) {
        int a = cfg == null ? 2 : clampTier(cfg.interceptionTier);
        try {
            int m = modTierCfg(cfg);
            // 【修1097】★档位单源化★：12-03 局实证 agent=1 / mod=2 ⇒ 取 min 后恒为 1，
            //   用户在游戏内把档位切到「标准(2)」却永远开不了主动判据，面板与行为长期不一致。
            //   mod 配置文件是用户唯一能看见、能改的入口（agent 的 properties 是装机时躺着的），
            //   因此"读到即以其为准"；要保留 agent 的保守值，把 tierAlignWithMod 关掉即可。
            if (m >= 0) {
                return m;
            }
        } catch (Throwable t) {
            AgentLog.count("silent:tierAlign");
        }
        return a;
    }

    /** 观测档（0）：agent 一个字节都不改（与 InterventionPolicy 现有判据同义，但两侧合并后取值）。 */
    static boolean isObserve(AgentConfig cfg) {
        return effectiveTier(cfg) <= 0;
    }

    /** 是否允许"主动进攻"类自动判据（行为追封 / 结构全返回自动面 / 指纹追封）：只有 2 档允许。 */
    static boolean allowsAutoOffense(AgentConfig cfg) {
        if (!cfg.tierAlignWithMod) {
            return cfg.interceptionTier >= 2;   // 用户显式关掉对账 ⇒ 退回 agent 自己的刻度
        }
        return effectiveTier(cfg) >= 2;
    }

    /** 防御档（1）是否允许整类封第三方来源的类（只封显式名单/原版宿主 ⇒ false）。 */
    static boolean allowsThirdPartyWholeClassSeal(AgentConfig cfg, String slashName,
                                                  java.security.ProtectionDomain pd) {
        if (effectiveTier(cfg) >= 2) {
            return true;
        }
        if (cfg == null || cfg.isExplicitlyNamed(slashName)) {
            return true;   // 用户显式点名 = 用户意图，防御档也允许
        }
        // 【修1025】原版/框架宿主**永远允许**：对手会把 handler 注入原版宿主（foreign$* 等），
        //   这类宿主的 codeSource 正常在游戏 jar；但离线/注入模拟时 PD 可能被标成 mods 来源
        //   ⇒ 只看来源会把"防御宿主"误判成"第三方 mod 类"（2026-11-29 ④i 实测红）。
        if (isVanillaOrFrameworkHost(slashName)) {
            return true;
        }
        return !fromMods(pd);   // 其余第三方类：防御档不主动封（防误伤玩家在用的内容 mod）
    }

    /** 启动 / 热重载对账：把两侧档位摊在日志里（分叉时 WARN 一次），并给出生效值。 */
    static void reconcile(AgentConfig cfg) {
        try {
            if (cfg == null) {
                return;
            }
            long src = System.identityHashCode(cfg);
            int m = modTierCfg(cfg);
            int a = clampTier(cfg.interceptionTier);
            int eff = effectiveTier(cfg);
            String txt = "档位对账：agent=" + a + " / mod=" + (m < 0 ? "未读到" : String.valueOf(m))
                    + " ⇒ 生效=" + eff + (m >= 0 && m != a ? "（以 mod 显式配置为准·修1097）" : "");
            if (lastReconcileCfg != 0L && lastReconcileCfg != src) {
                AgentLog.info("[修1024 " + txt + "]");
            } else if (!txt.equals(lastReconcile)) {
                AgentLog.info("[修1024 " + txt + "]");
            }
            if (m >= 0 && m != a) {
                AgentLog.warn("[修1097 档位分叉] mod=" + m + " 与 agent=" + a + " 不一致 ⇒ 生效=" + eff
                        + "（以 mod 为准：它是用户在游戏内实际操作的入口；"
                        + "要让 agent 侧保守优先，请把 tierAlignWithMod 设为 false）");
                // 【修1045】把后果写明白：档位 0 = 观测，agent **一个字节都不改**。
                //   12-01 局实证：agent=1 / mod=0 ⇒ 生效 0 ⇒ 封印对账单"名单 199 条｜封了 0 个方法"，
                //   对手实体/换类器全部原样运行，用户只看到"杀不死、人被换类后动不了"。
                if (eff <= 0) {
                    AgentLog.warn("[修1045 档位=观测] 生效档位 0 ⇒ agent 本局**只记录、不改任何字节**："
                            + "整类封印/调用点修复/按需重定义全部不生效。"
                            + "要真正动手，请把 config/terminalbane.properties 的 interceptionTier 改为 2"
                            + "（或游戏内档位按钮切到「标准」）。源=" + modSource);
                }
            }
            lastReconcileCfg = src;
            lastReconcile = txt;
        } catch (Throwable t) {
            AgentLog.count("silent:tierAlign");
        }
    }

    static String line() {
        return "档位对账=" + lastReconcile + "｜源=" + modSource;
    }

    // ── mod 配置读取 ──────────────────────────────────────────────────────────

    private static int modTierCfg(AgentConfig cfg) {
        if (cfg != null && !cfg.tierAlignWithMod) {
            return -1;
        }
        // 【修1025】测试态不读设备 mod 配置：自检/离线 Java 测试会构造合成 AgentConfig 并断言
        //   "标准档仍会封印"，若此时去读宿主 /sdcard 上真实的 mod 档位（设备上可能是 0 观测），
        //   测试结果就取决于容器外状态 = 不稳定（也是"测试态隔离"纪律的一部分，见 TestMode 头注）。
        if (TestMode.on()) {
            modTier = -1;
            modSource = "test-mode（不读设备 mod 配置）";
            return -1;
        }
        long now = TrustedClock.monoMillis();
        if (modReadAt != 0L && now - modReadAt < CACHE_MS) {
            return modTier;
        }
        modReadAt = now;
        try {
            File f = modConfigFile(cfg);
            if (f == null || !f.isFile()) {
                modTier = -1;
                modSource = "none";
                // 【修1070 探测失败可见化】旧版只 silent:tierAlign 计数——"对账读不到 mod 配置"
                //   的具体原因（路径不存在/实例目录不对）用户无从得知，只会看到档位没生效。
                //   每 10 分钟提一次（AgentLog.infoOnce 是按 key 全程一次，不适合持续状态）。
                long t0 = TrustedClock.monoMillis();
                if (t0 - lastNoneWarnMs > 600_000L) {
                    lastNoneWarnMs = t0;
                    AgentLog.info("[修1070 档位对账] 未找到 mod 配置文件（对账退回 agent 档位）："
                            + "尝试过 modsDir 推导与默认路径 " + DEFAULT_MOD_CONFIG
                            + "；请确认 modsDir 配置指向本实例 mods 目录");
                }
                return -1;
            }
            String v = readTier(f);
            modTier = clampTier(parseInt(v, -1));
            modSource = f.getAbsolutePath() + "#" + v;
            return modTier;
        } catch (Throwable t) {
            modTier = -1;
            modSource = "err:" + t.getClass().getSimpleName();
            return -1;
        }
    }

    private static File modConfigFile(AgentConfig cfg) {
        try {
            if (cfg != null && cfg.modsDir != null && cfg.modsDir.length() > 3) {
                File mods = new File(cfg.modsDir);
                File ver = mods.getParentFile();
                if (ver != null) {
                    File f = new File(new File(ver, "config"), "terminalbane.properties");
                    if (f.isFile()) {
                        return f;
                    }
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:tierAlign");
        }
        File d = new File(DEFAULT_MOD_CONFIG);
        return d.isFile() ? d : null;
    }

    /** 只找 `interceptionTier=` 一行（不整份 Properties.load：该文件很大且含中文注释）。 */
    private static String readTier(File f) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith("interceptionTier=")) {
                    return t.substring("interceptionTier=".length()).trim();
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:tierAlign");
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable t) {
                AgentLog.count("silent:tierAlign");
            }
        }
        return "";
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static int clampTier(int v) {
        return Math.max(0, Math.min(2, v));
    }

    /** 【修1025】原版/框架宿主判据（与 AgentConfigViews.isVanillaHost 同口径，供防御档豁免用）。 */
    private static boolean isVanillaOrFrameworkHost(String slashOrDot) {
        if (slashOrDot == null) {
            return false;
        }
        String n = slashOrDot.replace('/', '.').toLowerCase(java.util.Locale.ROOT);
        return n.startsWith("net.minecraft.") || n.startsWith("com.mojang.")
                || n.startsWith("net.minecraftforge.") || n.startsWith("cpw.mods.")
                || n.startsWith("org.spongepowered.");
    }

    /** 类来源是否在 mods/ 下（第三方）——只用于"防御档不主动封第三方整类"这一条判据。 */
    private static boolean fromMods(java.security.ProtectionDomain pd) {
        try {
            if (pd == null || pd.getCodeSource() == null || pd.getCodeSource().getLocation() == null) {
                return false;
            }
            String loc = pd.getCodeSource().getLocation().toString().replace('\\', '/');
            return loc.contains("/mods/") || loc.contains("/mods");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1024】给 mod 侧对账用的只读值（未读到 ⇒ -1）。 */
    static int modTierForReport() {
        return modTier;
    }

    /** 诊断用：最后一次读到的 mod 配置来源（含 tier 原值）。 */
    static String sourceLine() {
        return modSource;
    }
}
