package com.terminalbane.console;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 与 mod 侧 {@code BaneBridge} 通信的客户端（只走 127.0.0.1）。
 *
 * <p>协议：HTTP + 头 {@code X-TB-Token}；写请求另带 {@code X-TB-Ts / X-TB-Sig}
 * （HMAC 规范串见 {@link BridgeSign}）。token 由 mod 生成在
 * {@code /storage/emulated/0/FCL/terminalbane-bridge.token}，本类只读；
 * 【修1025-APK】读到的 token 会另存一份到应用私有目录（{@link BridgeTrust}），公共文件缺失时兜底。
 */
public final class BridgeClient {

    /** 桥状态快照（解析失败时 ok=false）。 */
    public static final class State {
        public boolean ok;
        /** 响应是否为"能解析的 JSON"（区分 connect 失败与 4xx/5xx）。 */
        public boolean parsed;
        public boolean bridge;
        public boolean server;
        public boolean safeMode;
        /** 【修774】桥协议版本；-1 = 老 mod 没有这个字段。 */
        public int proto = -1;
        public String escalation = "";
        public String ghosts = "";
        public String reaper = "";
        public String tickStall = "";
        public String objectPurge = "";
        public String pluginReaper = "";
        public String nativeLibs = "";
        public String agentNotice = "";
        public String proof = "";
        /** 【修1086】守护健康一行式摘要（结算/队列/语义摘除/引用校验/物品身份）。 */
        public String health = "";
        /** 【修990】三件指纹 + 签名强制（空串 = 老 mod 没这个字段）。 */
        public String modHash = "";
        public String agentHash = "";
        public boolean sigEnforced;
        /** 【修1025-APK】K3：mod 侧的签名拒绝/告警计数与队列丢弃计数（老 mod = 0）。 */
        public int sigDenied;
        public int sigWarn;
        public int queueDrop;
        /** 【修1025-APK】K5：TOFU 固定结果（"已固定一致" / "指纹变化" / "无法验证"…）。 */
        public String trust = "";
        /** 【修1030-APK】K5：本响应的 mod 响应签名校验结果（OK/BAD/MISSING）。 */
        public int respSig = BridgeSign.RSIG_MISSING;
        public String respSigText = "";
        public String err = "";

        public boolean protoMatch() {
            return proto == Proto.EXPECT;
        }

        /** 桥是否可信：能解析、ok、协议匹配、TOFU 无告警。 */
        public boolean trusted() {
            if (!ok || !parsed || !protoMatch()) {
                return false;
            }
            // 【修1030-APK】K5：响应签名明确无效 ⇒ 数据不可信（无头只降级告警，不在此列）。
            return trust.indexOf("指纹变化") < 0 && trust.indexOf("不可用") < 0
                    && respSig != BridgeSign.RSIG_BAD;
        }

        public int port;
        public int requests;
        public int denied;
        public int executed;
        public int queue;
        public int counterLevel = -1;
        public int players = -1;
        public int tick = -1;
        public String raw = "";

        @Override
        public String toString() {
            if (!ok) {
                return "桥：断（" + (err.length() > 0 ? err : "未连通") + "）";
            }
            return "桥：通 v" + proto + (trusted() ? "" : " ⚠身份未固定")
                    + " ｜ 请求 " + requests + " 拒 " + denied
                    + " 执行 " + executed + " 队列 " + queue
                    + (counterLevel >= 0 ? " ｜ 档 " + counterLevel : "")
                    + (players >= 0 ? " ｜ 玩家 " + players : "")
                    + (tick >= 0 ? " ｜ tick " + tick : "")
                    + (safeMode ? " ｜ 安全模式" : "");
        }
    }

    private BridgeClient() {
    }

    // 【修1030-APK】K5：响应签名遥测计数（全部请求，读+写都算）
    private static final AtomicInteger RSIG_OK = new AtomicInteger();
    private static final AtomicInteger RSIG_BAD = new AtomicInteger();
    private static final AtomicInteger RSIG_MISSING = new AtomicInteger();

    public static int rsigOk() {
        return RSIG_OK.get();
    }

    public static int rsigBad() {
        return RSIG_BAD.get();
    }

    public static int rsigMissing() {
        return RSIG_MISSING.get();
    }

    public static int port() {
        return Store.getInt("bridgePort", 47653);
    }

    public static String baseUrl() {
        return "http://127.0.0.1:" + port();
    }

    /** 读 token：优先 /sdcard（mod 每局轮换），失败退回应用私有缓存（【修1025-APK】K5）。 */
    public static String token() {
        File f = TbPaths.bridgeToken();
        String t = "";
        if (f.isFile()) {
            BufferedReader r = null;
            try {
                r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                String line = r.readLine();
                t = line == null ? "" : line.trim();
            } catch (Throwable ignored) {
                /* 允许：公共 token 读失败时退回私有缓存 */
                t = "";
            } finally {
                Store.close(r);
            }
        }
        if (t.length() == 0) {
            t = Store.get("bridgeToken", "");
            if (t.length() == 0) {
                t = BridgeTrust.fallbackToken();
            }
            // 【修1083-APK】连接诊断：token 是每局轮换的，公共文件缺失 ⇒ 用的必是上一局缓存
            //   ⇒ 桥侧验签恒拒。把这条写进状态错误里，用户不用再猜"为什么连不上"。
            lastTokenDiag = "token 文件不存在（" + f.getAbsolutePath()
                    + "）⇒ 正在用上一局缓存 token（mod 每局轮换，旧 token 会被拒绝）"
                    + "⇒ 请确认已装修复版 mod（会自动镜像写回该文件）";
        } else {
            lastTokenDiag = null;
            BridgeTrust.rememberToken(t);
        }
        return t;
    }

    /** 【修1083-APK】token 诊断（非空 = 公共 token 缺失，正在用缓存兜底）。 */
    private static volatile String lastTokenDiag = null;

    public static String tokenDiag() {
        return lastTokenDiag;
    }

    /** GET；失败返回 null。 */
    public static String get(String path) {
        Resp r = requestRaw("GET", path, null);
        return r == null ? null : r.body;
    }

    /**
     * POST（写面）；失败返回 null。
     *
     * <p>【修1030-APK】K5：如果 mod 带了响应签名头但校验**失败**，按失败处理并明示
     * "响应签名无效"（写请求不能在被篡改的响应上宣称成功）；旧 mod 无头 ⇒ 只告警不阻断。
     */
    public static String post(String path, String body) {
        Resp r = requestRaw("POST", path, body);
        if (r == null) {
            return null;
        }
        if (r.sig == BridgeSign.RSIG_BAD) {
            Trace.log("bridge", "写面响应签名无效，按失败处理：" + path);
            return "HTTP 0 {\"ok\":false,\"err\":\"resp-sig-invalid\"}";
        }
        if (r.sig == BridgeSign.RSIG_MISSING) {
            Trace.log("bridge", "写面响应未签名（旧 mod）：" + path);
        }
        return r.body;
    }

    /** 【修1025-APK】K8：响应是否明确成功（HTTP 2xx 且 JSON 里没有 ok:false 且有 ok:true）。 */
    public static boolean okTrue(String r) {
        return BridgeReply.okTrue(r);
    }

    /** 【修1025-APK】K8：把失败响应变成一句人话（给所有调用点统一用）。 */
    public static String failText(String r) {
        if (r == null) {
            return "桥没连通（" + baseUrl() + "）";
        }
        return BridgeReply.failText(r);
    }

    public static State state() {
        State s = new State();
        Resp rr = requestRaw("GET", "/tb/state", null);
        s.raw = rr == null ? null : rr.body;
        if (s.raw == null) {
            // 【修1083-APK】失败原因带上 token 诊断（缺镜像 token 文件=最常见的"连不上"根因）
            s.err = "连不上 " + baseUrl() + (lastTokenDiag == null ? "" : "｜" + lastTokenDiag);
            return s;
        }
        s.respSig = rr.sig;
        s.respSigText = rr.sigText();
        if (s.respSig == BridgeSign.RSIG_BAD) {
            Trace.log("bridge", "响应签名无效：/tb/state（数据可能被篡改/密钥不一致）");
        }
        // 【修774】用纯 Java 的 Proto 解析：容器里能单测，mod 改字段会立刻被测试抓到。
        Proto.State p = Proto.parseState(s.raw);
        if (p.err.length() > 0 && p.proto < 0 && !p.ok) {
            s.ok = false;
            s.parsed = false;
            s.err = p.err;
            return s;
        }
        s.parsed = true;
        s.ok = p.ok;
        s.proto = p.proto;
        s.escalation = p.escalation;
        s.ghosts = p.ghosts;
        s.reaper = p.reaper;
        s.tickStall = p.tickStall;
        s.objectPurge = p.objectPurge;
        s.pluginReaper = p.pluginReaper;
        s.nativeLibs = p.nativeLibs;
        s.agentNotice = p.agentNotice;
        s.proof = p.proof;
        s.health = p.health;
        s.modHash = p.modHash;
        s.agentHash = p.agentHash;
        s.sigEnforced = p.sigEnforced;
        s.sigDenied = p.sigDenied;
        s.sigWarn = p.sigWarn;
        s.queueDrop = p.queueDrop;
        s.bridge = p.bridge;
        s.server = p.server;
        s.safeMode = p.safeMode;
        s.err = p.err;
        s.port = p.port > 0 ? p.port : port();
        s.requests = p.requests;
        s.denied = p.denied;
        s.executed = p.executed;
        s.queue = p.queue;
        s.counterLevel = p.counterLevel;
        s.players = p.players;
        s.tick = p.tick;
        // 【修1025-APK】K5：TOFU 固定 mod/agent 指纹（私有目录），变化即标不可信。
        s.trust = BridgeTrust.checkFingerprint(s.modHash, s.agentHash);
        return s;
    }

    public static boolean ping() {
        String r = get("/tb/ping");
        return r != null && r.indexOf("pong") >= 0;
    }

    /** 【修1226】靶场：生成/清除可调防御靶子（强制验签）；action=spawn|clear。 */
    public static String dummy(String action) {
        return post("/tb/dummy?action=" + enc(action == null ? "spawn" : action), null);
    }

        /** 【修1222】一键诊断报告（自检行汇总 JSON），只读，失败 null。 */
    public static String diag() {
        return get("/tb/diag");
    }

    /** 【修1221】对抗态势审计（栈净化/撤防/包/实体表），只读 JSON，失败 null。 */
    public static String warfare() {
        return get("/tb/warfare");
    }

    /** 动作台账（返回原始 JSON 字符串，失败 null）。 */
    public static String ledger(int n) {
        return get("/tb/ledger?n=" + Math.max(1, Math.min(200, n)));
    }

    /** 切一个白名单配置键；key/value 会 URL 编码（【修1025-APK】：字符串值含中文/空格/& 不再写坏）。 */
    public static String toggle(String key, String value) {
        return post("/tb/toggle?key=" + enc(key) + "&value=" + enc(value), null);
    }

    /**
     * 【修1201】我方受控调节：/tb/tune 只放行 mod 侧 TUNE_KEYS 白名单（攻击/防御/技术手段），
     * 且 mod 强制 HMAC 验签 —— 只有本 APK（持内置 SIG_SECRET）能写，悬浮窗里可真正调数值/防御。
     */
    public static String tune(String key, String value) {
        return post("/tb/tune?key=" + enc(key) + "&value=" + enc(value), null);
    }

    /**
     * 【修1210】拉调节项清单（只读）：mod 侧 {@code TUNE_SPEC} 是唯一事实源，返回
     * 键/中文名/组/类型/当前值/步进/范围。旧 mod 无此路由 ⇒ 返回 null，悬浮窗回退基础项。
     */
    public static String tuneSchema() {
        return get("/tb/tune/schema");
    }

    /**
     * 【修1211】应用攻击模式预设（一次原子写入一组键 + 一次落盘）。
     * name 见 mod 的 {@code TUNE_PRESETS}：mode_exec / sweep / chain / stall / annihilate / full / off…
     */
    public static String tunePreset(String name) {
        return post("/tb/tune/preset?name=" + enc(name), null);
    }

    /**
     * 【修1212】批量写：{@code body} 形如 {@code k1=v1&k2=v2}（调用方已 URL 编码）。
     * 配置方案切换一次请求写完，避免逐项写出现"改了一半"的残缺配置。
     */
    public static String tuneBulk(String body) {
        return post("/tb/tune/bulk", body);
    }

    /** 【修1212】嫌疑名单（谁在动我）。旧 mod 无该路由 ⇒ 返回 null。 */
    public static String suspects(int n) {
        return get("/tb/suspects?n=" + Math.max(1, Math.min(200, n)));
    }

    /** 【修1212】取证包（返回 zip 路径的 JSON）。 */
    public static String forensics() {
        return get("/tb/forensics");
    }

    /** 下发一条动作（短名 / raw:命令 / mode N）。 */
    public static String exec(String cmd) {
        return post("/tb/exec", cmd);
    }

    /** 【修990】agent 命令：走桥（同 JVM），不再写 /sdcard 命令文件。 */
    public static String agentCmd(String cmd) {
        return post("/tb/agent-cmd", cmd);
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Throwable t) {
            /* 允许：编码失败退化为原串（极少数平台缺 UTF-8 时才可能发生） */
            return s == null ? "" : s;
        }
    }

    /** 一次桥请求的结果（body + 响应签名校验状态）。 */
    static final class Resp {
        int code;
        String body = "";
        int sig = BridgeSign.RSIG_MISSING;

        String sigText() {
            if (sig == BridgeSign.RSIG_OK) {
                return "响应签名有效";
            }
            if (sig == BridgeSign.RSIG_BAD) {
                return "⚠响应签名无效";
            }
            return "响应未签名（旧 mod，仅告警）";
        }
    }

    private static Resp requestRaw(String method, String path, String body) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(baseUrl() + path);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(1200);
            c.setReadTimeout(2500);
            c.setRequestMethod(method);
            String t = token();
            if (t != null && t.length() > 0) {
                c.setRequestProperty("X-TB-Token", t);
            }
            // 【修990/修1025-APK】所有写请求带签名；【修1025-APK】K1：规范串路径去 query，
            //   与 mod 的 getRequestURI().getPath() 对齐（旧版把 ?key=&value= 整串签进去，
            //   bridgeSigEnforce=true 时写面会被全部 403）。
            long ts = System.currentTimeMillis();
            // 【修1031-APK】K5：写面签名一律用内置 SIG_SECRET。不做私有 bridge-secret 覆盖：
            //   mod 读不到 APK 私有目录，无法跟随覆盖，一旦 provision 就会把写面打成 sigWarn/403。
            //   密钥协商留待 mod 支持 /tb/keys 后再双端一起启用。
            // 【修1217】从 path 拆出 rawQuery，与 mod 的 getRequestURI().getRawQuery() 同口径：
            //   写面签名覆盖 query，防止 30s 窗口内改 key/value/name 重放。
            int qAt = path.indexOf('?');
            String purePath = qAt < 0 ? path : path.substring(0, qAt);
            String rawQuery = qAt < 0 ? "" : path.substring(qAt + 1);
            String sigHex = BridgeSign.signWithQuery(null, method, purePath, rawQuery, body, ts);
            if (sigHex.length() > 0) {
                c.setRequestProperty("X-TB-Ts", String.valueOf(ts));
                c.setRequestProperty("X-TB-Sig", sigHex);
            }
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
                OutputStream os = c.getOutputStream();
                try {
                    os.write(body.getBytes("UTF-8"));
                    os.flush();
                } finally {
                    try {
                        os.close();
                    } catch (Throwable ignored) {
                        /* 允许：关流失败不影响读取响应 */
                    }
                }
            }
            int code = c.getResponseCode();
            // 【修1030-APK】K5：响应头要在读 body 前拿（getInputStream 之后仍可拿，但不依赖顺序）。
            String rts = c.getHeaderField("X-TB-RTs");
            String rsig = c.getHeaderField("X-TB-RSig");
            InputStream in = (code >= 200 && code < 400) ? c.getInputStream() : c.getErrorStream();
            if (in == null) {
                return null;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line);
            }
            Resp out = new Resp();
            out.code = code;
            String text = sb.toString();
            out.body = (code >= 400) ? ("HTTP " + code + " " + text) : text;
            // 【修1030-APK】K5：校验 mod 响应签名（修1029）。密钥只用内置 SIG_SECRET
            //   （与 mod send() 一致；【修1031-APK】移除了私有密钥覆盖，避免自伤）。
            out.sig = verifyRespSig(code, text, rts, rsig);
            if (out.sig == BridgeSign.RSIG_OK) {
                RSIG_OK.incrementAndGet();
            } else if (out.sig == BridgeSign.RSIG_BAD) {
                RSIG_BAD.incrementAndGet();
            } else {
                RSIG_MISSING.incrementAndGet();
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                    /* 允许：断开失败无副作用 */
                }
            }
        }
    }

    /**
     * 【修1030/修1031-APK】K5：响应签名校验。
     *
     * <p>密钥只用内置 SIG_SECRET（mod 修1029 的 {@code send()} 也是 {@code sign(null,...)}）。
     * 【修1031-APK】已删除 APK 私有目录的 {@code bridge-secret} 覆盖：mod 读不到那个文件，
     * provision 后只会让 APK 单方面换钥 ⇒ 写面 sigWarn/403 + 响应验签失败（自伤 footgun）。
     * 密钥协商留待 mod 支持 /tb/keys 后双端一起启用。
     */
    private static int verifyRespSig(int status, String body, String rts, String rsig) {
        return BridgeSign.verifyResp(null, status, body, rts, rsig, System.currentTimeMillis());
    }
}
