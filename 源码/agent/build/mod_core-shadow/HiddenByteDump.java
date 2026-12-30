package com.terminalbane.core;

import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1133 · 隐藏类"定义期"取证】把第三方隐藏类的字节码在 {@code defineHiddenClass} 那一刻落盘。
 *
 * <p><b>为什么只能在这里抓</b>：JVMTI 规定隐藏类<b>不可 retransform</b>（{@code isModifiableClass}
 * 恒 false、{@code ClassFileLoadHook} 不触发、{@code getAllLoadedClasses} 里也没有它）。
 * 一旦定义完成，运行期就再也拿不到它的字节了——{@code [修1120 隐藏类]} 之所以只能"跳过"，
 * 根因就在这里。定义点是<b>唯一</b>还能看到字节的时刻，所以取证必须挂在这里。
 *
 * <p><b>拿到字节能做什么</b>：
 * <ol>
 *   <li>确认 {@code SuperSteveEntity/0x…} 到底 extends 谁、血量字段叫什么、{@code getHealth()}
 *       是自实现还是转发——这决定了"加载期封印"要改哪个方法/哪个字段；</li>
 *   <li>离线 {@code javap -p -c} 直接看 {@code getHealth} 的字段读取，不用再靠差分猜；</li>
 *   <li>万一以后要做"定义期改写"，这段字节就是改写输入。</li>
 * </ol>
 *
 * <p><b>纪律</b>：只在定义期调用一次；写文件失败一律静默（取证不能影响对手类定义流程）；
 * 单文件上限 {@value #MAX_BYTES} 字节、总量上限 {@value #MAX_FILES} 个、两次写入最小间隔
 * {@value #MIN_INTERVAL_MS} ms（防对手刷类把磁盘写爆）。
 */
public final class HiddenByteDump {

    /** 落盘目录（设备树；容器里不存在就静默跳过）。 */
    private static final String DIR = "/storage/emulated/0/FCL/tb-hidden/";
    private static final String INDEX = DIR + "index.txt";

    /** 成功落盘次数。 */
    public static final AtomicLong CAPTURED = new AtomicLong();
    /** 因节流/上限/异常跳过的次数。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    private static final int MAX_BYTES = 1 << 20;      // 1 MiB
    private static final int MAX_FILES = 64;
    private static final long MIN_INTERVAL_MS = 200L;

    private static volatile long lastAt = 0L;

    private HiddenByteDump() {
    }

    /**
     * 抓一份隐藏类字节。
     *
     * @param bytes 定义期传入的字节（可能为 null）
     * @param tag   来源标记（{@code Hidden} / {@code WithClassData}）
     */
    public static void capture(byte[] bytes, String tag) {
        try {
            if (bytes == null || bytes.length < 16 || bytes.length > MAX_BYTES) {
                SKIPPED.incrementAndGet();
                return;
            }
            long now = System.nanoTime() / 1_000_000L;
            if (now - lastAt < MIN_INTERVAL_MS) {
                SKIPPED.incrementAndGet();
                return;
            }
            lastAt = now;
            File dir = new File(DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                SKIPPED.incrementAndGet();
                return;
            }
            String sha = sha1Hex(bytes);
            String name = className(bytes);
            String simple = name == null ? "unknown" : name.replace('/', '_').replace('.', '_');
            File out = new File(dir, simple + "-" + sha.substring(0, 8) + ".class");
            if (out.isFile()) {
                SKIPPED.incrementAndGet();
                return;
            }
            File[] existing = dir.listFiles();
            if (existing != null && existing.length >= MAX_FILES) {
                SKIPPED.incrementAndGet();
                return;
            }
            FileOutputStream fo = null;
            try {
                fo = new FileOutputStream(out);
                fo.write(bytes);
            } finally {
                if (fo != null) {
                    try {
                        fo.close();
                    } catch (Throwable ignored) {
                        /* 关闭失败不影响已写内容 */
                    }
                }
            }
            CAPTURED.incrementAndGet();
            appendIndex(tag, name, sha, bytes.length, describe(bytes));
        } catch (Throwable t) {
            SKIPPED.incrementAndGet();
        }
    }

    /**
     * 解析类文件头，给出一行结构摘要：类名 / 父类 / 数值字段 / 方法名。
     *
     * <p>手写解析而不是用 ASM：这段代码要同时编进 mod 与 agent（agent 侧 ASM 已重定位，
     * mod 侧没有 ASM 依赖），只读常量池与字段表，约 60 行，够用且没有依赖。
     */
    public static String describe(byte[] b) {
        try {
            if (b == null || b.length < 10) {
                return "非类文件";
            }
            int[] p = new int[]{8}; // 从常量池条目开始
            int cpCount = u2(b, 8);
            String[] utf8 = new String[cpCount];
            int[] clsNameIdx = new int[cpCount];
            int off = 10;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[off] & 0xFF;
                off++;
                switch (tag) {
                    case 1: { // Utf8
                        int len = u2(b, off);
                        off += 2;
                        utf8[i] = new String(b, off, len, "UTF-8");
                        off += len;
                        break;
                    }
                    case 7: { // Class
                        clsNameIdx[i] = u2(b, off);
                        off += 2;
                        break;
                    }
                    case 8: case 16: case 19: case 20: {
                        off += 2;
                        break;
                    }
                    case 15: {
                        off += 3;
                        break;
                    }
                    case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18: {
                        off += 4;
                        break;
                    }
                    case 5: case 6: {
                        off += 8;
                        i++; // long/double 占两个槽
                        break;
                    }
                    default: {
                        return "常量池标签未知(" + tag + ")";
                    }
                }
                if (off >= b.length) {
                    return "截断";
                }
            }
            p[0] = off;
            off += 2; // access_flags
            int thisCls = u2(b, off);
            off += 2;
            int superCls = u2(b, off);
            off += 2;
            int ifCount = u2(b, off);
            off += 2 + ifCount * 2;
            String self = clsName(utf8, clsNameIdx, thisCls);
            String sup = clsName(utf8, clsNameIdx, superCls);
            int fCount = u2(b, off);
            off += 2;
            List<String> nums = new ArrayList<String>();
            List<String> all = new ArrayList<String>();
            for (int i = 0; i < fCount && off + 6 <= b.length; i++) {
                int acc = u2(b, off);
                int nIdx = u2(b, off + 2);
                int dIdx = u2(b, off + 4);
                off += 6;
                int aCount = u2(b, off);
                off += 2;
                off = skipAttrs(b, off, aCount);
                String fn = utf8[nIdx];
                String fd = utf8[dIdx];
                if (fn == null || fd == null) {
                    continue;
                }
                all.add(fn + ":" + fd);
                boolean isStatic = (acc & 0x0008) != 0;
                if (!isStatic && (fd.equals("F") || fd.equals("D") || fd.equals("I") || fd.equals("J")
                        || fd.equals("S") || fd.equals("B"))) {
                    nums.add(fn + ":" + fd);
                }
                if (all.size() >= 48) {
                    break;
                }
            }
            int mCount = u2(b, off);
            off += 2;
            List<String> ms = new ArrayList<String>();
            for (int i = 0; i < mCount && off + 6 <= b.length; i++) {
                off += 2; // access
                int nIdx = u2(b, off);
                off += 2;
                off += 2; // desc
                int aCount = u2(b, off);
                off += 2;
                off = skipAttrs(b, off, aCount);
                if (utf8[nIdx] != null) {
                    ms.add(utf8[nIdx]);
                }
                if (ms.size() >= 24) {
                    break;
                }
            }
            return "类=" + self + "｜父=" + sup + "｜数值字段=" + nums + "｜字段数=" + fCount
                    + "｜方法=" + ms;
        } catch (Throwable t) {
            return "解析失败:" + t.getClass().getSimpleName();
        }
    }

    private static int skipAttrs(byte[] b, int off, int count) {
        for (int i = 0; i < count && off + 6 <= b.length; i++) {
            off += 2; // name_index
            int len = u4(b, off);
            off += 4 + len;
        }
        return Math.min(off, b.length);
    }

    private static String clsName(String[] utf8, int[] idx, int clsIdx) {
        try {
            if (clsIdx <= 0 || clsIdx >= idx.length) {
                return "?";
            }
            int n = idx[clsIdx];
            return (n > 0 && n < utf8.length && utf8[n] != null) ? utf8[n] : "?";
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String className(byte[] b) {
        try {
            String d = describe(b);
            int i = d.indexOf("类=");
            if (i < 0) {
                return null;
            }
            int j = d.indexOf('｜', i);
            return j < 0 ? d.substring(i + 2) : d.substring(i + 2, j);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void appendIndex(String tag, String name, String sha, int len, String desc) {
        try {
            File f = new File(INDEX);
            FileOutputStream fo = null;
            try {
                fo = new FileOutputStream(f, true);
                String line = "[" + tag + "] " + name + "｜字节=" + len + "｜sha1=" + sha
                        + "｜" + desc + "\n";
                fo.write(line.getBytes("UTF-8"));
            } finally {
                if (fo != null) {
                    try {
                        fo.close();
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：索引写不进去不影响 .class 已落盘 */
        }
    }

    private static int u2(byte[] b, int off) {
        if (off + 2 > b.length) {
            return 0;
        }
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    private static int u4(byte[] b, int off) {
        if (off + 4 > b.length) {
            return 0;
        }
        return ((b[off] & 0xFF) << 24) | ((b[off + 1] & 0xFF) << 16)
                | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }

    private static String sha1Hex(byte[] b) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(b);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (int i = 0; i < d.length; i++) {
                int v = d[i] & 0xFF;
                if (v < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "0000000000000000000000000000000000000000";
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "隐藏类取证=存" + CAPTURED.get() + "/跳" + SKIPPED.get();
    }
}
