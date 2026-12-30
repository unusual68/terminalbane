package com.terminalbane.client;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 【车45DK · 修582（P1）】<b>嫌疑板读取器 ＋ 一键点名</b>（mod 侧）。
 *
 * <p>读 `/storage/emulated/0/FCL/terminalbane-suspects.txt`（agent 探针＋写入者取证共同喂料，
 * 行格式 {@code ts|source|root|detail}），按「source+root」取最新一条，供 K 菜单「嫌疑」页展示；
 * 「加入点名」由**人**按按钮：把 root（点号式）追加到 agent 的 <b>drillTargets</b>
 * （Mixin 守卫 / 攻击面键的范围都从它推导），走 AgentBridge 令牌写入并立即落盘。
 *
 * <p>纪律：本类**不自动下刀**——只展示与代写；全部 try/catch。
 */
public final class SuspectsBoard {

    /** 嫌疑板文件（与 agent 侧 {@code Suspects.FILE} 相同）。 */
    /** legacy 公共镜像路径（**外部可写 ⇒ 不可信**）。 */
    public static final String FILE = "/storage/emulated/0/FCL/terminalbane-suspects.txt";

    /**
     * 【接手轮 · 复核 P1〈外部文件信任〉】**可信来源**：agent 私有状态目录里的那份。
     *
     * <p>与 agent 侧 {@code StateDir} 的候选目录保持一致（多写两个候选只为兼容不同安装形态）。
     */
    private static final String[] TRUSTED_FILES = {
            "/data/user/0/com.tungsten.fcl/files/terminalbane/terminalbane-suspects.txt",
            "/data/data/com.tungsten.fcl/files/terminalbane/terminalbane-suspects.txt",
            "/data/user/0/com.tungsten.fcl/files/terminalbane-suspects.txt",
            "/data/data/com.tungsten.fcl/files/terminalbane-suspects.txt"
    };

    /** 本局读到的来源是否**可信**（false = 只读到了公共镜像 ⇒ 批量动作必须禁用）。 */
    private static volatile boolean trusted = false;

    /** 【接手轮】数据来源是否可信（批量"采纳/除根"前必须查它）。 */
    public static boolean isTrusted() {
        return trusted;
    }

    /** 【接手轮】可信来源的路径（供界面提示用；null = 没找到）。 */
    public static String trustedPath() {
        for (int i = 0; i < TRUSTED_FILES.length; i++) {
            try {
                if (new java.io.File(TRUSTED_FILES[i]).isFile()) {
                    return TRUSTED_FILES[i];
                }
            } catch (Throwable ignored) {
                /* 允许：逐个候选探测 */
            }
        }
        return null;
    }

    /** 一条嫌疑。 */
    public static final class Entry {
        public final String source;
        public final String slashRoot;
        public final String detail;

        Entry(String source, String slashRoot, String detail) {
            this.source = source;
            this.slashRoot = slashRoot;
            this.detail = detail;
        }

        /** 点号式根包（写 drillTargets 用）；空 root 返回空串。 */
        public String dotRoot() {
            try {
                String s = slashRoot;
                while (s.endsWith("/")) {
                    s = s.substring(0, s.length() - 1);
                }
                return s.replace('/', '.');
            } catch (Throwable t) {
                return "";
            }
        }
    }

    private SuspectsBoard() {
    }

    /** 最近 {@code max} 条（按 source+root 去重取最新；新的在前）。 */
    public static List<Entry> latest(int max) {
        List<Entry> out = new ArrayList<Entry>();
        try {
            // 【接手轮 · 复核 P1】★来源判定★：私有目录优先（可信）；否则退回公共镜像（**不可信**）
            File f = null;
            trusted = false;
            for (int i = 0; i < TRUSTED_FILES.length; i++) {
                try {
                    File tf = new File(TRUSTED_FILES[i]);
                    if (tf.isFile()) {
                        f = tf;
                        trusted = true;
                        break;
                    }
                } catch (Throwable ignored) {
                    /* 允许：逐个候选探测 */
                }
            }
            if (f == null) {
                f = new File(FILE);   // legacy 镜像：读完仍 trusted=false
            }
            if (!f.exists()) {
                return out;
            }
            List<String> lines = new ArrayList<String>();
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String ln;
                while ((ln = r.readLine()) != null) {
                    lines.add(ln);
                }
            } finally {
                r.close();
            }
            Map<String, Entry> uniq = new LinkedHashMap<String, Entry>();
            for (int i = lines.size() - 1; i >= 0 && uniq.size() < Math.max(1, max); i--) {
                String ln = lines.get(i);
                if (ln == null || ln.isEmpty()) {
                    continue;
                }
                String[] p = ln.split("\\|", 4);
                if (p.length < 3) {
                    continue;
                }
                String src = p[1];
                String root = p[2];
                String detail = p.length >= 4 ? p[3] : "";
                String key = src + "|" + root;
                if (uniq.containsKey(key)) {
                    continue;
                }
                uniq.put(key, new Entry(src, root, detail));
            }
            out.addAll(uniq.values());
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 【车45DY · 修591】一键采纳全部「建议点名」：扫板上建议行 → 批量 addDrill（上限 10）。 @return 新增条数 */
    public static int addAllAdvice() {
        try {
            java.util.List<Entry> list = latest(60);
            int added = 0;
            for (int i = 0; i < list.size() && added < 10; i++) {
                Entry en = list.get(i);
                if (en == null || en.source == null || !en.source.contains("建议点名")) {
                    continue;
                }
                if (en.dotRoot().isEmpty()) {
                    continue;
                }
                if (addDrill(en.slashRoot) > 0) {
                    added++;
                }
            }
            return added;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 把根包追加到 drillTargets（已存在则不动）。 @return 1=新增；0=已存在/失败 */
    public static int addDrill(String slashRoot) {
        try {
            if (slashRoot == null) {
                return 0;
            }
            String s = slashRoot;
            while (s.endsWith("/")) {
                s = s.substring(0, s.length() - 1);
            }
            if (s.isEmpty()) {
                return 0;
            }
            String dot = s.replace('/', '.');
            String cur = AgentBridge.get("drillTargets", "");
            if (cur == null) {
                cur = "";
            }
            String low = cur.toLowerCase(java.util.Locale.ROOT);
            if (low.contains(dot.toLowerCase(java.util.Locale.ROOT))) {
                return 0;
            }
            String nv = cur.trim().isEmpty() ? dot : (cur.trim() + "," + dot);
            AgentBridge.setString("drillTargets", nv);
            AgentBridge.flush();
            return 1;
        } catch (Throwable t) {
            return 0;
        }
    }
}