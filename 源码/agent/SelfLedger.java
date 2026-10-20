package com.terminalbane.agent;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修396】我方**主动改写台账** —— 给「W45 自身自证」做豁免依据。
 *
 * <p><b>为什么必须有它</b>：把 W45 的「jar 内同名 class 字节 vs 运行期字节」比对扩到
 * **我方自己的类**（`com.terminalbane.*`）时，会撞上一个天然情况：**agent 自己会改写我方类**
 * （铁壁块/自我保护/接管反转放行后的补偿等）。若不区分，这类**预期内的自我改写**会被
 * 自证判成「我方被篡改」⇒ 告警噪音把真信号淹没（狼来了）。
 *
 * <p><b>口徑</b>：
 * <ul>
 *   <li>{@link #noteModified} 由 {@code BaneTransformer} 在**返回非 null 改写字节**时调用（含 reason）；</li>
 *   <li>W45 自身自证遇不一致时：**在台账里** ⇒ 记「预期（我方自我改写）」；
 *       **不在台账里** ⇒ 记「⚠可疑（自我 jar 完整性受损）」——后者才值得追。</li>
 * </ul>
 * 台账本身也可被篡改（对手能改我的静态字段），所以它**只用于降噪与排序**，
 * 与 W50 元纪律一致：定罪仍看字节。
 */
public final class SelfLedger {

    /** key = 斜杠类名；value = 改写原因（首个非空）。 */
    private static final Set<String> MODIFIED = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<String, String> WHY = new ConcurrentHashMap<String, String>();
    private static final AtomicLong COUNT = new AtomicLong();
    private static volatile String lastNote = "";

    private SelfLedger() {
    }

    /** 登记「我方主动改写过这个类」（幂等；reason 可为 null）。 */
    public static void noteModified(String slashName, String reason) {
        try {
            if (slashName == null || slashName.isEmpty()) {
                return;
            }
            if (MODIFIED.add(slashName)) {
                COUNT.incrementAndGet();
            }
            if (reason != null && !reason.isEmpty()) {
                WHY.putIfAbsent(slashName, reason);
            }
            lastNote = slashName;
        } catch (Throwable ignored) {
        }
    }

    /** 是否是我方主动改写过的类。 */
    public static boolean isSelfModified(String slashName) {
        try {
            return slashName != null && MODIFIED.contains(slashName);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 改写原因（没有则 null）。 */
    public static String reasonOf(String slashName) {
        try {
            return slashName == null ? null : WHY.get(slashName);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 台账规模。 */
    public static int size() {
        return MODIFIED.size();
    }

    /** 摘要行。 */
    public static String summaryLine() {
        try {
            int n = MODIFIED.size();
            // 【修397-W56附】防洗白：台账条目异常增长 ⇒ 报（对手可能往台账里加名，把可疑类“洗白”）
            if (n > 32 && !WARNED) {
                WARNED = true;
                AgentLog.warn("[修397-W56 台账防洗白] 我方改写台账条目数 " + n
                        + " 异常偏大（阈值 32）⇒ 疑有人往台账里加名以“洗白”可疑类"
                        + "（台账只用于降噪，定罪仍看字节 —— W50 元纪律）");
            }
            if (n == 0) {
                return "改写台账=空";
            }
            return "改写台账=" + n + " 类（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "改写台账=?";
        }
    }

    /** 【修397-W56附】防洗白告警只报一次。 */
    private static volatile boolean WARNED;
}