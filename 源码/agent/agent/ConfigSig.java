package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.Properties;

/**
 * 【修1050 · 审查 P0-8】**配置文件完整性签名**。
 *
 * <p><b>问题</b>：{@code /storage/emulated/0/FCL/terminalbane-agent.properties} 是公共可写目录，
 * 任何 App 写一行 {@code enabled=false} / {@code antiPurge=false} / {@code cmdFileEnabled=true}
 * 就能让 agent 整体哑火或复活无鉴权命令通道，而且解析失败还会静默用默认值继续跑。
 *
 * <p><b>修法（TOFU + 篡改检测）</b>：
 * <ul>
 *   <li>文件末尾带一行 {@code #tb-sig=<HMAC>}，覆盖签名行之前的**全部正文**；</li>
 *   <li>首次（无签名）⇒ 接受并立即签名（用户自己写的配置也算首次）；</li>
 *   <li>签名不符 ⇒ 视为被第三方改过：**安全键一律沿用上次已签名副本**，非安全键接受，
 *       然后重新签名并告警留档；</li>
 *   <li>已签名副本固定写到 {@code <path>.signed.bak}，它就是"上次已知良好"。</li>
 * </ul>
 *
 * <p><b>【修1052】密钥必须跨进程稳定</b>：原实现借 {@link TBKey#macHex} 签名，而 TBKey 的密钥是
 * <b>每个进程随机生成</b>（那是给 g1/g2/f5「同进程自签自验」用的）。
 * 拿它做跨进程的配置文件签名 ⇒ 每次启动算出来的签名都不同 ⇒ <b>每次都判"被篡改"</b>，
 * 用户每次开机都看到一条"可能被第三方改过"的告警（而且真实被改时这条告警也没有任何区分度了）。
 * 现在 ConfigSig 用**自己派生的固定密钥**（SHA-256(领域串)），与 TBKey 解耦；
 * 同时避开 {@code TBKey.macHex} 里的 {@code OursOnly.requireTrusted} —— 配置加载早期信任根可能还没就绪。
 * 签名行同时升到 {@code #tb-sig2=}，旧 {@code #tb-sig=} 视为"未签名"平滑升级（不会被误判成篡改）。
 *
 * <p><b>诚实边界</b>：密钥内嵌在 agent 里，能挡住"随手改文件"的脚本，挡不住逆向者。
 * 这是**提高门槛 + 破坏留痕**，不是密码学证明。
 */
final class ConfigSig {

    static final int OK = 0;
    static final int UNSIGNED = 1;
    static final int TAMPERED = 2;

    /** 【修1052】签名行标记升到 v2（算法换密钥 ⇒ 旧行不能再当"已签名"用）。 */
    private static final String MARK = "#tb-sig2=";
    /** 旧版签名行：只用于"写新签名时顺手删掉"，不参与校验。 */
    private static final String LEGACY_MARK = "#tb-sig=";

    /** 【修1052】配置签名专用密钥（固定派生，跨进程稳定）。 */
    private static final byte[] CONFIG_KEY = deriveKey();

    private static byte[] deriveKey() {
        try {
            byte[] seed = ("TerminalBane/config-integrity/v2/"
                    + "7f3c9a51d84b2e06fc1a5d7390be24c8"
                    + "|cfg|sig|do-not-change-without-bumping-MARK").getBytes("UTF-8");
            return java.security.MessageDigest.getInstance("SHA-256").digest(seed);
        } catch (Throwable t) {
            return new byte[]{0x54, 0x42, 0x43, 0x66, 0x67, 0x53, 0x69, 0x67};
        }
    }

    /** 【修1052】本类自己的 HMAC（不走 TBKey：它的密钥是进程随机的，跨进程必失效）。 */
    private static String hmacHex(String body) {
        try {
            javax.crypto.Mac m = javax.crypto.Mac.getInstance("HmacSHA256");
            m.init(new javax.crypto.spec.SecretKeySpec(CONFIG_KEY, "HmacSHA256"));
            byte[] d = m.doFinal(body == null ? new byte[0] : body.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (int i = 0; i < d.length; i++) {
                sb.append(Character.forDigit((d[i] >> 4) & 0xF, 16))
                        .append(Character.forDigit(d[i] & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private ConfigSig() {
    }

    /** 校验结果。文件不存在 ⇒ OK（用默认值）。 */
    static int verify(String path) {
        try {
            File f = new File(path);
            if (!f.isFile()) {
                return OK;
            }
            String body = readText(f);
            if (body == null) {
                return UNSIGNED;
            }
            String sig = extractSig(body);
            if (sig == null) {
                return UNSIGNED;
            }
            String stripped = stripSig(body);
            String want = hmacHex(stripped);
            return want.equalsIgnoreCase(sig) ? OK : TAMPERED;
        } catch (Throwable t) {
            AgentLog.count("silent:configSig");
            return UNSIGNED;
        }
    }

    /** 写入签名行，并把签名版本备份到 {@code <path>.signed.bak}。失败静默（只读介质不致命）。 */
    static void sign(String path) {
        try {
            File f = new File(path);
            if (!f.isFile()) {
                return;
            }
            String body = readText(f);
            if (body == null) {
                return;
            }
            String stripped = stripSig(body);
            if (stripped.length() == 0) {
                return;
            }
            String want = hmacHex(stripped);
            String have = extractSig(body);
            boolean sigOk = want.equalsIgnoreCase(have == null ? "" : have);
            File bak = new File(path + ".signed.bak");
            long wantLen = -1L;
            try {
                wantLen = stripped.getBytes("UTF-8").length + (MARK + want + "\n").getBytes("UTF-8").length;
            } catch (Throwable ignored) {
                wantLen = -1L;
            }
            if (sigOk && bak.isFile() && wantLen > 0 && bak.length() == wantLen) {
                return;   // 已签名且备份在 ⇒ 不重复写盘
            }
            String out = stripped + MARK + want + "\n";
            if (!sigOk) {
                writeText(f, out);
            }
            writeText(bak, out);
        } catch (Throwable t) {
            AgentLog.count("silent:configSig");
        }
    }

    /** 上次已签名副本路径。 */
    static String backupPath(String path) {
        return path + ".signed.bak";
    }

    /**
     * 【修1050】签名失效时的安全兜底：把新文件里**安全键**的值换成备份里的值。
     *
     * @return 被回滚的键数（0 表示新文件只改了非安全键，可以接受）
     */
    static int pinSafetyKeys(String path) {
        try {
            File f = new File(path);
            File bak = new File(backupPath(path));
            if (!f.isFile() || !bak.isFile()) {
                return 0;
            }
            Properties nu = loadProps(f);
            Properties old = loadProps(bak);
            if (nu == null || old == null) {
                return 0;
            }
            int rolled = 0;
            for (Object k : nu.keySet().toArray()) {
                String key = String.valueOf(k);
                if (!SecurityFloor.isSafetyKey(key)) {
                    continue;
                }
                String nv = nu.getProperty(key);
                String ov = old.getProperty(key);
                if (ov == null) {
                    continue;
                }
                if (!ov.equals(nv)) {
                    nu.setProperty(key, ov);
                    rolled++;
                }
            }
            if (rolled == 0) {
                return 0;
            }
            // 回写被钉死后的安全值
            StringBuilder sb = new StringBuilder();
            sb.append("# 【修1050】签名失效 ⇒ 安全键已回滚为上次已签名副本的值\n");
            for (Object k : nu.keySet().toArray()) {
                String key = String.valueOf(k);
                sb.append(key).append('=').append(nu.getProperty(key, "")).append('\n');
            }
            writeText(f, sb.toString());
            AgentLog.warn("[修1050 配置完整性] 配置文件签名不符 ⇒ 已把 " + rolled
                    + " 个安全键回滚为上次已签名值（" + path + "）｜"
                    + "如果你是在手改配置：请把末行 #tb-sig2= 整行删掉再重启（视为本人修改，会自动重签）");
            ActionLedger.record("configTamper", path + "｜回滚安全键 " + rolled + " 个");
            return rolled;
        } catch (Throwable t) {
            AgentLog.count("silent:configSig");
            return 0;
        }
    }

    private static Properties loadProps(File f) {
        InputStreamReader in = null;
        try {
            Properties p = new Properties();
            in = new InputStreamReader(new FileInputStream(f), "UTF-8");
            p.load(in);
            return p;
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String extractSig(String body) {
        try {
            int idx = body.lastIndexOf(MARK);
            if (idx < 0) {
                return null;
            }
            int start = idx + MARK.length();
            int end = body.indexOf('\n', start);
            if (end < 0) {
                end = body.length();
            }
            String s = body.substring(start, end).trim();
            return s.length() == 32 || s.length() == 64 ? s : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 删除签名行（保留其余正文原样，签名计算必须与写入时逐字节一致）。
     *  【修1052】v2 行删掉之外，旧版 {@code #tb-sig=} 行也一起删（否则它会被算进正文永久留着）。 */
    private static String stripSig(String body) {
        String b = stripOne(body, MARK);
        return stripOne(b, LEGACY_MARK);
    }

    private static String stripOne(String body, String mark) {
        int idx = body.lastIndexOf(mark);
        if (idx < 0) {
            return body;
        }
        int lineStart = body.lastIndexOf('\n', idx);
        lineStart = lineStart < 0 ? 0 : lineStart + 1;
        int end = body.indexOf('\n', idx);
        end = end < 0 ? body.length() : end + 1;
        return body.substring(0, lineStart) + body.substring(end);
    }

    static String readText(File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.max(64, f.length()));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static boolean writeText(File f, String text) {
        OutputStream out = null;
        try {
            out = new FileOutputStream(f);
            out.write(text.getBytes("UTF-8"));
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
