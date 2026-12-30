package com.terminalbane.core;

import java.io.RandomAccessFile;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DO · 修585】<b>AntiRecur ——「反制链」第一段：复发留痕＋建议点名</b>（P3）。
 *
 * <p>读嫌疑板（{@link SuspectsFile#FILE}），按「source|root」统计 <b>30 分钟窗口</b>内的复发次数；
 * 同一 key 达到阈值（≥3 条）⇒ 往板上写一条 <b>「建议点名」</b>行
 * （{@code ts|建议点名|root|source=… 30min 内复发 N 次…}），供 K 菜单「嫌疑」页**一键加入点名**；
 * 同 key 的建议间隔 ≥30 分钟（内存去重，重启丢失可接受）。
 *
 * <p><b>纪律</b>：只建议、<b>不自动下刀</b>（升级动作由人按）；60s 节流；只读文件尾部 64KB；
 * 全部 try/catch。开关 {@code antiRecur}（默认 true）。
 */
public final class AntiRecur {

    /** 检出「复发」的 key 次数（累计）。 */
    public static final AtomicLong RECUR = new AtomicLong();
    /** 写入「建议点名」条数（累计）。 */
    public static final AtomicLong ADVICE = new AtomicLong();
    /** 【车45DY · 修591】红档（同 key 30min 内 ≥6 次）计数。 */
    public static final AtomicLong RED = new AtomicLong();

    private static final long WINDOW_MS = 30L * 60L * 1000L;
    private static final int THRESHOLD = 3;
    private static final long CHECK_MS = 60_000L;
    private static volatile long lastCheck;
    private static final Map<String, Long> ADVISED = new ConcurrentHashMap<String, Long>();

    private AntiRecur() {
    }

    /** 自证行片段。 */
    public static String line() {
        return "反制链=复发" + RECUR.get() + "/建议" + ADVICE.get() + "/红" + RED.get();
    }

    /** 由 mod 侧 tick 调用（内部 60 秒节流）。 */
    public static void tick() {
        try {
            if (!BaneConfig.antiRecur) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < CHECK_MS) {
                return;
            }
            lastCheck = now;
            String tail = readTail();
            if (tail == null || tail.isEmpty()) {
                return;
            }
            Map<String, Integer> count = new HashMap<String, Integer>();
            Map<String, String[]> lastDetail = new HashMap<String, String[]>();
            String[] lines = tail.split("\n");
            for (int i = 0; i < lines.length; i++) {
                String ln = lines[i];
                if (ln == null || ln.isEmpty()) {
                    continue;
                }
                String[] p = ln.split("\\|", 4);
                if (p.length < 3) {
                    continue;
                }
                String src = p[1];
                String root = p[2];
                if ("建议点名".equals(src) || root == null || root.isEmpty() || "/".equals(root)) {
                    continue;
                }
                long ts;
                try {
                    ts = Long.parseLong(p[0].trim());
                } catch (Throwable t) {
                    continue;
                }
                if (now - ts > WINDOW_MS || ts - now > 60_000L) {
                    continue;
                }
                String key = src + "|" + root;
                Integer c = count.get(key);
                count.put(key, c == null ? Integer.valueOf(1) : Integer.valueOf(c.intValue() + 1));
                lastDetail.put(key, new String[]{src, root, p.length >= 4 ? p[3] : ""});
            }
            for (Map.Entry<String, Integer> e : count.entrySet()) {
                if (e.getValue().intValue() < THRESHOLD) {
                    continue;
                }
                String key = e.getKey();
                Long ad = ADVISED.get(key);
                if (ad != null && now - ad.longValue() < WINDOW_MS) {
                    continue;
                }
                String[] d = lastDetail.get(key);
                if (d == null) {
                    continue;
                }
                ADVISED.put(key, Long.valueOf(now));
                RECUR.incrementAndGet();
                ADVICE.incrementAndGet();
                boolean red = e.getValue().intValue() >= 6;
                if (red) {
                    RED.incrementAndGet();
                }
                try {
                    SuspectsFile.note("建议点名",
                            "source=" + d[0] + " 30min 内复发 " + e.getValue() + " 次；最近：" + d[2], d[1]);
                } catch (Throwable ignored) {
                }
                GuardEvents.reportThrottled((red ? "antirecurR:" : "antirecur:") + key,
                        (red ? "[车45DY AntiRecur·红档] " : "[车45DO AntiRecur] ") + "复发：source=" + d[0]
                                + " root=" + d[1] + "（30min 内 " + e.getValue() + " 次）⇒ 已写「建议点名」"
                                + (red ? "（⚠ 高频复发，建议优先处理）" : "（K 菜单「嫌疑」页可一键加入点名）"));
            }
            if (ADVISED.size() > 512) {
                ADVISED.clear();
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读嫌疑板尾部（最后 64KB；掐掉头部半行）。 */
    private static String readTail() {
        try {
            java.io.File f = new java.io.File(SuspectsFile.FILE);
            if (!f.isFile() || f.length() <= 0L) {
                return "";
            }
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            try {
                long len = raf.length();
                int cap = (int) Math.min(65536L, len);
                byte[] buf = new byte[cap];
                raf.seek(len - cap);
                raf.readFully(buf);
                String s = new String(buf, java.nio.charset.StandardCharsets.UTF_8);
                if (cap < len) {
                    int nl = s.indexOf('\n');
                    if (nl >= 0) {
                        s = s.substring(nl + 1);
                    }
                }
                return s;
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }
}