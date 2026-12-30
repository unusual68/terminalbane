package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;

/**
 * 【修1020】**对手"每刀字段回滚"检测与自愈重放**。
 *
 * <p>病根（2026-11-29 三件套审查 P0-1，反编译活跃对手 `!外部模组mc1.20.1-1.4fix-Public.jar` 确证）：
 * 它的 `ModMain.loadCompleteSetup` 会 `FieldModificationManager.writeAllFieldOriginalValue(
 * ClassHelper.getAllLoadedClasses(...))`，对**所有 mod 类**（排除表不含 `com.terminalbane`）的
 * **static 非 final 字段**拍快照；`第三方武器物品.onLeftClickEntity` 每次左键后调
 * `restoreAllField()` 把它们全部写回快照值。
 *
 * <p>后果（本局实证）：我方的"每进程一次"闩位（修1001/修619/剑配置漂移/LaunchFingerprint/NativeWatcher
 * 节流）在 11:57:46 一剑后成批重臂，`ConfigFingerprint` 基线被清 ⇒ **"开关被关/加载面被改"的检测
 * 在同一动作里被致盲**。
 *
 * <p>本类做两件事：
 * <ol>
 *   <li><b>检测</b>：一个**故意非 final** 的 canary 字段 {@link #armed}。对手只快照/回滚 static 非 final
 *       字段，所以它在对手快照里是 false；世界启动后我们置 true —— 一旦又被读回 false，就是"被回滚"实锤。
 *       "是否曾经武装"记在 **final** 容器里（对手跳过 final），所以不会被一起骗过。</li>
 *   <li><b>自愈</b>：检测到回滚后重放配置（`BaneConfig.load()` 会连带刷新 DefenseSeal 封条与
 *       ConfigDriftGuard 基线）＋字段回溯快照。
 *       安全关键闩位/基线本身已改 final 容器（本车同时改的 5 处），不依赖本重放。</li>
 * </ol>
 *
 * <p>边界：只覆盖"对手用 `Field.set` 回滚 static 非 final 字段"这一条；不改 `BaneConfig` 字段本身
 * （那是 300+ 字段的大工程，靠 ConfigDriftGuard 白名单 5 秒内还原 + 本类重放兜底）。
 */
public final class StateIntegrity {

    /**
     * 故意**非 final**：喂给对手字段回滚的诱饵。
     * <p>危险：不要把它改成 final —— 改成 final 后对手拍不到它，检测就永远不触发（静默失效）。
     */
    private static volatile boolean armed;

    /** 曾经武装过（final 容器：对手的 Field.set 回滚跳过 final 字段）。 */
    private static final java.util.concurrent.atomic.AtomicBoolean EVER_ARMED =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 检测到回滚的次数（final 容器）。 */
    private static final java.util.concurrent.atomic.AtomicLong DETECTED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 已重放次数（final 容器）。 */
    private static final java.util.concurrent.atomic.AtomicLong REAPPLIED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 最近一次检测时刻（final 容器，诊断用）。 */
    private static final java.util.concurrent.atomic.AtomicLong LAST_DETECT_MS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 轮询计数（final 容器）。 */
    private static final java.util.concurrent.atomic.AtomicLong TICKS =
            new java.util.concurrent.atomic.AtomicLong();

    private static volatile String lastResult = "未武装";

    private StateIntegrity() {
    }

    /**
     * 【修1020】提前加载本类：必须在对手 `FMLLoadCompleteEvent` 快照**之前**（mod 初始化期）
     * 就完成类初始化，否则对手的 `getAllLoadedClasses()` 里没有我们、canary 也不会被拍进回滚表，
     * 检测会永远看不到回滚。由 {@code TerminalBaneMod.onModSetup} 调用。
     */
    public static void preload() {
        try {
            EVER_ARMED.get();
            lastResult = "已预载（未武装）";
        } catch (Throwable t) {
            SilentWatch.note("StateIntegrity.preload", t);
        }
    }

    /** 由 GuardTicker 每 tick 驱动（内部 4 tick ≈ 200ms 一轮）。 */
    public static void tick(MinecraftServer server) {
        try {
            if (server == null) {
                return;
            }
            long t = TICKS.incrementAndGet();
            if (!EVER_ARMED.get()) {
                // 首个服务端 tick：对手的 FMLLoadComplete 快照必然更早（模组加载期）⇒ 此时武装安全。
                armed = true;
                EVER_ARMED.set(true);
                lastResult = "已武装";
                return;
            }
            if ((t & 3L) != 0L) {
                return;
            }
            if (armed) {
                return;
            }
            // canary 被写回 false = 对手用字段回滚抹了我方状态
            DETECTED.incrementAndGet();
            LAST_DETECT_MS.set(TrustedClock.monoMillis());
            reapply();
            armed = true;   // 重新上诱饵；下一次回滚还能再检测
            lastResult = "检测回滚#" + DETECTED.get() + " ⇒ 已重放 " + REAPPLIED.get() + " 次";
        } catch (Throwable t) {
            SilentWatch.note("StateIntegrity.tick", t);
        }
    }

    /** 重放：配置（连带封条/漂移基线）＋ 重新请求 agent 掐对手字段回溯源。 */
    private static void reapply() {
        int ok = 0;
        // 【修1217】用户正在 K 界面编辑配置：绝不能整份 load() 把内存里刚改的字段
        //   用磁盘旧值覆盖（K 界面 isPauseScreen=false，服务端仍在 tick，对手回滚随时触发 reapply）。
        //   配置重放等退出编辑态后由下一次回滚/重启完成。
        if (ConfigDriftGuard.isUiEditing()) {
            SilentWatch.note("StateIntegrity.reapplySkippedDuringUiEdit",
                    new IllegalStateException("ui editing: skip full config reload"));
        } else {
            try {
                // load() 内部会刷新 DefenseSeal 封条 + ConfigDriftGuard 基线 + 静态字段哨兵
                BaneConfig.load();
                ok++;
            } catch (Throwable t) {
                SilentWatch.note("StateIntegrity.reloadConfig", t);
            }
        }
        REAPPLIED.incrementAndGet();
        try {
            GuardEvents.reportThrottled("stateIntegrity1020",
                    "§5[元设定权柄] §c【修1020】检测到对手字段回滚（canary 被清）⇒ 已重放配置/封条/检测基线"
                            + "（第 " + DETECTED.get() + " 次，成功项 " + ok + "）");
            ActionLedger.record("修1020 状态完整性",
                    "检测到字段回滚 ⇒ 重放（第 " + DETECTED.get() + " 次，成功项 " + ok + "）");
        } catch (Throwable t) {
            SilentWatch.note("StateIntegrity.report", t);
        }
    }

    /** 自证行（进体检/台账）。 */
    public static String line() {
        return "状态完整性=canary" + (armed ? "已武装" : "未武装")
                + "/回滚" + DETECTED.get() + "/重放" + REAPPLIED.get()
                + "（" + lastResult + "）";
    }
}
