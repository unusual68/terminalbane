package com.terminalbane.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 【第32轮修256】临终遗言 + 心跳落盘 —— 目的：**分清三种死法**（修255 闪退复盘缺的就是这块证据）：
 * <ul>
 * <li><b>A 被杀</b>（LMK/OOM-killer/系统杀）：心跳文件突然停止更新，<b>没有</b> SHUTDOWN 行；</li>
 * <li><b>B 自退</b>（System.exit / 未捕获异常 / 正常结束）：JVM shutdown hook 跑过 ⇒ 末行=SHUTDOWN（带现场）；</li>
 * <li><b>C native 崩溃</b>（SIGSEGV/SIGABRT）：与 A 同形（心跳停+无 SHUTDOWN），
 *     但 logcat crash buffer 有 tombstone；hs_err 只覆盖 JVM 致命错误（修255 实测 native 崩不产 hs_err）。</li>
 * </ul>
 * 判定口径（重启后 {@link #sweepPrevious()} 自动定性并打日志）：
 * 末行=HB 且时间戳距今很近 → 突死（A 或 C，按 logcat/tombstone 二次区分）；末行=SHUTDOWN → 自退（B）。
 * <p>注意：{@code Runtime.halt()} 与 SIGKILL <b>不跑</b> shutdown hook ⇒ 也归「突死」形（我方规则 2/1
 * 本就哑火 halt/exit 调用点，真走到 halt 形态=证据本身）。
 */
final class LastGasp {

    /** 心跳/事件/临终遗言落盘处（FCL 根目录，与 agent.log 同居所）。 */
    static final String PATH = "/storage/emulated/0/FCL/terminalbane-hb.txt";
    /** 上一局原始留档（sweep 时复制，供事后取证）。 */
    static final String PATH_PREV = "/storage/emulated/0/FCL/terminalbane-hb-prev.txt";

    /** 【修484 · 车21】第二落点（应用私有 tmp 目录）：主落盘静默失败时改写到这儿。 */
    private static final String FALLBACK = fallbackPath();
    /** 【修484 · 车21】主落盘失败计数（写完回读校验不过 ⇒ +1）。 */
    public static final java.util.concurrent.atomic.AtomicLong WRITE_FAILS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1108】最近一次写盘失败的错误摘要（OOM 专项标注）；null=尚未失败。
     *  背景：12-04 21:58 局「主落盘失败＋第二落点也失败」却查不到原因——两落点同时失败
     *  不是磁盘问题，而是 writeOnce 里 getBytes 在堆上分配，堆 OOM 时必然双双抛错。
     *  把原因带出来，下局一行日志即可定性。 */
    static volatile String LAST_WRITE_ERR;

    /** 【修1108】错误摘要（OOM 专项标注，其余截 80 字符）。包内复用（BootStallDump 同款）。 */
    static String describeErr(Throwable t) {
        if (t instanceof OutOfMemoryError) {
            return "OOM（堆耗尽 ⇒ 主/备落盘同时失败=内存旁证）";
        }
        String m = t.getMessage();
        String s = t.getClass().getSimpleName() + (m == null ? "" : ":" + m);
        return s.length() > 80 ? s.substring(0, 80) : s;
    }

    private static String fallbackPath() {
        try {
            String d = System.getProperty("java.io.tmpdir");
            if (d != null && d.length() > 0) {
                return new File(d, "tb-hb-fallback.txt").getAbsolutePath();
            }
        } catch (Throwable ignored) {
        }
        return "/data/local/tmp/tb-hb-fallback.txt";
    }

    private static final long START_MS = TrustedClock.monoMillis();
    private static volatile boolean gameReady = false;

    /** 【车45AD】心跳用的“就绪”判据：文件/钩子通道（{@link #gameReady}）
     *  **或** 内存通道（{@link TBAgent#READY_CONFIRMED}，修378/449 mod 直投 world=1）。
     *  背景：本机实测「已进世界、外部模组 攻击照跑、日志刷 1300 行」，但心跳一直写 `ready=false`
     *  —— 因为内存通道就绪时没人调 {@link #noteReady} ⇒ 只有它与世界真相不符。 */
    static boolean heartbeatReady() {
        try {
            if (gameReady || TBAgent.READY_CONFIRMED) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private LastGasp() {
    }

    /** premain 早期调用：①扫旧档定性 ②装 shutdown hook ③启动 5 秒心跳线程。 */
    static void init() {
        String prevVerdict = null;
        try {
            prevVerdict = sweepPrevious();
        } catch (Throwable ignored) {
            /* 允许：上一局定性失败 ⇒ 按"首局"处理，不影响本局 */
        }
        // 【接手轮 · 2026-10-15】保上一局现场：这一局的 Forge 还没开始写日志 ⇒ 此刻
        //   <版本目录>/logs/latest.log 还是**上一局**的全文。硬终止（突死）时本函数是唯一留证机会
        //   （FCL 的 latest_game.log 会被本次启动重写、Forge 只留 6 份、启动早期失败没有 crash-report）。
        //   实测事故：10-13 连续多局启动早期无声结束，事后无证可取 ⇒ 定因只能靠猜（且猜错了）。
        try {
            CrashCapture.snapshotPrevious(TBAgent.currentModsDir(), prevVerdict);
        } catch (Throwable ignored) {
            /* 允许：存证失败绝不影响启动（best-effort） */
        }
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    // 【修399】先设 TCCL（否则 Forge 事件系统用 App loader 解析事件类 ⇒ 污染 eventbus ⇒ 启动崩）
                    TBAgent.applyGameContextLoader();
                    // 临终遗言：JVM 走到 shutdown = 自退/被要求退出（不是被系统杀）
                    append("SHUTDOWN ts=" + System.currentTimeMillis() + " uptime=" + uptime()
                            + " ready=" + gameReady
                            + " selfJump=" + SelfJump.skipped
                            + " patched=" + BaneTransformer.patchedClasses
                            + " selfFix=" + BaneTransformer.selfBaselineFixes
                            // 【修1108】退出时刻的内存快照：自退若因 OOM 触发 shutdown，这里就是直接证据
                            + " mem=" + MemorySentry.snapshot()
                            + " type=JAVA_SHUTDOWN（JVM shutdown hook 已跑 ⇒ 自退/被要求退出，不是被杀）");
                    // 【接手轮 · 2026-10-15】(f1) 退出时把"本局规则命中表"落盘（这是"为什么没生效"的第一现场）
                    try {
                        RuleTable.dump("退出");
                    } catch (Throwable ignored) {
                        /* 允许：落盘失败不能阻断关闭 */
                    }
                    // 【接手轮 · 2026-10-15】保本局现场（best-effort，绝不影响关闭）
                    try {
                        CrashCapture.snapshotCurrent(TBAgent.currentModsDir());
                    } catch (Throwable ignored) {
                        /* 允许：存证失败绝不阻断关闭（best-effort） */
                    }
                }
            }, "tb-lastgasp"));
        } catch (Throwable ignored) {
        }
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    // 【修399】先设 TCCL（与其余后台线程同纪律）
                    TBAgent.applyGameContextLoader();
                    while (true) {
                        try {
                            Thread.sleep(5000L);
                            append("HB ts=" + System.currentTimeMillis() + " uptime=" + uptime()
                                    + " ready=" + heartbeatReady()
                                    + " beats=" + Heartbeat.beats
                                    + " woven=" + LoopWeaver.wovenCount()  // 【修422】已插桩类数
                                    // 【修1108】每行心跳带内存快照 ⇒ 突死后「末行 HB 的 mem=」就是定量死因
                                    + " selfJump=" + SelfJump.skipped
                                    + " mem=" + MemorySentry.snapshot());
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "tb-hb-file");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
        note("init 完成（心跳 5s/行，shutdown hook 已装）");
    }

    /** 事件标记（死前 5 秒内干过什么一目了然）。 */
    static void note(String event) {
        append("EV ts=" + System.currentTimeMillis() + " uptime=" + uptime() + " ready=" + gameReady + " " + event);
    }

    /** 游戏就绪（waitUntilGameReady 命中时调）。 */
    static void noteReady(String why, long sec) {
        gameReady = true;
        note("READY why=" + why + " sec=" + sec);
    }

    /** 【修484 · 车21】抢救心跳：由 StallRescue 重启出来的 tb-hb-rescue 线程每 5 秒调一次
     *  （落盘行带 {@code src=rescue} ⇒ 一眼看出"这条是对付停摆的续命线"）。 */
    static void rescueBeat() {
        append("HB ts=" + System.currentTimeMillis() + " uptime=" + uptime()
                + " ready=" + heartbeatReady() + " src=rescue beats=" + Heartbeat.beats
                + " woven=" + LoopWeaver.wovenCount() + " selfJump=" + SelfJump.skipped
                + " mem=" + MemorySentry.snapshot());
    }

    // ===== 【修257】就绪期拆弹开关（二分实验找触发者）=====

    private static volatile long disarmAt = 0L;
    private static volatile java.util.Set<String> DISARM = new java.util.HashSet<String>();

    /**
     * 【修257】拆弹开关：{@code /storage/emulated/0/FCL/terminalbane-disarm.txt} 每行一个关键词（3s 缓存）。
     * 已知关键词：{@code nointerrupt}（mod 侧线程拦截只记账）/ {@code nodump}（agent 侧 threaddump 跳过）。
     * <p>目的：修256 两局都死在「world=0 就绪+打断外部线程+音乐启动」后 1-2s ⇒ 二分逐个跳过嫌疑动作找触发者。
     */
    /** 【修1050】读关键词文件。 */
    private static void readTokens(java.io.File f, java.util.Set<String> out, boolean lower) {
        if (f == null || !f.isFile()) {
            return;
        }
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                for (String tok : line.trim().split("[\\s,;]+")) {
                    if (tok.length() > 0) {
                        out.add(lower ? tok.toLowerCase(java.util.Locale.ROOT) : tok);
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static boolean disarm(String keyword) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - disarmAt > 3000L) {
                java.util.Set<String> set = new java.util.HashSet<String>();
                // 【修1050】审查 P2-12：**拆弹开关迁私有目录**。
                //   旧路径 /sdcard 公共可写 ⇒ 任何 App 写一行 nointerrupt 就能让所有打断类动作只记账不动手
                //   （等于一个不需要鉴权的 kill switch）。私有目录优先，公共目录只保留无害的 nodump。
                try {
                    readTokens(StateDir.file("terminalbane-disarm.txt"), set, true);
                } catch (Throwable ignored) {
                }
                try {
                    java.io.File legacy = new java.io.File("/storage/emulated/0/FCL/terminalbane-disarm.txt");
                    if (legacy.isFile()) {
                        java.util.Set<String> pub = new java.util.HashSet<String>();
                        readTokens(legacy, pub, true);
                        if (pub.contains("nointerrupt") || pub.contains("noblock")) {
                            AgentLog.warn("[修1050 拆弹开关] 公共目录里的 terminalbane-disarm.txt 含 "
                                    + "nointerrupt/noblock ⇒ **已忽略**（该文件公共可写，不能作为关停通道）；"
                                    + "如需生效请写到 " + StateDir.dir().getAbsolutePath());
                            ActionLedger.record("disarmPublicIgnored", String.valueOf(pub));
                        }
                        if (pub.contains("nodump")) {
                            set.add("nodump");   // 只保留无害的取证开关
                        }
                    }
                } catch (Throwable ignored) {
                }
                DISARM = set;
                disarmAt = now;
            }
            return DISARM.contains(keyword.toLowerCase(java.util.Locale.ROOT));
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 重启后扫旧档：上一局死法定性（本车核心产出）。
     * <p>顺带把旧档复制到 {@link #PATH_PREV} 留证再删正档（新会话从干净文件开始追加）。
     */
    private static String sweepPrevious() {
        File f = new File(PATH);
        if (!f.exists() || f.length() == 0) {
            return "首局（无上一局记录）";
        }
        String last = null;
        java.io.BufferedReader r = null;
        try {
            r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.trim().length() > 0) {
                    last = line;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            java.nio.file.Files.copy(f.toPath(), new File(PATH_PREV).toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable ignored) {
        }
        try {
            f.delete();
        } catch (Throwable ignored) {
        }
        if (last == null) {
            return "首局（心跳文件为空）";
        }
        long gapMin = -1L;
        try {
            int i = last.indexOf("ts=");
            if (i >= 0) {
                int j = last.indexOf(' ', i);
                String num = last.substring(i + 3, j < 0 ? last.length() : j);
                gapMin = (System.currentTimeMillis() - Long.parseLong(num)) / 60000L;
            }
        } catch (Throwable ignored) {
        }
        if (last.startsWith("SHUTDOWN")) {
            // 【接手轮 · 2026-10-16】**细化口径**：未捕获异常同样会跑 shutdown hook，过去与"干净退出"
            //   混为一谈（实机：启动崩 LinkageError 被记成"自退"，误导了一轮定因）。
            String err = null;
            try {
                err = CrashCapture.lastSessionErrorLine();
            } catch (Throwable ignored) {
                /* 允许：读不到就不细化 */
            }
            if (err != null) {
                AgentLog.warn("[临终遗言] 上一局死法定性=**自退·未捕获错误**（hook 跑过且有错误行）｜距今约 "
                        + gapMin + " 分钟｜错误行：" + err + "｜末行：" + last);
                return "自退（未捕获错误：" + err + "）";
            }
            AgentLog.warn("[临终遗言] 上一局死法定性=**自退·干净退出**（hook 跑过、日志尾无错误行）｜距今约 "
                    + gapMin + " 分钟｜末行：" + last);
            // 【接手轮】返回值供 CrashCapture 命名/台账用（诊断原文见上面的日志行）
            return "自退（hook 跑过，无错误行）";
        }
        // 【修1108】突死细化：末行 HB 自 v19 起带 mem=heap=used/max(pct) —— 有内存数据就能
        //   把「被系统杀（LMK/内存）或 native 崩溃」的二选一直接收窄：≥80% ⇒ 高度疑似堆 OOM
        //   （ExitOnOutOfMemoryError 无栈退出、落盘同败）；低 ⇒ 更可能 native/LMK。
        String memNote = memVerdict(last);
        AgentLog.warn("[临终遗言] 上一局死法定性=**突死**（心跳停止且无 SHUTDOWN 行）｜距今约 " + gapMin
                + " 分钟｜" + (memNote != null ? memNote
                : "被系统杀（LMK/内存）或 native 崩溃——查 logcat crash buffer / tombstone 二次区分")
                + "｜末行：" + last);
        return "突死（心跳停" + (memNote != null ? "｜" + memNote : "") + "）";
    }

    /**
     * 【修1108】从上一局末行心跳解析内存占用并给出死法收窄结论；无 mem= 字段（v19 之前的旧档）
     * 返回 null（维持旧口径）。
     */
    private static String memVerdict(String lastLine) {
        try {
            int i = lastLine.indexOf("mem=heap=");
            if (i < 0) {
                return null;
            }
            int a = lastLine.indexOf('(', i);
            int b = lastLine.indexOf("%)", a);
            if (a < 0 || b < 0) {
                return null;
            }
            int pct = Integer.parseInt(lastLine.substring(a + 1, b));
            if (pct >= 80) {
                return "末行内存=" + pct + "% ⇒ **高度疑似堆 OOM**"
                        + "（ExitOnOutOfMemoryError 无栈退出；心跳主/备落盘会同时失败）";
            }
            return "末行内存=" + pct + "%（不紧张）⇒ 更可能 native 崩溃/LMK（查 logcat/tombstone）";
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String uptime() {
        return ((TrustedClock.monoMillis() - START_MS) / 1000L) + "s";
    }

    /** 追加一行（每次独立 open/append/close —— 崩溃最多丢当前行，不丢历史）。
     *
     *  <p>【修484 · 车21】**写完回读校验**（本局教训：22:52 起因落盘**静默失败**，hb 169 秒一行不落，
     *  外部却看不出任何异常 —— 线程还活着、状态还是 TIMED_WAITING）。校验不过 ⇒ 写**第二落点**
     *  （应用私有 tmp 目录，必定可写）+ 计数 + AgentLog 首报。
     */
    private static synchronized void append(String line) {
        if (writeOnce(PATH, line)) {
            return;
        }
        long n = WRITE_FAILS.incrementAndGet();
        boolean ok2 = writeOnce(FALLBACK, line);
        if (n <= 3) {
            try {
                // 【修1108】带上失败原因：OOM/ENOSPC/EACCES 一眼可分（12-04 局两落点同败却无原因可查的教训）
                AgentLog.warn("[修484 落盘自证] 主落盘失败（第 " + n + " 次）⇒ 第二落点"
                        + (ok2 ? "已写：" : "也失败：") + FALLBACK
                        + "｜原因：" + LAST_WRITE_ERR);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 【修484】写一行到指定文件并**回读校验**（长度必须增长）；返回是否成功。 */
    private static boolean writeOnce(String path, String line) {
        try {
            File f = new File(path);
            long before = f.exists() ? f.length() : 0L;
            FileOutputStream out = new FileOutputStream(f, true);
            try {
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            return f.length() > before;
        } catch (Throwable t) {
            LAST_WRITE_ERR = describeErr(t);
            return false;
        }
    }
}