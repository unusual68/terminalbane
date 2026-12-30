package com.terminalbane.agent;

import java.nio.charset.StandardCharsets;

/**
 * 等长字节替换（读路径）：ldc "items" + invokestatic FieldHandler.getField
 * → getfield items + nop + nop。栈效果等价，StackMapTable 原样有效。
 */
public final class VanillaFieldCallRepair {


    private static final String HANDLER_B64 = "Y29tL3d6ei9mb3JldmVyX2xvdmVfc3dvcmQvY29yZS9ob29rL0ZpZWxkSGFuZGxlcg==";
    private static String handlerName() {
        try {
            return new String(java.util.Base64.getDecoder().decode(HANDLER_B64), StandardCharsets.ISO_8859_1);
        } catch (Throwable t) {
            return "";
        }
    }

    public static byte[] repair(String host, byte[] data) {
        if (host == null || data == null || data.length < 128 || !"net/minecraft/world/entity/player/Inventory".equals(host)) {
            return null;
        }
        try {
            byte[] work = data.clone();
            int n = scan(work);
            if (n <= 0) return null;
            AgentLog.infoOnce("vanillaField", "[原版背包字段还原] " + host + " 已还原 " + n + " 处读调用");
            return work;
        } catch (Throwable t) {
            AgentLog.count("vanillaField:skip");
            t.printStackTrace(System.err);
            return null;
        }
    }

    static int scan(byte[] b) throws Exception {
        int cpCount = u2(b, 8);
        // 常量池解析：收集 Utf8 值、Class、NameAndType、Methodref、Fieldref
        String[] utf8 = new String[cpCount + 1];
        int[] classOf = new int[cpCount + 1];   // Class → utf8 idx
        int[] stringOf = new int[cpCount + 1];  // String → utf8 idx
        int[] natName = new int[cpCount + 1];   // NameAndType → utf8 idx (name)
        int[] natDesc = new int[cpCount + 1];
        int[] refClass = new int[cpCount + 1];  // Methodref/Fieldref → class idx
        int[] refNat = new int[cpCount + 1];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p] & 0xFF;
            p++;
            switch (tag) {
                case 1: {
                    int len = u2(b, p);
                    utf8[i] = new String(b, p + 2, len, StandardCharsets.ISO_8859_1);
                    p += 2 + len;
                    break;
                }
                case 7: classOf[i] = u2(b, p); p += 2; break;
                case 8: stringOf[i] = u2(b, p); p += 2; break;
                case 16: case 19: case 20: p += 2; break;
                case 15: p += 3; break;
                case 9: case 10: // Fieldref / Methodref
                    refClass[i] = u2(b, p); refNat[i] = u2(b, p + 2); p += 4; break;
                case 11: p += 4; break;
                case 12: natName[i] = u2(b, p); natDesc[i] = u2(b, p + 2); p += 4; break;
                case 3: case 4: p += 4; break;
                case 17: case 18: p += 4; break;
                case 5: case 6: p += 8; i++; break;
                default: return 0;
            }
            if (p > b.length) return 0;
        }
        // 定位：handlerClass / getField methodref / items fieldref
        int handlerClass = -1, inventoryClass = -1;
        for (int i = 1; i <= cpCount; i++) {
            if (classOf[i] > 0 && utf8[classOf[i]] != null) {
                String cn = utf8[classOf[i]];
                if (cn.equals(handlerName())) handlerClass = i;
                if (cn.equals("net/minecraft/world/entity/player/Inventory")) inventoryClass = i;
            }
        }
        System.err.println("[DBG] handlerClass=" + handlerClass + " inventoryClass=" + inventoryClass);
        if (handlerClass <= 0 || inventoryClass <= 0) return 0;
        int getFieldRef = -1, itemsFieldRef = -1;
        for (int i = 1; i <= cpCount; i++) {
            if (refClass[i] > 0 && refNat[i] > 0 && natName[refNat[i]] > 0) {
                String name = utf8[natName[refNat[i]]];
                String desc = utf8[natDesc[refNat[i]]];
                if (refClass[i] == handlerClass && "getField".equals(name)
                        && "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;".equals(desc)) {
                    getFieldRef = i;
                }
                if (refClass[i] == inventoryClass && ("items".equals(name) || "f_35974_".equals(name))
                        && "Lnet/minecraft/core/NonNullList;".equals(desc)) {
                    itemsFieldRef = i;
                }
            }
        }
        System.err.println("[DBG] getFieldRef=" + getFieldRef + " itemsFieldRef=" + itemsFieldRef
                + " refClass76=" + refClass[76] + " refNat76=" + refNat[76] + " name76=" + utf8[natName[76]]);
        if (getFieldRef <= 0) {
            // 原版类没有 getfield items 的 Fieldref（被删了），需要新建 —— 这需要扩常量池，太复杂。
            // 但 FieldAccessTransformer 不删原 Fieldref，只是把指令换掉 ⇒ 原版 Fieldref 仍在。
            return 0;
        }
        if (itemsFieldRef <= 0) return 0;

        // 找方法 Code 区，做模式替换
        p += 6;
        int ifc = u2(b, p); p += 2 + ifc * 2;
        int fields = u2(b, p); p += 2;
        for (int i = 0; i < fields; i++) {
            p += 6;
            int ac = u2(b, p); p += 2;
            for (int k = 0; k < ac; k++) p += 6 + i4(b, p + 2);
        }
        int methods = u2(b, p); p += 2;
        int fixed = 0;
        for (int i = 0; i < methods; i++) {
            int ac = u2(b, p + 6);
            p += 8;
            for (int k = 0; k < ac; k++) {
                int attrNameIdx = u2(b, p);
                int len = i4(b, p + 2);
                int body = p + 6;
                if (len > 8 && "Code".equals(utf8[attrNameIdx])) {
                    int codeLen = i4(b, body + 4);
                    if (codeLen > 0 && body + 8 + codeLen <= b.length) {
                        fixed += fixCode(b, body + 8, codeLen, stringOf, cpCount - 1, itemsUtf8(utf8), getFieldRef, itemsFieldRef);
                    }
                }
                p = body + len;
            }
        }
        return fixed;
    }

    /** 找 items 的 utf8 索引。 */
    static int itemsUtf8(String[] utf8) {
        for (int i = 1; i < utf8.length; i++) {
            if ("items".equals(utf8[i])) return i;
        }
        return -1;
    }

    static int fixCode(byte[] b, int start, int len, int[] stringOf, int cpMax, int itemsStrIdx, int getFieldRef, int itemsFieldRef) {
        int end = start + len;
        int fixed = 0;
        int i = start;
        while (i + 6 <= end) {
            int op = b[i] & 0xFF;
            int strIdx = -1;
            int next = i;
            if (op == 0x12 && i + 2 <= end) { strIdx = stringOf[b[i + 1] & 0xFF]; next = i + 2; }        // ldc
            else if (op == 0x13 && i + 3 <= end) { strIdx = (u2(b, i + 1) <= cpMax) ? stringOf[u2(b, i + 1)] : -1; next = i + 3; }
            if (op == 0x12 || op == 0x13) System.err.println("[DBG-fix] ldc op=" + Integer.toHexString(op) + " strIdx=" + strIdx + " want=" + itemsStrIdx + " next=" + Integer.toHexString(b[next] & 0xFF));
            if (strIdx != itemsStrIdx) { i += (op == 0x13) ? 3 : (op == 0x12 ? 2 : 1); continue; }
            if (b[next] != (byte) 0xB8) { i = next; continue; }                // invokestatic
            int mr = u2(b, next + 1);
            if (mr != getFieldRef) { i = next; continue; }
            // 匹配！替换 ldc/ldc_w + invokestatic(3B) → getfield(3B) + nop...
            int replacement = 3; // getfield
            int total = (next - i) + 3;
            int getfieldAt = i;
            b[getfieldAt] = (byte) 0xB4;                                       // getfield
            b[getfieldAt + 1] = (byte) ((itemsFieldRef >> 8) & 0xFF);
            b[getfieldAt + 2] = (byte) (itemsFieldRef & 0xFF);
            for (int k = getfieldAt + 3; k < i + total; k++) b[k] = 0x00;      // nop
            fixed++;
            i = i + total;
        }
        return fixed;
    }

    static int u2(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    static int i4(byte[] b, int off) {
        return (b[off] << 24) | ((b[off + 1] & 0xFF) << 16) | ((b[off + 2] & 0xFF) << 8) | (b[off + 3] & 0xFF);
    }
}
