package com.terminalbane.agent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 【第32轮修219】**原生层：从"只审计"升级为"可拦"**（修213 的进阶）。
 * <p>
 * 修213 只做到**审计**（枚举 {@code /proc/self/maps} 里已映射的 .so 并按来源分级）。
 * 本类补上"拦"的两件事：
 * <ol>
 *   <li><b>进不来的路</b>（配合 DEFAULT_CALL_FIXES 的修219 规则）：
 *     第三方的 {@code System.load(绝对路径)} → 重定向到 mod 侧
 *     {@code HookBridge.tbLoad(path)}（路径判据：可写目录一律拒）；{@code Runtime.load0} /
 *     {@code ClassLoader.findNative} / JNA {@code Native.load/loadLibrary} /
 *     {@code NativeLibrary.getInstance} → 调用点哑火。⇒ <b>可写位置的 .so 进不了进程</b>。</li>
 *   <li><b>已经进来的</b>（无法卸载，但可以定性与告警）：审计命中"可写目录 / (deleted)"的已加载 .so
 *     → 记为**可疑已加载**，落日志并写盘
 *     {@value #FILE}（供 mod 侧读取 → 聊天栏/体检告警）。</li>
 * </ol>
 * 判据全是**结构性**的（路径位置 / 是否已删除），不看名字、不认 mod。宿主应用私有目录
 * （FCL / Operit 的 {@code app_runtime} 等）走白名单降噪。
 */
public final class NativeGuard {

    private NativeGuard() {
    }

    /** 可疑已加载 .so 名单（供 mod 读取/告警）。 */
    /** 【第32轮修223】文件名（目录由 {@link StateDir} 决定：私有目录优先）。 */
    public static final String FILE_NAME = "terminalbane-native-untrusted.txt";

    /** 【第32轮修223】实际路径。 */
    public static String path() {
        return StateDir.file(FILE_NAME).getAbsolutePath();
    }

    /** 可写位置（这些地方的 .so = 第三方铁证）。 */
    private static final String[] WRITABLE_ROOTS = {
            "/sdcard/", "/storage/", "/mnt/", "/data/local/tmp", "/tmp/", "/var/tmp/"
    };

    /** 宿主应用私有目录（正常：FCL/Operit 自己解压出来的原生库就在这里）→ 降噪放行。 */
    /** 【第32轮修222】宿主白名单改成**真前缀**（原 contains ⇒ "/sdcard/<白名单子串>/x.so" 会漏报）。 */
    private static final String[] HOST_OK = {
            "/data/user/0/com.tungsten.fcl", "/data/data/com.tungsten.fcl",
            "/data/user_de/0/com.tungsten.fcl",
            "/data/user/0/com.ai.assistance.operit", "/data/data/com.ai.assistance.operit",
            "/data/user_de/0/com.ai.assistance.operit"
    };

    private static final long SCAN_MS = 30_000L;
    private static long lastScan = 0L;

    private static final Set<String> SUSPECT = Collections.synchronizedSet(new LinkedHashSet<String>());
    private static final Set<String> LOGGED = Collections.synchronizedSet(new LinkedHashSet<String>());

    /** 周期调用（由 TBAgent 的原生库审计线程顺带调，或 transform 时懒调）。 */
    public static void scan() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastScan < SCAN_MS) {
                return;
            }
            lastScan = now;
            File maps = new File("/proc/self/maps");
            if (!maps.isFile()) {
                return;
            }
            List<String> lines = Files.readAllLines(maps.toPath(), StandardCharsets.UTF_8);
            int added = 0;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line == null || line.indexOf(".so") < 0) {
                    continue;
                }
                String path = pathOf(line);
                if (path == null) {
                    continue;
                }
                String lc = path.toLowerCase(Locale.ROOT);
                boolean deleted = lc.contains("(deleted)");
                boolean writable = isWritableLibPath(lc); // 【第32轮修222】统一走真前缀判定（原来这里也用 contains，误判面大）
                if (!deleted && !writable) {
                    continue;
                }
                // 【第32轮修222】公共可写位置 = 铁证（不再看白名单；否则可被路径伪装绕过）
                if (SUSPECT.size() >= 128) {
                    break;
                }
                if (SUSPECT.add(path)) {
                    added++;
                }
                if (LOGGED.add(path)) {
                    AgentLog.info("[原生层告警] 可疑已加载 .so：" + path
                            + (deleted ? "（进程内已被删除 ⇒ 典型的“加载后抹掉痕迹”）"
                            : "（来自可写目录 ⇒ 第三方投放）")
                            + " —— 已加载的无法卸载，已记入不信任名单并告知 mod 侧");
                }
            }
            if (added > 0) {
                save();
            }
        } catch (Throwable t) {
            ErrWatch.report("NativeGuard.scan", t); // 【第32轮修223】失败可见
        }
    }

    /** 该路径是否属于"可写位置的原生库"（供 tbLoad 判据对照 / 统计）。 */
    public static boolean isWritableLibPath(String path) {
        try {
            if (path == null || path.isEmpty()) {
                return false;
            }
            String lc = path.toLowerCase(Locale.ROOT);
            if (isHostOk(lc)) {
                return false;
            }
            // 【第32轮修222】公共可写位置优先（真前缀），且不因白名单子串出现而放行
            for (int i = 0; i < WRITABLE_ROOTS.length; i++) {
                if (lc.startsWith(WRITABLE_ROOTS[i])) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 可疑已加载 .so 数量。 */
    public static int size() {
        try {
            scan();
            return SUSPECT.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 统计一行。 */
    public static String summaryLine() {
        try {
            return "可疑已加载 .so×" + SUSPECT.size()
                    + (SUSPECT.isEmpty() ? "（干净）" : "（见 " + path() + "）");
        } catch (Throwable ignored) {
            return "不可用";
        }
    }

    /** 【第32轮修222】真前缀判定（原来的 contains 可被 "/sdcard/<白名单子串>/…" 绕过）。 */
    private static boolean isHostOk(String lc) {
        for (int i = 0; i < HOST_OK.length; i++) {
            if (lc.startsWith(HOST_OK[i])) {
                return true;
            }
        }
        return false;
    }

    /** 从一行 maps 里取路径。 */
    private static String pathOf(String line) {
        try {
            int i = line.indexOf(" /");
            if (i >= 0) {
                return line.substring(i + 1).trim();
            }
            int k = line.indexOf('/');
            if (k >= 0) {
                return line.substring(k).trim();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static synchronized void save() {
        try {
            File f = StateDir.file(FILE_NAME); // 【第32轮修223】写私有目录
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            List<String> out = new ArrayList<String>();
            out.add("# TerminalBane 原生层不信任名单（修219）· 已加载但来源可疑的 .so（无法卸载，只能告警）");
            synchronized (SUSPECT) {
                out.addAll(SUSPECT);
            }
            Files.write(f.toPath(), out, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
        }
    }
}