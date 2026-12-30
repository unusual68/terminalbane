package com.terminalbane.agent;

import java.util.HashMap;
import java.util.Map;

/**
 * 【第32轮修148/149】反射链拦截（借鉴通用做法的 ClassProtected 规则库；等长哑火版）。
 *
 * <p>对「来自 mods 目录的第三方类」扫描字节码，命中下列"反射攻击链"时把关键调用点<b>等长哑火</b>：
 * <ol>
 *   <li>【修148】<code>LDC "危险类名" + INVOKESTATIC Class.forName(String)</code> →
 *       哑火 forName（pop; aconst_null; nop）；</li>
 *   <li>【修149】<code>LDC "theUnsafe" + INVOKEVIRTUAL Class.getDeclaredField(String)</code> →
 *       哑火 getDeclaredField（pop2; aconst_null; nop）；</li>
 *   <li>【修149】<code>LDC "halt"/"loadAgent" … INVOKEVIRTUAL Class.getMethod … INVOKEVIRTUAL Method.invoke</code>
 *       （窗口 12 条指令）→ 哑火 invoke（pop2; pop; aconst_null）。</li>
 * </ol>
 * 不改类长度、不动 StackMap。危险名均为"字面量精确匹配"（无 mod 名）。
 */
public final class ReflectGuard {

    private ReflectGuard() {
    }

    /** 危险类名（v1：forName 入口）。 */
    private static final String[] DANGEROUS = {
            "java.lang.Runtime",
            "java.lang.ProcessBuilder",
            "sun.misc.Unsafe",
            "jdk.internal.misc.Unsafe",
            "com.sun.tools.attach.VirtualMachine",
            "sun.tools.attach.HotSpotVirtualMachine",
            // 【修324】★反射踢人：把「玩家连接面」也纳入 forName 目标 ——
            // 第三方类里出现 `Class.forName("…PlayerList")` 这类字面量 + 反射调用（getMethod/invoke）
            // 一律哑火（正常 mod 不会用反射去踢玩家；这条是纯结构性判据，无 mod 名）。
            "net.minecraft.server.players.PlayerList",
            "net.minecraft.server.network.ServerGamePacketListenerImpl",
            "net.minecraft.server.level.ServerPlayer",
            "net.minecraft.network.Connection",
            // 【修347-W16】★反射改我方状态：第三方类里出现 `Class.forName("com.terminalbane.…")` + 反射调用
            //  ⇒ 一律哑火（正常 mod 不会用反射去读/写我方内部类；纯结构性判据，不含任何 mod 名）。
            //  自保护见 process 入口：我方类自身不做反射哑火。
            "com.terminalbane."
    };
    /** 【第32轮修159】“类还原/变压器管理”反射名（LDC 名 + Class.getDeclaredMethod → 哑火 getDeclaredMethod）。 */
    private static final String[] RESTORE_METHODS = {
            "redefineClass",
            "getOriginalClassBytes",
            "getClassBytes",
            "getAllLoadedClasses",
            AgentStrings.join("getInstru", "mentation")
    };

    /** 【第32轮修165】“能拦则拦”：常见反射攻击链的方法名（LDC 名 + getDeclaredMethod/getMethod → 哑火“取法”动作）。
     * <p>背景（联网核实）：经典链 {@code Class.forName("java.lang.Runtime").getMethod("exec",String.class).invoke(...)}
     * 与 {@code getMethod("getRuntime")} 变体；以及类定义 / 变压器管理类入口。halt/loadAgent 由既有名单覆盖。 */
    private static final String[] INVOKE_NAMES = {
            "exec", "exit", "getRuntime", "defineClass", "defineHiddenClass", "defineAnonymousClass",
            "addTransformer", "removeTransformer", "retransformClasses", "setSecurityManager",
            // 【第32轮修168】仪器面补充（联网核实的 JDK 反射入口）：模块开放 / 原生方法前缀 / 模块导出
            "redefineModule", "addOpens", "addExports", "setNativeMethodPrefix",
            // 【第32轮修170】句柄面：反射取“高权 Lookup / MethodHandle”同样哑火
            "privateLookupIn", "unreflect",
            // 【修324】★反射踢人：第三方类里 `LDC "disconnect"/"kick" + getMethod + invoke` 这类链 ⇒ 哑火 invoke
            "disconnect", "kick", "onDisconnect",
            // 【修347-W16】反射「突破访问限制」的取法动作（常见于「改别人私有字段 / 调私有方法」链）
            "setAccessible"
    };

    /** 危险方法名（v2：halt / loadAgent 反射链；这两个词在正常游戏文本里几乎不出现）。 */
    private static final String[] DANGEROUS_METHODS = {
            "halt",
            "loadAgent"
    };

    /** 窗口大小（条）。 */
    private static final int WINDOW = 12;

    /** 【第32轮修152】隐藏类审计开关（由 BaneTransformer 在调用前注入）。 */
    public static boolean HIDDEN_AUDIT = true;
    /** 【第32轮修182】类字面量“单查”（按名取字段/构造器）开关：true=拦、false=放行。
     * 由 BaneTransformer 用 cfg.blockThirdPartyUnsafe 注入；默认 false（保第三方库兼容）。 */
    public static volatile boolean SINGLE_BLOCK = false;

    public static byte[] process(byte[] data, String classSlash) {
        return process(data, classSlash, null);
    }

    public static byte[] process(byte[] data, String classSlash, String extraNames) {
        try {
            if (data == null || data.length < 32) {
                return null;
            }
            // 【修347-W16】自保护：**我方类**绝不做反射哑火 —— 我们要拦的是「第三方用反射改我方状态」，
            //  若连我方自己类里的反射调用也哑火，会把我方合法的反射链（读 agent 静态、读配置…）打死。
            if (OursNamespace.isOursName(classSlash)) {
                return null;
            }
            // —— 1) 常量池解析（保留所需条目）——
            Map<Integer, String> utf8 = new HashMap<Integer, String>();
            Map<Integer, String> stringConst = new HashMap<Integer, String>(); // String → utf8 字符串
            Map<Integer, String> classConst = new HashMap<Integer, String>();  // Class → utf8 名
            Map<Integer, int[]> nat = new HashMap<Integer, int[]>();           // NameAndType → [nameIdx, descIdx]
            Map<Integer, int[]> mref = new HashMap<Integer, int[]>();          // Methodref → [classIdx, natIdx]
            Map<Integer, int[]> meta = new HashMap<Integer, int[]>();
            java.util.Set<Integer> codeNameIdx = new java.util.HashSet<Integer>();
            int pos = 8;
            int cpCount = LoopBreaker.u2(data, pos);
            pos += 2;
            for (int i = 1; i < cpCount; i++) {
                int tag = data[pos] & 0xFF;
                pos++;
                switch (tag) {
                    case 1: {
                        int len = LoopBreaker.u2(data, pos);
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
                    case 20: {
                        int idx = LoopBreaker.u2(data, pos);
                        meta.put(i, new int[]{tag, idx});
                        pos += 2;
                        break;
                    }
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18: {
                        int a = LoopBreaker.u2(data, pos);
                        int b2 = LoopBreaker.u2(data, pos + 2);
                        meta.put(i, new int[]{tag, a, b2});
                        pos += 4;
                        break;
                    }
                    case 15:
                        pos += 3;
                        break;
                    default:
                        return null;
                }
            }
            // 解析三张表
            for (Map.Entry<Integer, int[]> e : meta.entrySet()) {
                int[] v = e.getValue();
                if (v[0] == 8) { // String → utf8
                    String s = utf8.get(v[1]);
                    if (s != null) {
                        stringConst.put(e.getKey(), s);
                    }
                } else if (v[0] == 7) { // Class → utf8
                    String s = utf8.get(v[1]);
                    if (s != null) {
                        classConst.put(e.getKey(), s);
                    }
                } else if (v[0] == 12) { // NameAndType
                    nat.put(e.getKey(), new int[]{v[1], v[2]});
                } else if (v[0] == 10) { // Methodref
                    mref.put(e.getKey(), new int[]{v[1], v[2]});
                }
            }
            // —— 2) 头 / 接口 / 字段 ——
            pos += 6;
            int ifCount = LoopBreaker.u2(data, pos);
            pos += 2 + ifCount * 2;
            int fCount = LoopBreaker.u2(data, pos);
            pos += 2;
            for (int i = 0; i < fCount; i++) {
                pos += 6;
                int ac = LoopBreaker.u2(data, pos);
                pos += 2;
                for (int j = 0; j < ac; j++) {
                    pos += 2;
                    int len = (int) LoopBreaker.u4(data, pos);
                    pos += 4 + len;
                }
            }
            // —— 3) 方法 → 收集 Code ——
            int mCount = LoopBreaker.u2(data, pos);
            pos += 2;
            java.util.List<int[]> codes = new java.util.ArrayList<int[]>();
            for (int i = 0; i < mCount; i++) {
                // 【修287】读方法名（判断是否 <clinit>/<init> 初始化期，见下方 codes 收集处豁免）
                int mNameIdx = LoopBreaker.u2(data, pos + 2);
                pos += 6;
                int ac = LoopBreaker.u2(data, pos);
                pos += 2;
                for (int j = 0; j < ac; j++) {
                    int aName = LoopBreaker.u2(data, pos);
                    int aLen = (int) LoopBreaker.u4(data, pos + 2);
                    int contentPos = pos + 6;
                    if (codeNameIdx.contains(aName)) {
                        int codeLen = (int) LoopBreaker.u4(data, contentPos + 4);
                        int codeAbs = contentPos + 8;
                        if (codeLen > 0 && codeAbs + codeLen <= data.length) {
                            // 【修287】<clinit>/<init> 标记：类初始化/构造期的反射=拿真 Field/类做缓存（无害），
                            // 扫描时豁免——哑火它反而让 f=null → setAccessible NPE → ExceptionInInitializerError
                            // 整游戏崩（2026-09-23 某实体模组Remove 实锤）。运行期攻击在业务方法，仍拦。
                            String eName = utf8.get(mNameIdx);
                            boolean initPhase = "<clinit>".equals(eName) || "<init>".equals(eName);
                            codes.add(new int[]{codeAbs, codeLen, initPhase ? 1 : 0});
                        }
                    }
                    pos = contentPos + aLen;
                }
            }
            // —— 4) 扫描 ——
            byte[] out = null;
            int hits = 0;
            boolean mhLogged = false; // 【修150】MH 循环审计：每类一次
            boolean hiddenLogged = false; // 【修152】隐藏类创建审计：每类一次
            for (int[] cse : codes) {
                // 【修287】初始化期豁免：<clinit>/<init> 整段不扫（它拿真 Field 不崩；
                // 运行期业务方法里的危险链照拦——用户钦定：初始化放行、运行期攻击再拦）
                if (cse.length > 2 && cse[2] == 1) {
                    continue;
                }
                int codeAbs = cse[0];
                int codeLen = cse[1];
                for (int pc = 0; pc < codeLen; ) {
                    int op = data[codeAbs + pc] & 0xFF;
                    int ilen = LoopBreaker.instrLen(data, codeAbs + pc, codeAbs);
                    if (ilen <= 0 || pc + ilen > codeLen) {
                        break;
                    }
                    // 【第32轮修150】MethodHandle 循环构造审计（只记录；此类循环"死循环拦截"不覆盖，题防卡死留意）
                    if (op == 0xB8 && !mhLogged) {
                        String mo = methodOwner(data, codeAbs + pc, mref, nat, classConst, utf8, "name");
                        String mn = methodOwner(data, codeAbs + pc, mref, nat, classConst, utf8, "method");
                        if ("java/lang/invoke/MethodHandles".equals(mo)
                                && ("whileLoop".equals(mn) || "doWhileLoop".equals(mn) || "countedLoop".equals(mn))) {
                            AgentLog.info("[MH循环审计] " + classSlash.replace('/', '.')
                                    + " : 检测到 MethodHandles." + mn + " 调用（已交给“能拦则拦”规则哑火）");
                            mhLogged = true;
                        }
                    }
                    // 【第32轮修152】隐藏类创建审计（defineHiddenClass；只记录）
                    if (HIDDEN_AUDIT && !hiddenLogged && (op == 0xB6 || op == 0xB7 || op == 0xB8)) {
                        String ho = methodOwner(data, codeAbs + pc, mref, nat, classConst, utf8, "name");
                        String hn = methodOwner(data, codeAbs + pc, mref, nat, classConst, utf8, "method");
                        if ("java/lang/invoke/MethodHandles$Lookup".equals(ho)
                                && ("defineHiddenClass".equals(hn) || "defineHiddenClassWithClassData".equals(hn))) {
                            AgentLog.info("[隐藏类审计] " + classSlash.replace('/', '.')
                                    + " : 创建隐藏类（" + hn + "）");
                            hiddenLogged = true;
                        }
                    }
                    if (op == 0x12 || op == 0x13) {
                        int idx = (op == 0x12)
                                ? (data[codeAbs + pc + 1] & 0xFF)
                                : LoopBreaker.u2(data, codeAbs + pc + 1);
                            // 【第32轮修180】类字面量旁路：危险/我方类 .class + 枚举/单查方法 → 哑火
                            String csC = classConst.get(idx);
                            if (csC != null && isProtectedName(csC)) {
                                int gmC = -1;
                                int kindC = -1;
                                int qC = pc + ilen;
                                for (int kC = 0; kC < WINDOW && qC + 3 <= codeLen; kC++) {
                                    int opC = data[codeAbs + qC] & 0xFF;
                                    if (opC == 0xB6 || opC == 0xB7) {
                                        String oC = methodOwner(data, codeAbs + qC, mref, nat, classConst, utf8, "name");
                                        String nC = methodOwner(data, codeAbs + qC, mref, nat, classConst, utf8, "method");
                                        if ("java/lang/Class".equals(oC)) {
                                            int kd = classEnumKind(nC);
                                            if (kd >= 0) {
                                                gmC = qC;
                                                kindC = kd;
                                                break;
                                            }
                                        }
                                    }
                                    int lC = LoopBreaker.instrLen(data, codeAbs + qC, codeAbs);
                                    if (lC <= 0) {
                                        break;
                                    }
                                    qC += lC;
                                }
                                if (gmC >= 0) {
                                    if (out == null) {
                                        out = data.clone();
                                    }
                                    if (kindC == 0) {
                                        // 零参：pop（recv）/ aconst_null / nop
                                        out[codeAbs + gmC] = (byte) 0x57;
                                        out[codeAbs + gmC + 1] = (byte) 0x01;
                                        out[codeAbs + gmC + 2] = (byte) 0x00;
                                    } else {
                                        // 一参：pop + pop（recv 与实参）/ aconst_null
                                        out[codeAbs + gmC] = (byte) 0x57;
                                        out[codeAbs + gmC + 1] = (byte) 0x57;
                                        out[codeAbs + gmC + 2] = (byte) 0x01;
                                    }
                                    hits++;
                                }
                            }
                        String s = stringConst.get(idx);
                        if (s != null) {
                            int next = pc + ilen;
                            if (isProtectedName(s)) {
                                // v1：forName("危险类")
                                if (next + 3 <= codeLen && (data[codeAbs + next] & 0xFF) == 0xB8) {
                                    String owner = methodOwner(data, codeAbs + next, mref, nat, classConst, utf8, "name");
                                    if ("java/lang/Class".equals(owner)
                                            && "forName".equals(methodOwner(data, codeAbs + next, mref, nat, classConst, utf8, "method"))) {
                                        if (out == null) {
                                            out = data.clone();
                                        }
                                        // 等长哑火：pop（弹 String）/ aconst_null / nop
                                        out[codeAbs + next] = (byte) 0x57;
                                        out[codeAbs + next + 1] = (byte) 0x01;
                                        out[codeAbs + next + 2] = (byte) 0x00;
                                        hits++;
                                    }
                                }
                                // 【第32轮修170】“枚举方法”旁路：窗口内 Class.getDeclaredMethods()/getMethods()/… → 哑火（aconst_null）
                                int gmScan = -1;
                                int qS = next;
                                for (int kS = 0; kS < WINDOW && qS + 3 <= codeLen; kS++) {
                                    int opS = data[codeAbs + qS] & 0xFF;
                                    if (opS == 0xB6 || opS == 0xB7) {
                                        String oS = methodOwner(data, codeAbs + qS, mref, nat, classConst, utf8, "name");
                                        String nS = methodOwner(data, codeAbs + qS, mref, nat, classConst, utf8, "method");
                                        if ("java/lang/Class".equals(oS) && isEnumerationName(nS)) {
                                            gmScan = qS;
                                            break;
                                        }
                                    }
                                    int lS = LoopBreaker.instrLen(data, codeAbs + qS, codeAbs);
                                    if (lS <= 0) {
                                        break;
                                    }
                                    qS += lS;
                                }
                                if (gmScan >= 0) {
                                    if (out == null) {
                                        out = data.clone();
                                    }
                                    // 等长哑火：pop（弹 receiver）/ aconst_null / nop
                                    out[codeAbs + gmScan] = (byte) 0x57;
                                    out[codeAbs + gmScan + 1] = (byte) 0x01;
                                    out[codeAbs + gmScan + 2] = (byte) 0x00;
                                    hits++;
                                }
                                // 【第32轮修172】loadClass 旁路：窗口内 ClassLoader.loadClass(String) → 哑火（aconst_null）
                                int glc = -1;
                                int qL = next;
                                for (int kL = 0; kL < WINDOW && qL + 3 <= codeLen; kL++) {
                                    int opL = data[codeAbs + qL] & 0xFF;
                                    if (opL == 0xB6 || opL == 0xB7) {
                                        String oL = methodOwner(data, codeAbs + qL, mref, nat, classConst, utf8, "name");
                                        String nL = methodOwner(data, codeAbs + qL, mref, nat, classConst, utf8, "method");
                                        String dL = methodOwner(data, codeAbs + qL, mref, nat, classConst, utf8, "desc");
                                        if (oL != null && oL.contains("ClassLoader") && "loadClass".equals(nL)
                                                && "(Ljava/lang/String;)Ljava/lang/Class;".equals(dL)) {
                                            glc = qL;
                                            break;
                                        }
                                    }
                                    int lL = LoopBreaker.instrLen(data, codeAbs + qL, codeAbs);
                                    if (lL <= 0) {
                                        break;
                                    }
                                    qL += lL;
                                }
                                if (glc >= 0) {
                                    if (out == null) {
                                        out = data.clone();
                                    }
                                    // 等长哑火：pop + pop（弹 receiver 与 String）/ aconst_null
                                    out[codeAbs + glc] = (byte) 0x57;
                                    out[codeAbs + glc + 1] = (byte) 0x57;
                                    out[codeAbs + glc + 2] = (byte) 0x01;
                                    hits++;
                                }
                            } else if ("theUnsafe".equals(s)) {
                                // v2-A：窗口内出现 Class.getDeclaredField → 哑火它（兼容"变量传参"写法）
                                int gm2 = -1;
                                int q2 = next;
                                for (int k = 0; k < WINDOW && q2 + 3 <= codeLen; k++) {
                                    int op2 = data[codeAbs + q2] & 0xFF;
                                    if (op2 == 0xB6 || op2 == 0xB7) {
                                        String o2 = methodOwner(data, codeAbs + q2, mref, nat, classConst, utf8, "name");
                                        String n2 = methodOwner(data, codeAbs + q2, mref, nat, classConst, utf8, "method");
                                        if ("java/lang/Class".equals(o2) && "getDeclaredField".equals(n2)) {
                                            gm2 = q2;
                                            break;
                                        }
                                    }
                                    int l2 = LoopBreaker.instrLen(data, codeAbs + q2, codeAbs);
                                    if (l2 <= 0) {
                                        break;
                                    }
                                    q2 += l2;
                                }
                                if (gm2 >= 0) {
                                    if (out == null) {
                                        out = data.clone();
                                    }
                                    // 等长哑火：pop2（弹 receiver + String）/ aconst_null / nop
                                    out[codeAbs + gm2] = (byte) 0x58;
                                    out[codeAbs + gm2 + 1] = (byte) 0x01;
                                    out[codeAbs + gm2 + 2] = (byte) 0x00;
                                    hits++;
                                }
                            } else if (isRestoreMethod(s) || isDangerousMethod(s, extraNames) || isInvokeName(s)
                                    || isProtectedName(s)) {
                                // 【第32轮修159】类还原反射链：LDC "redefineClass"/"getOriginalClassBytes"…
                                // + Class.getDeclaredMethod → 哑火 getDeclaredMethod（等长；其反射缓存将取到 null）
                                int gm3 = -1;
                                int q3 = next;
                                for (int k = 0; k < WINDOW && q3 + 3 <= codeLen; k++) {
                                    int op3 = data[codeAbs + q3] & 0xFF;
                                    if (op3 == 0xB6 || op3 == 0xB7) {
                                        String o3 = methodOwner(data, codeAbs + q3, mref, nat, classConst, utf8, "name");
                                        String n3 = methodOwner(data, codeAbs + q3, mref, nat, classConst, utf8, "method");
                                        String d3 = methodOwner(data, codeAbs + q3, mref, nat, classConst, utf8, "desc");
                                        if ("java/lang/Class".equals(o3)
                                                && ("getDeclaredMethod".equals(n3) || "getMethod".equals(n3))
                                                && "(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;".equals(d3)) {
                                            gm3 = q3;
                                            break;
                                        }
                                    }
                                    int l3 = LoopBreaker.instrLen(data, codeAbs + q3, codeAbs);
                                    if (l3 <= 0) {
                                        break;
                                    }
                                    q3 += l3;
                                }
                                if (gm3 >= 0) {
                                    if (out == null) {
                                        out = data.clone();
                                    }
                                    // 等长哑火：pop2 + pop（弹 receiver + String + Class[]）/ aconst_null
                                    out[codeAbs + gm3] = (byte) 0x58;
                                    out[codeAbs + gm3 + 1] = (byte) 0x57;
                                    out[codeAbs + gm3 + 2] = (byte) 0x01;
                                    hits++;
                                }
                            } else if (isDangerousMethod(s, extraNames)) {
                                // v2-B：LDC "halt"/"loadAgent" … getMethod … invoke → 哑火 invoke
                                int gm = -1;
                                int q = next;
                                for (int k = 0; k < WINDOW && q + 3 <= codeLen; k++) {
                                    int op2 = data[codeAbs + q] & 0xFF;
                                    if (op2 == 0xB6 || op2 == 0xB7) {
                                        String o2 = methodOwner(data, codeAbs + q, mref, nat, classConst, utf8, "name");
                                        String n2 = methodOwner(data, codeAbs + q, mref, nat, classConst, utf8, "method");
                                        if ("java/lang/Class".equals(o2) && "getMethod".equals(n2)) {
                                            gm = q;
                                            break;
                                        }
                                    }
                                    int l2 = LoopBreaker.instrLen(data, codeAbs + q, codeAbs);
                                    if (l2 <= 0) {
                                        break;
                                    }
                                    q += l2;
                                }
                                if (gm >= 0) {
                                    int r = gm + LoopBreaker.instrLen(data, codeAbs + gm, codeAbs);
                                    for (int k = 0; k < WINDOW && r + 3 <= codeLen; k++) {
                                        int op3 = data[codeAbs + r] & 0xFF;
                                        if (op3 == 0xB6 || op3 == 0xB7) {
                                            String o3 = methodOwner(data, codeAbs + r, mref, nat, classConst, utf8, "name");
                                            String n3 = methodOwner(data, codeAbs + r, mref, nat, classConst, utf8, "method");
                                            if ("java/lang/reflect/Method".equals(o3) && "invoke".equals(n3)) {
                                                if (out == null) {
                                                    out = data.clone();
                                                }
                                                // 等长哑火：pop2 + pop（弹 receiver + 2 参数）/ aconst_null
                                                out[codeAbs + r] = (byte) 0x58;
                                                out[codeAbs + r + 1] = (byte) 0x57;
                                                out[codeAbs + r + 2] = (byte) 0x01;
                                                hits++;
                                                break;
                                            }
                                        }
                                        int l3 = LoopBreaker.instrLen(data, codeAbs + r, codeAbs);
                                        if (l3 <= 0) {
                                            break;
                                        }
                                        r += l3;
                                    }
                                }
                            }
                        }
                    }
                    pc += ilen;
                }
            }
            if (out != null) {
                AgentLog.info("[反射链拦截] " + classSlash.replace('/', '.') + " : " + hits + " 处“危险反射链”入口已哑火");
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 解析 {absPos} 处 invoke 指令的目标：want="name" 返回 owner 类名；want="method" 返回方法名。 */
        /** 【第32轮修170】“枚举成员”方法名（getDeclaredMethods 等；先枚举再按名取法可绕过“按名防线”）。 */
    /** 【第32轮修176】受保护名：危险类 或 我方命名空间（com.terminalbane）。 */
    private static boolean isProtectedName(String s) {
        if (s == null) {
            return false;
        }
        // 【第32轮修180】归一化：类常量是斜杠形式（java/lang/Runtime），名单是点形式
        String d = s.replace('/', '.');
        return isDangerousClass(d) || d.startsWith("com.terminalbane");
    }
    /**
     * 【修907】Unsafe 封印的**基础设施豁免**（与 {@code AgentConfig.UNSAFE_SEAL_EXCEPT} 同口径）。
     * 库（Netty/Guava/LWJGL/ASM/启动器…）合法用 Unsafe 做零拷贝与渲染，封了会直接把网络/渲染打崩。
     */
    public static boolean isExcepted(String classSlash) {
        try {
            if (classSlash == null) {
                return true;
            }
            // 【修1242】盟友豁免：用户配置在 allyMods 里的 mod（如外部模组）
            //   拿 Unsafe 做类交换是合法功能，不能封——主保险在 decide 层整类跳过，
            //   这里对"执行代降级为只审计"的类兜底，与 MOD 端 HookBridge 盟友豁免同口径。
            if (AllyMods.isAlly(classSlash)) {
                return true;
            }
            String s = classSlash.replace('.', '/').toLowerCase(java.util.Locale.ROOT);
            String[] ex = {
                    "io/netty", "com/google", "org/lwjgl", "org/apache", "org/jetbrains", "kotlin/",
                    "it/unimi", "oshi/", "com/github", "org/objectweb", "net/fabricmc",
                    "mio/", "com/tungsten", "org/slf4j", "com/mojang", "net/minecraftforge",
                    "cpw/mods", "org/spongepowered", "java/", "jdk/", "sun/", "android/", "dalvik/",
                    "com/terminalbane"
            };
            for (String e : ex) {
                if (s.startsWith(e)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return false;
    }

    /** 【第32轮修180/修182】类字面量旁路的“枚举/单查”方法名：0=零参枚举（始终拦）、1=单查（opt-in 才拦）、-1=不处理。 */
    private static int classEnumKind(String n) {
        if ("getDeclaredMethods".equals(n) || "getMethods".equals(n)
                || "getDeclaredConstructors".equals(n) || "getConstructors".equals(n)
                || "getDeclaredFields".equals(n) || "getFields".equals(n)) {
            return 0;
        }
        if ("getDeclaredField".equals(n) || "getField".equals(n)
                || "getDeclaredConstructor".equals(n) || "getConstructor".equals(n)) {
            // 【第32轮修182】单查（按名取字段/构造器）改为 opt-in：
            // 默认放行（保第三方库兼容）；blockThirdPartyUnsafe=true 时拦（与 getUnsafe/theUnsafe 联动全封）。
            return SINGLE_BLOCK ? 1 : -1;
        }
        return -1;
    }
    private static boolean isEnumerationName(String n) {
        return "getDeclaredMethods".equals(n) || "getMethods".equals(n)
                || "getDeclaredConstructors".equals(n) || "getConstructors".equals(n)
                || "getDeclaredFields".equals(n) || "getFields".equals(n);
    }
    private static String methodOwner(byte[] d, int absPos, Map<Integer, int[]> mref,
                                      Map<Integer, int[]> nat, Map<Integer, String> classConst,
                                      Map<Integer, String> utf8, String want) {
        try {
            int mIdx = LoopBreaker.u2(d, absPos + 1);
            int[] ref = mref.get(mIdx);
            if (ref == null) {
                return null;
            }
            if ("name".equals(want)) {
                return classConst.get(ref[0]);
            }
            int[] nt = nat.get(ref[1]);
            if (nt == null) {
                return null;
            }
            if ("desc".equals(want)) {
                return utf8.get(nt[1]);
            }
            return utf8.get(nt[0]);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【第32轮修159】“类还原”反射名判据。 */
    private static boolean isRestoreMethod(String s) {
        for (String d : RESTORE_METHODS) {
            if (d.equals(s)) {
                return true;
            }
        }
        return false;
    }
    /** 【第32轮修165】反射攻击链方法名判据（exec / getRuntime / 类定义 / 变压器管理…）。 */
    private static boolean isInvokeName(String s) {
        for (String d : INVOKE_NAMES) {
            if (d.equals(s)) {
                return true;
            }
        }
        return false;
    }
    private static boolean isDangerousClass(String s) {
        for (String d : DANGEROUS) {
            if (d.equals(s)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDangerousMethod(String s, String extraNames) {
        for (String d : DANGEROUS_METHODS) {
            if (d.equals(s)) {
                return true;
            }
        }
        if (extraNames != null && !extraNames.isEmpty()) {
            for (String d : extraNames.split(",")) {
                if (s.equals(d.trim())) {
                    return true;
                }
            }
        }
        return false;
    }
}