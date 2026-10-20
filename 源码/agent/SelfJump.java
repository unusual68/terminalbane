package com.terminalbane.agent;

import java.io.File;
import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 【第32轮修254】自跳服务识别（启动链保护）。
 * <p>判据（零 mod 名单）：mods 目录的 jar 里带
 * {@code META-INF/services/cpw.mods.modlauncher.api.ITransformationService} 条目 ——
 * 它经 ModLauncher 自跳注入，是「把游戏装起来的一环」（方法论 #2：对手 mod 与启动链一环可以是同一个类）。
 * <p>用途：{@link BaneTransformer} 在 <b>启动期</b>（world 未就绪）一律不改写这些 jar 的任何类——
 * 实战教训（修254 起因=闪退）：永爱 2.2-fix3 的 {@code UnsafeUtil.<clinit>} 被我方反射链哑火 + 伪仪器封印
 * 连锁炸死（NPE「Cannot read the array length」）⇒ ModLauncher {@code onInitialize} 抛异常 ⇒
 * OpenJDK exit 1 闪退。铁律：启动器层永不当对手处理；<b>就绪后照打</b>（攻防恢复，
 * 与修61「启动期绝不动原版类」同款模式）。
 */
public final class SelfJump {

    /** 自跳服务 jar 的文件名（小写）。 */
    private static final Set<String> JARS = ConcurrentHashMap.newKeySet();

    /** 【修255】自跳 jar 内全部类名（斜杠小写，去 .class 后缀）——按类名判，不依赖 codeSource 路径。 */
    private static final Set<String> CLASSES = ConcurrentHashMap.newKeySet();
    /** 启动期被豁免（未改写）的类数（体检/汇总用）。 */
    static volatile int skipped = 0;

    private SelfJump() {
    }

    /** 名单快照（审计日志用）。 */
    public static Set<String> jars() {
        return Collections.unmodifiableSet(JARS);
    }

    /** 扫 mods 目录：jar 里带 ITransformationService 条目 ⇒ 记名（幂等，可重复调）。 */
    public static void scan(File modsDir) {
        try {
            File[] files = modsDir == null ? null : modsDir.listFiles();
            if (files == null) {
                return;
            }
            for (File f : files) {
                try {
                    String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                    if (!n.endsWith(".jar") || n.endsWith(".disabled")) {
                        continue;
                    }
                    ZipFile zf = new ZipFile(f);
                    try {
                        ZipEntry e = zf.getEntry("META-INF/services/cpw.mods.modlauncher.api.ITransformationService");
                    if (e != null) {
                        // 【修255】扫 jar 存全部类名（斜杠小写）→ isInfraClass 按类名判，不依赖路径编码
                        int before = CLASSES.size();
                        java.util.Enumeration<? extends ZipEntry> en = zf.entries();
                        while (en.hasMoreElements()) {
                            ZipEntry ce = en.nextElement();
                            String cn = ce.getName();
                            if (cn.endsWith(".class") && !ce.isDirectory()) {
                                CLASSES.add(cn.substring(0, cn.length() - 6).toLowerCase(java.util.Locale.ROOT));
                            }
                        }
                        if (JARS.add(n)) {
                            AgentLog.info("[自跳豁免] " + f.getName() + " 带 ITransformationService（启动链一环）"
                                    + "⇒ 启动期一律不改写它的类（就绪后照打，保启动不保它）"
                                    + "｜类名清单 " + (CLASSES.size() - before) + " 条");
                        }
                    }
                    } finally {
                        try {
                            zf.close();
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修255】这个类名（斜杠形式）在不在自跳 jar 的类名清单里（按类名判，不依赖 codeSource）。 */
    public static boolean isInfraClass(String slashName) {
        try {
            if (CLASSES.isEmpty() || slashName == null || slashName.isEmpty()) {
                return false;
            }
            return CLASSES.contains(slashName.toLowerCase(java.util.Locale.ROOT));
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 类名清单条数（日志/体检用）。 */
    public static int classCount() {
        return CLASSES.size();
    }

    /**
     * 这个类的来源是不是自跳服务 jar（= 启动链一环）。
     * <p>【修255】坑 16：codeSource URL 里中文/空格是 %编码（{@code !%E6%B0%B8%E7%88%B1…fix3%20crk.jar%23117!/}）
     * ⇒ raw contains=False / decoded contains=True ⇒ 必须先 {@code URLDecoder.decode} 再匹配（双保险之二，
     * 主判据是 {@link #isInfraClass}）。
     */
    public static boolean isInfraSource(ProtectionDomain pd) {
        try {
            if (JARS.isEmpty()) {
                return false;
            }
            String src = ClassOrigin.codeSource(pd);
            if (src.isEmpty()) {
                return false;
            }
            try {
                src = java.net.URLDecoder.decode(src, "UTF-8");
            } catch (Throwable ignored) {
            }
            String srcLower = src.toLowerCase(java.util.Locale.ROOT);
            for (String jar : JARS) {
                if (srcLower.contains(jar)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}