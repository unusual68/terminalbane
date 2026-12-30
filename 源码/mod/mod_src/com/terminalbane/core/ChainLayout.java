package com.terminalbane.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

/**
 * 【修1079】**链图节点布局持久化**：K 界面「链图」拖拽编排屏里每个节点被用户拖动后的
 * 屏幕位置，按 {@code id=x,y} 落盘到 {@code config/terminalbane-chain-layout.txt}（原子写，
 * 通用做法{@link ChainPresets}）。窗口大小变化时节点按记录位置恢复（越界由界面侧钳制回屏内）。
 *
 * <p>只存位置，不存开关状态——开关属于 {@link BaneConfig}（主配置），布局是纯客户端审美偏好。
 */
public final class ChainLayout {

    /** id → {x, y}。 */
    private static final Map<String, int[]> POS = new HashMap<String, int[]>();

    /** 懒加载标记（客户端主线程访问，synchronized 只防意外并发）。 */
    private static boolean loaded = false;

    private ChainLayout() {
    }

    /**
     * 取节点位置；没有记录返回默认值。
     *
     * @return {@code int[]{x, y}}（返回内部数组，调用方只读不改）
     */
    public static synchronized int[] get(String id, int defX, int defY) {
        ensureLoaded();
        int[] p = POS.get(id);
        return p == null ? new int[]{defX, defY} : p;
    }

    /** 记录节点位置（拖动结束时调用，随后 {@link #flush()} 落盘）。 */
    public static synchronized void set(String id, int x, int y) {
        ensureLoaded();
        POS.put(id, new int[]{x, y});
    }

    /** 原子写整个布局文件（tmp + fsync + rename，通用做法ChainPresets/OpponentLedger）。 */
    public static synchronized void flush() {
        try {
            File f = file();
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            StringBuilder sb = new StringBuilder(512);
            sb.append("# TerminalBane 链图节点布局（修1079）。由 K 界面「链图」拖拽编排屏写入。\n");
            sb.append("# 每行：id=x,y（屏幕逻辑像素）。删掉本行即恢复该节点的默认位置。\n");
            for (Map.Entry<String, int[]> e : POS.entrySet()) {
                int[] p = e.getValue();
                sb.append(e.getKey()).append('=').append(p[0]).append(',').append(p[1]).append('\n');
            }
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp-tb");
            try (OutputStream os = new FileOutputStream(tmp)) {
                os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                ((FileOutputStream) os).getFD().sync();
            }
            Files.move(tmp.toPath(), f.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (Throwable t) {
            SilentWatch.note("ChainLayout.flush", t);
        }
    }

    /** 启动后首次访问时读回文件（懒加载；失败/空文件保持默认布局）。 */
    private static void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            File f = file();
            if (!f.isFile()) {
                return;
            }
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String s = line.trim();
                if (s.length() == 0 || s.startsWith("#")) {
                    continue;
                }
                int eq = s.indexOf('=');
                int comma = s.indexOf(',');
                if (eq <= 0 || comma <= eq) {
                    continue;
                }
                String id = s.substring(0, eq).trim();
                try {
                    int x = Integer.parseInt(s.substring(eq + 1, comma).trim());
                    int y = Integer.parseInt(s.substring(comma + 1).trim());
                    POS.put(id, new int[]{x, y});
                } catch (NumberFormatException ignored) {
                    /* 允许：坏行跳过 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ChainLayout.load", t);
        }
    }

    private static File file() {
        try {
            return new File(net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile(),
                    "terminalbane-chain-layout.txt");
        } catch (Throwable t) {
            SilentWatch.note("ChainLayout.configDir", t);
            return new File("config/terminalbane-chain-layout.txt");
        }
    }
}
