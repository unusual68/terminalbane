package com.terminalbane.agent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BH · 3】**引用返回方法封印的"对手例外"**。
 *
 * <p>背景：`SEAL_NO_REF_RETURN`（默认开）让**返回引用类型**的方法一律不封 —— 因为把引用方法封成
 * "恒返回默认值"会给调用者送出 `null` ⇒ 历史事故（注册 null、层定义 null、渲染帧 NPE）都是这么崩的。
 * 但代价是：对手把"复活/守护"逻辑写进返回 `List`/`Map`/自定义类的方法里，就**完全躲过封印** ✗。
 *
 * <p>本刀：**只对"点名对手"**（drillTargets 命中 或 sealClasses 点名）解禁引用封印 ——
 * 历史崩溃全部发生在**原版/框架**类上，而点名对手的类**不是**那些路径 ⇒ 既补上攻击面，又不碰会崩的地方。
 * 另外封印前后仍过 {@link PreSealVerify}（过不了 JVM 校验就放弃）⇒ 双保险。
 */
final class RefSeal {

    public static final AtomicLong ALLOWED = new AtomicLong();
    private static volatile String lastNote = "-";

    private RefSeal() {
    }

    /** 这个类是否允许"封引用返回方法"。 */
    static boolean allowRefReturns(AgentConfig cfg, String classSlash) {
        try {
            if (classSlash == null || cfg == null) {
                return false;
            }
            // 【修626-CI】★默认不做★：实机三次崩溃（09:52 搜索树 / 11:36 YukariSummonerItem）都源于
            //   "封了返回引用的方法 ⇒ 对方代码拿到 null ⇒ NPE 崩游戏" ⇒ 引用封印的收益是**推测的**，
            //   代价是**确定的**。要恢复需显式打开 refSealOpponents=true（并在提议制下逐类批准）。
            if (!cfg.refSealOpponents) {
                return false;
            }
            String dot = classSlash.replace('/', '.');
            if (DrillTargets.isDrill(dot)) {
                ALLOWED.incrementAndGet();
                lastNote = dot + "（对练靶/点名对手）";
                return true;
            }
            for (String c : cfg.sealClasses) {
                if (c != null && c.length() > 3 && classSlash.contains(c.replace('.', '/'))) {
                    ALLOWED.incrementAndGet();
                    lastNote = dot + "（封印名单）";
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static String summary() {
        return "引用封印例外=" + ALLOWED.get() + "（最近：" + lastNote + "）";
    }
}
