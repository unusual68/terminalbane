package com.terminalbane.agent;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.lang.instrument.Instrumentation;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * 【修386 · 红队第十二轮 W43＋W44】第三方 coremod / 服务「注册表」实名检测。
 *
 * <p><b>为什么要它（上一轮审计发现的盲区）</b>：修304 的「第三方 ASM 补丁器」判据看的是
 * **ASM 类形状**（ClassWriter/ClassVisitor 用法）；可外部模组走的是 **coremod 服务注册**
 * （日志：`当前服务列表: [mixin, fml, othermod_coremod_api]` + 13 个
 * `Registered transformer: …`），于是修304 每局都写「已加载类里未命中第三方 ASM 补丁器（0 个）」
 * ——**它明明注册了 14 个 transformer，我们却一个都没实名**。
 *
 * <p><b>刀法（纯读，零改写）</b>：遍历 {@code Instrumentation.getAllLoadedClasses()}，对每个类
 * **只看名字**地递归检查「接口/父类名里是否出现」下面这些形态（**不加载任何新类、不初始化**）：
 * {@code ILaunchPluginService}／{@code ITransformationService}／{@code IClassTransformer}／
 * {@code IFMLLoadingPlugin}／{@code IModLanguageProvider}。命中且来源是第三方（
 * {@link ClassOrigin}）⇒ 记一笔实名条目。
 *
 * <p><b>W44 一并解决</b>：判据是**形态名而不是具体类名**，所以对手**改名/fork 自己的
 * transformer 也躲不掉**（这正对着它 {@code JavassistOperationTransformer} 里那条
 * “检测 fork Javassist 路径”的同款思路——对称）。
 *
 * <p>产物：台账文件 {@code terminalbane-coremod-registry.txt}（每局覆盖写，实名+来源），
 * 摘要行走 agent 统计（供 mod 侧【3/6 agent】行展示）。
 */
public final class CoremodRegistry {

    private static final String FILE = "terminalbane-coremod-registry.txt";
    private static final String[] SHAPES = {
            "ILaunchPluginService", "ITransformationService", "IClassTransformer",
            "IFMLLoadingPlugin", "IModLanguageProvider", "IClassTransformer",
    };

    private static volatile String summary = "coremod注册表=未扫描";
    private static volatile int found;

    /**
     * 【20261227 性能】class → 是否命中 coremod/service 形态 的每类缓存。
     * <p>旧实现每 180s 对全部已加载类重新 {@code getInterfaces()} 并逐层爬父类，等于每次扫描都分配
     * 数万个小数组与 String 比较；GC 观测到 coremod-watch 周期分配峰 51MB/s，正好落在掉帧窗口。
     * 类的接口/父类在定义后不会改变 ⇒ 用 {@link ClassValue} 缓存一次即可（弱引用随类卸载，不泄漏）。
     */
    private static final ClassValue<Boolean> SHAPE_CACHE = new ClassValue<Boolean>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return Boolean.valueOf(shapeHit(type));
        }
    };

    private CoremodRegistry() {
    }

    /** 只按名字判形态（绝不 Class.forName 新类、绝不初始化）。 */
    private static boolean shapeHit(Class<?> c) {
        try {
            Class<?> cur = c;
            int guard = 0;
            while (cur != null && guard++ < 40) {
                for (Class<?> itf : cur.getInterfaces()) {
                    if (itf == null) {
                        continue;
                    }
                    String n = itf.getName();
                    for (String s : SHAPES) {
                        if (n.contains(s)) {
                            return true;
                        }
                    }
                }
                cur = cur.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 扫描一轮：实名列出「谁在改写原版」。 */
    public static void scan(Instrumentation inst) {
        try {
            if (inst == null) {
                summary = "coremod注册表=无 Instrumentation";
                return;
            }
            Class<?>[] all = inst.getAllLoadedClasses();
            List<String> rows = new ArrayList<String>();
            for (Class<?> c : all) {
                try {
                    if (c == null || c.isArray() || c.isPrimitive()) {
                        continue;
                    }
                    String name = c.getName();
                    if (name.startsWith("com.terminalbane.") || name.startsWith("net.minecraft.")
                            || name.startsWith("net.minecraftforge.") || name.startsWith("cpw.mods.")
                            || name.startsWith("java.") || name.startsWith("javax.")
                            || name.startsWith("jdk.") || name.startsWith("sun.")) {
                        continue;
                    }
                    if (!SHAPE_CACHE.get(c).booleanValue()) {
                        continue;
                    }
                    String origin = "";
                    try {
                        java.security.ProtectionDomain pd = c.getProtectionDomain();
                        origin = ClassOrigin.codeSource(pd);
                    } catch (Throwable ignored) {
                    }
                    rows.add(name + "  ←  " + origin);
                } catch (Throwable ignored) {
                }
            }
            found = rows.size();
            // 台账文件（覆盖写：实名表 + 时间戳）
            try {
                File f = StateDir.file(FILE);
                PrintWriter w = new PrintWriter(new FileWriter(f));
                w.println("# TerminalBane coremod/服务注册表（修386-W43；形态名判据，改名的也躲不掉）");
                w.println("time=" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()));
                w.println("shapes=" + String.join(",", SHAPES));
                w.println("count=" + found);
                for (String r : rows) {
                    w.println("registry=" + r);
                }
                w.close();
            } catch (Throwable ignored) {
            }
            summary = found == 0 ? "coremod注册表=0（无第三方服务注册者）" : "coremod注册表=" + found + " 个";
            if (found > 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < rows.size() && i < 8; i++) {
                    if (sb.length() > 0) {
                        sb.append(" ｜ ");
                    }
                    sb.append(rows.get(i));
                }
                if (TBAgent.liveCfg() == null || TBAgent.liveCfg().coremodRegistryLog) { // 【车45BJ ·修554】开关：关掉后只写台账文件、不刷日志
                    AgentLog.throttled("coremod386", "[修386-W43 coremod 注册表] 实名到 " + found
                            + " 个第三方 coremod/服务/transformer 实现者：" + sb
                            + "（判据=形态名，改名/fork 免疫；台账 " + FILE + "）");
                }
            }
        } catch (Throwable t) {
            summary = "coremod注册表=扫描失败";
        }
    }

    /** 摘要行（进 agent 统计）。 */
    public static String summaryLine() {
        return summary;
    }

    /** 命中数。 */
    public static int count() {
        return found;
    }
}