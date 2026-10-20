package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 【修626-BI · 4】**配置档位**：把上百个开关收成四档，让人不必推理开关组合。
 *
 * <p>档位（名字→语义）：
 * <ul>
 *   <li>{@code conservative} 保守：保命全开，**少动手**（关掉行为追封/指纹追封/就绪前防线）。</li>
 *   <li>{@code standard} 标准：当前推荐配置（追封与防线都开，封印只针对点名目标）。</li>
 *   <li>{@code aggressive} 激进：全力打（封印不再限点名、连对练靶的渲染链也打）。</li>
 *   <li>{@code range} 纯靶：**安全模式**（只台账不干预）—— 用来"看着它干活"或排查崩溃。</li>
 * </ul>
 * mod 侧键**立即生效**；agent 侧键写入 {@code FCL/terminalbane-agent.properties}（**重启生效**）。
 */
public final class Presets {

    private Presets() {
    }

    /** @return 给人看的结果说明 */
    public static String apply(String name) {
        StringBuilder sb = new StringBuilder();
        try {
            String n = name == null ? "standard" : name.toLowerCase(java.util.Locale.ROOT);
            // ── mod 侧（立即生效）──
            BaneConfig.safeMode = "range".equals(n);
            BaneConfig.defenseEnabled = !"range".equals(n);
            BaneConfig.holderWard = !"range".equals(n);
            BaneConfig.holderWardRead = !"range".equals(n);
            BaneConfig.holderWardNoRemove = !"range".equals(n);
            BaneConfig.lethalCommandBlock = !"range".equals(n);
            BaneConfig.itemQuarantine = !"range".equals(n);
            BaneConfig.deathItemSweep = !"range".equals(n);
            BaneConfig.containerSweep = !"range".equals(n);
            BaneConfig.containerStaticScan = !"range".equals(n);
            BaneConfig.inventorySpillGate = !"range".equals(n);
            BaneConfig.playerTpGate = !"range".equals(n);
            BaneConfig.customPayloadGate = !"range".equals(n);
            BaneConfig.save();
            sb.append("mod 侧已生效；");
            // ── agent 侧（写入 properties，重启生效）──
            StringBuilder a = new StringBuilder();
            a.append("# ==== 档位 ").append(n).append("（由 mod 界面写入 ")
                    .append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date())).append("）====\n");
            if ("conservative".equals(n)) {
                a.append("safeMode=false\nbehaviorSeal=false\nfingerprintSeal=false\npreReadyDefense=false\n")
                 .append("autoSealInjected=false\nonlyDrillScope=true\nmixinGuard=true\nnoRetreatCritical=true\npreSealVerify=true\n");
            } else if ("standard".equals(n)) {
                a.append("safeMode=false\nbehaviorSeal=true\nfingerprintSeal=true\npreReadyDefense=true\n")
                 .append("autoSealInjected=true\nonlyDrillScope=true\nmixinGuard=true\nnoRetreatCritical=true\npreSealVerify=true\n")
                 .append("drillExemptMode=kind\ndrillExemptKinds=render,item,ui\n");
            } else if ("aggressive".equals(n)) {
                a.append("safeMode=false\nbehaviorSeal=true\nfingerprintSeal=true\npreReadyDefense=true\n")
                 .append("autoSealInjected=true\nonlyDrillScope=false\nmixinGuard=true\nnoRetreatCritical=true\npreSealVerify=true\n")
                 .append("drillExemptMode=none\n");
            } else {
                a.append("safeMode=true\n");
            }
            writeAgentKeys(a.toString());
            // 【修626-BJ · 5】写完**回读 + 用 agent 给的键清单校验**（防"键名写错 ⇒ 静默无效"）
            String ver = verifyAgentKeys(a.toString());
            sb.append("agent 侧已写入（**重启生效**）").append(ver);
            return sb.toString();
        } catch (Throwable t) {
            return "档位应用失败：" + t;
        }
    }

    /** 把 agent 键写进 properties（保留原文件内容，只在末尾追加一段 —— 后出现的键会覆盖前面的）。 */
    private static void writeAgentKeys(String block) throws Exception {
        File f = new File("/storage/emulated/0/FCL/terminalbane-agent.properties");
        String old = f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
        if (old.length() > 200000) {
            old = old.substring(old.length() - 100000);
        }
        Files.write(f.toPath(), (old + "\n" + block).getBytes(StandardCharsets.UTF_8));
    }

    /** 【修626-BJ · 5】回读并校验：清单里没有的键 ⇒ 明确报出来（不再静默无效）。 */
    private static String verifyAgentKeys(String block) {
        try {
            java.util.Set<String> known = new java.util.LinkedHashSet<String>();
            File manifest = new File("/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-agent-keys.txt");
            if (!manifest.isFile()) {
                manifest = new File("/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-agent-keys.txt");
            }
            if (manifest.isFile()) {
                for (String ln : Files.readAllLines(manifest.toPath(), StandardCharsets.UTF_8)) {
                    String t = ln == null ? "" : ln.trim();
                    if (t.length() > 1 && !t.startsWith("#")) {
                        known.add(t);
                    }
                }
            }
            java.util.List<String> unknown = new java.util.ArrayList<String>();
            int n = 0;
            for (String ln : block.split("\n")) {
                String t = ln == null ? "" : ln.trim();
                if (t.length() == 0 || t.startsWith("#")) {
                    continue;
                }
                int e = t.indexOf('=');
                if (e <= 0) {
                    continue;
                }
                n++;
                String k = t.substring(0, e).trim();
                if (!known.isEmpty() && !known.contains(k)) {
                    unknown.add(k);
                }
            }
            if (known.isEmpty()) {
                return "；⚠ 没找到键清单（terminalbane-agent-keys.txt）⇒ 无法校验键名";
            }
            if (!unknown.isEmpty()) {
                return "；⚠ **agent 不认识的键**（写错名会静默无效）：" + unknown;
            }
            return "；已校验 " + n + " 个键名（全部有效）";
        } catch (Throwable t) {
            return "；校验失败：" + t;
        }
    }

    /** 当前档位推断（给界面显示用）。 */
    public static String current() {
        try {
            if (BaneConfig.safeMode) {
                return "纯靶（安全模式）";
            }
            if (!BaneConfig.defenseEnabled) {
                return "自定义（保命关）";
            }
            return "自定义/标准";
        } catch (Throwable t) {
            return "未知";
        }
    }
}
