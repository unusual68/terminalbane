package com.terminalbane.agent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AS · A】**崩溃感知自愈**：被我们动过手的类如果紧接着发生硬终止，就"记住别再碰它"。
 *
 * <p><b>要治的病</b>：D（封印前校验）只能保证"**我们的改写**不会让类过不了校验"，
 * 但对手**自己**在 tick 里崩、或在被封印后行为异常把游戏带走 —— 我们拦不住；而"一崩就整局白打"
 * 也是对手最省力的赢法（它赢一次，我们下次就投鼠忌器）。
 *
 * <p><b>做法（有记忆，而不是靠猜）</b>：
 * <ol>
 *   <li>每次我们对某个类动手（前缀封印/整类封印/行为追封/剥覆写）⇒ 追加一行到
 *       {@code FCL/terminalbane-seal-recent.txt}（类名 + 时间戳，环形截断）；</li>
 *   <li>开局读这份清单；若 {@link ActionLedger#deathVerdict()} 说明**上次是硬终止** ⇒
 *       把清单里**最后 N 个**目标写进 {@code FCL/terminalbane-noseal.txt}（持久"不再封印"名单），
 *       并在日志/台账点名；</li>
 *   <li>封印决策处（{@link SealGate}）遇到"不再封印"名单里的类 ⇒ **跳过封印**（但**容器摘除/语义击杀照旧**，
 *       也就是"换一种杀法"，而不是放过它）。</li>
 * </ol>
 *
 * <p>配置：{@code crashAutoExclude}（默认开）、{@code crashRecentMax}（默认 8）。
 */
final class NoSealMemory {

    /** 【修626-AY · F2】★信任源加固★：这两个文件能"削弱我们"（豁免封印）⇒ 默认放**私有目录**
     *  （外部应用写不到）；公开目录里的同名文件只在 {@code trustPublicFlags=true} 时才认，且一定告警。 */
    private static String recentPath() {
        try {
            return new java.io.File(StateDir.dir(), "terminalbane-seal-recent.txt").getAbsolutePath();
        } catch (Throwable t) {
            return "/storage/emulated/0/FCL/terminalbane-seal-recent.txt";
        }
    }

    private static String nosealPath() {
        try {
            return new java.io.File(StateDir.dir(), "terminalbane-noseal.txt").getAbsolutePath();
        } catch (Throwable t) {
            return "/storage/emulated/0/FCL/terminalbane-noseal.txt";
        }
    }

    private static final String PUBLIC_NOSEAL = "/storage/emulated/0/FCL/terminalbane-noseal.txt";
    private static final int RECENT_MAX = 300;
    /** 【修1095】永久豁免上限：超过就按学到顺序把最早的降级为时效豁免。
     *  为什么要有上限：对手只要让我们崩一次（哪怕崩的是客户端 native），就能换一批类永久免疫。 */
    private static final int MAX_PERM = 4;
    private static final Set<String> NO_SEAL = ConcurrentHashMap.newKeySet();
    /** 【修626-AT · 1】豁免到期时刻（0 = 永久）与"连续崩溃"计数。 */
    private static final java.util.Map<String, Long> UNTIL = new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final java.util.Map<String, Integer> STRIKES = new java.util.concurrent.ConcurrentHashMap<String, Integer>();
    /** 【修1095】学到该条目时的崩溃原因签名；只有**同一原因**再次崩溃才累计 strikes。 */
    private static final java.util.Map<String, String> SIG = new java.util.concurrent.ConcurrentHashMap<String, String>();
    /** 【修1095】学到顺序（永久名单超限时按它淘汰）。 */
    private static final java.util.List<String> LEARN_ORDER =
            java.util.Collections.synchronizedList(new ArrayList<String>());
    public static final AtomicLong LEARNED = new AtomicLong();
    private static volatile long lastWrite = 0L;

    /** 【修1102 · 审查 P2】运行期强制豁免（"封印规则的回滚开关"）：
     *  {@code -Dtb.noSeal=com.foo.Bar,com.baz.*}（也认环境变量 {@code TB_NO_SEAL}）。
     *  <p>为什么要有它：195 条封印规则是"名单制"，一旦某条误封（或用户想现场放过某个类），
     *  过去只能改配置文件重启。现在加一个**不改任何文件、不重启也能生效**的反向开关：
     *  命中即跳过封印（容器摘除/语义击杀照旧 —— 与崩溃记忆同语义）。
     *  <p>匹配：精确类名（点/斜杠均可）或以 {@code *} 结尾的前缀。 */
    private static final List<String> FORCED = new ArrayList<String>();

    private static void loadForced() {
        try {
            if (!FORCED.isEmpty()) {
                return;
            }
            String raw = System.getProperty("tb.noSeal");
            if (raw == null || raw.trim().length() == 0) {
                raw = System.getenv("TB_NO_SEAL");
            }
            if (raw == null || raw.trim().length() == 0) {
                return;
            }
            String[] parts = raw.split("[,;\\s]+");
            for (int i = 0; i < parts.length; i++) {
                String v = parts[i] == null ? "" : parts[i].trim();
                if (v.length() < 4) {
                    continue;
                }
                FORCED.add(v.replace('.', '/'));
            }
            if (!FORCED.isEmpty()) {
                AgentLog.warn("[修1102 强制豁免] -Dtb.noSeal 生效：本次**不封印** " + FORCED.size()
                        + " 条（" + FORCED + "）——容器摘除/语义击杀照旧");
                ActionLedger.record("forcedNoSeal", "运行期强制豁免 " + FORCED.size() + " 条：" + FORCED);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean forced(String slash) {
        try {
            loadForced();
            if (FORCED.isEmpty()) {
                return false;
            }
            for (int i = 0; i < FORCED.size(); i++) {
                String pat = FORCED.get(i);
                if (pat.endsWith("*")) {
                    if (slash.startsWith(pat.substring(0, pat.length() - 1))) {
                        return true;
                    }
                } else if (pat.equals(slash)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 运行期强制豁免条数（自检行用）。 */
    static int forcedCount() {
        try {
            loadForced();
            return FORCED.size();
        } catch (Throwable t) {
            return 0;
        }
    }

    private NoSealMemory() {
    }

    /** 【修1050】审查 P2-6：异步环形队列 + 后台 flush。
     *  <p>旧实现用**全局 20ms 节流**（`now - lastWrite < 20` 直接丢）⇒ 批量封印 200 个类时
     *  只有前几个能落盘，崩溃后"最近动过谁"就成了假的；而且"读全文→拼→截断→写回"在 transform
     *  线程上做，多线程并发时互相覆盖丢行。
     *  <p>现在：记录只入无锁队列（O(1)，不碰磁盘），后台每 3 秒合并落盘一次。 */
    private static final java.util.concurrent.ConcurrentLinkedQueue<String> PENDING =
            new java.util.concurrent.ConcurrentLinkedQueue<String>();
    private static volatile Thread flusher = null;

    /** 我们对某个类动手了 ⇒ 记一笔（入队，后台落盘）。 */
    static void recordAction(String slash) {
        try {
            if (slash == null || slash.length() < 4) {
                return;
            }
            if (PENDING.size() > 8192) {
                return;   // 极端情况下的自我保护（不无限吃内存）
            }
            PENDING.add(System.currentTimeMillis() + " " + slash.replace('/', '.'));
            ensureFlusher();
        } catch (Throwable ignored) {
        }
    }

    private static void ensureFlusher() {
        Thread t = flusher;
        if (t != null && t.isAlive()) {
            return;
        }
        synchronized (NoSealMemory.class) {
            if (flusher != null && flusher.isAlive()) {
                return;
            }
            try {
                Thread nt = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        while (true) {
                            try {
                                Thread.sleep(3000L);
                            } catch (InterruptedException ie) {
                                return;
                            }
                            flush();
                        }
                    }
                }, "tb-noseal-flush");
                nt.setDaemon(true);
                nt.start();
                flusher = nt;
            } catch (Throwable ignored) {
            }
        }
    }

    /** 把队列里的行合并进 recent 文件（环形截断），并在进程存活期间周期调用。 */
    private static void flush() {
        try {
            if (PENDING.isEmpty()) {
                return;
            }
            List<String> batch = new ArrayList<String>();
            String one;
            while ((one = PENDING.poll()) != null) {
                batch.add(one);
                if (batch.size() >= 512) {
                    break;
                }
            }
            if (batch.isEmpty()) {
                return;
            }
            File f = new File(recentPath());
            StringBuilder sb = new StringBuilder();
            if (f.isFile()) {
                sb.append(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            }
            for (int i = 0; i < batch.size(); i++) {
                sb.append(batch.get(i)).append('\n');
            }
            String[] lines = sb.toString().split("\n");
            StringBuilder out = new StringBuilder();
            int from = Math.max(0, lines.length - RECENT_MAX);
            for (int i = from; i < lines.length; i++) {
                if (lines[i].length() > 0) {
                    out.append(lines[i]).append('\n');
                }
            }
            Files.write(f.toPath(), out.toString().getBytes(StandardCharsets.UTF_8));
            lastWrite = System.currentTimeMillis();
        } catch (Throwable ignored) {
        }
    }

    /** 开局：若上次是硬终止 ⇒ 把最近的动手目标写进"不再封印"名单并加载。 */
    static void startupLoad(AgentConfig cfg) {
        try {
            NO_SEAL.clear();
            File nf = new File(nosealPath());
            long nowMs = System.currentTimeMillis();
            if (nf.isFile()) {
                for (String ln : Files.readAllLines(nf.toPath(), StandardCharsets.UTF_8)) {
                    String s = ln == null ? "" : ln.trim();
                    if (s.length() < 4 || s.startsWith("#")) {
                        continue;
                    }
                    String[] parts = s.split("\\|");
                    String cls = parts[0].trim().replace('.', '/');
                    long until = 0L;
                    int strikes = 1;
                    try {
                        if (parts.length > 1) {
                            until = Long.parseLong(parts[1].trim());
                        }
                        if (parts.length > 2) {
                            strikes = Integer.parseInt(parts[2].trim());
                        }
                    } catch (Throwable ignored) {
                    }
                    if (until == 0L || nowMs < until) {
                        NO_SEAL.add(cls);
                        UNTIL.put(cls, Long.valueOf(until));
                        STRIKES.put(cls, Integer.valueOf(strikes));
                        // 【修1095】第四列 = 学到时的崩溃原因签名（老文件没有 ⇒ 空串，视为"未知原因"）
                        SIG.put(cls, parts.length > 3 ? parts[3].trim() : "");
                        LEARN_ORDER.add(cls);
                    }
                    // 过期条目：忽略（下次学习时会重新计数）
                }
            }
            // 【修1095】加载完就收敛一次永久上限：不能只在"又崩了一次"时才降级。
            //   12-03 局的开局状态是"永久 20 个"，若这一局干净退出，旧实现永远不会把这 20 个放出来
            //   ⇒ 对手崩一次就能换永久免疫。这里在启动阶段无条件按上限收敛。
            trimPermanent();

            int before = NO_SEAL.size();
            String verdict = ActionLedger.deathVerdict();
            boolean hardKill = verdict != null && verdict.contains("硬终止");
            if (hardKill && cfg != null && cfg.crashAutoExclude) {
                File rf = new File(recentPath());
                if (rf.isFile()) {
                    List<String> lines = Files.readAllLines(rf.toPath(), StandardCharsets.UTF_8);
                    int n = 0;
                    int max = Math.max(1, cfg.crashRecentMax);
                    StringBuilder add = new StringBuilder();
                    long ttlMs = Math.max(1L, cfg.noSealTtlHours) * 3600_000L;
                    int needStrikes = Math.max(1, cfg.noSealStrikes);
                    // 【修1095】★按崩溃原因归因★
                    //   旧实现：只要"上次硬终止"，就把最近动过手的 N 个类一律 strikes+1。
                    //   12-03 局实证：11-28 崩的是 dx2d（客户端 native），12-03 崩的是 dx3d（还是客户端 native），
                    //   两次原因不同却累计成 strikes=2 ⇒ SSUtil / EntityRemover / Alarm 等 20 个类**永久免封**，
                    //   本局 agent 主力封印全废，只能靠 mod 侧硬写。
                    //   现在：同原因才累计；原因变了 ⇒ 从 1 重新计时（仍给 24h 时效，保证不重复崩）。
                    String curSig = crashSignature();
                    int resetBySig = 0;
                    for (int i = lines.size() - 1; i >= 0 && n < max; i--) {
                        String ln = lines.get(i);
                        if (ln == null || ln.length() < 6) {
                            continue;
                        }
                        int sp = ln.indexOf(' ');
                        String cls = sp > 0 ? ln.substring(sp + 1).trim() : ln.trim();
                        if (cls.length() < 4) {
                            continue;
                        }
                        String slash = cls.replace('.', '/');
                        Integer prev = STRIKES.get(slash);
                        int prevStrikes = prev == null ? 0 : prev.intValue();
                        String oldSig = SIG.get(slash);
                        boolean sameCause = oldSig == null || oldSig.length() == 0
                                || curSig == null || oldSig.equals(curSig);
                        int strikes = sameCause ? prevStrikes + 1 : 1;
                        if (!sameCause && prevStrikes > 0) {
                            resetBySig++;
                        }
                        // 【626-AT · 1】**时效**：只有同一原因连续崩到第 needStrikes 次才"永久"，
                        //   否则只豁免 ttlMs（默认 24 小时）。
                        long until = strikes >= needStrikes ? 0L : System.currentTimeMillis() + ttlMs;
                        NO_SEAL.add(slash);
                        STRIKES.put(slash, Integer.valueOf(strikes));
                        UNTIL.put(slash, Long.valueOf(until));
                        SIG.put(slash, curSig == null ? "" : curSig);
                        if (!LEARN_ORDER.contains(slash)) {
                            LEARN_ORDER.add(slash);
                        }
                        add.append(slash.replace('/', '.')).append('|').append(until).append('|')
                                .append(strikes).append('|').append(curSig == null ? "" : curSig)
                                .append('\n');
                        n++;
                    }
                    if (n > 0) {
                        aappend(nf, add.toString());
                        LEARNED.addAndGet(n);
                        AgentLog.warn("[修626-AS A 崩溃自愈] 上次会话是**硬终止**（" + verdict
                                + "）⇒ 把最近动过手的 " + n + " 个类纳入「**不再封印**」名单"
                                + "（改用容器摘除/语义击杀；这是一次性学习，不针对任何 mod）｜崩溃签名="
                                + (curSig == null ? "未取到" : curSig)
                                + (resetBySig > 0 ? "｜原因与上次不同 ⇒ " + resetBySig + " 个类重新计时" : ""));
                        ActionLedger.record("noSealLearn", "上次硬终止 ⇒ 新增不再封印 " + n
                                + " 个类（签名=" + (curSig == null ? "-" : curSig) + "）："
                                + add.toString().trim().replace('\n', ','));
                        trimPermanent();
                    }
                }
            }
            // 【修626-AY · F2】公开目录里的 noseal 文件：能"削弱我们" ⇒ 默认**不认**，只告警。
            try {
                java.io.File pub = new java.io.File(PUBLIC_NOSEAL);
                if (pub.isFile()) {
                    boolean trust = cfg != null && cfg.trustPublicFlags;
                    AgentLog.warn("[修626-AY F2 信任源] 检测到**公开目录**里的 " + PUBLIC_NOSEAL
                            + (trust ? " ⇒ 已按配置信任（trustPublicFlags=true）并合并"
                            : " ⇒ **不信任**（默认；外部应用可写 ⇒ 不能被当成权威）"
                            + "；要认它请把 trustPublicFlags 设为 true，或直接改私有目录那份"));
                    ActionLedger.record("untrustedFlag", PUBLIC_NOSEAL + "｜公开目录的豁免名单"
                            + (trust ? "（已按配置信任）" : "（已忽略）"));
                    if (trust) {
                        for (String ln : Files.readAllLines(pub.toPath(), StandardCharsets.UTF_8)) {
                            String s2 = ln == null ? "" : ln.trim();
                            if (s2.length() > 3 && !s2.startsWith("#")) {
                                String cls = s2.split("\\|")[0].trim().replace('.', '/');
                                if (cls.length() > 3) {
                                    NO_SEAL.add(cls);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            AgentLog.info("[修626-AS A 崩溃自愈] 已加载「不再封印」名单 " + NO_SEAL.size()
                    + " 个（本次新增 " + Math.max(0, NO_SEAL.size() - before) + "，上次生死=" + verdict + "）");
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修1095】上一次崩溃的**原因签名**（用于"同原因才累计 strikes"）。
     *
     * <p>取 crash-capture 目录里最新一份 fcl-latest_game.log，扫尾部找异常行 + 紧随的栈顶，
     * 归一化成 {@code 异常类型@首个第三方栈帧}。取不到 ⇒ null（调用方按"原因未知"处理，仍会给时效豁免）。
     *
     * <p>成本：只在开局学习阶段跑一次；文件上限 4MB，顺序读 + 只留尾 800 行。
     */
    static String crashSignature() {
        try {
            java.io.File dir = CrashCapture.dir() == null ? null : new java.io.File(CrashCapture.dir());
            if (dir == null || !dir.isDirectory()) {
                return null;
            }
            java.io.File[] all = dir.listFiles();
            if (all == null) {
                return null;
            }
            java.io.File best = null;
            for (int i = 0; i < all.length; i++) {
                java.io.File f = all[i];
                if (f == null || !f.isFile()) {
                    continue;
                }
                String nm = f.getName();
                if (!nm.endsWith("fcl-latest_game.log") && !nm.endsWith("forge-latest.log")) {
                    continue;
                }
                if (best == null || f.lastModified() > best.lastModified()) {
                    best = f;
                }
            }
            if (best == null) {
                return null;
            }
            java.util.ArrayDeque<String> tail = new java.util.ArrayDeque<String>();
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(best), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    tail.addLast(line);
                    if (tail.size() > 800) {
                        tail.removeFirst();
                    }
                }
            } finally {
                try {
                    r.close();
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            String cause = null;
            String frame = null;
            boolean afterCause = false;
            for (String line : tail) {
                if (line == null) {
                    continue;
                }
                String s = line.trim();
                if (cause == null) {
                    if (s.contains("Caused by:") || s.contains("Exception") || s.contains("Error")
                            || s.contains("UnsatisfiedLinkError")) {
                        cause = s;
                        afterCause = true;
                    }
                    continue;
                }
                if (afterCause && (s.startsWith("at ") || s.startsWith("at\t"))) {
                    frame = s;
                    break;
                }
            }
            if (cause == null) {
                return null;
            }
            String sig = cause;
            if (frame != null) {
                sig = sig + " @ " + frame;
            }
            sig = sig.replaceAll("0x[0-9a-fA-F]+", "").replaceAll("\\d{3,}", "")
                    .replaceAll("\\s+", " ").trim();
            return sig.length() > 120 ? sig.substring(0, 120) : sig;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【修1095】永久豁免上限收敛：超出 {@link #MAX_PERM} 时，按学到顺序把最早的降级为时效豁免并重写文件。 */
    private static void trimPermanent() {
        try {
            int perm = 0;
            for (java.util.Map.Entry<String, Long> e : UNTIL.entrySet()) {
                if (e.getValue() != null && e.getValue().longValue() == 0L) {
                    perm++;
                }
            }
            if (perm <= MAX_PERM) {
                return;
            }
            long until = System.currentTimeMillis() + 24L * 3600_000L;
            int toDemote = perm - MAX_PERM;
            int done = 0;
            StringBuilder log = new StringBuilder();
            synchronized (LEARN_ORDER) {
                for (int i = 0; i < LEARN_ORDER.size() && done < toDemote; i++) {
                    String cls = LEARN_ORDER.get(i);
                    Long u = UNTIL.get(cls);
                    if (u != null && u.longValue() == 0L) {
                        UNTIL.put(cls, Long.valueOf(until));
                        done++;
                        log.append(cls.replace('/', '.')).append(' ');
                    }
                }
            }
            if (done > 0) {
                rewriteNosealFile();
                AgentLog.warn("[修1095 永久豁免上限] 永久条目 " + perm + " 个 > 上限 " + MAX_PERM
                        + " ⇒ 把最早学到的 " + done + " 个降级为 24h 时效：" + log.toString().trim());
                ActionLedger.record("noSealTrim", "永久豁免超限降级 " + done + " 个：" + log.toString().trim());
            }
        } catch (Throwable ignored) {
        }
    }

    /** 按当前内存表整份重写 noseal 文件（只用于收敛与过期清理）。 */
    private static void rewriteNosealFile() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("# 由 agent 自动维护：类|到期时刻(0=永久)|连续次数|崩溃签名\n");
            synchronized (LEARN_ORDER) {
                for (int i = 0; i < LEARN_ORDER.size(); i++) {
                    String cls = LEARN_ORDER.get(i);
                    if (!NO_SEAL.contains(cls)) {
                        continue;
                    }
                    Long u = UNTIL.get(cls);
                    Integer s = STRIKES.get(cls);
                    sb.append(cls.replace('/', '.')).append('|')
                            .append(u == null ? 0L : u.longValue()).append('|')
                            .append(s == null ? 1 : s.intValue()).append('|')
                            .append(SIG.get(cls) == null ? "" : SIG.get(cls)).append('\n');
                }
            }
            Files.write(new File(nosealPath()).toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    private static void aappend(File f, String text) {
        try {
            String old = f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
            if (old.length() > 64 * 1024) {
                old = old.substring(old.length() - 32 * 1024);
            }
            Files.write(f.toPath(), (old + text).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        }
    }

    /** 这个类是不是"不再封印"（改用别的杀法）。 */
    static boolean isNoSeal(String slash) {
        try {
            if (slash == null) {
                return false;
            }
            // 【修1102】运行期强制豁免最优先（-Dtb.noSeal）
            if (forced(slash)) {
                return true;
            }
            if (!NO_SEAL.contains(slash)) {
                return false;
            }
            Long u = UNTIL.get(slash);
            if (u == null || u.longValue() == 0L) {
                return true;   // 永久（连续崩够次数）
            }
            if (System.currentTimeMillis() < u.longValue()) {
                return true;   // 时效内
            }
            // 【修626-AT · 1】过期 ⇒ 自动恢复封印资格（并清表）
            NO_SEAL.remove(slash);
            UNTIL.remove(slash);
            SIG.remove(slash);
            LEARN_ORDER.remove(slash);
            AgentLog.info("[修626-AT 崩溃自愈时效] " + slash.replace('/', '.')
                    + " 的\"不再封印\"豁免已到期 ⇒ 恢复封印资格（如仍崩会重新计时/累计次数）");
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    static String summary() {
        int perm = 0;
        for (java.util.Map.Entry<String, Long> e : UNTIL.entrySet()) {
            if (e.getValue() != null && e.getValue().longValue() == 0L) {
                perm++;
            }
        }
        return "不再封印=" + NO_SEAL.size() + "个（其中永久" + perm + "／时效内" + (NO_SEAL.size() - perm)
                + "｜学到" + LEARNED.get() + "）"
                + (forcedCount() > 0 ? "｜运行期强制豁免" + forcedCount() + "条(-Dtb.noSeal)" : "");
    }
}
