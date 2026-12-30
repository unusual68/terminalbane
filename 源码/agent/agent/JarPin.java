package com.terminalbane.agent;

import java.io.File;

/**
 * 【第32轮修244 g4】跨会话 jar pin：把 agent 自身 jar + mods 里 terminalbane*.jar 的 md5 记进 pin 档
 * （首行 {@code # mac=} 会话签名），下一会话比对 —— <b>磁盘替换 jar</b>（攻防 #g4）跨会话即现形
 * （[完整性] 的运行期自比对看不到"换文件重启"这一类）。
 * <p>诚实边界：pin 档本身可被同 uid 攻击者连同签名一起伪造（他有进程内存密钥的访问面）——
 * 本闸挡的是"换 jar 不留痕"，不是密码学信任根（那需要外部信任根，同 uid 模型下不存在）。
 */
public final class JarPin {
    private static final String FILE_NAME = "jar-pin.txt";

    private JarPin() {
    }

    /** 启动期调用（premain）：比对并重写 pin 档。 */
    public static void check(String modsDir) {
        try {
            java.util.List<String> cur = new java.util.ArrayList<String>();
            try {
                String ap = Integrity.jarPath();
                if (ap != null && ap.length() > 0) {
                    File af = new File(ap);
                    cur.add("agent=" + Integrity.md5File(af));
                }
            } catch (Throwable ignored) {
            }
            try {
                File dir = new File(modsDir == null ? "" : modsDir);
                File[] fs = dir.listFiles();
                if (fs != null) {
                    int n = 0;
                    for (File f : fs) {
                        String nm = f.getName();
                        if (nm.startsWith("terminalbane") && nm.endsWith(".jar") && !nm.contains("disabled") && n < 4) {
                            cur.add("mod:" + nm + "=" + Integrity.md5File(f));
                            n++;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (cur.isEmpty()) {
                return;
            }
            // 与上一局比对
            try {
                File pin = StateDir.file(FILE_NAME);
                if (pin != null && pin.isFile()) {
                    java.util.List<String> old = java.nio.file.Files.readAllLines(pin.toPath(),
                            java.nio.charset.StandardCharsets.UTF_8);
                    for (String c : cur) {
                        String key = c.substring(0, c.indexOf('='));
                        for (String o : old) {
                            if (o != null && o.startsWith(key + "=") && !o.equals(c)) {
                                AgentLog.warn("[修244 g4] jar 跨会话被替换（磁盘级）：" + key
                                        + " 上一局 [" + o.substring(o.indexOf('=') + 1).trim()
                                        + "] ⇒ 本局 [" + c.substring(c.indexOf('=') + 1) + "]（攻防 #g4：换 jar 重启现形）");
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // 重写 pin 档（首行 mac 签名）
            try {
                StringBuilder body = new StringBuilder();
                for (String c : cur) {
                    body.append(c).append('\n');
                }
                java.util.List<String> out = new java.util.ArrayList<String>();
                out.add("# mac=" + TBKey.macHex(body.toString()));
                out.addAll(cur);
                java.nio.file.Files.write(StateDir.file(FILE_NAME).toPath(), out,
                        java.nio.charset.StandardCharsets.UTF_8);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }
}