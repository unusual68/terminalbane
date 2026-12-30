package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.lang.instrument.Instrumentation;

/**
 * 【修413】自研 back-edge 探针插桩器（**零 ASM 依赖**，raw bytecode 改写）。
 *
 * <p><b>为什么需要它</b>：{@link LoopSentinel} 是协作式的（只数"我方主动调 guard 的循环"），
 * 掐不了**第三方方法里的死循环**。外部模组用 {@code InfiniteLoopInterceptor} + ASM 往方法里插
 * {@code LoopController.shouldBreakLoop(...)} 做到了；我方 agent 目前**零 ASM**（jar 内不含
 * {@code org/objectweb/asm}，这本身是躲外部模组 {@code ASMOperationTransformer} 的措施），所以自己写。
 *
 * <p><b>设计取舍（关键：不新增分支目标 ⇒ 不需要重算 StackMapTable）</b>
 * <ul>
 *   <li>在每个**回边**（back-edge：跳到更早地址的分支）**之前**插入
 *       {@code LDC_w id; INVOKESTATIC LoopSentinel.probe(String)V; POP}（7 字节，栈平衡、不产生新跳转目标）
 *       ⇒ 只是"数次数 + 超阈值记账"，**不做跳转/抛异常** ⇒ 不存在 frames 难题；</li>
 *   <li>得到的热点方法由**既有刀**处理（我方 {@code AllReturn.silence(owner,level)} 早已双证）——
 *       即"探针负责归因，封印负责掐死"，避免自研插桩器去承担"安全退出"这种高危语义。</li>
 * </ul>
 *
 * <p><b>跳过清单（诚实）</b>：含 {@code tableswitch/lookupswitch}（对齐填充需重算）、
 * {@code jsr/ret/wide}、以及带 {@code RuntimeVisibleTypeAnnotations} 的方法——一律**原样放过**并记账。
 *
 * <p><b>已处理的偏移</b>：分支指令的相对偏移（跨越插入点的自动修正）、异常表三处 pc、
 * {@code LineNumberTable}、{@code LocalVariableTable/TypeTable} 的 start_pc、{@code StackMapTable}
 * 的**首帧** offset_delta（其余为相对量，不受影响）。
 */
public final class LoopWeaver {

    /** 探针目标类/方法与签名（运行时拼接，避免把整词塞进常量池）。 */
    public static final String PROBE_OWNER = "com/terminalbane/agent/" + "Loop" + "Sentinel";
    private static final String PROBE_NAME = "pro" + "be";
    private static final String PROBE_DESC = "(Ljava/lang/String;)V";

    /** 【修419】已被我方插过探针的类名（点分）——供自愈线跳过，防“我方插桩被自己当成注入”对拉。 */
    private static final java.util.Set<String> WOVEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    // ================= 【车45AH · 修519】回边探针总开关 + 护栏 =================
    // 为什么：45AG 本局 JVM 致命崩（Internal Error jvmtiRedefineClasses.cpp:3508
    //   ShouldNotReachHere），栈正好落在 LoopWeaver.attachProbe → redefineClasses。
    //   故：①子系统默认【关】（只有显式 -Dtb.loopProbe=1 才启用）；
    //       ②VerifyError/ClassFormatError 过的类进黑名单，永不再试；
    //       ③redefine 全局互斥 + 最小间隔 2s（串发/并发的 JVMTI 重定义是致命点）。
    /** 回边探针总开关（默认关）。 */
    public static final boolean ENABLED = "1".equals(System.getProperty("tb.loopProbe", "0"));
    /** 护栏①：启过 VerifyError/ClassFormatError 的类（点分名）。 */
    private static final java.util.Set<String> BLACKLIST =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 护栏②：redefine 全局锁 + 最小间隔。 */
    private static final Object REDEFINE_LOCK = new Object();
    private static final long MIN_REDEFINE_GAP_MS = 2000L;
    private static volatile long lastRedefineMs;
    /** 【修519】护栏台账计数。 */
    private static final java.util.concurrent.atomic.AtomicLong SKIPPED_OFF =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SKIPPED_BLACK =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SKIPPED_THROTTLE =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修420】woven 台账路径（mod 侧 LoopHotArbiter 读它做"确实插桩过"双校验）。 */
    private static final String WOVEN_LEDGER = "/storage/emulated/0/FCL/terminalbane-woven.log";
    private static final java.util.Set<String> WOVEN_LOGGED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 【修420】已插桩的类名快照（供 mod 侧查询；同时也已落盘）。 */
    private static volatile java.util.Set<String> WOVEN_SNAPSHOT =
            new java.util.HashSet<String>();

    /** 【修420】把已插桩类写入台账（去重、单行一类）。 */
    private static void noteWovenToLedger(String name) {
        try {
            WOVEN_SNAPSHOT.add(name);
            if (!WOVEN_LOGGED.add(name)) {
                return;
            }
            java.io.FileWriter fw = new java.io.FileWriter(WOVEN_LEDGER, true);
            try {
                fw.write(name + "\n");
            } finally {
                fw.close();
            }
        } catch (Throwable t) {
            AgentLog.count("woven台账写失败");
        }
    }

    /** 【修420】供 mod/体检查询：这个类是否"我方确实插桩过"。 */
    public static boolean wovenLedgerContains(String name) {
        return WOVEN_SNAPSHOT.contains(name);
    }

    /** 【修419】这个类是否已被我方插桩？ */
    public static boolean isWoven(String dotName) {
        return dotName != null && WOVEN.contains(dotName);
    }

    /** 【修419】已插桩类数。 */
    public static int wovenCount() {
        return WOVEN.size();
    }

    /** 【车45AH · 修519】护栏台账（供 stats 行拼接；开关默认关 ⇒ 应显示 关）。 */
    public static String gateSummary() {
        return "回边探针" + (ENABLED ? "开" : "关")
                + "：拒装(关)=" + SKIPPED_OFF.get()
                + " 黑名单跳过=" + SKIPPED_BLACK.get()
                + " 节流跳过=" + SKIPPED_THROTTLE.get()
                + " 黑名单类数=" + BLACKLIST.size()
                + " 成功=" + WOVEN.size();
    }

    private LoopWeaver() {
    }

    /**
     * 对一份类字节做 back-edge 探针插桩。
     *
     * @param cb          原始类字节
     * @param id          探针 id（会作为字符串常量写入，建议 "类#方法" 粒度另议）
     * @param onlyMethods 只处理这些方法名（null/空 = 全部方法）
     * @param report      输出：处理明细（可为 null）
     * @return 新字节；失败/无需插桩 ⇒ 返回 null（调用方保持原样）
     */
    public static byte[] weaveProbe(byte[] cb, String id, Set<String> onlyMethods, List<String> report) {
        if (cb == null || cb.length < 24 || id == null) {
            return null;
        }
        try {
            int cpCount = u2(cb, 8);
            int cpEnd = cpEnd(cb, 10, cpCount);
            if (cpEnd < 0) {
                return null;
            }
            String[] utf8 = new String[cpCount];
            collectUtf8(cb, 10, cpCount, utf8);

            // ---- 追加常量池：Utf8(id) / Utf8(owner) / Utf8(probe) / Utf8(desc) / Class / NameAndType / Methodref ----
            List<byte[]> added = new ArrayList<byte[]>();
            int idxIdUtf8 = cpCount + added.size();
            added.add(utf8Entry(id));
            // ★ldc 只能引 CONSTANT_String（tag 8），不能直接引 Utf8（tag 1）——踩过坑
            int idxId = cpCount + added.size();
            added.add(stringEntry(idxIdUtf8));
            int idxOwner = cpCount + added.size();
            added.add(utf8Entry(PROBE_OWNER));
            int idxName = cpCount + added.size();
            added.add(utf8Entry(PROBE_NAME));
            int idxDesc = cpCount + added.size();
            added.add(utf8Entry(PROBE_DESC));
            int idxClass = cpCount + added.size();
            added.add(classEntry(idxOwner));
            int idxNat = cpCount + added.size();
            added.add(natEntry(idxName, idxDesc));
            int idxMref = cpCount + added.size();
            added.add(mrefEntry(idxClass, idxNat));
            int newCpCount = cpCount + added.size();
            if (report != null) {
                report.add("cpCount=" + cpCount + " cpEnd=" + cpEnd + " idxId=" + idxId
                        + " idxMref=" + idxMref + " newCpCount=" + newCpCount);
            }

            // ---- 遍历结构：this/super/interfaces/fields/methods/attrs ----
            int p = cpEnd;
            p += 6; // access + this + super
            int ifCount = u2(cb, p);
            p += 2 + 2 * ifCount;
            int fCount = u2(cb, p);
            p += 2;
            int[] pf = new int[]{p};
            for (int i = 0; i < fCount; i++) {
                skipMember(cb, pf);
            }
            int fieldEnd = pf[0];
            int mCount = u2(cb, fieldEnd);
            int mp = fieldEnd + 2;

            List<byte[]> newMethods = new ArrayList<byte[]>();
            int woven = 0;
            int skipped = 0;
            for (int i = 0; i < mCount; i++) {
                int mStart = mp;
                int access = u2(cb, mp);
                int nameIdx = u2(cb, mp + 2);
                int descIdx = u2(cb, mp + 4);
                int attrCount = u2(cb, mp + 6);
                int ap = mp + 8;
                String mName = (nameIdx > 0 && nameIdx < cpCount) ? utf8[nameIdx] : null;
                byte[] newCode = null;
                for (int a = 0; a < attrCount; a++) {
                    int anIdx = u2(cb, ap);
                    long anLen = u4(cb, ap + 2);
                    int body = ap + 6;
                    String an = (anIdx > 0 && anIdx < cpCount) ? utf8[anIdx] : null;
                    if ("Code".equals(an)) {
                        boolean want = (onlyMethods == null || onlyMethods.isEmpty() || onlyMethods.contains(mName));
                        if (want) {
                            newCode = weaveCode(cb, body, (int) anLen, idxId, idxMref, id, mName, report);
                            if (newCode != null) {
                                woven++;
                            } else {
                                skipped++;
                            }
                        }
                    }
                    ap = (int) (body + anLen);
                }
                int mEnd = ap;
                if (newCode != null) {
                    // 重建这个方法：access/name/desc + 属性（Code 替换为新体）
                    List<byte[]> chunks = new ArrayList<byte[]>();
                    chunks.add(slice(cb, mStart, 6));
                    chunks.add(u2b(attrCount));
                    int ap2 = mStart + 8;
                    for (int a = 0; a < attrCount; a++) {
                        int anIdx = u2(cb, ap2);
                        long anLen = u4(cb, ap2 + 2);
                        int body = ap2 + 6;
                        String an = (anIdx > 0 && anIdx < cpCount) ? utf8[anIdx] : null;
                        if ("Code".equals(an)) {
                            chunks.add(u2b(anIdx));
                            chunks.add(u4b(newCode.length));
                            chunks.add(newCode);
                        } else {
                            chunks.add(slice(cb, ap2, (int) (anLen + 6)));
                        }
                        ap2 = (int) (body + anLen);
                    }
                    newMethods.add(join(chunks));
                } else {
                    newMethods.add(slice(cb, mStart, mEnd - mStart));
                }
                mp = mEnd;
            }
            if (woven == 0) {
                if (report != null) {
                    report.add("未插桩（跳过 " + skipped + " 个方法）");
                }
                return null;
            }
            int classAttrsStart = mp;
            // ---- 拼装 ----
            List<byte[]> parts = new ArrayList<byte[]>();
            parts.add(slice(cb, 0, 8));
            parts.add(u2b(newCpCount));
            parts.add(slice(cb, 10, cpEnd - 10));
            for (int i = 0; i < added.size(); i++) {
                parts.add(added.get(i));
            }
            parts.add(slice(cb, cpEnd, fieldEnd - cpEnd)); // access..fields
            parts.add(u2b(mCount));
            for (int i = 0; i < newMethods.size(); i++) {
                parts.add(newMethods.get(i));
            }
            parts.add(slice(cb, classAttrsStart, cb.length - classAttrsStart));
            byte[] out = join(parts);
            if (report != null) {
                report.add("插桩 " + woven + " 个方法，跳过 " + skipped);
            }
            return out;
        } catch (Throwable t) {
            if (report != null) {
                report.add("插桩异常：" + t);
            }
            return null;
        }
    }
/** 处理一个 Code 属性体：找回边、插探针、修偏移。 */
    private static byte[] weaveCode(byte[] cb, int body, int len, int idxId, int idxMref,
                                    String id, String mName, List<String> report) {
        int maxStack = u2(cb, body);
        int maxLocals = u2(cb, body + 2);
        long codeLenL = u4(cb, body + 4);
        int codeLen = (int) codeLenL;
        int codeStart = body + 8;
        // 跳过清单：switch（对齐填充要重算）/ jsr / ret / wide
        for (int i = 0; i < codeLen; i++) {
            int op = cb[codeStart + i] & 0xFF;
            if (op == 0xAA || op == 0xAB || op == 0xA8 || op == 0xC9 || op == 0xC4) {
                return null;
            }
        }
        int[] ins = backEdges(cb, codeStart, codeLen);
        if (ins == null || ins.length == 0) {
            return null;
        }
        int K = 6; // LDC_w(3) + INVOKESTATIC(3) —— probe 返回 void，**不能加 POP**（栈会下溢）
        // ---- 第一遍：旧偏移 → 新偏移 全映射（指令内每个字节都映射到该指令的“探针起点”）----
        int[] map = new int[codeLen + 1];
        int ni = 0;
        int oi = 0;
        int insIdx = 0;
        while (oi < codeLen) {
            int preIns = ni;
            while (insIdx < ins.length && ins[insIdx] == oi) {
                ni += K;
                insIdx++;
            }
            int ilen = insnLen(cb, codeStart + oi);
            for (int k = 0; k < ilen && oi + k <= codeLen; k++) {
                map[oi + k] = preIns;
            }
            ni += ilen;
            oi += ilen;
        }
        map[codeLen] = ni;
        // ---- 第二遍：重建 code（探针 + 指令；分支相对偏移按新布局重算）----
        byte[] newCode = new byte[ni];
        int w = 0;
        oi = 0;
        insIdx = 0;
        while (oi < codeLen) {
            int probeLen = 0;
            while (insIdx < ins.length && ins[insIdx] == oi) {
                newCode[w++] = (byte) 0x13; // LDC_w
                newCode[w++] = (byte) ((idxId >> 8) & 0xFF);
                newCode[w++] = (byte) (idxId & 0xFF);
                newCode[w++] = (byte) 0xB8; // INVOKESTATIC（probe 返回 void ⇒ 不需要再 POP）
                newCode[w++] = (byte) ((idxMref >> 8) & 0xFF);
                newCode[w++] = (byte) (idxMref & 0xFF);
                insIdx++;
            }
            int op = cb[codeStart + oi] & 0xFF;
            int ilen = insnLen(cb, codeStart + oi);
            if (isBranch(op)) {
                int tgt = oi + s16(cb, codeStart + oi + 1);
                int newSrc = w;
                int newTgt = (tgt < 0 || tgt > codeLen) ? 0 : map[tgt];
                int delta = newTgt - newSrc;
                byte[] insn = slice(cb, codeStart + oi, ilen);
                insn[1] = (byte) ((delta >> 8) & 0xFF);
                insn[2] = (byte) (delta & 0xFF);
                System.arraycopy(insn, 0, newCode, w, ilen);
                w += ilen;
            } else {
                System.arraycopy(cb, codeStart + oi, newCode, w, ilen);
                w += ilen;
            }
            oi += ilen;
        }
        // ---- 异常表 ----
        int ep = codeStart + codeLen;
        int excCount = u2(cb, ep);
        int ep2 = ep + 2 + excCount * 8;
        byte[] newExc = slice(cb, ep, 2 + excCount * 8);
        for (int i = 0; i < excCount; i++) {
            for (int k = 0; k < 3; k++) {
                int at = 2 + i * 8 + k * 2;
                int old = u2(newExc, at);
                int nv = (old < 0 || old > codeLen) ? 0 : map[old];
                newExc[at] = (byte) ((nv >> 8) & 0xFF);
                newExc[at + 1] = (byte) (nv & 0xFF);
            }
        }
        int attrsStart = ep2;
        int attrCount = u2(cb, attrsStart);
        int ap = attrsStart + 2;
        List<byte[]> attrs = new ArrayList<byte[]>();
        for (int a = 0; a < attrCount; a++) {
            int anIdx = u2(cb, ap);
            long anLen = u4(cb, ap + 2);
            int ab = ap + 6;
            String an = utf8Of(cb, anIdx);
            byte[] body2 = slice(cb, ab, (int) anLen);
            if ("LineNumberTable".equals(an) || "LocalVariableTable".equals(an)
                    || "LocalVariableTypeTable".equals(an)) {
                body2 = fixPcTable(body2, an, map, codeLen);
            } else if ("StackMapTable".equals(an)) {
                body2 = fixStackMap(body2, map, codeLen);
                if (body2 == null) {
                    return null; // 帧偏移会溢出编码范围 ⇒ 整个方法放过（宁漏勿错）
                }
            } else if (an != null && an.contains("TypeAnnotations")) {
                return null; // 偏移不明 ⇒ 整方法放过
            }
            List<byte[]> ch = new ArrayList<byte[]>();
            ch.add(u2b(anIdx));
            ch.add(u4b(body2.length));
            ch.add(body2);
            attrs.add(join(ch));
            ap = (int) (ab + anLen);
        }
        List<byte[]> out = new ArrayList<byte[]>();
        // 【CR88h · H2】探针 = LDC_w(压 1 个 String) + INVOKESTATIC(void)：净栈差 0，但**峰值 +1**。
        // 原实现把 max_stack 原样写回 ⇒ 插桩点恰好处于 maxStack 深度时校验期
        // "Operand stack overflow" → VerifyError，redefineClasses 整类被拒。
        out.add(u2b(Math.min(65535, maxStack + 1)));
        out.add(u2b(maxLocals));
        out.add(u4b(newCode.length));
        out.add(newCode);
        out.add(newExc);
        out.add(u2b(attrCount));
        for (int i = 0; i < attrs.size(); i++) {
            out.add(attrs.get(i));
        }
        return join(out);
    }

    /**
     * 【修413 应用入口】给指定类装上回边探针（redefineClasses）。
     *
     * <p>安全闸（与容器壳/指针还原同族纪律）：
     * <ol>
     *   <li>只处理**第三方类**（跳过 net.minecraft / net.minecraftforge / cpw.mods / com.mojang /
     *       com.terminalbane — 我方自己的类不插桩，免与"体级 diff 自愈"打架）；</li>
     *   <li>失败/无需插桩（无回边或命中跳过清单）⇒ 原样返回 false，不动类；</li>
     *   <li>不做任何"自动武装"：必须由策略层显式调用（默认没有任何类被插桩）。</li>
     * </ol>
     *
     * @return true = 已成功改写该类
     */
    public static boolean attachProbe(Instrumentation inst, Class<?> target, String id) {
        if (inst == null || target == null) {
            return false;
        }
        if (id == null || id.length() == 0) {
            id = target.getName(); // 默认 id = 类名 ⇒ HOT 台账可直接被 mod 侧当类名用（修414 闭环约定）
        }
        String name = target.getName();
        // 【车45AH · 修519】护栏：①总开关（默认关）②黑名单（VerifyError 过的类永不再试）
        if (!ENABLED) {
            SKIPPED_OFF.incrementAndGet();
            return false;
        }
        if (BLACKLIST.contains(name)) {
            SKIPPED_BLACK.incrementAndGet();
            return false;
        }
        if (name.startsWith("net.minecraft") || name.startsWith("net.minecraftforge")
                || name.startsWith("cpw.mods") || name.startsWith("com.mojang")
                || name.startsWith("com.terminalbane") || target.isArray()
                || target.isInterface()) {
            return false;
        }
        try {
            String slash = name.replace('.', '/') + ".class";
            byte[] bytes = null;
            ClassLoader cl = target.getClassLoader();
            if (cl != null) {
                java.io.InputStream in = cl.getResourceAsStream(slash);
                if (in != null) {
                    try {
                        byte[] buf = new byte[1 << 20];
                        int n = 0;
                        int r;
                        while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) {
                            n += r;
                        }
                        bytes = java.util.Arrays.copyOf(buf, n);
                    } finally {
                        in.close();
                    }
                }
            }
            if (bytes == null) {
                return false;
            }
            byte[] woven = weaveProbe(bytes, id, null, null);
            if (woven == null) {
                return false;
            }
            // 【车45AH · 修519】护栏：全局互斥 ＋ 最小间隔 2s（JVMTI 重定义串发/并发是致命点）
            synchronized (REDEFINE_LOCK) {
                long nowMs = TrustedClock.monoMillis();
                if (nowMs - lastRedefineMs < MIN_REDEFINE_GAP_MS) {
                    SKIPPED_THROTTLE.incrementAndGet();
                    return false;
                }
                lastRedefineMs = nowMs;
                inst.redefineClasses(new java.lang.instrument.ClassDefinition(target, woven));
            }
            WOVEN.add(name); // 【修419】登记 ⇒ 我方体级 diff / 自愈线据此跳过（否则会把探针当注入顶掉）
            noteWovenToLedger(name); // 【修420】落盘 ⇒ mod 侧封印护栏可做"确实插桩过"双校验
            AgentLog.warn("[修413 回边探针] 已为 " + name + " 装上探针（id=" + id + "）");
            return true;
        } catch (Throwable t) {
            // 【车45AH · 修519】护栏：验证类失败 ⇒ 进黑名单，永不再试（45AG 崩前连刷 4 次 VerifyError）
            if (t instanceof VerifyError || t instanceof ClassFormatError
                    || t instanceof UnsupportedOperationException
                    || t instanceof NoClassDefFoundError) {
                BLACKLIST.add(name);
                AgentLog.warn("[修413 回边探针] 插桩失败→黑名单 " + name + "：" + t);
            } else {
                AgentLog.warn("[修413 回边探针] 插桩失败 " + name + "：" + t);
            }
            return false;
        }
    }

    /** 收集疑似回边（跳到更早地址的 16 位分支；仅处理标准跳转）。 */
    private static int[] backEdges(byte[] cb, int codeStart, int codeLen) {
        List<Integer> hits = new ArrayList<Integer>();
        int i = 0;
        while (i < codeLen) {
            int op = cb[codeStart + i] & 0xFF;
            int ilen = insnLen(cb, codeStart + i);
            if (isBranch(op)) {
                int tgt = i + s16(cb, codeStart + i + 1);
                if (tgt < i && tgt >= 0 && tgt <= codeLen) {
                    hits.add(Integer.valueOf(i));
                }
            }
            i += ilen;
        }
        int[] out = new int[hits.size()];
        for (int k = 0; k < out.length; k++) {
            out[k] = hits.get(k).intValue();
        }
        return out;
    }



    /** 修正含 pc 的表（LineNumberTable / LocalVariableTable / LocalVariableTypeTable）。 */
    private static byte[] fixPcTable(byte[] body, String name, int[] map, int codeLen) {
        try {
            int n = u2(body, 0);
            int stride = (name != null && name.startsWith("LineNumberTable")) ? 4 : 10;
            byte[] out = body.clone();
            for (int i = 0; i < n; i++) {
                int at = 2 + i * stride;
                if (at + 2 > out.length) {
                    break;
                }
                int old = u2(out, at);
                int nv = (old < 0 || old > codeLen) ? 0 : map[old];
                out[at] = (byte) ((nv >> 8) & 0xFF);
                out[at + 1] = (byte) (nv & 0xFF);
            }
            return out;
        } catch (Throwable t) {
            return body;
        }
    }

    /**
     * StackMapTable：逐帧把 offset_delta 按新布局重算（首帧是绝对量，其余是相对前帧）。
     *
     * <p>做法：先在**原始字节**上完整解析出每帧的「旧绝对偏移 / delta 字段位置 / 编码形式」，
     * 再统一算新值写入副本；若某帧的新 delta 超出其编码范围 ⇒ 返回 null（调用方放过整个方法）。
     */
    private static byte[] fixStackMap(byte[] body, int[] map, int codeLen) {
        try {
            int n = u2(body, 0);
            if (n <= 0) {
                return body;
            }
            // ---- 第一遍：解析原始 ----
            int[] deltaPos = new int[n];
            int[] kind = new int[n];      // 0: 1字节(0..63) 1: 2字节 2: 1字节(+64)
            int[] oldAbsArr = new int[n];
            int[] itemsBefore = new int[n]; // 该帧“之后”要跳过的 vti 数量
            int p = 2;
            int abs = 0;
            for (int f = 0; f < n; f++) {
                int t = body[p] & 0xFF;
                int delta;
                int items = 0;
                if (t < 64) {
                    kind[f] = 0;
                    deltaPos[f] = p;
                    delta = t;
                    p += 1;
                } else if (t < 128) {
                    kind[f] = 2;
                    deltaPos[f] = p;
                    delta = t - 64;
                    items = 1;
                    p += 1;
                } else if (t == 247) {
                    kind[f] = 1;
                    deltaPos[f] = p + 1;
                    delta = u2(body, p + 1);
                    items = 1;
                    p += 3;
                } else if (t >= 248 && t <= 251) {
                    kind[f] = 1;
                    deltaPos[f] = p + 1;
                    delta = u2(body, p + 1);
                    p += 3;
                } else if (t >= 252 && t <= 254) {
                    kind[f] = 1;
                    deltaPos[f] = p + 1;
                    delta = u2(body, p + 1);
                    items = t - 251;
                    p += 3;
                } else if (t == 255) {
                    kind[f] = 1;
                    deltaPos[f] = p + 1;
                    delta = u2(body, p + 1);
                    int nl = u2(body, p + 3);
                    p += 5;
                    p = skipVti(body, p, nl);
                    int ns = u2(body, p);
                    p += 2;
                    p = skipVti(body, p, ns);
                } else {
                    return null;
                }
                abs = (f == 0) ? delta : (abs + delta + 1);
                oldAbsArr[f] = abs;
                itemsBefore[f] = items;
                p = skipVti(body, p, items);
            }
            // ---- 第二遍：按新布局算新 delta，写入副本 ----
            byte[] out = body.clone();
            int prevNew = -1;
            int p2 = 2;
            for (int f = 0; f < n; f++) {
                int oldAbs = oldAbsArr[f];
                int newAbs = (oldAbs < 0 || oldAbs > codeLen) ? 0 : map[oldAbs];
                int newDelta = (f == 0) ? newAbs : (newAbs - prevNew - 1);
                prevNew = newAbs;
                if (newDelta < 0) {
                    return null;
                }
                if (kind[f] == 0) {
                    if (newDelta > 63) {
                        return null; // 会需要换更长编码 ⇒ 放过
                    }
                    out[deltaPos[f]] = (byte) newDelta;
                } else if (kind[f] == 2) {
                    if (newDelta > 63) {
                        return null;
                    }
                    out[deltaPos[f]] = (byte) (newDelta + 64);
                } else {
                    if (newDelta > 0xFFFF) {
                        return null;
                    }
                    out[deltaPos[f]] = (byte) ((newDelta >> 8) & 0xFF);
                    out[deltaPos[f] + 1] = (byte) (newDelta & 0xFF);
                }
                // 跳过该帧结构（含 uninitialized 的 offset 映射）
                p2 = fixOrSkipVti(out, p2, itemsBefore[f], map, codeLen);
                if (p2 < 0) {
                    return null;
                }
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }


    private static int skipVti(byte[] b, int p, int n) {
        for (int i = 0; i < n; i++) {
            int tag = b[p] & 0xFF;
            p++;
            if (tag == 7 || tag == 8) {
                p += 2; // cpool index / offset
            }
        }
        return p;
    }

    /** 逐个体位映射 uninitialized 的 offset；返回新位置，-1 = 放弃。 */
    private static int fixOrSkipVti(byte[] b, int p, int n, int[] map, int codeLen) {
        for (int i = 0; i < n; i++) {
            int tag = b[p] & 0xFF;
            p++;
            if (tag == 8) {
                int old = u2(b, p);
                int nv = (old < 0 || old > codeLen) ? 0 : map[old];
                b[p] = (byte) ((nv >> 8) & 0xFF);
                b[p + 1] = (byte) (nv & 0xFF);
                p += 2;
            } else if (tag == 7) {
                p += 2;
            }
        }
        return p;
    }

    // ---------------------------------------------------------------- 工具

    private static int insnLen(byte[] cb, int at) {
        int op = cb[at] & 0xFF;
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
            case 0xC5:
                return 4;
            case 0xB9:
            case 0xBA:
            case 0xC8:
            case 0xC9:
                return 5;
            case 0xC4:
                return 6;
            case 0xAA:
            case 0xAB:
                return -1; // 调用方已排除
            default:
                return 1;
        }
    }

    private static boolean isBranch(int op) {
        // ifeq..if_acmpne(0x99..0xA6) + goto(0xA7) + ifnull/ifnonnull(0xC6/0xC7)
        return (op >= 0x99 && op <= 0xA7) || op == 0xC6 || op == 0xC7;
    }

    private static String utf8Of(byte[] cb, int idx) {
        try {
            String[] t = new String[1];
            int cpCount = u2(cb, 8);
            String[] all = new String[cpCount];
            collectUtf8(cb, 10, cpCount, all);
            return (idx > 0 && idx < cpCount) ? all[idx] : null;
        } catch (Throwable e) {
            return null;
        }
    }

    private static void collectUtf8(byte[] cb, int p, int cpCount, String[] out) {
        for (int i = 1; i < cpCount && p < cb.length; i++) {
            int tag = cb[p] & 0xFF;
            p++;
            switch (tag) {
                case 1:
                    int len = u2(cb, p);
                    p += 2;
                    out[i] = new String(cb, p, len, java.nio.charset.StandardCharsets.UTF_8);
                    p += len;
                    break;
                case 7:
                case 8:
                case 16:
                case 19:
                case 20:
                    p += 2;
                    break;
                case 15:
                    p += 3;
                    break;
                case 3:
                case 4:
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    p += 4;
                    break;
                case 5:
                case 6:
                    p += 8;
                    i++;
                    break;
                default:
                    return;
            }
        }
    }

    private static int cpEnd(byte[] cb, int p, int cpCount) {
        for (int i = 1; i < cpCount && p < cb.length; i++) {
            int tag = cb[p] & 0xFF;
            p++;
            switch (tag) {
                case 1:
                    p += 2 + u2(cb, p);
                    break;
                case 7:
                case 8:
                case 16:
                case 19:
                case 20:
                    p += 2;
                    break;
                case 15:
                    p += 3;
                    break;
                case 3:
                case 4:
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    p += 4;
                    break;
                case 5:
                case 6:
                    p += 8;
                    i++;
                    break;
                default:
                    return -1;
            }
        }
        return p;
    }

    private static void skipMember(byte[] cb, int[] p) {
        p[0] += 2; // access
        p[0] += 2; // name
        p[0] += 2; // desc
        int attrCount = u2(cb, p[0]);
        p[0] += 2;
        for (int a = 0; a < attrCount; a++) {
            long len = u4(cb, p[0] + 2);
            p[0] = (int) (p[0] + 6 + len);
        }
    }

    private static byte[] utf8Entry(String s) {
        byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        List<byte[]> l = new ArrayList<byte[]>();
        l.add(new byte[]{1});
        l.add(u2b(b.length));
        l.add(b);
        return join(l);
    }

    /** CONSTANT_String（tag 8）——ldc/ldc_w 只能引它，不能直接引 Utf8。 */
    private static byte[] stringEntry(int utf8Idx) {
        List<byte[]> l = new ArrayList<byte[]>();
        l.add(new byte[]{8});
        l.add(u2b(utf8Idx));
        return join(l);
    }

    private static byte[] classEntry(int nameIdx) {
        List<byte[]> l = new ArrayList<byte[]>();
        l.add(new byte[]{7});
        l.add(u2b(nameIdx));
        return join(l);
    }

    private static byte[] natEntry(int n, int d) {
        List<byte[]> l = new ArrayList<byte[]>();
        l.add(new byte[]{12});
        l.add(u2b(n));
        l.add(u2b(d));
        return join(l);
    }

    private static byte[] mrefEntry(int c, int nat) {
        List<byte[]> l = new ArrayList<byte[]>();
        l.add(new byte[]{10});
        l.add(u2b(c));
        l.add(u2b(nat));
        return join(l);
    }

    static byte[] slice(byte[] b, int off, int len) {
        byte[] out = new byte[len];
        System.arraycopy(b, off, out, 0, len);
        return out;
    }

    static byte[] join(List<byte[]> parts) {
        int n = 0;
        for (int i = 0; i < parts.size(); i++) {
            n += parts.get(i).length;
        }
        byte[] out = new byte[n];
        int p = 0;
        for (int i = 0; i < parts.size(); i++) {
            byte[] b = parts.get(i);
            System.arraycopy(b, 0, out, p, b.length);
            p += b.length;
        }
        return out;
    }

    static byte[] u2b(int v) {
        return new byte[]{(byte) ((v >> 8) & 0xFF), (byte) (v & 0xFF)};
    }

    static byte[] u4b(int v) {
        return new byte[]{(byte) ((v >> 24) & 0xFF), (byte) ((v >> 16) & 0xFF),
                (byte) ((v >> 8) & 0xFF), (byte) (v & 0xFF)};
    }

    static int u1(byte[] b, int p) {
        return b[p] & 0xFF;
    }

    static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    static long u4(byte[] b, int p) {
        return ((long) (b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16)
                | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    static int s16(byte[] b, int p) {
        return (short) (((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF));
    }

    /**
     * 【修1101 · 审查 P1-3】回边探针状态行（自检/日志用）。
     *
     * <p>默认关不是"忘了开"，而是 45AG 局 JVMTI redefine 致命崩后的主动取舍；
     * 状态行让"未启用"变成可见事实，而不是日志里的沉默。
     */
    public static String status() {
        return "回边探针=" + (ENABLED ? "已启用" : "未启用（默认关：JVMTI redefine 致命崩史，-Dtb.loopProbe=1 可开）")
                + "｜已插桩=" + WOVEN.size() + "/" + WOVEN_LOGGED.size()
                + "｜黑名单=" + BLACKLIST.size()
                + "｜跳过(关/黑/节流)=" + SKIPPED_OFF.get() + "/" + SKIPPED_BLACK.get() + "/" + SKIPPED_THROTTLE.get();
    }
}