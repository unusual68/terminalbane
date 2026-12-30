package com.terminalbane.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1101 · 审查 P0-1】**漂移交接**：运行期被对手还原/重定义、且回封通道已判死的类，
 * 不再只"保留复核登记"等下次，而是**主动交给 mod 行为层**（收容 / 摘除 / 语义击杀）。
 *
 * <p><b>要治的病</b>：封印是"类加载期一次性"的。对手只要在自己类里 redefine 一次，
 * 我们的回封又赶上通道判死（12-06 局 8 个 endlesschaos 类，跨局 7/17 判死），
 * 这个类就**永远脱管**：日志只有一句"回封未执行 ⇒ 保留复核登记"，mod 侧完全不知道。
 *
 * <p><b>做法</b>：
 * <ol>
 *   <li>{@link #record(String, String)}：把类名 + 原因写进
 *       {@code /storage/emulated/0/FCL/terminalbane-drift-handoff.txt}（覆盖写，最多 64 条）；</li>
 *   <li>mod 侧 {@code AgentDriftHandoff} 每 5 秒读一次，命中的实体类走**最高优先级**
 *       收容/摘除（不再等它下一次作恶）；</li>
 *   <li>回封成功时 {@link #clear(String)} 撤销交接，避免误伤已恢复的类；</li>
 *   <li>状态文件 {@code terminalbane-agent-state.json} 增加 {@code "drift":N} 附加字段
 *       （不 bump PROTO：旧 APK 忽略未知字段即可）。</li>
 * </ol>
 *
 * <p><b>安全边界（诚实）</b>：交接文件在公开目录，理论上可被同机应用伪造。
 * 因此它**只用于提升收容优先级**，不直接触发"处决"；真正处决仍要过 mod 的实体身份/血量判据。
 */
final class DriftHandoff {

    /** 与 AgentSidecar.DIR 同口径（公开目录，mod 才读得到）。 */
    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-drift-handoff.txt";

    private static final int MAX = 64;

    /** 点分类名 → 原因。 */
    private static final Map<String, String> WHY = new ConcurrentHashMap<String, String>();
    private static final Map<String, Long> AT = new ConcurrentHashMap<String, Long>();

    private static final AtomicLong RECORDED = new AtomicLong();
    private static final AtomicLong CLEARED = new AtomicLong();
    private static final AtomicLong DROPPED = new AtomicLong();

    private static volatile long lastFlushMs;

    private DriftHandoff() {
    }

    /** 登记一个漂移类；同类 30 秒内只刷一次文件（内容仍更新）。 */
    static void record(String slashName, String why) {
        if (slashName == null || slashName.length() == 0) {
            return;
        }
        try {
            String dot = slashName.replace('/', '.');
            long now = System.currentTimeMillis();
            Long prev = AT.get(dot);
            AT.put(dot, Long.valueOf(now));
            WHY.put(dot, why == null ? "-" : why);
            if (prev == null) {
                RECORDED.incrementAndGet();
            }
            if (WHY.size() > MAX) {
                // 超限：按时间淘汰最老的一条（对手批量漂移时不让文件无限长）
                String oldest = null;
                long oldestAt = Long.MAX_VALUE;
                for (Map.Entry<String, Long> e : AT.entrySet()) {
                    long v = e.getValue() == null ? 0L : e.getValue().longValue();
                    if (v < oldestAt) {
                        oldestAt = v;
                        oldest = e.getKey();
                    }
                }
                if (oldest != null && !oldest.equals(dot)) {
                    AT.remove(oldest);
                    WHY.remove(oldest);
                    DROPPED.incrementAndGet();
                }
            }
            if (prev == null || now - lastFlushMs > 30_000L) {
                lastFlushMs = now;
                flush();
                AgentLog.warn("[修1101 漂移交接] " + dot + " 运行期漂移且回封未执行（" + why
                        + "）⇒ 已写入行为层处置名单（收容/摘除优先，不再等回封）");
            }
        } catch (Throwable t) {
            AgentLog.count("silent:driftHandoff");
        }
    }

    /** 回封成功：撤销交接。 */
    static void clear(String slashName) {
        if (slashName == null) {
            return;
        }
        try {
            String dot = slashName.replace('/', '.');
            if (WHY.remove(dot) != null) {
                AT.remove(dot);
                CLEARED.incrementAndGet();
                flush();
                AgentLog.info("[修1101 漂移交接] " + dot + " 回封成功 ⇒ 已从行为层处置名单撤销");
            }
        } catch (Throwable t) {
            AgentLog.count("silent:driftHandoff");
        }
    }

    static int count() {
        return WHY.size();
    }

    /** 点分类名快照（mod 侧读取用；这里只给状态行）。 */
    static String brief() {
        try {
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (String k : WHY.keySet()) {
                if (n++ >= 5) {
                    sb.append('…');
                    break;
                }
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(k);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "-";
        }
    }

    static String summary() {
        return "漂移交接=" + WHY.size() + "（登记 " + RECORDED.get()
                + "，撤销 " + CLEARED.get() + (DROPPED.get() > 0 ? "，淘汰 " + DROPPED.get() : "") + "）";
    }

    /** 覆盖写：第一行是头，之后每行 {@code 类名\t原因\t时间}。 */
    private static void flush() {
        FileOutputStream os = null;
        try {
            StringBuilder sb = new StringBuilder(2048);
            sb.append("# terminalbane drift handoff · 由 agent 写，mod 只读 · 最多 ").append(MAX).append(" 条\n");
            List<String> keys = new ArrayList<String>(WHY.keySet());
            for (String k : keys) {
                Long at = AT.get(k);
                sb.append(k).append('\t')
                        .append(clip(WHY.get(k))).append('\t')
                        .append(at == null ? 0L : at.longValue()).append('\n');
            }
            File f = new File(PATH);
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            os = new FileOutputStream(f, false);
            os.write(sb.toString().getBytes("UTF-8"));
        } catch (Throwable t) {
            AgentLog.count("silent:driftHandoffWrite");
        } finally {
            if (os != null) {
                try {
                    os.close();
                } catch (Throwable ignored) {
                    AgentLog.count("silent:driftHandoffWrite");
                }
            }
        }
    }

    private static String clip(String s) {
        if (s == null) {
            return "-";
        }
        String x = s.replace('\t', ' ').replace('\n', ' ');
        return x.length() > 120 ? x.substring(0, 120) : x;
    }
}
