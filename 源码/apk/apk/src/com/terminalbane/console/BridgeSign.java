package com.terminalbane.console;

/**
 * 【修1025-APK】桥写面 HMAC 签名（纯 Java，无 android 依赖，容器内可单测）。
 *
 * <p>为什么单独抽成一个类：签名规范串必须与 mod 侧 {@code BaneBridgeCore.sigBase} 完全一致，
 * 否则 {@code bridgeSigEnforce=true} 时 APK 的写面会被全部 403。抽出来后
 * {@code tests/test_apk_sig.py} 可以在容器里直接编译并与 mod 的规范串/HMAC 做交叉断言。
 *
 * <p>规范串（与 COMPAT.md / BaneBridgeCore.sigBase 一致）：
 * {@code METHOD\npath\nbody\nts}，其中：
 * <ul>
 *   <li>path <b>不含 query</b>（mod 侧取 {@code ex.getRequestURI().getPath()}，见 BaneBridge.java:289）；</li>
 *   <li>body 为空用 {@code ""}；</li>
 *   <li>ts 为毫秒时间戳（mod 侧 ±30 秒窗口）。</li>
 * </ul>
 */
public final class BridgeSign {

    /** 与 mod BaneBridgeCore.SIG_SECRET 一致（改一处必须改两处；本常量只是默认值）。 */
    public static final String SIG_SECRET = "tb-990-cp-7f3a9c1d5e";

    /** 【修1102 · 审查 P1-9】实际使用的密钥：用户在 App 里配对写入的值（Store）优先，否则内置默认。
     *  <p>mod 侧对应的是 {@code config/terminalbane/bridge.secret} 或 {@code -Dtb.bridgeSecret}。
     *  两端是否同钥用 {@link #pairCode()} 对比（8 位摘要，不泄露密钥）。 */
    public static String secret() {
        try {
            String v = Store.get("bridge.secret", "");
            if (v != null) {
                v = v.trim();
                if (v.length() >= 8 && v.length() <= 64) {
                    return v;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：Store 未初始化时退回内置默认 */
        }
        return SIG_SECRET;
    }

    /** 【修1102】配对码：SHA-256(secret + "|tb-pair|v1") 前 8 位十六进制（与 mod 同规范）。 */
    public static String pairCode() {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((secret() + "|tb-pair|v1").getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                sb.append(Character.forDigit((d[i] >> 4) & 0xF, 16))
                        .append(Character.forDigit(d[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "????????";
        }
    }

    private BridgeSign() {
    }

    /**
     * 【修1025-APK】签名用的规范路径：去掉 {@code ?query} 部分。
     *
     * <p>这是 K1 的根因修复：旧实现把 {@code /tb/toggle?key=&value=} 整串塞进规范串，
     * 而 mod 只取 {@code getPath()}（不含 query），两边 HMAC 必然不同。
     */
    public static String sigPath(String path) {
        if (path == null) {
            return "";
        }
        int q = path.indexOf('?');
        return q >= 0 ? path.substring(0, q) : path;
    }

    /** 规范串：method\npath(去 query)\nbody\nts。 */
    public static String sigBase(String method, String path, String body, long ts) {
        return (method == null ? "" : method.toUpperCase(java.util.Locale.ROOT))
                + "\n" + sigPath(path)
                + "\n" + (body == null ? "" : body)
                + "\n" + ts;
    }

    /**
     * 【修1217】请求签名规范串：{@code METHOD\npath\nrawQuery\nbody\nts}。
     * 与 mod 侧 {@link com.terminalbane.core.BaneBridgeCore} 不可直接引用，靠同串约定。
     */
    public static String sigBaseWithQuery(String method, String path, String query,
                                          String body, long ts) {
        return (method == null ? "" : method.toUpperCase(java.util.Locale.ROOT))
                + "\n" + sigPath(path)
                + "\n" + (query == null ? "" : query)
                + "\n" + (body == null ? "" : body)
                + "\n" + ts;
    }

    /** 【修1217】带 query 的请求签名（写面用）；响应验签仍走旧 {@link #sign}。 */
    public static String signWithQuery(String secret, String method, String path, String query,
                                       String body, long ts) {
        try {
            String use = (secret == null || secret.length() == 0) ? secret() : secret;
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(use.getBytes("UTF-8"), "HmacSHA256"));
            byte[] out = mac.doFinal(sigBaseWithQuery(method, path, query, body, ts).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * HMAC-SHA256（十六进制小写）。
     *
     * <p>【修1031-APK】K5：{@code secret} 参数只为与 mod 侧实现保持同签名；**APK 调用方一律传
     * null**（= 内置 {@link #SIG_SECRET}）。私有密钥覆盖已删除——mod 读不到 APK 私有目录，
     * provision 后只会单方面换钥（写面 sigWarn/403、响应验签失败）。密钥协商留待 mod /tb/keys。
     */
    public static String sign(String secret, String method, String path, String body, long ts) {
        try {
            // 【修1102】未显式传密钥 ⇒ 用 App 配对保存的密钥（否则内置默认）
            String use = (secret == null || secret.length() == 0) ? secret() : secret;
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(use.getBytes("UTF-8"), "HmacSHA256"));
            byte[] out = mac.doFinal(sigBase(method, path, body, ts).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(out.length * 2);
            for (byte b : out) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            /* 允许：HMAC 算法缺失/密钥异常时返回空串，调用方按"未签名"处理（mod 会 warn/拒） */
            return "";
        }
    }

    /** 用当前配对密钥签名（Store 优先，其次内置默认）。 */
    public static String sign(String method, String path, String body, long ts) {
        return sign(null, method, path, body, ts);
    }

    // ================= 【修1030-APK】K5：mod 响应签名（修1029） =================
    //
    // mod BaneBridge.send() 对所有 /tb/* JSON 响应加两个头：
    //   X-TB-RTs  = 毫秒时间戳
    //   X-TB-RSig = HMAC-SHA256(SIG_SECRET, "RESP\n<httpStatus>\n<body>\n<ts>")
    // 旧 mod 没有这两个头 ⇒ APK 降级为"响应未签名"告警（不阻断）。

    /** 响应签名窗口（与 mod 写面签名一致：±30 秒）。 */
    public static final long RSIG_WINDOW_MS = 30000L;

    /** verifyResp 结果：有效。 */
    public static final int RSIG_OK = 2;
    /** verifyResp 结果：有头但无效（时间窗/篡改/密钥不符）。 */
    public static final int RSIG_BAD = 1;
    /** verifyResp 结果：无头（旧 mod）——只告警，不阻断。 */
    public static final int RSIG_MISSING = 0;

    /** 响应签名规范串：RESP\nstatus\nbody\nts（与 mod send() 逐字节一致）。 */
    public static String respBase(int status, String body, long ts) {
        return "RESP\n" + status + "\n" + (body == null ? "" : body) + "\n" + ts;
    }

    /**
     * 校验 mod 响应签名。
     *
     * @param secret 传 null（= 内置 SIG_SECRET，与 mod 当前实现一致）；不允许私有覆盖
     * @param status HTTP 状态码
     * @param body   响应体原文（UTF-8 解码后的字符串，一字不差）
     * @param rts    X-TB-RTs 头（可为 null）
     * @param rsig   X-TB-RSig 头（可为 null）
     * @return {@link #RSIG_OK} / {@link #RSIG_BAD} / {@link #RSIG_MISSING}
     */
    public static int verifyResp(String secret, int status, String body,
                                 String rts, String rsig, long nowMs) {
        if ((rts == null || rts.length() == 0) && (rsig == null || rsig.length() == 0)) {
            return RSIG_MISSING;
        }
        if (rts == null || rts.length() == 0 || rsig == null || rsig.length() == 0) {
            return RSIG_BAD;
        }
        try {
            long ts = Long.parseLong(rts.trim());
            long skew = nowMs - ts;
            if (skew > RSIG_WINDOW_MS || skew < -RSIG_WINDOW_MS) {
                return RSIG_BAD;
            }
            String want = sign(secret, "RESP", String.valueOf(status), body, ts);
            return constantTimeHex(want, rsig.trim()) ? RSIG_OK : RSIG_BAD;
        } catch (Throwable t) {
            /* 允许：头格式非法（非数字 ts 等）按"有头但无效"处理 */
            return RSIG_BAD;
        }
    }

    /** 常量时间比较十六进制签名（长度不同也走满 n 次）。 */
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
}
