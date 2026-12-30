package com.terminalbane.agent;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * 【第32轮修240 e6】关键开关看门狗（agent 侧）。
 * <p>攻击面：对手把 {@code AgentConfig.enabled=false} 之类<b>编译期直调/putstatic 直写</b>进自己 jar ——
 * 公开字段写入<b>没有钩子，写入瞬间拦不住</b>（诚实边界：抓不到写者）。
 * <p>等效处置：周期把 GUARD_BOOL 字段与"最近一次配置装载"的快照比对 ⇒ 漂移即<b>还原 + 记账</b>；
 * 配置装载活动（{@code p.load} 发生）2 秒内不算漂移 —— 那是 GUI/热重载的合法通道（修223 令牌路径）。
 */
public final class GuardDog {
    private static volatile Map<String, String> SNAP;
    private static volatile long LAST_WARN;

    /** 【修309】危险开关判据（漂移即无条件还原）：句柄面 / 反射面 / 类定义面 / 第三方 Unsafe 面。
     *  这些键一旦在运行期被打开，可能拦死第三方 mod 自举所需的句柄（实测崩溃链见 {@link #check}）。 */
    private static boolean isDangerousKey(String k) {
        if (k == null) {
            return false;
        }
        String l = k.toLowerCase(java.util.Locale.ROOT);
        return l.contains("unsafe") || l.contains("reflect") || l.contains("define") || l.contains("attach");
    }

    /**
     * 【修720】用户功能开关：看门狗**只告警、不还原**。
     *
     * <p>14:18:41 局实证：mod 把 {@code allReturnStructural} 写成 true（用户点控制器登记），
     * 看门狗按旧快照把它还原成 false ⇒ 结构全返回整局没生效，用户看到的就是“开了没用”。
     * 保护“对手 putstatic 写开/关”的价值在这里远小于“用户自己的开关必须生效”。
     */
    private static boolean isUserToggleKey(String k) {
        return "allReturnStructural".equals(k);
    }

    private GuardDog() {
    }

    public static void check(AgentConfig cfg) {
        try {
            if (cfg == null) {
                return;
            }
            // 【修1024 P0-3】安全键下限**完整比对**（bool + int + 名单内容）：
            //   旧 GuardDog 只覆盖 GUARD_BOOL_KEYS 的布尔键 ⇒ safeMode/interceptionTier/restoreClasses
            //   这类"一行静默降级"的键没人管。这里由 SecurityFloor 统一兜底（还原 + WARN + 台账）。
            try {
                SecurityFloor.checkFull(cfg);
            } catch (Throwable t1024) {
                AgentLog.count("silent:securityFloor");
            }
            long now = TrustedClock.monoMillis();
            // 【修309 止血】危险开关（句柄面 / 反射面 / 类定义面 / 第三方 Unsafe 面）**不受 15s 合法窗保护**：
            // 实测崩溃链：`blockThirdPartyUnsafe` 运行期被置 true ⇒ `ReflectGuard.SINGLE_BLOCK=true`
            // ⇒ 哑火 `com.example.othermod.api.PLZBase` 的 `ClassLoader_defineClass0` 句柄入口
            // ⇒ 它在 `common_setup` 里要 defineHiddenClass ⇒ NPE ⇒ registry 阶段整局崩（crash-22.08.42）。
            // ⇒ 这些键一旦与快照不一致，**立即**还原（不等窗口、不等热重载）。
            try {
                Map<String, String> cur309 = new HashMap<String, String>();
                for (int i = 0; i < AgentConfig.GUARD_BOOL_KEYS.length; i++) {
                    String k = AgentConfig.GUARD_BOOL_KEYS[i];
                    if (!isDangerousKey(k)) {
                        continue;
                    }
                    try {
                        Field f = AgentConfig.class.getField(k);
                        cur309.put(k, String.valueOf(f.get(cfg)));
                    } catch (Throwable ignored) {
                    }
                }
                // 【修620】合法写窗（界面/桥）优先：15 秒内有过合法写活动 ⇒ 本轮**不做**危险键还原
                //   （修309 的崩溃场景是第三方 putstatic 直写，不伴随任何文件/UI 活动 ⇒ 照旧会被抓）
                boolean legit620 = false;
                try {
                    legit620 = (TrustedClock.monoMillis() - AgentConfig.lastLoadActivityMs()) < 15000L;
                } catch (Throwable ignored) {
                }
                if (legit620) {
                    SNAP = null; // 合法通道改过 ⇒ 下轮重取快照（采信）
                }
                if (SNAP != null && !legit620) {
                    for (Map.Entry<String, String> en : cur309.entrySet()) {
                        String was = SNAP.get(en.getKey());
                        if (was != null && !was.equals(en.getValue())) {
                            try {
                                Field f = AgentConfig.class.getField(en.getKey());
                                f.set(cfg, Boolean.parseBoolean(was));
                            } catch (Throwable ignored) {
                            }
                            AgentLog.warn("[修309] 危险开关漂移 ⇒ 立即还原（不受合法窗保护）：" + en.getKey()
                                    + " " + en.getValue() + "→" + was);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // 【修301】窗口 2s → 15s：覆盖「GUI 反射双写 → 约 0.6s 后落盘 → 最多 10s 后热重载」的完整合法链路。
            // 实测误报链（本车定因）：21:02:56 热重载「令牌校验通过」blockThirdPartyUnsafe=false→true，
            // 21:03:06（10s 后）看门狗就把它当真漂移还原回 false —— **自己的合法修改被自己还原**。
            // 真攻击（对手 putstatic/反射直写我方 agent 字段）不会伴随任何文件/UI 活动 ⇒ 照旧会被还原。
            if (now - AgentConfig.lastLoadActivityMs() < 15000L) {
                SNAP = null; // 有合法写通道活动 ⇒ 下轮重取快照
                return;
            }
            Map<String, String> cur = new HashMap<String, String>();
            for (int i = 0; i < AgentConfig.GUARD_BOOL_KEYS.length; i++) {
                String k = AgentConfig.GUARD_BOOL_KEYS[i];
                try {
                    Field f = AgentConfig.class.getField(k);
                    cur.put(k, String.valueOf(f.get(cfg)));
                } catch (Throwable ignored) {
                }
            }
            if (SNAP == null) {
                SNAP = cur;
                return;
            }
            for (Map.Entry<String, String> en : cur.entrySet()) {
                String was = SNAP.get(en.getKey());
                if (was == null || was.equals(en.getValue())) {
                    continue;
                }
                if (isUserToggleKey(en.getKey())) {
                    // 【修720】用户开关漂移：只告警，不还原（还原=功能静默失效）
                    if (now - LAST_WARN > 5000L) {
                        LAST_WARN = now;
                        AgentLog.warn("[修720] 用户开关漂移（不还原）：" + en.getKey()
                                + " " + was + "→" + en.getValue() + "（看门狗只保护安全键）");
                    }
                    continue;
                }
                { // 还原（安全键）
                    try {
                        Field f = AgentConfig.class.getField(en.getKey());
                        f.set(cfg, Boolean.parseBoolean(was)); // 还原
                    } catch (Throwable ignored) {
                    }
                    if (now - LAST_WARN > 5000L) {
                        LAST_WARN = now;
                        AgentLog.warn("[修240] 关键开关被越权改写 ⇒ 已还原：" + en.getKey()
                                + " " + en.getValue() + "→" + was + "（字段写入无钩子，事后还原；写者不可考=诚实边界）");
                    }
                    // 【修301】落盘审计：还原时刻 / 键 / 前后值 / 距上次「合法写通道活动」多久
                    //（用于对账：真攻击应表现为 sinceLoadActivityMs 很大；合理 UI 操作已被 15s 窗豁免，不该出现在这里）
                    try {
                        java.io.FileWriter fw301 = new java.io.FileWriter(
                                "/storage/emulated/0/FCL/terminalbane-switch-tamper.log", true);
                        try {
                            fw301.write(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                                    .format(new java.util.Date()) + " | " + en.getKey() + " "
                                    + en.getValue() + "→" + was + " | sinceLoadActivityMs="
                                    + (now - AgentConfig.lastLoadActivityMs()) + "\n");
                        } finally {
                            fw301.close();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            // 【修1283】采信本轮结果重建快照：用户开关告警后不再每 10s 重复告警；
            //   安全键已按 was 还原，重建后记录的是还原后的值（不会下轮再报一次）。
            try {
                Map<String, String> snapNext = new HashMap<String, String>();
                for (int i = 0; i < AgentConfig.GUARD_BOOL_KEYS.length; i++) {
                    String k = AgentConfig.GUARD_BOOL_KEYS[i];
                    try {
                        Field f = AgentConfig.class.getField(k);
                        snapNext.put(k, String.valueOf(f.get(cfg)));
                    } catch (Throwable ignored) {
                    }
                }
                SNAP = snapNext;
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }
}
