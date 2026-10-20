package com.terminalbane.agent;

import java.io.File;

/**
 * 【第45P · 修514】心跳复活看门狗。
 *
 * 背景（第45P 取证）：上一局 `terminalbane-hb.txt` 最后写入 10:59:58（uptime=97s），
 * 而 `terminalbane-agent.log` 一直写到 11:08:04 ⇒ **只有 hb 写作线程被干掉/冻住**，
 * 同时 `[修458 线程守卫]` 早已点名 `tb-bootquiet-watch`/`tb-stalldump` “60s 未出现
 * ⇒ 疑被对手 Thread.stop/suspend 干掉”。⇒ 需要一个「不靠 hb 线程自己」的看门狗：
 * 定期看 hb 文件的 mtime，静默超阈值就调 `LastGasp.rescue()` 续命（车21 已有该入口）。
 *
 * 设计边界：**只做落盘续命 + 记日志**，不碰类字节、不中断任何线程；
 * 全程 try/catch，失败只记一行；写盘失败不影响游戏。
 */
public final class HbReviver {

    private static final long PERIOD_MS = Long.getLong("tb.hbReviverMs", 10000L);
    private static final long STALE_MS = Long.getLong("tb.hbStaleMs", 20000L);

    private static volatile Thread THREAD;
    private static volatile int REVIVES;
    private static volatile long LAST_NOTE;

    private HbReviver() {
    }

    public static synchronized void start() {
        if (THREAD != null && THREAD.isAlive()) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                for (; ; ) {
                    try {
                        Thread.sleep(PERIOD_MS);
                    } catch (Throwable ignored) {
                        return;
                    }
                    try {
                        File f = new File(LastGasp.PATH);
                        long now = System.currentTimeMillis();
                        long last = f.exists() ? f.lastModified() : 0L;
                        if (last == 0L || now - last > STALE_MS) {
                            REVIVES++;
                            try {
                                LastGasp.rescueBeat();
                            } catch (Throwable ignored) {
                            }
                            if (now - LAST_NOTE > 30000L) {
                                LAST_NOTE = now;
                                AgentLog.warn("[修514 心跳复活] hb 已静默 " + (now - last) / 1000L
                                        + "s ⇒ 已调 LastGasp.rescue() 续命（累计 " + REVIVES + " 次）");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "tb-hb-reviver");
        t.setDaemon(true);
        THREAD = t;
        t.start();
        AgentLog.info("[修514 心跳复活] 看门狗已接线（每 " + (PERIOD_MS / 1000L) + "s 查 hb mtime，静默 > "
                + (STALE_MS / 1000L) + "s 即续命）");
    }

    public static int revives() {
        return REVIVES;
    }
}