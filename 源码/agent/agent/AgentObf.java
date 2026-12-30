package com.terminalbane.agent;

/**
 * 【P1-8】判据字面量运行期解码器：把名单/词表/阈值以异或编码的 int 数组存放在常量池，
 * 运行时再还原，避免反编译或 strings 直接看到完整判据与阈值。
 */
public final class AgentObf {

    private static final int M = 0x9E3779B1;
    private static final int K = 0x5A3C9E17;

    private AgentObf() {
    }

    private static String d(int[] a) {
        if (a == null || a.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(a.length);
        for (int i = 0; i < a.length; i++) {
            int k = K ^ (i * M) ^ (i << 7);
            sb.append((char) (a[i] ^ (k & 0xFFFF)));
        }
        return sb.toString();
    }

    /** 解码单条字符串。 */
    public static String str(int[] a) {
        return d(a);
    }

    /** 解码一组字符串。 */
    public static String[] strs(int[]... a) {
        String[] r = new String[a.length];
        for (int i = 0; i < a.length; i++) {
            r[i] = d(a[i]);
        }
        return r;
    }

    /** 解码整型阈值。 */
    public static int num(int enc) {
        return enc ^ K;
    }
}
