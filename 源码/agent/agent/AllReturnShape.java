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

    // 【P1-8】阈值改为运行期解码，常量池不直接暴露判据数值。
    private static final int BASE_MIN = AgentObf.num(1513922079);
    private static final int CUR_MAX = AgentObf.num(1513922065);
    private static final int CUR_SHORT = AgentObf.num(1513922069);
    private static final int CUR_ONE = AgentObf.num(1513922070);

    private AllReturnShape() {
    }

    /** 【修1289】从体签名里取 {@code t=} 末字节串（取不到返回 null）。 */
    public static String tailOf(String sig) {
        try {
            if (sig == null) {
                return null;
            }
            int i = sig.indexOf(" t=");
            if (i < 0) {
                return null;
            }
            int j = i + 3;
            int k = j;
            while (k < sig.length() && sig.charAt(k) != ' ') {
                k++;
            }
            return k > j ? sig.substring(j, k) : null;
        } catch (Throwable t) {
            return null;
        }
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
            if (cur < 0 || base < BASE_MIN) {
                return null;
            }
            // 【修1289】上限从 2 放宽到 6：对手学会了"压平后补 NOP / 用 getstatic 取默认值"，
            //   旧判据（len<=2）对 len=3~6 的压平体完全失明。放宽的代价用下面两条硬约束抵消：
            //   ① 首指令必须是"压默认值"；② 末指令必须是 return 系 —— 正常方法不会长成这个形状。
            if (cur > CUR_MAX) {
                return null;
            }
            String ops = opOf(curSig);
            if (ops == null || ops.length() < 2) {
                return null;
            }
            String first = ops.substring(0, 2);
            // 【修1289】末指令优先取体签名里的 t=（InjectSweep 新加的"末 2 字节"）；
            //   旧签名没有 t= 时：只有 len<=2 才能从 o= 直接当尾巴用，更长的一律判不了（宁漏勿错）。
            String last = tailOf(curSig);
            if (last != null && last.length() > 2) {
                last = last.substring(last.length() - 2);   // t= 是最多 2 字节，取末字节 = 真正的最后一条指令
            }
            if (last == null) {
                if (cur > CUR_SHORT) {
                    return null;
                }
                last = ops.substring(ops.length() - 2);
            }
            if (!isReturnOp(last)) {
                return null;
            }
            // 【修1289】len=1 的经典压平是"整条只有 return"（void），没有"压默认值"那一拍 ⇒ 单独放过；
            //   len>=2 才要求首指令是压默认值（否则正常短方法也会被误判）。
            if (cur > CUR_ONE && !isDefaultPushOp(first)) {
                return null;
            }
            // 【修1289】类级聚合：len<=2 仍按原档位报；3~6 = 极可能的"带填充压平"，
            //   由调用方（InjectSweep）累计到类级判据里，避免逐方法误报单点定罪。
            return cur <= CUR_ONE ? "档1（void 被压成 return）"
                    : cur <= CUR_SHORT ? "档≥3（连有返回值的方法也被压）"
                    : "档≥3（带填充/常量，len=" + cur + "）";
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【修1289】是否"压默认值"的指令：`aconst_null` / `iconst_*` / `lconst_*` / `fconst_*` / `dconst_*`，
     * 以及 `getstatic`（对手把默认值缓存在静态字段里时用它，长度 3）。
     * 不含 `bipush/ldc` —— 那两种在正常方法里也太常见（`return 5;`），放进来会显著抬高误报。
     */
    public static boolean isDefaultPushOp(String opHex) {
        try {
            if (opHex == null || opHex.length() != 2) {
                return false;
            }
            int op = Integer.parseInt(opHex, 16);
            return op == 0x01                                  // aconst_null
                    || (op >= 0x02 && op <= 0x08)              // iconst_m1..iconst_5
                    || op == 0x09 || op == 0x0A                // lconst_0/1
                    || (op >= 0x0B && op <= 0x0D)              // fconst_0..2
                    || (op >= 0x0E && op <= 0x0F)              // dconst_0/1
                    || op == 0xB2;                             // getstatic
        } catch (Throwable t) {
            return false;
        }
    }
}