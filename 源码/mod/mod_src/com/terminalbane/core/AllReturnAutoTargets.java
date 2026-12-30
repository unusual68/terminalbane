package com.terminalbane.core;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import net.minecraft.world.entity.Entity;

/**
 * 【修922】**全返回目标自动填表**（把"手写类名"换成"结构索引自动推荐"）。
 *
 * <p>背景：agent 的「结构全返回」（`allReturnStructural` + `structuralTargets`）能让命中类里的
 * void/boolean 方法一律返回默认值——很好用，但 `structuralTargets` 要人手写类名，
 * 而且写错/写短会误伤框架类。
 *
 * <p>做法（全部与模组名无关）：
 * <ol>
 *   <li>从 {@link com.terminalbane.core.ledger.ModuleIndex} 取该实体所在 jar 的结构索引；</li>
 *   <li>候选 = "带钩子的类 + 实体自身的类 + 其到框架边界前的父类"；</li>
 *   <li>过滤：框架前缀（原版/Forge/JDK/库/启动器/我方）一律剔除；</li>
 *   <li>去重、上限 {@value #MAX}，用**完整类名**做子串（比短前缀安全得多）；</li>
 *   <li>只**写名单**，不替你打开总开关（`allReturnStructural` 仍由你决定）。</li>
 * </ol>
 * 写入优先走客户端桥（`AgentBridge.setStructuralTargets`，可热更），失败则直接写 agent 属性文件（重启生效）。
 */
public final class AllReturnAutoTargets {

    private static final int MAX = 6;
    private static final Set<String> DONE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final Set<String> FRAMEWORK = Set.of(
            "net.minecraft.", "net.minecraftforge.", "cpw.mods.", "com.mojang.", "org.lwjgl.",
            "com.google.", "io.netty.", "org.spongepowered.", "oshi.", "it.unimi.",
            "mio.", "com.tungsten.", "kotlin.", "org.jetbrains.", "java.", "jdk.", "sun.",
            "com.terminalbane.");
    private static final java.util.concurrent.atomic.AtomicLong FILLED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private AllReturnAutoTargets() {
    }

    /** 由 {@code LedgerRegistry} 在"确实动过这个外部目标"后调用；每 jar 只做一次。 */
    public static void consider(Entity target) {
        try {
            if (target == null || !BaneConfig.allReturnAutoTargets) {
                return;
            }
            // 【20261225 · 全局开关约定】全局自动全返回开着时（控制器右键/G 键 allReturnEnabled、软空壳 echoSoftShell，
            //   或 agent 运行期 allReturnAuto=true）不做自动填表：
            //   ① 全局 auto 已覆盖全部外部模组类，不需要再按 jar 填表；
            //   ② 自动把目标类写进 structuralTargets 会让“纯自动目标”变成“显式目标”，从而绕过 agent
            //      OverrideStripper 的“自动目标不剥 getHealth/setHealth/isDeadOrDying/isAlive 读血/判死覆写”护栏
            //      （2026-12-25 04:00 局 BossEntity 健康覆写被剥 ⇒ 新放出生物 0 血的教训）。
            //   用户显式左键登记（AllReturnActions.apply）不受影响。
            if (BaneConfig.allReturnEnabled || BaneConfig.echoSoftShell || agentAutoGlobalActive()) {
                return;
            }
            if (isFramework(target.getClass().getName())) {
                return;   // 【修1105】原版目标无可自动填的第三方类；避免 ModuleIndex 扫整个 client jar（4.6s 停摆）
            }
            String dir = com.terminalbane.core.ledger.ModuleIndex.jarOf(target.getClass());
            if (dir == null || DONE.contains(dir)) {
                return;
            }
            // 自家 jar / 原版包直接跳过
            String own = com.terminalbane.core.ledger.ModuleIndex.jarOf(
                    com.terminalbane.TerminalBaneMod.class);
            if (own != null && own.equals(dir)) {
                return;
            }
            Set<String> picks = candidates(target);
            if (picks.isEmpty()) {
                return;
            }
            String joined = String.join(",", picks);
            boolean ok = writeViaBridge(joined) || writeFile(joined);
            DONE.add(dir);
            if (ok) {
                FILLED.incrementAndGet();
            }
            last = new java.io.File(dir).getName() + "→" + picks.size();
            GuardEvents.reportThrottled("autoAllReturn:" + dir,
                    "[修922 全返回目标] 已自动填表（" + (ok ? "已写入" : "写入失败") + "）｜jar="
                            + new java.io.File(dir).getName() + "｜targets=" + joined
                            + (writeViaBridge(joined) ? "（运行期热更）" : "（重启生效）")
                            + "｜总开关仍由你决定：allReturnStructural");
            try {
                ActionLedger.cause("修922 全返回目标", "自动填表", joined);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        } catch (Throwable t) {
            SilentWatch.note("AllReturnAutoTargets.consider", t);
        }
    }

    /** 【20261225】agent 运行期 allReturnAuto 是否开着（反射读 AgentBridge.runtimeValue，避免硬加载 client 类）。 */
    private static boolean agentAutoGlobalActive() {
        try {
            Class<?> bridge = Class.forName("com.terminalbane.client.AgentBridge");
            Object v = bridge.getMethod("runtimeValue", String.class, String.class)
                    .invoke(null, "allReturnAuto", "false");
            return "true".equalsIgnoreCase(String.valueOf(v));
        } catch (Throwable t) {
            return false;
        }
    }

    private static Set<String> candidates(Entity target) {
        Set<String> out = new LinkedHashSet<String>();
        try {
            for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                String n = c.getName();
                if (isFramework(n)) {
                    break;   // 到框架边界就停
                }
                out.add(n);
                if (out.size() >= MAX) {
                    return out;
                }
            }
            com.terminalbane.core.ledger.ModuleIndex.JarModel jm =
                    com.terminalbane.core.ledger.ModuleIndex.of(target);
            if (jm != null) {
                for (com.terminalbane.core.ledger.ModuleIndex.ClassModel cm : jm.classes) {
                    if (out.size() >= MAX) {
                        break;
                    }
                    if (cm.name == null || isFramework(cm.name) || cm.hooks.isEmpty()) {
                        continue;
                    }
                    out.add(cm.name);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("AllReturnAutoTargets.candidates", t);
        }
        return out;
    }

    private static boolean isFramework(String n) {
        if (n == null) {
            return true;
        }
        String s = n.toLowerCase(Locale.ROOT);
        for (String p : FRAMEWORK) {
            if (s.startsWith(p.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** 客户端桥（可选；服务端环境没有这个类就返回 false）。 */
    private static boolean writeViaBridge(String joined) {
        try {
            Class<?> bridge = Class.forName("com.terminalbane.client.AgentBridge");
            java.lang.reflect.Method m = bridge.getMethod("setStructuralTargets", String.class);
            m.invoke(null, joined);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 直接写 agent 属性文件（重启生效）。 */
    /**
     * 【修923】写 agent 属性文件必须**字节级、ASCII、原地替换**。
     *
     * <p>血案：旧实现用 `Files.readAllLines`（UTF-8）读 + `Files.write` 整文件重写 ⇒
     * agent 侧 `Properties.load(InputStream)` 是按 **ISO-8859-1** 读的，中文注释会被改写、
     * 非 ASCII 值会变乱码，严重时整份配置被判脏而回退默认。
     * 现在：按字节找 `structuralTargets=` 那一行，只替换该行（内容纯 ASCII），其余字节原样不动。
     */
    private static boolean writeFile(String joined) {
        try {
            java.nio.file.Path path = java.nio.file.Paths.get("/sdcard/FCL/terminalbane-agent.properties");
            if (!java.nio.file.Files.isRegularFile(path)) {
                return false;
            }
            byte[] old = java.nio.file.Files.readAllBytes(path);
            String text = new String(old, java.nio.charset.StandardCharsets.ISO_8859_1);
            String want = "structuralTargets=" + joined;
            int at = text.indexOf("structuralTargets=");
            String updated;
            if (at >= 0) {
                int lineEnd = text.indexOf('\n', at);
                if (lineEnd < 0) {
                    lineEnd = text.length();
                }
                updated = text.substring(0, at) + want + text.substring(lineEnd);
            } else {
                updated = text + (text.endsWith("\n") ? "" : "\n") + want + "\n";
            }
            // 只有 ASCII 才允许落盘（joined 全是类名，天然 ASCII）
            byte[] out = updated.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            java.nio.file.Files.write(path, out);
            return true;
        } catch (Throwable t) {
            SilentWatch.note("AllReturnAutoTargets.writeFile", t);
            return false;
        }
    }

    public static String line() {
        return "全返回自动目标=已填" + FILLED.get() + "（末次 " + last + "）";
    }
}
