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

    private static volatile String baseline;
    private static volatile String baselineDetail;
    private static volatile int checks;
    private static volatile String lastBad = "";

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
            if (baseline != null || cfg == null) {
                return;
            }
            StringBuilder d = new StringBuilder();
            baseline = fingerprintOf(cfg, d);
            baselineDetail = d.toString();
            GuardEvents.reportThrottled("cfgfingerprint397",
                    "[修397-W56 配置指纹] 基线已驻留：" + baselineDetail);
        } catch (Throwable ignored) {
        }
    }

    /** 运行期复核（每 60 秒一轮）。 */
    public static void verify(Object cfg) {
        try {
            if (baseline == null || cfg == null) {
                return;
            }
            checks++;
            StringBuilder d = new StringBuilder();
            String now = fingerprintOf(cfg, d);
            if (now != null && !now.equals(baseline)) {
                lastBad = firstDiff(baselineDetail, d.toString());
                GuardEvents.reportThrottled("cfgfingerprintbad397",
                        "[修397-W56 配置指纹] ⚠ 我方配置指纹与基线**不一致** ⇒ 疑有人改了我方开关（静默失效风险）"
                                + "｜首个变化：" + lastBad);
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
            if (baseline == null) {
                return "配置指纹=未建基线";
            }
            String bad = lastBad;
            if (bad == null || bad.isEmpty()) {
                return "配置指纹=一致（核 " + checks + " 轮）";
            }
            return "⚠配置指纹=被改（" + bad + "）";
        } catch (Throwable t) {
            return "配置指纹=?";
        }
    }
}