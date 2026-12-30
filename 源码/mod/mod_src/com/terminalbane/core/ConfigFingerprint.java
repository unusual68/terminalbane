package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * 【修397 · 红队第十四轮 W56】配置指纹 —— 防「对手把我方开关关掉」导致的**静默失效**。
 *
 * <p><b>要治的对手手法</b>：我方大量防线靠开关驱动（`hudRescue`/封印/文件哨兵…）。
 * 对手只要把这些静态字段改成 false（字段直写、或替换我方配置对象），
 * 我方就**安静地什么都不做**了 —— 日志里连“被攻击”都看不出来（这才是最危险的失能方式）。
 *
 * <p><b>本类刀法</b>：
 * <ol>
 *   <li>启动时用**反射遍历 `BaneConfig` 的全部 public static 字段**求指纹（**不靠字段名** ⇒ 加/改字段不会失效，
 *       也与 SRG 无关）；</li>
 *   <li>运行期每 60 秒比对：**变了就报**，并把变化的字段名逐个列出来（谁被关了，一目了然）；</li>
 *   <li>自检行输出 `配置指纹=一致/⚠被改(...)`。</li>
 * </ol>
 * <p>诚实边界：指纹记录在**内存**里，对手能改我的基准 ⇒ 与 W50 元纪律一致：本类只做“降噪与提示”，
 * 真正定罪仍看字节（谁改的、从哪改的，交给注入归因线）。
 */
public final class ConfigFingerprint {

    // 【修1020】安全基线必须放 final 容器：活跃对手（对手模组 1.4fix FieldModificationManager）每刀回滚
    //   "所有 mod 类的 static 非 final 字段"，旧写法 baseline/lastBad 会被清空 ⇒ "配置被关"的检测
    //   在同一动作里自毁（11-29 11:57 局实证：基线被重拍）。final 字段不在它的回滚范围。
    private static final java.util.concurrent.atomic.AtomicReference<String> BASELINE =
            new java.util.concurrent.atomic.AtomicReference<String>();
    private static final java.util.concurrent.atomic.AtomicReference<String> BASELINE_DETAIL =
            new java.util.concurrent.atomic.AtomicReference<String>("");
    private static final java.util.concurrent.atomic.AtomicInteger CHECKS =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicReference<String> LAST_BAD =
            new java.util.concurrent.atomic.AtomicReference<String>("");

    private ConfigFingerprint() {
    }

    private static String fingerprintOf(Object cfg, StringBuilder detail) {
        try {
            Field[] fs = cfg.getClass().getFields();
            long h = 1125899906842597L;
            for (Field f : fs) {
                try {
                    if (!Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    Object v = f.get(null);
                    h = h * 31 + f.getName().hashCode();
                    h = h * 31 + (v == null ? 0 : v.toString().hashCode());
                    if (detail != null && detail.length() < 4000) {
                        detail.append(f.getName()).append('=').append(v).append(',');
                    }
                } catch (Throwable ignored) {
                }
            }
            return Long.toHexString(h ^ (h >>> 32));
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 启动时记基线（世界就绪后、配置定型时调一次）。 */
    public static synchronized void snapshot(Object cfg) {
        try {
            if (BASELINE.get() != null || cfg == null) {
                return;
            }
            StringBuilder d = new StringBuilder();
            BASELINE.set(fingerprintOf(cfg, d));
            BASELINE_DETAIL.set(d.toString());
            GuardEvents.reportThrottled("cfgfingerprint397",
                    "[修397-W56 配置指纹] 基线已驻留：" + BASELINE_DETAIL.get());
        } catch (Throwable ignored) {
        }
    }

    /** 运行期复核（每 60 秒一轮）。 */
    public static void verify(Object cfg) {
        try {
            if (BASELINE.get() == null || cfg == null) {
                return;
            }
            CHECKS.incrementAndGet();
            StringBuilder d = new StringBuilder();
            String now = fingerprintOf(cfg, d);
            if (now != null && !now.equals(BASELINE.get())) {
                LAST_BAD.set(firstDiff(BASELINE_DETAIL.get(), d.toString()));
                GuardEvents.reportThrottled("cfgfingerprintbad397",
                        "[修397-W56 配置指纹] ⚠ 我方配置指纹与基线**不一致** ⇒ 疑有人改了我方开关（静默失效风险）"
                                + "｜首个变化：" + LAST_BAD.get());
            }
        } catch (Throwable ignored) {
        }
    }

    private static String firstDiff(String a, String b) {
        try {
            String[] ka = a.split(",");
            String[] kb = b.split(",");
            int n = Math.min(ka.length, kb.length);
            for (int i = 0; i < n; i++) {
                if (!ka[i].equals(kb[i])) {
                    return ka[i] + " → " + kb[i];
                }
            }
            if (ka.length != kb.length) {
                return "字段数 " + ka.length + " → " + kb.length;
            }
            return "（顺序相同但整体 hash 不同）";
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 摘要行。 */
    public static String summary() {
        try {
            if (BASELINE.get() == null) {
                return "配置指纹=未建基线";
            }
            String bad = LAST_BAD.get();
            if (bad == null || bad.isEmpty()) {
                return "配置指纹=一致（核 " + CHECKS.get() + " 轮）";
            }
            return "⚠配置指纹=被改（" + bad + "）";
        } catch (Throwable t) {
            return "配置指纹=?";
        }
    }
}