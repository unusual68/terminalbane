package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.HashMap;
import java.util.Map;

/**
 * 【修386 · 红队第十二轮 W38】封印生效校验（封了就一定生效吗？）。
 *
 * <p><b>为什么要它</b>：红队第十二轮解剖发现永爱有
 * {@code EntityListProtectionTransformer}／{@code FieldAccessTransformer}／{@code ClassProtectedTransformer}
 * ——它会**给自己关心的类插“字段访问拦截/保护壳”**；而我们的整类封印是在**它的类加载那一刻**改写字节。
 * 两者叠加时有两种坏结局：①我们的封印被它的保护壳“包住”而实际没生效；
 * ②它在我们封印后（世界就绪重扫/retransform 时）把自己的类**改回去**。
 * 这两种情况**日志上都看不出来**（我们只打印“已封印”）。
 *
 * <p><b>刀法</b>：①封印时把**改写后字节的哈希**记下来（{@link #record}）；
 * ②之后（世界就绪后）用「挂一个只抓字节、返回 null 的捕获 transformer + retransform」读回
 * **运行期真实字节**，与记录比对：一致 ⇒ 封印仍生效；不一致 ⇒ 告警「封印被撤销/被二次改写」。
 *
 * <p><b>安全</b>：捕获 transformer 永远返回 null（不改字节）；每轮最多复核 3 个类；
 * 全过程 try/catch 吞异常 —— 绝不让校验本身把游戏搞崩（这是修38x 车最容易自伤的地方）。
 */
public final class SealVerify {

    /**
     * 【修417 · 接口杀规避】"只抓字节"的**委托**（故意不实现 {@code ClassFileTransformer}）。
     *
     * <p>由 {@link TransformerProxy} 包装成真正的 transformer（{@code com.sun.proxy.$ProxyN}）——
     * 这样我方类在字节码层面没有"实现了危险接口"的痕迹，躲开永爱 ForeverTransformer 的接口杀。
     */
    static final class Capture {
        private final String slashName;
        private final Map<String, byte[]> sink;

        Capture(String slashName, Map<String, byte[]> sink) {
            this.slashName = slashName;
            this.sink = sink;
        }

        /** 签名与 {@code ClassFileTransformer#transform} 一致（供代理反射转发）。 */
        public byte[] transform(ClassLoader loader, String cn, Class<?> cbr,
                                ProtectionDomain pd, byte[] buf) {
            try {
                if (slashName.equals(cn) && buf != null) {
                    sink.put(cn, buf);
                }
            } catch (Throwable ignored) {
            }
            return null; // 抓字节，不改
        }
    }

    private static final Map<String, Integer> SEALED_HASH = new HashMap<String, Integer>();
    /** 【修396-W48×W38】封印时的**体签名**（name+desc → codeLen+首 8 字节 hex），用于"漂移三分类"。 */
    private static final Map<String, java.util.Map<String, String>> SEALED_BODIES =
            new HashMap<String, java.util.Map<String, String>>();
    private static volatile String lastNote = "";
    private static volatile int verified;
    private static volatile int revoked;
    private static volatile int rounds;
    /** 【修396】体级漂移（封印被覆盖改写）计数。 */
    private static volatile int bodyDrift;
    /** 【修396】方法名漂移（被二次注入）计数。 */
    private static volatile int nameDrift;
    /** 【修396】仅元数据/常量池漂移（封印主体仍在，降级）。 */
    private static volatile int metaDrift;

    private SealVerify() {
    }

    /** 封印时登记（由 BaneTransformer 在“改写后的字节”出口调用）。 */
    public static void record(String className, byte[] sealed) {
        try {
            if (className == null || sealed == null) {
                return;
            }
            synchronized (SEALED_HASH) {
                SEALED_HASH.put(className, Integer.valueOf(hash(sealed)));
            }
            // 【修396-W48×W38】同时登记体签名（供漂移三分类）；解析失败/过大则跳过（不判不报）
            try {
                if (sealed.length < 3000000) {
                    synchronized (SEALED_BODIES) {
                        SEALED_BODIES.put(className, InjectSweep.methodBodies(sealed));
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    private static int hash(byte[] b) {
        try {
            long h = 1125899906842597L;
            for (int i = 0; i < b.length; i++) {
                h = 31 * h + b[i];
            }
            return (int) (h ^ (h >>> 32));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 复核一审：读回运行期字节，与封印时哈希比对。 */
    public static void verify(Instrumentation inst, int maxPerRound) {
        try {
            if (inst == null) {
                return;
            }
            java.util.List<String> todo = new java.util.ArrayList<String>();
            synchronized (SEALED_HASH) {
                for (Map.Entry<String, Integer> e : SEALED_HASH.entrySet()) {
                    todo.add(e.getKey());
                    if (todo.size() >= Math.max(1, maxPerRound)) {
                        break;
                    }
                }
            }
            if (todo.isEmpty()) {
                return;
            }
            rounds++;
            int ok = 0;
            int bad = 0;
            for (final String slashName : todo) {
                Class<?> target = null;
                try {
                    for (Class<?> c : inst.getAllLoadedClasses()) {
                        // 【CR85z】跳过我方隔离校验副本：这里挑的是"要 retransform 的真类"，
                        //   副本与真类同名，撞上了就会对副本动手（空转）并记为已处理。
                        if (IsolationCopies.isCopy(c)) {
                            continue;
                        }
                        if (c != null && !c.isArray() && slashName.replace('/', '.').equals(c.getName())) {
                            target = c;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (target == null) {
                    continue; // 还没（再）加载，跳过
                }
                final Map<String, byte[]> got = new HashMap<String, byte[]>();
                // 【修417 · 接口杀规避】抓字节的 transformer 走**动态代理**：本类（及内部类）不再
                //   implements ClassFileTransformer ⇒ 永爱 ForeverTransformer 的"实现接口即拒载"打不到
                ClassFileTransformer cap = TransformerProxy.wrap(new Capture(slashName, got));
                // 【修638】统一闸门（见 LoadedIndex.retransformAllowed）
                if (!LoadedIndex.retransformAllowed(target)) {
                    AgentLog.count("retransformBlocked:sealVerify");
                    return;
                }
                boolean added = false;
                try {
                    inst.addTransformer(cap, true);
                    added = true;
                    inst.retransformClasses(target);
                } catch (Throwable ignored) {
                } finally {
                    if (added) {
                        try {
                            inst.removeTransformer(cap);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                byte[] cur = got.get(slashName);
                if (cur == null) {
                    continue;
                }
                Integer expect = SEALED_HASH.get(slashName);
                if (expect != null && expect.intValue() == hash(cur)) {
                    ok++;
                    verified++;
                } else {
                    bad++;
                    revoked++;
                    lastNote = slashName.replace('/', '.');
                    // 【修396 · W48×W38】整类哈希不等 ⇒ 不再“只会喊失効”，而是**体级定因三分类**：
                    //   ①体级漂移（封印被覆盖改写，如 All-return 把封好的方法体压空/换头）⇒ 判「封印被撤销」+ 撤下待核名单
                    //   ②方法名漂移（多出/少了方法）⇒ 判「被二次注入」
                    //   ③两者都无（只有常量池/附加属性变了）⇒ 判「仅元数据漂移」——封印主体仍生效，**降级**只记账
                    String why = "";
                    try {
                        java.util.Map<String, String> sealedBodies;
                        synchronized (SEALED_BODIES) {
                            sealedBodies = SEALED_BODIES.get(slashName);
                        }
                        java.util.Map<String, String> curBodies = InjectSweep.methodBodies(cur);
                        java.util.List<String> bd = InjectSweep.bodyDiff(sealedBodies, curBodies);
                        // 方法名集合：用体签名的 key 集合比（与封印时同源，避免再解析一次）
                        java.util.List<String> nd = new java.util.ArrayList<String>();
                        if (sealedBodies != null) {
                            for (String k : curBodies.keySet()) {
                                if (k.indexOf('$') < 0 && !sealedBodies.containsKey(k)
                                        && !k.startsWith("<init>") && !k.startsWith("<clinit>")) {
                                    nd.add("+ " + k);
                                }
                            }
                            for (String k : sealedBodies.keySet()) {
                                if (k.indexOf('$') < 0 && !curBodies.containsKey(k)
                                        && !k.startsWith("<init>") && !k.startsWith("<clinit>")) {
                                    nd.add("- " + k);
                                }
                            }
                        }
                        if (!bd.isEmpty()) {
                            bodyDrift++;
                            why = "体级漂移 " + bd;
                        } else if (!nd.isEmpty()) {
                            nameDrift++;
                            why = "方法名漂移 " + nd;
                        } else {
                            metaDrift++;
                            why = "仅元数据/常量池漂移（封印主体仍在）";
                        }
                        // 只在“体/名”真漂移时撤下待核名单（避免每轮重复喊）；元数据漂移保留名单继续观察
                        if (!bd.isEmpty() || !nd.isEmpty()) {
                            synchronized (SEALED_HASH) {
                                SEALED_HASH.remove(slashName);
                            }
                            synchronized (SEALED_BODIES) {
                                SEALED_BODIES.remove(slashName);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    AgentLog.throttled("sealrevoke386:" + slashName,
                            "[修396 封印复核(体级)] " + slashName.replace('/', '.')
                                    + " 运行期字节与封印时**不一致** ⇒ " + why
                                    + "｜封印已失效（体/名漂移会撤销待核登记；自愈由 InjectSweep 巡检线顶回基线）");
                }
            }
            if (ok > 0 || bad > 0) {
                AgentLog.detail("sealverify", "[修386-W38 封印复核] 第 " + rounds + " 轮：生效 " + ok
                        + " / 失効 " + bad + "（累计生效 " + verified + "，失効 " + revoked + "）");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 摘要行（供 agent 统计/台账）。 */
    public static String summaryLine() {
        try {
            synchronized (SEALED_HASH) {
                if (SEALED_HASH.isEmpty()) {
                    return "sealVerify=无封印可核";
                }
            }
            if (revoked == 0) {
                return "sealVerify=生效" + verified + "/失効0（登记" + SEALED_HASH.size() + "）";
            }
            return "sealVerify=⚠失効" + revoked + "（体漂移" + bodyDrift + "/名漂移" + nameDrift
                    + "/仅元数据" + metaDrift + "，最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "sealVerify=?";
        }
    }
}