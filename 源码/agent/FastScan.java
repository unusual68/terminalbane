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
    private static final java.util.Map<String, byte[]> NEEDLES =
            new java.util.concurrent.ConcurrentHashMap<String, byte[]>();

    private FastScan() {
    }

    private static byte[] needleOf(String s) {
        byte[] n = NEEDLES.get(s);
        if (n != null) {
            return n;
        }
        int len = s.length();
        if (len > 64) {
            len = 64;
        }
        n = new byte[len];
        for (int i = 0; i < len; i++) {
            n[i] = (byte) s.charAt(i);
        }
        NEEDLES.put(s, n);
        return n;
    }

    /** 在 hay 里找 ASCII 子串 needle（大小写敏感）。 */
    static boolean containsAscii(byte[] hay, String needle) {
        if (hay == null || needle == null || needle.length() == 0 || hay.length < needle.length()) {
            return false;
        }
        byte[] nd = needleOf(needle);
        int n = nd.length;
        byte first = nd[0];
        int limit = hay.length - n;
        for (int i = 0; i <= limit; i++) {
            if (hay[i] != first) {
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
