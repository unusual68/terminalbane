package com.terminalbane.agent;

/**
 * 【修401 · 新窗口 W57】「全返回（All-Return）」**指纹判据**。
 *
 * <p><b>要治的对手手法（entityeraser_re v1.1.0 实证）</b>：它自带
 * {@code eras er_re_service/AllReturn}（全局开关 {@code public static boolean allReturn}）＋
 * {@code EntityEraserTransformer}（字段 {@code allReturnLevel}），用 ASM tree 把**目标类的方法体整体替换成
 * 默认 return**；其 jar 内 {@code options.ini} 写明档位：
 * <pre>
 *   &lt;=0 disabled ｜ 1: void methods ｜ 2: void methods + call super.foo()（默认） ｜ &gt;=3: all methods
 * </pre>
 * ⇒ 效果：被点名的类**所有方法直接空返回**（本局实测它压平了超级史蒂夫的类：
 * {@code registerParticleFactories(...)V [len=14 → len=1]}、{@code m_7043_()Z [len=19 → len=2]}）。
 *
 * <p><b>指纹（本类）</b>：正常方法体不可能只有 1~2 字节 ⇒
 * <ol>
 *   <li><b>长度骤降</b>：基线 {@code len >= 8}（真实逻辑）而当前 {@code len <= 2}；</li>
 *   <li><b>首指令是 return 系</b>：{@code 0xb1 return}／{@code 0xac ireturn}／{@code 0xad lreturn}／
 *       {@code 0xae freturn}／{@code 0xaf dreturn}／{@code 0xb0 areturn}；</li>
 *   <li>额外观测：{@code len == 1} 只可能是 {@code return}（void 被压平）；
 *       {@code len == 2} 多为 {@code <默认值压栈> + xreturn}（有返回值的方法也被压 ⇒ 档位 ≥3）。</li>
 * </ol>
 *
 * <p><b>为什么单独成类</b>：指纹判定要**可离线测**（拿真对手类 + 我方 {@code AllReturn.strip} 压平后的字节
 * 做正/反例），因此把它从 {@code InjectSweep} 里抽出来，入参只用**体签名字符串**（{@code len=N o=xx h=...}），
 * 不依赖任何解析器内部结构。
 */
public final class AllReturnShape {

    private AllReturnShape() {
    }

    /** 从体签名里取 {@code len=} 值（取不到返回 -1）。 */
    public static int lenOf(String sig) {
        try {
            if (sig == null) {
                return -1;
            }
            int i = sig.indexOf("len=");
            if (i < 0) {
                return -1;
            }
            int j = i + 4;
            int k = j;
            while (k < sig.length() && Character.isDigit(sig.charAt(k))) {
                k++;
            }
            return k > j ? Integer.parseInt(sig.substring(j, k)) : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 从体签名里取 {@code o=} 首指令（十六进制字符串；取不到返回 null）。 */
    public static String opOf(String sig) {
        try {
            if (sig == null) {
                return null;
            }
            int i = sig.indexOf(" o=");
            if (i < 0) {
                return null;
            }
            int j = i + 3;
            int k = j;
            while (k < sig.length() && sig.charAt(k) != ' ') {
                k++;
            }
            return sig.substring(j, k);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 该 opcode 是否属于 return 系。 */
    public static boolean isReturnOp(String opHex) {
        try {
            if (opHex == null || opHex.length() != 2) {
                return false;
            }
            int op = Integer.parseInt(opHex, 16);
            return op == 0xb1 || op == 0xac || op == 0xad || op == 0xae || op == 0xaf || op == 0xb0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 全返回指纹：**基线是有逻辑的（len>=8）、当前被压成 1~2 字节且末字节是 return 系**。
     *
     * <p>为什么看**末字节**而不是首字节：压平体是「[默认值压栈] return」——
     * void ⇒ {@code b1}（一条 return）；有返回值 ⇒ {@code 01b0}（{@code aconst_null; areturn}）、
     * {@code 03ac}（{@code iconst_0; ireturn}）等 ⇒ **首字节是默认值压栈、末字节才是 return**。
     *
     * @param curSig  运行期体签名（{@code len=N o=xx[yy] h=...}）
     * @param baseSig 基线体签名（同格式）
     * @return 命中返回档位描述，否则 null
     */
    public static String hit(String curSig, String baseSig) {
        try {
            int cur = lenOf(curSig);
            int base = lenOf(baseSig);
            if (cur < 0 || base < 8) {
                return null;
            }
            if (cur > 2) {
                return null;
            }
            String ops = opOf(curSig);
            if (ops == null || ops.length() < 2) {
                return null;
            }
            // 末字节 = 该（1~2 字节）体的最后一条指令
            String last = ops.substring(ops.length() - 2);
            if (!isReturnOp(last)) {
                return null;
            }
            return cur <= 1 ? "档1（void 被压成 return）" : "档≥3（连有返回值的方法也被压）";
        } catch (Throwable t) {
            return null;
        }
    }
}