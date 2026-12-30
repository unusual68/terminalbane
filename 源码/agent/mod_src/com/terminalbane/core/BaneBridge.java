package com.terminalbane.core;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.server.MinecraftServer;

/**
 * 【APK 控制台 · 桥】127.0.0.1 HTTP 服务，把 APK 的按钮变成游戏内动作。
 *
 * <p><b>为什么绑 loopback</b>：APK 与 MC 在同一台手机上，127.0.0.1 够用，不需要暴露到局域网；
 * 这对"单机 / 私服研究台"的定位是必要边界。
 *
 * <p><b>为什么用命令分发而不是直接调内部 API</b>：内部动作有 {@code CallerGuard} 域校验
 * （实测：外部直接调 {@code Exterminate.execute} 会被拒），而现有 {@code /tbk …} 命令
 * 已经是合法的动作入口；桥只负责"把命令排进主线程队列"。
 *
 * <p>失效可见：jdk.httpserver 模块缺失 / 端口占用 / token 为空，都会写日志并在
 * {@code state} 里给出 {@code bridgeError}，不做静默降级。
 */
public final class BaneBridge {

    /** 配置文件（与 agent 的 properties 分开放，互不影响）。 */
    public static final String CONF_PATH = "/storage/emulated/0/FCL/terminalbane-bridge.properties";
    /**
     * token 的**旧/兼容**路径（共享存储）。
     * <p>【审查修复 P1-5】实际写入见 {@link #tokenFile()}：优先 StateDir 私有目录；
     * 只有 {@link BaneConfig#bridgeTokenLegacyMirror} 打开时才额外镜像到本路径。
     */
    public static final String TOKEN_PATH = "/storage/emulated/0/FCL/terminalbane-bridge.token";
    /** 动作台账（只读尾部给 APK 看）。 */
    public static final String LEDGER_PATH = "/storage/emulated/0/FCL/terminalbane-actions.log";

    private static final AtomicLong REQUESTS = new AtomicLong();
    private static final AtomicLong DENIED = new AtomicLong();
    /** 【修990】签名被拒 / 未签名告警计数。 */
    private static final AtomicLong SIG_DENIED = new AtomicLong();
    private static final AtomicLong SIG_WARN = new AtomicLong();
    private static volatile long lastSigWarnMs = 0L;
    private static final AtomicLong EXECUTED = new AtomicLong();
    private static final ConcurrentLinkedQueue<String> QUEUE = new ConcurrentLinkedQueue<String>();
    /**
     * 【审查修复 P1-5】队列上限。
     * <p>旧实现无界：一次刷 10 万条 exec 就能把堆吃满（每条都合法白名单命令，鉴权拦不住）。
     * 满则拒绝，并明确回 429，让调用方知道"没排上"而不是"排上了但永远不执行"。
     */
    private static final int QUEUE_MAX = 256;
    private static final long[] RATE = new long[]{BaneBridgeCore.RATE_PER_SEC, 0L};

    private static volatile HttpServer server;
    private static volatile ExecutorService executor;
    private static volatile MinecraftServer mcServer;
    private static volatile String error = "";
    private static volatile String token = "";
    private static volatile int port = BaneBridgeCore.PORT_DEFAULT;
    private static volatile boolean attempted;

    private BaneBridge() {
    }

    // ------------------------------------------------------------------ 生命周期

    /**
     * 【修757】幂等启动入口：由 {@code TerminalBaneMod} 构造器调用。
     *
     * <p><b>为什么不放 commonSetup</b>（2026-11-24 实机日志定因）：`commonSetup` 用
     * {@code GuardBus.on(FMLCommonSetupEvent…)} 注册，而 GuardBus 把它挂到了
     * {@code MinecraftForge.EVENT_BUS}（游戏总线）；FML 生命周期事件在 **mod 总线**上，
     * 所以那个方法**从来没执行过**（同一局日志里 `已装载` 有、`已就位/虚空出生平台` 全为 0）。
     * 桥要可靠起来，只能挂在**确定执行**的位置：mod 构造器。
     */
    public static void startIfNeeded() {
        if (attempted) {
            return;
        }
        attempted = true;
        start();
    }

    /** 由构造器/commonSetup 调用；重复调用是安全的。 */
    public static void start() {
        if (server != null) {
            return;
        }
        try {
            loadConf();
            if (token.length() == 0) {
                error = "token 为空 ⇒ 拒绝启动";
                log("拒绝启动：" + error);
                return;
            }
            Class.forName("com.sun.net.httpserver.HttpServer"); // 显式探测模块是否存在
            HttpServer s = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            s.createContext("/tb/", new Handler());
            executor = Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "TerminalBane-Bridge");
                    t.setDaemon(true);
                    return t;
                }
            });
            s.setExecutor(executor);
            s.start();
            server = s;
            error = "";
            // 【修1083】提示改为双路径：私有目录（APK 读不到，仅状态自持）+ 外部存储镜像（APK 实际读这条）。
            //   12-02 局实证：只提示私有路径时用户/APK 都不知道去哪找 token，连接失败无从排查。
            log("已启动：http://127.0.0.1:" + port + "/tb/ ｜ token 私有=" + tokenFile().getAbsolutePath()
                    + (BaneConfig.bridgeTokenLegacyMirror
                            ? " ｜ APK 读镜像=" + TOKEN_PATH + "（bridgeTokenLegacyMirror=true）"
                            : " ｜ ⚠ 镜像未开（bridgeTokenLegacyMirror=false）⇒ APK 读不到 token，会连不上"));
        } catch (Throwable t) {
            error = String.valueOf(t);
            log("启动失败：" + t + " ⇒ 桥不可用（命令队列仍会保留，进游戏后由 tick 执行）");
        }
    }

    public static void stop() {
        try {
            if (server != null) {
                server.stop(0);
            }
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，单步失败不得影响主流程 */
        }
        server = null;
        try {
            if (executor != null) {
                executor.shutdownNow();
            }
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，单步失败不得影响主流程 */
        }
        executor = null;
    }

    /** 服务端启动/停止时由事件回调设置。 */
    public static void setServer(MinecraftServer s) {
        mcServer = s;
    }

    public static void clearServer() {
        mcServer = null;
    }

    /** 每 tick 由 {@code GuardTicker.tick} 调用：主线程执行队列里的命令。 */
    public static void drain(Object serverArg) {
        MinecraftServer srv = (serverArg instanceof MinecraftServer)
                ? (MinecraftServer) serverArg : mcServer;
        if (srv == null) {
            return;
        }
        // 【修759】顺带采一次 tick 计数（强类型，SRG 下也能用）。
        try {
            BaneMetrics.noteTick(srv.getTickCount());
        } catch (Throwable ignored) {
            /* 允许：指标采样失败不影响命令队列 */
        }
        int budget = 4;
        while (budget-- > 0) {
            String cmd = QUEUE.poll();
            if (cmd == null) {
                return;
            }
            try {
                if (applyMode(cmd)) {
                    EXECUTED.incrementAndGet();
                    continue;
                }
                runCommand(srv, cmd);
                EXECUTED.incrementAndGet();
            } catch (Throwable t) {
                log("执行失败：" + cmd + " ⇒ " + t);
            }
        }
    }

    // ------------------------------------------------------------------ 命令

    /** {@code mode N} → 改档位；返回 true 表示已处理。 */
    static boolean applyMode(String cmd) {
        int m = BaneBridgeCore.modeOf(cmd);
        if (m < 0) {
            return false;
        }
        if (!BaneBridgeCore.modeValid(m)) {
            log("档位越界：mode " + m + "（允许 0..2）");
            return true;
        }
        try {
            java.lang.reflect.Field f = BaneConfig.class.getField("counterLevel");
            f.setInt(null, m);
            BaneConfig.save();
            log("档位切换：counterLevel=" + m);
        } catch (Throwable t) {
            log("档位切换失败：" + t);
        }
        return true;
    }

    /**
     * 执行一条服务端命令。
     *
     * <p>【修776】★这里原来用反射按 Mojang 名找 `getCommands` / `createCommandSourceStack`，
     * 但 Forge 运行期方法名是 **SRG**（`m_129892_` 之类）⇒ 反射永远找不到 ⇒ 每条命令都
     * 打印「getCommands 不可用，命令丢弃」，表现就是"点了悬浮窗按钮没效果"。
     * 现在改成**强类型调用**：编译期解析、reobf 时自动映射到 SRG。
     */
    static void runCommand(MinecraftServer srv, String command) throws Exception {
        if (srv == null) {
            log("服务端未就绪，命令丢弃：" + command);
            return;
        }
        // 【修791】★必须以**玩家**为执行源★：
        //   用 createCommandSourceStack()（服务端控制台）执行时，`@s` 解析不到实体
        //   ⇒ `clear @s` / `effect give @s …` 这类命令**静默失败**；
        //   而 `time set day` / `weather clear` 不依赖实体且会广播 ⇒ 玩家只看得到这两条的成功文字。
        //   现在用第一个在线玩家的 source（withPermission(4) 保留 tbk 所需的 op 权限），
        //   命令反馈也会直接进玩家聊天栏。
        net.minecraft.server.level.ServerPlayer viewer = firstPlayer(srv);
        net.minecraft.commands.CommandSourceStack src = viewer != null
                ? viewer.createCommandSourceStack().withPermission(4)
                : srv.createCommandSourceStack();
        long t0 = System.nanoTime();
        int result = srv.getCommands().performPrefixedCommand(src, command);
        com.terminalbane.core.GuardProfiler.record("bridge.command", System.nanoTime() - t0);
        log("已执行：" + command + " 结果=" + result
                + (viewer != null ? "（以玩家 " + viewer.getGameProfile().getName() + " 身份）" : "（控制台身份）"));
        // 【修792】静默命令的可观测性：`/clear` 成功、且 `tbk` 的 sendSuccess 都只发给执行源，
        //   玩家常常"点了没反应"。这里对**返回 0** 的命令补一条明确回执，成功且非静默的就不打扰。
        if (viewer != null && result <= 0) {
            try {
                viewer.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "§e[TB] " + command + " 返回 0 —— 可能没有目标/没生效（看上一行命令反馈）"));
            } catch (Throwable ignored) {
                /* 允许：回执失败不影响命令本身 */
            }
        }
    }

    /** 第一个在线玩家（命令执行源；没有则退回控制台）。 */
    private static net.minecraft.server.level.ServerPlayer firstPlayer(MinecraftServer srv) {
        try {
            java.util.List<net.minecraft.server.level.ServerPlayer> list = srv.getPlayerList().getPlayers();
            return list == null || list.isEmpty() ? null : list.get(0);
        } catch (Throwable t) {
            return null;
        }
    }

    // 【修1081】原 call()/find() 两个反射助手已无调用点（H6/H8 均改强类型），一并删除。

    /** 【修1226】靶场：生成/清除靶子（主线程执行实体操作）。 */
    private static String dummy(String action) {
        final String act = action == null ? "spawn" : action;
        return onMain(() -> dummy0(act));
    }

    private static String dummy0(String act) {
        try {
            net.minecraft.server.MinecraftServer srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv == null) {
                return "{\"ok\":false,\"err\":\"no-server\"}";
            }
            net.minecraft.server.level.ServerPlayer player = firstPlayer(srv);
            if (player == null) {
                return "{\"ok\":false,\"err\":\"no-player\"}";
            }
            net.minecraft.server.level.ServerLevel level = player.serverLevel();
            if ("clear".equals(act)) {
                int n = 0;
                java.util.List<net.minecraft.world.entity.Entity> dummies =
                        new java.util.ArrayList<net.minecraft.world.entity.Entity>();
                for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                    if (e instanceof com.terminalbane.entity.TestDummy) {
                        dummies.add(e);
                    }
                }
                for (net.minecraft.world.entity.Entity e : dummies) {
                    e.discard();
                    n++;
                }
                return "{\"ok\":true,\"action\":\"clear\",\"removed\":" + n + "}";
            }
            // spawn：在玩家面前 2 格生成
            com.terminalbane.entity.TestDummy d = new com.terminalbane.entity.TestDummy(
                    com.terminalbane.TerminalBaneMod.TEST_DUMMY.get(), level);
            net.minecraft.world.phys.Vec3 pos = player.getEyePosition();
            net.minecraft.world.phys.Vec3 look = player.getLookAngle();
            d.setPos(pos.x + look.x * 2.0D, player.getY(), pos.z + look.z * 2.0D);
            d.setYRot(player.getYRot());
            level.addFreshEntity(d);
            return "{\"ok\":true,\"action\":\"spawn\",\"uuid\":\"" + d.getUUID() + "\",\"pos\":\""
                    + (int) d.getX() + "," + (int) d.getY() + "," + (int) d.getZ() + "\"}";
        } catch (Throwable t) {
            SilentWatch.note("BaneBridge.dummy", t);
            return "{\"ok\":false,\"err\":\"exception\"}";
        }
    }

    /**
     * 【P0-2】core 包顶层类名清单：同时支持“classes 目录”（开发构建）与“安装后的 jar”
     * （旧实现只认 {@code file:} 协议的目录资源，装进 FCL 的 mods 后恒为空 ⇒ /tbk diag 永远 0 条）。
     */
    private static java.util.List<String> coreClassNames() {
        java.util.List<String> names = new java.util.ArrayList<String>();
        final String prefix = "com/terminalbane/core/";
        try {
            java.net.URL loc = com.terminalbane.core.BaneBridge.class.getProtectionDomain()
                    .getCodeSource() == null ? null
                    : com.terminalbane.core.BaneBridge.class.getProtectionDomain()
                            .getCodeSource().getLocation();
            // 【20261223-3】ModLauncher 下 loc 是 union:/…%23N!/（不是 file:）⇒ 统一解析真实 jar
            java.io.File srcUnion = loc == null ? null : JarPaths.fileOf(loc);
            if (srcUnion != null) {
                java.io.File src = srcUnion;
                if (src.isFile()) {
                    try (java.util.jar.JarFile jf = new java.util.jar.JarFile(src)) {
                        java.util.Enumeration<java.util.jar.JarEntry> en = jf.entries();
                        while (en.hasMoreElements()) {
                            String n = en.nextElement().getName();
                            if (!n.startsWith(prefix) || !n.endsWith(".class")) continue;
                            String rest = n.substring(prefix.length());
                            if (rest.indexOf('/') >= 0 || rest.indexOf('$') >= 0) continue;
                            names.add(rest.substring(0, rest.length() - 6));
                        }
                    }
                } else if (src.isDirectory()) {
                    java.io.File[] fs = new java.io.File(src, "com/terminalbane/core").listFiles();
                    if (fs != null) {
                        for (java.io.File f : fs) {
                            String n = f.getName();
                            if (n.endsWith(".class") && n.indexOf('$') < 0) {
                                names.add(n.substring(0, n.length() - 6));
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneBridge.coreClassNames", t);
        }
        if (names.isEmpty()) {
            // 兜底：类加载器资源（jar:file:/...!/com/terminalbane/core 或 file: 目录）
            try {
                java.net.URL root = com.terminalbane.core.BaneBridge.class.getClassLoader()
                        .getResource("com/terminalbane/core");
                if (root != null) {
                    String u = root.toString();
                    if (u.startsWith("jar:") && u.contains("!/")) {
                        String jarPath = u.substring("jar:".length(), u.indexOf("!/"));
                        if (jarPath.startsWith("file:")) {
                            java.io.File jf = new java.io.File(new java.net.URI(jarPath));
                            try (java.util.jar.JarFile jar = new java.util.jar.JarFile(jf)) {
                                java.util.Enumeration<java.util.jar.JarEntry> en = jar.entries();
                                while (en.hasMoreElements()) {
                                    String n = en.nextElement().getName();
                                    if (!n.startsWith(prefix) || !n.endsWith(".class")) continue;
                                    String rest = n.substring(prefix.length());
                                    if (rest.indexOf('/') >= 0 || rest.indexOf('$') >= 0) continue;
                                    names.add(rest.substring(0, rest.length() - 6));
                                }
                            }
                        }
                    } else if ("file".equals(root.getProtocol())) {
                        java.io.File[] fs = new java.io.File(root.toURI()).listFiles();
                        if (fs != null) {
                            for (java.io.File f : fs) {
                                String n = f.getName();
                                if (n.endsWith(".class") && n.indexOf('$') < 0) {
                                    names.add(n.substring(0, n.length() - 6));
                                }
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("BaneBridge.coreClassNames2", t);
            }
        }
        java.util.Collections.sort(names);
        return names;
    }

    /**
     * 【修1222】一键诊断：反射收集 core 包所有 {@code public static String line()} 的汇总行。
     * 自动发现，避免手写清单漏项；每个最多取 512 字符，总数上限 200 条，防止响应过大。
     */
    private static String diagJson() {
        java.util.List<String> lines = new java.util.ArrayList<String>();
        try {
            String pkg = "com.terminalbane.core";
            java.util.List<String> names = coreClassNames();
            for (String simple : names) {
                if (lines.size() >= 200) break;
                String cn = pkg + "." + simple;
                try {
                    Class<?> c = Class.forName(cn, false,
                            com.terminalbane.core.BaneBridge.class.getClassLoader());
                    java.lang.reflect.Method m = c.getMethod("line");
                    if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                    Object v = m.invoke(null);
                    if (v instanceof String && ((String) v).length() > 0) {
                        String s = (String) v;
                        lines.add(simple + " | "
                                + (s.length() > 512 ? s.substring(0, 512) : s));
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个类取不到就跳过 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneBridge.diagJson", t);
        }
        StringBuilder sb = new StringBuilder(8192);
        sb.append("{\"ok\":true,\"lines\":[");
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(BaneBridgeCore.jsonEscape(lines.get(i))).append('"');
        }
        return sb.append("]}").toString();
    }

    /** 【修1221】对抗态势 JSON（只读，无验签要求）。 */
    private static String warfareJson() {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\"ok\":true")
          .append(",\"stackTamper\":").append(com.terminalbane.core.WarfareAudit.stackTamperCount())
          .append(",\"disarm\":").append(com.terminalbane.core.WarfareAudit.disarmCount())
          .append(",\"packets\":").append(com.terminalbane.core.WarfareAudit.packetCount())
          .append(",\"entityTable\":").append(com.terminalbane.core.EntityTableFields.count())
          .append(",\"events\":").append(com.terminalbane.core.WarfareAudit.snapshotJson())
          .append('}');
        return sb.toString();
    }

    // ------------------------------------------------------------------ HTTP

    private static final class Handler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) {
            try {
                REQUESTS.incrementAndGet();
                String path = ex.getRequestURI().getPath();
                String query = ex.getRequestURI().getRawQuery();
                BaneBridgeCore.Route r = BaneBridgeCore.route(path, query);

                if (r.kind == BaneBridgeCore.Kind.PING) {
                    send(ex, 200, "pong");
                    return;
                }
                // 【修1027 · P2-4】限频前置：先计数再鉴权 —— 旧顺序下错 token 请求不占额度，
                //   本机任意进程可无限打单线程 executor 把 APK 的正常轮询饿死（11-27 P2-9 残留）。
                synchronized (RATE) {
                    if (!BaneBridgeCore.rateOk(System.currentTimeMillis(), RATE)) {
                        send(ex, 429, "{\"ok\":false,\"err\":\"rate\"}");
                        return;
                    }
                }
                if (!BaneBridgeCore.tokenOk(token, ex.getRequestHeaders().getFirst("X-TB-Token"))) {
                    DENIED.incrementAndGet();
                    send(ex, 403, "{\"ok\":false,\"err\":\"token\"}");
                    return;
                }
                // 【修990】写面签名：agent-cmd 一律强制；其余写面按 bridgeSigEnforce（默认 warn，兼容旧 APK）
                boolean writeKind = r.kind == BaneBridgeCore.Kind.AGENT_CMD
                        || r.kind == BaneBridgeCore.Kind.EXEC
                        || r.kind == BaneBridgeCore.Kind.TOGGLE
                        || r.kind == BaneBridgeCore.Kind.TUNE
                        || r.kind == BaneBridgeCore.Kind.TUNE_PRESET
                        || r.kind == BaneBridgeCore.Kind.TUNE_BULK
                        || r.kind == BaneBridgeCore.Kind.MIXIN
                        || r.kind == BaneBridgeCore.Kind.UI_SET
                        || r.kind == BaneBridgeCore.Kind.ESCALATE
                        || r.kind == BaneBridgeCore.Kind.REAP
                        || r.kind == BaneBridgeCore.Kind.DUMMY;
                // 【修1027 · P2-4】写路由只收 POST（COMPAT 写的就是 POST；旧实现 GET 也执行写，
                //   与契约不符且扩大 CSRF/误触发面）；非 POST 一律 405，且不读 body。
                if (writeKind && !"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                    send(ex, 405, "{\"ok\":false,\"err\":\"method\"}");
                    return;
                }
                // 【修990】POST 体只读一次：签名要覆盖原始体，后面 EXEC / AGENT_CMD 复用同一份
                String reqBody = "";
                try {
                    if ("POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        String body = readBody(ex);
                        if (body == null) {
                            // 【修1027 · P2-4】>8KB body 直接 413：旧实现截断后仍按截断内容验签/入队
                            send(ex, 413, "{\"ok\":false,\"err\":\"body-too-large\"}");
                            return;
                        }
                        reqBody = body;
                    }
                } catch (Throwable ignored) {
                    /* 允许：读不到按空体处理（签名校验会失配 ⇒ 写面被拒） */
                }
                if (writeKind) {
                    String tsSig = ex.getRequestHeaders().getFirst("X-TB-Ts");
                    String hexSig = ex.getRequestHeaders().getFirst("X-TB-Sig");
                    // 【修1217】rawQuery 参与请求签名，堵住 30s 窗口内改 query 参数重放
                    boolean signed = BaneBridgeCore.sigOk(ex.getRequestMethod(), path, query, reqBody,
                            tsSig, hexSig, System.currentTimeMillis());
                    if (!signed) {
                        // 【审查修复 P1-5】EXEC 是 OP 级命令，必须无条件验签（不再受 warn 开关影响）。
                        if (r.kind == BaneBridgeCore.Kind.AGENT_CMD
                                || r.kind == BaneBridgeCore.Kind.EXEC
                                || r.kind == BaneBridgeCore.Kind.TUNE
                                || r.kind == BaneBridgeCore.Kind.TUNE_PRESET
                                || r.kind == BaneBridgeCore.Kind.TUNE_BULK
                                || BaneConfig.bridgeSigEnforce) {
                            SIG_DENIED.incrementAndGet();
                            send(ex, 403, "{\"ok\":false,\"err\":\"sig\"}");
                            return;
                        }
                        SIG_WARN.incrementAndGet();
                        warnUnsignedOnce(path);
                    }
                }
                switch (r.kind) {
                    case STATE:
                        send(ex, 200, stateJson());
                        return;
                    case LEDGER:
                        send(ex, 200, ledgerTail(parseInt(r.arg, 50)));
                        return;
                    case TOGGLE:
                        send(ex, 200, toggle(r.arg, queryParam(query, "value")));
                        return;
                    case TUNE:
                        send(ex, 200, tune(r.arg, queryParam(query, "value")));
                        return;
                    case DUMMY:
                        send(ex, 200, dummy(r.arg));
                        return;
                    case WARFARE:
                        send(ex, 200, warfareJson());
                        return;
                    case DIAG:
                        send(ex, 200, diagJson());
                        return;
                    case TUNE_SCHEMA:
                        send(ex, 200, BaneBridgeCore.tuneSchema(BaneConfig.class));
                        return;
                    case TUNE_PRESET:
                        send(ex, 200, applyPreset(r.arg));
                        return;
                    case TUNE_BULK:
                        send(ex, 200, tuneBulk(reqBody));
                        return;
                    case SCHEMA:
                        send(ex, 200, BaneSchema.render(BaneConfig.class));
                        return;
                    case ESCALATE: {
                        // 【修819】总闸：level=observe|defend|counter|purge|auto
                        String lv = r.arg == null ? "" : r.arg.trim();
                        if (lv.isEmpty() || "null".equals(lv)) {
                            lv = queryParam(query, "level");
                        }
                        com.terminalbane.core.EscalationLevel parsed =
                                com.terminalbane.core.EscalationLevel.parse(lv);
                        String now = com.terminalbane.core.EscalationLevel.pin(parsed);
                        send(ex, 200, "{\"ok\":true,\"level\":\""
                                + BaneBridgeCore.jsonEscape(now) + "\",\"proof\":\""
                                + BaneBridgeCore.jsonEscape(com.terminalbane.core.CapabilityProof.line())
                                + "\"}");
                        return;
                    }
                    case EVENTS:
                        // 【修814】增量事件流：APK 带 since=<序号> 来问，只回新增
                        send(ex, 200, com.terminalbane.core.EventStream.sinceJson(
                                parseLong(r.arg, 0L)));
                        return;
                    case REAP: {
                        // 清理能力：listener（事件总线）/ object（方块实体）；插件清场已移除
                        String arg = r.arg == null ? "" : r.arg;
                        String on;
                        String what;
                        int bar = arg.indexOf('|');
                        if (bar >= 0) {
                            on = arg.substring(0, bar);
                            what = arg.substring(bar + 1);
                        } else {
                            on = queryParam(query, "on");
                            what = queryParam(query, "what");
                        }
                        if (on == null || on.isEmpty() || "null".equals(on)) {
                            on = queryParam(query, "on");
                        }
                        if (what == null || what.isEmpty() || "null".equals(what)) {
                            what = queryParam(query, "what");
                        }
                        boolean enable = "1".equals(on) || "true".equalsIgnoreCase(on);
                        boolean disable = "0".equals(on) || "false".equalsIgnoreCase(on);
                        int n = 0;
                        String state;
                        if ("plugin".equals(what)) {
                            send(ex, 200, "{\"ok\":false,\"reaped\":0,\"state\":\"插件清场已移除\"}");
                            return;
                        } else if ("object".equals(what)) {
                            if (enable) {
                                com.terminalbane.core.ObjectPurge.enabled = true;
                            }
                            if (disable) {
                                com.terminalbane.core.ObjectPurge.enabled = false;
                            }
                            state = com.terminalbane.core.ObjectPurge.line();
                        } else {
                            if (enable) {
                                com.terminalbane.core.ListenerReaper.enabled = true;
                            }
                            if (disable) {
                                com.terminalbane.core.ListenerReaper.enabled = false;
                            }
                            n = com.terminalbane.core.ListenerReaper.reap();
                            state = com.terminalbane.core.ListenerReaper.line();
                        }
                        send(ex, 200, "{\"ok\":true,\"reaped\":" + n
                                + ",\"state\":\"" + BaneBridgeCore.jsonEscape(state) + "\"}");
                        return;
                    }
                    case AGENT_CMD: {
                        // 【修990】同 JVM 命令面：mod 与 agent 在同一进程，直接调 agent 的入口，
                        //   不再让任何人往 /sdcard 写命令文件（那条通道零鉴权）。
                        send(ex, 200, agentCommand(reqBody));
                        return;
                    }
                    case MIXINS:
                        send(ex, 200, mixinsJson());
                        return;
                    case MIXIN:
                        send(ex, 200, setMixin(r.arg, queryParam(query, "on")));
                        return;
                    case SUSPECTS:
                        send(ex, 200, suspectsJson(parseInt(r.arg, 50)));
                        return;
                    case METRICS:
                        send(ex, 200, metricsJson());
                        return;
                    case FORENSICS:
                        send(ex, 200, BaneForensics.pack("apk").toJson());
                        return;
                    case UI:
                        send(ex, 200, uiJson(r.arg));
                        return;
                    case UI_SET: {
                        // 【修952】★关闭 HTTP 的 GUI 写面★：ui/set 能按 page/item 操作整张 GUI，
                        //   包括 defenseEnabled/holderWard*（BanePages.java:311-342）。token 在共享存储，
                        //   等于同机任意 App 都能一键关防御；写面收敛前先只读。
                        log("拒绝 /tb/ui/set（GUI 写面已关闭；配置请用游戏内 K 界面）");
                        send(ex, 403, "{\"ok\":false,\"err\":\"ui-set-disabled\"}");
                        return;
                    }
                    case COMBAT:
                        send(ex, 200, combatJson());
                        return;
                    case RADAR:
                        send(ex, 200, BaneRadar.json());
                        return;
                    case EXEC: {
                        // 【修990】复用已读体（签名覆盖的就是这一份）
                        String body = reqBody;
                        String cmd = BaneBridgeCore.expand(body);
                        if (BaneBridgeCore.modeOf(body) >= 0) {
                            cmd = "mode " + BaneBridgeCore.modeOf(body);
                        }
                        if (cmd == null || cmd.length() == 0) {
                            send(ex, 400, "{\"ok\":false,\"err\":\"empty\"}");
                            return;
                        }
                        // 【修830·P0-1】白名单：命令源固定 withPermission(4)，不设闸等于把 op 交给
                        // 任何读得到 token 的本地 App（token 在共享存储）。默认拒绝，见 BaneBridgeCore。
                        if (!BaneBridgeCore.execAllowed(cmd)) {
                            log("拒绝 exec（不在白名单）：" + cmd);
                            send(ex, 403, "{\"ok\":false,\"err\":\"exec-denied\",\"cmd\":\""
                                    + BaneBridgeCore.jsonEscape(cmd) + "\"}");
                            return;
                        }
                        if (QUEUE.size() >= QUEUE_MAX) {
                            log("拒绝 exec（队列已满 " + QUEUE_MAX + "）：" + cmd);
                            send(ex, 429, "{\"ok\":false,\"err\":\"queue-full\",\"queue\":" + QUEUE.size() + "}");
                            return;
                        }
                        QUEUE.add(cmd);
                        send(ex, 200, "{\"ok\":true,\"queued\":\"" + BaneBridgeCore.jsonEscape(cmd)
                                + "\",\"queue\":" + QUEUE.size() + "}");
                        return;
                    }
                    default:
                        send(ex, 404, "{\"ok\":false,\"err\":\"route\"}");
                }
            } catch (Throwable t) {
                try {
                    send(ex, 500, "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}");
                } catch (Throwable ignored) {
                    /* 允许：桥是旁路功能，单步失败不得影响主流程 */
                }
            } finally {
                try {
                    ex.close();
                } catch (Throwable ignored) {
                    /* 允许：桥是旁路功能，单步失败不得影响主流程 */
                }
            }
        }
    }

    private static String queryParam(String query, String key) {
        return BaneBridgeCore.param(query, key);
    }

    private static String toggle(final String key, final String value) {
        // 【修1081-A1】带 value 判定：增强方向（panic 止血）放行，削弱方向仍按原拒绝链。
        if (!BaneBridgeCore.toggleAllowedDynamic(BaneConfig.class, key, value)) {
            return "{\"ok\":false,\"err\":\"key-not-allowed\"}";
        }
        // 【修990】改字段 + save 必须在主线程：HTTP 线程调 save() 会被 CallerGuard 拒（旧版还回 ok:true）。
        return onMain(() -> toggle0(key, value));
    }

    /**
     * 【修1201】我方受控调节：白名单 + 值校验后复用 {@link #toggle0} 写入。
     *
     * <p>写入链路与 {@code /tb/toggle} 完全一致（反射写字段 → ConfigWriteMark → CONFIG_EPOCH++ →
     * {@code BaneConfig.save()}）；而 save() 内部会 {@code DefenseSeal.refresh()}，所以防御键
     * （damageMode/shieldPoints/goldenNoDeath/...）改完**当帧生效**，无需重启或重进世界。
     */
    private static String tune(final String key, final String value) {
        if (!BaneBridgeCore.tuneAllowed(BaneConfig.class, key)) {
            return "{\"ok\":false,\"err\":\"tune-not-allowed\"}";
        }
        String bad = BaneBridgeCore.tuneValueOk(BaneConfig.class, key, value);
        if (bad != null) {
            return "{\"ok\":false,\"err\":\"value\",\"detail\":\""
                    + BaneBridgeCore.jsonEscape(bad) + "\"}";
        }
        return onMain(() -> toggle0(key, value));
    }

    /**
     * 【修1211】应用攻击模式预设：一组键**一次原子写入 + 一次落盘**。
     *
     * <p>为什么不做成 APK 循环调 /tb/tune：那样 12 个键要 12 次 HTTP、12 次 save，中途断连就
     * 只写了一半，出现"横扫开了但连锁没开"的中间态。这里在同一个主线程任务里写完再存。
     *
     * <p>取值同样过 {@link BaneBridgeCore#tuneValueOk} 的硬边界；越界键记入 failed，不影响其余键。
     */
    private static String applyPreset(final String name) {
        final String spec = BaneBridgeCore.presetSpec(name);
        if (spec == null) {
            return "{\"ok\":false,\"err\":\"unknown-preset\"}";
        }
        final String[] p = spec.split("\\|", 5);
        if (p.length < 5) {
            return "{\"ok\":false,\"err\":\"bad-preset\"}";
        }
        final java.util.List<String[]> kv = new java.util.ArrayList<String[]>();
        for (String one : p[4].split(";")) {
            int eq = one.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            kv.add(new String[]{one.substring(0, eq).trim(), one.substring(eq + 1).trim()});
        }
        return onMain(() -> applyBatch(kv, "preset", p[1], p[0]));
    }

    /**
     * 【修1212】批量写：一次请求写多键，**写完全部再落一次盘**。
     *
     * <p>为什么不用 APK 循环调 {@code /tb/tune}：配置方案有 200 项，逐项发请求既慢又
     * 会在中途断连时留下"改了一半"的残缺配置。这里整包一次校验、一次 save，
     * 失败项单独记账，不牵连其余键。
     *
     * <p>参数走 POST body（{@code k=v&k=v}，URL 编码）。验签与 {@code /tb/tune} 同口径：
     * 【修1219 更正】请求签名现在是 METHOD\npath\nrawQuery\nbody\nts（query 参与签名，
     * 见 BaneBridgeCore.signWithQuery）；响应签名仍走旧规范、不含 query。
     */
    private static String tuneBulk(String body) {
        if (body == null || body.trim().length() == 0) {
            return "{\"ok\":false,\"err\":\"empty-body\"}";
        }
        java.util.List<String[]> kv = new java.util.ArrayList<String[]>();
        for (String one : body.split("&")) {
            int eq = one.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            try {
                String k = java.net.URLDecoder.decode(one.substring(0, eq), "UTF-8");
                String v = java.net.URLDecoder.decode(one.substring(eq + 1), "UTF-8");
                if (k.length() > 0) {
                    kv.add(new String[]{k, v});
                }
            } catch (Throwable ignored) {
                /* 允许：单条编码坏掉只跳过这一条 */
            }
        }
        if (kv.isEmpty()) {
            return "{\"ok\":false,\"err\":\"no-pairs\"}";
        }
        return onMain(() -> applyBatch(kv, "bulk", null, null));
    }

    /**
     * 【修1217】预设 / 批量写的**原子提交**：全量预校验 → 逐键写并记录旧值 →
     * 任何一步失败或 save 失败就回滚已写键，绝不落盘"改了一半"的配置。
     */
    private static String applyBatch(java.util.List<String[]> kv, String kind,
                                     String presetName, String group) {
        // ① 全量预校验：一键不合法 ⇒ 整包拒绝，一个字段都不动
        StringBuilder bad = new StringBuilder();
        for (String[] pair : kv) {
            if (!batchKeyValid(pair[0], pair[1])) {
                bad.append(pair[0]).append(',');
            }
        }
        if (bad.length() > 0) {
            return "{\"ok\":false,\"err\":\"invalid-batch\",\"failed\":\""
                    + BaneBridgeCore.jsonEscape(bad.toString()) + "\"}";
        }
        // ② 逐键写，记下旧值以便回滚
        java.util.List<String[]> undo = new java.util.ArrayList<String[]>();
        // 【20261224】模式键的派生写（swordHealthOnly/swordAttackMode 会同步 leftClickMode 等）超出单键 undo，
        //   这里在批量前快照三键，回滚后精确恢复，避免“回滚了布尔但模式还留在改血”。
        final String oldModeLcm = BaneConfig.leftClickMode == null ? "EXECUTE" : BaneConfig.leftClickMode.name();
        final int oldModeAttack = BaneConfig.swordAttackMode;
        final boolean oldModeHealthOnly = BaneConfig.swordHealthOnly;
        boolean modeTouched = false;
        for (String[] pair : kv) {
            if ("leftClickMode".equals(pair[0]) || "swordAttackMode".equals(pair[0])
                    || "swordHealthOnly".equals(pair[0])) {
                modeTouched = true;
            }
        }
        for (String[] pair : kv) {
            String k = pair[0];
            String v = pair[1];
            try {
                String old = fieldNow(k);
                writeField(k, v);
                undo.add(new String[]{k, old});
            } catch (Throwable t) {
                rollbackFields(undo);
                restoreModeSnapshot(modeTouched, oldModeLcm, oldModeAttack, oldModeHealthOnly);
                return "{\"ok\":false,\"err\":\"write-failed\",\"failed\":\""
                        + BaneBridgeCore.jsonEscape(k) + "\"}";
            }
        }
        BaneConfig.CONFIG_EPOCH++;
        // ③ 一次落盘；失败也回滚（运行期与磁盘保持一致）
        boolean saved = BaneConfig.save();
        if (!saved) {
            rollbackFields(undo);
            restoreModeSnapshot(modeTouched, oldModeLcm, oldModeAttack, oldModeHealthOnly);
            BaneConfig.CONFIG_EPOCH++;
            return "{\"ok\":false,\"err\":\"save-rejected\"}";
        }
        if ("preset".equals(kind) && "F".equals(group)) {
            BaneBridgeCore.LAST_PRESET = presetName;
        }
        StringBuilder ok = new StringBuilder("{\"ok\":true,\"applied\":").append(undo.size())
                .append(",\"skipped\":0,\"saved\":true");
        if ("preset".equals(kind)) {
            ok.append(",\"preset\":\"").append(BaneBridgeCore.jsonEscape(presetName))
                    .append("\",\"group\":\"").append(BaneBridgeCore.jsonEscape(group)).append('"');
        }
        return ok.append('}').toString();
    }

    /** 【20261224】批量回滚后恢复三键模式快照（仅当批次碰过模式键）。 */
    private static void restoreModeSnapshot(boolean touched, String oldLcm, int oldAttack, boolean oldHealthOnly) {
        if (!touched) {
            return;
        }
        try {
            BaneConfig.LeftClickMode m = BaneConfig.LeftClickMode.parse(oldLcm);
            BaneConfig.leftClickMode = m == null ? BaneConfig.LeftClickMode.EXECUTE : m;
            BaneConfig.swordAttackMode = oldAttack;
            BaneConfig.swordHealthOnly = oldHealthOnly;
        } catch (Throwable ignored) {
            /* 允许：回滚快照失败不抛回请求处理 */
        }
    }

    /** 批量写单键校验：枚举 leftClickMode 单独放行，其余走 tune 白名单 + 硬值域。 */
    private static boolean batchKeyValid(String k, String v) {
        if (k == null) {
            return false;
        }
        if ("leftClickMode".equals(k)) {
            // 【20261224】兼容旧桥 action：HEALTH_ONLY / HEALTH_PIN 仍接受，写入时统一规范成 HEALTH_CHANGE。
            return BaneConfig.LeftClickMode.parse(v) != null;
        }
        return BaneBridgeCore.tuneAllowed(BaneConfig.class, k)
                && BaneBridgeCore.tuneValueOk(BaneConfig.class, k, v) == null;
    }

    /** 读字段当前值（字符串口径），用于回滚。 */
    private static String fieldNow(String key) throws Exception {
        Object o = BaneConfig.class.getField(key).get(null);
        return o == null ? "" : String.valueOf(o);
    }

    /** 逆序回滚已写字段；回滚失败只计数，不把异常抛回调用方。 */
    private static void rollbackFields(java.util.List<String[]> undo) {
        for (int i = undo.size() - 1; i >= 0; i--) {
            try {
                writeField(undo.get(i)[0], undo.get(i)[1]);
            } catch (Throwable t) {
                SilentWatch.note("BaneBridge.rollback:" + undo.get(i)[0], t);
            }
        }
        BaneConfig.CONFIG_EPOCH++;
    }

    /** 【修1211】按字段真实类型写值（预设批量写入用；不在这里 save）。 */
    private static void writeField(String key, String value) throws Exception {
        java.lang.reflect.Field f = BaneConfig.class.getField(key);
        Class<?> t = f.getType();
        if (t == boolean.class) {
            f.setBoolean(null, "true".equalsIgnoreCase(value) || "1".equals(value)
                    || "on".equalsIgnoreCase(value));
        } else if (t == int.class) {
            f.setInt(null, parseInt(value, f.getInt(null)));
        } else if (t == long.class) {
            f.setLong(null, (long) parseInt(value, (int) f.getLong(null)));
        } else if (t == double.class) {
            f.setDouble(null, parseDouble(value, f.getDouble(null)));
        } else if (t == float.class) {
            f.setFloat(null, (float) parseDouble(value, f.getFloat(null)));
        } else if (t == String.class) {
            f.set(null, value == null ? "" : value);
        } else if (t.isEnum()) {
            // 【修1212】配置方案要能恢复 leftClickMode 这类枚举（不在 TUNE_SPEC 的数值表里）
            if (t == BaneConfig.LeftClickMode.class) {
                // 【20261224】旧桥值 HEALTH_ONLY/HEALTH_PIN 归一成 HEALTH_CHANGE。
                BaneConfig.LeftClickMode parsed = BaneConfig.LeftClickMode.parse(value);
                if (parsed == null) {
                    throw new IllegalArgumentException("mode");
                }
                // 同步兼容键 swordAttackMode/swordHealthOnly，避免下次 sync 反向覆盖。
                BaneConfig.setLeftClickMode(parsed);
            } else {
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object ev = Enum.valueOf((Class<? extends Enum>) t,
                        value == null ? "" : value.trim().toUpperCase(java.util.Locale.ROOT));
                f.set(null, ev);
            }
        } else {
            throw new IllegalArgumentException("type");
        }
        // 【20261224】旧桥批写兼容：写 swordAttackMode=1/2 或 swordHealthOnly=true/false 时同步 leftClickMode 与兼容键；
        //   写 leftClickMode=HEALTH_ONLY/HEALTH_PIN（旧名）已在上面归一成 HEALTH_CHANGE。
        if ("leftClickMode".equals(key) || "swordAttackMode".equals(key) || "swordHealthOnly".equals(key)) {
            String actual = "leftClickMode".equals(key) ? String.valueOf(BaneConfig.leftClickMode)
                    : "swordAttackMode".equals(key) ? String.valueOf(BaneConfig.swordAttackMode)
                    : String.valueOf(BaneConfig.swordHealthOnly);
            BaneConfig.normalizeModeKeyWrite(key, actual);
            com.terminalbane.core.ConfigWriteMark.note("leftClickMode");
            com.terminalbane.core.ConfigWriteMark.note("swordAttackMode");
            com.terminalbane.core.ConfigWriteMark.note("swordHealthOnly");
        }
        com.terminalbane.core.ConfigWriteMark.note(key);
    }

    private static String toggle0(String key, String value) {
        try {
            java.lang.reflect.Field f = BaneConfig.class.getField(key);
            Class<?> t = f.getType();
            if (t == boolean.class) {
                // 【修953】value 缺省/""/flip ⇒ 取反。APK 旧版恒发 true，"切"永远关不掉。
                boolean cur = f.getBoolean(null);
                boolean next = (value == null || value.length() == 0
                        || "flip".equalsIgnoreCase(value)) ? !cur
                        : ("true".equalsIgnoreCase(value) || "1".equals(value));
                f.setBoolean(null, next);
                // 【20261224】旧 APK 通过 /tb toggle 拨 swordHealthOnly：开关同时同步 leftClickMode/swordAttackMode。
                if ("swordHealthOnly".equals(key)) {
                    BaneConfig.normalizeModeKeyWrite(key, Boolean.toString(next));
                }
            } else if (t == int.class) {
                int nextInt = parseInt(value, f.getInt(null));
                f.setInt(null, nextInt);
                if ("swordAttackMode".equals(key)) {
                    BaneConfig.normalizeModeKeyWrite(key, Integer.toString(nextInt));
                }
            } else if (t == String.class) {
                f.set(null, value == null ? "" : value);
            } else if (t == long.class) {
                f.setLong(null, (long) parseInt(value, (int) f.getLong(null)));
            } else if (t == double.class) {
                f.setDouble(null, parseDouble(value, f.getDouble(null)));
            } else if (t == float.class) {
                f.setFloat(null, (float) parseDouble(value, f.getFloat(null)));
            } else {
                return "{\"ok\":false,\"err\":\"type\"}";
            }
            if ("swordHealthOnly".equals(key) || "swordAttackMode".equals(key)) {
                com.terminalbane.core.ConfigWriteMark.note("leftClickMode");
                com.terminalbane.core.ConfigWriteMark.note("swordAttackMode");
                com.terminalbane.core.ConfigWriteMark.note("swordHealthOnly");
            }
            // 【修1090】自写标记：字段哨兵/字段隔离据此区分"用户改的"和"对手改的"，
            //   不会再把你刚拨的开关当成外部篡改回写掉。
            com.terminalbane.core.ConfigWriteMark.note(key);
            BaneConfig.CONFIG_EPOCH++; // 【审查P2-1】发布屏障：渲染侧读一次本字段即看到上面所有写入
            boolean saved = BaneConfig.save();
            if (!saved) {
                return "{\"ok\":false,\"err\":\"save-rejected\",\"key\":\"" + BaneBridgeCore.jsonEscape(key) + "\"}";
            }
            return "{\"ok\":true,\"key\":\"" + BaneBridgeCore.jsonEscape(key)
                    + "\",\"now\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(f.get(null)))
                    + "\",\"saved\":true}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    private static String stateJson() {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"ok\":true");
        sb.append(",\"proto\":").append(BaneBridgeCore.PROTO);
        sb.append(",\"bridge\":").append(server != null);
        sb.append(",\"bridgeError\":\"").append(BaneBridgeCore.jsonEscape(error)).append('"');
        sb.append(",\"port\":").append(port);
        sb.append(",\"requests\":").append(REQUESTS.get());
        sb.append(",\"denied\":").append(DENIED.get());
        // 【修990】控制面自证 + 三件指纹（APK 顶部据此标红）
        sb.append(",\"sigEnforced\":").append(BaneConfig.bridgeSigEnforce);
        sb.append(",\"sigDenied\":").append(SIG_DENIED.get());
        sb.append(",\"sigWarn\":").append(SIG_WARN.get());
        sb.append(",\"queueDrop\":").append(com.terminalbane.core.BaneCore.queueDrop());   // 【修995】
        sb.append(",\"modHash\":\"").append(hashOnce(true)).append('"');
        sb.append(",\"agentHash\":\"").append(hashOnce(false)).append('"');
        sb.append(",\"executed\":").append(EXECUTED.get());
        sb.append(",\"queue\":").append(QUEUE.size());
        sb.append(",\"counterLevel\":").append(BaneConfig.counterLevel);
        sb.append(",\"safeMode\":").append(DefenseSeal.safeMode()); // 【修698】走封条，不直读字段
        sb.append(",\"server\":").append(mcServer != null);
        // 【修1081-H8】旧版按 Mojmap 名反射 getPlayerCount/getTickCount，SRG 运行期必败且被吞
        //   ⇒ APK 状态页"玩家/tick"永远不显示。改强类型直接调用（reobf 自动换名）。
        try {
            sb.append(",\"players\":").append(mcServer.getPlayerCount());
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，单步失败不得影响主流程 */
        }
        try {
            sb.append(",\"tick\":").append(mcServer.getTickCount());
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，单步失败不得影响主流程 */
        }
        // 【修1081-M1】以下 12 个字段原先因缩进错位整体挂在"tick instanceof Integer"分支里，
        //   mcServer 未就绪时 APK 会拿到缺字段的 state。现在无条件输出。
        sb.append(",\"escalation\":\"").append(com.terminalbane.core.EscalationLevel.describe()).append('"');
        sb.append(",\"ghosts\":\"").append(com.terminalbane.core.HiddenEntityScanner.line().replace("\"", "")).append('"');
        sb.append(",\"reaper\":\"").append(com.terminalbane.core.ListenerReaper.line().replace("\"", "")).append('"');
        sb.append(",\"objectPurge\":\"").append(com.terminalbane.core.ObjectPurge.line().replace("\"", "")).append('"');
        sb.append(",\"tickStall\":\"").append(com.terminalbane.core.TickAttributor.line().replace("\"", "")).append('"');
        sb.append(",\"native\":\"").append(com.terminalbane.core.NativeWatcher.line().replace("\"", "")).append('"');
        sb.append(",\"eventSeq\":").append(com.terminalbane.core.EventStream.seq());
        sb.append(",\"eventLine\":\"").append(com.terminalbane.core.EventStream.line().replace("\"", "")).append('"');
        sb.append(",\"agentNotice\":\"").append(com.terminalbane.core.AgentNoticeReader.line().replace("\"", "")).append('"');
        sb.append(",\"proof\":\"").append(com.terminalbane.core.CapabilityProof.line().replace("\"", "")).append('"');
        sb.append(",\"guards\":").append(com.terminalbane.core.GuardProfiler.topJson(5));
        // 【修1086】守护健康面板：一行式摘要（APK 首页直接显示）。
        //   组成：结算独占 / 处决队列 / 语义摘除 / 引用校验 / 物品身份。
        sb.append(",\"health\":\"").append(BaneBridgeCore.jsonEscape(
                com.terminalbane.core.SettlementTakeover.summary() + "｜"
                        + com.terminalbane.core.ExecutionQueue.summary() + "｜"
                        + com.terminalbane.core.SemanticKill.summary() + "｜"
                        + com.terminalbane.core.TerminalReplay.summary() + "｜"
                        + com.terminalbane.core.SlotPinpoint.summary() + "｜"
                        + com.terminalbane.core.ItemIdentityMark.summary() + "｜"
                        + com.terminalbane.core.SpoofContext.summary() + "｜"
                        + com.terminalbane.core.EntityPressure.summary() + "｜"
                        + "被打字段:" + com.terminalbane.core.StaticFieldSentinel.top(5))).append('"');
        sb.append('}');
        return sb.toString();
    }

    /** 注入点清单 + 当前关闭项（mixinGateOff 支持子串，所以按"包含"判）。 */
    private static String mixinsJson() {
        String off = "";
        try {
            off = DefenseSeal.mixinGateOff();
        } catch (Throwable ignored) {
            /* 允许：封条读不到就当空清单（宁可显示全开） */
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"ok\":true,\"count\":").append(MixinIds.IDS.length)
                .append(",\"off\":\"").append(BaneBridgeCore.jsonEscape(off))
                .append("\",\"items\":[");
        for (int i = 0; i < MixinIds.IDS.length; i++) {
            String id = MixinIds.IDS[i];
            boolean isOff = off != null && off.length() > 0 && off.contains(id);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"id\":\"").append(BaneBridgeCore.jsonEscape(id))
                    .append("\",\"off\":").append(isOff).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    /** 单个注入点开/关：只改 mixinGateOff（不影响其他键）。 */
    private static String setMixin(final String id, final String onParam) {
        if (!BaneBridgeCore.mixinIdKnown(id)) {
            return "{\"ok\":false,\"err\":\"unknown-id\"}";
        }
        // 【修990】同 toggle：改字段 + save 必须回主线程，否则 CallerGuard 拒写而接口仍回 ok。
        return onMain(() -> setMixin0(id, onParam));
    }

    private static String setMixin0(String id, String onParam) {
        boolean on = BaneBridgeCore.parseOn(onParam, true);
        // 【修952】只允许"重新打开"：token 在共享存储，不能让同机 App 通过 HTTP 关掉防御 mixin。
        if (!on) {
            log("拒绝关闭 mixin（桥只允许 re-enable）：" + id);
            return "{\"ok\":false,\"err\":\"mixin-off-denied\"}";
        }
        try {
            String cur = DefenseSeal.mixinGateOff(); // 【修698】走封条，不直读字段
            String next = BaneBridgeCore.updateOffList(cur, id, !on);
            BaneConfig.mixinGateOff = next;
            if (!BaneConfig.save()) {
                return "{\"ok\":false,\"err\":\"save-rejected\",\"id\":\"" + BaneBridgeCore.jsonEscape(id) + "\"}";
            }
            log("注入点 " + id + " ⇒ " + (on ? "开" : "关") + "（mixinGateOff=" + next + "）");
            return "{\"ok\":true,\"id\":\"" + BaneBridgeCore.jsonEscape(id)
                    + "\",\"on\":" + on + ",\"offList\":\""
                    + BaneBridgeCore.jsonEscape(next) + "\"}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    /** 嫌疑板：反射调 client 侧（common 类不直接引 client 类）。 */
    private static String suspectsJson(int n) {
        int want = Math.max(1, Math.min(200, n));
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"ok\":true,\"items\":[");
        try {
            Class<?> c = Class.forName("com.terminalbane.client.SuspectsBoard");
            Object list = c.getMethod("latest", int.class).invoke(null, Integer.valueOf(want));
            if (list instanceof java.util.List) {
                java.util.List<?> l = (java.util.List<?>) list;
                boolean first = true;
                for (Object e : l) {
                    if (e == null) {
                        continue;
                    }
                    if (!first) {
                        sb.append(',');
                    }
                    first = false;
                    sb.append("{\"source\":\"").append(BaneBridgeCore.jsonEscape(str(e, "source")))
                            .append("\",\"root\":\"").append(BaneBridgeCore.jsonEscape(str(e, "slashRoot")))
                            .append("\",\"detail\":\"").append(BaneBridgeCore.jsonEscape(str(e, "detail")))
                            .append("\"}");
                }
            }
        } catch (Throwable t) {
            sb.append("],\"err\":\"").append(BaneBridgeCore.jsonEscape(String.valueOf(t))).append("\"}");
            return sb.toString();
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String str(Object o, String field) {
        try {
            java.lang.reflect.Field f = o.getClass().getField(field);
            Object v = f.get(o);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 剑界面导出：page 缺省 ⇒ 页清单；给了 ⇒ 该页控件树。
     * <p>反射调用 client 侧（common 类不直接引 client 类，专用服上也不会加载）。
     */
    private static String uiJson(String pageArg) {
        try {
            Class<?> c = Class.forName("com.terminalbane.client.BaneUiExport");
            if (pageArg == null || pageArg.length() == 0) {
                Object v = c.getMethod("pages").invoke(null);
                return String.valueOf(v);
            }
            Object v = c.getMethod("dump", int.class).invoke(null, Integer.valueOf(parseInt(pageArg, 0)));
            return String.valueOf(v);
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    private static String uiSet(String pageArg, String itemArg, String value) {
        try {
            Class<?> c = Class.forName("com.terminalbane.client.BaneUiExport");
            Object v = c.getMethod("set", int.class, int.class, String.class)
                    .invoke(null, Integer.valueOf(parseInt(pageArg, 0)),
                            Integer.valueOf(parseInt(itemArg, 0)), value == null ? "" : value);
            return String.valueOf(v);
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    /** 战斗摘要：欠伤/已还/致死 + 击杀播报次数。 */
    private static String combatJson() {
        try {
            return "{\"ok\":true,\"owed\":" + HurtLedger.OWED.get()
                    + ",\"paid\":" + HurtLedger.PAID.get()
                    + ",\"dead\":" + HurtLedger.DEAD.get()
                    + ",\"kills\":" + KillFeed.KILLS.get()
                    + ",\"pending\":" + HurtLedger.pending() + "}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    private static String metricsJson() {
        int tick = -1;
        int players = -1;
        try {
            MinecraftServer srv = mcServer;
            if (srv != null) {
                tick = srv.getTickCount();
                players = srv.getPlayerList().getPlayerCount();
            }
        } catch (Throwable ignored) {
            /* 允许：服务端未就绪时指标只给客户端侧 */
        }
        try {
            return BaneMetrics.json(tick, players, mcServer != null);
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    private static String ledgerTail(int n) {
        int want = Math.max(1, Math.min(200, n));
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"ok\":true,\"path\":\"").append(BaneBridgeCore.jsonEscape(LEDGER_PATH))
                .append("\",\"lines\":[");
        RandomAccessFile raf = null;
        try {
            File f = new File(LEDGER_PATH);
            if (!f.isFile()) {
                sb.append("]}");
                return sb.toString();
            }
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            long start = Math.max(0, len - Math.max(2048, want * 220));
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            String text = new String(buf, StandardCharsets.UTF_8);
            if (start > 0) {
                int nl = text.indexOf('\n');
                if (nl >= 0) {
                    text = text.substring(nl + 1);
                }
            }
            String[] lines = text.split("\n");
            int from = Math.max(0, lines.length - want);
            boolean first = true;
            for (int i = from; i < lines.length; i++) {
                String s = lines[i].trim();
                if (s.length() == 0) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                sb.append('"').append(BaneBridgeCore.jsonEscape(s)).append('"');
                first = false;
            }
        } catch (Throwable t) {
            sb.append("\"err\":\"").append(BaneBridgeCore.jsonEscape(String.valueOf(t))).append('"');
        } finally {
            try {
                if (raf != null) {
                    raf.close();
                }
            } catch (Throwable ignored) {
                /* 允许：桥是旁路功能，单步失败不得影响主流程 */
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void send(HttpExchange ex, int code, String body) throws Exception {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        // 【修1029·K5】响应签名：规范串 "RESP\n<status>\n<body>\n<ts>"，密钥同写面 HMAC。
        //   APK 用 X-TB-RTs / X-TB-RSig 校验；旧 APK 忽略未知头 ⇒ 向后兼容。
        try {
            long rts = System.currentTimeMillis();
            String rsig = BaneBridgeCore.sign(null, "RESP", String.valueOf(code), body, rts);
            if (rsig != null && rsig.length() > 0) {
                ex.getResponseHeaders().add("X-TB-RTs", String.valueOf(rts));
                ex.getResponseHeaders().add("X-TB-RSig", rsig);
            }
        } catch (Throwable ignored) {
            /* 允许：响应签名失败不影响响应本身（APK 会把它标成"响应未签名"） */
        }
        ex.sendResponseHeaders(code, b.length);
        OutputStream os = ex.getResponseBody();
        try {
            os.write(b);
            os.flush();
        } finally {
            try {
                os.close();
            } catch (Throwable ignored) {
                /* 允许：桥是旁路功能，单步失败不得影响主流程 */
            }
        }
    }

    /**
     * 【修990】把调用投到主线程执行并等结果（HTTP 线程调配置写面会被 CallerGuard 拒）。
     * 超时/无服务端 ⇒ 返回 ok:false（宁可让 APK 看到失败，也不谎报成功）。
     * <p>【修1081-H6】旧版按 Mojmap 名反射 {@code isSameThread/execute}——Forge 1.20.1 运行期是
     * SRG 名，必 NoSuchMethodException ⇒ 全部写请求 ok:false（与修776/修1002 同病）。
     * {@code mcServer} 本来就是强类型 {@link MinecraftServer}，直接调用即可（reobf 自动换名）。
     */
    private static String onMain(java.util.concurrent.Callable<String> c) {
        try {
            MinecraftServer s = mcServer;
            if (s == null) {
                return "{\"ok\":false,\"err\":\"server-null\"}";
            }
            if (s.isSameThread()) {
                return c.call();
            }
            java.util.concurrent.FutureTask<String> ft = new java.util.concurrent.FutureTask<>(c);
            s.execute(ft);
            try {
                return ft.get(900L, java.util.concurrent.TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException te) {
                return "{\"ok\":false,\"err\":\"main-thread-timeout\"}";
            }
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":" + "\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    /**
     * 【修990→1029】agent 命令面：优先走"nonce + HMAC 强验签"的 {@code applyCommandSigned}，
     * 旧 agent（无验签端）才回退 {@code applyCommand}。
     *
     * <p>为什么整段投到主线程：agent 侧 {@code TBKey.macHex} 的 {@code OursOnly.trusted()} 是**全栈扫描**，
     * HTTP 线程栈里的 {@code com.sun.net.httpserver} 帧会被判"外部"而拒绝；主线程栈干净。
     */
    private static String agentCommand(final String raw) {
        try {
            final String cmd = raw == null ? "" : raw.trim();
            if (cmd.isEmpty()) {
                return "{\"ok\":false,\"err\":\"empty\"}";
            }
            return onMain(new java.util.concurrent.Callable<String>() {
                @Override
                public String call() {
                    return agentCommandOnMain(cmd);
                }
            });
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    /** 【修1029】主线程内执行 agent 命令：发 nonce → 本地 HMAC → applyCommandSigned。 */
    private static String agentCommandOnMain(String cmd) {
        try {
            Class<?> sidecar = Class.forName("com.terminalbane.agent.AgentSidecar");
            java.lang.reflect.Method nonceM;
            try {
                nonceM = sidecar.getMethod("cmdNonce");
            } catch (NoSuchMethodException oldAgent) {
                nonceM = null;
            }
            boolean signed = false;
            String result;
            if (nonceM != null) {
                String nonce = String.valueOf(nonceM.invoke(null));
                Class<?> key = Class.forName("com.terminalbane.agent.TBKey");
                String sig = String.valueOf(key.getMethod("macHex", String.class)
                        .invoke(null, "agentcmd|" + nonce + "|" + cmd));
                Object r = sidecar.getMethod("applyCommandSigned",
                        String.class, String.class, String.class).invoke(null, cmd, nonce, sig);
                result = String.valueOf(r);
                signed = true;
            } else {
                // 旧 agent 回退：明确标记 signed=false，避免"以为走了强验签"
                result = String.valueOf(sidecar.getMethod("applyCommand", String.class).invoke(null, cmd));
            }
            return "{\"ok\":true,\"signed\":" + signed + ",\"result\":\""
                    + BaneBridgeCore.jsonEscape(result) + "\"}";
        } catch (ClassNotFoundException cnf) {
            return "{\"ok\":false,\"err\":\"agent-absent\"}";
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    /** 【修990】三件指纹：mod 自身 jar 与 agent jar 各算一次 md5（缓存，失败给空串）。 */
    private static volatile String MOD_HASH;
    private static volatile String AGENT_HASH;

    private static String hashOnce(boolean modSelf) {
        try {
            if (modSelf) {
                String h = MOD_HASH;
                if (h != null) {
                    return h;
                }
                java.io.File f = BaneBridge.class.getProtectionDomain() == null
                        || BaneBridge.class.getProtectionDomain().getCodeSource() == null
                        ? null : JarPaths.fileOf(BaneBridge.class.getProtectionDomain()
                        .getCodeSource().getLocation());
                h = f == null ? "" : md5(f);
                MOD_HASH = h;
                return h;
            }
            String h = AGENT_HASH;
            if (h != null) {
                return h;
            }
            h = md5(new java.io.File("/storage/emulated/0/FCL/terminalbane-agent.jar"));
            AGENT_HASH = h;
            return h;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String md5(java.io.File f) {
        try {
            if (f == null || !f.isFile()) {
                return "";
            }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            try (java.io.InputStream in = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    md.update(buf, 0, n);
                }
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(32);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.substring(0, 12);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 【修990】未签名写请求的告警（60 秒一条，别刷屏）。 */
    private static void warnUnsignedOnce(String path) {
        try {
            long now = System.currentTimeMillis();
            if (now - lastSigWarnMs < 60000L) {
                return;
            }
            lastSigWarnMs = now;
            log("[修990 桥签名] 未签名写请求 " + path + " 已按 warn 放行（累计 " + SIG_WARN.get()
                    + "）；装 APK 1.8.8 后把 bridgeSigEnforce 打开即可强制");
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** 读 POST 体；>8KB 返回 null（调用方回 413，不再"截断后继续验签/执行"）。 */
    private static String readBody(HttpExchange ex) throws Exception {
        InputStream in = ex.getRequestBody();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        int total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > 8192) {
                return null;   // 【修1027 · P2-4】超限：不写截断体，交给 413
            }
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
    }

    private static double parseDouble(String s, double def) {
        try {
            return Double.parseDouble(String.valueOf(s).trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /** 【修814】long 解析（事件序号可能超过 int）。 */
    private static long parseLong(String s, long def) {
        try {
            return s == null || s.isEmpty() ? def : Long.parseLong(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(String.valueOf(s).trim());
        } catch (Throwable t) {
            return def;
        }
    }

    // ------------------------------------------------------------------ 配置

    private static void loadConf() {
        File f = new File(CONF_PATH);
        Properties p = new Properties();
        if (f.isFile()) {
            InputStream in = null;
            try {
                in = new FileInputStream(f);
                p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
                /* 允许：桥是旁路功能，单步失败不得影响主流程 */
            } finally {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (Throwable ignored) {
                    /* 允许：桥是旁路功能，单步失败不得影响主流程 */
                }
            }
        }
        port = parseInt(p.getProperty("port", String.valueOf(BaneBridgeCore.PORT_DEFAULT)), BaneBridgeCore.PORT_DEFAULT);
        boolean enabled = !"false".equalsIgnoreCase(p.getProperty("enabled", "true").trim());
        if (!enabled) {
            token = "";
            error = "enabled=false";
            return;
        }
        // 【修830·P0-1】token **每次启动轮换**：原来沿用 properties 里的旧值 ⇒ 同一枚 token 长期有效，
        // 被同机 App 读走一次就永久可用。现在不落盘（properties 里 token= 留空），只写 token 文件给 APK 读。
        token = randomToken();
        boolean tokenFile = !"false".equalsIgnoreCase(p.getProperty("bridgeTokenFile", "true").trim());
        if (tokenFile) {
            writeTokenFile(token);
        } else {
            log("bridgeTokenFile=false：token 不落盘（需在游戏内读取 token 手填 APK；该模式暂无 UI 入口）");
        }
        p.setProperty("enabled", "true");
        p.setProperty("port", String.valueOf(port));
        p.setProperty("token", "");
        p.setProperty("bridgeTokenFile", tokenFile ? "true" : "false");
        writeConf(p);
    }

    private static void writeConf(Properties p) {
        FileOutputStream out = null;
        try {
            File f = new File(CONF_PATH);
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            out = new FileOutputStream(f);
            java.io.OutputStreamWriter w = new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8);
            w.write("# TerminalBane 桥（APK 控制台用）\n");
            w.write("# 只在 127.0.0.1 监听；token 空 = 拒绝所有请求\n");
            w.write("enabled=" + p.getProperty("enabled", "true") + "\n");
            w.write("port=" + p.getProperty("port", String.valueOf(BaneBridgeCore.PORT_DEFAULT)) + "\n");
            w.write("token=" + p.getProperty("token", "") + "\n");
            w.flush();
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，单步失败不得影响主流程 */
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
                /* 允许：桥是旁路功能，单步失败不得影响主流程 */
            }
        }
    }

    private static void writeTokenFile(String t) {
        // 【审查修复 P1-5 · 2026-12-01】token 一律优先写到 StateDir 的**私有目录**
        //   （Android: /data/user/0/<loader>/files/terminalbane，其它平台回退到旧目录）。
        //   旧实现固定写 /storage/emulated/0/FCL：同机任何有存储权限的 App 都能读到，
        //   再配合本地 HTTP 桥执行白名单内的 OP 命令。
        //   兼容：bridgeTokenLegacyMirror=true 时额外写一份旧路径给未更新的 APK（默认关）。
        File primary = tokenFile();
        writeOneTokenFile(primary, t);
        try {
            File legacy = new File(TOKEN_PATH);
            if (BaneConfig.bridgeTokenLegacyMirror && !legacy.getAbsolutePath().equals(primary.getAbsolutePath())) {
                writeOneTokenFile(legacy, t);
                log("⚠ token 兼容镜像已写旧路径 " + TOKEN_PATH + "（bridgeTokenLegacyMirror=true，"
                        + "同机 App 可读；建议更新 APK 后关闭）");
            }
        } catch (Throwable ignored) {
            /* 允许：兼容镜像失败不影响主路径 */
        }
    }

    /** 当前生效的 token 文件（StateDir 私有目录优先）。 */
    public static File tokenFile() {
        try {
            return new File(com.terminalbane.core.StateDir.dir(), "terminalbane-bridge.token");
        } catch (Throwable ignored) {
            return new File(TOKEN_PATH);
        }
    }

    private static void writeOneTokenFile(File tf, String t) {
        FileOutputStream out = null;
        try {
            File parent = tf.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            out = new FileOutputStream(tf);
            out.write((t + "\n").getBytes(StandardCharsets.UTF_8));
            // 【修937】token 文件收紧到"仅属主可读写"（原来在 /sdcard 上任何有存储权限的 App 都能读）
            try {
                tf.setReadable(false, false);
                tf.setWritable(false, false);
                tf.setReadable(true, true);
                tf.setWritable(true, true);
            } catch (Throwable ignored) {
                /* 文件系统不支持就跳过 */
            }
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，单步失败不得影响主流程 */
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Throwable ignored) {
                /* 允许：桥是旁路功能，单步失败不得影响主流程 */
            }
        }
        try {
            java.nio.file.Files.setPosixFilePermissions(tf.toPath(),
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (Throwable ignored) {
            /* 允许：sdcardfs/FUSE 不支持 chmod */
        }
    }

    private static String randomToken() {
        try {
            byte[] b = new byte[16];
            new java.security.SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder(32);
            for (byte x : b) {
                String h = Integer.toHexString(x & 0xFF);
                if (h.length() == 1) {
                    sb.append('0');
                }
                sb.append(h);
            }
            return sb.toString();
        } catch (Throwable t) {
            return Long.toHexString(System.nanoTime()) + Long.toHexString(System.currentTimeMillis());
        }
    }

    private static void log(String msg) {
        try {
            org.slf4j.LoggerFactory.getLogger("TerminalBane").info("[TerminalBane] [桥] {}", msg);
        } catch (Throwable ignored) {
            /* 允许：桥是旁路功能，单步失败不得影响主流程 */
        }
    }

    /** 给界面/诊断用的一行。 */
    public static String line() {
        return "桥=" + (server != null ? "on:" + port : "off")
                + " 请求=" + REQUESTS.get() + " 拒=" + DENIED.get()
                + " 执行=" + EXECUTED.get() + " 队列=" + QUEUE.size()
                + (error.length() > 0 ? " 错误=" + error : "");
    }
}
