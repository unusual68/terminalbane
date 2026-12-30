package com.terminalbane.console;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;

/**
 * 【修1025-APK】桥的身份固定/私有化（K5 的 APK 侧可落地部分）。
 *
 * <p>现状（K5）：mod 不签响应、HMAC 密钥内置在 APK、token 在 /sdcard（同机可读）
 * ⇒ 本机任意应用都能"读到 token + 解 APK 拿密钥"后伪造写请求，或在桥没起来时抢绑端口
 * 伪造 {@code /tb/state}。完整修法需要 mod 配合（响应签名/非对称密钥），契约已列给 integration；
 *
 * <p>【修1031-APK】K5 口径（与 mod 修1029 响应签名配套）：
 * <ul>
 *   <li>写面请求签名 / 响应签名校验**一律用内置 SIG_SECRET**（双端同版本）；
 *       不做 APK 私有目录的密钥覆盖——mod 读不到 APK 私有目录，provision 后只会单方面换钥，
 *       把写面打成 sigWarn/403 且响应验签失败（自伤）。密钥覆盖留待 mod 支持 /tb/keys 协商后
 *       再双端一起启用。</li>
 *   <li><b>TOFU 固定 mod/agent 指纹</b>：第一次读到 {@code modHash/agentHash} 时写进应用私有目录
 *       （{@code /data/data/com.terminalbane.console/files/bridge-pin.txt}，其他应用不可读），
 *       之后指纹变化就标"不可信"（能发现"应答来自另一份 mod"）。</li>
 *   <li><b>token 私有缓存</b>：每次成功读到 /sdcard token 就抄一份到私有目录；
 *       公共 token 文件被删/改时退回私有副本（凭据不再"只有公共存储一份"）。</li>
 * </ul>
 *
 * <p>这些是"抬高门槛 + 留痕"，不是密码学信任根（与 mod 注释同口径）。
 */
public final class BridgeTrust {

    private static volatile File dir;
    /** 已记住的 token（避免每个 HTTP 请求都重写私有文件）。 */
    private static volatile String lastToken = "";
    /** 已固定的指纹（读到过就不再重复读文件；指纹变化时再读）。 */
    private static volatile String pinCache = "";

    private BridgeTrust() {
    }

    /** TbApp.onCreate 调用一次（在 Application 上下文里拿私有目录）。 */
    public static void init(Context c) {
        try {
            dir = c.getFilesDir();
        } catch (Throwable t) {
            /* 允许：私有目录拿不到时全部功能降级为"不固定"，不影响桥本身 */
            dir = null;
        }
    }

    private static File file(String name) {
        File d = dir;
        return d == null ? null : new File(d, name);
    }

    /** 私有 token 缓存（无则返回空串）。 */
    public static String fallbackToken() {
        File f = file("bridge-token.cache");
        if (f == null || !f.isFile()) {
            return "";
        }
        return readTrim(f);
    }

    /** 记住最近一次读到的 token（私有目录）。失败静默：token 缓存只是兜底。 */
    public static void rememberToken(String token) {
        if (token == null || token.length() == 0 || token.equals(lastToken)) {
            return;
        }
        File f = file("bridge-token.cache");
        if (f == null) {
            return;
        }
        lastToken = token;
        write(f, token);
    }

    /**
     * TOFU 校验 mod/agent 指纹。
     *
     * @return 人类可读状态：首次固定 / 已固定一致 / 指纹变化 / 无法验证（老 mod 无指纹）
     */
    public static String checkFingerprint(String modHash, String agentHash) {
        File f = file("bridge-pin.txt");
        if (f == null) {
            return "无法固定（私有目录不可用）";
        }
        if ((modHash == null || modHash.length() == 0)
                && (agentHash == null || agentHash.length() == 0)) {
            return "无法验证（mod 未提供指纹）";
        }
        String want = "mod=" + nz(modHash) + "\nagent=" + nz(agentHash) + "\n";
        String cached = pinCache;
        String old = cached.length() > 0 ? cached : (f.isFile() ? readTrim(f) : "");
        pinCache = old;
        if (old.length() == 0) {
            pinCache = want.trim();
            write(f, want);
            return "首次固定（mod=" + shortHash(modHash) + " agent=" + shortHash(agentHash) + "）";
        }
        if (old.equals(want.trim())) {
            return "已固定一致（mod=" + shortHash(modHash) + "）";
        }
        // 【修1053-APK】不再把新指纹写回基线：旧实现 `pinCache = want.trim()` 之后，
        //   同一进程里第二次轮询（悬浮窗每 3 秒一次）就变回"已固定一致"⇒ 告警最多活 3 秒，
        //   TOFU 形同虚设。现在保持旧基线持续告警，直到用户点"接受当前指纹"（{@link #accept}）。
        pinCache = old;
        return "⚠ 指纹变化（基线 " + pinned(old, "mod=") + " → 当前 " + shortHash(modHash)
                + "）：可能换了 jar（确认是本人升级后点“接受当前指纹”），或应答来源不可信";
    }

    /**
     * 【修1053-APK】把**当前**看到的一对指纹设为新基线（用户确认"这是我换的 jar"）。
     *
     * @return 是否写成功（私有目录不可用时 false）
     */
    public static boolean accept(String modHash, String agentHash) {
        File f = file("bridge-pin.txt");
        if (f == null) {
            return false;
        }
        String want = "mod=" + nz(modHash) + "\nagent=" + nz(agentHash) + "\n";
        pinCache = want.trim();
        return write(f, want);
    }

    private static String pinned(String text, String prefix) {
        for (String line : text.split("\n")) {
            if (line.startsWith(prefix)) {
                return shortHash(line.substring(prefix.length()));
            }
        }
        return "?";
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String shortHash(String h) {
        if (h == null || h.length() == 0) {
            return "?";
        }
        return h.length() <= 12 ? h : h.substring(0, 12);
    }

    private static String readTrim(File f) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            /* 允许：私有文件读失败按"没有"处理 */
            return "";
        } finally {
            Store.close(r);
        }
    }

    /** 【修1053-APK】返回是否写成功（供"接受当前指纹"把失败亮给用户，不再吞掉）。 */
    private static boolean write(File f, String text) {
        FileOutputStream os = null;
        try {
            os = new FileOutputStream(f);
            os.write((text == null ? "" : text).getBytes("UTF-8"));
            os.flush();
            return true;
        } catch (Throwable t) {
            /* 允许：私有文件写失败只失去固定/缓存能力 */
            return false;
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
}
