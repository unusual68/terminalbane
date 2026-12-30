package com.terminalbane.console;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 配置快照 / 回滚（修769）。
 *
 * <p>为什么需要：现在只能一个一个键改，改十几处之后没人记得原值。
 * 快照把 `/tb/schema` 的全部可写字段存成一份 JSON，出问题时一键写回。
 */
public final class Snapshots {

    public static final String DIR = "/storage/emulated/0/FCL/tb-snapshots";

    private Snapshots() {
    }

    /** 快照条目。 */
    public static final class Item {
        public String file = "";
        public String label = "";
        public long ts;
        public int fields;
    }

    public static List<Item> list() {
        List<Item> out = new ArrayList<Item>();
        File d = new File(DIR);
        File[] fs = d.listFiles();
        if (fs == null) {
            return out;
        }
        for (File f : fs) {
            if (!f.isFile() || !f.getName().endsWith(".json")) {
                continue;
            }
            Item it = new Item();
            it.file = f.getAbsolutePath();
            it.label = f.getName().replace(".json", "");
            it.ts = f.lastModified();
            try {
                JSONObject o = new JSONObject(read(f));
                it.fields = o.optJSONObject("values") == null ? 0 : o.optJSONObject("values").length();
            } catch (Throwable ignored) {
                /* 允许：坏快照显示 0 字段 */
            }
            out.add(it);
        }
        java.util.Collections.sort(out, new java.util.Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return a.ts == b.ts ? 0 : (a.ts < b.ts ? 1 : -1);
            }
        });
        return out;
    }

    /** 存一份当前配置快照。 */
    public static String save(String label) {
        try {
            List<Api.Field> fs = Api.schema();
            JSONObject values = new JSONObject();
            int n = 0;
            for (Api.Field f : fs) {
                if (f.readonly) {
                    continue;
                }
                values.put(f.name, f.value);
                n++;
            }
            JSONObject root = new JSONObject();
            root.put("ts", System.currentTimeMillis());
            root.put("label", label == null ? "" : label);
            root.put("count", n);
            root.put("values", values);
            String ts = new SimpleDateFormat("MMdd-HHmmss", Locale.US).format(new Date());
            File d = new File(DIR);
            if (!d.isDirectory()) {
                d.mkdirs();
            }
            String safe = label == null ? "" : label.replaceAll("[^A-Za-z0-9_.-]", "_");
            if (safe.length() > 40) {
                safe = safe.substring(0, 40);
            }
            File f = new File(d, ts + (safe.length() == 0 ? "" : "-" + safe) + ".json");
            write(f, root.toString(2));
            return "已存 " + n + " 个字段 → " + f.getName();
        } catch (Throwable t) {
            return "快照失败：" + t;
        }
    }

    /** 恢复一个快照（逐键走 /tb/toggle）。 */
    public static String restore(String path) {
        try {
            JSONObject root = new JSONObject(read(new File(path)));
            JSONObject values = root.optJSONObject("values");
            if (values == null) {
                return "快照里没有 values";
            }
            // 【修1077 恢复前 undo 快照】旧版逐键写回、中途断桥/被拒 ⇒ 配置"半新半旧"且
            //   原始值无处可寻。现在动手前先存一份"恢复前"快照（undo-前缀），失败即可一键撤回。
            String undoFile = "";
            try {
                String undoMsg = save("undo-restore前-" + new File(path).getName());
                if (undoMsg.startsWith("已存 ")) {
                    int a = undoMsg.indexOf("→ ");
                    undoFile = a > 0 ? undoMsg.substring(a + 2).trim() : "";
                }
            } catch (Throwable ignored) {
                /* 允许：undo 快照失败不阻断恢复本身 */
            }
            int ok = 0;
            int fail = 0;
            StringBuilder why = new StringBuilder();
            java.util.Iterator<String> it = values.keys();
            while (it.hasNext()) {
                String k = it.next();
                // 【修1025-APK】P3-7：快照文件在公共存储、可被第三方写入 ⇒ key 必须白名单，
                //   否则可借"恢复"注入额外查询参数。value 由 BridgeClient.toggle 统一 URL 编码。
                if (k == null || !k.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                    fail++;
                    why.append(" 跳过非法键；");
                    continue;
                }
                String v = values.optString(k, "");
                String r = BridgeClient.toggle(k, v == null ? "" : v);
                if (!BridgeClient.okTrue(r)) {
                    fail++;
                    if (why.length() < 160) {
                        why.append(k).append(": ").append(BridgeClient.failText(r)).append("；");
                    }
                } else {
                    ok++;
                }
            }
            return "恢复完成：成功 " + ok + " / 失败 " + fail
                    + (why.length() > 0 ? "\n" + why : "")
                    + (undoFile.length() > 0 ? "\n恢复前配置已存 undo 快照：" + undoFile
                            + "（若结果半新半旧，可再 restore 这份快照撤回）" : "");
        } catch (Throwable t) {
            return "恢复失败：" + t;
        }
    }

    static String read(File f) throws Exception {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            long len = raf.length();
            long start = Math.max(0, len - 256 * 1024);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            return new String(buf, "UTF-8");
        } finally {
            try {
                raf.close();
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
    }

    static void write(File f, String text) throws Exception {
        FileOutputStream os = new FileOutputStream(f);
        try {
            os.write(text.getBytes("UTF-8"));
            os.flush();
        } finally {
            try {
                os.close();
            } catch (Throwable ignored) {
                /* 允许：关闭失败无副作用 */
            }
        }
    }
}
