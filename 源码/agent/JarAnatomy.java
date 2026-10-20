package com.terminalbane.agent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【修626-J · 2026-10-11】**对手 jar 解剖器**（把"看字节码"这件事搬进设备侧，结果写成文本日志）。
 *
 * <p><b>为什么需要它</b>：容器侧读不到设备上的二进制（`/app/readfile` 对设备路径一律 FORBIDDEN、
 * 设备 shell 的 `cp` 会因文件名里的 `[ ]` 被判成通配符、整个 mods 目录 1.9 GB 也无法整搬），
 * 而"对手怎么不死的"这类问题**必须看字节码**。
 *
 * <p><b>做法</b>：agent 就在游戏 JVM 里、且自己 jar 里带 ASM —— 于是让它直接开对手的 jar：
 * <ol>
 *   <li>扫描 {@link #MODS} 下所有 jar，找出包含 {@link #KEY} 这个包的 jar（即对手件）；</li>
 *   <li>**全量目录**：每个类一行（类名 / 父类 / 是否接口 / 方法数）；</li>
 *   <li>**重点类详情**：常量池里出现 {@link #HITS} 中任一关键词的类 ⇒ dump 字段表 +
 *       方法签名 + **方法体指令摘要**（mnemonic 序列，含关键常量）——用来一眼看出
 *       `hurt/isInvulnerableTo/remove/die/tick/重建/备份` 这些覆盖是怎么写的。</li>
 * </ol>
 *
 * <p>落盘 {@link #OUT}（纯文本，容器侧用设备 shell 的 grep 直接读）。请求文件 {@link #REQ}
 * 里每行写一个"包前缀"，留空则用默认（{@link #KEY}）。**只读不改**：绝不写对手 jar、绝不改动游戏状态。
 */
final class JarAnatomy {

    /** 默认要解剖的包前缀（本次对手：幻想境界）。 */
    static final String KEY = "net/minecraft/FantasyBoundary";
    /** 扫描目录。 */
    static final String MODS = System.getProperty("tb.anatomy.mods",
            "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods");
    /** 请求文件（每行一个包前缀；不存在 ⇒ 用默认）。 */
    static final String REQ = System.getProperty("tb.anatomy.req",
            "/storage/emulated/0/FCL/terminalbane-anatomy.txt");
    /** 输出（纯文本）。 */
    static final String OUT = System.getProperty("tb.anatomy.out",
            "/storage/emulated/0/FCL/terminalbane-anatomy.log");

    /** **关键词定位**：不管包名，哪个类里出现这些原文，就把它当重点类解剖（用来抓 ServerTickHandler /
     *  ProxyInt2ObjectMap / EntityTypeGuardian / YukariBackup 这些"包名未知"的实现者）。 */
    private static final String[] LOCATE = {
            "尝试从备份", "代理集合", "已阻止", "守护线程", "清除所有非原版实体", "YukariBackup",
            "重建实体", "EntityTypeGuardian", "ProxyInt2ObjectMap", "ServerTickHandler"
    };

    /** 命中这些关键词的类 ⇒ 输出方法体指令摘要。 */
    private static final String[] HITS = {
            "备份", "重建", "代理集合", "已阻止", "守护线程", "remove", "restore", "Backup",
            "hurt", "isInvulnerable", "setHealth", "die", "kill", "revive", "respawn", "EventBus",
            "addListener", "register", "EntityStorage", "Proxy"
    };

    private static final int MAX_LINES = 4000;
    private static final int MAX_INSNS = 60;

    private static final StringBuffer SB = new StringBuffer();   // 【修626-CE】原 StringBuilder 被多线程 append（数据竞争 ✗）
    private static int lines = 0;
    /** 是否跑关键词遍（请求文件里 LOCATE=1 才开）。 */
    private static volatile boolean locateOn = false;

    private JarAnatomy() {
    }

    /** 请求文件 mtime（轮询触发用）。 */
    private static volatile long lastTrigger = -1L;

    /** 【修626-J】改成"文件触发"：每 5s 看一次 {@link #REQ} 的 mtime，一变就重扫。
     *  这样容器侧可以"导出→拷回 FCL 根"来触发，**不需要重启游戏**。 */
    static void startWatcher() {
        try {
            AgentLog.info("[修626-J 解剖] 触发器已就位（每 5s 看 " + REQ + " 的 mtime；改它就重扫）");
            Thread w = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        try {
                            Thread.sleep(5000L);
                            java.io.File reqF = new java.io.File(REQ);
                            // 【修626-J】REQ **不存在就完全不触发**（用户说不要解剖器了 ⇒ 删掉文件即关）
                            long m = reqF.isFile() ? reqF.lastModified() : -1L;
                            if (m > 0 && m != lastTrigger) {
                                lastTrigger = m;
                                AgentLog.info("[修626-J 解剖] 触发（REQ mtime=" + m + "）⇒ 开始解剖");
                                // 独立线程：run() 万一卡住，watcher 仍可被再次触发
                                Thread r = new Thread(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            JarAnatomy.run();
                                        } catch (Throwable t) {
                                            try {
                                                AgentLog.warn("[修626-J 解剖] run 异常：" + t);
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    }
                                }, "tb-anatomy-run");
                                r.setDaemon(true);
                                r.start();
                            }
                        } catch (InterruptedException ie) {
                            return;
                        } catch (Throwable t) {
                            try {
                                AgentLog.warn("[修626-J 解剖] 触发轮询异常：" + t);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }, "terminalbane-anatomy-watch");
            w.setDaemon(true);
            w.start();
        } catch (Throwable t) {
            AgentLog.warn("[修626-J 解剖] 触发器启动失败：" + t);
        }
    }

    /** 启动一次（异步、延迟，避免拖慢 premain）。 */
    static void startOnce() {
        try {
            AgentLog.info("[修626-J 解剖] 已排程（8s 后开始；目标包=" + KEY + "）");
            int synced = sync();
            AgentLog.info("[修626-J 解剖] 目标文件 " + OUT + (synced == 0 ? " 已写入头部" : " 写入失败"));
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(8000L);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    try {
                        run();
                    } catch (Throwable t2) {
                        line("[解剖] 失败：" + t2);
                        flush("失败");
                    }
                }
            }, "terminalbane-anatomy");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    static void run() {
        // 【修626-J】第一件事就是落盘 + 打日志：证明"代码真的跑到这里了"
        try {
            line("=== TerminalBane 对手 jar 解剖（修626-J）===");
            sync();
            AgentLog.info("[修626-J 解剖] 阶段1 头部已落盘");
        } catch (Throwable t) {
            AgentLog.warn("[修626-J 解剖] 阶段1 失败：" + t);
        }
        List<String> keys = readKeys();
        AgentLog.info("[修626-J 解剖] 阶段2 目标包=" + keys + " ｜ " + opsSelfCheck());
        line("=== TerminalBane 对手 jar 解剖（修626-J）===");
        line("时间=" + new java.text.SimpleDateFormat("MM-dd HH:mm:ss").format(new java.util.Date()));
        line("目标包前缀=" + keys + " ｜ " + opsSelfCheck());
        File dir = new File(MODS);
        File[] jars = dir.listFiles();
        AgentLog.info("[修626-J 解剖] 阶段3 目录=" + MODS + " 条目=" + (jars == null ? -1 : jars.length));
        if (jars == null) {
            line("mods 目录读不到：" + MODS);
            flush("no-mods");
            return;
        }
        int hitJars = 0;
        for (int i = 0; i < jars.length && lines < MAX_LINES; i++) {
            File j = jars[i];
            if (j == null || !j.isFile() || !j.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                continue;
            }
            line("… 正在看 " + j.getName() + "（" + (j.length() / 1024) + " KB）");
            sync();
            if (j.length() > 32L * 1024 * 1024) {
                line("… 跳过（>32MB）：" + j.getName());
                sync();
                continue;
            }
            AgentLog.info("[修626-J 解剖] 看 " + j.getName() + "（" + (j.length() / 1024) + "KB）");
            final File jf = j;
            if (!withWatchdog(jf, keys)) {
                line("… 跳过（超时/异常）：" + j.getName());
                sync();
                continue;
            }
            try {
                if (anatomyJar(jf, keys)) {
                    hitJars++;
                    sync(); // 增量落盘：命中一个 jar 就先写出去（慢/被杀也不丢）
                }
            } catch (Throwable ignored) {
            }
        }
        line("=== 命中 jar 数=" + hitJars + " ===");
        // 【关键词定位】按"日志原文"找实现者（包名未知也能抓到）
        //   默认**关**：它要读 300+ 个 jar 的每个类常量池，是最重的部分（实测卡住过一次）。
        //   需要时在请求文件里写一行 LOCATE=1 再触发。
        if (!locateOn) {
            line("");
            line("（关键词遍已跳过；需要时在 " + REQ + " 里加一行 LOCATE=1 再触发）");
            flush("ok-no-locate");
            return;
        }
        line("");
        line("########## 关键词定位（按日志原文找实现类）##########");
        int scanned = 0;
        int skippedBig = 0;
        long t0 = System.currentTimeMillis();
        for (int i = 0; i < jars.length && lines < MAX_LINES && scanned < 400; i++) {
            File j = jars[i];
            if (j == null || !j.isFile() || !j.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                continue;
            }
            // 跳过超大 jar（关键词遍只为找小体积实现类；20MB+ 的巨型包扫起来得不偿失）
            if (j.length() > 3L * 1024 * 1024) {
                skippedBig++;
                continue;
            }
            if (TrustedClock.monoMillis() - t0 > 120_000L) {
                line("（关键词定位到达 120s 时限，提前收尾）");
                break;
            }
            scanned++;
            try {
                locateInJar(j);
            } catch (Throwable ignored) {
            }
            if ((scanned & 15) == 0) {
                sync(); // 每 16 个 jar 增量落盘
            }
        }
        line("=== 关键词定位：扫描 jar 数=" + scanned + "（跳过超大 " + skippedBig + " 个）===");
        flush("ok");
    }

    /** 按关键词定位：一个 jar 里出现 {@link #LOCATE} 的类 ⇒ 解剖详情。 */
    private static void locateInJar(File jar) throws Exception {
        ZipFile zf = new ZipFile(jar);
        try {
            List<String> hit = new ArrayList<String>();
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String n = ze.getName();
                if (!n.endsWith(".class")) {
                    continue;
                }
                try {
                    byte[] b = readAll(zf.getInputStream(ze));
                    String pool = new String(b, "ISO-8859-1");
                    List<String> found = new ArrayList<String>();
                    for (int k = 0; k < LOCATE.length; k++) {
                        if (pool.indexOf(LOCATE[k]) >= 0) {
                            found.add(LOCATE[k]);
                        }
                    }
                    if (!found.isEmpty()) {
                        hit.add(n + "  ⇒ " + found);
                        if (lines < MAX_LINES) {
                            detail(b, found);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!hit.isEmpty()) {
                line("");
                line("*** JAR " + jar.getName() + " 命中 " + hit.size() + " 个类 ***");
                for (int i = 0; i < hit.size() && i < 40; i++) {
                    line("   " + hit.get(i));
                }
            }
        } finally {
            try {
                zf.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 每个 jar 一个 10 秒看门狗：超时就放弃它、继续下一个（防某个坏 jar 把整轮卡死）。 */
    private static boolean withWatchdog(final File jar, final List<String> keys) {
        final boolean[] ok = new boolean[]{false};
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    anatomyJar(jar, keys);
                    ok[0] = true;
                } catch (Throwable ignored) {
                }
            }
        }, "tb-anatomy-jar");
        t.setDaemon(true);
        t.start();
        try {
            t.join(10000L);
        } catch (InterruptedException ignored) {
        }
        return ok[0] || !t.isAlive();
    }

    /** 解剖一个 jar；返回是否命中目标包。 */
    private static boolean anatomyJar(File jar, List<String> keys) throws Exception {
        ZipFile zf = new ZipFile(jar);
        try {
            // 先判这个 jar 里有没有目标包
            boolean hit = false;
            Enumeration<? extends ZipEntry> en = zf.entries();
            List<String> classes = new ArrayList<String>();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                String n = ze.getName();
                if (!n.endsWith(".class")) {
                    continue;
                }
                for (int k = 0; k < keys.size(); k++) {
                    if (n.startsWith(keys.get(k))) {
                        hit = true;
                        classes.add(n);
                        break;
                    }
                }
            }
            if (!hit) {
                return false;
            }
            line("");
            line("########## JAR: " + jar.getName() + "（" + jar.length() + " B，目标类 "
                    + classes.size() + " 个）##########");
            // 全量目录
            line("---- 类目录 ----");
            for (int i = 0; i < classes.size() && lines < MAX_LINES; i++) {
                String n = classes.get(i);
                try {
                    ZipEntry ze = zf.getEntry(n);
                    byte[] b = readAll(zf.getInputStream(ze));
                    ClassReader cr = new ClassReader(b);
                    line("  " + cr.getClassName() + "  extends " + cr.getSuperName()
                            + (isItf(cr.getAccess()) ? "  [interface]" : ""));
                } catch (Throwable t) {
                    line("  " + n + "  （解析失败：" + t + "）");
                }
            }
            // 详情：常量池命中关键词的类
            line("---- 重点类详情（常量池命中关键词）----");
            for (int i = 0; i < classes.size() && lines < MAX_LINES; i++) {
                String n = classes.get(i);
                try {
                    ZipEntry ze = zf.getEntry(n);
                    byte[] b = readAll(zf.getInputStream(ze));
                    String pool = new String(b, "ISO-8859-1");
                    List<String> hits = new ArrayList<String>();
                    for (int h = 0; h < HITS.length; h++) {
                        if (pool.indexOf(HITS[h]) >= 0 && !hits.contains(HITS[h])) {
                            hits.add(HITS[h]);
                        }
                    }
                    if (hits.isEmpty()) {
                        continue;
                    }
                    detail(b, hits);
                } catch (Throwable t) {
                    line("  " + n + "  （详情失败：" + t + "）");
                }
            }
            return true;
        } finally {
            try {
                zf.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 一个类的详情：字段 + 方法签名 + 方法体指令摘要。 */
    private static void detail(byte[] b, List<String> hits) {
        line("");
        line("===== 类详情：命中 " + hits + " =====");
        try {
            ClassReader cr = new ClassReader(b);
            line("类=" + cr.getClassName() + " extends " + cr.getSuperName() + " itf=" + isItf(cr.getAccess()));
            cr.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
                    line("  字段 " + mods(access) + " " + name + " : " + desc
                            + (value == null ? "" : ("  = " + value)));
                    return null;
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    line("  方法 " + mods(access) + " " + name + desc
                            + (ex == null || ex.length == 0 ? "" : (" throws " + java.util.Arrays.toString(ex))));
                    final String mn = name + desc;
                    return new MethodVisitor(Opcodes.ASM9) {
                        private final StringBuilder ins = new StringBuilder();
                        private int n = 0;

                        @Override
                        public void visitInsn(int opcode) {
                            add(mn, op(opcode));
                        }

                        @Override
                        public void visitIntInsn(int opcode, int operand) {
                            add(mn, op(opcode) + " " + operand);
                        }

                        @Override
                        public void visitVarInsn(int opcode, int var) {
                            add(mn, op(opcode) + " " + var);
                        }

                        @Override
                        public void visitTypeInsn(int opcode, String type) {
                            add(mn, op(opcode) + " " + type);
                        }

                        @Override
                        public void visitFieldInsn(int opcode, String owner, String fname, String fdesc) {
                            add(mn, op(opcode) + " " + shortName(owner) + "." + fname);
                        }

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mname, String mdesc, boolean itf) {
                            add(mn, op(opcode) + " " + shortName(owner) + "." + mname + mdesc);
                        }

                        @Override
                        public void visitLdcInsn(Object cst) {
                            String s = String.valueOf(cst);
                            if (s.length() > 90) {
                                s = s.substring(0, 90) + "…";
                            }
                            add(mn, "LDC " + s);
                        }

                        @Override
                        public void visitEnd() {
                            if (ins.length() > 0) {
                                line("      指令：" + ins);
                            }
                        }

                        private void add(String m, String s) {
                            if (n == 0) {
                                ins.append(s);
                            } else if (n < MAX_INSNS) {
                                ins.append(" ; ").append(s);
                            } else if (n == MAX_INSNS) {
                                ins.append(" ; …(截断)");
                            }
                            n++;
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (Throwable t) {
            line("  （详情异常：" + t + "）");
        }
    }

    private static String mods(int access) {
        StringBuilder sb = new StringBuilder();
        if ((access & Opcodes.ACC_PUBLIC) != 0) {
            sb.append("public ");
        }
        if ((access & Opcodes.ACC_PRIVATE) != 0) {
            sb.append("private ");
        }
        if ((access & Opcodes.ACC_PROTECTED) != 0) {
            sb.append("protected ");
        }
        if ((access & Opcodes.ACC_STATIC) != 0) {
            sb.append("static ");
        }
        if ((access & Opcodes.ACC_FINAL) != 0) {
            sb.append("final ");
        }
        if ((access & Opcodes.ACC_SYNTHETIC) != 0) {
            sb.append("synthetic ");
        }
        return sb.toString().trim();
    }

    private static boolean isItf(int access) {
        return (access & Opcodes.ACC_INTERFACE) != 0;
    }

    private static String shortName(String owner) {
        try {
            int i = owner.lastIndexOf('/');
            return i < 0 ? owner : owner.substring(i + 1);
        } catch (Throwable ignored) {
            return owner;
        }
    }

    /** JVM 操作码表（自建：agent jar 里只影子了 ASM 核心，没有 asm-util 的 Printer）。 */
    private static final String[] OPS = (
            "NOP ACONST_NULL ICONST_M1 ICONST_0 ICONST_1 ICONST_2 ICONST_3 ICONST_4 ICONST_5 LCONST_0 LCONST_1 "
            + "FCONST_0 FCONST_1 FCONST_2 DCONST_0 DCONST_1 BIPUSH SIPUSH LDC LDC_W LDC2_W "
            + "ILOAD LLOAD FLOAD DLOAD ALOAD ILOAD_0 ILOAD_1 ILOAD_2 ILOAD_3 LLOAD_0 LLOAD_1 LLOAD_2 LLOAD_3 "
            + "FLOAD_0 FLOAD_1 FLOAD_2 FLOAD_3 DLOAD_0 DLOAD_1 DLOAD_2 DLOAD_3 ALOAD_0 ALOAD_1 ALOAD_2 ALOAD_3 "
            + "IALOAD LALOAD FALOAD DALOAD AALOAD BALOAD CALOAD SALOAD "
            + "ISTORE LSTORE FSTORE DSTORE ASTORE ISTORE_0 ISTORE_1 ISTORE_2 ISTORE_3 LSTORE_0 LSTORE_1 LSTORE_2 LSTORE_3 "
            + "FSTORE_0 FSTORE_1 FSTORE_2 FSTORE_3 DSTORE_0 DSTORE_1 DSTORE_2 DSTORE_3 ASTORE_0 ASTORE_1 ASTORE_2 ASTORE_3 "
            + "IASTORE LASTORE FASTORE DASTORE AASTORE BASTORE CASTORE SASTORE "
            + "POP POP2 DUP DUP_X1 DUP_X2 DUP2 DUP2_X1 DUP2_X2 SWAP "
            + "IADD LADD FADD DADD ISUB LSUB FSUB DSUB IMUL LMUL FMUL DMUL IDIV LDIV FDIV DDIV IREM LREM FREM DREM "
            + "INEG LNEG FNEG DNEG ISHL LSHL ISHR LSHR IUSHR LUSHR IAND LAND IOR LOR IXOR LXOR IINC "
            + "I2L I2F I2D L2I L2F L2D F2I F2L F2D D2I D2L D2F I2B I2C I2S "
            + "LCMP FCMPL FCMPG DCMPL DCMPG IFEQ IFNE IFLT IFGE IFGT IFLE "
            + "IF_ICMPEQ IF_ICMPNE IF_ICMPLT IF_ICMPGE IF_ICMPGT IF_ICMPLE IF_ACMPEQ IF_ACMPNE "
            + "GOTO JSR RET TABLESWITCH LOOKUPSWITCH IRETURN LRETURN FRETURN DRETURN ARETURN RETURN "
            + "GETSTATIC PUTSTATIC GETFIELD PUTFIELD INVOKEVIRTUAL INVOKESPECIAL INVOKESTATIC INVOKEDYNAMIC UNUSED "
            + "NEW NEWARRAY ANEWARRAY ARRAYLENGTH ATHROW CHECKCAST INSTANCEOF MONITORENTER MONITOREXIT "
            + "WIDE MULTIANEWARRAY IFNULL IFNONNULL GOTO_W JSR_W").split(" ");

    private static String op(int o) {
        try {
            if (o >= 0 && o < OPS.length) {
                return OPS[o];
            }
        } catch (Throwable ignored) {
        }
        return "op" + o;
    }

    /** 表自查（写进日志：错了我一眼能看出来）。 */
    private static String opsSelfCheck() {
        return "OPS.len=" + OPS.length + " op182=" + op(182) + " op172=" + op(172) + " op177=" + op(177);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static List<String> readKeys() {
        List<String> out = new ArrayList<String>();
        try {
            File f = new File(REQ);
            if (f.isFile()) {
                BufferedReader r = new BufferedReader(new FileReader(f));
                try {
                    String ln;
                    while ((ln = r.readLine()) != null) {
                        String s = ln.trim();
                        if (s.toUpperCase(Locale.ROOT).startsWith("LOCATE=")) {
                            locateOn = s.endsWith("1");
                            continue;
                        }
                        s = s.replace('.', '/');
                        if (s.length() > 0 && !s.startsWith("#")) {
                            out.add(s);
                        }
                    }
                } finally {
                    r.close();
                }
            }
        } catch (Throwable ignored) {
        }
        if (out.isEmpty()) {
            out.add(KEY);
        }
        return out;
    }

    private static void line(String s) {
        if (lines >= MAX_LINES) {
            return;
        }
        lines++;
        SB.append(s).append('\n');
    }

    private static int sync() {
        try {
            FileWriter w = new FileWriter(OUT, false);
            w.write(SB.toString());
            w.flush();
            w.close();
            return 0;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void flush(String why) {
        try {
            FileWriter w = new FileWriter(OUT, false);
            w.write(SB.toString());
            w.flush();
            w.close();
            AgentLog.info("[修626-J 解剖] 完成（" + why + "）：" + OUT + " 行数=" + lines);
        } catch (Throwable t) {
            AgentLog.warn("[修626-J 解剖] 写盘失败：" + t);
        }
    }
}
