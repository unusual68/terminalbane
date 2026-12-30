package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;

/**
 * 【修906→908】**配置写入守卫（扩面版）**。
 *
 * <p>原来只守 3 个根开关（`defenseEnabled/safeMode/labMode`）；但"能不能被杀"还挂在另外十几个
 * 布尔上（`holderWard*`、`attackFakePlayers`、`leftClickKill`、`typeHunt`、`suppressKill`、
 * `immuneDamage/Death`、`commandGuard`…）。同 JVM 的反射把其中任意一个改掉，护体就静默失效。
 *
 * <p>做法（不新增硬编码字段，全部反射）：
 * <ol>
 *   <li>白名单里的 {@code public static boolean} 字段 → 开局快照；</li>
 *   <li>{@code BaneConfig.save()}（界面/命令的合法改动）刷新快照；</li>
 *   <li>每 100 tick 比对：被改写 ⇒ **还原 + 告警 + 台账**（列出改动的键）。</li>
 * </ol>
 * 刻意**不含** `combatMaster`/`damageMode`/`leftClickMode` 等会随 `EscalationLevel`、K 界面正常变化的键。
 */
public final class ConfigDriftGuard {

    /** 防线根开关白名单（只守这些；不存在的字段自动跳过）。 */
    private static final String[] WATCH = {
            "defenseEnabled", "safeMode", "labMode",
            "attackFakePlayers", "leftClickKill", "typeHunt", "suppressKill",
            "holderWard", "holderWardRead", "holderWardNoRemove", "holderWardInvuln",
            "wardDeathGuard", "immuneDamage", "immuneDeath", "healthAlwaysFull",
            "clientHooks", "rendererMute", "eventArbiter",
            "commandGuard", "lethalCommandBlock", "swordStall",
            // 【修1020】补进对手"每刀字段回滚"会碰的防御根开关：回滚后 5 秒内还原并告警
            "fakeHolderInvulnerable", "bareSwordWard", "attackRealPlayers",
            "attackOwnEntities", "swordPact", "swordGuard", "swordParry",
            "swordRefill", "invGuard", "dataWriteGuard", "eventUncancelGuard",
            "attrBaselineFix", "safeSlay",
            // 【20261222 · 建议 7.7】新增剑释放/收容/同步相关开关也纳入“被外部改写即还原”基线
            //   （用户通过配置界面改动时 ConfigDriftGuard.uiEditing=true，保存后 baseline 刷新）。
            "swordRightClickAll", "swordReleaseCrossDimension",
            "swordReleaseClearItems", "swordReleaseClearBlockEntities",
            "immortalCustody", "commandWindowIsolation", "extinctionPersist",
            // 【20261226】事务/格挡反击/事件门范围：被静默关掉会直接削剑的处决与防护
            "executionTxn", "swordParryRiposte", "swordEventGateGlobal"
    };

    private static final Map<String, Boolean> SNAP =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();
    // 【修1020】基线"是否已拍"改 final 容器：旧写法是非 final 静态布尔，会被对手字段回滚清成 false
    //   ⇒ 下一轮 check() 自己重拍基线（等于"配置被改"检测自愈=致盲）。
    private static final java.util.concurrent.atomic.AtomicBoolean HAVE_SNAP =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final java.util.concurrent.atomic.AtomicLong RESTORED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private ConfigDriftGuard() {
    }

    /** 拍/刷新快照。 */
    public static void snapshot() {
        try {
            SNAP.clear();
            for (String n : WATCH) {
                Boolean v = read(n);
                if (v != null) {
                    SNAP.put(n, v);
                }
            }
            HAVE_SNAP.set(true);
        } catch (Throwable t) {
            SilentWatch.note("ConfigDriftGuard.snapshot", t);
        }
    }

    /**
     * 【修1215】"用户正在界面上改配置"标志。
     *
     * <p>2026-12-10 局实证：K 界面（{@code BaneConfigScreen}）打开后逐个改开关，
     * 5 秒内 {@link #check()} 就把这些改动当成"第三方改写"还原成打开界面时的快照 ⇒
     * 用户点「保存并关闭」写下去的是**还原后的旧值** ⇒ 重启一看"又被改回去了"。
     * <p>语义：界面编辑期间**跳过比对**（此时字段变化来自用户），关闭时 {@code save()}
     * 会刷新基线，所以退出后守卫自动恢复工作。
     */
    private static volatile boolean uiEditing;

    /** 由配置界面在 {@code init()} / {@code onClose()} 调用。 */
    public static void setUiEditing(boolean editing) {
        uiEditing = editing;
    }

    /** 【修1217】其它守护（如 StateIntegrity 重放）据此避开"用户正在编辑配置"的窗口。 */
    public static boolean isUiEditing() {
        return uiEditing;
    }

    /** 运行期比对 + 还原。由 EntityPurge 每 100 tick 驱动。 */
    public static void check() {
        try {
            // 【修1215】界面编辑期间不比对：用户手改 ≠ 第三方篡改
            if (uiEditing) {
                return;
            }
            if (!HAVE_SNAP.get()) {
                snapshot();
                return;
            }
            StringBuilder diff = new StringBuilder();
            for (Map.Entry<String, Boolean> e : SNAP.entrySet()) {
                String n = e.getKey();
                Boolean now = read(n);
                if (now == null || now.equals(e.getValue())) {
                    continue;
                }
                if (diff.length() > 0) {
                    diff.append("｜");
                }
                diff.append(n).append(' ').append(e.getValue()).append("→").append(now);
                write(n, e.getValue().booleanValue());
            }
            if (diff.length() == 0) {
                return;
            }
            RESTORED.incrementAndGet();
            last = diff.toString();
            // 【修1221】行为级撤防观测：字段被外部改写 ⇒ 转发对抗态势审计台
            try {
                WarfareAudit.noteDisarm("字段改写: " + last);
            } catch (Throwable ignored) { SilentWatch.note("ConfigDriftGuard.warfare1221", ignored); }
            GuardEvents.reportThrottled("cfgDrift:" + RESTORED.get(),
                    "[修906 配置守卫] 防线开关被运行期改写 ⇒ 已还原｜" + last
                            + "（界面改动走 save()，会刷新基线）");
            try {
                ActionLedger.cause("修906 配置守卫", "运行期改写", last);
            } catch (Throwable ignored) {
                /* 允许 */
            }
        } catch (Throwable t) {
            SilentWatch.note("ConfigDriftGuard.check", t);
        }
    }

    private static Field field(String name) {
        try {
            Field f = BaneConfig.class.getDeclaredField(name);
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != boolean.class) {
                return null;
            }
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Boolean read(String name) {
        try {
            Field f = field(name);
            return f == null ? null : Boolean.valueOf(f.getBoolean(null));
        } catch (Throwable t) {
            return null;
        }
    }

    private static void write(String name, boolean v) {
        try {
            Field f = field(name);
            if (f != null) {
                f.setBoolean(null, v);
                // 【修1090】配置漂移修复是我方写入，别让字段哨兵把它当成外部篡改
                ConfigWriteMark.note(name, Boolean.valueOf(v));
            }
        } catch (Throwable t) {
            SilentWatch.note("ConfigDriftGuard.write", t);
        }
    }

    public static String line() {
        return "配置守卫=守" + SNAP.size() + "键/还原" + RESTORED.get() + "（末次 " + last + "）";
    }
}
