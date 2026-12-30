package com.terminalbane.console;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * 【修818】每局摘要列表（read-side：APK 直接读目录，不需要新端点）。
 *
 * <p>mod 在服务端启动/停止时把这一局的统计落到 {@code FCL/tb-sessions/<时间>.json}；
 * 这里只负责列出来给界面看——两局的拦截/清理/停摆数一对比，就能看出对手强度变了。
 */
public final class Sessions {

    public static final class Item {
        public String name = "";
        public long size;
        public long mtime;
    }

    private Sessions() {
    }

    /** 最近的局（按修改时间倒序，最多 max 条）。 */
    public static List<Item> list(int max) {
        List<Item> out = new ArrayList<Item>();
        try {
            File dir = new File(TbPaths.fclRoot(), "tb-sessions");
            File[] fs = dir.listFiles();
            if (fs == null) {
                return out;
            }
            Arrays.sort(fs, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (File f : fs) {
                if (out.size() >= max) {
                    break;
                }
                Item it = new Item();
                it.name = f.getName();
                it.size = f.length();
                it.mtime = f.lastModified();
                out.add(it);
            }
        } catch (Throwable ignored) {
            /* 允许：目录不存在 = 还没有任何一局的摘要 */
        }
        return out;
    }

    /** 读一份摘要的文本（给"看详情"用；失败返回 null）。 */
    public static String read(String name) {
        try {
            File f = new File(new File(TbPaths.fclRoot(), "tb-sessions"), name);
            if (!f.isFile() || f.length() > 256 * 1024) {
                return null;
            }
            // 【修1025-APK】K9：java.nio.file.Files 是 API26+，而 minSdk=21 ⇒ 旧系统会
            //   NoClassDefFoundError。改回 FileInputStream（与项目其它读文件一致）。
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    /* 允许：关闭失败无副作用 */
                }
            }
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }
}
