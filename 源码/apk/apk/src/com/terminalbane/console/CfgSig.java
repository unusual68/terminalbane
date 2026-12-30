package com.terminalbane.console;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * 【修1053-APK】agent 配置完整性签名 —— 与 agent 侧 {@code ConfigSig}（修1050/修1052）**同算法**。
 *
 * <p><b>为什么 APK 必须自己重签</b>：agent 修1050 起给
 * {@code /storage/emulated/0/FCL/terminalbane-agent.properties} 末行加
 * {@code #tb-sig2=<HMAC>}。APK 1.8.12 的 {@link AgentProps#setKey} 只做行级替换、不重算签名，
 * 于是"在 APK 里改一个开关"在 agent 下次启动时会被判成**第三方篡改**：
 * 安全键（safeMode/antiPurge/guard* 等 14/16 个界面开关）被回滚为上次已签名值，
 * {@code pinSafetyKeys} 还会把整份配置重写成裸 {@code k=v}（1000+ 行注释全丢），
 * 用户却只看到 APK 提示"已写入"。——这是 修1050 引入的**跨端签名裂缝**，APK 侧必须补上。
 *
 * <p><b>算法逐字节对齐 agent {@code ConfigSig}</b>：
 * <ul>
 *   <li>密钥 = SHA-256(固定领域串)，与 agent 的 {@code CONFIG_KEY} 完全一致（不依赖 APK 私密数据）；</li>
 *   <li>签名覆盖"删掉签名行后的全部正文"，UTF-8 字节；</li>
 *   <li>写入 = 正文（保证以 \n 结尾）+ {@code #tb-sig2=<hex>} + \n；</li>
 *   <li>同时更新 {@code <path>.signed.bak}，语义与 agent 的"上次已知良好"一致。</li>
 * </ul>
 *
 * <p><b>诚实边界</b>：密钥是内嵌可推导的，它挡"随手改文件"的脚本，不挡逆向者 —— 与 agent 侧
 * 同一档位；但**必须两端同算法**，否则合法控制台会被自己的防护判成攻击者。
 */
public final class CfgSig {

    /** 与 agent ConfigSig.MARK 一致（v2）。 */
    static final String MARK = "#tb-sig2=";
    /** 旧版签名行：写入时顺手删掉，不参与校验（与 agent 一致）。 */
    static final String LEGACY_MARK = "#tb-sig=";

    /** 与 agent ConfigSig.CONFIG_KEY 同源（改一处必须改两处）。 */
    private static final byte[] CONFIG_KEY = deriveKey();

    private CfgSig() {
    }

    private static byte[] deriveKey() {
        try {
            byte[] seed = ("TerminalBane/config-integrity/v2/"
                    + "7f3c9a51d84b2e06fc1a5d7390be24c8"
                    + "|cfg|sig|do-not-change-without-bumping-MARK").getBytes("UTF-8");
            return java.security.MessageDigest.getInstance("SHA-256").digest(seed);
        } catch (Throwable t) {
            /* 允许：算法缺失时用固定兜底字节（与 agent 同值，至少两端仍一致） */
            return new byte[]{0x54, 0x42, 0x43, 0x66, 0x67, 0x53, 0x69, 0x67};
        }
    }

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
            /* 允许：HMAC 不可用时返回空串，调用方按"重签失败"回滚，不留下错签名 */
            return "";
        }
    }

    /**
     * 给配置文件重算并写入签名行（含 {@code .signed.bak}）。
     *
     * @return true = 已写入可被 agent 校验通过的签名
     */
    static boolean signFile(File f) {
        if (f == null || !f.isFile()) {
            return false;
        }
        String body = readText(f);
        if (body == null) {
            return false;
        }
        String stripped = stripSig(body);
        if (stripped.length() == 0) {
            return false;
        }
        // agent 的 stripOne 删除"标记所在的整行"：若正文末尾没有换行，签名会接在最后一个键值
        // 后面，下次 strip 会把那一行一起删掉 ⇒ 必须保证换行。
        if (!stripped.endsWith("\n")) {
            stripped = stripped + "\n";
        }
        String sig = hmacHex(stripped);
        if (sig.length() == 0) {
            return false;
        }
        String out = stripped + MARK + sig + "\n";
        boolean ok = writeText(f, out);
        // 与 agent sign() 一致：同步"上次已知良好"副本（失败不致命，agent 下次会自己重建）。
        writeText(new File(f.getAbsolutePath() + ".signed.bak"), out);
        return ok;
    }

    /** 当前文件里的签名是否与正文匹配（仅用于界面提示/自检）。 */
    static boolean verify(File f) {
        String body = readText(f);
        if (body == null) {
            return false;
        }
        String sig = extractSig(body);
        if (sig == null) {
            return false;
        }
        return hmacHex(stripSig(body)).equalsIgnoreCase(sig);
    }

    /**
     * 把 agent 视角的"签名行"从正文里删掉（与 {@code ConfigSig.stripSig} 逐字节一致）：
     * 先删最后一个 v2 行，再删最后一个旧版行，各删"整行"（含行尾换行）。
     */
    static String stripSig(String body) {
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
            /* 允许：读不到由调用方按失败处理（不写错签名） */
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    /* 允许：关闭失败无副作用 */
                }
            }
        }
    }

    /** 【修1053-APK】写 tmp → fsync → rename：中途被杀不会留下"半截配置"（半截会被 agent 当作
     *  未签名全文接受，丢掉其余键）。 */
    static boolean writeText(File f, String text) {
        File tmp = new File(f.getAbsolutePath() + ".tmp-tbconsole");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(text.getBytes("UTF-8"));
                out.flush();
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (!tmp.renameTo(f)) {
                return writeDirect(f, text);
            }
            return true;
        } catch (Throwable t) {
            /* 允许：tmp 写失败退回直接写（旧内容还有 .signed.bak 可恢复） */
            return writeDirect(f, text);
        }
    }

    private static boolean writeDirect(File f, String text) {
        try {
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(text.getBytes("UTF-8"));
                out.flush();
            } finally {
                out.close();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
