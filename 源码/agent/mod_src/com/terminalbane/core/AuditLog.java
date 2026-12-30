package com.terminalbane.core;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审计 / 情报数据源（第31轮修12 · **通用**，B 组 9 + D 组 13、14）。
 * <p>
 * 三块数据：
 * <ol>
 *   <li><b>agent 统计</b>：读 {@code /storage/emulated/0/FCL/terminalbane-agent-stats.txt}
 *       （agent 每 60 秒写一次：基线类数 / 已还原类数 / 已改写类数 / 危险技术计数）；</li>
 *   <li><b>模组画像</b>：遍历 Forge 的 mod 列表，给出每个**第三方 mod**的 id / 名称 / 版本；</li>
 *   <li><b>危险技术排行</b>：agent 侧累计的「来源类 → 技术 → 次数」，按次数排序。</li>
 * </ol>
 * 全部只读，不参与任何拦截判定。
 */
public final class AuditLog {

    /** agent 侧统计文件（与 TBAgent#startStatsWriter 约定一致）。 */
    public static final String STATS_PATH = "/storage/emulated/0/FCL/terminalbane-agent-stats.txt";

    private static final long READ_INTERVAL_MS = 5000L;

    private static final Map<String, String> STATS = new LinkedHashMap<>();
    /** 危险技术：来源类 → 次数（key = 类名 + "@" + 技术名）。 */
    private static final Map<String, Integer> DANGER = new LinkedHashMap<>();
    private static long lastRead = 0L;

    private AuditLog() {
    }

    /** 刷新统计数据（每 5 秒最多读一次盘）。 */
    public static synchronized void refresh() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastRead < READ_INTERVAL_MS) {
                return;
            }
            lastRead = now;
            File file = new File(STATS_PATH);
            if (!file.isFile()) {
                return;
            }
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            Map<String, String> stats = new LinkedHashMap<>();
            Map<String, Integer> danger = new LinkedHashMap<>();
            for (String raw : lines) {
                if (raw == null) {
                    continue;
                }
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1).trim();
                if ("danger".equals(key)) {
                    // 约定格式：danger=<来源类>#<技术>#<次数>
                    String[] parts = value.split("#");
                    if (parts.length >= 3) {
                        try {
                            danger.put(parts[0] + "@" + parts[1], Integer.parseInt(parts[2].trim()));
                        } catch (Throwable ignored) {
                        }
                    }
                    continue;
                }
                stats.put(key, value);
            }
            STATS.clear();
            STATS.putAll(stats);
            if (!danger.isEmpty()) {
                DANGER.clear();
                DANGER.putAll(danger);
            }
        } catch (Throwable ignored) {
        }
    }

    /** agent 统计字段（如 baselineClasses / restoredClasses / patchedClasses / tech）。 */
    public static String stat(String key, String def) {
        refresh();
        String v = STATS.get(key);
        return v == null || v.isEmpty() ? def : v;
    }

    /** agent 是否在写统计文件。 */
    public static boolean agentStatsAlive() {
        refresh();
        return !STATS.isEmpty();
    }

    /** 危险技术排行（次数降序；最多 n 条）。 */
    public static List<String> dangerRank(int n) {
        refresh();
        List<String> out = new ArrayList<>();
        try {
            List<Map.Entry<String, Integer>> list = new ArrayList<>(DANGER.entrySet());
            Collections.sort(list, (a, b) -> Integer.compare(b.getValue(), a.getValue()));
            for (int i = 0; i < list.size() && out.size() < n; i++) {
                Map.Entry<String, Integer> e = list.get(i);
                String[] parts = e.getKey().split("@");
                String cls = shorten(parts[0], 26);
                String kind = parts.length > 1 ? parts[1] : "?";
                out.add("§c" + (i + 1) + ". §f" + cls + " §7· " + kind + " ×" + e.getValue());
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 模组画像：第三方 mod 的 id / 名称 / 版本（最多 n 条）。 */
    public static List<String> modProfiles(int n) {
        List<String> out = new ArrayList<>();
        try {
            for (net.minecraftforge.forgespi.language.IModInfo info
                    : net.minecraftforge.fml.ModList.get().getMods()) {
                if (out.size() >= n) {
                    break;
                }
                String id = info.getModId();
                if ("minecraft".equals(id) || "forge".equals(id) || "terminalbane".equals(id)) {
                    continue;
                }
                String name = info.getDisplayName();
                String version = "";
                try {
                    version = info.getVersion() == null ? "" : info.getVersion().toString();
                } catch (Throwable ignored) {
                }
                out.add("§7· §f" + shorten(name, 18) + " §8(" + id + " " + version + ")");
            }
        } catch (Throwable ignored) {
        }
        if (out.isEmpty()) {
            out.add("§7（没有第三方 mod）");
        }
        return out;
    }

    /** 第三方 mod 数量。 */
    public static int modCount() {
        try {
            int n = 0;
            for (net.minecraftforge.forgespi.language.IModInfo info
                    : net.minecraftforge.fml.ModList.get().getMods()) {
                String id = info.getModId();
                if (!"minecraft".equals(id) && !"forge".equals(id) && !"terminalbane".equals(id)) {
                    n++;
                }
            }
            return n;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 审计事件流（mod 侧 + agent 侧合并，最近的在前）。 */
    public static List<String> auditLines(int n) {
        List<String> out = new ArrayList<>();
        try {
            out.addAll(HookBridge.recentEvents(Math.max(0, n / 2)));
        } catch (Throwable ignored) {
        }
        try {
            out.addAll(GuardEvents.recent(n));
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String shorten(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}