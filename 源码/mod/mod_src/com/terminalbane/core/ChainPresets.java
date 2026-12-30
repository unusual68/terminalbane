package com.terminalbane.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Properties;

/**
 * 【修1078】**自定义链路档位**：把「链路与档位」页上能调的攻击链分段 + 防御链分段 +
 * 关键模式键，整组快照到 6 个命名槽位；保存/载入/清空都立即落盘。
 *
 * <p>与 {@link BanePreset}（四套硬编码行为档）和 {@code Presets}（四套防御档位）互补：
 * 这里的槽位是**用户自己存的任意组合**——比如「纯诊断档」（关真伤/关除名只写血）、
 * 「轻装巡猎档」（关压制登记/关复活粉碎）等。
 *
 * <p>落盘：{@code config/terminalbane-chain-presets.txt}（原子写：tmp + fsync + rename，
 * 与 {@link OpponentLedger} 同款）；只存 mod 侧行为键，不动 agent 侧（重启生效的键不混进来）。
 */
public final class ChainPresets {

    /** 槽位数。 */
    public static final int SLOTS = 6;

    /** 值类型（决定读回时怎么 parse）。 */
    private static final int T_BOOL = 0;
    private static final int T_INT = 1;
    private static final int T_DOUBLE = 2;
    private static final int T_STR = 3;

    /** 一个被快照的键：key + 取值 + 写回（parse 由 type 决定）。 */
    private static final class Spec {
        final String key;
        final int type;
        final java.util.function.Supplier<Object> get;
        final java.util.function.Consumer<String> set;

        Spec(String key, int type, java.util.function.Supplier<Object> get, java.util.function.Consumer<String> set) {
            this.key = key;
            this.type = type;
            this.get = get;
            this.set = set;
        }
    }

    /** 快照键清单（顺序 = 保存文件里的顺序；界面摘要也按它取）。 */
    private static final Spec[] SPECS = {
            // —— 模式与总闸 ——
            new Spec("combatMaster", T_BOOL, () -> BaneConfig.combatMaster, v -> BaneConfig.combatMaster = Boolean.parseBoolean(v)),
            new Spec("leftClickKill", T_BOOL, () -> BaneConfig.leftClickKill, v -> BaneConfig.leftClickKill = Boolean.parseBoolean(v)),
            new Spec("leftClickMode", T_STR, () -> BaneConfig.leftClickMode == null ? "" : BaneConfig.leftClickMode.name(),
                    v -> {
                        try {
                            if (v != null && v.length() > 0) {
                                BaneConfig.LeftClickMode parsed = BaneConfig.LeftClickMode.parse(v);
                                if (parsed != null) {
                                    BaneConfig.setLeftClickMode(parsed);
                                }
                            }
                        } catch (Throwable ignored) {
                            /* 允许：未知枚举名保持原值 */
                        }
                    }),
            new Spec("damageMode", T_INT, () -> BaneConfig.damageMode, v -> BaneConfig.damageMode = parseInt(v, BaneConfig.damageMode)),
            new Spec("labMode", T_BOOL, () -> BaneConfig.labMode, v -> BaneConfig.labMode = Boolean.parseBoolean(v)),
            // —— 攻击参数 ——
            new Spec("attackRange", T_DOUBLE, () -> BaneConfig.attackRange, v -> BaneConfig.attackRange = parseDouble(v, BaneConfig.attackRange)),
            new Spec("specialRange", T_DOUBLE, () -> BaneConfig.specialRange, v -> BaneConfig.specialRange = parseDouble(v, BaneConfig.specialRange)),
            new Spec("sweepLimit", T_INT, () -> BaneConfig.sweepLimit, v -> BaneConfig.sweepLimit = parseInt(v, BaneConfig.sweepLimit)),
            // —— 攻击链分段 ——
            new Spec("armorBreak", T_BOOL, () -> BaneConfig.armorBreak, v -> BaneConfig.armorBreak = Boolean.parseBoolean(v)),
            new Spec("deathCard", T_BOOL, () -> BaneConfig.deathCard, v -> BaneConfig.deathCard = Boolean.parseBoolean(v)),
            new Spec("atkPeelShell", T_BOOL, () -> BaneConfig.atkPeelShell, v -> BaneConfig.atkPeelShell = Boolean.parseBoolean(v)),
            new Spec("atkWallBreak", T_BOOL, () -> BaneConfig.atkWallBreak, v -> BaneConfig.atkWallBreak = Boolean.parseBoolean(v)),
            new Spec("atkTrueDamage", T_BOOL, () -> BaneConfig.atkTrueDamage, v -> BaneConfig.atkTrueDamage = Boolean.parseBoolean(v)),
            new Spec("atkHealthWrite", T_BOOL, () -> BaneConfig.atkHealthWrite, v -> BaneConfig.atkHealthWrite = Boolean.parseBoolean(v)),
            new Spec("atkForceDeath", T_BOOL, () -> BaneConfig.atkForceDeath, v -> BaneConfig.atkForceDeath = Boolean.parseBoolean(v)),
            new Spec("atkForceErase", T_BOOL, () -> BaneConfig.atkForceErase, v -> BaneConfig.atkForceErase = Boolean.parseBoolean(v)),
            new Spec("atkSuppressRegister", T_BOOL, () -> BaneConfig.atkSuppressRegister, v -> BaneConfig.atkSuppressRegister = Boolean.parseBoolean(v)),
            new Spec("atkLedgerOwe", T_BOOL, () -> BaneConfig.atkLedgerOwe, v -> BaneConfig.atkLedgerOwe = Boolean.parseBoolean(v)),   // 【修1080】
            // 【修1248】深层改血/移除覆盖（通用做法）——随档位快照
            new Spec("deepHealthCoverage", T_BOOL, () -> BaneConfig.deepHealthCoverage, v -> BaneConfig.deepHealthCoverage = Boolean.parseBoolean(v)),
            new Spec("deepRemovalCoverage", T_BOOL, () -> BaneConfig.deepRemovalCoverage, v -> BaneConfig.deepRemovalCoverage = Boolean.parseBoolean(v)),
            new Spec("specialDie", T_BOOL, () -> BaneConfig.specialDie, v -> BaneConfig.specialDie = Boolean.parseBoolean(v)),
            new Spec("fakeDeathRead", T_BOOL, () -> BaneConfig.fakeDeathRead, v -> BaneConfig.fakeDeathRead = Boolean.parseBoolean(v)),
            new Spec("zeroBounds", T_BOOL, () -> BaneConfig.zeroBounds, v -> BaneConfig.zeroBounds = Boolean.parseBoolean(v)),
            new Spec("selectorHide", T_BOOL, () -> BaneConfig.selectorHide, v -> BaneConfig.selectorHide = Boolean.parseBoolean(v)),
            new Spec("damageRotation", T_BOOL, () -> BaneConfig.damageRotation, v -> BaneConfig.damageRotation = Boolean.parseBoolean(v)),
            // —— 防御链分段 ——
            new Spec("swordRefill", T_BOOL, () -> BaneConfig.swordRefill, v -> BaneConfig.swordRefill = Boolean.parseBoolean(v)),
            new Spec("wardDeathGuard", T_BOOL, () -> BaneConfig.wardDeathGuard, v -> BaneConfig.wardDeathGuard = Boolean.parseBoolean(v)),
            new Spec("defBadEffectsClear", T_BOOL, () -> BaneConfig.defBadEffectsClear, v -> BaneConfig.defBadEffectsClear = Boolean.parseBoolean(v)),
            new Spec("respawnCrusherEnabled", T_BOOL, () -> BaneConfig.respawnCrusherEnabled, v -> BaneConfig.respawnCrusherEnabled = Boolean.parseBoolean(v)),
            new Spec("wipeSentinelEnabled", T_BOOL, () -> BaneConfig.wipeSentinelEnabled, v -> BaneConfig.wipeSentinelEnabled = Boolean.parseBoolean(v)),
            new Spec("defHeartbeat", T_BOOL, () -> BaneConfig.defHeartbeat, v -> BaneConfig.defHeartbeat = Boolean.parseBoolean(v)),
            new Spec("objectPurgeEnabled", T_BOOL, () -> BaneConfig.objectPurgeEnabled, v -> BaneConfig.objectPurgeEnabled = Boolean.parseBoolean(v)),
    };

    /** 槽位名（内存缓存；载入/保存后同步）。 */
    private static final String[] NAMES = new String[SLOTS];
    /** 槽位保存时间。 */
    private static final String[] TIMES = new String[SLOTS];
    private static volatile boolean loaded = false;

    private ChainPresets() {
    }

    private static int parseInt(String v, int def) {
        try {
            return Integer.parseInt(v.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static double parseDouble(String v, double def) {
        try {
            return Double.parseDouble(v.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }

    // ------------------------------------------------------------------ 持久化

    private static File file() {
        try {
            return new File(net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get().toFile(),
                    "terminalbane-chain-presets.txt");
        } catch (Throwable t) {
            SilentWatch.note("ChainPresets.configDir", t);
            return new File("config/terminalbane-chain-presets.txt");
        }
    }

    /** 启动后首次访问时读回文件（懒加载；失败保持空槽）。 */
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
            Properties p = new Properties();
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
            }
            for (int i = 0; i < SLOTS; i++) {
                NAMES[i] = p.getProperty("slot" + (i + 1) + ".name", "");
                TIMES[i] = p.getProperty("slot" + (i + 1) + ".time", "");
            }
        } catch (Throwable t) {
            SilentWatch.note("ChainPresets.load", t);
        }
    }

    /** 原子写整个档位文件（tmp + fsync + rename，通用做法OpponentLedger）。 */
    private static void flush() {
        try {
            File f = file();
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                return;
            }
            StringBuilder sb = new StringBuilder(4096);
            sb.append("# TerminalBane 自定义链路档位（修1078）。由 K 界面「链路与档位」页写入。\n");
            sb.append("# 每槽：name/time + 一组键值；载入时按 slotN.<key> 逐键应用。\n\n");
            for (int i = 0; i < SLOTS; i++) {
                sb.append("slot").append(i + 1).append(".name=").append(NAMES[i] == null ? "" : NAMES[i]).append('\n');
                sb.append("slot").append(i + 1).append(".time=").append(TIMES[i] == null ? "" : TIMES[i]).append('\n');
                for (Spec s : SPECS) {
                    Object v = s.get.get();
                    sb.append("slot").append(i + 1).append('.').append(s.key).append('=')
                            .append(v == null ? "" : String.valueOf(v)).append('\n');
                }
                sb.append('\n');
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
            SilentWatch.note("ChainPresets.flush", t);
        }
    }

    // ------------------------------------------------------------------ 对外操作

    /**
     * 把当前链路配置快照存进槽位（1 起）。
     *
     * @return 人话结果
     */
    public static String save(int slot, String name) {
        ensureLoaded();
        int idx = slot - 1;
        if (idx < 0 || idx >= SLOTS) {
            return "槽位号 1-" + SLOTS;
        }
        try {
            String n = name == null ? "" : name.trim();
            if (n.length() == 0) {
                n = "档位" + slot;
            }
            if (n.length() > 24) {
                n = n.substring(0, 24);
            }
            NAMES[idx] = n;
            TIMES[idx] = new SimpleDateFormat("MM-dd HH:mm").format(new Date());
            flush();
            try {
                ActionLedger.record("chainPreset", "存入槽" + slot + "「" + n + "」（" + SPECS.length + " 键）");
            } catch (Throwable ignored) {
            }
            return "已存入槽" + slot + "「" + n + "」：" + summarize(idx);
        } catch (Throwable t) {
            return "保存失败：" + t;
        }
    }

    /**
     * 载入槽位（逐键应用 + 立即落盘主配置）。
     *
     * @return 人话结果
     */
    public static String load(int slot) {
        ensureLoaded();
        int idx = slot - 1;
        if (idx < 0 || idx >= SLOTS) {
            return "槽位号 1-" + SLOTS;
        }
        try {
            if (NAMES[idx] == null || NAMES[idx].length() == 0) {
                return "槽" + slot + "是空的：先「保存到槽」再载入";
            }
            // 从文件读回该槽的键值（以文件为准——多个游戏实例/手改文件也一致）
            Properties p = new Properties();
            File f = file();
            if (f.isFile()) {
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                    p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
                }
            }
            int applied = 0;
            for (Spec s : SPECS) {
                String v = p.getProperty("slot" + slot + "." + s.key);
                if (v == null) {
                    continue;   // 槽里没这个键（旧版本存的槽）⇒ 保持当前值
                }
                try {
                    s.set.accept(v);
                    applied++;
                } catch (Throwable ignored) {
                    /* 允许：单键失败不拖累整组 */
                }
            }
            try {
                BaneConfig.save();
            } catch (Throwable ignored) {
            }
            try {
                ActionLedger.record("chainPreset", "载入槽" + slot + "「" + NAMES[idx] + "」（" + applied + " 键生效）");
            } catch (Throwable ignored) {
            }
            return "已载入槽" + slot + "「" + NAMES[idx] + "」：" + applied + " 键生效（立即落盘）";
        } catch (Throwable t) {
            return "载入失败：" + t;
        }
    }

    /** 清空槽位。 */
    public static String clear(int slot) {
        ensureLoaded();
        int idx = slot - 1;
        if (idx < 0 || idx >= SLOTS) {
            return "槽位号 1-" + SLOTS;
        }
        try {
            String old = NAMES[idx];
            NAMES[idx] = "";
            TIMES[idx] = "";
            flush();
            return "已清空槽" + slot + (old == null || old.length() == 0 ? "" : "（原「" + old + "」）");
        } catch (Throwable t) {
            return "清空失败：" + t;
        }
    }

    /** 槽位名（空槽返回 ""）。 */
    public static String name(int slot) {
        ensureLoaded();
        int idx = slot - 1;
        if (idx < 0 || idx >= SLOTS) {
            return "";
        }
        return NAMES[idx] == null ? "" : NAMES[idx];
    }

    /** 槽位一行摘要（给界面 StatusOption）：名字 + 保存时间 + 关掉的段。 */
    public static String describe(int slot) {
        ensureLoaded();
        int idx = slot - 1;
        if (idx < 0 || idx >= SLOTS) {
            return "";
        }
        if (NAMES[idx] == null || NAMES[idx].length() == 0) {
            return "槽" + slot + "：（空）";
        }
        return "槽" + slot + "「" + NAMES[idx] + "」" + (TIMES[idx] == null ? "" : TIMES[idx]) + "：" + summarize(idx);
    }

    /** 摘要：只列「与默认不同」的关键点（攻击段关了哪些、防御线关了哪些、模式档位）。 */
    private static String summarize(int idx) {
        StringBuilder sb = new StringBuilder(128);
        try {
            Properties p = new Properties();
            File f = file();
            if (f.isFile()) {
                try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                    p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
                }
            } else {
                return "（内存快照）";
            }
            java.util.List<String> offAtk = new java.util.ArrayList<String>();
            java.util.List<String> offDef = new java.util.ArrayList<String>();
            for (Spec s : SPECS) {
                String v = p.getProperty("slot" + (idx + 1) + "." + s.key);
                if (v == null) {
                    continue;
                }
                if ("true".equalsIgnoreCase(v) || "false".equalsIgnoreCase(v)) {
                    boolean on = Boolean.parseBoolean(v);
                    if (!on) {
                        if (s.key.startsWith("atk")) {
                            offAtk.add(s.key.substring(3));
                        } else if (s.key.startsWith("def") || s.key.endsWith("Enabled")) {
                            offDef.add(s.key);
                        }
                    }
                } else if ("leftClickMode".equals(s.key) && v.length() > 0) {
                    sb.append("左键=").append(v).append(' ');
                } else if ("damageMode".equals(s.key)) {
                    int dm = parseInt(v, 1);
                    sb.append("防御档=").append(dm == 0 ? "金身" : dm == 1 ? "护盾池" : "关").append(' ');
                }
            }
            if (!offAtk.isEmpty()) {
                sb.append("攻击段关:").append(String.join(",", offAtk)).append(' ');
            }
            if (!offDef.isEmpty()) {
                sb.append("防御关:").append(String.join(",", offDef));
            }
            if (sb.length() == 0) {
                sb.append("全默认");
            }
        } catch (Throwable t) {
            return "摘要不可用";
        }
        return sb.toString().trim();
    }
}
