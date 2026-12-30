package com.terminalbane.core;

/**
 * 【APK 控制台 · 桥内核】纯逻辑：路由 / token / 限频 / 短名展开。
 *
 * <p><b>为什么不引用任何 Minecraft 类</b>：这一层要能被离线 javac 直接编译并跑真值表
 * （tests/test_bridge_core.py），不依赖 MC 运行期；HTTP 与命令分发在 {@link BaneBridge} 里。
 *
 * <p>协议（APK 侧 {@code BridgeClient} 与之一一对应）：
 * <pre>
 *   GET  /tb/ping                  → pong（不需要 token）
 *   GET  /tb/state                 → JSON 状态
 *   GET  /tb/ledger?n=50           → 动作台账尾部
 *   POST /tb/toggle?key=&amp;value=   → 改一个白名单配置键
 *   POST /tb/exec                  → body = 短名 / raw:命令 / mode N
 * </pre>
 *
 * <p>安全边界：只绑 127.0.0.1；除 ping 外都要 {@code X-TB-Token}；token 空 = 全拒；
 * 每秒最多 {@link #RATE_PER_SEC} 次。
 */
public final class BaneBridgeCore {

    /** 【修774】协议版本：字段增删改必须 +1，APK 侧会校验（见 COMPAT.md）。
     *  【修990】2 ⇒ 新增 /tb/agent-cmd（同 JVM 命令面）+ 写面 HMAC 签名。 */
    public static final int PROTO = 2;

    /** 默认端口。 */
    public static final int PORT_DEFAULT = 47653;
    /** 每秒允许的请求数。 */
    public static final int RATE_PER_SEC = 20;

    /**
     * 【修830·P0-1】{@code /tb/exec} 白名单前缀（比较前先转小写、去掉前导 {@code /}）。
     *
     * <p>原有实现把 {@code raw:xxx} 与前导 {@code /} 的 body **原样**交给服务端命令源，而执行源
     * 固定 {@code withPermission(4)}（见 {@code BaneBridge.runCommand}）。只要拿到 token（token 在
     * {@code /sdcard/FCL} 共享存储里），同机任意 App 就等于拿到 op：{@code raw:op <自己>} 直接提权。
     * 这里改成**默认拒绝**，只放控制台按钮真的会发的几类命令；要加命令必须同时改这里和
     * {@code tests/test_p0_hardening.py} 的真值表。
     */
    public static final String[] EXEC_ALLOW_PREFIXES = {
            "tbk ", "mode ", "time set ", "time add ", "weather ",
            "clear @s", "effect give @s ", "tellraw @s ", "title @s ",
            // 【修900】APK「获得剑」按钮：只允许发**我方命名空间**的物品。
            //   写成 `give @s terminalbane:` 前缀而不是 `give `，保证桥仍然拿不到
            //   `give @s diamond 64` / `give @p 命令方块` 这类任意物品能力（最小授权）。
            "give @s terminalbane:"
    };

    /**
     * 【修830·P0-1】这条命令是否允许从桥执行（默认拒绝）。{@code null}/空 ⇒ false。
     *
     * <p>【修1027 · P3】封两个已知绕过（11-27 P2-7）：
     * <ul>
     *   <li>{@code tellraw/title} 里带 clickEvent（{@code run_command}/{@code suggest_command}/
     *       {@code open_url}/{@code insertion}）＝"点一下执行任意命令"的二次入口 ⇒ 含交互 JSON 一律拒；</li>
     *   <li>{@code tbk nbt} 能用任意 SNBT 造物品/成书 ⇒ 从白名单里剔掉；其它 tbk 子命令保持可用。</li>
     * </ul>
     */
    public static boolean execAllowed(String cmd) {
        if (cmd == null) {
            return false;
        }
        String c = cmd.trim();
        while (c.startsWith("/")) {
            c = c.substring(1).trim();
        }
        if (c.length() == 0) {
            return false;
        }
        String low = c.toLowerCase(java.util.Locale.ROOT);
        // tbk nbt：任意 SNBT 造物 ⇒ 拒（保留 tbk 其它控制台子命令）
        if (low.startsWith("tbk ") || low.startsWith("tbk\t")) {
            String[] parts = low.split("\\s+");
            if (parts.length >= 2 && "nbt".equals(parts[1])) {
                return false;
            }
        }
        boolean interactive = low.startsWith("tellraw ") || low.startsWith("title ");
        if (interactive && hasInteractiveJson(low)) {
            return false;
        }
        for (int i = 0; i < EXEC_ALLOW_PREFIXES.length; i++) {
            if (low.startsWith(EXEC_ALLOW_PREFIXES[i])) {
                return true;
            }
        }
        return false;
    }

    /** 【修1027】事件 JSON 交互键检测（clickEvent/insertion 等；命中即视为"二次命令面"）。 */
    public static boolean hasInteractiveJson(String low) {
        if (low == null) {
            return false;
        }
        return low.contains("click_event") || low.contains("clickevent")
                || low.contains("run_command") || low.contains("suggest_command")
                || low.contains("open_url") || low.contains("insertion")
                || low.contains("\"command\"");
    }

    /** 路由种类。 */
    public enum Kind {
        PING, STATE, LEDGER, TOGGLE, EXEC,
        /** 【修759】A+B 批次：配置 schema / 注入点矩阵 / 嫌疑板 / 指标 / 取证包。 */
        SCHEMA, MIXINS, MIXIN, SUSPECTS, METRICS, FORENSICS,
        /** 【修760】剑界面导出：页清单 / 页控件 / 改值。 */
        UI, UI_SET,
        /** 【修769】战斗摘要 / 生物雷达。 */
        COMBAT, RADAR,
        /** 【修807】对手监听器清理开关（显式授权动作，默认关）。 */
        REAP,
        /** 【修814】事件流增量拉取（配合 APK 1 秒轮询）。 */
        EVENTS,
        /** 【修819】对抗总闸：一次切四档，按档位统一切换六个能力。 */
        ESCALATE,
        /** 【修990】agent 命令面：把命令交给同 JVM 的 agent 执行（替代 /sdcard 命令文件）。 */
        AGENT_CMD,
        /** 【修1201】我方受控调节通道：只放行 {@link #TUNE_SPEC} 规格表内的攻防/技术键（强制验签）。 */
        TUNE,
        /** 【修1210】调节项清单（键/类型/当前值/组/名/步进/范围），供悬浮窗动态渲染。只读。 */
        TUNE_SCHEMA,
        /** 【修1211】攻击模式预设：一次原子写入一组键（强制验签）。 */
        TUNE_PRESET,
        /** 【修1212】批量写：配置方案一键切换用（一次请求写多键 + 一次落盘，强制验签）。 */
        TUNE_BULK,
        /** 【修1221】对抗态势审计（栈净化/撤防/包/实体表），只读。 */
        WARFARE,
        /** 【修1222】一键诊断报告（自检行汇总），只读。 */
        DIAG,
        /** 【修1226】靶场：生成/清除可调防御靶子（强制验签）。 */
        DUMMY,
        UNKNOWN
    }

    /** 解析结果。 */
    public static final class Route {
        public final Kind kind;
        public final String arg;

        Route(Kind kind, String arg) {
            this.kind = kind;
            this.arg = arg == null ? "" : arg;
        }

        @Override
        public String toString() {
            return kind + "(" + arg + ")";
        }
    }

    private BaneBridgeCore() {
    }

    // ================= 【修990】写面签名（HMAC-SHA256） =================
    //
    // 为什么：token 落在 /sdcard（FUSE 上 chmod 不生效，实测仍 660）⇒ 同机任何有存储读权限的 App
    // 都能拿到 token。签名把"读到 token 就能写"抬成"还要逆出密钥并伪造时间戳"。
    // 边界（必须写清楚）：密钥内置于两端二进制，**不是密码学信任根**；真正的根要等 cmd 面迁到
    // 同 JVM 直调 + token 移私有目录。这里的定位是"抬高门槛 + 让伪造留痕"。

    /** 签名时间窗（±30 秒）。 */
    public static final long SIG_WINDOW_MS = 30000L;

    /** 默认共享密钥（mod 与 APK 一致；改这个必须同时改 APK 的 BridgeSign）。 */
    public static final String DEFAULT_SIG_SECRET = "tb-990-cp-7f3a9c1d5e";

    /**
     * 【修1101 · 审查 P1-9】实际使用的密钥。解析顺序：
     * <ol>
     *   <li>{@code -Dtb.bridgeSecret=...}（8–64 位，临时覆盖）；</li>
     *   <li>{@code config/terminalbane/bridge.secret}（持久密钥，一行；用户/配对流程写入）；</li>
     *   <li>内置默认值（保证与现装 APK 互通）。</li>
     * </ol>
     * 【修1102】加了第 2 档与配对码：用户换密钥后，两端各自算 {@link #pairCode()} 对比即可确认
     * 是否同密钥（配对码是单向摘要，不泄露密钥本身）。
     */
    private static final String SECRET_FILE = "config/terminalbane/bridge.secret";
    /** 注意：必须声明在 {@link #SIG_SECRET} **之前**（静态初始化按文本顺序执行，
     *  否则 resolveSecret() 写进去的来源会被后面的 "内置默认" 覆盖）。 */
    private static volatile String secretSource = "内置默认";

    public static final String SIG_SECRET = resolveSecret();

    private static String resolveSecret() {
        try {
            String v = System.getProperty("tb.bridgeSecret");
            if (v != null) {
                v = v.trim();
                if (v.length() >= 8 && v.length() <= 64) {
                    secretSource = "启动参数 -Dtb.bridgeSecret";
                    return v;
                }
            }
        } catch (Throwable ignored) {
            SilentWatch.count("BaneBridgeCore.secret");
        }
        try {
            java.io.File f = new java.io.File(SECRET_FILE);
            if (f.isFile()) {
                String v = new String(java.nio.file.Files.readAllBytes(f.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
                // 允许 # 注释行
                int nl = v.indexOf('\n');
                if (nl > 0) {
                    v = v.substring(0, nl).trim();
                }
                if (v.length() >= 8 && v.length() <= 64) {
                    secretSource = "密钥文件 " + SECRET_FILE;
                    return v;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BaneBridgeCore.secretFile", t);
        }
        secretSource = "内置默认";
        return DEFAULT_SIG_SECRET;
    }

    /** 【修1102】密钥来源（自检/界面显示；不含密钥本身）。 */
    public static String secretSource() {
        return secretSource;
    }

    /**
     * 【修1102 · 审查 P1-9】配对码：SHA-256(secret + "|tb-pair|v1") 前 8 位十六进制。
     * <p>用途：mod 与 APK 各自算一遍，数字相同 ⇒ 同一密钥（配对成功）；不同 ⇒ 有一端还是旧密钥。
     * <p>安全性：单向摘要，8 位足以"核对"但不足以"反推"；即使被读到也不降低 HMAC 门槛。
     */
    public static String pairCode() {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((SIG_SECRET + "|tb-pair|v1")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                sb.append(Character.forDigit((d[i] >> 4) & 0xF, 16))
                        .append(Character.forDigit(d[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            SilentWatch.note("BaneBridgeCore.pairCode", t);
            return "????????";
        }
    }

    /** 是否仍在使用内置默认密钥（供自检提示"建议配对更换"）。 */
    public static boolean usingDefaultSecret() {
        return DEFAULT_SIG_SECRET.equals(SIG_SECRET);
    }

    /** 规范串：method\npath\nbody\nts（body 为原始请求体，空用 ""）。 */
    public static String sigBase(String method, String path, String body, long ts) {
        return (method == null ? "" : method.toUpperCase(java.util.Locale.ROOT))
                + "\n" + (path == null ? "" : path)
                + "\n" + (body == null ? "" : body)
                + "\n" + ts;
    }

    /**
     * 【修1217】**请求签名**规范串：{@code METHOD\npath\nrawQuery\nbody\nts}。
     *
     * <p>旧串不含 query，而 {@code /tb/tune} / {@code /tb/toggle} / {@code /tb/tune/preset}
     * 的 key/value/name 全在 query 里 ⇒ 30 秒窗口内截一条签名即可改参数重放。
     * 响应签名仍走旧 {@link #sign}（响应没有 query），两者不混用。
     */
    public static String sigBaseWithQuery(String method, String path, String query,
                                          String body, long ts) {
        return (method == null ? "" : method.toUpperCase(java.util.Locale.ROOT))
                + "\n" + (path == null ? "" : path)
                + "\n" + (query == null ? "" : query)
                + "\n" + (body == null ? "" : body)
                + "\n" + ts;
    }

    /** 【修1217】带 query 的请求签名（十六进制小写）。 */
    public static String signWithQuery(String secret, String method, String path, String query,
                                       String body, long ts) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    (secret == null ? SIG_SECRET : secret).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "HmacSHA256"));
            byte[] out = mac.doFinal(sigBaseWithQuery(method, path, query, body, ts)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 计算签名（十六进制小写，响应签名专用；不含 query）。 */
    public static String sign(String secret, String method, String path, String body, long ts) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    (secret == null ? SIG_SECRET : secret).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "HmacSHA256"));
            byte[] out = mac.doFinal(sigBase(method, path, body, ts)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 【修1217】校验**请求**签名：时间戳窗口 + 常量时间比较，query 参与签名。 */
    public static boolean sigOk(String method, String path, String query, String body,
                                String tsStr, String sigHex, long nowMs) {
        try {
            if (sigHex == null || sigHex.length() == 0 || tsStr == null || tsStr.length() == 0) {
                return false;
            }
            long ts = Long.parseLong(tsStr.trim());
            long skew = nowMs - ts;
            if (skew > SIG_WINDOW_MS || skew < -SIG_WINDOW_MS) {
                return false;
            }
            String want = signWithQuery(SIG_SECRET, method, path, query, body, ts);
            return constantTimeHex(want, sigHex);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 常量时间比较（长度不同也走满 n 次）。 */
    public static boolean constantTimeHex(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String x = a.toLowerCase(java.util.Locale.ROOT);
        String y = b.toLowerCase(java.util.Locale.ROOT);
        int n = Math.max(x.length(), y.length());
        int diff = x.length() ^ y.length();
        for (int i = 0; i < n; i++) {
            char ca = i < x.length() ? x.charAt(i) : 0;
            char cb = i < y.length() ? y.charAt(i) : 0;
            diff |= (ca ^ cb);
        }
        return diff == 0;
    }

    /**
     * 常量时间比较 token（避免用 {@code equals} 泄漏前缀长度）。
     *
     * <p>空 token 一律拒绝：配置文件没生成好时不能变成"无密码开放"。
     */
    public static boolean tokenOk(String expect, String got) {
        if (expect == null || expect.length() == 0) {
            return false;
        }
        if (got == null) {
            return false;
        }
        int a = expect.length();
        int b = got.length();
        int diff = a ^ b;
        int n = Math.max(a, b);
        for (int i = 0; i < n; i++) {
            char ca = i < a ? expect.charAt(i) : 0;
            char cb = i < b ? got.charAt(i) : 0;
            diff |= (ca ^ cb);
        }
        return diff == 0;
    }

    /** 路由解析（query 里只认 n=）。 */
    public static Route route(String path, String query) {
        if (path == null) {
            return new Route(Kind.UNKNOWN, "");
        }
        String p = path.trim();
        int q = p.indexOf('?');
        if (q >= 0) {
            if (query == null || query.length() == 0) {
                query = p.substring(q + 1);
            }
            p = p.substring(0, q);
        }
        if (p.endsWith("/") && p.length() > 1) {
            p = p.substring(0, p.length() - 1);
        }
        if ("/tb/ping".equals(p)) {
            return new Route(Kind.PING, "");
        }
        if ("/tb/state".equals(p)) {
            return new Route(Kind.STATE, "");
        }
        if ("/tb/ledger".equals(p)) {
            return new Route(Kind.LEDGER, param(query, "n"));
        }
        if ("/tb/toggle".equals(p)) {
            return new Route(Kind.TOGGLE, param(query, "key"));
        }
        // 【修1210】必须排在 /tb/tune 之前（后者是精确 equals，顺序其实无碍，显式前置避免将来改成前缀匹配时踩坑）
        if ("/tb/tune/preset".equals(p)) {
            return new Route(Kind.TUNE_PRESET, param(query, "name"));
        }
        if ("/tb/tune/schema".equals(p)) {
            return new Route(Kind.TUNE_SCHEMA, "");
        }
        // 【修1212】批量写必须排在 /tb/tune 之前（精确 equals 目前无碍，前置防将来改前缀匹配踩坑）
        if ("/tb/tune/bulk".equals(p)) {
            return new Route(Kind.TUNE_BULK, "");
        }
        if ("/tb/tune".equals(p)) {
            return new Route(Kind.TUNE, param(query, "key"));
        }
        if ("/tb/dummy".equals(p)) {
            return new Route(Kind.DUMMY, param(query, "action"));
        }
        if ("/tb/exec".equals(p)) {
            return new Route(Kind.EXEC, "");
        }
        if ("/tb/agent-cmd".equals(p)) {
            return new Route(Kind.AGENT_CMD, "");
        }
        if ("/tb/escalate".equals(p)) {
            return new Route(Kind.ESCALATE, param(query, "level"));
        }
        if ("/tb/warfare".equals(p)) {
            return new Route(Kind.WARFARE, "");
        }
        if ("/tb/diag".equals(p)) {
            return new Route(Kind.DIAG, "");
        }
        if ("/tb/events".equals(p)) {
            return new Route(Kind.EVENTS, param(query, "since"));
        }
        if ("/tb/reap".equals(p)) {
            return new Route(Kind.REAP, param(query, "on") + "|" + param(query, "what"));
        }
        if ("/tb/schema".equals(p)) {
            return new Route(Kind.SCHEMA, "");
        }
        if ("/tb/mixins".equals(p)) {
            return new Route(Kind.MIXINS, "");
        }
        if ("/tb/mixin".equals(p)) {
            return new Route(Kind.MIXIN, param(query, "id"));
        }
        if ("/tb/suspects".equals(p)) {
            return new Route(Kind.SUSPECTS, param(query, "n"));
        }
        if ("/tb/metrics".equals(p)) {
            return new Route(Kind.METRICS, "");
        }
        if ("/tb/forensics".equals(p)) {
            return new Route(Kind.FORENSICS, "");
        }
        if ("/tb/ui".equals(p)) {
            return new Route(Kind.UI, param(query, "page"));
        }
        if ("/tb/ui/set".equals(p)) {
            return new Route(Kind.UI_SET, param(query, "page"));
        }
        if ("/tb/combat".equals(p)) {
            return new Route(Kind.COMBAT, "");
        }
        if ("/tb/radar".equals(p)) {
            return new Route(Kind.RADAR, "");
        }
        return new Route(Kind.UNKNOWN, "");
    }

    static String param(String query, String key) {
        if (query == null || query.length() == 0) {
            return "";
        }
        String[] parts = query.split("&");
        for (String part : parts) {
            int i = part.indexOf('=');
            if (i <= 0) {
                continue;
            }
            if (key.equals(part.substring(0, i))) {
                return decode(part.substring(i + 1));
            }
        }
        return "";
    }

    /** 极简 URL 解码（%XX 按 UTF-8 组装，+ 当空格）。 */
    public static String decode(String s) {
        if (s == null) {
            return "";
        }
        if (s.indexOf('%') < 0 && s.indexOf('+') < 0) {
            return s;
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(s.length());
        byte[] raw = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (int i = 0; i < raw.length; i++) {
            byte b = raw[i];
            if (b == '+') {
                out.write(' ');
            } else if (b == '%' && i + 2 < raw.length) {
                int hi = Character.digit((char) raw[i + 1], 16);
                int lo = Character.digit((char) raw[i + 2], 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) | lo);
                    i += 2;
                } else {
                    out.write(b);
                }
            } else {
                out.write(b);
            }
        }
        return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * 短名展开成服务端原版命令。
     *
     * @return 命令字符串；{@code null} 表示这条要由桥自己处理（如 mode）
     */
    public static String expand(String body) {
        if (body == null) {
            return null;
        }
        String b = body.trim();
        if (b.length() == 0) {
            return null;
        }
        if (b.startsWith("raw:")) {
            return b.substring(4).trim();
        }
        if (b.startsWith("/")) {
            return b.substring(1);
        }
        if ("clear".equals(b)) {
            return "clear @s";
        }
        if ("kill".equals(b)) {
            return "tbk all";
        }
        if ("spawn".equals(b)) {
            return "tbk radius 16";
        }
        if (b.startsWith("mode")) {
            return null;
        }
        // 其他一律按原版命令转发（不猜语义）
        return b;
    }

    /** {@code "mode 2"} → 2；不是 mode 返回 -1。 */
    public static int modeOf(String body) {
        if (body == null) {
            return -1;
        }
        String b = body.trim();
        if (!b.startsWith("mode")) {
            return -1;
        }
        String rest = b.substring(4).trim();
        if (rest.length() == 0) {
            return -1;
        }
        try {
            return Integer.parseInt(rest);
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 合法档位 0..2。 */
    public static boolean modeValid(int mode) {
        return mode >= 0 && mode <= 2;
    }

    /**
     * 令牌桶限频。
     *
     * @param state 长度 ≥2 的数组：[0]=token 数（double 的整数部分），[1]=上次补充的毫秒
     * @return true = 放行
     */
    public static boolean rateOk(long nowMs, long[] state) {
        if (state == null || state.length < 2) {
            return false;
        }
        long last = state[1];
        if (last == 0L) {
            state[0] = RATE_PER_SEC - 1;
            state[1] = nowMs;
            return true;
        }
        long elapsed = nowMs - last;
        if (elapsed < 0) {
            elapsed = 0;
        }
        long refill = elapsed * RATE_PER_SEC / 1000L;
        if (refill > 0) {
            state[0] = Math.min(RATE_PER_SEC, state[0] + refill);
            state[1] = last + refill * 1000L / RATE_PER_SEC;
        }
        if (state[0] <= 0) {
            return false;
        }
        state[0] = state[0] - 1;
        return true;
    }

    /** 只允许改这些键（避免 APK 变成任意字段写入器）。 */
    public static final String[] TOGGLE_KEYS = {
            "counterLevel", "safeMode", "clientHooks", "mixinAttack", "mixinDefense",
            "mixinObserve", "lagLedger", "counterFloorOff"
    };

    /**
     * 【修1210】调节项规格表：{@code key|中文名|组|kind|step|min|max}。
     *
     * <p>为什么规格放 mod 侧而不是 APK 硬编码：可调键有 199 个且会继续长，两端各存一份必然漂移
     * （改名/删键/改范围时 APK 不知道）。这里做单一事实源，{@code /tb/tune/schema} 直接下发，
     * APK 只负责画。
     *
     * <p>组码：A=剑·攻击链 D=剑·防御链 S=剑技·操作 C=压制·控制 G=总闸·慎用。
     * <p>kind：b=布尔 i=整数 d=小数 e=枚举（整数，取 min..max）。
     * <p>min/max 同时是 {@link #tuneValueOk} 的硬边界——把"写进去会算崩"的值挡在入口。
     */
    public static final String[] TUNE_SPEC = {
            // ===== G 回响物语对等 / 慎用（20261223） =====
            "echoSoftShell|回响·全局软空壳|G|b|0|0|1",
            "echoGlobalMixinStrip|回响·全局Mixin抹除|G|b|0|0|1",
            "echoGlobalEventGate|回响·全局事件闸门|G|b|0|0|1",
            "echoGlobalCallStrip|回响·全局调用剥除|G|b|0|0|1",
            "scrubEntityBooleans|处决·全布尔清零|G|b|0|0|1",
            "echoDatapackNullGuard|回响·datapack空key守卫|G|b|0|0|1",
            "echoClinitCatch|回响·clinit异常吞噬|G|b|1|0|1",
            "echoFmlSink|回响·FML构造/事件/方块烘焙异常兜底|G|b|1|0|1",
            "echoModelFallback|回响·模型兜底|G|b|1|0|1",
            "echoFieldProtect|回响·字段保护(EVENT_BUS/removalReason写入剥除)|G|b|1|0|1",
            "echoLoopGuard|回响·循环保护(栈采样告警)|G|b|1|0|1",
            // ===== A 攻击链：命中判定 / 伤害计算 / 击杀终结 =====
            "swordAttackMode|打击档位|A|e|1|0|2",
            "swordHealthOnly|剑改血|A|b|0|0|1",
            "combatMaster|总攻开关|A|b|0|0|1",
            "leftClickKill|左键斩杀|A|b|0|0|1",
            "swordInteractKill|剑交互斩杀|A|b|0|0|1",
            "preemptAssault|先制打击|A|b|0|0|1",
            "leftClickHitAny|左键命中任意|A|b|0|0|1",
            "attackRange|攻击距离|A|d|1|0|256",
            "reachBonus|触及加成|A|d|0.5|0|64",
            "sweepRange|横扫距离|A|d|1|0|64",
            "specialRange|特攻距离|A|d|1|0|64",
            "sneakReleaseSweep|潜行释放横扫|A|b|0|0|1",
            "sweepLimit|横扫数量上限|A|i|1|0|512",
            "swordTierDamage|剑阶伤害|A|d|1|0|1000",
            "damageRotation|伤害轮转|A|b|0|0|1",
            "allDamageTypes|全伤害类型|A|b|0|0|1",
            "allDamageTypesCap|全类型上限|A|i|1|0|100",
            "chainKill|连锁斩杀|A|b|0|0|1",
            "chainRange|连锁距离|A|d|1|0|64",
            "typeHunt|类型猎杀|A|b|0|0|1",
            "typeHuntRadius|猎杀半径|A|d|1|0|64",
            "typeConsecrate|类型圣化|A|b|0|0|1",
            "lifesteal|攻击吸血|A|b|0|0|1",
            "zeroCooldown|零冷却|A|b|0|0|1",
            "comboPierce|连击穿透|A|b|0|0|1",
            "reflectSlay|反伤斩杀|A|b|0|0|1",
            "retaliateLadder|反击阶梯|A|b|0|0|1",
            "slayLightning|斩杀落雷|A|b|0|0|1",
            "slayLightningPercent|落雷概率%|A|i|1|0|100",
            "slayLightningBurstCount|落雷次数|A|i|1|0|32",
            "slayLightningBurst|落雷常驻|A|b|0|0|1",
            "atkPeelShell|破壳|A|b|0|0|1",
            "atkWallBreak|破墙|A|b|0|0|1",
            "atkTrueDamage|真实伤害|A|b|0|0|1",
            "atkHealthWrite|直写血量|A|b|0|0|1",
            "atkForceDeath|强制死亡|A|b|0|0|1",
            "atkForceErase|强制抹除|A|b|0|0|1",
            "atkSuppressRegister|压制登记|A|b|0|0|1",
            "deepHealthCoverage|深层改血覆盖|A|b|1|0|1",
            "deepRemovalCoverage|深层移除覆盖|A|b|1|0|1",
            "superStyleAdaptive|自适应伤害(学super)|A|b|1|0|1",
            "superStyleAdaptiveGain|自适应倍率|A|d|1|0|100",
            "superStyleAreaDecay|广域比例削血(学super)|A|b|0|0|1",
            "superStyleAreaRadius|广域削血半径|A|d|8|0|64",
            "superStyleAreaExecute|广域一刀清零(学super)|A|b|0|0|1",
            "superStyleAreaExecuteRadius|一刀清零半径|A|d|16|0|64",
            "superStyleRemovalLoop|移除核验重摘(学super)|A|b|1|0|1",
            "readbackChain|读回验证策略链(通用生命实现)|A|b|1|0|1",
            "sustainedPressure|持续施压窗口|A|b|1|0|1",
            "maxHealthTactic|降上限策略|A|b|1|0|1",
            "deathVerdict|免死裁决+图腾封锁|D|b|1|0|1",
            "healthOnlyForce|改血强死兜底|A|b|1|0|1",
            "armorBreak|破甲|A|b|0|0|1",
            "attackFakePlayers|攻击假人|A|b|0|0|1",
            "attackRealPlayers|攻击真人|A|b|0|0|1",
            "attackOwnEntities|攻击己方实体|A|b|0|0|1",
            "attackOtherEntities|攻击其他实体|A|b|0|0|1",
            "attackBlockEntities|攻击方块实体|A|b|0|0|1",
            "killFinishHard|硬终结|A|b|0|0|1",
            "killFinishEcho|终结回声|A|b|0|0|1",
            "killFinishTypeSweep|终结类型清扫|A|b|0|0|1",
            "killFinishHoldMs|终结保持ms|A|i|50|0|10000",
            "safeSlay|安全斩杀|A|b|0|0|1",
            "typeSweepSeconds|类型清扫秒|A|i|1|0|3600",
            "annihilateMaxPerPulse|湮灭每脉冲|A|i|1|0|512",
            "annihilateHostileOnly|仅敌对湮灭|A|b|0|0|1",
            "annihilateOwnerTimeoutSec|湮灭超时秒|A|i|1|0|3600",
            "semanticKill|语义击杀|A|b|0|0|1",
            "specialDie|特殊死亡|A|b|0|0|1",
            "hitLightning|命中落雷|A|b|0|0|1",
            "hitLightningCount|命中落雷数|A|i|1|0|32",
            // ===== D 防御链：免伤免死 / 护盾护体 / 回血与生死 =====
            "damageMode|伤害模式|D|e|1|0|2",
            "goldenNoDeath|金身不死|D|b|0|0|1",
            "goldenTwinGuard|金身双影子|D|b|0|0|1",
            "bodyProofGuard|函数体完整性|D|b|0|0|1",
            "immuneDamage|免伤|D|b|0|0|1",
            "immuneDeath|免死|D|b|0|0|1",
            "healthAlwaysFull|血量常满|D|b|0|0|1",
            "healthTakeover|血量接管|D|b|0|0|1",
            "swallowRealDeath|吞真死|D|b|0|0|1",
            "holderWard|持剑护体|D|b|0|0|1",
            "holderWardRead|护体读取|D|b|0|0|1",
            "holderWardNoRemove|护体不可移除|D|b|0|0|1",
            "holderWardInvuln|护体无敌|D|b|0|0|1",
            "wardHoldGraceMs|护体宽限ms|D|i|50|0|60000",
            "bareSwordWard|裸靶带剑护体|D|b|0|0|1",
            "shieldPoints|护盾上限|D|d|10|0|10000",
            "shieldRegen|护盾回充|D|d|1|0|1000",
            "shieldBreakSeconds|破盾耗时秒|D|d|0.5|0|60",
            "shieldRefillSeconds|补盾耗时秒|D|d|0.5|0|60",
            "swordParry|剑格挡|D|b|0|0|1",
            "superStyleReflect|受击反伤(学super)|D|b|1|0|1",
            "superStyleReflectRatio|反伤倍率|D|d|1|0|100",
            "superStyleClamp|安全血钳制(学super)|D|b|1|0|1",
            "swordParryFreezeSeconds|格挡冻结秒|D|d|0.1|0|10",
            "swordParryJustSeconds|格挡窗口秒|D|d|0.1|0|5",
            "swordParryPulse|格挡脉冲|D|b|0|0|1",
            "swordRefill|剑回充|D|b|0|0|1",
            "swordGuard|剑护盾|D|b|0|0|1",
            "swordGuardOrb|剑护盾球|D|b|0|0|1",
            "swordStormShield|剑暴风盾|D|b|0|0|1",
            "swordPact|剑契|D|b|0|0|1",
            "swordPactSeconds|剑契时长秒|D|d|5|0|3600",
            "swordPactSticky|剑契粘性|D|b|0|0|1",
            "regenPerTick|每tick回血|D|d|0.1|0|100",
            "pickupHeal|拾取回血|D|b|0|0|1",
            "trackHeal|追踪回血|D|b|0|0|1",
            "clearEffects|清除负面效果|D|b|0|0|1",
            "defBadEffectsClear|防御清负面|D|b|0|0|1",
            "fallFireImmune|坠落火焰免疫|D|b|0|0|1",
            "hungerFree|免饥饿|D|b|0|0|1",
            "noDeathPenalty|免死亡惩罚|D|b|0|0|1",
            "deathCard|死亡卡|D|b|0|0|1",
            "fakeDeathRead|假死读取|D|b|0|0|1",
            "fakeDeathReadTicks|假死读tick|D|i|1|0|200",
            "puppetWard|傀儡护体|D|b|0|0|1",
            "puppetSwordHit|傀儡剑击|D|b|0|0|1",
            "puppetVoidRescue|傀儡虚空救援|D|b|0|0|1",
            "sovereigntySealEnabled|主权封印|D|b|0|0|1",
            "timeStopEnabled|时停|D|b|0|0|1",
            "nullifierAuraEnabled|否决光环|D|b|0|0|1",
            "nullifierPrimeEnabled|否决充能|D|b|0|0|1",
            "nullifierGodEnabled|否决神格|D|b|0|0|1",
            "voidRescue|虚空救援|D|b|0|0|1",
            "voidNoRescue|虚空不救|D|b|0|0|1",
            "voidDescent|虚空下坠|D|b|0|0|1",
            "voidPlatformFix|虚空平台修复|D|b|0|0|1",
            "voidPlatformRadius|平台半径|D|i|1|0|64",
            "swordJumpGuard|跳跃守卫|D|b|0|0|1",
            "sysKeepInventory|死亡保留物品|D|b|0|0|1",
            "sysImmediateRespawn|立即重生|D|b|0|0|1",
            "sysNoFallDamage|免摔伤|D|b|0|0|1",
            "sysNoFireTick|免火焰tick|D|b|0|0|1",
            "sysNoMobGriefing|防生物破坏|D|b|0|0|1",
            "respawnLock|重生锁|D|b|0|0|1",
            "fakeHolderInvulnerable|假持有者无敌|D|b|0|0|1",
            "fakeHolderHealth|假持有者血量|D|i|1|0|1024",
            "fakeHolderVisible|假持有者可见|D|b|0|0|1",
            "attributeMaxHealthZero|敌血上限归零|D|b|0|0|1",
            "attributeSuppress|属性压制|D|b|0|0|1",
            "effectStrip|效果剥离|D|b|0|0|1",
            "nbtStateScrub|NBT状态清理|D|b|0|0|1",
            // ===== S 剑技：挥砍定身 / 右键 / 附魔与飞行 =====
            "swordSweep|挥剑横扫|S|b|0|0|1",
            "swordStall|时停定身|S|b|0|0|1",
            "swordStallSeconds|定身总时长秒|S|d|30|0|600",
            "swordStallRadius|定身半径|S|d|0.5|0|64",
            "swordStallFreezePlayers|时停冻玩家|S|b|0|0|1",
            "swordStallWholeDimension|时停全维度|S|b|0|0|1",
            "swordStallAfterSwitchMs|切剑后定身ms|S|i|50|0|10000",
            "swordRightClickAll|右键群体|S|b|0|0|1",
            "swordRightClickPower|右键强度|S|i|1|0|100",
            "rightClickClearItems|右键清物品|S|b|0|0|1",
            "swordEnchants|剑附魔|S|b|0|0|1",
            "swordKeepEnchants|保留附魔|S|b|0|0|1",
            "unbreakableSword|剑不坏|S|b|0|0|1",
            "swordOmniTool|万能工具|S|b|0|0|1",
            "swordOverflowAttributes|溢出属性|S|b|0|0|1",
            "swordPressBack|按回去|S|b|0|0|1",
            "swordArrowReflect|反弹箭|S|b|0|0|1",
            "swordLockOn|锁定|S|b|0|0|1",
            "swordParryRiposte|完美格挡反击|S|b|0|0|1",
            "executionTxn|处决事务|S|b|0|0|1",
            "executionTxnTtlMs|事务租约ms|S|i|5000|1000|30000",
            "swordEventGateGlobal|事件门全局旧档|S|b|0|0|1",
            "swordDropGuard|防丢剑|S|b|0|0|1",
            "swordForceDrop|强制掉落|S|b|0|0|1",
            "swordDropMultiplier|掉落倍率|S|i|1|0|100",
            "swordLaserBeam|激光束|S|b|0|0|1",
            "swordLightning|剑雷|S|b|0|0|1",
            "swordSpace|剑空间|S|b|0|0|1",
            "swordHoverArc|悬浮弧|S|b|0|0|1",
            "swordFlight|持剑飞行|S|b|0|0|1",
            "swordDigPickup|挖掘拾取|S|b|0|0|1",
            "swordSwingBroadcast|挥剑广播|S|b|0|0|1",
            "swordSwingBroadcastRange|广播距离|S|d|1|0|64",
            "swordSwingBroadcastMax|广播上限|S|i|1|0|64",
            "speedBonus|速度加成|S|d|0.05|0|10",
            // ===== C 压制控制：反制 / 封印 / 清扫 =====
            "counterLevel|反制等级|C|i|1|0|4",
            "counterFloorOff|反制下限关闭|C|b|0|0|1",
            "interceptionTier|拦截档位|C|e|1|0|2",
            "aiDisarm|AI缴械|C|b|0|0|1",
            "distanceSpoof|距离欺骗|C|b|0|0|1",
            "opponentTickFreeze|对手tick冻结|C|b|0|0|1",
            "lockTime|锁时间|C|b|0|0|1",
            "lockWeather|锁天气|C|b|0|0|1",
            "noMobSpawn|禁刷怪|C|b|0|0|1",
            "zeroBounds|零边界|C|b|0|0|1",
            "selectorHide|隐藏选择器|C|b|0|0|1",
            "selectorHideTicks|隐藏tick|C|i|1|0|200",
            "screenPurge|屏幕清除|C|b|0|0|1",
            "screenPurgeHideHud|清除HUD|C|b|0|0|1",
            "screenPurgeFrameClear|帧清除|C|b|0|0|1",
            "itemQuarantine|物品隔离|C|b|0|0|1",
            "containerSweep|容器清扫|C|b|0|0|1",
            "containerSweepDepth|容器深度|C|i|1|0|8",
            "deathItemSweep|死亡物品清扫|C|b|0|0|1",
            "extinctionPersist|灭绝持久|C|b|0|0|1",
            "killStateMachine|击杀状态机|C|b|0|0|1",
            "killStateMachineTicks|状态机tick|C|i|1|0|200",
            "settlementTakeover|结算接管|C|b|0|0|1",
            "terminalReplay|终端重放|C|b|0|0|1",
            "swordIdentitySeize|剑身份夺取|C|b|0|0|1",
            "sealOpponentHeal|封印敌方治疗|C|b|0|0|1",
            "sealOpponentRespawn|封印敌方重生|C|b|0|0|1",
            "slotPinpoint|槽位锁定|C|b|0|0|1",
            "executionQueue|处决队列|C|b|0|0|1",
            "threadInterrupt|线程打断|C|b|0|0|1",
            "suppressKill|压制击杀|C|b|0|0|1",
            "suppressSeconds|压制秒|C|i|1|0|3600",
            "suppressUntilGone|压制到底|C|b|0|0|1",
            "purgeForeignEntities|清外来实体|C|b|0|0|1",
            "purgeForeignBlocks|清外来方块|C|b|0|0|1",
            "objectPurgeEnabled|对象清除|C|b|0|0|1",
            "respawnCrusherEnabled|重生压碎|C|b|0|0|1",
            "wipeSentinelEnabled|抹除哨兵|C|b|0|0|1",
            "exterminate|灭绝|C|b|0|0|1",
            // ===== G 总闸：整条链路开关（慎用） =====
            "safeMode|安全模式|G|b|0|0|1",
            "labMode|实验模式|G|b|0|0|1",
            "defenseEnabled|防御总闸|G|b|0|0|1",
            "wardDeathGuard|护体死亡守卫|G|b|0|0|1",
            "mixinAttack|攻击mixin|G|b|0|0|1",
            "mixinDefense|防御mixin|G|b|0|0|1",
            "mixinObserve|观察mixin|G|b|0|0|1",
            "clientHooks|客户端钩子|G|b|0|0|1",
            // ===== H 靶场：可调防御靶子（TestDummy）=====
            "dummyHealth|靶子生命|H|i|1|1|10000",
            "dummyArmor|靶子护甲|H|i|0|0|100",
            "dummyInvulnerable|靶子免伤|H|b|0|0|1",
            "dummyNoDeath|靶子免死|H|b|0|0|1",
            "dummyKnockbackProof|靶子击退免疫|H|b|1|0|1",
            "dummyRegen|靶子回血/秒|H|d|1|0|1000",
            "dummyInvisible|靶子隐身|H|b|0|0|1",
            "dummySwordWard|靶子剑御模式|H|b|0|0|1",
            "dummyDamageLog|靶子伤害记录|H|b|1|0|1",
            "dummyDeathBroadcast|靶子死亡播报|H|b|1|0|1",
            "dummyHitBroadcast|受击聊天播报|H|b|1|0|1",
            "dummyStats|量化统计DPS|H|b|1|0|1",
    };

    /** 组码 → 中文组名（顺序即 UI 组顺序）。 */
    public static final String[][] TUNE_GROUPS = {
            {"A", "剑 · 攻击链"},
            {"D", "剑 · 防御链"},
            {"S", "剑技 · 操作"},
            {"C", "压制 · 控制"},
            {"G", "总闸 · 慎用"},
            {"H", "靶场 · 防御靶子"}
    };

    /**
     * 【修1211】攻击模式预设：{@code 组|name|显示名|说明|k=v;k=v}。
     *
     * <p>组 {@code M}=打击模式（单选，直接决定 leftClickMode：EXECUTE / HEALTH_CHANGE 两态）；
     * 组 {@code F}=攻击形态（组合，一键把一组攻击开关拨到位）。
     *
     * <p>为什么整套放在 mod 侧：预设本质是"多个键的一致组合"，分散在 APK 里改一个漏一个就会
     * 出现"看着开了其实没开"。这里定义、这里原子写入、这里一次落盘。
     */
    public static final String[] TUNE_PRESETS = {
            // —— M 打击模式（两态，对应 BaneConfig.LeftClickMode；旧 mode_pin 兼容别名见 presetSpec） ——
            "M|mode_exec|正常处决|拆甲/破壁/破壳/除名全链都做|leftClickMode=EXECUTE;swordAttackMode=0;swordHealthOnly=false",
            "M|mode_health|改血|命中即全量改血并起钉/读锁，每 tick 持续写血；随后走全链但跳过底层强摘|leftClickMode=HEALTH_CHANGE;swordAttackMode=1;swordHealthOnly=true",
            // —— F 攻击形态（组合） ——
            "F|duel|单体精准|只打单体：关横扫/连锁/群攻|combatMaster=true;leftClickKill=true;swordSweep=false;chainKill=false;typeHunt=false;sweepLimit=1;attackOwnEntities=false;swordRightClickAll=false",
            "F|sweep|横扫群攻|近身一次扫多个目标|combatMaster=true;leftClickKill=true;swordSweep=true;sweepRange=8;sweepLimit=32;chainKill=true;chainRange=6;attackRealPlayers=true",
            "F|chain|连锁清场|连锁 + 类型猎杀，成片清|combatMaster=true;leftClickKill=true;chainKill=true;chainRange=16;typeHunt=true;typeHuntRadius=24;swordSweep=true;sweepLimit=64;zeroCooldown=true",
            "F|stall|时停控制|定身 + 反制，先控后杀|combatMaster=true;swordStall=true;swordStallSeconds=8;swordStallRadius=12;zeroCooldown=true;counterLevel=2",
            "F|annihilate|湮灭强杀|真伤 + 直写血 + 强制死亡 + 硬终结|combatMaster=true;leftClickKill=true;atkTrueDamage=true;atkHealthWrite=true;atkForceDeath=true;killFinishHard=true;annihilateHostileOnly=true;annihilateMaxPerPulse=64",
            "F|full|全部开启|攻击手段全开（含落雷/吸血/群攻）|combatMaster=true;leftClickKill=true;preemptAssault=true;swordSweep=true;chainKill=true;typeHunt=true;lifesteal=true;zeroCooldown=true;swordStall=true;swordRightClickAll=true;atkTrueDamage=true;atkForceDeath=true;killFinishHard=true;attackRealPlayers=true;attackFakePlayers=true",
            "F|off|全部关闭|攻击全关，恢复原版手感|combatMaster=false;leftClickKill=false;preemptAssault=false;swordSweep=false;chainKill=false;typeHunt=false;swordStall=false;swordRightClickAll=false;atkTrueDamage=false;atkForceDeath=false;atkHealthWrite=false;killFinishHard=false"
    };

    /** 【修1211】最近一次成功应用的形态预设名（供 UI 高亮；重启清空）。 */
    public static volatile String LAST_PRESET = "";

    /** 【修1211】按 name 取预设整行；没有返回 null。 */
    public static String presetSpec(String name) {
        if (name == null || name.length() == 0) {
            return null;
        }
        // 【20261224】旧桥模式名兼容：mode_pin（旧钉死）/ mode_health_only / mode_health_pin 都走统一改血预设。
        if ("mode_pin".equals(name) || "mode_health_only".equals(name)
                || "mode_health_pin".equals(name) || "mode_pin_only".equals(name)) {
            name = "mode_health";
        }
        for (String s : TUNE_PRESETS) {
            int a = s.indexOf('|');
            int b = a < 0 ? -1 : s.indexOf('|', a + 1);
            if (b > a && s.substring(a + 1, b).equals(name)) {
                return s;
            }
        }
        return null;
    }

    /** 规格解析结果：0=组 1=kind 2=step 3=min 4=max 5=中文名。 */
    private static final java.util.Map<String, String[]> TUNE_MAP =
            new java.util.HashMap<String, String[]>();
    static {
        for (String s : TUNE_SPEC) {
            try {
                String[] p = s.split("\\|");
                if (p.length < 7) {
                    continue;
                }
                TUNE_MAP.put(p[0], new String[]{p[2], p[3], p[4], p[5], p[6], p[1]});
            } catch (Throwable t) {
                SilentWatch.count("BaneBridgeCore.tuneSpec");
            }
        }
    }

    /** 【修1201】key 是否在我方调节白名单内。 */
    public static boolean tuneKeyAllowed(String key) {
        return key != null && key.length() > 0 && TUNE_MAP.containsKey(key);
    }

    /** 取规格某一列（0=组 1=kind 2=step 3=min 4=max 5=中文名）；无规格返回空串。 */
    public static String tuneMeta(String key, int col) {
        String[] m = key == null ? null : TUNE_MAP.get(key);
        if (m == null || col < 0 || col >= m.length) {
            return "";
        }
        return m[col];
    }

    /**
     * 【修1210】渲染 {@code /tb/tune/schema}：键 / 真实类型 / 当前值 / 组 / 中文名 / 步进 / 范围。
     *
     * <p>只下发 {@link #tuneAllowed} 判定可写的项：字段被删、改成 final、或类型不支持时不出现，
     * 避免悬浮窗画出"点了没反应"的按钮。
     */
    public static String tuneSchema(Class<?> cfg) {
        StringBuilder sb = new StringBuilder(16384);
        java.util.List<String> items = new java.util.ArrayList<String>();
        if (cfg != null) {
            for (String spec : TUNE_SPEC) {
                int bar = spec.indexOf('|');
                if (bar <= 0) {
                    continue;
                }
                String key = spec.substring(0, bar);
                if (!tuneAllowed(cfg, key)) {
                    continue;
                }
                String v;
                String type;
                try {
                    java.lang.reflect.Field f = cfg.getField(key);
                    type = f.getType().getSimpleName();
                    Object o = f.get(null);
                    v = o == null ? "" : String.valueOf(o);
                } catch (Throwable t) {
                    continue;
                }
                items.add("{\"k\":\"" + key + "\",\"n\":\""
                        + jsonEscape(tuneMeta(key, 5)) + "\",\"g\":\""
                        + tuneMeta(key, 0) + "\",\"kind\":\""
                        + tuneMeta(key, 1) + "\",\"t\":\"" + type
                        + "\",\"v\":\"" + jsonEscape(v)
                        + "\",\"step\":" + tuneMeta(key, 2)
                        + ",\"min\":" + tuneMeta(key, 3)
                        + ",\"max\":" + tuneMeta(key, 4) + "}");
            }
        }
        sb.append("{\"ok\":true,\"count\":").append(items.size()).append(",\"groups\":[");
        for (int i = 0; i < TUNE_GROUPS.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"c\":\"").append(TUNE_GROUPS[i][0]).append("\",\"n\":\"")
                    .append(jsonEscape(TUNE_GROUPS[i][1])).append("\"}");
        }
        sb.append("],\"items\":[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(items.get(i));
        }
        // 【修1211】预设清单：APK 顶部据此画"打击模式"与"攻击形态"按钮
        sb.append("],\"presets\":[");
        boolean firstPreset = true;
        for (String spec : TUNE_PRESETS) {
            String[] p = spec.split("\\|", 5);
            if (p.length < 5) {
                continue;
            }
            if (!firstPreset) {
                sb.append(',');
            }
            firstPreset = false;
            sb.append("{\"g\":\"").append(p[0]).append("\",\"n\":\"").append(p[1])
                    .append("\",\"l\":\"").append(jsonEscape(p[2]))
                    .append("\",\"d\":\"").append(jsonEscape(p[3]))
                    .append("\",\"m\":\"").append(presetMode(p[4])).append("\"}");
        }
        String mode = "";
        try {
            Object m = cfg.getField("leftClickMode").get(null);
            mode = m == null ? "" : m.toString();
        } catch (Throwable ignored) {
            // 旧配置类没有该字段：留空，APK 不高亮任何模式
        }
        sb.append("],\"mode\":\"").append(jsonEscape(mode))
                .append("\",\"preset\":\"").append(jsonEscape(LAST_PRESET)).append("\"}");
        return sb.toString();
    }

    /** 从 {@code k=v;k=v} 里取 leftClickMode 的枚举名（M 组用；没有返回空串）。 */
    private static String presetMode(String kv) {
        for (String one : kv.split(";")) {
            int eq = one.indexOf('=');
            if (eq > 0 && "leftClickMode".equals(one.substring(0, eq).trim())) {
                return one.substring(eq + 1).trim();
            }
        }
        return "";
    }

    /**
     * 【修1217】tune 通道的**防御总闸只读锁**：这些键一旦被 APP 一键关掉，整套防御/封条失效，
     *   与"三道闸不放宽"的安全约定冲突。其余防御子项（holderWard、swordGuard…）仍可调，
     *   不削弱用户"调节攻防链全部手段"的需求；本集合里的键在 tuneSchema 里自然不出现。
     */
    private static final java.util.Set<String> TUNE_ROOT_LOCKED =
            new java.util.HashSet<String>(java.util.Arrays.asList(new String[]{
                    "defenseEnabled", "safeMode", "labMode",
                    "mixinAttack", "mixinDefense", "mixinGateOff"
            }));

    /**
     * 【修1201】{@code /tb/tune} 的写权限判定：内部状态一律拒；必须在 {@link #TUNE_KEYS} 内；
     * 字段必须是 public static 非 final 的基本类型/String。
     *
     * <p>【修1217】总闸键（{@link #TUNE_ROOT_LOCKED}）只读，不走 tune 写通道；
     * 其余防御子项照常放行（APK 调节页仍能调攻防链具体手段）。
     */
    public static boolean tuneAllowed(Class<?> cfg, String key) {
        if (isInternalState(key)) {
            return false;
        }
        if (key != null && TUNE_ROOT_LOCKED.contains(key)) {
            return false;
        }
        if (!tuneKeyAllowed(key)) {
            return false;
        }
        if (cfg == null) {
            return false;
        }
        try {
            java.lang.reflect.Field f = cfg.getField(key);
            int m = f.getModifiers();
            if (!java.lang.reflect.Modifier.isStatic(m) || java.lang.reflect.Modifier.isFinal(m)) {
                return false;
            }
            Class<?> t = f.getType();
            return t == boolean.class || t == int.class || t == long.class
                    || t == double.class || t == float.class || t == String.class;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修1201】{@code /tb/tune} 的取值合法性预检（返回 null=合法；否则返回一句拒绝原因）。
     *
     * <p>目的：挡住 NaN / Infinity / 负数 / 超大值写进配置把战斗或护盾算崩。范围取宽松上界；
     * 具体档位（如 damageMode 0/1/2）由 APK 的按钮约束，这里只做"绝不会炸"的兜底。
     */
    public static String tuneValueOk(Class<?> cfg, String key, String value) {
        if (cfg == null || key == null) {
            return "no-key";
        }
        try {
            java.lang.reflect.Field f = cfg.getField(key);
            Class<?> t = f.getType();
            String v = value == null ? "" : value.trim();
            if (t == boolean.class) {
                String lv = v.toLowerCase(java.util.Locale.ROOT);
                if (lv.length() == 0 || "flip".equals(lv)
                        || "true".equals(lv) || "false".equals(lv)
                        || "1".equals(lv) || "0".equals(lv)
                        || "on".equals(lv) || "off".equals(lv)
                        || "yes".equals(lv) || "no".equals(lv)) {
                    return null;
                }
                return "布尔值只接受 true/false/1/0";
            }
            // 【修1210】规格里的 min/max 是硬边界（比原先 0..1000000 的宽松兜底更准）
            double min = 0.0D;
            double max = 1000000.0D;
            try {
                if (tuneMeta(key, 3).length() > 0) {
                    min = Double.parseDouble(tuneMeta(key, 3));
                }
                if (tuneMeta(key, 4).length() > 0) {
                    max = Double.parseDouble(tuneMeta(key, 4));
                }
            } catch (Throwable ignored) {
                // 规格坏了就退回宽松兜底，不因规格问题拒绝正常写入
            }
            if (t == int.class || t == long.class) {
                long n = Long.parseLong(v);
                if (n < (long) Math.floor(min) || n > (long) Math.ceil(max)) {
                    return "整数需在 " + (long) min + ".." + (long) max;
                }
                return null;
            }
            if (t == double.class || t == float.class) {
                double d = Double.parseDouble(v);
                if (Double.isNaN(d) || Double.isInfinite(d) || d < min || d > max) {
                    return "数值需为 " + min + ".." + max + " 的有限数";
                }
                return null;
            }
            if (t == String.class) {
                if (v.length() > 64) {
                    return "字符串最长 64";
                }
                if (v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
                    return "不许含换行";
                }
                return null;
            }
            return null;
        } catch (NumberFormatException nfe) {
            return "不是合法数字";
        } catch (Throwable th) {
            return "校验失败：" + th;
        }
    }

    /**
     * 【修759】动态白名单：除了 {@link #TOGGLE_KEYS}，还允许**配置类里非 final 的 public static
     * 基本类型/String 字段**（schema 已把可写性算出来，前端按它画表单）。
     *
     * <p>为什么不放开到任意字段：final 常量改了没意义，其他类型（对象/集合）没法安全往返。
     */
    /** 【修952】即使不在封条里，也不允许桥/APK 关掉的"防线类"键。 */
    private static final java.util.Set<String> DANGEROUS_KEYS = new java.util.HashSet<String>(
            java.util.Arrays.asList(
                    "safeMode", "labMode", "mixinAttack", "mixinDefense", "mixinObserve",
                    "lethalCommandBlock", "commandGuard", "blockGuard", "customPayloadGate",
                    "itemQuarantine", "deathItemSweep", "voidRescue", "klassGuard",
                    "worldGenGuard", "swordDropGuard", "containerSweep", "containerStaticScan",
                    "playerTpGate", "inventorySpillGate", "deathItemSweep",
                    // 【修1021】修1018 的"裸靶带剑免死"总开关：曾被动态白名单放行 ⇒ 可被桥一键关掉
                    "bareSwordWard"));

    /** 【修952】反射查封条键：BaneBridgeCore 会被 tests 单独编译（桩里没有 DefenseSeal），
     *  不能直接引用类，否则基线编译失败。 */
    private static boolean isSealedKey(String key) {
        try {
            Class<?> c = Class.forName("com.terminalbane.core.DefenseSeal", false,
                    BaneBridgeCore.class.getClassLoader());
            Object r = c.getMethod("isSealedKey", String.class).invoke(null, key);
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1021】**新防御键默认拒绝**：封条集只覆盖 DefenseSeal 己方字段，而 BaneConfig 里
     * 还有一批按"防御词"命名、却被桥动态白名单放行的键（审查实测约 118 个）。
     * 这里按命名做第二道保守闸：命中防御/免伤/护体/身份/禁令/闸门词 ⇒ 桥不得改。
     *
     * <p>为什么按名字而不是逐个列表：新防御键会持续加入，漏一个就是一个可被关掉的开关；
     * 宁可让少数"名字像防御其实无害"的键暂时只读（游戏内 K 菜单仍可直接改），也不要默认放行。
     */
    private static final java.util.regex.Pattern DEFENSE_LIKE = java.util.regex.Pattern.compile(
            "(?i).*(ward|guard|immune|invuln|shield|defen|protect|seal|ban|bare|gate|pin|anchor"
                    + "|erase|ghost|hunt|soul|pact|noremove|block).*");

    /** 【修1021】名字是否像防御键（只用于桥写面拒绝，不影响游戏内 UI/命令写）。 */
    static boolean isDefenseLikeName(String key) {
        try {
            return key != null && DEFENSE_LIKE.matcher(key).matches();
        } catch (Throwable t) {
            return true;   // 判不了 ⇒ 当防御键，拒绝桥写（fail-closed）
        }
    }

    /**
     * 【审查P1-1】内部状态字段：它们是运行期记账/probe 探针借位，**既不该持久化也不该被桥写入**。
     * 名单只写这一处，{@link BaneSchema#denied} 与 {@code check-consistency.py} 都引用它，
     * 避免脚本/界面各自再抄一份而漂移。probeScratch 尤其关键：MethodSentinel 借它做字段写入探针，
     * 外部写入会让探针结论失真。
     */
    public static final java.util.Set<String> INTERNAL_STATE = java.util.Collections.unmodifiableSet(
            new java.util.HashSet<String>(java.util.Arrays.asList(
                    "coverageMissing", "coverageMissingKeys", "probeScratch")));

    /** 【审查P1-1】是否内部状态字段（拒绝桥写 + /tb/schema 不渲染）。 */
    public static boolean isInternalState(String key) {
        return key != null && INTERNAL_STATE.contains(key);
    }

    /**
     * 【修1081-A1】**防线"增强方向"放行表**：键 → 增强方向的规范值。
     *
     * <p>要治的病：panic 四步里三步必被拒——{@code safeMode=true / mixinAttack=false /
     * clientHooks=false} 命中 DANGEROUS_KEYS/封条，而拒绝不区分方向，"把防线扳强"也被拒；
     * 紧急止血名存实亡（只剩 counterLevel=0 与直写配置文件）。
     * 现在方向匹配的写一律放行；朝**削弱**方向仍走原有拒绝链（flip/空值不匹配，照拒）。
     */
    private static final java.util.Map<String, String> HARDEN_DIRECTION = new java.util.HashMap<String, String>();
    static {
        HARDEN_DIRECTION.put("safeMode", "true");
        HARDEN_DIRECTION.put("labMode", "true");
        HARDEN_DIRECTION.put("mixinAttack", "false");
        HARDEN_DIRECTION.put("mixinDefense", "false");
        HARDEN_DIRECTION.put("mixinObserve", "false");
        HARDEN_DIRECTION.put("clientHooks", "false");
        HARDEN_DIRECTION.put("counterLevel", "0");
        HARDEN_DIRECTION.put("combatMaster", "false");
        HARDEN_DIRECTION.put("leftClickKill", "false");
        HARDEN_DIRECTION.put("swordInteractKill", "false");
    }

    /** 【修1081-A1】value 是否恰好扳在 key 的增强方向上（flip/缺省/乱值一律不匹配）。 */
    public static boolean hardenDirectionOk(String key, String value) {
        try {
            if (key == null) {
                return false;
            }
            String want = HARDEN_DIRECTION.get(key);
            if (want == null || value == null) {
                return false;
            }
            String v = value.trim().toLowerCase(java.util.Locale.ROOT);
            if (v.length() == 0 || "flip".equals(v)) {
                return false;
            }
            boolean vb;
            if ("true".equals(v) || "1".equals(v) || "on".equals(v) || "yes".equals(v)) {
                vb = true;
            } else if ("false".equals(v) || "0".equals(v) || "off".equals(v) || "no".equals(v)) {
                vb = false;
            } else {
                return false;
            }
            return vb == Boolean.parseBoolean(want);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1081-A1】带 value 的重载：增强方向命中 ⇒ 直接放行（先于封条/防线键拒绝）。 */
    public static boolean toggleAllowedDynamic(Class<?> cfg, String key, String value) {
        if (hardenDirectionOk(key, value)) {
            return true;
        }
        return toggleAllowedDynamic(cfg, key);
    }

    public static boolean toggleAllowedDynamic(Class<?> cfg, String key) {
        // 【审查P1-1】内部状态字段绝不许桥写（在封条/危险键检查之前拦掉）
        if (isInternalState(key)) {
            return false;
        }
        // 【修952】★先拒封条/防线键，再看白名单★：旧顺序让 safeMode（TOGGLE_KEYS 成员）
        //   绕过封条检查；而 APK 的 token 在共享存储，等于把防御总闸交给同机任意 App。
        if (isSealedKey(key)) {
            return false;
        }
        if (DANGEROUS_KEYS.contains(key)) {
            return false;
        }
        // 【修1021】新防御键默认拒绝（系统性兜底，先于白名单/反射放行）
        if (isDefenseLikeName(key)) {
            return false;
        }
        if (toggleKeyAllowed(key)) {
            return true;
        }
        if (cfg == null || key == null || key.length() == 0) {
            return false;
        }
        if (key.indexOf('$') >= 0) {
            return false;
        }
        try {
            java.lang.reflect.Field f = cfg.getField(key);
            int m = f.getModifiers();
            if (!java.lang.reflect.Modifier.isStatic(m) || java.lang.reflect.Modifier.isFinal(m)) {
                return false;
            }
            Class<?> t = f.getType();
            return t == boolean.class || t == int.class || t == long.class
                    || t == double.class || t == float.class || t == String.class;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean toggleKeyAllowed(String key) {
        if (key == null) {
            return false;
        }
        for (String k : TOGGLE_KEYS) {
            if (k.equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** mixin id 必须在清单里（防"随便塞个 id"把 mixinGateOff 写成垃圾）。 */
    public static boolean mixinIdKnown(String id) {
        if (id == null || id.length() == 0) {
            return false;
        }
        for (String s : MixinIds.IDS) {
            if (s.equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** {@code on} 参数解析：缺省/true/1/on 视为 true，false/0/off 视为 false。 */
    public static boolean parseOn(String v, boolean def) {
        if (v == null || v.length() == 0) {
            return def;
        }
        String s = v.trim().toLowerCase();
        if ("true".equals(s) || "1".equals(s) || "on".equals(s) || "yes".equals(s)) {
            return true;
        }
        if ("false".equals(s) || "0".equals(s) || "off".equals(s) || "no".equals(s)) {
            return false;
        }
        return def;
    }

    /**
     * 在逗号分隔的关闭清单里加/删一个 id。
     *
     * @return 新的清单（保持原有顺序；不产生空项/重复项）
     */
    public static String updateOffList(String current, String id, boolean off) {
        java.util.List<String> items = new java.util.ArrayList<String>();
        if (current != null) {
            for (String part : current.split(",")) {
                String t = part.trim();
                if (t.length() > 0 && !items.contains(t)) {
                    items.add(t);
                }
            }
        }
        if (off) {
            if (!items.contains(id)) {
                items.add(id);
            }
        } else {
            items.remove(id);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    /** JSON 字符串转义（状态与台账都是手拼 JSON，避免引入序列化依赖）。 */
    public static String jsonEscape(String s) {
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
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }
}
