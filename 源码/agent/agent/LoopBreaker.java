package com.terminalbane.agent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 【第32轮修148】死循环拦截（借鉴通用做法的 InfiniteLoopInterceptor，等长版）。
 *
 * <p>对「来自 mods 目录的第三方类」扫描每个方法的字节码：
 * 找“<b>无出口的向后跳转</b>”（区间内无 return / athrow / 向区间外的跳转）= 真死循环，然后：
 * <ul>
 *   <li><b>GOTO → 按方法返回类型「返回默认值」</b>（3 字节等长：如
 *       {@code iconst_0 + ireturn + nop}）——任何位置（含“结尾 GOTO”）都安全，
 *       自带压值、不依赖原栈；</li>
 *   <li><b>条件跳转 → 直行</b>（偏移改为 +3，不跳）；要求后面还有指令。</li>
 * </ul>
 * 不改类长度、不动 StackMap / 异常表 —— 与 agent 的“等长改写”哲学一致。
 *
 * <p>与外部模组的差异：外部模组是“插桩 + 运行 1 秒后跳出”（变长插桩，需要重算帧）；
 * 我们是“把无出口回跳直接打破”（等长、零帧风险）。只处理<b>无任何退出路径</b>的循环
 * （正常代码里几乎不存在），把误伤面压到最低。
 */
public final class LoopBreaker {

    private LoopBreaker() {
    }

    /** 每类最多处理的回跳处数（防失控）。 */
    private static final int MAX_FIX_PER_CLASS = 64;

    public static byte[] process(byte[] data, String classSlash) {
        try {
            if (data == null || data.length < 32) {
                return null;
            }
            // —— 1) 解析常量池：记录全部 UTF8 + 找 "Code" 名字的索引 ——
            Map<Integer, String> utf8 = new HashMap<Integer, String>();
            Set<Integer> codeNameIdx = new HashSet<Integer>();
            int pos = 8;
            int cpCount = u2(data, pos);
            pos += 2;
            for (int i = 1; i < cpCount; i++) {
                int tag = data[pos] & 0xFF;
                pos++;
                switch (tag) {
                    case 1: { // Utf8
                        int len = u2(data, pos);
                        String s = new String(data, pos + 2, len, "UTF-8");
                        utf8.put(i, s);
                        if ("Code".equals(s)) {
                            codeNameIdx.add(i);
                        }
                        pos += 2 + len;
                        break;
                    }
                    case 3:
                    case 4:
                        pos += 4;
                        break;
                    case 5:
                    case 6:
                        pos += 8;
                        i++;
                        break;
                    case 7:
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        pos += 2;
                        break;
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        pos += 4;
                        break;
                    case 15:
                        pos += 3;
                        break;
                    default:
                        return null;
                }
            }
            // —— 2) 头 + 接口 ——
            pos += 6; // access_flags / this_class / super_class
            int ifCount = u2(data, pos);
            pos += 2 + ifCount * 2;
            // —— 3) 字段（跳过）——
            int fCount = u2(data, pos);
            pos += 2;
            for (int i = 0; i < fCount; i++) {
                pos += 6; // access/name/desc
                int ac = u2(data, pos);
                pos += 2;
                for (int j = 0; j < ac; j++) {
                    pos += 2; // nameIdx
                    int len = (int) u4(data, pos);
                    pos += 4 + len;
                }
            }
            // —— 4) 方法：收集每个方法的 Code（code[] 绝对位置 + 长度 + 返回类型）——
            int mCount = u2(data, pos);
            pos += 2;
            java.util.List<int[]> codes = new java.util.ArrayList<int[]>();
            for (int i = 0; i < mCount; i++) {
                int descIdx = u2(data, pos + 4);
                pos += 6; // access/name/desc
                int ret = returnKind(utf8.get(descIdx));
                int ac = u2(data, pos);
                pos += 2;
                for (int j = 0; j < ac; j++) {
                    int aName = u2(data, pos);
                    int aLen = (int) u4(data, pos + 2);
                    int contentPos = pos + 6;
                    if (codeNameIdx.contains(aName)) {
                        // Code: u2 maxStack; u2 maxLocals; u4 codeLen; code[];
                        int codeLen = (int) u4(data, contentPos + 4);
                        int codeAbs = contentPos + 8;
                        if (codeLen > 0 && codeAbs + codeLen <= data.length) {
                            codes.add(new int[]{codeAbs, codeLen, ret});
                        }
                    }
                    pos = contentPos + aLen;
                }
            }
            // —— 5) 扫描 + 判定 + 等长修改 ——
            byte[] out = null;
            int fixed = 0;
            for (int[] cse : codes) {
                int codeAbs = cse[0];
                int codeLen = cse[1];
                int ret = cse[2];
                for (int pc = 0; pc < codeLen; ) {
                    int op = data[codeAbs + pc] & 0xFF;
                    int ilen = instrLen(data, codeAbs + pc, codeAbs);
                    if (ilen <= 0 || pc + ilen > codeLen) {
                        break;
                    }
                    if (op == 0xA7) { // GOTO → 返回默认值
                        int rel = (short) (((data[codeAbs + pc + 1] & 0xFF) << 8) | (data[codeAbs + pc + 2] & 0xFF));
                        int target = pc + rel;
                        if (target >= 0 && target <= pc && isInfiniteLoop(data, codeAbs, codeLen, target, pc)) {
                            if (out == null) {
                                out = data.clone();
                            }
                            writeReturnDefault(out, codeAbs + pc, ret);
                            fixed++;
                        }
                    } else {
                        boolean cond3 = (op >= 0x99 && op <= 0xA6) || op == 0xC6 || op == 0xC7;
                        if (cond3) { // 【第32轮修163】弃值直行（pop/pop2 + nop + nop）——不再改成“假跳转”（旧法会制造缺帧的新分支目标→VerifyError）
                            int rel = (short) (((data[codeAbs + pc + 1] & 0xFF) << 8) | (data[codeAbs + pc + 2] & 0xFF));
                            int target = pc + rel;
                            if (target >= 0 && target <= pc && pc + 3 < codeLen
                                    && isInfiniteLoop(data, codeAbs, codeLen, target, pc)
                                    && fallsBackIntoLoop(data, codeAbs, codeLen, pc)) {
                                if (out == null) {
                                    out = data.clone();
                                }
                                int popOp = ((op >= 0x99 && op <= 0x9E) || op == 0xC6 || op == 0xC7) ? 0x57 : 0x58;
                                out[codeAbs + pc] = (byte) popOp;
                                out[codeAbs + pc + 1] = (byte) 0x00;
                                out[codeAbs + pc + 2] = (byte) 0x00;
                                fixed++;
                            }
                        }
                    }
                    if (fixed >= MAX_FIX_PER_CLASS) {
                        break;
                    }
                    pc += ilen;
                }
                if (fixed >= MAX_FIX_PER_CLASS) {
                    break;
                }
            }
            if (out != null) {
                AgentLog.info("[死循环拦截] " + classSlash.replace('/', '.') + " : " + fixed + " 处“无出口回跳”已打破");
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 返回类型编码：0=V / 1=I(含 Z) / 2=F / 3=J / 4=D / 5=L,[。 */
    private static int returnKind(String desc) {
        try {
            if (desc == null) {
                return 5;
            }
            int i = desc.lastIndexOf(')');
            char c = (i >= 0 && i + 1 < desc.length()) ? desc.charAt(i + 1) : 'V';
            switch (c) {
                case 'V':
                    return 0;
                case 'I':
                case 'Z':
                case 'B':
                case 'C':
                case 'S':
                    return 1;
                case 'F':
                    return 2;
                case 'J':
                    return 3;
                case 'D':
                    return 4;
                default:
                    return 5; // L… 或 […
            }
        } catch (Throwable t) {
            return 5;
        }
    }

    /** 在 3 字节空间里写入「返回默认值」序列（等长；返回指令落在最后字节，避免"return 后代码"需要帧）。 */
    private static void writeReturnDefault(byte[] out, int at, int ret) {
        switch (ret) {
            case 0: // void: nop; nop; return
                out[at] = (byte) 0x00;
                out[at + 1] = (byte) 0x00;
                out[at + 2] = (byte) 0xB1;
                break;
            case 1: // int/boolean: nop; iconst_0; ireturn
                out[at] = (byte) 0x00;
                out[at + 1] = (byte) 0x03;
                out[at + 2] = (byte) 0xAC;
                break;
            case 2: // float: nop; fconst_0; freturn
                out[at] = (byte) 0x00;
                out[at + 1] = (byte) 0x0B;
                out[at + 2] = (byte) 0xAE;
                break;
            case 3: // long: nop; lconst_0; lreturn
                out[at] = (byte) 0x00;
                out[at + 1] = (byte) 0x09;
                out[at + 2] = (byte) 0xAD;
                break;
            case 4: // double: nop; dconst_0; dreturn
                out[at] = (byte) 0x00;
                out[at + 1] = (byte) 0x0E;
                out[at + 2] = (byte) 0xAF;
                break;
            default: // 对象/数组: nop; aconst_null; areturn
                out[at] = (byte) 0x00;
                out[at + 1] = (byte) 0x01;
                out[at + 2] = (byte) 0xB0;
                break;
        }
    }

    /** 区间 [start, end) 内是否存在退出路径（return / athrow / 向区间外的跳转）；没有 = 死循环。 */
    private static boolean isInfiniteLoop(byte[] d, int codeAbs, int codeLen, int start, int end) {
        for (int q = start; q < end; ) {
            int op = d[codeAbs + q] & 0xFF;
            if ((op >= 172 && op <= 177) || op == 191) {
                return false;
            }
            if (op == 0xC8 || op == 0xC9 || op == 0xAA || op == 0xAB) {
                return false; // goto_w / switch：结构复杂，保守放弃
            }
            boolean j = (op == 0xA7) || (op >= 0x99 && op <= 0xA6) || op == 0xC6 || op == 0xC7;
            if (j) {
                int rel = (short) (((d[codeAbs + q + 1] & 0xFF) << 8) | (d[codeAbs + q + 2] & 0xFF));
                int t = q + rel;
                if (t < start || t >= end) {
                    return false; // 有向外的跳转 = 有出口
                }
            }
            int ilen = instrLen(d, codeAbs + q, codeAbs);
            if (ilen <= 0) {
                return false;
            }
            q += ilen;
        }
        return true;
    }

    /**
     * 【第32轮修163】“直行”改写前的保守校验：fall-through 必须是“回路里”的，才允许打破。
     * <p>从 pc+3 向前扫描：先遇 return/athrow → 出口；先遇向后跳（目标 ≤ pc）→ 留环；其它 → 出口。
     * <p>实测：外部模组 ASM ClassWriter.getCommonSuperClass 的 while(!(...)) 循环，fall-through 就是出口
     * ——旧逻辑误判“无出口”并改写 → 类 VerifyError → 游戏崩。此校验杜绝该类误伤。
     */
    private static boolean fallsBackIntoLoop(byte[] d, int codeAbs, int codeLen, int pc) {
        int q = pc + 3;
        int steps = 0;
        while (q < codeLen && steps < 128) {
            int op = d[codeAbs + q] & 0xFF;
            if ((op >= 172 && op <= 177) || op == 191) {
                return false;
            }
            int ilen = instrLen(d, codeAbs + q, codeAbs);
            if (ilen <= 0) {
                return false;
            }
            if (op == 0xA7 || (op >= 0x99 && op <= 0xA6) || op == 0xC6 || op == 0xC7) {
                if (q + 3 > codeLen) {
                    return false;
                }
                int rel = (short) (((d[codeAbs + q + 1] & 0xFF) << 8) | (d[codeAbs + q + 2] & 0xFF));
                int t = q + rel;
                if (t <= pc && t >= 0) {
                    return true;
                }
                return false;
            }
            if (op == 0xC8 || op == 0xC9 || op == 0xAA || op == 0xAB) {
                return false;
            }
            q += ilen;
            steps++;
        }
        return false;
    }
    // ------------------------------------------------------------------ 字节工具
    static int u2(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    static long u4(byte[] b, int i) {
        return ((long) (b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16)
                | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    static int i32(byte[] b, int i) {
        return ((b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16)
                | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    /**
     * JVM 指令长度（{@code codeAbs + rel} = 指令绝对位置；switch 的对齐以 code 起点为基准）。
     */
    static int instrLen(byte[] b, int absPos, int codeAbs) {
        int rel = absPos - codeAbs;
        int op = b[absPos] & 0xFF;
        switch (op) {
            case 0x10:
            case 0x12:
            case 0x15:
            case 0x16:
            case 0x17:
            case 0x18:
            case 0x19:
            case 0x36:
            case 0x37:
            case 0x38:
            case 0x39:
            case 0x3A:
            case 0xA9:
            case 0xBC:
                return 2;
            case 0x11:
            case 0x13:
            case 0x14:
            case 0x84:
            case 0x99:
            case 0x9A:
            case 0x9B:
            case 0x9C:
            case 0x9D:
            case 0x9E:
            case 0x9F:
            case 0xA0:
            case 0xA1:
            case 0xA2:
            case 0xA3:
            case 0xA4:
            case 0xA5:
            case 0xA6:
            case 0xA7:
            case 0xA8:
            case 0xB2:
            case 0xB3:
            case 0xB4:
            case 0xB5:
            case 0xB6:
            case 0xB7:
            case 0xB8:
            case 0xBB:
            case 0xBD:
            case 0xC0:
            case 0xC1:
            case 0xC6:
            case 0xC7:
                return 3;
            case 0xB9:
            case 0xBA:
            case 0xC8:
            case 0xC9:
                return 5;
            case 0xC5:
                return 4;
            case 0xAA: {
                int pad = (4 - ((rel + 1) % 4)) % 4;
                int base = absPos + 1 + pad;
                int low = i32(b, base + 4);
                int high = i32(b, base + 8);
                return 1 + pad + 12 + (high - low + 1) * 4;
            }
            case 0xAB: {
                int pad = (4 - ((rel + 1) % 4)) % 4;
                int base = absPos + 1 + pad;
                int npairs = i32(b, base + 4);
                return 1 + pad + 8 + npairs * 8;
            }
            case 0xC4: {
                int op2 = b[absPos + 1] & 0xFF;
                return (op2 == 0x84) ? 6 : 4;
            }
            default:
                return 1;
        }
    }
}