package com.terminalbane.agent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AP · 2026-10-11】**A：行为级追封**（不靠类名、不靠方法形状，只看它**干了什么**）。
 *
 * <p><b>要治的病</b>：对手只要**每个实例随机化类名 + 方法名**，我们按名字/形状的点名就全落空
 * （指纹追封要求 ≥2 个独特方法名重合）。但它的**行为**藏不住：它必须**每 tick 把被清掉的实体加回来**、
 * 必须动实体表、必须重建链。
 *
 * <p><b>做法</b>：mod 侧在"第三方把实体加回来 / 动我方容器 / 写我方记录"这些点上把**调用者**投递进来
 * （{@link TBAgent#noteBehavior}，经 OursOnly 校验）；本类做**滑窗计数**：同一调用者类在 {@link #WINDOW_MS}
 * 内到达 {@link #NEED} 次 ⇒ 判定为"行为犯" ⇒ **当场加入封印名单 + 立即 retransform 生效**
 * （不换类名也封不到它的问题就此闭环）。
 *
 * <p>台账 tag {@code behaviorSeal}；自证 {@link #summary()}。
 */
final class BehaviorSeal {

    /** 行为证据滑窗与阈值。 */
    private static final long WINDOW_MS = 5000L;
    private static final int NEED = 3;
    /** 【修626-AS · E】长窗：**5 次 / 60 秒**也判行为犯（治"每 6 秒复活一次"的慢速对手）。 */
    private static final long LONG_WINDOW_MS = 60000L;
    private static final int LONG_NEED = 5;
    /** 同一时刻最多追封多少类（防误伤/防雪崩）。 */
    private static final int MAX_SEALS = 16;
    public static final AtomicLong REPORTS = new AtomicLong();
    public static final AtomicLong SEALED = new AtomicLong();
    private static final Map<String, long[]> WINDOW = new ConcurrentHashMap<String, long[]>();
    private static volatile String lastNote = "无";

    private BehaviorSeal() {
    }

    /** mod 侧投递的行为证据：className = 调用者类（点或斜杠都行），why = 行为描述。 */
    static void note(final AgentConfig cfg, String className, String why) {
        try {
            if (cfg == null || className == null || className.length() < 4 || !cfg.behaviorSeal) {
                return;
            }
            // 【修1024 A7】行为追封属"主动进攻"：防御档（1）不自动封第三方；观测档（0）也停。
            if (!TierAlign.allowsAutoOffense(cfg)) {
                AgentLog.throttled("behaviorOffTier",
                        "[修1024 档位] 行为追封在防御/观测档不启用（生效档="
                                + TierAlign.effectiveTier(cfg) + "）");
                return;
            }
            REPORTS.incrementAndGet();
            String slash = className.replace('.', '/');
            long now = System.currentTimeMillis();
            long[] rec = WINDOW.get(slash);
            if (rec == null) {
                rec = new long[4];
                WINDOW.put(slash, rec);
            }
            int hits;
            synchronized (rec) {
                if (now - rec[1] > WINDOW_MS) {
                    rec[0] = 0L;
                }
                rec[0]++;
                rec[1] = now;
                hits = (int) rec[0];
            }
            // 长窗判据
            int longHits;
            synchronized (rec) {
                if (now - rec[2] > LONG_WINDOW_MS) {
                    rec[2] = now;
                    rec[3] = 0L;
                }
                rec[3]++;
                longHits = (int) rec[3];
            }
            if (hits < NEED && longHits < LONG_NEED) {
                return;
            }
            // 【修1050】审查 P2-7：上限判定与自增必须原子（旧写法两个线程可同时通过检查 ⇒ 超封）
            if (SEALED.get() >= MAX_SEALS) {
                return;
            }
            // 是我方/原版/框架类 ⇒ 绝不追封（防误伤）
            if (OursNamespace.isOursName(slash) || slash.startsWith("net/minecraft/")
                    || slash.startsWith("net/minecraftforge/") || slash.startsWith("java/")
                    || slash.startsWith("org/spongepowered/") || slash.startsWith("cpw/")) {
                return;
            }
            if (!cfg.sealClasses.contains(slash)) {
                SealProvenance.noteAuto(slash, "行为追封");   // 【修650】自动判据 ⇒ 不算用户意图
                cfg.sealClasses.add(slash);
            }
            SealGate.markSealedOnce(slash);
            long n = SEALED.incrementAndGet();
            if (n > MAX_SEALS) {
                // 并发下越界的那个回退计数并放弃（保守：宁少封不多封）
                SEALED.decrementAndGet();
                return;
            }
            lastNote = slash.replace('/', '.') + "（" + why + "，短窗 " + hits + " 次/长窗 " + longHits + " 次）";
            AgentLog.warn("[修626-AP 行为追封] " + slash.replace('/', '.')
                    + " 在 " + (WINDOW_MS / 1000) + " 秒内 " + hits + " 次「" + why
                    + "」⇒ 判定为行为犯 ⇒ 已加入封印名单并立即补封（第 " + n + " 个）");
            ActionLedger.record("behaviorSeal", slash.replace('/', '.') + "｜行为=" + why
                    + "｜滑窗=" + hits + " 次｜已加入封印并补封");
            // 立即补封（类已加载 ⇒ 必须 retransform 才生效）
            try {
                TBAgent.retrofitClassesByNames(java.util.Collections.singletonList(slash));
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    static String summary() {
        return "行为追封=封" + SEALED.get() + "/证" + REPORTS.get() + "（最近：" + lastNote + "）";
    }
}
