package com.terminalbane.core;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.filter.AbstractFilter;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261225】**日志降噪闸（通用）**。
 *
 * <p>背景：2026-12-25 00:48 局 `latest.log` 被第三方重复日志刷到 154MB；即使源头修掉，
 * 第三方/原版的重复告警仍会淹没关键证据。这里在 Log4j2 根 LoggerConfig 上挂一个保守的
 * **重复消息限流过滤器**，不改日志格式、不改任何调用点：
 * <ul>
 *   <li>**ERROR / FATAL 永远放行**（不吞真正错误）；</li>
 *   <li>按「级别 + logger + 归一化消息（数字/长 hex 折叠）」分桶：第三方 INFO 5 秒内最多 4 条、
 *       WARN 最多 6 条；我方（logger 含 terminalbane / 消息带 TerminalBane 标记）INFO/WARN 放宽到 12 条；</li>
 *   <li>第三方全局上限约 150 条/秒、我方 400 条/秒（防对手刷“每条都不一样”的唯一消息）；</li>
 *   <li>超限事件返回 DENY，只累计计数；`ensure()` 每 60 秒最多用一行日志报“已抑制 N 条”；</li>
 *   <li>只读日志事件、不改内容/不写文件；任何异常一律返回 NEUTRAL（放行）。</li>
 * </ul>
 * 可用配置 `logNoiseFilter=false` 关闭；即便关闭，`RepeatActionBrake` 仍把日志洪泛当触发信号抓源头。
 */
public final class LogNoiseGuard {

    private static final long WINDOW_MS = 5000L;
    private static final int THIRD_INFO_LIMIT = 4;
    private static final int THIRD_WARN_LIMIT = 6;
    private static final int OWN_INFO_LIMIT = 12;
    private static final int OWN_WARN_LIMIT = 12;
    private static final int THIRD_GLOBAL_PER_SEC = 150;
    private static final int OWN_GLOBAL_PER_SEC = 400;
    private static final int MAX_BUCKETS = 4096;

    private static final AtomicLong SUPPRESSED = new AtomicLong();
    private static final AtomicLong TOTAL = new AtomicLong();
    private static volatile LoggerConfig installedRoot;
    private static volatile long lastEnsureMs;
    private static volatile long lastReportMs;
    private static volatile long lastReportedSuppressed;
    private static volatile boolean installFailedLogged;
    private static volatile String lastKey = "";

    private LogNoiseGuard() {
    }

    /** 由 mod 构造期/服务端每 tick 调（内部 5 秒节流 + 根 LoggerConfig 身份检查）。 */
    public static void ensure() {
        try {
            if (!BaneConfig.logNoiseFilter) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastEnsureMs < 5000L) {
                // 即便未重装，也做轻量的抑制汇总（60 秒一条）
                reportSummary(now);
                return;
            }
            lastEnsureMs = now;
            LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
            if (ctx == null) {
                return;
            }
            Configuration cfg = ctx.getConfiguration();
            if (cfg == null) {
                return;
            }
            LoggerConfig root = cfg.getRootLogger();
            if (root == null) {
                return;
            }
            if (root != installedRoot) {
                DedupeFilter f = new DedupeFilter();
                root.addFilter(f);
                installedRoot = root;
                LogManager.getLogger("TerminalBane").info(
                        "[日志降噪] 已挂载重复日志限流（ERROR/FATAL 全放行；第三方 INFO 4 条/5s·WARN 6 条/5s；"
                                + "我方 12 条/5s；日志洪泛时自动只留关键证据）");
            }
            reportSummary(now);
        } catch (Throwable t) {
            if (!installFailedLogged) {
                installFailedLogged = true;
                try {
                    LogManager.getLogger("TerminalBane").warn(
                            "[日志降噪] Log4j2 过滤器挂载失败（不影响运行；源码级限流仍生效）：" + t);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void reportSummary(long now) {
        try {
            long sup = SUPPRESSED.get();
            if (sup <= lastReportedSuppressed) {
                return;
            }
            if (now - lastReportMs < 60_000L) {
                return;
            }
            lastReportMs = now;
            lastReportedSuppressed = sup;
            LogManager.getLogger("TerminalBane").info(
                    "[日志降噪] 最近已抑制重复/洪泛日志 " + sup + " 条（累计检查 " + TOTAL.get()
                            + " 条；最近示例键=" + lastKey + "）");
        } catch (Throwable ignored) {
        }
    }

    /** 已抑制日志条数（自检/诊断用）。 */
    public static long suppressed() {
        return SUPPRESSED.get();
    }

    public static String line() {
        return "日志降噪=" + (BaneConfig.logNoiseFilter ? "开" : "关") + "｜已抑制 " + SUPPRESSED.get()
                + " 条/检查 " + TOTAL.get() + " 条";
    }

    /** 归一化：数字连续串折叠为 #，常见 hex 折叠，截到 180 字符（避免每事件高分配）。 */
    private static String normalize(String msg) {
        if (msg == null || msg.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(180, msg.length()));
        int i = 0;
        int n = msg.length();
        boolean lastHash = false;
        while (i < n && sb.length() < 180) {
            char c = msg.charAt(i);
            if (c >= '0' && c <= '9') {
                if (!lastHash) {
                    sb.append('#');
                    lastHash = true;
                }
                while (i + 1 < n && ((msg.charAt(i + 1) >= '0' && msg.charAt(i + 1) <= '9')
                        || (msg.charAt(i + 1) >= 'a' && msg.charAt(i + 1) <= 'f')
                        || (msg.charAt(i + 1) >= 'A' && msg.charAt(i + 1) <= 'F'))) {
                    i++;
                }
            } else {
                sb.append(c);
                lastHash = false;
            }
            i++;
        }
        return sb.toString();
    }

    private static boolean firstParty(LogEvent e, String msg) {
        try {
            String logger = e.getLoggerName();
            if (logger != null) {
                String l = logger.toLowerCase(java.util.Locale.ROOT);
                if (l.startsWith("com.terminalbane") || l.equals("terminalbane")
                        || l.startsWith("terminalbane-") || l.contains("terminalbane")) {
                    return true;
                }
            }
            if (msg != null) {
                return msg.startsWith("[TerminalBane") || msg.startsWith("【")
                        || msg.startsWith("[修") || msg.startsWith("[2026")
                        || msg.startsWith("[车45") || msg.contains("元设定权柄")
                        || msg.startsWith("[日志降噪]");
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static final class Bucket {
        long windowStart;
        int count;
    }

    private static final class DedupeFilter extends AbstractFilter {
        private final ConcurrentHashMap<String, Bucket> BUCKETS = new ConcurrentHashMap<String, Bucket>();
        private volatile long globalSecond;
        private final AtomicLong globalCount = new AtomicLong();

        DedupeFilter() {
            super(Filter.Result.NEUTRAL, Filter.Result.NEUTRAL);
        }

        @Override
        public Filter.Result filter(LogEvent event) {
            try {
                if (event == null) {
                    return Filter.Result.NEUTRAL;
                }
                TOTAL.incrementAndGet();
                Level lvl = event.getLevel();
                if (lvl == null) {
                    return Filter.Result.NEUTRAL;
                }
                // 真正错误永不过滤
                if (lvl == Level.ERROR || lvl == Level.FATAL) {
                    return Filter.Result.NEUTRAL;
                }
                String raw;
                try {
                    raw = event.getMessage() == null ? "" : event.getMessage().getFormattedMessage();
                } catch (Throwable t) {
                    raw = "";
                }
                boolean own = firstParty(event, raw);
                int limit;
                int globalCap;
                if (lvl == Level.WARN) {
                    limit = own ? OWN_WARN_LIMIT : THIRD_WARN_LIMIT;
                    globalCap = own ? OWN_GLOBAL_PER_SEC : THIRD_GLOBAL_PER_SEC;
                } else if (lvl == Level.INFO || lvl == Level.DEBUG || lvl == Level.TRACE) {
                    limit = own ? OWN_INFO_LIMIT : THIRD_INFO_LIMIT;
                    globalCap = own ? OWN_GLOBAL_PER_SEC : THIRD_GLOBAL_PER_SEC;
                } else {
                    return Filter.Result.NEUTRAL;
                }
                long now = System.currentTimeMillis();
                // 全局每秒cap：挡“每条消息都不同”的唯一消息洪泛
                long sec = now / 1000L;
                long gs = globalSecond;
                if (gs != sec) {
                    globalSecond = sec;
                    globalCount.set(0L);
                }
                if (globalCount.incrementAndGet() > globalCap) {
                    SUPPRESSED.incrementAndGet();
                    return Filter.Result.DENY;
                }
                String key = lvl.name() + '|' + (event.getLoggerName() == null ? "" : event.getLoggerName())
                        + '|' + normalize(raw);
                if (BUCKETS.size() > MAX_BUCKETS) {
                    BUCKETS.clear();
                }
                Bucket b = BUCKETS.get(key);
                if (b == null) {
                    b = new Bucket();
                    b.windowStart = now;
                    BUCKETS.putIfAbsent(key, b);
                    b = BUCKETS.get(key);
                    if (b == null) {
                        return Filter.Result.NEUTRAL;
                    }
                }
                synchronized (b) {
                    if (now - b.windowStart >= WINDOW_MS) {
                        b.windowStart = now;
                        b.count = 0;
                    }
                    b.count++;
                    if (b.count > limit) {
                        SUPPRESSED.incrementAndGet();
                        lastKey = key.length() > 120 ? key.substring(0, 120) : key;
                        return Filter.Result.DENY;
                    }
                }
                return Filter.Result.NEUTRAL;
            } catch (Throwable t) {
                return Filter.Result.NEUTRAL;
            }
        }
    }
}
