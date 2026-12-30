package com.terminalbane.agent;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 【第32轮修240】会话密钥与签名（信任面 g1/g2/f5 三用）。
 * <ul>
 *   <li>g1：lifesources.txt 首行 {@code # mac=} —— HMAC-SHA256(会话密钥, 文件正文)；</li>
 *   <li>g2：tb_game_ready 同款 mac（防伪造 world=1 骗开就绪门 ⇒ 重现修60/65 自爆）；</li>
 *   <li>f5：日志滚动短码 {@code «xxxx»}（防预植假日志骗"防线生效自证"）。</li>
 * </ul>
 * 密钥 = 进程内随机（类加载时生成），<b>不落盘、不进系统属性</b>（修222 的 tb.fileNonce 可被读取 = 老坑）。
 * 算 mac / 取码一律过 {@link OursOnly} 调用者校验 —— 否则"mac 预言机"会让签名形同虚设（攻击者拿任意正文来求签）。
 * 诚实边界：同 uid 对手若把字节码注入我方类（L1 全破）或 hook Throwable.getStackTrace（修157 形态），
 * 调用者判定可被骗 —— 属 L1 攻防（另有清单）；jar 级信任根在修249（双向 pin 哈希）补。
 */
public final class TBKey {
    private static final byte[] K = new byte[32];

    static {
        try {
            new java.security.SecureRandom().nextBytes(K);
        } catch (Throwable t) {
            java.util.Arrays.fill(K, (byte) 0x5A);
        }
    }

    /** f5 滚动短码缓存（每分钟一换）。 */
    private static volatile long TAG_BUCKET = -1L;
    private static volatile String TAG_CACHE = "";

    private TBKey() {
    }

    private static String hmac(String body) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(K, "HmacSHA256"));
            byte[] d = m.doFinal(body == null ? new byte[0] : body.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (int i = 0; i < d.length; i++) {
                sb.append(Character.forDigit((d[i] >> 4) & 0xF, 16)).append(Character.forDigit(d[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 文件签名（g1/g2）。调用者必须可信 —— 防"mac 预言机"给投毒文件代签。
     * <p>【修1083】鉴权口径从"全栈干净"改为"**直呼者干净**"：12-02 局实锤——mod 的
     * {@code TbMac.mac} 常在**对手触发的事件链**里执行（对手帧就挂在调用栈深处，
     * 例如 {@code 某内容模组.某内容模组.MyHelper} 触发的 {@code Suppressor.shouldReject → LifeSourceTrace.save}），
     * 全栈扫描必被对手帧打断 ⇒ mac 恒返回空、名单恒"未过签" ⇒ g1 断链规则整局哑火
     * （日志：签名缺失/校验失败 + "嫌疑调用者 某内容模组.某内容模组.MyHelper"——其实那是 mod 自己在调）。
     * 直呼者判据：跳过反射帧后紧邻帧 ∈ {我方 agent 包, mod 的 com.terminalbane.core/client/...}
     * 才放行 —— 对手直接调用时紧邻帧就是它自己，照样拒。
     */
    public static String macHex(String body) {
        OursOnly.requireDirectCaller("TBKey.macHex",
                "com.terminalbane.agent.", "com.terminalbane.core.",
                "com.terminalbane.client.", "com.terminalbane.net.");
        String v = hmac(body);
        return v.length() == 0 ? "0" : v;
    }

    /** f5 每分钟滚动短码（日志行尾 {@code «xxxx»}；防"预植假日志"，非防实时伪造 —— 诚实边界见类注释）。 */
    public static String minuteTag() {
        try {
            long bucket = TrustedClock.monoMillis() / 60000L;
            if (bucket != TAG_BUCKET || TAG_CACHE.length() == 0) {
                String h = hmac("tag:" + bucket);
                TAG_CACHE = h.length() >= 4 ? h.substring(0, 4) : "0000";
                TAG_BUCKET = bucket;
            }
            return TAG_CACHE;
        } catch (Throwable t) {
            return "0000";
        }
    }
}
