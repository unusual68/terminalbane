package com.terminalbane.console;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * 三件套版本/哈希核对 + 诊断包导出 + 本地更新检查（修769 / 修1025-APK）。
 *
 * <p>【修1025-APK】K4 重写要点（旧版是审查报告里的"版本无法自证 + 更新链恒误报"）：
 * <ol>
 *   <li>APK 版本/版本号/安装时间全部来自 {@link PackageManager}（系统元数据，可自证），
 *       不再有 {@code versionNameOnly(){return "?"}} 这种恒假值；</li>
 *   <li>{@link #checkNewer(Context)} 改用 {@code getPackageArchiveInfo} 读候选 APK 的
 *       **versionCode + 签名**：签名与已装不一致的直接标"不推荐"，不再按文件名字典序推荐；</li>
 *   <li>{@link #collect(Context)} 的 {@code consistent} 不再只判"两个 md5 存在"，
 *       而是比对**运行中 mod/agent 指纹**（/tb/state 的 modHash/agentHash，12 位 md5 前缀）
 *       与磁盘 jar 的 md5 前缀——"换了 jar 没重启游戏"这种最常见错配第一次能被判出来。</li>
 * </ol>
 */
public final class VersionCheck {

    private VersionCheck() {
    }

    /** 三件套信息。 */
    public static final class Info {
        public String apkVersion = "?";
        public int apkVersionCode = -1;
        public long apkUpdateTime;
        public String modMd5 = "----";
        public String agentMd5 = "----";
        public String modVer = "?";
        public String agentVer = "?";
        public boolean consistent;
        public String runtimeMatch = "";
        public String hint = "";
    }

    /** 读 APK 自身版本名。 */
    public static String versionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Throwable t) {
            /* 允许：读不到就显示 ?（不伪造版本） */
            return "?";
        }
    }

    public static Info collect(Context c) {
        Info i = new Info();
        try {
            PackageManager pm = c.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(c.getPackageName(), 0);
            i.apkVersion = pi.versionName == null ? "?" : pi.versionName;
            i.apkVersionCode = pi.versionCode;
            i.apkUpdateTime = pi.lastUpdateTime;
        } catch (Throwable t) {
            /* 允许：读不到版本显示 ?，后续一致性会判黄 */
        }
        i.modMd5 = MainActivity.md5(TbPaths.modJar());
        i.agentMd5 = MainActivity.md5(TbPaths.agentJar());
        i.modVer = manifestVersion(TbPaths.modJar());
        i.agentVer = manifestVersion(TbPaths.agentJar());
        boolean filesOk = !"----".equals(i.modMd5) && !"----".equals(i.agentMd5);
        if (i.modMd5.startsWith("----")) {
            i.hint = "缺 mod jar ⇒ 检查实例名/注入";
        } else if (i.agentMd5.startsWith("----")) {
            i.hint = "缺 agent jar ⇒ 「注入」页";
        } else if ("----".equals(i.modVer) || "----".equals(i.agentVer)) {
            i.hint = "jar 的 manifest 读不到版本（不影响运行）";
        }
        // 【修1025-APK】K4：运行中指纹 vs 磁盘 jar。mod 侧 modHash/agentHash 是 12 位 md5 前缀。
        boolean runtimeOk = true;
        BridgeClient.State st = BridgeClient.state();
        StringBuilder rt = new StringBuilder();
        if (!st.ok) {
            runtimeOk = false;
            rt.append("桥未连通（运行中 mod 指纹不可验）");
        } else {
            if (st.modHash.length() > 0) {
                boolean same = prefix(i.modMd5, 12).equalsIgnoreCase(st.modHash);
                rt.append("mod ").append(same ? "匹配" : "不一致");
                runtimeOk &= same;
            } else {
                rt.append("mod 指纹缺失（老 mod）");
                runtimeOk = false;
            }
            rt.append(" ｜ ");
            if (st.agentHash.length() > 0) {
                boolean same = prefix(i.agentMd5, 12).equalsIgnoreCase(st.agentHash);
                rt.append("agent ").append(same ? "匹配" : "不一致");
                runtimeOk &= same;
            } else {
                rt.append("agent 指纹缺失");
                runtimeOk = false;
            }
            if (st.protoMatch()) {
                rt.append(" ｜ 协议 v").append(st.proto).append(" 匹配");
            } else {
                rt.append(" ｜ 协议 v").append(st.proto).append(" 与 APK v")
                        .append(Proto.EXPECT).append(" 不一致");
                runtimeOk = false;
            }
            if (!runtimeOk && i.hint.length() == 0) {
                i.hint = "运行中的 mod/agent 与磁盘 jar 不一致：换 jar 后必须重启游戏";
            }
        }
        i.runtimeMatch = rt.toString();
        i.consistent = filesOk && runtimeOk;
        return i;
    }

    private static String prefix(String md5, int n) {
        if (md5 == null || md5.length() < n) {
            return md5 == null ? "" : md5;
        }
        return md5.substring(0, n);
    }

    static String manifestVersion(File jar) {
        if (jar == null || !jar.isFile()) {
            return "----";
        }
        JarFile jf = null;
        try {
            jf = new JarFile(jar);
            Manifest mf = jf.getManifest();
            if (mf == null) {
                return "----";
            }
            String v = mf.getMainAttributes().getValue("Implementation-Version");
            if (v == null) {
                v = mf.getMainAttributes().getValue("Specification-Version");
            }
            return v == null ? "----" : v;
        } catch (Throwable t) {
            return "----";
        } finally {
            try {
                if (jf != null) {
                    jf.close();
                }
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
    }

    /** 目录里的候选 APK 解析结果（给 checkNewer 用；纯数据便于单测）。 */
    static final class Candidate {
        String name = "";
        int versionCode = -1;
        boolean signerOk;
        boolean parsed;
    }

    /**
     * 【修1025-APK】K4：检查 Download/DSH-Go 里是否有"更高 versionCode 且签名一致"的 APK。
     *
     * <p>不再按文件名字典序（旧版 1.7.10 会排在 1.7.9 前面，且永远报"发现新版本"）。
     */
    public static String checkNewer(Context c) {
        File d = new File("/storage/emulated/0/Download/DSH-Go");
        File[] fs = d.listFiles();
        if (fs == null) {
            return "（下载目录不可读）";
        }
        PackageManager pm = c.getPackageManager();
        int curCode = -1;
        String curSigner = "";
        String curName = "?";
        try {
            PackageInfo cur = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
            curCode = cur.versionCode;
            curName = cur.versionName == null ? "?" : cur.versionName;
            curSigner = signerHash(cur.signatures);
        } catch (Throwable t) {
            return "读不到已装版本：" + t;
        }
        Candidate best = null;
        StringBuilder rejected = new StringBuilder();
        for (File f : fs) {
            if (!f.isFile() || !f.getName().endsWith(".apk")
                    || !f.getName().startsWith("terminalbane-console-")) {
                continue;
            }
            Candidate cand = new Candidate();
            cand.name = f.getName();
            try {
                PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(),
                        PackageManager.GET_SIGNATURES);
                if (pi == null) {
                    rejected.append(cand.name).append("(无法解析)；");
                    continue;
                }
                cand.parsed = true;
                cand.versionCode = pi.versionCode;
                cand.signerOk = curSigner.length() > 0 && curSigner.equals(signerHash(pi.signatures));
                if (!cand.signerOk) {
                    rejected.append(cand.name).append("(签名与已装不一致，不推荐)；");
                    continue;
                }
                if (cand.versionCode > curCode && (best == null || cand.versionCode > best.versionCode)) {
                    best = cand;
                }
            } catch (Throwable t) {
                /* 允许：单个坏 APK 不影响其余候选 */
                rejected.append(cand.name).append("(解析异常)；");
            }
        }
        if (best != null) {
            return "发现：" + best.name + "（versionCode " + curCode + " → " + best.versionCode
                    + "，签名一致）";
        }
        if (rejected.length() > 0) {
            return "没有可用的更新（当前 " + curName + "/" + curCode + "）；不推荐："
                    + rejected;
        }
        return "已是最新（" + curName + " / versionCode " + curCode + "）";
    }

    /** 签名证书 sha256 前缀（与 PackageInfo.signatures 配套；空签名返回空串）。 */
    private static String signerHash(Signature[] sigs) {
        if (sigs == null || sigs.length == 0 || sigs[0] == null) {
            return "";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16))
                        .append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 导出诊断包到 Download/DSH-Go/。 */
    public static String exportDiag(Context c) {
        try {
            Info i = collect(c);
            StringBuilder sb = new StringBuilder();
            sb.append("== TerminalBane 诊断包 ==\n");
            sb.append("时间：").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    Locale.US).format(new Date())).append('\n');
            sb.append("APK：").append(i.apkVersion).append("(").append(i.apkVersionCode)
                    .append(") 安装时间=").append(i.apkUpdateTime).append('\n');
            sb.append("mod：").append(i.modMd5).append(" ver=").append(i.modVer).append('\n');
            sb.append("agent：").append(i.agentMd5).append(" ver=").append(i.agentVer).append('\n');
            sb.append("运行指纹：").append(i.runtimeMatch).append('\n');
            sb.append("实例：").append(TbPaths.instanceName()).append('\n');
            sb.append("路径：").append(TbPaths.fclRoot().getAbsolutePath()).append('\n');
            AgentHub.State st = AgentHub.state();
            sb.append("\n== agent 状态 ==\n").append(st.ok
                    ? ("ok 快照年龄 " + (long) st.ageSec + "s selfMiss=" + st.selfMiss
                    + " trafo=" + st.trafo + " jvmti=" + st.jvmtiRounds) : st.err)
                    .append('\n');
            sb.append("\n== 告警 ==\n").append(AgentHub.alertText()).append('\n');
            sb.append("\n== 桥 ==\n").append(BridgeClient.state().toString()).append('\n');
            try {
                sb.append("\n== 实机回归 ==\n").append(Regression.render(Regression.run(c))).append('\n');
            } catch (Throwable t) {
                sb.append("\n== 实机回归 ==\n（跑失败：").append(t).append("）\n");
            }
            sb.append("\n== APK 运行日志（尾 80 行）==\n").append(Trace.tail(80)).append('\n');
            sb.append("\n== agent.log（尾 80 行）==\n")
                    .append(join(LogReader.tail(TbPaths.agentLog(), 80))).append('\n');
            String ts = new SimpleDateFormat("MMdd-HHmmss", Locale.US).format(new Date());
            File out = new File("/storage/emulated/0/Download/DSH-Go/tb-diag-" + ts + ".txt");
            FileOutputStream os = new FileOutputStream(out);
            try {
                os.write(sb.toString().getBytes("UTF-8"));
                os.flush();
            } finally {
                try {
                    os.close();
                } catch (Throwable ignored) {
                    /* 允许：关闭失败无副作用 */
                }
            }
            return out.getAbsolutePath();
        } catch (Throwable t) {
            return "导出失败：" + t;
        }
    }

    static String join(java.util.List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String s : lines) {
            sb.append(s).append('\n');
        }
        return sb.toString();
    }
}
