package com.terminalbane.agent;

import java.io.File;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修451 · 「玩家在用的武器 mod」封印豁免】。
 *
 * <p><b>症状与定因</b>：用户报「永爱攻击无效了」。本局日志铁证：
 * <pre>
 * [13:52:08] [修328 重建链即时封印] com.wzz.forever_love_sword.util.ForeverUtil ← 引用 4 个实体管理器组件（含 EntityLookup）
 * [13:52:08] [修330 攻击/清实体链即时封印] com.wzz.forever_love_sword.util.ForeverUtil ← 攻击/清实体面（移除=m_142467_ × 击杀=m_6469_）
 * </pre>
 * 13:51:58【修449】把“就绪门”打开之后，闸门不再拦 ⇒ 永爱的 `ForeverUtil`（= 它那把剑的攻击/击杀实现）
 * 立刻被**整类封印** ⇒ **永爱攻击无效**。（同一只手也会砍掉别的“用户真在用的武器”，所以这是**结构性问题**。）
 *
 * <p><b>刀法（结构性，不点名任何 mod）</b>：
 * <ol>
 *   <li>mod 侧每 5s 上报「玩家身上（主手/副手/背包）第三方物品的**命名空间**」⇒ 内存通道；</li>
 *   <li>agent 侧在封印闸门处做豁免：**待封印类的字节里出现这些命名空间串** ⇒ 判为“玩家在用该 mod 的物品”
 *       ⇒ **跳过整类封印**（只记账）；</li>
 *   <li>兜底解封：若某个类**已经被封印**而后才进入豁免名单 ⇒ 用**原 jar 字节 retransform 顶回**（并移出封印名单）。</li>
 * </ol>
 * 判据全是“字节里有没有这个字符串”（不做类层次解析、不点 mod 名）。
 */
public final class HeldExempt {

    /** 玩家身上第三方物品的命名空间（如 forever_love_sword）。 */
    private static final Set<String> NS = ConcurrentHashMap.newKeySet();
    /** 豁免跳过封印的次数。 */
    private static volatile long skipped = 0L;
    /** 解封次数。 */
    private static volatile long unsealed = 0L;
    private static volatile String lastCsv = "";
    /** 【修455】就绪后的宽限起点（名单到之前不做整类封印；避免“先封后豁免”）。 */
    private static volatile long graceStartMs = 0L;
    /** 【修455】宽限期长度：就绪后这么久内，若名单还没到 ⇒ 不上整类封印。 */
    private static final long GRACE_MS = 120000L;
    /**
     * 【修456】宽限期开关：**默认关**。
     * <p>教训（15:23 那一局）：开着宽限期时，它把**所有**整类封印都放过（连 super-steve 的
     * `SEntityCallback/SSCore/SSRenders` 也没封）⇒ 封印链整段空转（`sealClassesNow=6` 没涨），
     * 用户直接体感“agent 被废”。
     * <p>现在改走更稳的路线：**照旧封印** ＋ 名单到达后按名单**解封**（修455 的“摘名单+retransform”已可靠）。
     */
    private static final boolean GRACE_ENABLED = false;
    /** 【修456】闸门原因计数（自证用）。 */
    public static final java.util.concurrent.atomic.AtomicLong SKIP_READY =
            new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong SKIP_GRACE =
            new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong SKIP_EXEMPT =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修455】名单到达 ⇒ 立刻插队做一轮解封。 */
    private static volatile boolean restoreNow = true;

    private HeldExempt() {
    }

    /** mod 侧上报（经内存通道，OursOnly 已在校验调用者）。 */
    public static void set(String csv) {
        try {
            if (csv == null) {
                return;
            }
            String v = csv.trim();
            if (v.equals(lastCsv)) {
                return;
            }
            lastCsv = v;
            NS.clear();
            if (v.length() > 0) {
                String[] parts = v.split(",");
                for (int i = 0; i < parts.length; i++) {
                    String ns = parts[i] == null ? "" : parts[i].trim().toLowerCase(java.util.Locale.ROOT);
                    if (ns.length() > 0 && !"minecraft".equals(ns) && !"terminalbane".equals(ns)) {
                        NS.add(ns);
                    }
                }
            }
            restoreNow = true; // 【修455】名单一到，立刻插队解封
            AgentLog.info("[修456 封印体检] " + auditLine());
            AgentLog.info("[修451 豁免名单] 玩家在用的第三方物品命名空间=" + NS
                    + " ⇒ 这些 mod 的类**不做整类封印**（只记账，避免砍掉你在用的武器）");
        } catch (Throwable t) {
            AgentLog.throttled("heldExemptSet", "[修451 豁免名单] 上报异常：" + t);
        }
    }

    /**
     * 【修455】宽限期是否有效：
     * <p>mod 侧要等“进了世界”才上报名单（本机实测 14:32:13 到），而加载期即时封印可能在 14:31:58 就发生
     * ⇒ 会出现“先封后豁免”（永爱 `ForeverUtil` 实测如此）。宽限期内**只记账不封**，等名单。
     */
    public static boolean graceActive() {
        // 【修626-R】总闸关闭 ⇒ 没有"启动宽限期"这回事
        try {
            AgentConfig c626r = TBAgent.CFG;
            if (c626r != null && !c626r.heldExempt) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        if (!GRACE_ENABLED) {
            return false; // 【修456】默认关：照旧封印，靠“名单到达后解封”兜底
        }
        try {
            if (!NS.isEmpty()) {
                return false; // 名单已到 ⇒ 豁免判据接管
            }
            long now = TrustedClock.monoMillis();
            if (graceStartMs == 0L) {
                if (!TBAgent.gameReadyConfirmed()) {
                    return false; // 还没就绪：本来就由闸门“尚未就绪”拦着
                }
                graceStartMs = now;
            }
            return now - graceStartMs < GRACE_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean empty() {
        // 【车45BO ·修557】手工豁免也算“有名单”（否则只配 heldNsExtra 时兜底解封不会跑）
        return NS.isEmpty() && manualNs().isEmpty();
    }

    public static List<String> list() {
        return new ArrayList<String>(NS);
    }

    /** 字节里是否出现任一豁免命名空间串（ASCII 直搜，不解码）。
     *  【车45BO ·修557】③ 除“玩家在用物品命名空间”外，还并入**手工豁免键** `heldNsExtra`。 */
    public static boolean matchesAny(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return false;
        }
        // 【修626-R】451 豁免总闸：关闭时**一律不豁免**（用户指令：取消 451 豁免名单）
        try {
            AgentConfig c626r = TBAgent.CFG;
            if (c626r != null && !c626r.heldExempt) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            // 【车45BP ·修558】大小写不敏感：名单 token 一律小写，但类字节里是 `com/SourceofAnnihilation/…`
            //  （原始大小写）⇒ 不统一小写就会“加白了却匹配不上”。这里把 hay 也小写化后再找。
            String hay = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1)
                    .toLowerCase(java.util.Locale.ROOT);
            for (String ns : allNamespaces()) {
                if (ns.length() >= 4 && hay.indexOf(ns) >= 0) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【车45BO ·修557】手工豁免名单（来自 `heldNsExtra`，逗号/空格分隔；小写化的命名空间或包前缀）。 */
    public static List<String> manualNs() {
        List<String> out = new ArrayList<String>();
        try {
            AgentConfig c = TBAgent.CFG;
            if (c != null && c.heldNsExtra != null && c.heldNsExtra.length() > 0) {
                String[] parts = c.heldNsExtra.split("[,;\\s]+");
                for (int i = 0; i < parts.length; i++) {
                    String s = parts[i] == null ? "" : parts[i].trim().toLowerCase(java.util.Locale.ROOT);
                    if (s.length() >= 4) {
                        out.add(s);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 自动名单（玩家在用物品命名空间）＋手工豁免名单 的并集。 */
    public static List<String> allNamespaces() {
        List<String> out = new ArrayList<String>(NS);
        List<String> man = manualNs();
        for (int i = 0; i < man.size(); i++) {
            if (!out.contains(man.get(i))) {
                out.add(man.get(i));
            }
        }
        return out;
    }

    public static String reason() {
        skipped++;
        return "玩家在用该 mod 的物品（修451 豁免整类封印）";
    }

    /** 【修626-V】当前豁免清单规模（自检用）。 */
    public static int exemptCount() {
        try {
            return allNamespaces().size();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 【修456】一行封印体检（防“功能被废”静默）。 */
    public static String auditLine() {
        try {
            return "豁免名单=" + NS + "｜手工豁免=" + manualNs() + "｜闸门跳过：未就绪" + SKIP_READY.get()
                    + "/宽限" + SKIP_GRACE.get() + "/豁免" + SKIP_EXEMPT.get()
                    + "｜解封=" + unsealed + "｜宽限期=" + (GRACE_ENABLED ? "开" : "关");
        } catch (Throwable t) {
            return "封印体检=异常";
        }
    }

    public static String stats() {
        return "豁免跳过=" + skipped + "｜已解封=" + unsealed + "｜名单=" + NS.size();
    }

    /** 兜底解封：已封印但后来进入豁免名单的类 ⇒ 用原 jar 字节顶回。 */
    public static void startRestore(final Instrumentation inst, final AgentConfig cfg) {
        // 【修626-R】总闸关闭 ⇒ **不启动兜底解封**（用户指令：取消 451 豁免名单）。
        //   否则它会反过来把我们刚封上的类"顶回原 jar 字节"。
        try {
            if (cfg != null && !cfg.heldExempt) {
                AgentLog.info("[修626-R 451 豁免】总闸=关（heldExempt=false）⇒ 豁免匹配/宽限期/兜底解封 全部停用");
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (true) {
                        // 【修455】名单刚到 ⇒ 不睡，立刻跑一轮解封
                        if (!restoreNow) {
                            try {
                                Thread.sleep(10000L); // 【修455】30s→10s（解封要快）
                            } catch (InterruptedException ie) {
                                return;
                            }
                        } else {
                            restoreNow = false;
                        }
                        try {
                            if (!TBAgent.gameReadyConfirmed() || empty() || cfg == null || inst == null) {
                                continue;
                            }
                            List<String> names = new ArrayList<String>(cfg.sealClasses);
                            for (int i = 0; i < names.size(); i++) {
                                String cn = names.get(i);
                                if (cn == null || cn.length() == 0) {
                                    continue;
                                }
                                // 【修455】不再依赖读 jar（FCL 环境里 codeSource 常常读不到 ⇒ 上次解封静默失败）：
                                //   解封 = “把类名从封印名单里摘掉 + retransform”。
                                //   retransform 时 transformer 收到的是**原始字节**，而 `cfg.sealClasses` 里已无它
                                //   ⇒ 不会再走整类封印；`SealGate` 也会按豁免判据放行 ⇒ 一定是解封方向。
                                Class<?> c = findLoaded(inst, cn);
                                if (c == null) {
                                    cfg.sealClasses.remove(cn); // 没加载：直接从名单摘掉即可
                                    continue;
                                }
                                // 【修638】统一闸门（见 LoadedIndex.retransformAllowed）
                                if (!LoadedIndex.retransformAllowed(c)) {
                                    AgentLog.count("retransformBlocked:heldExempt");
                                    cfg.sealClasses.remove(cn);
                                    continue;
                                }
                                try {
                                    BaneTransformer.enterSelfTransform();
                                    inst.retransformClasses(c);
                                    cfg.sealClasses.remove(cn);
                                    unsealed++;
                                    AgentLog.info("[修451 解封] " + cn.replace('/', '.')
                                            + " 属于“玩家在用的物品 mod” ⇒ 已用原 jar 字节顶回并移出封印名单");
                                } catch (Throwable t2) {
                                    ErrWatch.report("heldExemptRestore", t2);
                                } finally {
                                    BaneTransformer.exitSelfTransform();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }, "terminalbane-held-exempt");
            t.setDaemon(true);
            t.start();
            AgentLog.info("[修451 豁免] 兜底解封已接线（每 30s；仅对“玩家在用物品 mod”的已封印类动手）");
        } catch (Throwable t) {
            ErrWatch.report("heldExemptStart", t);
        }
    }

    private static Class<?> findLoaded(Instrumentation inst, String slashName) {
        try {
            Class<?>[] all = inst.getAllLoadedClasses();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null) {
                    continue;
                }
                // 【CR85z 2026-10-24】跳过"我方隔离校验副本"：解封要对**真类** retransform，
                //   对副本动手等于空转，还会把 cfg 里的封印名单提前摘掉（下次真类就解不开了）。
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                String n = c.getName();
                if (n != null && n.replace('.', '/').equals(slashName)) {
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 从该类的来源（jar / 目录）读原字节。 */
    private static byte[] readJarBytes(Instrumentation inst, String slashName) {
        try {
            Class<?> c = findLoaded(inst, slashName);
            if (c == null) {
                return null;
            }
            java.security.CodeSource cs = c.getProtectionDomain() == null ? null : c.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            File f = new File(cs.getLocation().toURI());
            String entry = slashName + ".class";
            if (f.isDirectory()) {
                File cf = new File(f, entry);
                if (!cf.isFile()) {
                    return null;
                }
                return readAll(new java.io.FileInputStream(cf));
            }
            java.util.zip.ZipFile zf = new java.util.zip.ZipFile(f);
            try {
                java.util.zip.ZipEntry ze = zf.getEntry(entry);
                if (ze == null) {
                    return null;
                }
                return readAll(zf.getInputStream(ze));
            } finally {
                try {
                    zf.close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in) {
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            return bo.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}