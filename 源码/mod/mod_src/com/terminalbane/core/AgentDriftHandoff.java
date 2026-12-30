package com.terminalbane.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1101 · 审查 P0-1】**读 agent 的"漂移交接"名单**。
 *
 * <p><b>要治的病</b>：封印是类加载期一次性的。对手运行期 redefine 一次、而 agent 的回封通道
 * 又判死（12-06 局 8 个 外部模组 类，跨局 7/17 判死）⇒ 该类从此脱管，
 * mod 侧完全不知道，日志里只有 agent 的一句"保留复核登记"。
 *
 * <p><b>做法</b>：agent 的 {@code DriftHandoff} 把"漂移且回封未执行"的类写进
 * {@code /storage/emulated/0/FCL/terminalbane-drift-handoff.txt}；本类每 5 秒读一次
 * （在 {@link GuardTicker} 的 agent 通知扫描里顺带做），命中后：
 * <ul>
 *   <li>{@link ImmortalCustody} 的收容扫描把该类的实体**按不死类处理**（收容/摘除优先，
 *       不再等它下一次作恶）；</li>
 *   <li>{@link AgentNoticeReader} 把数量变化记进台账 → 事件流 → APK 可见。</li>
 * </ul>
 *
 * <p><b>安全边界（诚实）</b>：文件在公开目录，理论上可被同机应用伪造。
 * 因此这里**只提升"收容"优先级**，不直接触发处决；收容过程仍要过实体身份/世界身份核验。
 */
public final class AgentDriftHandoff {

    private static final String PATH = "/storage/emulated/0/FCL/terminalbane-drift-handoff.txt";
    private static final int MAX = 64;

    private static volatile Set<String> HANDOFF = Collections.emptySet();
    private static final AtomicLong SCANS = new AtomicLong();
    private static final AtomicLong CHANGES = new AtomicLong();
    private static volatile long lastMtime = -1L;
    private static volatile String lastBrief = "";

    private AgentDriftHandoff() {
    }

    /** 每 5 秒调一次（由 GuardTicker 驱动）；只读文件，不抓栈、不碰实体。 */
    public static void scan() {
        try {
            File f = new File(PATH);
            if (!f.isFile()) {
                if (!HANDOFF.isEmpty()) {
                    HANDOFF = Collections.emptySet();
                    CHANGES.incrementAndGet();
                    ActionLedger.record("agent 漂移交接", "名单已清空（文件不存在）");
                }
                return;
            }
            long mtime = f.lastModified();
            if (mtime == lastMtime && mtime != 0L) {
                return;
            }
            lastMtime = mtime;
            SCANS.incrementAndGet();
            Set<String> next = new HashSet<String>();
            BufferedReader r = null;
            try {
                r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                String line;
                int n = 0;
                while ((line = r.readLine()) != null && n < MAX) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("#")) {
                        continue;
                    }
                    int tab = line.indexOf('\t');
                    String name = tab > 0 ? line.substring(0, tab) : line;
                    name = name.trim();
                    // 只接受合法类名（防伪造文件塞入任意字符串）
                    if (name.length() < 4 || name.length() > 200 || !isClassName(name)) {
                        continue;
                    }
                    next.add(name);
                    n++;
                }
            } finally {
                if (r != null) {
                    try {
                        r.close();
                    } catch (Throwable ignored) {
                        SilentWatch.count("AgentDriftHandoff.close");
                    }
                }
            }
            Set<String> prev = HANDOFF;
            if (!next.equals(prev)) {
                HANDOFF = Collections.unmodifiableSet(next);
                CHANGES.incrementAndGet();
                String brief = briefOf(next);
                if (!brief.equals(lastBrief)) {
                    lastBrief = brief;
                    ActionLedger.record("agent 漂移交接", "漂移类 " + next.size() + " 个"
                            + (next.isEmpty() ? "（已清空）" : "：" + brief)
                            + " ⇒ 收容扫描按不死类优先处理");
                    com.terminalbane.TerminalBaneMod.LOGGER.warn(
                            "[修1101 漂移交接] agent 报告 {} 个类运行期漂移且回封未执行 ⇒ 收容优先：{}",
                            next.size(), brief);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("AgentDriftHandoff.scan", t);
        }
    }

    /** 点分类名是否在交接名单（大小写敏感，精确前缀由调用方决定）。 */
    public static boolean isHandoff(String dotClassName) {
        try {
            if (dotClassName == null || HANDOFF.isEmpty()) {
                return false;
            }
            if (HANDOFF.contains(dotClassName)) {
                return true;
            }
            // 允许内部类：agent 记的是外部类时，实体类可能是 Foo$Bar
            int i = dotClassName.indexOf('$');
            return i > 0 && HANDOFF.contains(dotClassName.substring(0, i));
        } catch (Throwable t) {
            return false;
        }
    }

    public static int count() {
        return HANDOFF.size();
    }

    public static String summary() {
        return "漂移交接=" + HANDOFF.size() + "（扫描 " + SCANS.get() + "，变更 " + CHANGES.get()
                + (HANDOFF.isEmpty() ? "" : "：" + briefOf(HANDOFF)) + "）";
    }

    private static String briefOf(Set<String> s) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String k : s) {
            if (n++ >= 4) {
                sb.append('…');
                break;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(k);
        }
        return sb.toString();
    }

    private static boolean isClassName(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '$';
            if (!ok) {
                return false;
            }
        }
        return s.indexOf('.') > 0;
    }
}
