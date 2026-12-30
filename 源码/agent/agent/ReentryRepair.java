package com.terminalbane.agent;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修670】<b>类变换管道重入修复</b>：把「写后重读的静态字段」改成本地槽读取。
 *
 * <h2>要治的东西（2026-11-08 15:45 / 15:47 两次启动崩）</h2>
 * 对手的类变换器把「当前正在变的类名 / 字节」存进<b>静态字段</b>，然后在方法剩余部分
 * <b>再读回来</b>当实参。一旦变换过程中发生<b>嵌套类加载</b>（Mixin 在处理 A 时要 B 的字节），
 * 内层调用会把静态字段覆盖，外层继续读就拿到<b>别人的类名</b>
 * ⇒ 产出的 class 文件 this_class 与外层请求的名字不一致 ⇒ {@code defineClass} 报
 * {@code NoClassDefFoundError: X (wrong name: Y)} ⇒ FML 判「Mod loading error」⇒ 整局进不去。
 *
 * <p>实证（`!外部模组` 的 {@code CoreModManager#transformClass}，javap 原文）：
 * <pre>
 *   137: putstatic #834 (String 类名)   141: putstatic #837 (byte[] 字节)
 *   144: getstatic #837                 186: getstatic #834      224: getstatic #834
 * </pre>
 * 崩溃报告里同一个 {@code defineClass} 栈同时出现两个名字
 * （{@code Brain$Provider} 与 {@code ForgeConfig$Common}、{@code IIconHelper} 与
 * {@code CommandRuntimeException}…）；嵌套链是
 * {@code announceLaunch → MixinLaunchPluginLegacy.getClassNode → ClassTransformer.transform
 * → ForeverClassLoader.maybeTransformClassBytes → CoreModManager.transformClass}。
 * 这也解释了它<b>时好时坏</b>：取决于那次嵌套是否恰好插在读写之间。
 *
 * <h2>刀法</h2>
 * 只在 <b>static</b> 且描述符为 {@code (Ljava/lang/String;[B)[B} 的方法里动手（= 类变换器签名）：
 * <ol>
 *   <li>见到 {@code aload N} 紧跟 {@code putstatic F} ⇒ 记「槽 N 此刻持有 F 的值」；</li>
 *   <li>之后任何对槽 N 的<b>写入</b>（astore/istore/…/iinc）⇒ 该记录作废（保证"槽里还是那个值"）；</li>
 *   <li>记录仍有效时遇到 {@code getstatic F}（3 字节）⇒ 就地改成 {@code aload_N; nop; nop}。</li>
 * </ol>
 * 三条性质让它<b>不可能改坏</b>：
 * <ul>
 *   <li><b>等长</b>：3 字节 → 3 字节，所有跳转偏移/异常表/行号表原样有效；</li>
 *   <li><b>栈效果相同</b>：{@code getstatic F} 压一个 F 类型值，{@code aload_N} 也压一个同类型值
 *       （因为 F 的值就是从槽 N 写进去的）⇒ <b>StackMapTable 无需重算</b>；</li>
 *   <li><b>不新增局部变量、不新增分支、不新增常量池条目</b>。</li>
 * </ul>
 * 判据不含任何 mod 名，也不依赖类名/来源；普通的「静态缓存」写法不会被命中
 * （那些方法不是这个签名）。解析任何一处不确定 ⇒ <b>整个方法一字不改</b>。
 *
 * <p><b>幂等</b>：改完之后方法里已没有可改的 {@code getstatic}，重跑得到 0 处修改。
 *
 * <p><b>诚实边界</b>：只消除「同一方法内先写后读同一静态字段」这一种不可重入形态；
 * 跨方法的静态共享、以及非嵌套的并发竞态不在范围内 —— 本次崩溃栈证明是嵌套。
 */
public final class ReentryRepair {

    /** 被修过的类数。 */
    static final AtomicLong CLASSES = new AtomicLong();
    /** 就地改写的指令点数。 */
    static final AtomicLong SITES = new AtomicLong();
    /** 判据命中但**不敢改**（解析不确定/槽位 >3/files 结构异常）的次数 —— 沉默失败必须可数。 */
    static final AtomicLong REFUSED = new AtomicLong();
    /** 已修过的类（只用于日志去重）。 */
    private static final Set<String> DONE = ConcurrentHashMap.newKeySet();

    /** 类变换器签名：String 类名 + byte[] 字节 ⇒ byte[]。 */
    static final String CTOR_SIG = "(Ljava/lang/String;[B)[B";

    private ReentryRepair() {
    }

    /** 只读判据：这段字节里有没有「类变换器签名」（极廉价预筛，绝大多数类走这条）。 */
    public static boolean maybeHasTransformer(byte[] data) {
        return data != null && data.length >= 32 && containsAscii(data, CTOR_SIG);
    }

    /**
     * 修复（长度不变）。
     *
     * <p><b>在副本上改</b>：入参一个字节都不动 —— 否则「改到一半抛异常」会把半成品交回去，
     * 那比不修更糟。只有整趟成功且真有改动才返回新数组；否则返回 {@code null}（调用方照原样用）。
     *
     * @param data       类的 class 字节（只读）
     * @param classSlash 斜杠类名（只用于日志）
     * @return 修好的副本；未命中/不敢改 ⇒ {@code null}
     */
    public static byte[] repair(byte[] data, String classSlash) {
        if (!maybeHasTransformer(data)) {
            return null;
        }
        try {
            byte[] work = data.clone();
            int n = scanAndFix(work);
            if (n > 0) {
                SITES.addAndGet(n);
                CLASSES.incrementAndGet();
                String dot = classSlash == null ? "?" : classSlash.replace('/', '.');
                if (DONE.add(dot)) {
                    AgentLog.warn("[修670 重入修复] " + dot + " ⇒ 把 " + n
                            + " 处「写后重读的静态字段」改成本地槽读取"
                            + "（否则变换期间的嵌套类加载会把它覆盖成别人的类名 ⇒ wrong name 崩）");
                } else {
                    AgentLog.detail("reentry670", "[修670] " + dot + " 再次修正 " + n + " 处");
                }
                return work;
            }
            return null;
        } catch (Throwable t) {
            REFUSED.incrementAndGet();
            AgentLog.count("silent:ReentryRepair");
            return null;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "重入修复=" + CLASSES.get() + "类/" + SITES.get() + "点"
                + (REFUSED.get() > 0L ? "/弃" + REFUSED.get() : "");
    }

    // ================= 实现 =================

    /** 解析常量池 → 方法表 → 逐方法修 Code。返回改写点数。 */
    private static int scanAndFix(byte[] b) {
        int cpCount = BytecodeEditor.u2(b, 8);
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p] & 0xFF;
            p++;
            switch (tag) {
                case 1: { // Utf8
                    int len = BytecodeEditor.u2(b, p);
                    p += 2 + len;
                    break;
                }
                case 7: case 8: case 16: case 19: case 20:
                    p += 2;
                    break;
                case 15:
                    p += 3;
                    break;
                case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
                    p += 4;
                    break;
                case 5: case 6:
                    p += 8;
                    i++;
                    break;
                default:
                    return 0; // 未知常量 ⇒ 放弃（不在不确定的字节上动手）
            }
            if (p > b.length) {
                return 0;
            }
        }
        p += 6; // access_flags, this_class, super_class
        int ifc = BytecodeEditor.u2(b, p);
        p += 2 + ifc * 2;
        int fields = BytecodeEditor.u2(b, p);
        p += 2;
        for (int i = 0; i < fields; i++) {
            p += 6;
            int ac = BytecodeEditor.u2(b, p);
            p += 2;
            for (int k = 0; k < ac; k++) {
                int len = readInt(b, p + 2);
                p += 6 + len;
            }
        }
        int methods = BytecodeEditor.u2(b, p);
        p += 2;
        int fixed = 0;
        for (int i = 0; i < methods; i++) {
            int access = BytecodeEditor.u2(b, p);
            int nameIdx = BytecodeEditor.u2(b, p + 2);
            int descIdx = BytecodeEditor.u2(b, p + 4);
            int ac = BytecodeEditor.u2(b, p + 6);
            p += 8;
            boolean isStaticCtor = (access & 0x0008) != 0 && nameIdx > 0 && descIdx > 0;
            for (int k = 0; k < ac; k++) {
                int attrNameIdx = BytecodeEditor.u2(b, p);
                int len = readInt(b, p + 2);
                int body = p + 6;
                if (len > 8 && isStaticCtor && "Code".equals(utf8(b, attrNameIdx))
                        && CTOR_SIG.equals(utf8(b, descIdx))) {
                    int codeLen = readInt(b, body + 4);
                    if (codeLen > 0 && body + 8 + codeLen <= b.length) {
                        fixed += fixCode(b, body + 8, codeLen);
                    }
                }
                p = body + len;
            }
        }
        return fixed;
    }

    /**
     * 在一个 Code 属性的指令区里做改写。
     *
     * <p>配对规则：{@code aload N(0..3)} + {@code putstatic F} ⇒ 「槽 N 此刻持有 F 的值」；
     * 之后对槽 N 的任何写入都让该记录作废；记录有效时 {@code getstatic F} → {@code aload_N; nop; nop}。
     */
    static int fixCode(byte[] b, int start, int len) {
        int end = start + len;
        // 字段签名（owner.name:desc）→ 槽号。
        // ★必须按"解析后的字段"做键，不能按常量池下标★：同一个字段可以有多条 CONSTANT_Fieldref
        //   指向它（合法且常见 —— javac 复用、但变换过的类里重复条目很普遍），按下标匹配会漏。
        Map<String, Integer> slotOf = new HashMap<String, Integer>();
        int i = start;
        while (i < end) {
            int op = b[i] & 0xFF;
            int l = BytecodeEditor.instrLen(b, i);
            if (l <= 0 || i + l > end) {
                return 0; // 解析失败 ⇒ 整个方法一字不改
            }
            // ① 配对：aload_N 紧跟 putstatic
            if (op >= 0x2A && op <= 0x2D) {           // aload_0..aload_3
                int nx = b[i + 1] & 0xFF;
                if (nx == 0xB3 && i + 4 <= end) {     // putstatic
                    putSlot(slotOf, b, BytecodeEditor.u2(b, i + 2), op - 0x2A);
                }
            } else if (op == 0x19 && i + 4 <= end) {  // aload <index>
                int idx = b[i + 1] & 0xFF;
                int nx = b[i + 2] & 0xFF;
                if (nx == 0xB3 && idx <= 3) {
                    putSlot(slotOf, b, BytecodeEditor.u2(b, i + 3), idx);
                }
            }
            // ② 槽被写 ⇒ 记录作废（保证"槽里还是那个值"）
            int written = writtenSlot(b, i, op);
            if (written >= 0) {
                final int w = written;
                slotOf.entrySet().removeIf(e -> e.getValue().intValue() == w);
            }
            i += l;
        }
        if (slotOf.isEmpty()) {
            return 0;
        }
        // 第二遍（不改上面的记录，改完后所有 getstatic 都已消失 ⇒ 幂等）
        int fixed = 0;
        i = start;
        while (i < end) {
            int op = b[i] & 0xFF;
            int l = BytecodeEditor.instrLen(b, i);
            if (l <= 0 || i + l > end) {
                return fixed;
            }
            if (op == 0xB2 && l == 3) { // getstatic
                Integer slot = slotOf.get(fieldKey(b, BytecodeEditor.u2(b, i + 1)));
                if (slot != null) {
                    b[i] = (byte) (0x2A + slot.intValue()); // aload_0..3
                    b[i + 1] = 0x00;                        // nop
                    b[i + 2] = 0x00;                        // nop
                    fixed++;
                }
            }
            i += l;
        }
        return fixed;
    }

    /** 记一条「槽 N 持有字段 F 的值」；解析不出 F 的签名 ⇒ 不记（宁可不修）。 */
    private static void putSlot(Map<String, Integer> slotOf, byte[] b, int fieldRefIdx, int slot) {
        String key = fieldKey(b, fieldRefIdx);
        if (key != null) {
            slotOf.put(key, Integer.valueOf(slot));
        }
    }

    /**
     * CONSTANT_Fieldref → {@code owner.name:desc}。
     *
     * <p>用"解析后的字段身份"当键，而不是常量池下标：同一个字段允许多条 Fieldref，
     * 按下标匹配会漏掉一半（本回归的合成类就是这么失败的，见 {@code 诊断}）。
     * 解析失败返回 null ⇒ 该处不参与配对（绝不在不确定的字节上动手）。
     */
    static String fieldKey(byte[] b, int fieldRefIdx) {
        int[] ref = refPair(b, fieldRefIdx, 9);           // 9 = CONSTANT_Fieldref
        if (ref == null) {
            return null;
        }
        String owner = classNameAt(b, ref[0]);
        int[] nt = refPair(b, ref[1], 12);                // 12 = CONSTANT_NameAndType
        if (owner == null || nt == null) {
            return null;
        }
        String name = utf8(b, nt[0]);
        String desc = utf8(b, nt[1]);
        return name == null || desc == null ? null : owner + "." + name + ":" + desc;
    }

    /** 读一个「两个 u2 指针」的常量项（tag 必须匹配）。 */
    private static int[] refPair(byte[] b, int wantIdx, int tagWanted) {
        int cpCount = BytecodeEditor.u2(b, 8);
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p] & 0xFF;
            p++;
            if (tag == 1) {
                int len = BytecodeEditor.u2(b, p);
                p += 2 + len;
            } else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) {
                if (i == wantIdx) {
                    return tag == tagWanted ? new int[]{BytecodeEditor.u2(b, p)} : null;
                }
                p += 2;
            } else if (tag == 15) {
                p += 3;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 10 || tag == 11 || tag == 12
                    || tag == 17 || tag == 18) {
                if (i == wantIdx) {
                    return tag == tagWanted
                            ? new int[]{BytecodeEditor.u2(b, p), BytecodeEditor.u2(b, p + 2)} : null;
                }
                p += 4;
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else {
                return null;
            }
        }
        return null;
    }

    /** CONSTANT_Class → 内部名。 */
    private static String classNameAt(byte[] b, int classIdx) {
        int[] one = refPair(b, classIdx, 7);
        return one == null ? null : utf8(b, one[0]);
    }

    /** 这条指令写了哪个局部槽（没有 ⇒ -1）。 */
    private static int writtenSlot(byte[] b, int i, int op) {
        if (op >= 0x3B && op <= 0x4E) {          // ?store_0..3
            return (op - 0x3B) % 4;
        }
        if (op >= 0x36 && op <= 0x3A) {          // ?store <index>
            return b[i + 1] & 0xFF;
        }
        if (op == 0x84) {                        // iinc <index>, <const>
            return b[i + 1] & 0xFF;
        }
        return -1;
    }

    private static boolean containsAscii(byte[] hay, String needle) {
        byte[] n = needle.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        int limit = hay.length - n.length;
        for (int i = 0; i <= limit; i++) {
            if (hay[i] != n[0]) {
                continue;
            }
            boolean hit = true;
            for (int k = 1; k < n.length; k++) {
                if (hay[i + k] != n[k]) {
                    hit = false;
                    break;
                }
            }
            if (hit) {
                return true;
            }
        }
        return false;
    }

    private static int readInt(byte[] b, int i) {
        return ((b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16) | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    /** 取常量池某个 Utf8（只需要能认出 "Code" 与比较描述符）。 */
    private static String utf8(byte[] b, int wantIdx) {
        int cpCount = BytecodeEditor.u2(b, 8);
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p] & 0xFF;
            p++;
            if (tag == 1) {
                int len = BytecodeEditor.u2(b, p);
                if (i == wantIdx) {
                    return new String(b, p + 2, len, java.nio.charset.StandardCharsets.UTF_8);
                }
                p += 2 + len;
            } else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) {
                p += 2;
            } else if (tag == 15) {
                p += 3;
            } else if (tag == 3 || tag == 4 || tag == 9 || tag == 10 || tag == 11 || tag == 12
                    || tag == 17 || tag == 18) {
                p += 4;
            } else if (tag == 5 || tag == 6) {
                p += 8;
                i++;
            } else {
                return null;
            }
        }
        return null;
    }
}
