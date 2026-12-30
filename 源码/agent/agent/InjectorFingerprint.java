package com.terminalbane.agent;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修411 · 取长补短】对手「字节码注入者」指纹（吸收外部模组 1.1 {@code ASMOperationTransformer} 判据）。
 *
 * <p><b>取长</b>：外部模组 1.1 用一个专门的 transformer 猎杀"用 ASM/Instrumentation 做注入"的类，
 * 判据是——「类里出现 {@code org/objectweb/asm} / {@code ClassFileTransformer} / {@code Instrumentation}
 * 字符串」+「{@code ClassWriter} 调用」+ 威胁分级 {@code ThreatLevel}。这套判据**结构性强、不依赖名单**，
 * 我方可以直接吸收为我方的"**对手注入者实名归因**"。
 *
 * <p><b>补短</b>：我方此前只在"危险技术审计"里粗记 ASM/Unsafe 痕迹，**没有分级、没有按类实名台账**，
 * 复盘时说不清"到底是谁在注入、注入得多深"。本类补上：按类扫常量池 ⇒ <b>分级 + 实名 + 台账落盘</b>。
 *
 * <p><b>性能纪律（修404 教训）</b>：绝不每轮全量。内部自带 5 分钟节流 + 每类只算一次（DONE 缓存）
 * + 单轮上限 {@code MAX_PER_RUN}；由 {@code InjectSweep.pass()} 每轮调用，重活由节流拦掉。
 *
 * <p><b>自保</b>：判据里的敏感词全部用运行期拼接（{@link #join}）——否则本类自己就会带着
 * {@code Instrumentation}/{@code org/objectweb/asm} 字面量进人家的常量池靶子（外部模组 1.1 的清类杀线）。
 */
public final class InjectorFingerprint {

    /** 统计：已扫类数 / 命中数。 */
    public static final AtomicLong SCANS = new AtomicLong();
    public static final AtomicLong HITS = new AtomicLong();
    /** 最近一行结果。 */
    public static volatile String last = "未扫描";

    private static final Set<String> DONE = Collections.synchronizedSet(new HashSet<String>());
    private static final Set<String> LEDGERED = Collections.synchronizedSet(new HashSet<String>());
    private static volatile long lastRun;
    /** 节流：两次 sweep 间隔（ms）。 */
    private static final long INTERVAL_MS = 300_000L;
    /** 单轮最多扫多少类（防卡）。 */
    private static final int MAX_PER_RUN = 400;

    /** 台账（离线可复核）。 */
    private static final String LEDGER = "/storage/emulated/0/FCL/terminalbane-injector-hits.log";

    // ---- 判据片段（运行期拼接，不进常量池靶子） ----
    private static final String P_ASM_SLASH = join("org/objectweb/", "asm");
    private static final String P_ASM_DOT = join("org.objectweb.", "asm");
    private static final String P_CFT = join("ClassFile", "Transformer");
    private static final String P_INST = join("Instr", "umentation");
    private static final String P_CW = join("Class", "Writer");
    private static final String[] ASM_DANGEROUS = {
            join("toByte", "Array"), join("visit", "Method"), join("visit", "Field"),
            join("visit", "End"), join("visit", "Insn"), join("visit", "Code"),
    };

    private InjectorFingerprint() {
    }

    /** 运行期拼接（禁用编译期常量折叠）。 */
    public static String join(String a, String b) {
        StringBuilder sb = new StringBuilder(a == null ? 0 : a.length() + (b == null ? 0 : b.length()));
        if (a != null) {
            sb.append(a);
        }
        if (b != null) {
            sb.append(b);
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------- 判定

    /**
     * 对一份类字节做指纹判定（纯函数，可离线测）。
     *
     * @return 形如 {@code "CRIT|asm,classwriter,cft-impl"} / {@code "NONE|"} 的文本
     */
    public static String classify(byte[] data) {
        if (data == null || data.length < 10) {
            return "NONE|";
        }
        try {
            StringBuilder hits = new StringBuilder();
            boolean asm = false, cft = false, inst = false, cw = false;
            int asmApi = 0;
            for (String s : utf8Constants(data)) {
                if (s == null) {
                    continue;
                }
                if (!asm && (s.indexOf(P_ASM_SLASH) >= 0 || s.indexOf(P_ASM_DOT) >= 0)) {
                    asm = true;
                    hits.append("asm,");
                }
                if (!cft && s.indexOf(P_CFT) >= 0) {
                    cft = true;
                    hits.append("cft,");
                }
                if (!inst && s.indexOf(P_INST) >= 0) {
                    inst = true;
                    hits.append("inst,");
                }
                if (!cw && s.indexOf(P_CW) >= 0) {
                    cw = true;
                    hits.append("classwriter,");
                }
                if (asmApi < 2) {
                    for (int i = 0; i < ASM_DANGEROUS.length; i++) {
                        if (s.equals(ASM_DANGEROUS[i])) {
                            asmApi++;
                            break;
                        }
                    }
                }
            }
            String level;
            if (cft && (asm || asmApi >= 2 || cw)) {
                level = "CRIT";
            } else if (cft || (cw && asmApi >= 2)) {
                level = "HIGH";
            } else if ((asm ? 1 : 0) + (cft ? 1 : 0) + (inst ? 1 : 0) + (cw ? 1 : 0) >= 2) {
                level = "MED";
            } else if (asm || cft || inst || cw) {
                level = "LOW";
            } else {
                level = "NONE";
            }
            return level + "|" + hits;
        } catch (Throwable t) {
            return "NONE|";
        }
    }

    /** 是否为「值得记账」的等级（LOW 不落盘，避免噪声）。 */
    private static boolean noteworthy(String level) {
        return "MED".equals(level) || "HIGH".equals(level) || "CRIT".equals(level);
    }

    // ---------------------------------------------------------------- 巡检

    /** 一轮巡检（自带节流：默认 5 分钟一次；由 InjectSweep 每轮调用即可）。 */
    public static void sweepOnce(Instrumentation inst) {
        if (inst == null) {
            return;
        }
        long now = TrustedClock.monoMillis();
        if (now - lastRun < INTERVAL_MS) {
            return;
        }
        lastRun = now;
        int done = 0;
        int found = 0;
        try {
            Class<?>[] all = inst.getAllLoadedClasses();
            // 【修412】热点循环先 arm 我方循环哨兵：万一某坏类把单次巡检撑爆，也能主动收工（防自冻结）
            LoopSentinel.arm("InjectorFingerprint.sweep");
            for (int i = 0; i < all.length && done < MAX_PER_RUN; i++) {
                if (LoopSentinel.guard("InjectorFingerprint.sweep")) {
                    break;
                }
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive()) {
                    continue;
                }
                // 【CR85z】副本的"字节"要么读不到、要么读到的是我们改写后的验证件 ⇒ 指纹会误命中
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                String name = c.getName();
                if (skip(name) || DONE.contains(name)) {
                    continue;
                }
                byte[] bytes = readBytes(c, name);
                if (bytes == null) {
                    DONE.add(name); // 读不到就记下，别反复试
                    continue;
                }
                DONE.add(name);
                done++;
                SCANS.incrementAndGet();
                String verdict = classify(bytes);
                String level = verdict.substring(0, verdict.indexOf('|'));
                if (!noteworthy(level)) {
                    continue;
                }
                found++;
                HITS.incrementAndGet();
                String key = name + "|" + level;
                if (LEDGERED.add(key)) {
                    String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss")
                            .format(new java.util.Date()) + " | " + level + " | " + name
                            + " | " + verdict.substring(verdict.indexOf('|') + 1);
                    AgentLog.warn("[修411 注入者指纹] " + line);
                    appendLedger(line);
                }
            }
            last = "扫 " + done + " 类｜命中 " + found + "｜累计 " + HITS.get();
        } catch (Throwable t) {
            last = "异常：" + t;
        }
    }

    /** 统计一行（供 InjectSweep.summaryLine 拼接）。 */
    public static String summaryLine() {
        long h = HITS.get();
        if (h <= 0L && SCANS.get() <= 0L) {
            return "";
        }
        return "｜修411 注入者指纹 命中 " + h + " 类（扫 " + SCANS.get() + "）";
    }

    /** 跳过 JDK / MC / Forge / 常用库 / 我方（只看"第三方 mod"）。 */
    private static boolean skip(String name) {
        return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.")
                || name.startsWith("sun.") || name.startsWith("com.sun.")
                || name.startsWith("net.minecraft") || name.startsWith("net.minecraftforge")
                || name.startsWith("cpw.mods") || name.startsWith("com.mojang")
                || name.startsWith("org.lwjgl") || name.startsWith("org.apache")
                || name.startsWith("org.objectweb") || name.startsWith("org.spongepowered")
                || name.startsWith("org.openjdk") || name.startsWith("com.oracle")
                || name.startsWith("jdk.nashorn") || name.startsWith("org.graalvm")
                || name.startsWith("org.slf4j") || name.startsWith("io.netty")
                || name.startsWith("com.google") || name.startsWith("it.unimi")
                || name.startsWith("org.jetbrains") || name.startsWith("com.terminalbane")
                || name.startsWith("["); // 数组
    }

    /** 读类字节（走该类的加载器；退化到系统加载器）。 */
    private static byte[] readBytes(Class<?> c, String name) {
        String path = name.replace('.', '/') + ".class";
        ClassLoader[] loaders = new ClassLoader[]{c.getClassLoader(),
                Thread.currentThread().getContextClassLoader(),
                ClassLoader.getSystemClassLoader()};
        for (int i = 0; i < loaders.length; i++) {
            ClassLoader cl = loaders[i];
            if (cl == null) {
                continue;
            }
            InputStream in = null;
            try {
                in = cl.getResourceAsStream(path);
                if (in == null) {
                    continue;
                }
                byte[] buf = new byte[65536];
                int n = 0;
                int r;
                while ((r = in.read(buf, n, buf.length - n)) > 0) {
                    n += r;
                    if (n >= buf.length) {
                        break;
                    }
                }
                byte[] out = new byte[n];
                System.arraycopy(buf, 0, out, 0, n);
                return out.length > 8 ? out : null;
            } catch (Throwable t) { AgentLog.count("InjectorFingerprint 静默异常");
                // 试下一个加载器
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Throwable t) { AgentLog.count("InjectorFingerprint 静默异常");
                    }
                }
            }
        }
        return null;
    }

    /** 台账追加（带锁；同「类|等级」只写一次）。 */
    private static void appendLedger(String line) {
        try {
            File f = new File(LEDGER);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            FileOutputStream out = new FileOutputStream(f, true);
            try {
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            } finally {
                out.close();
            }
        } catch (Throwable t) { AgentLog.count("InjectorFingerprint 静默异常");
        }
    }

    // ---------------------------------------------------------------- 常量池

    /** 只抽常量池里的 UTF8 常量（零 ASM 依赖，供判定用）。 */
    static java.util.List<String> utf8Constants(byte[] data) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (data == null || data.length < 10 || data[0] != (byte) 0xCA || data[1] != (byte) 0xFE) {
            return out;
        }
        int count = u2(data, 8);
        int p = 10;
        for (int i = 1; i < count && p < data.length; i++) {
            int tag = data[p] & 0xFF;
            p++;
            switch (tag) {
                case 1: {
                    int len = u2(data, p);
                    p += 2;
                    if (p + len > data.length) {
                        return out;
                    }
                    out.add(new String(data, p, len, StandardCharsets.UTF_8));
                    p += len;
                    break;
                }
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
                    return out;
            }
        }
        return out;
    }

    private static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }
}