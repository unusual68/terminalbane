package com.terminalbane.console;

/**
 * 【修1025-APK】K8：桥响应"成功/失败"判定（纯 Java，无 android 依赖，容器内可单测）。
 *
 * <p>为什么单独抽出来：1.8.9 之前各调用点各自判断——
 * <ul>
 *   <li>{@code BridgeClient.request} 对非 2xx 返回 {@code "HTTP 403 {…}"}；</li>
 *   <li>但 UI 只看 {@code r != null} ⇒ 403 exec-denied 被报成"已入队/已发送"；</li>
 *   <li>状态页更用 {@code raw != null} 当"桥通" ⇒ "HTTP 403 …" 也算通。</li>
 * </ul>
 * 现在统一走这里：{@link #okTrue(String)} 只认 HTTP 2xx（无 "HTTP " 前缀）且 JSON 里
 * 既没有 {@code "ok":false} 又有 {@code "ok":true}；{@link #failText(String)} 给一句人话。
 */
public final class BridgeReply {

    private BridgeReply() {
    }

    /** 响应是否明确成功（null / "HTTP 4xx …" / "ok":false 一律 false）。 */
    public static boolean okTrue(String r) {
        if (r == null || r.startsWith("HTTP ")) {
            return false;
        }
        if (r.indexOf("\"ok\":false") >= 0) {
            return false;
        }
        return r.indexOf("\"ok\":true") >= 0;
    }

    /** 把失败响应变成一句人话（给所有调用点统一用）。 */
    public static String failText(String r) {
        if (r == null) {
            return "桥没连通（127.0.0.1）";
        }
        // 【修1030-APK】K5：写面遇到"有签名头但校验失败"的响应时，BridgeClient 用这个合成错误
        //   让上层按失败处理——这里必须明示"响应签名无效"，不能只说"桥拒绝"。
        if (r.indexOf("\"err\":\"resp-sig-invalid\"") >= 0) {
            return "响应签名无效（可能被篡改或两端密钥不一致）：本操作按失败处理";
        }
        if (r.startsWith("HTTP ")) {
            return "桥拒绝/出错：" + r;
        }
        int e = r.indexOf("\"err\":\"");
        if (e >= 0) {
            int end = r.indexOf('"', e + 7);
            if (end > e) {
                return "被拒：" + r.substring(e + 7, end) + "（" + head(r) + "）";
            }
        }
        return "返回异常：" + head(r);
    }

    private static String head(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
