package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EL · 修601】<b>存档层写入者取证</b>——赛道B ②（写侧；只取证不拦）。
 *
 * <p>由 {@code ArchiveWriterTraceMixin}（{@code NbtIo.write*}）与
 * {@code ArchiveWriterTracePdsMixin}（{@code PlayerDataStorage.save}）在 HEAD 调用：
 * 栈上第一个“非框架、非我方”的类 = 写档者 ⇒ 台账 {@code [存档层写入者]} ＋ 嫌疑板喂料。
 * 读侧已有（{@code StoreSentinel/NbtLoadSentinel/档案哨兵}），本类是同一面的写侧。
 *
 * <p>纪律：只取证不拦；全局 800ms 节流；同 source+root 60s 去重（SuspectsFile）。
 * 开关：{@code archiveWriterTrace}。
 */
public final class ArchiveWriterTrace {

    private static final AtomicLong SAMPLES = new AtomicLong();
    private static final AtomicLong ALERTS = new AtomicLong();

    private static volatile long lastMs;
    private static volatile String lastNote = "";

    private ArchiveWriterTrace() {
    }

    /** 写档入口（kind = 具体方法名；mixin 调用）。 */
    public static void note(String kind) {
        try {
            // 【修603】只认本域（拦“借笔投毒”：伪造写档者记录）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.ArchiveWriterTrace")) {
                return;
            }
            if (!BaneConfig.archiveWriterTrace) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastMs < 800L) {
                return;
            }
            lastMs = now;
            SAMPLES.incrementAndGet();
            String via = Exterminate.firstRealFrame();
            if (via == null || via.isEmpty()) {
                return; // 原版/框架自己写 ⇒ 不记
            }
            String root = SuspectsFile.rootOf(via);
            ALERTS.incrementAndGet();
            lastNote = kind;
            GuardEvents.reportThrottled("awt:" + via,
                    "【存档层写入者】" + kind + "｜via=" + shortName(via)
                            + "｜root=" + (root.isEmpty() ? "（无根包）" : root));
            if (!root.isEmpty()) {
                SuspectsFile.note("存档写入者", kind + " via=" + via, root);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "存档写=采" + SAMPLES.get() + "/警" + ALERTS.get()
                + (lastNote.isEmpty() ? "" : "(" + lastNote + ")");
    }

    private static String shortName(String cn) {
        try {
            int i = cn.lastIndexOf('.');
            return i >= 0 ? cn.substring(i + 1) : cn;
        } catch (Throwable t) {
            return cn;
        }
    }
}
