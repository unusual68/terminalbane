package com.terminalbane.agent;

/**
 * 【修626-AC · 性能】**字节级子串扫描**（替代"整类转 String 再 indexOf"）。
 *
 * <p><b>为什么必须这样</b>：本轮加的"字节判据（类字节里带不带我们的封印前缀）"和"反向点名（宿主类里
 * 找 {@code 前缀$xxx}）"原本都是 {@code new String(整个类字节, ISO_8859_1)} 再 {@code indexOf} ——
 * 每个类都产生一个几十 KB 的 char[]，而启动期有几万个类 ⇒ 数 GB 临时对象 + GC 抖动，
 * 表现就是**进游戏非常慢**（实机：14:35 启动 → 约 14:45 才进世界）。本类改成直接在 byte[] 上找，
 * **零大分配**、CPU cache 友好。
 */
final class FastScan {

    /** 针的字节缓存（规则字符串很少，缓存后省掉每字节 charAt）。 */
    private static final java.util.concurrent.ConcurrentMap<String, FastScan> NEEDLES =
            new java.util.concurrent.ConcurrentHashMap<String, FastScan>();
    private final byte[] bytes;
    private final byte[] shift;

    private FastScan(String s) {
        // 兼容历史语义：入口仍要求 hay 足够长，实际比较最多 64 个 char 的低字节。
        int len = Math.min(64, s.length());
        bytes = new byte[len];
        for (int i = 0; i < len; i++) bytes[i] = (byte) s.charAt(i);
        if (len >= 12) {
            shift = new byte[256];
            java.util.Arrays.fill(shift, (byte) len);
            for (int i = 0; i < len - 1; i++) shift[bytes[i] & 255] = (byte) (len - 1 - i);
        } else {
            shift = null;
        }
    }

    private static FastScan needleOf(String s) {
        FastScan n = NEEDLES.get(s);
        if (n == null) {
            n = new FastScan(s);
            if (s.length() <= 256 && NEEDLES.size() < 2048) NEEDLES.putIfAbsent(s, n);
        }
        return n;
    }

    /** 在 hay 里找 ASCII 子串 needle（大小写敏感）。 */
    static boolean containsAscii(byte[] hay, String needle) {
        if (hay == null || needle == null || needle.length() == 0 || hay.length < needle.length()) {
            return false;
        }
        FastScan pattern = needleOf(needle);
        byte[] nd = pattern.bytes;
        int n = nd.length;
        byte first = nd[0];
        int limit = hay.length - n;
        if (pattern.shift != null && limit >= 64) {
            // Horspool：按窗口末字节跳过不可能匹配的位置，候选仍做完整比较。
            int last = n - 1;
            for (int i = 0; i <= limit; ) {
                byte tail = hay[i + last];
                if (tail == nd[last] && hay[i] == first) {
                    int j = 1;
                    while (j < last && hay[i + j] == nd[j]) j++;
                    if (j == last) return true;
                }
                i += pattern.shift[tail & 255];
            }
            return false;
        }
        for (int i = 0; i <= limit; i++) {
            if (hay[i] != first) {
                // 常见的短串缺失路径。每轮最多跳过四个已确认不同的位置。
                if (i <= limit - 3 && hay[i + 1] != first && hay[i + 2] != first && hay[i + 3] != first) i += 3;
                continue;
            }
            int j = 1;
            while (j < n && hay[i + j] == nd[j]) {
                j++;
            }
            if (j == n) {
                return true;
            }
        }
        return false;
    }

    /** 在 hay 里从 from 开始找字节 c 的位置；找不到返回 -1。 */
    static int indexOf(byte[] hay, byte c, int from) {
        if (hay == null) {
            return -1;
        }
        for (int i = Math.max(0, from); i < hay.length; i++) {
            if (hay[i] == c) {
                return i;
            }
        }
        return -1;
    }

    /** 这个字节是不是标识符字符（A-Za-z0-9_）。 */
    static boolean ident(byte b) {
        return (b >= 'a' && b <= 'z') || (b >= 'A' && b <= 'Z') || (b >= '0' && b <= '9') || b == '_';
    }

    /** 统计 ASCII 子串出现次数（用于"这个前缀在类里出现几次"的廉价判据）。 */
    static int countAscii(byte[] hay, String needle, int max) {
        try {
            if (hay == null || needle == null || needle.length() == 0) {
                return 0;
            }
            int n = needle.length();
            byte first = (byte) needle.charAt(0);
            int c = 0;
            int i = 0;
            int limit = hay.length - n;
            while (i <= limit) {
                if (hay[i] != first) {
                    i++;
                    continue;
                }
                int j = 1;
                while (j < n && hay[i + j] == (byte) needle.charAt(j)) {
                    j++;
                }
                if (j == n) {
                    c++;
                    if (c >= max) {
                        return c;
                    }
                    i += n;
                } else {
                    i++;
                }
            }
            return c;
        } catch (Throwable t) {
            return 0;
        }
    }
}
