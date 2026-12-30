package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;

/**
 * 【修1010 · D3】启动期**防御性占位**：不抢 ModLauncher，只盯"谁动了加载面"。
 *
 * <p>2.6 用的是 {@code CoexistenceManager}（改 ModuleLayer/NamedPath）+ {@code ServiceLoaderFilter}
 * —— 那是抢；我们只做**指纹对账**：启动时给 `java.class.path`/`java.library.path`/`sun.java.command`/
 * 已加载模块数拍一个指纹，之后每 60 秒复算一次；变了就留证（对手 `appendToSystemClassLoaderSearch`
 * 已经被第三方规则 NEUTER，这里是第二道"发现"）。
 *
 * <p>只读、只在服务端 tick 上跑、异常一律吞。
 */
public final class LaunchFingerprint {

    // 【修1020】同上：检测基线/节流全部改 final 容器，对手每刀字段回滚改不动它们
    //   （旧写法 baseline 被清 ⇒ "加载面被改"的检测被重拍基线自愈 = 致盲）。
    private static final java.util.concurrent.atomic.AtomicReference<String> BASELINE =
            new java.util.concurrent.atomic.AtomicReference<String>();
    private static final java.util.concurrent.atomic.AtomicLong LAST_CHECK_MS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong CHANGES =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicReference<String> LAST_CHANGE =
            new java.util.concurrent.atomic.AtomicReference<String>("-");
    /** 【修1010 D2-lite】改写点"零命中"告警只报一次。 */
    private static final java.util.concurrent.atomic.AtomicBoolean ZERO_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicLong FIRST_CHECK_MS =
            new java.util.concurrent.atomic.AtomicLong();

    private LaunchFingerprint() {
    }

    public static void tickServer(MinecraftServer server) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - LAST_CHECK_MS.get() < 60_000L) {
                return;
            }
            LAST_CHECK_MS.set(now);
            if (FIRST_CHECK_MS.get() == 0L) {
                FIRST_CHECK_MS.set(now);
            }
            // 【修1010 D2-lite】改写点自证：写准入开了却没有一次判定 ⇒ 要么规则没编进去、要么调用点没被走到
            //   （真正的"被二次改写"检测需要 JVMTI 读当前字节，Java 层做不到，这里只报"零命中"这一半）。
            if (!ZERO_WARNED.get() && now - FIRST_CHECK_MS.get() > 60_000L
                    && Admission.DECIDED.get() == 0L) {
                ZERO_WARNED.set(true);
                GuardEvents.reportThrottled("aclZero",
                        "§5[元设定权柄] §e【修1010 D2】写准入判定次数为 0（60 秒内）"
                                + " ⇒ 规则可能没编进调用点，或这条路上没有第三方反射/Unsafe 落笔");
                ActionLedger.record("aclZeroHit", "写准入 60 秒零判定");
            }
            String fp = compute(server);
            String b = BASELINE.get();
            if (b == null) {
                BASELINE.set(fp);
                ActionLedger.record("launchFingerprint", "基线：" + fp);
                return;
            }
            if (!b.equals(fp)) {
                long n = CHANGES.incrementAndGet();
                LAST_CHANGE.set(fp);
                GuardEvents.reportThrottled("launchFp",
                        "§5[元设定权柄] §e【修1010 D3】加载面指纹变化（第 " + n + " 次）："
                                + shortOf(b) + " → " + shortOf(fp));
                ActionLedger.record("launchFingerprint", "变化：" + b + " → " + fp);
                BASELINE.set(fp);   // 收编新值，避免每分钟重复报警
            }
        } catch (Throwable t) {
            SilentWatch.note("LaunchFingerprint.tickServer", t);
        }
    }

    private static String compute(MinecraftServer server) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("cp=").append(String.valueOf(System.getProperty("java.class.path"))).append('|');
            sb.append("lp=").append(String.valueOf(System.getProperty("java.library.path"))).append('|');
            sb.append("cmd=").append(String.valueOf(System.getProperty("sun.java.command"))).append('|');
            int mods = -1;
            try {
                mods = net.minecraftforge.fml.ModList.get().getMods().size();
            } catch (Throwable ignored) {
                /* 允许：ModList 还没就绪时记 -1 */
            }
            sb.append("mods=").append(mods);
            return sb.toString();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    private static String shortOf(String s) {
        if (s == null) {
            return "?";
        }
        return s.length() <= 120 ? s : s.substring(0, 120) + "…";
    }

    public static String line() {
        long changes = CHANGES.get();
        return "加载面指纹=基线" + (BASELINE.get() == null ? "未拍" : "已拍") + "/变化" + changes
                + (changes > 0 ? "（最近:" + shortOf(LAST_CHANGE.get()) + "）" : "");
    }
}
