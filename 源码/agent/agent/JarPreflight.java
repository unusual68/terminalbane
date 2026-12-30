package com.terminalbane.agent;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 【修626-BB · 2026-10-11】**开箱自检**：在 FML 之前逐个检查 jar 的 {@code META-INF/mods.toml}。
 *
 * <p><b>为什么需要</b>：实机崩溃是 FML 的表层报错 ——
 * {@code InvalidModFileException: Missing ModLoader in file (forge-1.20.1-47.4.20-universal.jar)}
 * 接着 {@code IllegalStateException: Failed to find system mod: minecraft}。这类崩溃**报的是"找不到 minecraft"**
 * （间接），排查要翻栈、还要猜是哪个 jar。而我们的 javaagent 在 **premain** 就跑 ⇒ 可以**先一步**
 * 把每个 jar 的 mods.toml 状态查清并**点名**，于是同类崩溃一眼定位。
 *
 * <p>检查项（**全部只读**，绝不改 jar）：① 有没有 {@code META-INF/mods.toml}；
 * ② 里面有没有 {@code modLoader} / {@code [[mods]]}；③ zip 本身读不读得开。
 *
 * <p>开关 {@code jarPreflight}（默认开）；台账 tag {@code jarPreflight}。
 */
final class JarPreflight {

    private static final long MAX_JAR = 64L * 1024 * 1024;
    private static final int MAX_JARS = 400;
    private static final long MAX_MS = 25000L;
    private static volatile boolean started = false;

    private JarPreflight() {
    }

    static void startOnce(final AgentConfig cfg) {
        if (started) {
            return;
        }
        started = true;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(1500L);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                    try {
                        scan(cfg);
                    } catch (Throwable t2) {
                        AgentLog.warn("[修626-BB 开箱自检] 扫描异常：" + t2);
                    }
                }
            }, "terminalbane-jarpreflight");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    private static void scan(AgentConfig cfg) {
        long t0 = System.currentTimeMillis();
        String mods = cfg == null || cfg.modsDir == null || cfg.modsDir.length() == 0
                ? "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/mods" : cfg.modsDir;
        List<File> jars = new ArrayList<File>();
        collect(new File(mods), jars, 0);
        // Forge / FML 自己的库（崩溃点就在这里，必须查）
        File gameDir = new File(mods).getParentFile();       // .../1.20.1-Forge580
        if (gameDir != null) {
            collect(new File(gameDir.getParentFile(), "libraries/net/minecraftforge"), jars, 0);
            collect(new File(gameDir, "1.20.1-Forge580.jar"), jars, 0);
        }
        int bad = 0;
        int ok = 0;
        for (int i = 0; i < jars.size() && i < MAX_JARS; i++) {
            if (TrustedClock.monoMillis() - t0 > MAX_MS) {
                AgentLog.info("[修626-BB 开箱自检] 到时间上限，已查 " + (ok + bad) + " 个 jar（余下未查）");
                break;
            }
            File j = jars.get(i);
            String verdict = check(j);
            if (verdict == null) {
                ok++;
            } else {
                bad++;
                AgentLog.warn("[修626-BB 开箱自检] ★问题 jar★ " + j.getName() + "（" + j.getAbsolutePath()
                        + "，" + j.length() + "B）⇒ " + verdict);
                ActionLedger.record("jarPreflight", j.getAbsolutePath() + "｜" + verdict);
            }
        }
        AgentLog.info("[修626-BB 开箱自检] 完成：检查 " + (ok + bad) + " 个 jar（其中「问题」" + bad
                + " 个），用时 " + (System.currentTimeMillis() - t0) + " ms");
        if (bad > 0) {
            AgentLog.warn("[修626-BB 开箱自检] 若 FML 报 \"" + "Missing ModLoader" + "\" 或 \"Failed to find system mod\"，"
                    + "问题就在上面点名的 jar 里 —— 重装/修复那个库（FCL：版本 → 修复 Forge），"
                    + "或把对应的 mod jar 移出 mods 目录");
        }
    }

    private static void collect(File f, List<File> out, int depth) {
        try {
            if (f == null || depth > 6 || out.size() >= MAX_JARS) {
                return;
            }
            if (f.isFile()) {
                if (f.getName().toLowerCase(Locale.ROOT).endsWith(".jar") && f.length() <= MAX_JAR) {
                    out.add(f);
                }
                return;
            }
            File[] fs = f.listFiles();
            if (fs == null) {
                return;
            }
            for (int i = 0; i < fs.length; i++) {
                collect(fs[i], out, depth + 1);
            }
        } catch (Throwable ignored) {
        }
    }

    /** @return null = 正常；否则返回问题描述。 */
    private static String check(File jar) {
        ZipFile zf = null;
        try {
            zf = new ZipFile(jar);
            ZipEntry entry = null;
            try {
                entry = zf.getEntry("META-INF/mods.toml");
            } catch (Throwable ignored) {
            }
            if (entry == null) {
                return "没有 META-INF/mods.toml（不是 Forge mod jar，或打包不全）";
            }
            String text;
            InputStream in = zf.getInputStream(entry);
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) {
                    bos.write(b, 0, n);
                }
                text = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            String low = text.toLowerCase(Locale.ROOT);
            boolean hasLoader = low.contains("modloader");
            boolean hasMods = low.contains("[[mods]]") || low.contains("modid");
            if (!hasLoader) {
                return "mods.toml 存在（" + text.length() + " 字符）但**没有 modLoader 行**"
                        + (hasMods ? "（有 modid，" : "（连 modid 也没有，") + "多半被工具重打包时丢字段）";
            }
            return null;
        } catch (Throwable t) {
            return "**读不开这个 jar**：" + t.getClass().getSimpleName() + " " + t.getMessage();
        } finally {
            if (zf != null) {
                try {
                    zf.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
