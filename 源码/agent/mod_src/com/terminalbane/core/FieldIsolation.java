package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修291 · 取长补短②字段隔离】我方关键字段自保护（守护告警 / 可选回写）。
 * <p>
 * 手段背景：对手可用「改调用 + 字段隔离」把我们的字段读写改指到同名字段，使我们写它无效；
 * 反过来，对手也能直接把我们的**关键开关**（防御总开关、守护类开关）改成 false 让我们哑火
 * （历史上出现过「把开关改了让我们整体停摆」的思路）。
 * <p>
 * 本类守住一组「安全底线字段」：每 0.5 秒比对一次基线快照，发现被外部改动即：
 * <ul>
 *   <li>记账 + 日志 + 聊天栏提示（默认）；</li>
 *   <li>若 {@code BaneConfig.fieldIsolationRewrite} 打开 ⇒ 额外**回写**成基线值。</li>
 * </ul>
 * 为什么默认只告警不回写：K 菜单里的合法开关操作也会改这些字段，无来源判据时回写会误伤用户操作；
 * 确认对手在改之后，把回写开关打开即可。
 */
public final class FieldIsolation {

    /** 受保护字段（类名#字段名；反射访问，字段不存在就跳过 ⇒ 与 BaneConfig 的字段增删解耦）。 */
    private static final String[] GUARDED = {
            "com.terminalbane.core.BaneConfig#defenseEnabled",
            // 【修698】封条字段也进字段哨兵（500ms 告警/回写兜底；封条才是决策权威）：
            //   ModeGate/MixinGate/clientHooks 等直读点已改封条，这里防“第三方改字段后界面显示与实际不一致”。
            "com.terminalbane.core.BaneConfig#safeMode",
            "com.terminalbane.core.BaneConfig#labMode",
            "com.terminalbane.core.BaneConfig#clientHooks",
            "com.terminalbane.core.BaneConfig#fakeHolderInvulnerable",
            "com.terminalbane.core.BaneConfig#attackFakePlayers",
            "com.terminalbane.core.BaneConfig#wardDeathGuard",
            "com.terminalbane.core.BaneConfig#dataWriteGuard",
            "com.terminalbane.core.BaneConfig#invGuard",
            "com.terminalbane.core.BaneConfig#healthAlwaysFull",
            // 【接手轮 · 复核 P2】原来这里有一项 `...BaneConfig#true` —— `true` 是**关键字**，
            //   不可能存在这个字段名 ⇒ 永远命不中的死项（没有任何告警）。已删除。
            "com.terminalbane.core.BaneConfig#clientObjectGuard",
            "com.terminalbane.core.BaneConfig#bytecodeGuardEnabled",
            "com.terminalbane.core.BaneConfig#watchdog",
            "com.terminalbane.core.BaneConfig#tcclGuard",
            "com.terminalbane.core.BaneConfig#respawnLock",
            "com.terminalbane.core.BaneConfig#lifeSourceTrace",
            "com.terminalbane.core.BaneConfig#resourceSentry",
            "com.terminalbane.core.BaneConfig#nativeDeny",
            "com.terminalbane.core.BaneConfig#storeSentinel",
            "com.terminalbane.core.BaneConfig#refSweep",
            // 【CR88f · M-3】CR88a~CR88f 新增的观测/防御开关也纳入关键字段守护
            "com.terminalbane.core.BaneConfig#fieldReconcile",
            "com.terminalbane.core.BaneConfig#readTrap",
            "com.terminalbane.core.BaneConfig#eventCancelAudit",
            "com.terminalbane.core.BaneConfig#tagSentinel",
            "com.terminalbane.core.BaneConfig#tagSentinelPositive", // 【tbred B1】正向面：被改成 false ⇒ 底牌静默降级
            "com.terminalbane.core.BaneConfig#capabilityAudit",
            "com.terminalbane.core.BaneConfig#capabilityAuditScore", // 【tbred B2】分级/建议点名：被改成 false ⇒ 扩展面静默
            "com.terminalbane.core.BaneConfig#eventArbiter", // 【tbred B3】事件对账被改成 false ⇒ 竞位面静默
            "com.terminalbane.core.BaneConfig#identityAudit",
            "com.terminalbane.core.BaneConfig#entryProbe",
            // 【修1090】击杀链关键开关：最近四轮新增的手段，对手拨一下就是静默失效。
            "com.terminalbane.core.BaneConfig#settlementTakeover",
            "com.terminalbane.core.BaneConfig#executionQueue",
            "com.terminalbane.core.BaneConfig#slotPinpoint",
            "com.terminalbane.core.BaneConfig#itemIdentityMark",
            "com.terminalbane.core.BaneConfig#swordIdentityFix",
            "com.terminalbane.core.BaneConfig#distanceSpoof",
            "com.terminalbane.core.BaneConfig#attributeSuppress",
            "com.terminalbane.core.BaneConfig#aiDisarm",
            "com.terminalbane.core.BaneConfig#sealOpponentHeal",
            "com.terminalbane.core.BaneConfig#sealOpponentRespawn",
            "com.terminalbane.core.BaneConfig#semanticKill",
            "com.terminalbane.core.BaneConfig#terminalReplay",
            "com.terminalbane.core.BaneConfig#fieldBacktrack",
    };

    private static final Map<String, Boolean> SNAPSHOT = new ConcurrentHashMap<>();

    private static long lastTick;
    private static long alerts;
    private static long rewrites;
    /** 【修299】K 菜单是否开着：开着期间的改动视为「用户合法操作」（不回写）；关闭那一刻自动重基线。 */
    private static volatile boolean uiWasOpen;

    /** 每次检测：与基线不一致 ⇒ 记账 + 告警（可选回写）。 */
    public static void tick(boolean uiOpen) {
        try {
            if (!BaneConfig.fieldIsolation) {
                return;
            }
            // 【修299·补全②】K 菜单豁免：用户在控制台里改开关 = 合法操作，不算「被外部改写」；
            // 菜单关闭那一刻把当前值登记为新基线 ⇒ 因此回写可以安全默认打开（fieldIsolationRewrite=true）。
            if (uiOpen) {
                uiWasOpen = true;
                return;
            }
            if (uiWasOpen) {
                uiWasOpen = false;
                reBaseline();
            }
            long now = TrustedClock.monoMillis();
            if (now - lastTick < 500L) {
                return;
            }
            lastTick = now;
            for (String key : GUARDED) {
                try {
                    int h = key.indexOf('#');
                    Class<?> c = Class.forName(key.substring(0, h));
                    Field f = c.getDeclaredField(key.substring(h + 1));
                    if (f.getType() != boolean.class || !Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    f.setAccessible(true);
                    boolean cur = f.getBoolean(null);
                    Boolean base = SNAPSHOT.get(key);
                    if (base == null) {
                        SNAPSHOT.put(key, cur);
                        // 【修367-W33】基线合理性：仅对「关键防线键」（令牌守卫集合，天然应当为 true）检查；
                        // 【车45EE ·修595】普通可关开关（如 watchdog=用户主动降载）不再误报。
                        if (BaneConfig.isGuardBoolKey(f.getName())) {
                            BaselineAudit.checkSwitchBase(f.getName(), cur);
                        }
                        continue;
                    }
                    if (cur != base) {
                        alerts++;
                        String fn = f.getName();
                        // 【修1090】自写宽限：用户/桥/菜单刚改过 ⇒ 登记为新基线，不算外部改写。
                        if (ConfigWriteMark.recent(fn)) {
                            SNAPSHOT.put(key, Boolean.valueOf(cur));
                            continue;
                        }
                        if (BaneConfig.fieldIsolationRewrite) {
                            f.setBoolean(null, base);
                            ConfigWriteMark.note(fn, Boolean.valueOf(base));
                            rewrites++;
                            GuardEvents.reportThrottled("fieldiso291",
                                    "【字段隔离】关键开关被外部改动 → 已回写：" + fn);
                        } else {
                            GuardEvents.reportThrottled("fieldiso291",
                                    "【字段隔离】关键开关被外部改动 → 已记账（回写开关=关）：" + fn);
                        }
                        TerminalBaneMod.LOGGER.info("[字段隔离] 字段 {} 被外部改写：{} → {}（回写={}）",
                                fn, base, cur, BaneConfig.fieldIsolationRewrite);
                        if (BaneConfig.fieldIsolationRewrite) {
                            SNAPSHOT.put(key, base);
                        } else {
                            SNAPSHOT.put(key, cur);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把当前值重新登记为基线（K 菜单合法改开关后调用，避免误报）。 */
    public static void reBaseline() {
        try {
            for (String key : GUARDED) {
                try {
                    int h = key.indexOf('#');
                    Field f = Class.forName(key.substring(0, h)).getDeclaredField(key.substring(h + 1));
                    f.setAccessible(true);
                    SNAPSHOT.put(key, f.getBoolean(null));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static String stats() {
        return "字段隔离[告警=" + alerts + " 回写=" + rewrites + " 基线=" + SNAPSHOT.size()
                + " 回写开关=" + BaneConfig.fieldIsolationRewrite + "]";
    }

    private FieldIsolation() {
    }
}