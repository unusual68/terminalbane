package com.terminalbane.core;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 拦截事件环（第27轮修2）：mod 侧最近事件（供控制台【事件】页显示）。
 * <p>
 * 各拦截点（命令/规则/物品/掉落物/防踢/背包/一念删档/属性守护…）调用 {@link #report}；
 * 高频点用 {@link #reportThrottled} 节流。
 */
public final class GuardEvents {

    // [626-CQ] Shared thread-safe formatter (was: new SimpleDateFormat per event).
    private static final java.time.format.DateTimeFormatter TS_FMT =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss");

    /** 【修263 顺带】留证落盘：事件环同步写游戏日志（此前只进 64 条环形缓冲 ⇒ 日志零痕迹=假阴性盲区，
     * 修263 现场实锤——「剑槽/骤变留证」全在环里、latest_game.log 查不到，差点误判探针零命中）。 */
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");

    private static final int MAX = 64;
    private static final ConcurrentLinkedDeque<String> EVENTS = new ConcurrentLinkedDeque<>();
    private static final Map<String, Long> THROTTLE = new ConcurrentHashMap<>();

    private GuardEvents() {
    }

    public static void report(String msg) {
        try {
            String time = TS_FMT.format(java.time.LocalDateTime.now());
            String line = "[" + time + "] " + msg;
            EVENTS.addFirst(line);
            while (EVENTS.size() > MAX) {
                EVENTS.pollLast();
            }
            // 【修263 顺带】留证落盘（双写：环 + 游戏日志——堵「查日志查不到留证」的假阴性盲区）
            LOG.info(msg);
        } catch (Throwable ignored) {
        }
    }

    /** 节流上报：同一 key 10 秒内只记一条。 */
    public static void reportThrottled(String key, String msg) {
        try {
            long now = TrustedClock.monoMillis();
            Long last = THROTTLE.get(key);
            if (last != null && now - last < 10_000L) {
                return;
            }
            THROTTLE.put(key, now);
            if (THROTTLE.size() > 512) {
                THROTTLE.clear();
            }
            report(msg);
        } catch (Throwable ignored) {
        }
    }

    public static List<String> recent(int n) {
        List<String> list = new ArrayList<>();
        int i = 0;
        for (String s : EVENTS) {
            if (i++ >= n) {
                break;
            }
            list.add(s);
        }
        return list;
    }

    public static void clear() {
        EVENTS.clear();
    }
}