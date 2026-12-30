package com.terminalbane.core;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261227 · C-C】非玩家来源外部命令护栏。
 *
 * <p>目标：当<b>有受保护玩家在线</b>时，把非玩家来源（控制台 / 命令方块 / 函数 / 非玩家实体）对
 * 根命令 {@code clear}、{@code give}、{@code kill}（可由 {@code externalCommandRoots} 配置）的调用
 * 整条取消，不解析目标、不依赖选择器。玩家本人发起的命令<b>永远放行</b>。
 *
 * <p>两道入口共用本类同一判定：
 * <ul>
 *   <li>{@code CommandUnblock.commandGuard(CommandEvent)}：Forge 命令事件层；</li>
 *   <li>{@code ExternalCommandGuardMixin}：{@code Commands.performPrefixedCommand} 的 HEAD 兜底，
 *       覆盖绕过事件层的直接调用。</li>
 * </ul>
 *
 * <p>开关与配置（均来自 {@link BaneConfig}）：
 * <ul>
 *   <li>{@code externalCommandGuard}：总开关，默认 true；</li>
 *   <li>{@code externalCommandRoots}：根命令名单，逗号/分号/空白分隔；留空 = 默认 clear,give,kill；</li>
 *   <li>{@code externalCommandGuardAllow}：放行源子串，逗号/分号分隔，针对命令源名/实体名（忽略大小写）；
 *       留空 = 无放行。</li>
 * </ul>
 *
 * <p><b>失败语义（fail-safe）</b>：判定期间任何异常/取不到服务端/取不到执行者时都<b>不新增取消</b>
 * （返回 null/false），只留痕与限流日志，交回原有命令守卫（选择器/致命命令规则）继续处理；
 * 这样内部异常不会把玩家正常命令一起吞掉。
 *
 * <p>服务端边界：只有能从 {@code source.getServer()} 取到 {@link MinecraftServer} 时才判受保护玩家在线；
 * 客户端/无服务端实例一律不拦。
 */
public final class ExternalCommandGuard {

    /** 未配置或配置为空时的默认根命令名单。 */
    public static final String DEFAULT_ROOTS = "clear,give,kill";

    private static final Set<String> DEFAULT_ROOT_SET = buildDefaultRoots();

    /** 日志/台账里原命令的最大保留长度（超出截断并加省略号）。 */
    private static final int RAW_LOG_MAX = 160;

    /** 命中（进入拦截）累计。 */
    private static final AtomicLong ALERTS = new AtomicLong();
    /** 实际取消累计（由调用方在取消后调用 {@link #recordBlocked} 时累加）。 */
    private static final AtomicLong BLOCKED = new AtomicLong();
    /** 最近一次命中原因摘要（供 {@link #line()} 一屏显示）。 */
    private static volatile String lastReason = "";

    private ExternalCommandGuard() {
    }

    private static Set<String> buildDefaultRoots() {
        Set<String> out = new LinkedHashSet<>();
        out.add("clear");
        out.add("give");
        out.add("kill");
        return java.util.Collections.unmodifiableSet(out);
    }

    // ─────────────────────────────── 纯分类/判定（离线可测） ───────────────────────────────

    /**
     * 从原始命令串解析根命令：去前导空白与所有前导 {@code /}、小写、去命名空间前缀。
     * 例：{@code "  /minecraft:give @p ..."} → {@code "give"}；{@code "Give"} → {@code "give"}。
     * 解析失败/空串返回 {@code ""}。
     */
    public static String rootOf(String raw) {
        try {
            if (raw == null) {
                return "";
            }
            String s = raw.trim();
            while (s.startsWith("/")) {
                s = s.substring(1).trim();
            }
            if (s.isEmpty()) {
                return "";
            }
            int end = s.length();
            for (int i = 0; i < s.length(); i++) {
                if (Character.isWhitespace(s.charAt(i))) {
                    end = i;
                    break;
                }
            }
            return normalizeRoot(s.substring(0, end));
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.rootOf", t);
            return "";
        }
    }

    /** 单个 token 规范化：去空白/前导 /、小写、去命名空间前缀（{@code a:b} → {@code b}）。 */
    private static String normalizeRoot(String token) {
        if (token == null) {
            return "";
        }
        String c = token.trim().toLowerCase(Locale.ROOT);
        while (c.startsWith("/")) {
            c = c.substring(1).trim();
        }
        int colon = c.indexOf(':');
        if (colon >= 0 && colon + 1 < c.length()) {
            c = c.substring(colon + 1);
        }
        return c.trim();
    }

    /**
     * 解析根命令名单：逗号/分号/空白（含全角逗号、分号、顿号）分隔；每项做与 {@link #rootOf} 相同的规范化。
     * 配置为空或解析后为空 ⇒ 返回默认 {@code clear,give,kill}。返回的是新集合，调用方修改不影响内部。
     */
    public static Set<String> parseRoots(String csv) {
        Set<String> out = new LinkedHashSet<>();
        try {
            if (csv != null && !csv.trim().isEmpty()) {
                for (String part : csv.split("[,;\\s，；、]+")) {
                    String r = normalizeRoot(part);
                    if (!r.isEmpty()) {
                        out.add(r);
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.parseRoots", t);
        }
        if (out.isEmpty()) {
            out.addAll(DEFAULT_ROOT_SET);
        }
        return out;
    }

    /**
     * 命令源是否在放行名单内：{@code allowCsv} 逗号/分号（含全角）分隔，每项是子串，
     * 对命令源名与实体名做忽略大小写包含匹配；留空/无匹配 ⇒ false。
     * 解析异常按 false（不放行）处理，检验侧保守。
     */
    public static boolean allowListed(String allowCsv, String sourceName, String entityName) {
        try {
            if (allowCsv == null || allowCsv.trim().isEmpty()) {
                return false;
            }
            String s1 = sourceName == null ? "" : sourceName.toLowerCase(Locale.ROOT);
            String s2 = entityName == null ? "" : entityName.toLowerCase(Locale.ROOT);
            if (s1.isEmpty() && s2.isEmpty()) {
                return false;
            }
            for (String part : allowCsv.split("[,;，；]+")) {
                String token = part == null ? "" : part.trim().toLowerCase(Locale.ROOT);
                if (token.isEmpty()) {
                    continue;
                }
                if ((!s1.isEmpty() && s1.contains(token)) || (!s2.isEmpty() && s2.contains(token))) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.allowListed", t);
            return false;
        }
    }

    /**
     * 纯判定核心：返回命中的根命令（非空）；不拦时返回 null。不读配置、不碰服务端/计数/日志。
     *
     * @param raw            原始命令串
     * @param rootsCsv       根命令名单（见 {@link #parseRoots}）
     * @param allowCsv       放行源名单（见 {@link #allowListed}）
     * @param guardOn        总开关
     * @param playerSource   执行者是否为玩家（玩家永远放行）
     * @param sourceName     命令源名（source.getTextName()）
     * @param entityName     执行实体名（entity.getName().getString()；无实体为 null）
     * @param protectedOnline 在线是否至少有一名受保护玩家
     */
    public static String decide(String raw, String rootsCsv, String allowCsv, boolean guardOn,
                                boolean playerSource, String sourceName, String entityName,
                                boolean protectedOnline) {
        try {
            if (!guardOn) {
                return null;
            }
            if (playerSource) {
                return null;
            }
            String root = rootOf(raw);
            if (root.isEmpty()) {
                return null;
            }
            if (!parseRoots(rootsCsv).contains(root)) {
                return null;
            }
            if (allowListed(allowCsv, sourceName, entityName)) {
                return null;
            }
            if (!protectedOnline) {
                return null;
            }
            return root;
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.decide", t);
            return null;
        }
    }

    /**
     * 读当前 {@link BaneConfig} 开关/名单后的纯判定入口（便于离线自测覆盖配置读取）。
     */
    public static String evaluate(String raw, boolean playerSource, String sourceName,
                                  String entityName, boolean protectedOnline) {
        try {
            return decide(raw,
                    BaneConfig.externalCommandRoots,
                    BaneConfig.externalCommandGuardAllow,
                    BaneConfig.externalCommandGuard,
                    playerSource, sourceName, entityName, protectedOnline);
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.evaluate", t);
            return null;
        }
    }

    // ─────────────────────────────── 服务端判定 ───────────────────────────────

    /**
     * 在线是否至少有一名受保护玩家：遍历 {@code server.getPlayerList().getPlayers()}，
     * 任一满足 {@code BaneGuard.protectedNow(p) || HolderWard.swordWardActive(p)} 即为 true。
     * 扫描异常按 false（fail-safe，不新增取消）并留痕。
     */
    public static boolean anyProtectedOnline(MinecraftServer server) {
        try {
            if (server == null) {
                return false;
            }
            PlayerList list = server.getPlayerList();
            if (list == null) {
                return false;
            }
            java.util.List<ServerPlayer> players = list.getPlayers();
            if (players == null) {
                return false;
            }
            for (ServerPlayer p : players) {
                if (p == null) {
                    continue;
                }
                try {
                    if (BaneGuard.protectedNow(p) || HolderWard.swordWardActive(p)) {
                        return true;
                    }
                } catch (Throwable t) {
                    SilentWatch.note("ExternalCommandGuard.protectedCheck", t);
                }
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.anyProtectedOnline", t);
            return false;
        }
    }

    /**
     * 外部护栏判定：命中返回根命令（非空），否则 null。纯判定、不计数、不写日志。
     * 条件：总开关开、source 非空、执行者不是 Player、根命令命中名单、命令源不在放行名单、
     * 在线存在受保护玩家。
     */
    public static String blockedRoot(CommandSourceStack source, String raw) {
        try {
            if (!BaneConfig.externalCommandGuard || source == null) {
                return null;
            }
            String root = rootOf(raw);
            if (root.isEmpty()) {
                return null;
            }
            String rootsCsv = BaneConfig.externalCommandRoots;
            if (!parseRoots(rootsCsv).contains(root)) {
                return null;
            }
            // 执行者：Player 永远放行；entity == null（控制台/命令方块/函数）或非玩家实体都算非玩家。
            boolean playerSource;
            String sourceName = null;
            String entityName = null;
            try {
                Entity entity = source.getEntity();
                playerSource = entity instanceof Player;
                if (!playerSource) {
                    try {
                        sourceName = source.getTextName();
                    } catch (Throwable t) {
                        SilentWatch.note("ExternalCommandGuard.sourceName", t);
                    }
                    if (entity != null) {
                        try {
                            entityName = entity.getName().getString();
                        } catch (Throwable t) {
                            SilentWatch.note("ExternalCommandGuard.entityName", t);
                        }
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("ExternalCommandGuard.resolveSource", t);
                GuardEvents.reportThrottled("extCmd:source",
                        "[外部命令护栏] 命令源解析异常 ⇒ 本次不拦（fail-safe，交回原命令守卫）：" + shortError(t));
                return null;
            }
            if (playerSource) {
                return null;
            }
            if (allowListed(BaneConfig.externalCommandGuardAllow, sourceName, entityName)) {
                return null;
            }
            MinecraftServer server;
            try {
                server = source.getServer();
            } catch (Throwable t) {
                SilentWatch.note("ExternalCommandGuard.server", t);
                GuardEvents.reportThrottled("extCmd:server",
                        "[外部命令护栏] 取服务端实例异常 ⇒ 本次不拦（fail-safe）：" + shortError(t));
                return null;
            }
            if (server == null) {
                // 客户端/未挂服务端的命令源：没有“在线玩家”概念，不新增拦截。
                GuardEvents.reportThrottled("extCmd:noServer",
                        "[外部命令护栏] 命令源无服务端实例 ⇒ 本次不拦（fail-safe，服务端边界）");
                return null;
            }
            if (!anyProtectedOnline(server)) {
                return null;
            }
            return root;
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.blockedRoot", t);
            GuardEvents.reportThrottled("extCmd:error",
                    "[外部命令护栏] 判定异常 ⇒ 本次不拦（fail-safe，交回原命令守卫）：" + shortError(t));
            return null;
        }
    }

    /** 外部护栏判定（true=应当拦截）。纯判定，不计数、不写日志；由调用方记录并取消。 */
    public static boolean shouldBlock(CommandSourceStack source, String raw) {
        try {
            return blockedRoot(source, raw) != null;
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.shouldBlock", t);
            return false;
        }
    }

    // ─────────────────────────────── 记账/摘要 ───────────────────────────────

    /** 命中后记一次：计数、最近原因、限流事件日志、动作台账。异常只留痕不外抛。 */
    public static void recordBlocked(String raw) {
        recordBlocked(null, raw);
    }

    /**
     * 命中后记一次：根命令可用已知值传入（null/空时从 raw 重新解析）。
     * 计数 ALERTS/BLOCKED 各 +1；日志键 {@code extCmd:<root>}；台账标签 {@code extCmd}。
     */
    public static void recordBlocked(String root, String raw) {
        try {
            String r = normalizeRoot(root);
            if (r.isEmpty()) {
                r = rootOf(raw);
            }
            if (r.isEmpty()) {
                r = "?";
            }
            long n = ALERTS.incrementAndGet();
            long b = BLOCKED.incrementAndGet();
            String safe = shortenRaw(raw);
            lastReason = "非玩家/" + r + "（受保护玩家在线）";
            GuardEvents.reportThrottled("extCmd:" + r,
                    "[外部命令护栏] 已取消非玩家来源命令：/" + safe
                            + "（根命令=" + r + "；受保护玩家在线；累计命中=" + n + "/拦截=" + b + "）");
            ActionLedger.record("extCmd", "拦下非玩家外部命令：/" + safe + "（根命令=" + r + "；受保护玩家在线）");
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.recordBlocked", t);
        }
    }

    /** 命中累计。 */
    public static long guardAlerts() {
        return ALERTS.get();
    }

    /** 实际取消累计。 */
    public static long guardBlocked() {
        return BLOCKED.get();
    }

    /** 最近一次命中原因摘要；从未命中返回空串。 */
    public static String lastReason() {
        String r = lastReason;
        return r == null ? "" : r;
    }

    /** 一行摘要（体检页/自检行）。 */
    public static String line() {
        try {
            long a = ALERTS.get();
            long b = BLOCKED.get();
            String last = lastReason;
            return "外部命令护栏=命中" + a + "/拦" + b
                    + (a > 0L && last != null && !last.isEmpty() ? "（最近：" + last + "）" : "");
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.line", t);
            return "外部命令护栏=?";
        }
    }

    // ─────────────────────────────── 小工具 ───────────────────────────────

    private static String shortenRaw(String raw) {
        try {
            if (raw == null) {
                return "";
            }
            String t = raw.replace('\n', ' ').replace('\r', ' ').trim();
            return t.length() <= RAW_LOG_MAX ? t : t.substring(0, RAW_LOG_MAX) + "…";
        } catch (Throwable t) {
            SilentWatch.note("ExternalCommandGuard.shortenRaw", t);
            return "?";
        }
    }

    private static String shortError(Throwable t) {
        try {
            if (t == null) {
                return "null";
            }
            String m = t.getMessage();
            String cn = t.getClass().getSimpleName();
            if (m == null || m.isEmpty()) {
                return cn;
            }
            return cn + ": " + (m.length() > 80 ? m.substring(0, 80) + "…" : m);
        } catch (Throwable ignored) {
            return "Throwable";
        }
    }
}
