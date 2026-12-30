package com.terminalbane.agent;

import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * 【修1024】agent 命令面的**验证端**（审查 P0-3③）：{@code /tb/agent-cmd} 契约写的是
 * “同 JVM 直调 + token + HMAC”，但此前 agent 侧只是 {@code AgentSidecar.applyCommand(String)}
 * 的 public 直调 —— 没有 nonce、没有签名、没有调用者校验。
 *
 * <p>本类实现 agent 侧的挑战-响应：
 * <ol>
 *   <li>mod 侧先调 {@link #issueNonce()} 拿一次性 nonce（60 秒有效、最多 8 个在飞）；</li>
 *   <li>mod 侧算 {@code sig = TBKey.macHex("agentcmd|" + nonce + "|" + 命令原文)}；</li>
 *   <li>mod 侧调 {@code AgentSidecar.applyCommandSigned(raw, nonce, sig)}；agent 校验后单次消费 nonce。</li>
 * </ol>
 * 密钥是 {@link TBKey} 的**进程内随机 HMAC**（不落盘），签名只能由同进程可信方求出；
 * 重放被 nonce 单次消费挡住。
 *
 * <p><b>兼容/灰度</b>：配置键 {@code agentCmdSigRequired} 默认 false（mod 侧还没接签名时命令仍可用，
 * 但每次未签名命令只 WARN 一次并记账）；mod 侧接线后置 true ⇒ 无签名一律拒绝。
 * 这与 COMPAT proto=2 的“强制签名”目标一致，只是分两步上线。
 *
 * <p><b>诚实边界</b>：同 uid 对手若已能注入我方类（L1 全破），签名也可被绕过；本类抬高的是
 * “同 JVM 第三方直接反射/反射调 applyCommand”的门槛，不是密码学信任根。
 */
final class AgentCmdSig {

    private static final int MAX_PENDING = 8;
    private static final long NONCE_TTL_MS = 60000L;
    private static final SecureRandom RND = new SecureRandom();
    private static final ArrayDeque<Pending> PENDING2 = new ArrayDeque<Pending>();
    private static volatile boolean warnedUnsigned;
    private static final java.util.concurrent.atomic.AtomicLong OK = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong BAD = new java.util.concurrent.atomic.AtomicLong();
    private static volatile String lastNote = "未用";

    private AgentCmdSig() {
    }

    /** 发一个一次性 nonce（只给通过调用者校验的 mod 桥用；调用点由 AgentSidecar 把关）。 */
    static String issueNonce() {
        try {
            byte[] b = new byte[16];
            RND.nextBytes(b);
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < b.length; i++) {
                sb.append(Character.forDigit((b[i] >> 4) & 0xF, 16)).append(Character.forDigit(b[i] & 0xF, 16));
            }
            String n = sb.toString();
            synchronized (PENDING2) {
                PENDING2.addLast(new Pending(n, TrustedClock.monoMillis()));
                while (PENDING2.size() > MAX_PENDING) {
                    PENDING2.removeFirst();
                }
            }
            return n;
        } catch (Throwable t) {
            AgentLog.count("silent:cmdSig");
            return "";
        }
    }

    /** 校验并**消费** nonce；sig = HMAC("agentcmd|nonce|raw")。返回 true = 通过。 */
    static boolean verify(String raw, String nonce, String sig) {
        try {
            if (nonce == null || nonce.length() < 16 || sig == null || sig.length() < 16) {
                BAD.incrementAndGet();
                lastNote = "缺 nonce/sig";
                return false;
            }
            if (!consume(nonce)) {
                BAD.incrementAndGet();
                lastNote = "nonce 无效/过期/重放";
                return false;
            }
            String want = TBKey.macHex(base(raw, nonce));
            if (want.length() == 0 || !constantTimeHex(want, sig)) {
                BAD.incrementAndGet();
                lastNote = "签名不匹配";
                return false;
            }
            OK.incrementAndGet();
            lastNote = "已验签";
            return true;
        } catch (Throwable t) {
            BAD.incrementAndGet();
            lastNote = "校验异常";
            return false;
        }
    }

    /** 未签名命令的灰度提示（每进程一次）。 */
    static void warnUnsignedOnce(String cmd) {
        if (warnedUnsigned) {
            return;
        }
        warnedUnsigned = true;
        try {
            AgentLog.warn("[修1024 命令面] 收到**未签名**的 agent 命令（agentCmdSigRequired=false 灰度放行）："
                    + (cmd == null ? "" : cmd.length() > 40 ? cmd.substring(0, 40) + "…" : cmd)
                    + "｜mod 侧接线后请设 agentCmdSigRequired=true");
            ActionLedger.record("agentCmdUnsigned", cmd == null ? "" : cmd);
        } catch (Throwable t) {
            AgentLog.count("silent:cmdSig");
        }
    }

    static String line() {
        return "命令验签=过" + OK + "/拒" + BAD + "（最近：" + lastNote + "）";
    }

    // ── 内部 ──────────────────────────────────────────────────────────────

    private static String base(String raw, String nonce) {
        return "agentcmd|" + nonce + "|" + (raw == null ? "" : raw.trim());
    }

    private static final class Pending {
        final String nonce;
        final long at;

        Pending(String n, long t) {
            nonce = n;
            at = t;
        }
    }

    private static boolean consume(String nonce) {
        long now = TrustedClock.monoMillis();
        synchronized (PENDING2) {
            Iterator<Pending> it = PENDING2.iterator();
            while (it.hasNext()) {
                Pending p = it.next();
                if (now - p.at > NONCE_TTL_MS) {
                    it.remove();
                }
            }
            it = PENDING2.iterator();
            while (it.hasNext()) {
                Pending p = it.next();
                if (p.nonce.equals(nonce)) {
                    it.remove();
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean constantTimeHex(String a, String b) {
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
