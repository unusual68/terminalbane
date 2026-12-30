package com.terminalbane.agent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修768】agent 侧边栏（sidecar）：把 agent 的内部计数落成**文件**，并接收 APK 的命令文件。
 *
 * <p>为什么用文件而不是 HTTP：agent 在 premain 阶段跑，起网络服务的风险远高于写文件；
 * 而且文件通道在"游戏没开"时也能读到上一次快照。
 *
 * <p>三个文件（都在 {@code /storage/emulated/0/FCL}）：
 * <ul>
 *   <li>{@code terminalbane-agent-state.json} —— 每 10 秒一次的状态快照（只写不读）；</li>
 *   <li>{@code terminalbane-agent-cmd.txt} —— APK 写命令；本类执行后写 {@code -ack.txt} 并删除命令文件；</li>
 *   <li>{@code terminalbane-alert.txt} —— 严重事件（transformer 被摘 / CFLH 无响应 / 能力丢失），60 秒去重。</li>
 * </ul>
 *
 * <p><b>实现纪律</b>：全部 try/catch；单个 daemon 线程；只读写文件，不碰类定义、不注册 transformer。
 */
public final class AgentSidecar {

    public static final String DIR = "/storage/emulated/0/FCL";
    public static final String STATE = DIR + "/terminalbane-agent-state.json";
    public static final String CMD = DIR + "/terminalbane-agent-cmd.txt";
    public static final String ACK = DIR + "/terminalbane-agent-cmd-ack.txt";
    public static final String ALERT = DIR + "/terminalbane-alert.txt";
    public static final String DISARM = DIR + "/terminalbane-disarm.txt";

    /**
     * 【修815】agent 侧协议版本：state.json 的字段增删改必须 +1。
     * APK 侧 {@code AgentHub.PROTO_EXPECT} 会校验，不一致时直接报出来，
     * 而不是像以前那样"字段读不到就静默当 0"。
     */
    public static final int PROTO = 1;

    private static final AtomicLong TICKS = new AtomicLong();
    private static volatile boolean started;
    private static volatile long lastStateMs;
    private static volatile long lastCmdMtime = -1L;
    private static volatile long lastMiss = -1L;
    private static volatile int stableRounds;
    private static volatile long lastAlertMs;
    private static volatile String lastAlert = "";

    /** 【P0-2】写盘失败计数与最近一次 ERROR 日志时间（只用于限频，不影响功能）。 */
    private static final AtomicLong IO_FAILS = new AtomicLong();
    private static volatile long lastIoLogMs;

    private AgentSidecar() {
    }

    /** 由 {@code AgentBoot.start} 在初始化完成后调用；重复调用安全。
     *  【修1024 P2-4】收包内：第三方不需要也不该能拉起 sidecar（写状态/告警线程）。 */
    static void start() {
        if (started) {
            return;
        }
        started = true;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(2500L);
                    } catch (Throwable ignored) {
                        /* 允许：启动延迟被打断也继续 */
                    }
                    while (true) {
                        try {
                            tick();
                        } catch (Throwable ignored) {
                            /* 允许：单次 tick 失败不能杀掉 sidecar */
                        }
                        try {
                            Thread.sleep(1000L);
                        } catch (Throwable t2) {
                            return;
                        }
                    }
                }
            }, "Tb-Sidecar");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修768 Sidecar] 已启动：状态 " + STATE + " ｜ 命令 " + CMD);
        } catch (Throwable t) {
            AgentLog.warn("[修768 Sidecar] 启动失败（不影响 agent 主流程）：" + t);
        }
    }

    static void tick() {
        long now = System.currentTimeMillis();
        TICKS.incrementAndGet();
        if (now - lastStateMs >= 10000L) {
            lastStateMs = now;
            writeState(now);
        }
        pollCommand();
        watchAlert(now);
        adaptProbe();
    }

    // ------------------------------------------------------------------ 状态

    static void writeState(long now) {
        StringBuilder sb = new StringBuilder(384);
        try {
            // 【修1050】审查 P2-10：`ok` 不再硬编码 true。
            //   旧实现无论 beats/selfTest/disarm 是什么，状态 JSON 永远是 `"ok":true`
            //   ⇒ 外部看板/自检永远"一切正常"，与"日志风平浪静、实际全废"是同一个病根。
            boolean disarmed = new File(DISARM).isFile();
            int trafo = safeInt(CoremodRegistry.count(), -1);
            boolean ok = !disarmed && trafo > 0 && JvmtiProbe.CFLH_DEAD.get() == 0L && !RtHealth.dead();
            StringBuilder why = new StringBuilder();
            if (disarmed) {
                why.append("disarmed;");
            }
            if (trafo <= 0) {
                why.append("no-transformer;");
            }
            if (JvmtiProbe.CFLH_DEAD.get() != 0L) {
                why.append("cflh-dead;");
            }
            // 【修1097】运行期改写判死：类加载期封印仍有效，但"运行期改写"这一层已废 ⇒ 不能报 ok
            if (RtHealth.dead()) {
                why.append("rt-dead;");
            }
            sb.append("{\"ok\":").append(ok)
                    .append(",\"okWhy\":\"").append(why.length() == 0 ? "ok" : why.toString()).append('"')
                    .append(",\"proto\":").append(PROTO).append(",\"ts\":").append(now);
            sb.append(",\"ticks\":").append(TICKS.get());
            sb.append(",\"beats\":").append(Heartbeat.beats);
            sb.append(",\"lastBeatMs\":").append(Heartbeat.lastBeatMs);
            sb.append(",\"selfTest\":").append(Heartbeat.lastSelfTest);
            sb.append(",\"selfMiss\":").append(Heartbeat.selfMiss.get());
            sb.append(",\"trafo\":").append(trafo);
            sb.append(",\"trafoLine\":\"").append(esc(safeStr(CoremodRegistry.summaryLine()))).append('"');
            sb.append(",\"jvmtiRounds\":").append(JvmtiProbe.ROUNDS.get());
            sb.append(",\"cflhDead\":").append(JvmtiProbe.CFLH_DEAD.get());
            // 【修1097】运行期改写通道是否判死（true = retransform/redefine 空转，只剩类加载期封印）
            sb.append(",\"rtDead\":").append(RtHealth.dead());
            sb.append(",\"rtNoop\":").append(RtHealth.noops());
            sb.append(",\"capLost\":").append(JvmtiProbe.CAP_LOST.get());
            sb.append(",\"neutered\":").append(JvmtiProbe.NEUTERED.get());
            sb.append(",\"cfgFixed\":").append(AntiPurge.CFG_FIXED.get());
            sb.append(",\"presenceMiss\":").append(AntiPurge.PRESENCE_MISS.get());
            sb.append(",\"disarmed\":").append(disarmed);
            // 【修1101 · 审查 P0-1】漂移交接：附加字段（不 bump PROTO —— 旧 APK 忽略未知字段即可）。
            //   N>0 表示有类"运行期漂移且回封未执行"，已交 mod 行为层优先收容/摘除。
            sb.append(",\"drift\":").append(DriftHandoff.count());
            sb.append(",\"driftLine\":\"").append(esc(DriftHandoff.brief())).append('"');
            // 【修1101 · 审查 P1-3/P1-8】手段可用性上屏：回边探针是否启用、启动静默门是否超时只读
            sb.append(",\"loopProbe\":").append(LoopWeaver.ENABLED);
            sb.append(",\"bootQuiet\":\"").append(esc(BootQuiet.status())).append('"');
            sb.append(",\"freezeLink\":\"").append(esc(FreezeLink.statusLine())).append('"');
            sb.append(",\"alert\":\"").append(esc(lastAlert)).append('"');
            sb.append('}');
            writeStateFiles(sb.toString());
        } catch (Throwable t) {
            try {
                writeStateFiles("{\"ok\":false,\"err\":\"" + esc(String.valueOf(t)) + "\",\"ts\":" + now + "}");
            } catch (Throwable ignored) {
                /* 允许：连错误都写不进去时静默（磁盘不可写） */
            }
        }
    }

    /**
     * 【修1024 P2-3】状态快照双写：
     * <ul>
     *   <li>**权威份** → {@code StateDir}（游戏私有目录，外部 App 写不到）；</li>
     *   <li>**兼容份** → 旧的公共路径（APK 只读那里），但带 {@code src=private} 与
     *       {@code mac=HMAC(权威 JSON)}：读方可用 {@code TBKey.macHex} 校验"公共份是否被改过"，
     *       从而区分"agent 报绿"与"有人伪造了公共文件"。</li>
     * </ul>
     */
    private static void writeStateFiles(String json) {
        // 【修1024 P2-3】公共份**保持原 schema**（APK AgentHub 的 PROTO_EXPECT=1 不变、不假绿）：
        //   1) 权威份写私有目录（外部 App 写不到），里面额外带 transformer 健康项；
        //   2) 公共份照旧写旧路径（展示兼容）；
        //   3) 另写一个 .mac 旁文件：HMAC(私有 JSON)，供 mod/排查工具校验公共份是否被伪造，
        //      不往 state JSON 里塞新字段（避免改 schema 触发 proto 不一致）。
        String privPath;
        try {
            privPath = StateDir.file("terminalbane-agent-state.json").getAbsolutePath();
        } catch (Throwable t) {
            privPath = STATE;
        }
        String priv = json;
        if (json != null && json.endsWith("}")) {
            priv = json.substring(0, json.length() - 1)
                    + ",\"healOk\":" + healOk()
                    + ",\"healNoEffect\":" + healNoEffect()
                    + ",\"missWindows\":" + missWindows()
                    + ",\"cflhDead\":" + JvmtiProbe.CFLH_DEAD.get()
                    + ",\"rtDead\":" + RtHealth.dead()
                    + ",\"selfMiss\":" + Heartbeat.selfMiss.get() + "}";
        }
        try {
            write(privPath, priv);
        } catch (Throwable t) {
            AgentLog.count("silent:sidecarState");
        }
        try {
            write(STATE, json);
        } catch (Throwable t) {
            AgentLog.count("silent:sidecarState");
        }
        try {
            String mac = TBKey.macHex(priv);
            write(STATE + ".mac", System.currentTimeMillis() + " " + mac + " " + privPath + "\n");
        } catch (Throwable t) {
            AgentLog.count("silent:sidecarState");
        }
    }

    /** 【修1024 A1】自愈自证计数（读 TBAgent 包内静态计数器；拿不到给 -1 不装绿）。 */
    private static long healOk() {
        try {
            return TBAgent.getHealOk();
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static long healNoEffect() {
        try {
            return TBAgent.getHealNoEffect();
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static long missWindows() {
        try {
            return TBAgent.getMissWindows();
        } catch (Throwable t) {
            return -1L;
        }
    }

    // ------------------------------------------------------------------ 命令

    static void pollCommand() {
        File f = new File(CMD);
        if (!f.isFile()) {
            return;
        }
        // 【修990】文件命令通道默认关：命令改走 mod 桥 /tb/agent-cmd（同 JVM 直调，带 token+签名）。
        //   文件落在 /sdcard，任何有写权限的 App 都能写 —— 关闭不是"少个功能"，是关掉一整条无鉴权写面。
        //   兼容：仍会读文件、写回执（refused），并把文件删掉，避免 APK 旧版反复看到"没回执"。
        AgentConfig cfg900 = TBAgent.liveCfg();
        if (cfg900 == null || !cfg900.cmdFileEnabled) {
            String raw = "";
            try {
                raw = readLine(f);
                write(ACK, System.currentTimeMillis() + " cmd=" + raw
                        + " => refused（文件通道已关闭；请升级 APK：命令走 /tb/agent-cmd）\n");
            } catch (Throwable ignored) {
                /* 允许：回执写不进去只影响可见性 */
            }
            try {
                f.delete();
            } catch (Throwable ignored) {
                /* 允许 */
            }
            if (FILE_CHANNEL_WARNED.compareAndSet(false, true)) {
                AgentLog.warn("[修990] 已忽略 /sdcard 命令文件（cmdFileEnabled=false）："
                        + "命令请走桥 /tb/agent-cmd（同 JVM，带 token+签名）｜被忽略的命令=" + raw);
            }
            return;
        }
        long m = f.lastModified();
        if (m == lastCmdMtime) {
            return;
        }
        lastCmdMtime = m;
        String cmd = "";
        try {
            cmd = readLine(f);
            // 【修1050】审查 P1-5：**文件通道不再执行高危命令**。
            //   cmd.txt 落在 /sdcard（公共可写、零鉴权），`disarm` 一行就能让所有打断类动作变成只记账。
            //   cmdFileEnabled 只是"允许文件通道存在"，不等于"允许它做任何事"。
            //   现在：只放行 `note:`（留言）与只读查询；disarm/rearm/set 一律拒绝并提示走带签名的桥。
            String low1050 = cmd == null ? "" : cmd.trim().toLowerCase(java.util.Locale.ROOT);
            if (low1050.startsWith("disarm") || low1050.startsWith("rearm") || low1050.startsWith("set ")) {
                write(ACK, System.currentTimeMillis() + " cmd=" + cmd
                        + " => refused（文件通道不允许高危命令 disarm/rearm/set；请走 /tb/agent-cmd 带签名通道）\n");
                AgentLog.warn("[修1050 命令面] 已拒绝文件通道的高危命令：" + cmd
                        + "（公共可写目录 + 零鉴权）");
                ActionLedger.record("cmdFileHighRisk", String.valueOf(cmd));
                return;
            }
            String result = exec(cmd);
            write(ACK, System.currentTimeMillis() + " cmd=" + cmd + " => " + result + "\n");
            AgentLog.info("[修768 Sidecar] 命令 " + cmd + " ⇒ " + result);
        } catch (Throwable t) {
            try {
                write(ACK, System.currentTimeMillis() + " cmd=" + cmd + " => ERROR " + t + "\n");
            } catch (Throwable ignored) {
                /* 允许：ack 写不进去只影响回执 */
            }
        } finally {
            try {
                f.delete();
            } catch (Throwable ignored) {
                /* 允许：删不掉下次会因 mtime 不同再执行一次（命令本身设计为幂等） */
            }
        }
    }

    /**
     * 【修990】给同 JVM 的 mod 桥用：命令入口（与文件通道共用一套解析）。
     *
     * <p>【修1024 P0-3】审查实证：本方法此前是 public 无校验直调 ⇒ 同 JVM 第三方（或本机 App 伪造
     * `/tb/agent-cmd`）可 `disarm` / `set safeMode=true` 一行降级。现在：
     * <ul>
     *   <li>**直接调用者必须是 {@code com.terminalbane.core.BaneBridge}**（其余抛 SecurityException + 台账）；</li>
     *   <li>{@code agentCmdSigRequired=true} 时拒绝未签名命令（灰度默认 false，mod 接线后可开）；
     *       签名入口见 {@link #applyCommandSigned}，nonce 由 {@link #cmdNonce()} 发；</li>
     *   <li>`set` 的安全键黑名单扩到 safeMode/interceptionTier/restoreClasses 等（见 {@link #guardedKey}）。</li>
     * </ul>
     */
    public static String applyCommand(String raw) {
        requireBridgeCaller("applyCommand");   // SecurityException 必须上抛，不许被 catch 成 "ERROR"
        AgentConfig cfg900 = TBAgent.liveCfg();
        if (cfg900 != null && cfg900.agentCmdSigRequired) {
            try {
                ActionLedger.record("agentCmdRejected", "未签名命令被拒（agentCmdSigRequired=true）");
            } catch (Throwable t) {
                AgentLog.count("silent:cmdSig");
            }
            return "拒绝（REFUSED）：未签名命令（agentCmdSigRequired=true；请用 applyCommandSigned + nonce）";
        }
        AgentCmdSig.warnUnsignedOnce(raw);   // 灰度期只告警一次 + 记账
        return execGuarded(raw);
    }

    /** 【修1024 P0-3】发一次性 nonce（只有 mod 桥可调；配合 {@link #applyCommandSigned}）。 */
    public static String cmdNonce() {
        requireBridgeCaller("cmdNonce");
        return AgentCmdSig.issueNonce();
    }

    /**
     * 【修1024 P0-3】验签命令入口：sig = HMAC("agentcmd|nonce|命令原文")（HMAC 用 TBKey 进程内随机密钥）。
     * <p>契约（需 mod 侧配合）：mod 先 `cmdNonce()` → 本地算 sig → 调本方法。nonce 单次消费、60s 过期。
     */
    public static String applyCommandSigned(String raw, String nonce, String sig) {
        requireBridgeCaller("applyCommandSigned");
        if (!AgentCmdSig.verify(raw, nonce, sig)) {
            try {
                ActionLedger.record("agentCmdSigBad", String.valueOf(raw));
            } catch (Throwable t) {
                AgentLog.count("silent:cmdSig");
            }
            return "拒绝（REFUSED）：命令签名无效/重放";
        }
        return execGuarded(raw);
    }

    /** 【修1024 P0-3】调用者硬闸：只认 mod 桥；失败抛 SecurityException 并记账（文件通道已默认关，不受影响）。 */
    private static void requireBridgeCaller(String what) {
        try {
            OursOnly.requireDirectCaller("AgentSidecar." + what, "com.terminalbane.core.BaneBridge");
        } catch (SecurityException se) {
            try {
                ActionLedger.record("agentCmdCallerRejected", what);
                AgentLog.warn("[修1024 命令面] 拒绝越权命令入口：" + what + "（非 mod 桥直调）");
            } catch (Throwable t) {
                AgentLog.count("silent:cmdSig");
            }
            throw se;
        }
    }

    /** 内部统一执行（已过调用者/签名校验的那条路）。 */
    private static String execGuarded(String raw) {
        try {
            String r = exec(raw);
            AgentLog.info("[修990 桥命令] " + (raw == null ? "" : raw.trim()) + " ⇒ " + r);
            return r;
        } catch (Throwable t) {
            return "ERROR " + t;
        }
    }

    /** 【修990】文件通道首见告警（只报一次）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean FILE_CHANNEL_WARNED =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 支持的命令：disarm / rearm / note:&lt;文本&gt; / set key=value。 */
    static String exec(String raw) {
        String cmd = raw == null ? "" : raw.trim();
        if (cmd.length() == 0) {
            return "empty";
        }
        String low = cmd.toLowerCase();
        if ("disarm".equals(low)) {
            write(DISARM, "nointerrupt\n");
            return "ok（已写入 nointerrupt：打断类动作只记账不动手）";
        }
        if ("rearm".equals(low)) {
            File f = new File(DISARM);
            boolean ok = !f.isFile() || f.delete();
            return ok ? "ok（已恢复）" : "warn（删除失败）";
        }
        if (low.startsWith("set ")) {
            // 【修781】运行中改配置：agent 自己写文件不会被 antiPurge 当成"外部改写"写回。
            // 只改已存在的键（拼错的键会静默忽略，这里明确拒绝），改完提示需要重启。
            String kv = cmd.substring(4).trim();
            int eq = kv.indexOf('=');
            if (eq <= 0) {
                return "用法：set key=value";
            }
            String key = kv.substring(0, eq).trim();
            String val = kv.substring(eq + 1).trim();
            // 【P0-2 2026-11-24】安全键拒绝：cmd.txt 落在公共存储、**零鉴权**（AGT-01/X2），
            //   而 `set enabled=false` = 持久 kill switch、`set manualEditTrust=true` = 把配置闸关回去。
            //   名单不另维护：直接复用 AgentConfig.GUARD_BOOL_KEYS / GUARD_LIST_KEYS（两者都含
            //   enabled / manualEditTrust），免得"名单漂移"再开一个静默洞。
            String guarded = guardedKey(key);
            if (guarded != null) {
                AgentLog.warn("[P0-2 Sidecar] 拒绝 set " + key + "（" + guarded + "，cmd 通道无鉴权）");
                return "拒绝（REFUSED）：" + key + " 属于" + guarded
                        + "，cmd 通道无鉴权，不能远程改；请用带令牌的配置面板 / 游戏内 GUI";
            }
            return writeProp(key, val);
        }
        if (low.startsWith("note:")) {
            AgentLog.info("[修768 Sidecar] APK 留言：" + cmd.substring(5).trim());
            return "ok";
        }
        return "unknown（支持 disarm / rearm / note:<文本>）";
    }

    /**
     * 【P0-2】判定一个配置键是不是「安全键」（总闸 / 守卫位 / 守卫名单）。
     *
     * <p>返回命中类别（用于拒绝文案），不是安全键时返回 {@code null}。
     * 名单**只**来自 {@link AgentConfig#GUARD_BOOL_KEYS} / {@link AgentConfig#GUARD_LIST_KEYS}，
     * 外加显式的 {@code enabled} / {@code manualEditTrust}：这两个是"关掉整个 agent"与
     * "关掉配置回滚"的总闸，写死在代码里，就算将来有人把它们从名单里删掉，这里仍然拒绝。
     */
    /** 【修1024 P0-3】`set` 通道额外安全键：不在 GUARD_* 名单里但一行就能静默降级/改通道的键。 */
    private static final String[] SECURITY_EXTRA = {
            "safeMode", "safeModeRepair", "interceptionTier", "restoreClasses", "counterLevel",
            "neutralizeEnemyTransformers", "pipelineReorder", "callFixOff", "onlyDrillScope",
            "autoWrapGuard", "cmdFileEnabled", "trustPublicFlags", "agentCmdSigRequired",
            "securityFloor", "tierAlignWithMod", "heartbeatIntervalMs", "heartbeatQuickMs",
            "logMaxLines", "logFile", "modsDir", "readyFlagFile", "dumpDir", "selfAttach"
    };

    static String guardedKey(String key) {
        if (key == null || key.length() == 0) {
            return null;
        }
        String k = key.trim();
        if ("enabled".equals(k) || "manualEditTrust".equals(k)) {
            return "总闸/信任位";
        }
        for (int i = 0; i < SECURITY_EXTRA.length; i++) {
            if (SECURITY_EXTRA[i].equals(k)) {
                return "修1024 安全键";
            }
        }
        for (int i = 0; i < AgentConfig.GUARD_BOOL_KEYS.length; i++) {
            if (AgentConfig.GUARD_BOOL_KEYS[i].equals(k)) {
                return "守卫布尔键";
            }
        }
        for (int i = 0; i < AgentConfig.GUARD_LIST_KEYS.length; i++) {
            if (AgentConfig.GUARD_LIST_KEYS[i].equals(k)) {
                return "守卫名单键";
            }
        }
        return null;
    }

    /** 改 properties 里已存在的一个键（保留注释与其他行）。 */
    static String writeProp(String key, String value) {
        String path = DIR + "/terminalbane-agent.properties";
        java.io.File f = new java.io.File(path);
        if (!f.isFile()) {
            return "没有 " + path;
        }
        // 【修1050】审查 P1-6：**换行/回车注入**。
        //   旧实现把 value 原样拼进 `key=value` 行，写 `set x=1\nsafeMode=true` 就能凭空写出第二行，
        //   而 guardedKey 只看 `=` 前第一个键 ⇒ 绕过安全键黑名单（safeMode/antiPurge 随便写）。
        //   现在：键名白名单字符集 + 值里禁止 CR/LF；写后重算签名（否则下次启动会被判成篡改）。
        if (key == null || key.length() == 0 || key.length() > 96) {
            return "拒绝：键名非法";
        }
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '.' || ch == '_' || ch == '-';
            if (!ok) {
                return "拒绝：键名含非法字符 '" + ch + "'";
            }
        }
        if (value == null) {
            value = "";
        }
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            return "拒绝：值里含换行（防换行注入绕过安全键黑名单）";
        }
        if (value.length() > 4096) {
            return "拒绝：值过长";
        }
        java.util.List<String> lines = new java.util.ArrayList<String>();
        java.io.BufferedReader r = null;
        boolean hit = false;
        try {
            r = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(f), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (!hit && !t.startsWith("#") && t.startsWith(key + "=")) {
                    lines.add(key + "=" + value);
                    hit = true;
                } else {
                    lines.add(line);
                }
            }
        } catch (Throwable t) {
            return "读失败：" + t;
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
        if (!hit) {
            return "键不存在：" + key + "（只允许改已有键，避免拼错静默无效）";
        }
        java.io.FileOutputStream os = null;
        try {
            os = new java.io.FileOutputStream(f);
            java.io.OutputStreamWriter w = new java.io.OutputStreamWriter(os, "UTF-8");
            for (String line : lines) {
                w.write(line);
                w.write("\n");
            }
            w.flush();
            // 【修1050】合法写通道 ⇒ 重签名 + 告知 AntiPurge 这是自己写的（否则会被当成外部篡改写回旧副本）
            try {
                ConfigSig.sign(path);
                AntiPurge.noteSelfWrite();
            } catch (Throwable ignored) {
                AgentLog.count("silent:configSig");
            }
            AgentLog.info("[修781 Sidecar] 已改配置 " + key + "=" + value + "（重启游戏生效）");
            return "ok（已写入 " + key + "=" + value + "，重启游戏生效）";
        } catch (Throwable t) {
            return "写失败：" + t;
        } finally {
            try {
                if (os != null) {
                    os.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
    }

    // ------------------------------------------------------------------ 告警

    static void watchAlert(long now) {
        String reason = null;
        try {
            long miss = Heartbeat.selfMiss.get();
            if (miss >= 5L) {
                reason = "transformer 疑似被摘（selfMiss=" + miss + "）";
            } else if (JvmtiProbe.CFLH_DEAD.get() > 0L) {
                reason = "CFLH 通道无响应 " + JvmtiProbe.CFLH_DEAD.get() + " 次";
            } else if (JvmtiProbe.CAP_LOST.get() > 0L) {
                reason = "JVMTI 能力丢失 " + JvmtiProbe.CAP_LOST.get() + " 次";
            }
        } catch (Throwable ignored) {
            return;
        }
        if (reason == null) {
            return;
        }
        if (reason.equals(lastAlert) && now - lastAlertMs < 60000L) {
            return;
        }
        lastAlert = reason;
        lastAlertMs = now;
        try {
            write(ALERT, "{\"ts\":" + now + ",\"reason\":\"" + esc(reason) + "\"}\n");
            AgentLog.warn("[修768 Sidecar] 已写告警：" + reason);
        } catch (Throwable ignored) {
            /* 允许：告警写不进去时日志里仍有 warn */
        }
    }

    /**
     * 【修774】探针频率自适应：selfMiss 在涨 ⇒ 调短到 20s（尽快发现被摘）；
     * 连续 3 次不变 ⇒ 恢复 60s。避免"卡的时候还在频繁 retransform"。
     */
    static void adaptProbe() {
        try {
            long miss = Heartbeat.selfMiss.get();
            if (lastMiss < 0) {
                lastMiss = miss;
                return;
            }
            if (miss != lastMiss) {
                lastMiss = miss;
                stableRounds = 0;
                JvmtiProbe.adapt(20000L);
                AgentLog.warn("[修774 自适应] selfMiss 变化 ⇒ 探针间隔 20s");
                return;
            }
            if (stableRounds < 3) {
                if (++stableRounds >= 3) {
                    JvmtiProbe.adapt(60000L);
                    AgentLog.info("[修774 自适应] 稳定 3 轮 ⇒ 探针间隔恢复 60s");
                }
            }
        } catch (Throwable ignored) {
            /* 允许：自适应失败只影响频率，不影响功能 */
        }
    }

    // ------------------------------------------------------------------ 工具

    static int safeInt(int v, int def) {
        return v;
    }

    static String safeStr(String s) {
        return s == null ? "" : s;
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(' ');
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    /**
     * 【P0-2 2026-11-24】原子写 + 写失败可见。
     *
     * <p>旧实现直接 {@code new FileOutputStream(f)} 覆盖，异常全吞 ⇒
     * ① 读到半个 JSON（写到一半被杀/磁盘满）；② 把 state.json 换成目录/只读挂载后，
     * 面板**永久**读到"最后一次健康快照"，alert 同死、日志一个字都没有（AGT-02 / X2）。
     *
     * <p>现在：先写 {@code <path>.tmp} 再 rename（同目录内 rename 原子 ⇒ 读方只会看到旧整份或新整份）；
     * 写/rename 失败交给 {@link #writeFailed}：删旧快照、落 {@code .iofail} 标记、限频记 ERROR。
     */
    static void write(String path, String text) {
        File tmp = new File(path + ".tmp");
        FileOutputStream os = null;
        boolean ok = false;
        try {
            os = new FileOutputStream(tmp);
            os.write(text.getBytes("UTF-8"));
            os.flush();
            try {
                os.getFD().sync();
            } catch (Throwable ignored) {
                /* 允许：部分文件系统不支持 fsync，仍靠 rename 的原子性 */
            }
            os.close();
            os = null;
            ok = tmp.renameTo(new File(path));
            if (!ok) {
                throw new java.io.IOException("rename 失败：" + path + ".tmp → " + path);
            }
        } catch (Throwable t) {
            writeFailed(path, t);
        } finally {
            try {
                if (os != null) {
                    os.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
            if (!ok) {
                try {
                    if (tmp.isFile()) {
                        tmp.delete();
                    }
                } catch (Throwable ignored) {
                    /* 允许：残留 .tmp 不影响读方（读方只认正式路径） */
                }
            }
        }
    }

    /**
     * 【P0-2】写失败的三件外显动作；单独成方法，方便静态回归锁住"不许再静默"。
     * <ol>
     *   <li>删掉旧文件 —— 旧内容是**上一次**的快照，不是当前事实；留着它就是"永久健康快照"。</li>
     *   <li>写 {@code <path>.iofail} 标记，内容带时间与异常，APK / 人都能一眼看到通道坏了。</li>
     *   <li>{@link AgentLog#error} 限频（首次立即 + 之后 60s 一条）：state 每 10s 一次，不限频会刷爆日志。</li>
     * </ol>
     */
    static void writeFailed(String path, Throwable t) {
        long now = System.currentTimeMillis();
        // ① 删旧文件。但 DISARM 是"已生效的状态标记"、ACK 是回执：
        //   删掉等于把已经生效的 disarm 撤销 / 让 APK 只看到"没回执"而不是"写失败" ⇒ 这两类跳过。
        if (!isStickyState(path)) {
            try {
                File old = new File(path);
                if (old.isFile()) {
                    old.delete();
                }
            } catch (Throwable ignored) {
                /* 允许：删不掉时只能靠 .iofail 与日志 */
            }
        }
        // ② 落 .iofail 标记。
        try {
            FileOutputStream os = new FileOutputStream(path + ".iofail");
            try {
                os.write(("{\"ts\":" + now + ",\"path\":\"" + esc(path) + "\",\"err\":\""
                        + esc(String.valueOf(t)) + "\"}\n").getBytes("UTF-8"));
                os.flush();
            } finally {
                os.close();
            }
        } catch (Throwable ignored) {
            /* 允许：标记也写不进去时只剩日志 */
        }
        // ③ 日志限频。
        long fails = IO_FAILS.incrementAndGet();
        if (fails == 1L || now - lastIoLogMs >= 60000L) {
            lastIoLogMs = now;
            AgentLog.error("[P0-2 Sidecar] 写盘失败（累计 " + fails + " 次）：" + path + " ｜ " + t, t);
        }
    }

    /** DISARM / ACK 写失败时**不能**删旧文件：它们是已生效的状态与回执，不是快照。 */
    static boolean isStickyState(String path) {
        return DISARM.equals(path) || ACK.equals(path);
    }

    static String readLine(File f) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line = r.readLine();
            return line == null ? "" : line;
        } catch (Throwable t) {
            return "";
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
    }
}
