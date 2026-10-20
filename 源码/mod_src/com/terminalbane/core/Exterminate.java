package com.terminalbane.core;

import com.terminalbane.client.AgentBridge;
import com.terminalbane.client.SuspectsBoard;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;

import java.io.File;
import java.io.FileWriter;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EL · 修601】<b>除根编排（Exterminate）</b>——赛道A。
 *
 * <p>把散在多页多项的“除根”操作编排成一份 <b>7 链除根单</b>，对点名根包逐项执行并留证：
 * <ol>
 *   <li>①点名（agent 范围）：根包追加进 {@code drillTargets}（agent 10 秒内热重载）；</li>
 *   <li>②类封印（seal 系列）：根包前缀（斜杠、带尾斜杠）追加进 agent {@code sealClasses}
 *       ——<b>全类封印 = L4 人按</b>（本动作由「一键除根」按钮触发，即人按）；</li>
 *   <li>③收/出包闸：覆盖链（收包闸按在案根 inCaseRoots ＋ 出包对偶，自动生效）；</li>
 *   <li>④渲染链封：覆盖链（agent RenderChainSeal，全局链 + 点名范围推导）；</li>
 *   <li>⑤命令名封：覆盖链（true 解锁 ＋ commandGuard 危险命令守卫）；</li>
 *   <li>⑥类型清场＋禁再生：把根包下已注册的实体类型逐个拉进 {@code TypePurge} 清场；</li>
 *   <li>⑦跨局登记：根包写进 {@code StoreSentinel} 持久档案（30 天，防复发）。</li>
 * </ol>
 *
 * <p><b>复活源自动点名</b>（默认只建议）：在“重新加入/客户端加入被拒”的闸口拍首个非框架来源帧 ⇒
 * 自动生成一条 <b>「建议点名·复活源」</b> 嫌疑（含真身类名 ＋ via 帧 ＋ loader 链），去重交给
 * {@link SuspectsFile}（同 source+root 60s）；人按「一键采纳全部建议」才进入点名。
 *
 * <p><b>撤单</b>：移除点名 ＋ 解封类；<b>跨局登记保留</b>（防复发）。开关：{@code exterminate}。
 */
public final class Exterminate {

    /** 台账（逐链一行）。 */
    public static final String LOG_PATH = "/storage/emulated/0/FCL/terminalbane-exterminate.log";

    public static final AtomicLong RUNS = new AtomicLong();
    public static final AtomicLong REVOKES = new AtomicLong();
    public static final AtomicLong REVIVER_SUGGESTS = new AtomicLong();

    private static volatile String lastRoot = "";
    /** 【修603】最近除根单栈（≤8）：撤单可连按逐条撤。 */
    private static final java.util.ArrayDeque<String> RECENT = new java.util.ArrayDeque<String>();

    private Exterminate() {
    }

    /** 一键除根：7 链逐项“做/覆盖/跳过”，逐项一行台账；返回给聊天栏的摘要。 */
    public static String execute(String slashRoot) {
        try {
            // 【修603】调用者验证：只认本域（拦“借刀改封印面”）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.Exterminate")) {
                CallerGuard.report("Exterminate.execute", "");
                return "[除根] 拒绝：非本域调用";
            }
            if (!BaneConfig.exterminate) {
                return "[除根] 总开关关闭（exterminate=false）";
            }
            String root = norm(slashRoot);
            if (root.isEmpty()) {
                return "[除根] 根包为空（需要在嫌疑条目上按）";
            }
            lastRoot = root;
            pushRecent(root);
            RUNS.incrementAndGet();
            long now = TrustedClock.monoMillis();
            ledger(now + "|执行|" + root + "|开始");

            // ① 点名（agent 范围）
            String c1;
            try {
                int n = SuspectsBoard.addDrill(root);
                c1 = n > 0 ? "已点名（新增）" : "已点名（在案）";
            } catch (Throwable t) {
                c1 = "失败";
            }
            ledger(now + "|链1点名|" + root + "|" + c1);

            // ② 类封印（sealClasses 前缀式；全类封印 = 本按钮即“人按”）
            String c2;
            try {
                String cur = AgentBridge.sealClasses();
                if (cur == null) {
                    cur = "";
                }
                String key = root.endsWith("/") ? root : root + "/";
                if (cur.replace(" ", "").indexOf(key) >= 0) {
                    c2 = "已在 sealClasses（前缀在案）";
                } else if (cur.length() > 1800) {
                    c2 = "跳过（sealClasses 名单过长）";
                } else {
                    String nv = cur.trim().isEmpty() ? key : (cur.trim() + "," + key);
                    AgentBridge.setSealClasses(nv);
                    AgentBridge.flush();
                    c2 = "已加入 sealClasses 前缀（重启后对新加载类生效）";
                }
            } catch (Throwable t) {
                c2 = "失败";
            }
            ledger(now + "|链2类封印|" + root + "|" + c2);

            // ③④⑤ 覆盖链（记录即“覆盖”，不加刀）
            String c3 = "覆盖：收包闸按在案根（inCaseRoots）＋出包对偶";
            String c4 = "覆盖：agent RenderChainSeal（全局链，点名范围推导）";
            String c5 = "覆盖：true（解锁）＋commandGuard（危险命令）";
            ledger(now + "|链3包闸|" + root + "|" + c3);
            ledger(now + "|链4渲染链|" + root + "|" + c4);
            ledger(now + "|链5命令面|" + root + "|" + c5);

            // ⑥ 类型清场＋禁再生
            String c6;
            try {
                int k = sweepTypes(root);
                c6 = k > 0 ? ("已拉入类型清场 ×" + k) : "无匹配实体类型（或 typeConsecrate 关）";
            } catch (Throwable t) {
                c6 = "失败";
            }
            ledger(now + "|链6类型清场|" + root + "|" + c6);

            // ⑦ 跨局登记
            String c7;
            try {
                StoreSentinel.persistType(root, 30L * 24L * 3600L * 1000L);
                c7 = "已写跨局档案（30 天，防复发）";
            } catch (Throwable t) {
                c7 = "失败";
            }
            ledger(now + "|链7跨局|" + root + "|" + c7);

            return "[除根] " + root + "：①" + c1 + "；②" + c2 + "；⑥" + c6 + "；⑦跨局登记 ✓（③④⑤ 覆盖链）｜台账 FCL/terminalbane-exterminate.log";
        } catch (Throwable t) {
            return "[除根] 执行失败（看 FCL/terminalbane-exterminate.log）";
        }
    }

    /** 撤单：移除点名 ＋ 解封类；跨局登记保留（防复发）。 */
    public static String revokeLast() {
        try {
            // 【修603】调用者验证：只认本域
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.Exterminate")) {
                CallerGuard.report("Exterminate.revokeLast", "");
                return "[除根] 拒绝：非本域调用";
            }
            if (!BaneConfig.exterminate) {
                return "[除根] 总开关关闭";
            }
            String root = null;
            try {
                synchronized (RECENT) {
                    root = RECENT.peekLast();
                }
            } catch (Throwable ignored) {
            }
            if (root == null || root.isEmpty()) {
                root = lastRoot;
            }
            if (root == null || root.isEmpty()) {
                return "[除根] 没有可撤的除根单（可撤栈已空）";
            }
            REVOKES.incrementAndGet();
            String dot = root.replace('/', '.');
            String key = root.endsWith("/") ? root : root + "/";
            try {
                String cur = AgentBridge.get("drillTargets", "");
                if (cur != null) {
                    StringBuilder sb = new StringBuilder();
                    for (String t : cur.split(",")) {
                        String x = t.trim();
                        if (x.isEmpty() || x.equalsIgnoreCase(dot)) {
                            continue;
                        }
                        if (sb.length() > 0) {
                            sb.append(',');
                        }
                        sb.append(x);
                    }
                    AgentBridge.setString("drillTargets", sb.toString());
                    AgentBridge.flush();
                }
            } catch (Throwable ignored) {
            }
            try {
                String cur = AgentBridge.sealClasses();
                if (cur != null) {
                    StringBuilder sb = new StringBuilder();
                    for (String t : cur.split(",")) {
                        String x = t.trim();
                        if (x.isEmpty() || x.equals(key) || x.equals(root)) {
                            continue;
                        }
                        if (sb.length() > 0) {
                            sb.append(',');
                        }
                        sb.append(x);
                    }
                    AgentBridge.setSealClasses(sb.toString());
                    AgentBridge.flush();
                }
            } catch (Throwable ignored) {
            }
            try {
                synchronized (RECENT) {
                    RECENT.remove(root);
                }
                if (root.equals(lastRoot)) {
                    lastRoot = "";
                }
            } catch (Throwable ignored) {
            }
            ledger(TrustedClock.monoMillis() + "|撤单|" + root + "|已移除点名/解封（跨局登记保留）");
            int left = 0;
            try {
                synchronized (RECENT) {
                    left = RECENT.size();
                }
            } catch (Throwable ignored) {
            }
            return "[除根] 已撤单：" + root + "（点名/封印已移除；跨局登记保留，防复发；剩余可撤 " + left + " 条，可连按）";
        } catch (Throwable t) {
            return "[除根] 撤单失败";
        }
    }

    /** 【复活源自动点名】在三处“拒绝重新加入”闸口被调用：拍首个非框架来源帧 ⇒ 建议（去重）。 */
    public static void noteReviver(Entity e) {
        try {
            // 【修603】调用者验证：只认本域（拦“借笔投毒嫌疑板”）
            if (!CallerGuard.isInternalCaller("com.terminalbane.core.Exterminate")) {
                CallerGuard.report("Exterminate.noteReviver", "");
                return;
            }
            if (!BaneConfig.exterminate || e == null) {
                return;
            }
            String entCls = e.getClass().getName();
            String via = firstRealFrame();
            String root = SuspectsFile.rootOf(via);
            if (root.isEmpty()) {
                root = SuspectsFile.rootOf(entCls);
            }
            if (root.isEmpty()) {
                return;
            }
            String loader = loaderChain(e.getClass());
            REVIVER_SUGGESTS.incrementAndGet();
            SuspectsFile.note("建议点名·复活源",
                    "重加入被拦：" + shortName(entCls) + "｜via=" + shortName(via) + "｜loader=" + loader,
                    root);
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "除根=执" + RUNS.get() + "/撤" + REVOKES.get() + "/复活源" + REVIVER_SUGGESTS.get();
    }

    /** 栈上第一个“非框架、非我方”的类名（复活源/写档者定位用）。 */
    public static String firstRealFrame() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (StackTraceElement f : st) {
                if (f == null) {
                    continue;
                }
                String cn = f.getClassName();
                if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                        || cn.startsWith("com.terminalbane.") || cn.startsWith("net.minecraft.")
                        || cn.startsWith("net.minecraftforge.") || cn.startsWith("cpw.mods.")
                        || cn.startsWith("com.mojang.") || cn.startsWith("org.lwjgl.")
                        || cn.startsWith("io.netty.") || cn.startsWith("com.google.")
                        || cn.startsWith("org.spongepowered.") || cn.startsWith("it.unimi.")
                        || cn.startsWith("org.apache.") || cn.startsWith("com.ibm.")) {
                    continue;
                }
                return cn;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    // ------------------------------------------------------------------ 内部

    private static int sweepTypes(String root) {
        int n = 0;
        try {
            if (!BaneConfig.typeConsecrate) {
                return 0;
            }
            String dot = root.replace('/', '.');
            for (EntityType<?> t : net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE) {
                try {
                    Class<?> c = t.getBaseClass();
                    if (c == null) {
                        continue;
                    }
                    String nm = c.getName();
                    if (!nm.startsWith(dot)) {
                        continue;
                    }
                    TypePurge.sweepType(nm, 30L * 60_000L);
                    n++;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /** 【修603】把 root 记入最近栈（去重、末尾）。 */
    private static void pushRecent(String root) {
        try {
            synchronized (RECENT) {
                RECENT.remove(root);
                RECENT.addLast(root);
                while (RECENT.size() > 8) {
                    RECENT.pollFirst();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String norm(String s) {
        try {
            if (s == null) {
                return "";
            }
            String r = s.trim().replace('.', '/');
            while (r.startsWith("/")) {
                r = r.substring(1);
            }
            while (r.endsWith("/")) {
                r = r.substring(0, r.length() - 1);
            }
            if (r.length() < 4 || !r.contains("/")) {
                return "";
            }
            String low = r.toLowerCase(java.util.Locale.ROOT);
            // 【修603】框架/原版前缀黑名单（防“借刀把封印面对准框架”）
            if (low.startsWith("com/terminalbane") || low.startsWith("net/minecraft")
                    || low.startsWith("java/") || low.startsWith("javax/")
                    || low.startsWith("jdk/") || low.startsWith("sun/")
                    || low.startsWith("com/mojang") || low.startsWith("cpw/mods")
                    || low.startsWith("org/spongepowered") || low.startsWith("net/minecraftforge")
                    || low.startsWith("org/lwjgl") || low.startsWith("io/netty")
                    || low.startsWith("it/unimi") || low.startsWith("com/google")) {
                return "";
            }
            return r;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String loaderChain(Class<?> c) {
        try {
            StringBuilder sb = new StringBuilder();
            ClassLoader cl = c.getClassLoader();
            int guard = 0;
            while (cl != null && guard++ < 6) {
                String n = cl.getName();
                if (n == null || n.isEmpty()) {
                    n = cl.getClass().getSimpleName();
                }
                if (sb.length() > 0) {
                    sb.append("→");
                }
                sb.append(shortName(n));
                cl = cl.getParent();
            }
            if (sb.length() == 0) {
                sb.append("bootstrap");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String shortName(String cn) {
        try {
            if (cn == null || cn.isEmpty()) {
                return "?";
            }
            int i = cn.lastIndexOf('.');
            return i >= 0 ? cn.substring(i + 1) : cn;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void ledger(String line) {
        try {
            File f = new File(LOG_PATH);
            if (f.length() > 262144L) {
                File old = new File(LOG_PATH + ".old");
                if (old.exists()) {
                    old.delete();
                }
                f.renameTo(old);
            }
            FileWriter w = new FileWriter(f, true);
            try {
                w.write(line + "\n");
            } finally {
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }
}
