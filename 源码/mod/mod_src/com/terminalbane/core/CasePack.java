package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 【修715】**一键现场取证包**。
 *
 * <p>为什么：每次排查都要手动拉 latest.log / agent.log / actions.log / fps / 配置 / 低帧 dump，
 * 少拉一个就可能定错因（本工程已发生多次“日志看漏 → 结论反了”）。这里在游戏内一条命令
 * {@code /tbk case} 把整局证据打成一个 zip，落在 {@code /sdcard/Download/DSHA/}。
 *
 * <p>内容（存在才打；单文件只保留尾部 {@link #MAX_ENTRY} 字节，防 zip 过大）：
 * <ul>
 *   <li>terminalbane-agent.log / -actions.log / -fps-agent.txt / -agent.properties / -switch-ledger.txt</li>
 *   <li>版本目录 logs/latest.log 与 config/terminalbane.properties</li>
 *   <li>最新的 terminalbane-lowfps-dump-*.txt</li>
 *   <li>runtime.txt：玩家/维度/坐标/血量/实体类型 TOP20/全返回状态/结构全返回 targets/防线自检</li>
 * </ul>
 *
 * <p>只读日志、只写 Download/DSHA，不碰存档；任何单项失败只记录不打断整个包。
 */
public final class CasePack {

    /** 取证包输出目录（设备普通共享存储；策略允许写）。 */
    public static final String OUT_DIR = "/storage/emulated/0/Download/DSHA";
    /** 单文件最多取尾部 2MB（agent.log 可能几百 KB～几 MB）。 */
    private static final long MAX_ENTRY = 2L * 1024 * 1024;
    /** 无风险的固定文件清单。 */
    private static final String[] FIXED_FILES = {
            "/storage/emulated/0/FCL/terminalbane-agent.log",
            "/storage/emulated/0/FCL/terminalbane-actions.log",
            "/storage/emulated/0/FCL/terminalbane-fps-agent.txt",
            "/storage/emulated/0/FCL/terminalbane-agent.properties",
            "/storage/emulated/0/FCL/terminalbane-agent-switch-ledger.txt",
            "/storage/emulated/0/FCL/terminalbane-timeline.txt", // 【修717】行为时间线（若已生成）
            "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/logs/latest.log",
            "/storage/emulated/0/FCL/.minecraft/versions/1.20.1-Forge580/config/terminalbane.properties"
    };

    private CasePack() {
    }

    /** 打一个取证包，返回 zip 绝对路径；失败抛 IOException。 */
    public static String build(MinecraftServer server) throws IOException {
        File dir = new File(OUT_DIR);
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建目录：" + OUT_DIR);
        }
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        File out = new File(dir, "tb-case-" + ts + ".zip");
        try (ZipOutputStream zos = new ZipOutputStream(
                new BufferedOutputStream(new FileOutputStream(out)))) {
            for (String path : FIXED_FILES) {
                try {
                    File f = new File(path);
                    if (f.isFile()) {
                        putFile(zos, f, f.getName());
                    }
                } catch (Throwable t) {
                    putText(zos, "errors.txt", "读取失败：" + path + " ⇒ " + t + "\n", true);
                }
            }
            try {
                File low = latestLowFps();
                if (low != null) {
                    putFile(zos, low, low.getName());
                }
            } catch (Throwable t) {
                putText(zos, "errors.txt", "低帧 dump 读取失败：" + t + "\n", true);
            }
            putText(zos, "runtime.txt", runtime(server), false);
            putText(zos, "README-case.txt",
                    "TerminalBane 取证包（修715）\n"
                            + "包含：最新局 latest.log 尾部 / agent 日志 / actions 台账 / fps / 配置 / 最近低帧 dump / runtime.txt\n"
                            + "runtime.txt 里有：玩家位置/血量/维度、实体类型 TOP20、全返回状态、结构全返回 targets、防线自检。\n",
                    false);
        }
        return out.getAbsolutePath();
    }

    /** 最新一个 lowfps dump（FCL 根目录）。 */
    private static File latestLowFps() {
        try {
            File root = new File("/storage/emulated/0/FCL");
            File[] fs = root.listFiles();
            if (fs == null) {
                return null;
            }
            File best = null;
            for (File f : fs) {
                if (f == null || !f.isFile()) {
                    continue;
                }
                String n = f.getName();
                if (!n.startsWith("terminalbane-lowfps-dump-") || !n.endsWith(".txt")) {
                    continue;
                }
                if (best == null || f.lastModified() > best.lastModified()) {
                    best = f;
                }
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 运行时快照（纯文本，人可读）。 */
    private static String runtime(MinecraftServer server) {
        StringBuilder b = new StringBuilder(4096);
        try {
            b.append("===== TerminalBane 取证 runtime =====\n");
            b.append("时间=").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())).append('\n');
            ServerPlayer sp = null;
            if (server != null && server.getPlayerList() != null
                    && !server.getPlayerList().getPlayers().isEmpty()) {
                sp = server.getPlayerList().getPlayers().get(0);
            }
            if (sp != null) {
                b.append("玩家=").append(sp.getName().getString()).append('\n');
                b.append("维度=").append(sp.level().dimension().location()).append('\n');
                b.append("坐标=").append(String.format("%.2f,%.2f,%.2f", sp.getX(), sp.getY(), sp.getZ())).append('\n');
                b.append("血量=").append(sp.getHealth()).append('/').append(sp.getMaxHealth()).append('\n');
                b.append("游戏模式=").append(sp.gameMode.getGameModeForPlayer()).append('\n');
                b.append("实体数(当前维度)=").append(countEntities(sp.serverLevel())).append('\n');
                b.append("实体类型TOP20:\n").append(entityTop(sp.serverLevel(), 20)).append('\n');
            } else {
                b.append("玩家=无（命令方块/专用服未连接）\n");
            }
            b.append("全返回=").append(safe(() -> AllReturn.statusLine())).append('\n');
            b.append("结构全返回targets=").append(safe(CasePack::structuralTargets)).append('\n');
            b.append("防线自检=").append(safe(() -> com.terminalbane.core.DefenseSeal.line())).append('\n');
            b.append("剑槽=").append(safe(() -> com.terminalbane.core.BaneCore.stillInLevel(null) ? "?" : "?")).append('\n');
            b.append('\n').append(recentActions(40));
        } catch (Throwable t) {
            b.append("runtime 异常：").append(t).append('\n');
        }
        return b.toString();
    }

    private static String recentActions(int n) {
        try {
            File f = new File("/storage/emulated/0/FCL/terminalbane-actions.log");
            if (!f.isFile()) {
                return "（无 actions 台账）";
            }
            List<String> lines = tailLines(f, n);
            StringBuilder b = new StringBuilder("===== 最近 actions =====\n");
            for (String l : lines) {
                b.append(l).append('\n');
            }
            return b.toString();
        } catch (Throwable t) {
            return "（actions 读取失败：" + t + "）";
        }
    }

    private static List<String> tailLines(File f, int n) throws IOException {
        List<String> all = new ArrayList<String>();
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            long start = Math.max(0L, len - 256L * 1024L);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            String s = new String(buf, StandardCharsets.UTF_8);
            String[] arr = s.split("\n");
            int from = Math.max(0, arr.length - n);
            for (int i = from; i < arr.length; i++) {
                all.add(arr[i]);
            }
        }
        return all;
    }

    private static int countEntities(ServerLevel level) {
        try {
            int n = 0;
            for (Entity e : level.getEntities().getAll()) {
                if (e != null) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String entityTop(ServerLevel level, int top) {
        try {
            Map<String, Integer> m = new LinkedHashMap<String, Integer>();
            for (Entity e : level.getEntities().getAll()) {
                if (e == null) {
                    continue;
                }
                String k = e.getType().toShortString();
                m.put(k, m.getOrDefault(k, 0) + 1);
            }
            List<Map.Entry<String, Integer>> list = new ArrayList<Map.Entry<String, Integer>>(m.entrySet());
            list.sort(Comparator.comparingInt((Map.Entry<String, Integer> en) -> en.getValue()).reversed());
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < list.size() && i < top; i++) {
                b.append("  ").append(list.get(i).getKey()).append(" × ").append(list.get(i).getValue()).append('\n');
            }
            if (list.isEmpty()) {
                b.append("  （无实体）\n");
            }
            return b.toString();
        } catch (Throwable t) {
            return "  （统计失败：" + t + "）\n";
        }
    }

    /** 反射读 AgentBridge 的结构全返回目标（避免把 client 包类硬加载进服务端专用服）。 */
    private static String structuralTargets() {
        try {
            Class<?> ab = Class.forName("com.terminalbane.client.AgentBridge", false,
                    CasePack.class.getClassLoader());
            Object v = ab.getMethod("structuralTargets").invoke(null);
            String s = v == null ? "" : String.valueOf(v);
            return s.isEmpty() ? "（空）" : s;
        } catch (Throwable t) {
            return "（读不到：agent 桥未加载？）";
        }
    }

    private interface Sup {
        String get() throws Throwable;
    }

    private static String safe(Sup s) {
        try {
            String v = s.get();
            return v == null ? "-" : v;
        } catch (Throwable t) {
            return "（读取失败：" + t + "）";
        }
    }

    private static void putFile(ZipOutputStream zos, File f, String entryName) throws IOException {
        byte[] data = readTail(f, MAX_ENTRY);
        zos.putNextEntry(new ZipEntry(entryName));
        zos.write(data);
        zos.closeEntry();
    }

    private static void putText(ZipOutputStream zos, String entryName, String text, boolean mergeHint) {
        try {
            zos.putNextEntry(new ZipEntry(entryName));
            zos.write(text.getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        } catch (Throwable t) {
            /* 允许：单个条目失败不影响其它证据 */
        }
    }

    private static byte[] readTail(File f, long max) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long len = raf.length();
            long start = Math.max(0L, len - max);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            return buf;
        }
    }
}
