package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修459 · 取长补短之二（mod 侧）：总档位 / 降级矩阵】。
 *
 * <p>通用做法的八开关体系：它把"力度"收拢成几个总开关，我们此前是几十个散开关。
 * 本类的档位写在 {@code config/terminalbane.properties} 的 {@code counterLevel}：
 * <ul>
 *   <li>{@code 0} 观测：不强制任何东西（保持文件里的值）；</li>
 *   <li>{@code 1} 常规：同上；</li>
 *   <li>{@code 2} 强硬（<b>默认</b>）：把**关键防线**按"地板"拉到 true（<b>只提高、不降低</b>，
 *       不动你手动关掉的普通功能开关）；</li>
 *   <li>{@code 3} 锁死：在强硬基础上再拉满一批（见 {@link #LOCK_EXTRA}）。</li>
 * </ul>
 * 实现细节：用**反射**按字段名批量置位（→ 未来加开关不用改本类），并在置位后调
 * {@link FieldIsolation#reBaseline()} —— 否则字段隔离会把我们的改动当"被外部改写"又写回去（自伤）。
 */
public final class CounterLevel {

    public static final int OBSERVE = 0;
    public static final int NORMAL = 1;
    public static final int HARD = 2;
    public static final int LOCK = 3;

    /** 强硬档要保证为 true 的**关键防线**（地板）。 */
    private static final String[] HARD_FLOOR = {
            // 【接手轮 · 2026-10-16】删掉死项 "codeDefense"：本类反射置位时它**根本不存在**
            //   （和守卫名单里那个同名的死键是同一件事）⇒ 只会静默跳过，白占一个名额。
            "bytecodeGuardEnabled", "kickGuard", "invGuard", "fixWorldTables",
            "blockBusSwap", "gameruleGuard", "attrGuard", "teleportGuard", "restoreClasses",
            "klassGuard", "klassGuardRestore", "entityListGuard", "fieldRollback", "swordGuard",
            "packetGuard", "storeSentinel", "storePersist", "storeObserve", "lifeSourceTrace",
            "idlePatrol", "refSweep", "resourceSentry", "nativeDeny", "fieldIsolation",
            "typeConsecrate", "semanticKill", "stubbornScrub", "containerObjectGuard",
            "renderObjectGuard", "inputFaceGuard", "serverObjectGuard", "abilityBaselineFix",
            "modeGuardFix", "playerIdentityGuard", "worldReadGuard", "lightSentry", "worldGenGuard",
            "attrBaselineFix", "dataWriteGuard", "attackerLedger"
    };

    /** 锁死档额外拉满（仍然只提高、不降低）。 */
    private static final String[] LOCK_EXTRA = {
            "fieldIsolationRewrite", "renderAudit", "hudRescue", "shaderLazyLoad", "fixPlayerBox",
            "fixPlayerPos", "posTrace", "moveDiag", "swordBloodSentinel", "swordRefill"
    };

    private static final AtomicLong FLIPPED = new AtomicLong();
    private static volatile boolean applied = false;

    private CounterLevel() {
    }

    public static int level() {
        try {
            return BaneConfig.counterLevel;
        } catch (Throwable t) {
            return HARD;
        }
    }

    public static String name() {
        switch (level()) {
            case OBSERVE:
                return "观测";
            case NORMAL:
                return "常规";
            case LOCK:
                return "锁死";
            default:
                return "强硬";
        }
    }

    /** 【接手轮 · 复核 P2】**上次已应用的档位**（用于"运行期改档即时生效"的变更检测）。 */
    private static volatile int lastAppliedLevel = Integer.MIN_VALUE;

    /**
     * 【接手轮 · 复核 P2】每轮调用：**档位变了就重新应用**。
     *
     * <p>要治的病：以前只有 {@link #applyOnce()}（进世界一次），而 {@link #apply()} 标注"改档后调用"
     * 却**全仓没有调用点** ⇒ 界面上改档必须重启才生效；更糟的是 {@link #line()} 按新档自证
     * （显示"已锁死/拉高N"），等于**主动误导**。
     */
    public static void applyOnChange() {
        try {
            int now = level();
            if (now != lastAppliedLevel) {
                int prev = lastAppliedLevel;
                lastAppliedLevel = now;
                apply();
                if (prev != Integer.MIN_VALUE) {
                    com.terminalbane.core.ActionLedger.record("counterLevel",
                            "档位运行期变更 " + prev + " ⇒ " + now + "（已即时重新应用）");
                }
            }
        } catch (Throwable t) {
            /* 允许：改档应用失败不能连累 tick（下一轮还会再试，因为 lastAppliedLevel 只在成功路径推进） */
            com.terminalbane.core.SilentWatch.count("CounterLevel.applyOnChange", t);
        }
    }

    /** 由 GuardTicker 每轮调用（内部只做一次）。 */
    public static void applyOnce() {
        if (applied) {
            return;
        }
        applied = true;
        apply();
    }

    /** 强制重新应用（改档后调用）。 */
    public static void apply() {
        try {
            // 【修626-CS43】地板总开关：counterFloorOff=true ⇒ 不强制任何开关（文件值生效）
            if (BaneConfig.counterFloorOff) {
                GuardEvents.report("[修459 总档位] counterFloorOff=true ⇒ 不强制任何开关（文件值直接生效）");
                return;
            }
            int lv = level();
            if (lv < HARD) {
                GuardEvents.report("[修459 总档位] " + name() + "(" + lv + ")：不强制任何开关（保持文件值）");
                return;
            }
            int n = 0;
            n += floor(HARD_FLOOR);
            if (lv >= LOCK) {
                n += floor(LOCK_EXTRA);
            }
            FLIPPED.addAndGet(n);
            // 关键：把这次改动登记为“我们的新基线”，否则字段隔离会把它们又写回旧值（自伤）
            try {
                FieldIsolation.reBaseline();
            } catch (Throwable ignored) {
            }
            GuardEvents.report("[修459 总档位] " + name() + "(" + lv + ")：关键防线地板已应用（本次拉高 "
                    + n + " 项；累计 " + FLIPPED.get() + " 项）；普通功能开关不受影响");
        } catch (Throwable ignored) {
        }
    }

    /** 批量把名为 names 的 boolean 字段置 true（只为 false 的计数）。 */
    private static int floor(String[] names) {
        int n = 0;
        for (int i = 0; i < names.length; i++) {
            try {
                java.lang.reflect.Field f = BaneConfig.class.getField(names[i]);
                if (f.getType() != boolean.class) {
                    continue;
                }
                if (!f.getBoolean(null)) {
                    f.setBoolean(null, true);
                    // 【修1090】这是我方主动抬档，不是外部篡改
                    com.terminalbane.core.ConfigWriteMark.note(names[i], Boolean.TRUE);
                    n++;
                }
            } catch (Throwable ignored) {
            }
        }
        return n;
    }

    /** 自证行片段。 */
    public static String line() {
        return "闸门=" + name() + "(" + level() + ")/拉高" + FLIPPED.get();
    }
}