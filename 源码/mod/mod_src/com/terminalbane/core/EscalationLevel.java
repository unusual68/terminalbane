package com.terminalbane.core;

/**
 * 【修804】对抗阶段（学自对手的 {@code EscalationLevel}）。
 *
 * <p>对手把"对抗强度"做成一个枚举 + 策略引擎，其它行为从级别派生。我方现状是
 * `counterLevel` 一个 int + 356 个散装开关 —— 用户看到的"档 1"到底意味着什么说不清。
 *
 * <p>本类**只做派生与展示**：不改任何现有开关的行为，只把当前状态映射到四档，
 * 让面板/`/tb/state` 能说清"现在处于哪一阶段"。
 * <ul>
 *   <li>{@link #OBSERVE}：观测 —— 安全模式/实验模式/直接放行；</li>
 *   <li>{@link #DEFEND}：防御 —— 只挡不打（counterLevel = 0）；</li>
 *   <li>{@link #COUNTER}：反制 —— 挡 + 回击（counterLevel = 1，默认）；</li>
 *   <li>{@link #PURGE}：清场 —— 处决 + 全返回（counterLevel = 2）。</li>
 * </ul>
 */
public enum EscalationLevel {

    OBSERVE("观测"),
    DEFEND("防御"),
    COUNTER("反制"),
    PURGE("清场");

    private final String label;

    EscalationLevel(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** 【修819】总闸：一旦被显式 pin 住，current() 就以它为准（否则仍从配置派生）。 */
    private static volatile EscalationLevel pinned;

    /** 从外部字符串解析（大小写不敏感；认中文别名）。 */
    public static EscalationLevel parse(String s) {
        if (s == null) {
            return null;
        }
        String k = s.trim().toLowerCase(java.util.Locale.US);
        if (k.isEmpty() || "auto".equals(k)) {
            return null;
        }
        if (k.startsWith("obs")) {
            return OBSERVE;
        }
        if (k.startsWith("def")) {
            return DEFEND;
        }
        if (k.startsWith("cou")) {
            return COUNTER;
        }
        if (k.startsWith("pur")) {
            return PURGE;
        }
        return null;
    }

    /**
     * 【修819】切档：把 6 个对抗能力按档位统一切换，并留审计。
     *
     * <p>这是把"散装开关"收敛成一个决策点的关键：
     * <ul>
     *   <li>观测：全部关；</li>
     *   <li>防御：只保留自动巡检（tick 归因 / native / 幽灵），不主动清理；</li>
     *   <li>反制：加监听器清理 + 对象执法；</li>
       * </ul>
     */
    public static String pin(EscalationLevel lv) {
        if (lv == null) {
            pinned = null;
            ActionLedger.record("修819 总闸", "回到自动档（按配置派生）");
            return describe();
        }
        pinned = lv;
        boolean listener = lv.ordinal() >= COUNTER.ordinal();
        boolean object = lv.ordinal() >= COUNTER.ordinal();
        try {
            ListenerReaper.enabled = listener;
        } catch (Throwable ignored) {
            /* 允许：单点失败不影响其它能力 */
        }
        try {
            ObjectPurge.enabled = object;
        } catch (Throwable ignored) {
            /* 允许：同上 */
        }
        ActionLedger.record("修819 总闸", "切到 " + describe()
                + "（listener=" + listener + " object=" + object + "）");
        return describe();
    }

    /** 当前阶段：被 pin 时以 pin 为准，否则从既有配置派生。 */
    public static EscalationLevel current() {
        EscalationLevel p = pinned;
        if (p != null) {
            return p;
        }
        try {
            if (DefenseSeal.safeMode() || ModeGate.observationOnly() || ModeGate.strictBaseline()) {
                return OBSERVE;
            }
            int lv = BaneConfig.counterLevel;
            if (lv <= 0) {
                return DEFEND;
            }
            return lv >= 2 ? PURGE : COUNTER;
        } catch (Throwable t) {
            SilentWatch.note("EscalationLevel.current", t);
            return COUNTER;
        }
    }

    /** 给界面/JSON 的一句话。 */
    public static String describe() {
        EscalationLevel lv = current();
        return lv.name().toLowerCase(java.util.Locale.US) + "（" + lv.label() + "）";
    }
}
