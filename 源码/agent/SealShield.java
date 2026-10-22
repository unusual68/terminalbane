package com.terminalbane.agent;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BF · 2026-10-11】**禁封方法名单** —— 这些方法一旦被"封印"（方法体改成恒返回默认值），
 * 实体会**初始化不完整**，于是"召唤它就崩"。
 *
 * <p><b>实机崩溃复盘（21:07，放混沌凋零崩）**：
 * <pre>
 * NPE: "dataitem" is null
 *   at SynchedEntityData.m_276349_ ← 取同步数据项
 *   at SynchedEntityData.m_135381_ (defineId)
 *   at LivingEntity.m_21153_ (setHealth) ← 构造器里调用
 *   at LivingEntity.&lt;init&gt; … ChaosWitherEntity.&lt;init&gt; ← 用生成蛋召唤
 * </pre>
 * 日志显示我们封了 {@code m_8099_}（= {@code defineSynchedData}）**26 次**、{@code m_142109_} 54 次、
 * {@code registerAbilities} 25 次 ⇒ 实体的**同步数据/属性根本没注册** ⇒ 一构造就 NPE。
 *
 * <p>纪律：**"封一个生物"可以封它的行为/判断，但绝不能封它的"初始化与注册"** ——
 * 那等于让实体半成品进世界，不是"冻住它"，是"炸游戏"。
 */
final class SealShield {

    /** 禁封方法名（mojmap 与 SRG 都列，命中即跳过封印）。 */
    private static final String[] FORBIDDEN = {
            // —— 同步数据（本次崩溃的直接原因）——
            "defineSynchedData", "m_8099_",
            "defineId", "m_135381_",
            "getItem", "m_276349_",
            "set", "m_135381_",
            // —— 属性/能力注册 ——
            "createAttributes", "m_142109_", "applyAttributes", "registerAbilities",
            // 【2026-10-21 · 日志定因】Forge 实体属性注册入口：封了 ⇒ 实体无 attributes（Yukari 案例）。
            "onEntityAttributeCreation", "getDefaultAttributes", "createLivingAttributes",
            "getMaxHealth", "m_21233_",
            // —— 存档读写（构造/加载期可能被调用）——
            "readAdditionalSaveData", "m_7378_", "addAdditionalSaveData", "m_7380_",
            // —— 生命值访问（构造器会调 setHealth）——
            "setHealth", "m_21153_", "getHealth", "m_21223_",
            // —— 构造器 ——
            "<init>", "<clinit>"
    };

    public static final AtomicLong KEPT = new AtomicLong();
    private static volatile String lastNote = "-";

    private SealShield() {
    }

    /** 这个方法名是不是"绝不允许封印"。 */
    static boolean forbidden(String name) {
        try {
            if (name == null) {
                return false;
            }
            for (int i = 0; i < FORBIDDEN.length; i++) {
                if (FORBIDDEN[i].equals(name)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【修626-CS · 2026-10-12】"方法级裁决放行"计数（**非**禁封名单原因：容器类返回值 / 显示名 / 引用返回）。 */
    public static final AtomicLong METHOD_KEPT = new AtomicLong();
    private static final ConcurrentHashMap<String, Boolean> WARNED = new ConcurrentHashMap<String, Boolean>();
    private static volatile String lastWhy = "-";

    /** 记一笔"本该封、但方法级裁决放行"。
     *
     *  <p>【修626-CS】★这里原来把**所有**放行都写成"禁封名单（初始化/注册类方法）"★ ——
     *  日志看起来像"禁封名单在保护实体"，实际原因可能是"容器类返回值"或"引用返回"。
     *  实测代价：排查 2026-10-12 的 {@code YukariList.getTrackedBackup()} 崩溃时被这句话带偏
     *  （真实原因是 修626-CH「容器类返回值不封」）。现在必须传入真实原因。 */
    static void noteKept(String classSlash, String name, String desc, String why) {
        try {
            boolean forbidden = forbidden(name);
            if (forbidden) {
                KEPT.incrementAndGet();
            } else {
                METHOD_KEPT.incrementAndGet();
            }
            String key = (forbidden ? "F|" : "M|") + classSlash + "#" + name;
            lastNote = classSlash.replace('/', '.') + "#" + name;
            lastWhy = (why == null || why.length() == 0) ? "-" : why;
            if (WARNED.putIfAbsent(key, Boolean.TRUE) == null && WARNED.size() <= 12) {
                AgentLog.warn("[修626-CS 方法级裁决] 不封：" + lastNote + desc + "｜原因：" + lastWhy);
                if (WARNED.size() == 12) {
                    AgentLog.info("[修626-CS 方法级裁决] 后续同类只计数（见自检行「方法级不封=/禁封放行=」）");
                }
            }
            // 两档台账，语义各自准确（旧文档/工具仍在看 sealShield 这一档）
            ActionLedger.record(forbidden ? "sealShield" : "methodKept", lastNote + "｜原因=" + lastWhy);
        } catch (Throwable ignored) {
        }
    }

    static String summary() {
        return "方法级不封=" + METHOD_KEPT.get() + "/禁封放行=" + KEPT.get()
                + "（最近：" + lastNote + "｜原因：" + lastWhy + "）";
    }
}
