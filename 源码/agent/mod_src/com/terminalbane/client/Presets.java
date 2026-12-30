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
            BaneConfig.healthAlwaysFull = !"range".equals(n);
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

    /** 档位块的起始标记（与 {@link #apply} 里写的那行一致）。 */
    private static final String PRESET_HEAD = "# ==== 档位 ";

    /**
     * 把 agent 键写进 properties。
     *
     * <p><b>【CR88n · 2026-10-27】从「只追加」改成「先清旧档位块再追加」。</b>
     *
     * <p>旧行为（注释原文「只在末尾追加一段 —— 后出现的键会覆盖前面的」）的后果：
     * 每切一次档位就往文件尾堆一整套 11 个键，<b>旧块从不清理</b>。实机证据（10-27 自检 ⑰）：
     * 设备上的 {@code terminalbane-agent.properties} 有 6 套档位块、{@code safeMode} 出现 7 次
     * （第 320/325/336/349/361/374/386 行）—— 用户在 10-26 21:19–21:20 切了 6 次档。
     *
     * <p>为什么这是真问题（不只是"文件难看"）：
     * <ol>
     *   <li>Java {@code Properties} 后写覆盖先写 ⇒ 只有**最后一块**生效，前面 5 块是纯噪声；</li>
     *   <li>用户手工编辑文件时改的是**某一行**，很容易改到早先那块 ⇒ 改了却无效（本项目吃过同类亏）；</li>
     *   <li>每次切换都重写整个文件（最多 100KB），文件越长写入越慢。</li>
     * </ol>
     *
     * <p>现在的做法：把文件里所有以 {@link #PRESET_HEAD} 开头的块（从该行到下一个空行）整段删掉，
     * 再把新块追加到末尾。手工写的键（不在档位块里的）**一个都不动**。
     */
    private static void writeAgentKeys(String block) throws Exception {
        File f = new File("/storage/emulated/0/FCL/terminalbane-agent.properties");
        String old = f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
        if (old.length() > 200000) {
            old = old.substring(old.length() - 100000);
        }
        String cleaned = stripPresetBlocks(old);
        // 清理后若末尾已有换行就不再叠加，避免文件里越攒越多空行
        String tail = cleaned.endsWith("\n") || cleaned.isEmpty() ? cleaned : cleaned + "\n";
        Files.write(f.toPath(), (tail + block).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 【CR88n】删掉文件里**所有**档位块（{@code # ==== 档位 …} 起到下一个空行为止）。
     *
     * <p>只认 {@link #PRESET_HEAD} 这个我们自己写的标记 ⇒ 手写键不受影响；
     * 若某块结尾没有空行，则删到文件末（该块是最后一块的常见形态）。
     */
    static String stripPresetBlocks(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(text.length());
        boolean inBlock = false;
        for (String raw : text.split("\n", -1)) {
            String line = raw;
            if (line.startsWith(PRESET_HEAD)) {
                inBlock = true;
                continue;
            }
            if (inBlock) {
                if (line.trim().isEmpty()) {
                    inBlock = false;   // 块以空行结束；这个空行也不保留（下面统一补）
                }
                continue;
            }
            out.append(line).append('\n');
        }
        // 收尾：去掉多余的行尾空白（保留一个换行）
        int end = out.length();
        while (end > 0 && (out.charAt(end - 1) == '\n')) {
            end--;
        }
        String s = out.substring(0, end);
        return s.isEmpty() ? "" : s + "\n";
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
