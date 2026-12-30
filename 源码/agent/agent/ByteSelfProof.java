package com.terminalbane.agent;

import java.io.File;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.CRC32;

/**
 * 【修395 · 红队第十三轮 W45＋W46】「字节自证」哨兵 —— 治「运行期 defineClass 自举 / UFS 注入」。
 *
 * <p><b>要治的对手（entityeraser_re v1.1.0 实证）</b>：
 * <ul>
 *   <li>它的主类反射读<b>自己包内</b>的 {@code HiddenEntityEraserReMod.class}，用
 *       {@code MethodHandles.Lookup#defineClass(..., NESTMATE|STRONG)} 在**运行期定义真主体**
 *       ⇒ jar 静态分析只见壳；</li>
 *   <li>它自实现 {@code UnionFileSystemProvider}（{@code EntityEraserUFSP}）把**运行期生成的字节**
 *       推进 ModLauncher 的 union FS，让对方从虚拟 FS 加载。</li>
 * </ul>
 *
 * <p><b>为什么现有判据拦不住（本轮审计结论）</b>：{@code ClassOrigin} 只读
 * {@code ProtectionDomain.getCodeSource()} —— 而 JDK 规定 {@code Lookup#defineClass} 定义的类
 * **继承 lookup 类的 ProtectionDomain** ⇒ 它的 codeSource 看起来就是「它自己的 jar」，
 * 于是被判成“正经 mod”。⇒ **来源/身份判据在 defineClass + UFS 面前整片失效**。
 *
 * <p><b>本类刀法（W45：字节自证）</b>：不看它“来自哪里”，只问一句
 * ——**「这个名字的字节，能不能从它自己的 jar 里读出来，且与运行期一致？」**
 * <ol>
 *   <li><b>双源取基线</b>：① {@code loader.getResourceAsStream("/pkg/Cls.class")}（ModLauncher 的
 *       TransformingClassLoader 返回**未转换**的 jar 字节）；② 直接从 codeSource 的 jar 文件用
 *       {@code ZipFile} 读同名 entry（**绕开**任何资源层接管）⇒ 两源比对才算“可信基线”；</li>
 *   <li><b>三判</b>：A 两源都读不到（但类却在运行期存在）⇒ 判「运行期定义（自举类）」；
 *       B 两源互相不一致 ⇒ 判「基线被污染/资源层被接管」；C 与运行期字节不一致 ⇒ 判「字节被改」；</li>
 *   <li><b>W46 来源标注（降权）</b>：输出里同时标出 codeSource 形态（{@code union:}/{@code !/} = UFS、
 *       普通 jar、null），但**明确标注「仅供降噪/排序，不作定罪依据」**。</li>
 * </ol>
 *
 * <p><b>安全</b>：本类**只在扫描线程里跑**（每 60 秒、每轮最多 N 个新类），
 * **绝不在 {@code transform()} 内做 IO**（铁律①：transform 内禁止触发类加载/重活）。
 */
public final class ByteSelfProof {

    private static final Set<String> DONE = new HashSet<String>();
    private static final AtomicLong RUNTIME_DEFINED = new AtomicLong();
    private static final AtomicLong BYTES_CHANGED = new AtomicLong();
    private static final AtomicLong BASE_POLLUTED = new AtomicLong();
    private static final AtomicLong CHECKED = new AtomicLong();
    private static volatile String lastNote = "";

    /** 【修397-W51】运行期字节真自证的 Instrumentation 引用（由 TBAgent premain 注入）。
     *  【20261224】用 AtomicReference 承载：回响物语会按静态字段声明类型 Instrumentation 扫描并替换成吞没代理。 */
    private static final java.util.concurrent.atomic.AtomicReference<java.lang.instrument.Instrumentation> INST_REF =
            new java.util.concurrent.atomic.AtomicReference<java.lang.instrument.Instrumentation>();
    /** 【修397-W51】每轮允许做“retransform 取运行期字节”的预算（重活，必须限量）。 */
    private static final AtomicLong RUNTIME_BUDGET = new AtomicLong();
    /** 【修397-W51】做过“运行期真字节自证”的次数（成绩单用）。 */
    private static final AtomicLong RUNTIME_PROVED = new AtomicLong();

    private ByteSelfProof() {
    }

    /** 【修397-W51】注入 Instrumentation（只调一次）。 */
    public static void setInstrumentation(java.lang.instrument.Instrumentation inst) {
        INST_REF.set(inst);
    }

    /**
     * 【修397-W51】取**运行期真实字节**：挂一个只抓字节、返回 null 的捕获 transformer + retransform。
     *
     * <p>为什么必须这样做：W45 原来的“运行期字节”其实取自 {@code getResourceAsStream}，
     * 与 jar 基线**同源** ⇒ 只能证明“资源层没被单独接管”，证明不了“字节还是不是原装”
     * （红队第十四轮审计出的「双源同源＝半自证」缺口）。retransform 拿到的是
     * **经过所有 transformer 之后的真实字节**，才配当“自证”的另一端。
     *
     * <p>安全：只抓字节、永远返回 null；失败全部吞掉；每轮限量（见 {@link #RUNTIME_BUDGET}）。
     */
    private static byte[] runtimeBytes(Class<?> c) {
        try {
            final java.lang.instrument.Instrumentation inst = INST_REF.get();
            if (inst == null || c == null) {
                LAST_RT_REASON = (c == null ? "class=null" : "Instrumentation=null（未以 -javaagent 装入？）");
                return null;
            }
            final String slash = c.getName().replace('.', '/');
            final byte[][] got = new byte[1][];
            java.lang.instrument.ClassFileTransformer cap =
                    TransformerProxy.wrap(new Grabber(slash, got)); // 【修417】走代理（本类不再实现该接口）
            // 【修638】统一闸门：父类解析不到的类绝不能 retransform（否则 Forge 重建事件 handler 时
            //   抛 Could not find parent，那一次转换作废）。CR87c 的过滤原来只在 RetrofitExec 一条路上。
            if (!LoadedIndex.retransformAllowed(c)) {
                AgentLog.count("retransformBlocked:byteSelfProof");
                LAST_RT_REASON = "被 LoadedIndex.retransformAllowed 拦下（" + c.getName() + "）";
                return null;
            }
            boolean added = false;
            try {
                inst.addTransformer(cap, true);
                added = true;
                inst.retransformClasses(c);
            } finally {
                if (added) {
                    try {
                        inst.removeTransformer(cap);
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (got[0] == null) {
                LAST_RT_REASON = "retransform 成功但抓不到字节（" + c.getName() + "，变压器可能没被回调）";
            } else {
                LAST_RT_REASON = "ok:" + c.getName();
            }
            return got[0];
        } catch (Throwable t) {
            LAST_RT_REASON = "retransform 抛异常：" + t + "（" + (c == null ? "class=null" : c.getName()) + "）";
            return null;
        }
    }

    /**
     * 【修417】"只抓字节"的委托（故意不实现 {@code ClassFileTransformer}）⇒ 由 {@link TransformerProxy} 包装。
     */
    static final class Grabber {
        private final String slash;
        private final byte[][] sink;

        Grabber(String slash, byte[][] sink) {
            this.slash = slash;
            this.sink = sink;
        }

        public byte[] transform(ClassLoader loader, String cn, Class<?> cbr,
                                java.security.ProtectionDomain pd, byte[] buf) {
            try {
                if (slash.equals(cn) && buf != null) {
                    sink[0] = buf;
                }
            } catch (Throwable ignored) {
            }
            return null; // 抓字节，不改
        }
    }

    private static long crc(byte[] b) {
        try {
            CRC32 c = new CRC32();
            c.update(b);
            return (b.length << 32) ^ c.getValue();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static byte[] readFully(InputStream in) {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 源①：资源流（未转换 jar 字节）。 */
    private static byte[] fromResource(ClassLoader loader, String slashName) {
        try {
            InputStream in = (loader == null
                    ? ByteSelfProof.class.getClassLoader()
                    : loader).getResourceAsStream(slashName + ".class");
            return in == null ? null : readFully(in);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 源②：直接从 codeSource 的 jar 里读（绕开资源层）。 */
    private static byte[] fromJar(java.security.ProtectionDomain pd, String slashName) {
        try {
            if (pd == null || pd.getCodeSource() == null || pd.getCodeSource().getLocation() == null) {
                return null;
            }
            File f = new File(pd.getCodeSource().getLocation().toURI());
            if (!f.isFile()) {
                return null;
            }
            ZipFile zf = new ZipFile(f);
            try {
                ZipEntry e = zf.getEntry(slashName + ".class");
                if (e == null) {
                    return null;
                }
                return readFully(zf.getInputStream(e));
            } finally {
                zf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 来源形态标注（W46：**仅供降权/排序**，不作定罪依据）。 */
    public static String originTag(java.security.ProtectionDomain pd) {
        try {
            if (pd == null || pd.getCodeSource() == null || pd.getCodeSource().getLocation() == null) {
                return "来源=无codeSource（⚠运行期定义/隐藏类常见）";
            }
            String s = pd.getCodeSource().getLocation().toString();
            String low = s.toLowerCase(java.util.Locale.ROOT);
            if (low.contains("union:") || low.contains("modlauncher") || low.contains("!/")) {
                return "来源=UFS/模块(仅参考)"; // 对手可自造条目 ⇒ 不作定罪依据
            }
            if (low.contains("/mods/")) {
                return "来源=mods目录(仅参考)";
            }
            return "来源=其它(仅参考)";
        } catch (Throwable t) {
            return "来源=?";
        }
    }

    /** 对一个已加载类做字节自证（返回理由；正常返 null）。 */
    /** 【修427】取「运行期真实字节」的公开入口（保活模块用：顶回字节靠它）。 */
    /**
     * 【修895】★"未定"必须带原因★
     * <p>17:24 那局 KeepAlive 打了 4 条「运行期字节读不到」却没有原因 ⇒ 无法判断是
     * Instrumentation 不可用、还是被 {@link LoadedIndex#retransformAllowed} 拦了、还是 retransform 抛异常。
     * <p>这里把最后一次失败原因记下来，日志里直接带出去。
     */
    private static volatile String LAST_RT_REASON = "未尝试";

    public static String lastRuntimeReason() {
        return LAST_RT_REASON;
    }

    /** 兜底源：从**该类自己的加载器**读资源字节（抓得到"jar/资源被换"，但抓不到纯内存改写）。 */
    public static byte[] resourceBytesOf(Class<?> c) {
        try {
            if (c == null) {
                return null;
            }
            return fromResource(c.getClassLoader(), c.getName().replace('.', '/'));
        } catch (Throwable t) {
            return null;
        }
    }

    public static byte[] runtimeBytesOf(Class<?> c) {
        return runtimeBytes(c);
    }

    public static String check(Class<?> c) {
        try {
            if (c == null || c.isArray() || c.isPrimitive()) {
                return null;
            }
            String dot = c.getName();
            if (dot.startsWith("net.minecraft.") || dot.startsWith("net.minecraftforge.")
                    || dot.startsWith("cpw.mods.") || dot.startsWith("com.terminalbane.")
                    || dot.startsWith("java.") || dot.startsWith("javax.")
                    || dot.startsWith("jdk.") || dot.startsWith("sun.")) {
                return null; // 只管第三方
            }
            String slash = dot.replace('.', '/');
            synchronized (DONE) {
                if (!DONE.add(slash)) {
                    return null; // 每类只判一次
                }
            }
            CHECKED.incrementAndGet();
            ClassLoader loader = c.getClassLoader();
            java.security.ProtectionDomain pd = c.getProtectionDomain();
            byte[] a = fromResource(loader, slash);
            byte[] b = fromJar(pd, slash);
            if (a == null && b == null) {
                long n = RUNTIME_DEFINED.incrementAndGet();
                lastNote = dot;
                AgentLog.infoOnce("bsp-runtime:" + slash,
                        "[修395-W45 字节自证] " + dot + " ⇒ **jar 内查无同名 class**（" + originTag(pd)
                                + "）⇒ 判「运行期定义（defineClass 自举/隐藏真身）」（第 " + n + " 个）");
                return "运行期定义";
            }
            if (a != null && b != null && crc(a) != crc(b)) {
                long n = BASE_POLLUTED.incrementAndGet();
                lastNote = dot;
                AgentLog.infoOnce("bsp-polluted:" + slash,
                        "[修395-W45 字节自证] " + dot + " ⇒ **资源流与 jar 直读不一致**（" + originTag(pd)
                                + "）⇒ 判「基线被污染 / 资源层被接管」（第 " + n + " 个）");
                return "基线被污染";
            }
            byte[] base = (a != null ? a : b);
            // 【修397-W51】运行期**真**字节（捕获 transformer + retransform）——不再用与 jar 同源的资源流！
            //   ① 我方主动改写过的第三方类 ⇒ 与 jar 不同是预期，直接跳过；
            //   ② 重活限量：每轮预算由 sweep() 设定（默认 3 次 retransform）。
            byte[] cur = null;
            try {
                if (SelfLedger.isSelfModified(slash)) {
                    AgentLog.detail("bsp-selfmod:" + slash,
                            "[修397-W51 运行期自证] " + dot + " 是我方改写过的类 ⇒ 跳过（与 jar 不同属预期）");
                    return null;
                }
                if (RUNTIME_BUDGET.get() > 0L) {
                    RUNTIME_BUDGET.decrementAndGet();
                    cur = runtimeBytes(c);
                    if (cur != null) {
                        RUNTIME_PROVED.incrementAndGet();
                    }
                }
            } catch (Throwable ignored) {
            }
            if (cur != null && crc(cur) != crc(base)) {
                long n = BYTES_CHANGED.incrementAndGet();
                lastNote = dot;
                AgentLog.infoOnce("bsp-changed:" + slash,
                        "[修395-W45 字节自证] " + dot + " ⇒ 运行期字节与 jar 基线**不一致**（" + originTag(pd)
                                + "）⇒ 判「字节被改」（第 " + n + " 个）");
                return "字节被改";
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 扫描一轮：对已加载的第三方类做字节自证（每轮上限）。 */
    public static void sweep(java.lang.instrument.Instrumentation inst, int maxPerRound) {
        try {
            if (inst == null) {
                return;
            }
            setInstrumentation(inst);
            // 【修397-W51】本轮 retransform 预算：最多 3 次（重活限量，与 SealVerify 同款纪律）
            // 【修400】★世界就绪前一律不做 retransform★：启动期 retransform 会让 Forge/ModLauncher
            //   的 transformer 在我们这个线程上下文里重建事件 handler ⇒ 污染 eventbus ⇒ 启动崩
            //   （与 InjectSweep 那条链同源）。未就绪时预算置 0。
            // 【修404】★默认关闭★：retransform 会触发全部 transformer（含 Forge/Mixin），实机上每次都很贵
            //   ⇒ 原来“每轮 3 次”在低端机上直接掉帧。仅当配置 env TB_W51_RUNTIME=1 时才启用。
            boolean wantRuntime = "1".equals(System.getenv("TB_W51_RUNTIME"))
                    || "1".equals(System.getProperty("tb.w51.runtime"));
            RUNTIME_BUDGET.set(wantRuntime && worldReady(inst) ? 3L : 0L);
            int n = 0;
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (c == null) {
                    continue;
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本没有真实 code source ⇒ 自证基线必错
                    continue;
                }
                try {
                    if (check(c) != null) {
                        n++;
                    }
                } catch (Throwable ignored) {
                }
                if (n >= Math.max(1, maxPerRound)) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修400】世界是否已就绪（只按名字匹配已加载类，不触发类加载）。 */
    private static boolean worldReady(java.lang.instrument.Instrumentation in) {
        try {
            for (Class<?> c : in.getAllLoadedClasses()) {
                if (c == null) {
                    continue;
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】
                    continue;
                }
                String n = c.getName();
                if ("net.minecraft.server.level.ServerLevel".equals(n)
                        || "net.minecraft.client.multiplayer.ClientLevel".equals(n)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 摘要行（进 agent 统计）。 */
    public static String summaryLine() {
        try {
            long chk = CHECKED.get();
            long rd = RUNTIME_DEFINED.get();
            long bc = BYTES_CHANGED.get();
            long bp = BASE_POLLUTED.get();
            if (chk == 0L) {
                return "字节自证=未扫";
            }
            if (rd == 0 && bc == 0 && bp == 0) {
                return "字节自证=正常（已核 " + chk + " 类）";
            }
            return "字节自证=运行期定义" + rd + "/被改" + bc + "/基线污染" + bp + "（已核 " + chk
                    + "，运行期真字节核 " + RUNTIME_PROVED.get() + "，最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "字节自证=?";
        }
    }

    /**
     * 【可离线测】双源基线比对：给「资源流字节 a」与「jar 直读字节 b」，返回判定理由（正常 null）。
     * <p>把三判逻辑抽出来，便于离线用真实 jar 字节 + 人为改一字节的副本直接验证。
     */
    public static String compare(byte[] a, byte[] b) {
        try {
            if (a == null && b == null) {
                return "运行期定义";
            }
            if (a != null && b != null && crc(a) != crc(b)) {
                return "基线被污染";
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    // ===================== 【修396】W45 扩展：我方**自身类**自证 =====================

    private static final Set<String> SELF_DONE = new HashSet<String>();
    private static final AtomicLong SELF_OK = new AtomicLong();
    private static final AtomicLong SELF_EXPECTED = new AtomicLong();
    private static final AtomicLong SELF_SUSPECT = new AtomicLong();
    private static final AtomicLong SELF_UNREADABLE = new AtomicLong();
    private static volatile String lastSelf = "";

    /**
     * 【修396】对我方类（{@code com.terminalbane.*}）做「jar 一致性自证」。
     *
     * <p>口径（与第三方判据同源，但**结论分级**）：
     * <ul>
     *   <li>双源都读到且一致 ⇒ 正常；</li>
     *   <li>两源不一致 ⇒ 若 {@link SelfLedger} 记过（我方主动改写）⇒「预期自我改写」（**不告警**）；
     *       否则 ⇒「⚠可疑（自我 jar 完整性受损）」；</li>
     *   <li>只有资源流可读（UFS/union 路径下 jar 直读不到）⇒ 记「基线条目不可直读」（仅信息，不告警）；</li>
     *   <li>两源都读不到而我方类却在运行期存在 ⇒ 记「⚠可疑（我方类竟是运行期定义）」
     *       —— 这是**最强信号**：我方类被 defineClass 掉包了。</li>
     * </ul>
     */
    /** 【修421】我方 agent 自己生成的事件宿主类计数（`__` 前缀，不进“可疑”）。 */
    public static final java.util.concurrent.atomic.AtomicLong SELF_GENERATED =
            new java.util.concurrent.atomic.AtomicLong();

    public static String checkSelf(Class<?> c) {
        try {
            if (c == null || c.isArray() || c.isPrimitive()) {
                return null;
            }
            String dot = c.getName();
            if (dot == null || !dot.startsWith("com.terminalbane.")) {
                return null; // 只管我方
            }
            // 【修421 · 误报治理】我方 agent 会**自己生成**一批"事件宿主类"（命名规约：简单名以 `__` 开头，
            //   形如 `com.terminalbane.core.__EntityPurge_onServerTick_ServerTickEvent`）——它们**本来就不在 jar 里**
            //   ⇒ 旧逻辑把这类 12 个全判成"⚠ 运行期定义掉包"（假信号，与修406 同族）。
            //   现在：凡简单名以 `__` 开头的我方类 ⇒ 视为**我方生成物**，单独计数、不告警。
            String simple = dot.substring(dot.lastIndexOf('.') + 1);
            if (simple.startsWith("__")) {
                SELF_GENERATED.incrementAndGet();
                return null;
            }
            // 【修424】Lambda / 合成类同样**本来就不在 jar 里**（实测 72 行假信号全是
            //   `com.terminalbane.client.BanePages$$Lambda$NNNN`）⇒ 视为我方生成物，只计数不告警。
            if (simple.indexOf("$$Lambda$") >= 0 || c.isSynthetic()) {
                SELF_GENERATED.incrementAndGet();
                return null;
            }
            String slash = dot.replace('.', '/');
            synchronized (SELF_DONE) {
                if (!SELF_DONE.add(slash)) {
                    return null;
                }
            }
            byte[] a = fromResource(c.getClassLoader(), slash);
            byte[] b = fromJar(c.getProtectionDomain(), slash);
            if (a == null && b == null) {
                SELF_SUSPECT.incrementAndGet();
                lastSelf = dot + "（运行期定义）";
                AgentLog.infoOnce("bsp-self-ghost:" + slash,
                        "[修396-W45 自身自证] ⚠ " + dot + " 在 jar 内**查无同名字节**却存在于运行期"
                                + " ⇒ 我方类被运行期定义掉包（最强信号；" + originTag(c.getProtectionDomain()) + "）");
                return "自身类运行期定义";
            }
            if (a != null && b != null && crc(a) != crc(b)) {
                if (SelfLedger.isSelfModified(slash)) {
                    SELF_EXPECTED.incrementAndGet();
                    lastSelf = dot + "（预期）";
                    AgentLog.detail("bsp-self-ok:" + slash,
                            "[修396-W45 自身自证] " + dot + " 与 jar 不一致，但台账记为**我方主动改写**"
                                    + "（原因：" + SelfLedger.reasonOf(slash) + "）⇒ 预期，不告警");
                    return null;
                }
                SELF_SUSPECT.incrementAndGet();
                lastSelf = dot + "（⚠可疑）";
                AgentLog.infoOnce("bsp-self-suspect:" + slash,
                        "[修396-W45 自身自证] ⚠ " + dot + " 运行期字节与 jar 基线不一致，且**不在我方改写台账**里"
                                + " ⇒ 疑我方自身被改写（保壳/劫持）；" + originTag(c.getProtectionDomain()));
                return "自身字节被改（可疑）";
            }
            if (a != null && b == null) {
                SELF_UNREADABLE.incrementAndGet();
                return null;
            }
            SELF_OK.incrementAndGet();
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【P2-12】启动自证：premain 注入 Instrumentation 后立刻做一轮小批量自证并留日志。 */
    private static volatile boolean STARTUP_DONE;

    public static void startupSweep(java.lang.instrument.Instrumentation inst) {
        if (inst == null || STARTUP_DONE) {
            return;
        }
        STARTUP_DONE = true;
        try {
            setInstrumentation(inst);
            sweepSelf(inst, 6);
            sweep(inst, 6);
            AgentLog.info("[P2-12 启动自证] " + summaryLine() + "｜" + summarySelfLine());
        } catch (Throwable t) {
            AgentLog.count("silent:ByteSelfProof");
        }
    }

    /** 【修396】自身自证一轮（限量）。 */
    public static void sweepSelf(java.lang.instrument.Instrumentation inst, int maxPerRound) {
        try {
            if (inst == null) {
                return;
            }
            int n = 0;
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本的字节永远"对不上"，会刷假阳性
                    continue;
                }
                try {
                    if (checkSelf(c) != null) {
                        n++;
                    }
                } catch (Throwable ignored) {
                }
                if (n >= Math.max(1, maxPerRound)) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修396】自身自证摘要。 */
    public static String summarySelfLine() {
        try {
            long ok = SELF_OK.get();
            long ex = SELF_EXPECTED.get();
            long su = SELF_SUSPECT.get();
            long un = SELF_UNREADABLE.get();
            if (ok == 0 && ex == 0 && su == 0 && un == 0) {
                return "自身自证=未扫";
            }
            String base = "自身自证=核" + ok + "/预期" + ex + "/不可直读" + un;
            if (su == 0) {
                return base;
            }
            return "⚠" + base + "/可疑" + su + "（最近：" + lastSelf + "）";
        } catch (Throwable t) {
            return "自身自证=?";
        }
    }
}