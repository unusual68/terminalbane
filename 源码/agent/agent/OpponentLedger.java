package com.terminalbane.agent;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 【修1060】对手点名档案（mod 侧 {@code OpponentLedger} 落盘的对抗实体类名单）。
 *
 * <h2>堵什么缺口</h2>
 * 攻防审查确认的最大对称缺口：修937/防御体系只对"点名对手"生效（{@code sealClasses}/
 * {@code drillTargets}），对手换 jar、改混淆包名后点名失效 ⇒ 它的 Unsafe 硬写既打不到也防不住。
 * mod 侧修1060 会把"玩家实际处决过的对手实体类名"原子写进
 * {@code config/terminalbane-opponents.txt}——玩家打过谁，谁就是"点名对手"。
 *
 * <h2>路径</h2>
 * 与 {@link TierAlign} 读 mod 配置同款固定路径（实机已验证有效），5 秒缓存。
 *
 * <h2>口径</h2>
 * <ul>
 *   <li>精确匹配或"名单行是前缀"（对手子类/同前缀类也算）；</li>
 *   <li>读不到 / 解析失败 / 空名单 ⇒ 一律 {@code false}（fail-closed，与修1054 口径一致：
 *       宁可少清一刀，不冒误伤风险；名单缺失时不扩大打击面）。</li>
 * </ul>
 */
final class OpponentLedger {

    /** 与 TierAlign.DEFAULT_MOD_CONFIG 同目录（mod 的 config/）。 */
    private static final String FILE =
            "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane-opponents.txt";
    /**
     * 【修1083】第二候选：从 TierAlign 的 mod 配置路径推导（不写死版本号目录）。
     * 12-02 局实锤：FCL 换版本目录（1.20.1-Forge580 → 其它）时硬编码路径读失败 ⇒ 点名整局空转。
     * 与 TierAlign.DEFAULT_MOD_CONFIG 保持同源推导，两路任一读到即用。
     */
    private static final String FILE_ALT = derivedConfigFile();

    private static String derivedConfigFile() {
        try {
            // 与 TierAlign.DEFAULT_MOD_CONFIG 同源（该常量是 private，这里镜像推导，不引依赖）
            String mc = "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties";
            int i = mc.lastIndexOf('/');
            if (i > 0) {
                return mc.substring(0, i + 1) + "terminalbane-opponents.txt";
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static final long CACHE_MS = 5000L;

    private static volatile long readAt = 0L;
    private static volatile Set<String> names = Collections.emptySet();
    private static volatile int readFails = 0;

    private OpponentLedger() {
    }

    /** 该类是否为"玩家实际对抗过的对手"。 */
    static boolean isOpponent(String dotName) {
        try {
            if (dotName == null || dotName.length() == 0) {
                return false;
            }
            refresh();
            Set<String> cur = names;
            if (cur.isEmpty()) {
                return false;
            }
            for (String line : cur) {
                if (dotName.equals(line) || dotName.startsWith(line + ".")
                        // 【修1060-验证补】内部类是 $ 分隔（ExternalModEntity$Part）——
                        //   离线用例 run B 抓到：只认 "." 前缀会漏掉对手的内部类
                        || dotName.startsWith(line + "$")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            AgentLog.count("silent:opponentLedger");
            return false;
        }
    }

    /** 名单规模（自证/对账日志用）。 */
    static int size() {
        refresh();
        return names.size();
    }

    private static void refresh() {
        long now = System.nanoTime() / 1_000_000L;
        long at = readAt;
        if (at != 0L && now - at < CACHE_MS) {
            return;
        }
        readAt = now;
        Set<String> next = new HashSet<>();
        BufferedReader r = null;
        Throwable lastErr = null;
        // 【修1083】双候选路径：硬编码 + TierAlign 推导，任一读到即用。
        String[] candidates = (FILE_ALT == null || FILE_ALT.equals(FILE))
                ? new String[] {FILE}
                : new String[] {FILE, FILE_ALT};
        try {
            for (int ci = 0; ci < candidates.length && r == null; ci++) {
                try {
                    r = new BufferedReader(new InputStreamReader(
                            new FileInputStream(candidates[ci]), StandardCharsets.UTF_8));
                } catch (Throwable t) {
                    lastErr = t;
                }
            }
            if (r != null) {
                String line;
                while ((line = r.readLine()) != null) {
                    String s = line.trim();
                    if (s.length() > 0 && !s.startsWith("#") && !s.contains(" ") && s.indexOf('.') > 0) {
                        next.add(s);
                    }
                }
            }
        } catch (Throwable t) {
            lastErr = t;
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
        if (r == null) {
            readFails++;
            // 读不到很正常（mod 未写/未开局）；每 20 次失败落一条，避免日志噪声
            if (readFails % 20 == 1) {
                AgentLog.info("[修1060 对手点名] 读名单失败（累计 " + readFails
                        + " 次）：自动点名暂不可用，按 fail-closed 处理（试过 "
                        + candidates.length + " 个路径，末次=" + lastErr + "）");
            }
        }
        names = next.isEmpty() ? Collections.emptySet() : next;
    }
}
