package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修214】**存档哨兵 + 隔离期落盘**（攻防推演第 ① 条口子的补法）。
 * <p>
 * 攻方手法（存档层）：不打内存战，改打**持久化** —— 把自己写进区块 NBT / 结构 / 刷怪笼，
 * 等**区块重载 / 退出重进**时由反序列化重新创建实体（新 UUID、新对象、新来源），
 * 我们全部内存态名单（UUID 隔离 300 秒、墓碑、类型连坐）**一条都不认**。
 * <p>
 * 本类的两条反制（均为**结构性判据**，不看名字、不认 mod、无任何名单）：
 * <ol>
 *   <li><b>存档哨兵</b>：在 {@code EntityType.loadEntityRecursive}（SRG {@code m_20645_}，
 *       "NBT → 实体"的**唯一必经出口**）的返回值上拦一道 —— 命中在案目标（UUID / 类型）
 *       的实体**直接不返回**（= 构造函数刚跑完就被丢掉），
 *       好处是**不给它机会注册进它自己的静态复活表**（否则还得靠 StoragePurger 事后擦）。</li>
 *   <li><b>隔离期落盘</b>：隔离（修200）与类型清场（修83）的状态**写盘**，
 *       启动时**回灌进既有闸门**（{@link Suppressor}）—— 于是"崩一下 / 重开游戏"不再等于"隔离清空"，
 *       对手那条"拖到重载就合法"的路径被掐掉。</li>
 * </ol>
 * 全部只做"要不要放它进来"，不改变任何原版语义；文件写失败只跳过（不抛）。
 */
public final class StoreSentinel {

    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger("TerminalBane-Store");

    /** 隔离档案落盘位置（与 agent 的统计 / 日志同目录约定一致）。 */
    /** 【第32轮修223】文件名（目录由 {@link StateDir} 决定：**私有目录优先**，公开目录仅回退）。 */
    public static final String FILE_NAME = "terminalbane-quarantine.dat";

    /** 【第32轮修223】实际落盘路径。 */
    public static String path() {
        return StateDir.file(FILE_NAME).getAbsolutePath();
    }

    /** 落盘写入节流（毫秒）。 */
    private static final long SAVE_MIN_MS = 2000L;
    /** 载入时最多恢复多少条（防档案被灌爆）。 */
    private static final int LOAD_MAX = 64;
    /** 【第32轮修214】放行前复核的观察窗：隔离期满但最近这么久还见过它 ⇒ 不算真放行。 */
    public static final long OBSERVE_MS = 60_000L;

    /** UUID → 到期时刻 ms（隔离档案）。 */
    private static final com.terminalbane.core.CanonicalMap<Long> Q_UUID = new com.terminalbane.core.CanonicalMap<Long>();
    /** 类型 → 到期时刻 ms（类型清场档案）。 */
    private static final Map<String, Long> Q_TYPE = new ConcurrentHashMap<String, Long>();

    private static volatile boolean loaded = false;
    /** 【审查修复 · P2-02】失败重试退避：载入失败后 loaded 归位，5 秒后再试，避免每 tick 反复读盘。 */
    private static volatile long retryAt = 0L;
    private static volatile long lastSave = 0L;
    private static volatile boolean dirty = false;
    private static volatile String lastNote = "尚未载入";

    private StoreSentinel() {
    }

    // ------------------------------------------------------------------ 载入 / 回灌

    /** 载入隔离档案并回灌到既有闸门（幂等；第一次被调用时执行）。 */
    public static synchronized void ensureLoaded() {
        if (loaded) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        if (nowMs < retryAt) {
            return;   // 退避窗口内不重试
        }
        if (!DefenseSeal.storePersist()) {
            // 【审查修复 · P2-02b】落盘关闭时**不置 loaded**：运行期重新打开还能回灌；
            //   5 秒退避避免热路径每 tick 读配置。
            lastNote = "落盘已关闭";
            retryAt = nowMs + 5000L;
            return;
        }
        loaded = true;
        try {
            File f = StateDir.file(FILE_NAME);
            if (!f.isFile()) {
                File lf = StateDir.legacy(FILE_NAME); // 【第32轮修223】旧位置（公开目录）仅用于迁移读取
                if (lf != null) {
                    f = lf;
                    lastNote = "（从旧位置迁移读取）";
                }
            }
            if (!f.isFile()) {
                lastNote = "无档案（本局新建）";
                return;
            }
            long now = System.currentTimeMillis();
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            // 【第32轮修222】nonce 校验：系统属性里有 nonce 而文件首行没有 → 整份作废（疑被第三方覆写）
            try {
                String nonce = System.getProperty("tb.fileNonce");
                if (nonce != null && nonce.length() >= 8) {
                    boolean ok = false;
                    for (int k = 0; k < lines.size() && k < 3; k++) {
                        if (lines.get(k) != null && lines.get(k).contains(nonce)) {
                            ok = true;
                            break;
                        }
                    }
                    if (!ok) {
                        lastNote = "档案 nonce 校验失败（疑被覆写）→ 整份作废";
                        LOG.info("[TerminalBane] 【存档哨兵】隔离档案 nonce 校验失败 ⇒ 整份作废：{}", path());
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
            int nu = 0;
            int nt = 0;
            int nv = 0; // 【修1283】被丢掉的原版/框架类型条数
            for (String raw : lines) {
                if (raw == null) {
                    continue;
                }
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split("\t");
                if (parts.length < 3) {
                    continue;
                }
                String kind = parts[0];
                long until;
                try {
                    until = Long.parseLong(parts[2].trim());
                } catch (Throwable t) {
                    continue;
                }
                if (until <= now) {
                    continue;
                }
                if ("U".equals(kind) && nu < LOAD_MAX) {
                    try {
                        UUID id = UUID.fromString(parts[1].trim());
                        Q_UUID.put(id, Long.valueOf(until));
                        Suppressor.recallQuarantine(id, null, until);
                        nu++;
                    } catch (Throwable ignored) {
                    }
                } else if ("T".equals(kind) && nt < LOAD_MAX) {
                    String type = parts[1].trim();
                    if (isBenignType(type)) {
                        // 【修1283】旧版本写进档案的原版类型（典型：ItemEntity）不再回灌，
                        //   否则每局启动就把"掉落物"钉进类型清场 ⇒ 东西生成即被拒、永远捡不起来。
                        nv++;
                        continue;
                    }
                    if (!type.isEmpty()) {
                        Q_TYPE.put(type, Long.valueOf(until));
                        Suppressor.recallType(type, until);
                        nt++;
                    }
                }
            }
            lastNote = "已恢复 UUID×" + nu + "｜类型×" + nt + (nv > 0 ? "｜丢弃原版类型×" + nv : "");
            if (nu > 0 || nt > 0 || nv > 0) {
                LOG.info("[TerminalBane] 【存档哨兵】隔离档案已载入并回灌闸门：UUID×{}｜类型×{}"
                        + (nv > 0 ? "｜已丢弃原版/框架类型×" + nv + "（掉落物等不再被误封）" : "")
                        + "（重启 / 崩后不清空隔离期）", nu, nt);
            }
        } catch (Throwable t) {
            Diag.report("StoreSentinel.load", t); // 【第32轮修223】失败可见
            // 【审查修复 · P2-02】原实现 loaded 已置 true 且异常不归位 ⇒ 本进程永不重试。
            loaded = false;
            retryAt = System.currentTimeMillis() + 5000L;
            lastNote = "载入失败（5 秒后重试）";
        }
    }

    // ------------------------------------------------------------------ 记账 / 摘除

    /** 隔离开始 / 类型连坐时把目标写进档案（type 可为 null）。 */
    public static void persistUuid(UUID id, String type, long ms) {
        try {
            if (id == null || !BaneConfig.storeSentinel || !DefenseSeal.storePersist()) {
                return;
            }
            long until = TrustedClock.monoMillis() + Math.max(1000L, ms);
            Q_UUID.put(id, Long.valueOf(until));
            if (type != null && !type.isEmpty()) {
                Q_TYPE.put(type, Long.valueOf(until));
            }
            dirty = true;
            save(false);
        } catch (Throwable ignored) {
        }
    }

    /** 类型清场时把类型写进档案。 */
    public static void persistType(String type, long ms) {
        try {
            if (type == null || type.isEmpty() || !BaneConfig.storeSentinel || !DefenseSeal.storePersist()) {
                return;
            }
            // 【车45ET · 修610】自家类型不入档（防冷启动回灌把傀儡/自研闪电写进「类型清场」）
            if (ClassOrigin.isSelfType(type)) {
                return;
            }
            // 【审查 P0-2】★原版类型不许入档★：`NbtLoadSentinelMixin` 会按 Q_TYPE 在
            //   `EntityType.loadEntityRecursive` 返回 null ⇒ 村民/动物/掉落物在区块重载/重进存档后**永久消失**。
            //   类型档案只应服务"复活型/明确连坐"目标，而且必须显式打开（killFinishTypeSweep）。
            if (!BaneConfig.killFinishTypeSweep || !BaneConfig.typeConsecrate) {
                return;
            }
            if (type.startsWith("net.minecraft.") || type.startsWith("net.minecraftforge.")
                    || type.startsWith("com.mojang.")) {
                return;   // 【审查 P0-2】原版/框架包一律不入档（NBT 加载被拒会让村民/动物永久消失）
            }
            Q_TYPE.put(type, Long.valueOf(TrustedClock.monoMillis() + Math.max(1000L, ms)));
            dirty = true;
            save(false);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【P3 · 2026-10-20】A2「重建自适应」专用入档：绕过 {@code killFinishTypeSweep}（那闸是防“一次普通击杀连坐全族”），
     * 但仍保留 **自家/原版/框架类型排除 + typeConsecrate + storePersist** 三道闸——那些才是“村民永久消失”事故的来源。
     *
     * <p>用途：同一类型 60 秒内被重建 ≥3 次 ⇒ 类型按住 + 入档；重启后由 {@code ensureLoaded} 回灌
     * （`Suppressor.recallType`），不再“重启即复活”。
     */
    public static void persistTypeRebuild(String type, long ms) {
        try {
            if (type == null || type.isEmpty() || !BaneConfig.storeSentinel || !DefenseSeal.storePersist()) {
                return;
            }
            if (ClassOrigin.isSelfType(type)) {
                return;
            }
            if (!BaneConfig.typeConsecrate) {
                return;
            }
            if (type.startsWith("net.minecraft.") || type.startsWith("net.minecraftforge.")
                    || type.startsWith("com.mojang.")) {
                return; // 原版/框架永不入档（NBT 加载被拒会让村民/动物永久消失）
            }
            long until = TrustedClock.monoMillis() + Math.max(1000L, ms);
            Q_TYPE.put(type, Long.valueOf(until));
            dirty = true;
            save(false);
            try {
                ActionLedger.record("persistRebuild", "重建自适应入档：" + type + " " + (ms / 1000L) + "s");
            } catch (Throwable ignored) {
                /* 允许：台账失败不影响入档 */
            }
        } catch (Throwable ignored) {
            /* 允许：入档失败只影响跨会话，不影响本局 */
        }
    }

    /** 真放行 —— 从档案里摘掉。 */
    public static void releaseUuid(UUID id) {
        try {
            if (id == null) {
                return;
            }
            if (Q_UUID.remove(id) != null) {
                dirty = true;
                save(false);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 判定

    /** 这个"从 NBT 生出来的实体"要不要当场丢掉（真玩家与自家实体永不丢）。 */
    public static boolean shouldDrop(Entity e) {
        try {
            if (!BaneConfig.storeSentinel || e == null) {
                return false;
            }
            if (BaneCore.isRealPlayer(e)) {
                return false;
            }
            // 【A 口径 · 某状态模组 可学点】显式复活：只对白名单里的 某状态模组 类目标/诱饵/观测体生效；
            // 假玩家/归零兽/傀儡在 RevivePolicy.NEVER 里硬拒绝，仍走“杀不掉，不是复活”。
            if (RevivePolicy.hasAny()
                    && RevivePolicy.allow(e.getClass().getName(), e.getUUID())) {
                logRevive(e);
                return false;
            }
            if (e.getClass().getName().startsWith("com.terminalbane")) {
                return false;
            }
            ensureLoaded();
            long now = TrustedClock.monoMillis();
            if (!Q_UUID.isEmpty()) {
                Long u = Q_UUID.get(e.getUUID());
                if (u != null && u.longValue() > now) {
                    logDrop(e, "隔离档案·UUID");
                    return true;
                }
            }
            if (!Q_TYPE.isEmpty()) {
                Long t = Q_TYPE.get(e.getClass().getName());
                if (t != null && t.longValue() > now) {
                    logDrop(e, "隔离档案·类型");
                    return true;
                }
            }
            // 内存态闸门（压制名单 / 类型清场 / 封印窗口）——把它们提到"创建后立刻"生效
            if (Suppressor.shouldReject(e, "跨局档回灌")) {
                logDrop(e, "在案闸门");
                return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long lastDropLog = 0L;
    private static long lastReviveLog = 0L;

    private static void logRevive(Entity e) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastReviveLog < 1500L) {
                return;
            }
            lastReviveLog = now;
            LOG.info("[TerminalBane] 【显式复活·A 口径】{} · UUID {} 允许从存档/NBT 回来（白名单受限，最多 {} 次/冷却 {}ms）",
                    e.getClass().getName(), e.getUUID(), RevivePolicy.MAX_REVIVES, RevivePolicy.COOLDOWN_MS);
        } catch (Throwable ignored) {
            /* 允许：日志失败不影响复活放行 */
        }
    }

    private static void logDrop(Entity e, String why) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastDropLog < 1500L) {
                return;
            }
            lastDropLog = now;
            LOG.info("[TerminalBane] 【存档哨兵】已拦下从存档 / NBT 重生的目标（{} · {} · UUID {}）"
                    + "—— 不给它注册进复活表的机会", why, e.getClass().getName(), e.getUUID());
        } catch (Throwable ignored) {
            /* 允许：日志节流失败不影响放行判定 */
        }
    }

    // ------------------------------------------------------------------ 落盘

    /** 【修1283】原版/框架类型名（掉落物/经验球/箭矢都在这类命名空间里）。 */
    private static boolean isBenignType(String t) {
        return t == null || t.isEmpty() || t.startsWith("net.minecraft.") || t.startsWith("net.minecraftforge.")
                || t.startsWith("com.mojang.") || t.startsWith("java.") || t.startsWith("jdk.")
                || t.startsWith("it.unimi.");
    }

    /**
     * 【修1283】一次性纠偏：把**已经写进档案**的原版/框架类型清掉并立即重写文件。
     * <p>治的就是"上一版把 ItemEntity 写进类型清场 ⇒ 之后每局启动都回灌 ⇒ 掉落物捡不起来"。
     *
     * @return 清掉的条数
     */
    public static int dropBenignTypes() {
        try {
            int n = 0;
            for (java.util.Iterator<java.util.Map.Entry<String, Long>> it = Q_TYPE.entrySet().iterator(); it.hasNext(); ) {
                java.util.Map.Entry<String, Long> en = it.next();
                if (isBenignType(en.getKey())) {
                    it.remove();
                    n++;
                }
            }
            if (n > 0) {
                dirty = true;
                save(true);
                LOG.info("[TerminalBane] 【修1283】隔离档案里清掉了 {} 条原版/框架类型（掉落物等不再被类型清场误封）", n);
            }
            return n;
        } catch (Throwable t) {
            Diag.report("StoreSentinel.dropBenignTypes", t);
            return 0;
        }
    }

    /** 写盘（节流；force=true 时立即写）。 */
    public static synchronized void save(boolean force) {
        try {
            if (!DefenseSeal.storePersist() || !dirty) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (!force && now - lastSave < SAVE_MIN_MS) {
                return;
            }
            lastSave = now;
            File f = StateDir.file(FILE_NAME); // 【第32轮修223】写私有目录
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) {
                dir.mkdirs();
            }
            List<String> out = new ArrayList<String>();
            // 【第32轮修222】首行写 nonce（同时写系统属性）：防第三方直接覆写隔离档案（清空=逃隔离 / 灌爆=误伤）。
            out.add("# TerminalBane 隔离档案（修214）· nonce=" + LifeSourceTrace.fileNonce()
                    + " · 每行 = 种类<TAB>键<TAB>到期ms");
            for (Map.Entry<UUID, Long> en : Q_UUID.entrySet()) {
                if (en.getValue() != null && en.getValue().longValue() > now) {
                    out.add("U\t" + en.getKey().toString() + "\t" + en.getValue().longValue());
                }
            }
            for (Map.Entry<String, Long> en : Q_TYPE.entrySet()) {
                if (en.getValue() != null && en.getValue().longValue() > now) {
                    out.add("T\t" + en.getKey() + "\t" + en.getValue().longValue());
                }
            }
            File tmp = new File(StateDir.file(FILE_NAME).getAbsolutePath() + ".tmp");
            Files.write(tmp.toPath(), out, StandardCharsets.UTF_8);
            try {
                Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (Throwable t) {
                Files.write(f.toPath(), out, StandardCharsets.UTF_8);
            }
            dirty = false;
        } catch (Throwable t) {
            Diag.report("StoreSentinel.save", t); // 【第32轮修223】失败可见
        }
    }

    /**
     * 【车45CU ·修571】★真正解禁：清掉**持久化类型档案**（{@code Q_TYPE}）并立即重写档案文件★。
     * <p>背景：修214 把「类型清场」写盘并在载入时**回灌**（`T&lt;TAB&gt;类型&lt;TAB&gt;到期ms`）。
     * 而修328 的「清除禁生成」只清了内存名单 ⇒ 下次载入世界/重启时**类型又被灌回名单**
     * ⇒ 渲染器继续哑火、生物继续隐形 ⇒ 实机症状就是“解禁了但渲染没回来”。
     * @return 被清掉的类型条数
     */
    public static synchronized int clearPersistedTypes() {
        try {
            int n = Q_TYPE.size();
            Q_TYPE.clear();
            dirty = true;
            save(true); // 立即重写（保留 U 行）
            lastNote = "类型档案已清空（解禁 " + n + " 条）";
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 体检 / 统计用一行。 */
    public static String summaryLine() {
        try {
            long now = TrustedClock.monoMillis();
            int nu = 0;
            for (Long v : Q_UUID.values()) {
                if (v != null && v.longValue() > now) {
                    nu++;
                }
            }
            int nt = 0;
            for (Long v : Q_TYPE.values()) {
                if (v != null && v.longValue() > now) {
                    nt++;
                }
            }
            return "在案 UUID×" + nu + "｜类型×" + nt + "｜" + lastNote;
        } catch (Throwable ignored) {
            return "不可用";
        }
    }
}
