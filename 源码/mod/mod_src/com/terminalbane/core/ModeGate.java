package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【2026-10-21 · 评审 P0-1】**模式闸：一个入口回答“此刻能不能改世界/改实体/改背包/改战斗”**。
 *
 * <p>背景（评审 P0-1）：`safeMode`/`labMode` 原先靠每个入口手写检查；实际有 6 类事件入口完全没检查，
 * 于是“安全模式=只记录不干预”在运行期不成立（左键物品仍被 discard、背包仍被还原、第三方拆方块仍被取消）。
 * 本类把判据收成一个地方，并要求**所有会改状态的入口第一行调用 {@link #skip(String)}**。
 *
 * <p>语义区分：
 * <ul>
 *   <li>{@link #observationOnly()} = `safeMode`：只观测，不动作；</li>
 *   <li>{@link #strictBaseline()} = `labMode`：研究档，剑只保留原版数值/工具行为，不做主动干预；</li>
 *   <li>{@link #noIntervention()} = 二者之一；所有“改世界/改实体/改背包/改战斗”的动作都应在它为 true 时让路。</li>
 * </ul>
 *
 * <p>“只记录”不丢：{@link #skip(String)} 在让路时仍累计计数（见 {@link #line()}），
 * 事故复盘能看出“哪个入口因为模式被跳过多少次”。
 *
 * <p>注意：本类**只做模式判定**，不判断“功能开关”（leftClickKill / hitLightning / blockGuard…）。
 * 功能开关由各入口自己判断；模式闸必须排在最前面。
 */
public final class ModeGate {

    /** 跳过的计数：入口标签 → 次数。 */
    private static final Map<String, AtomicLong> SKIPPED = new ConcurrentHashMap<>();

    private ModeGate() {
    }

    /** 安全模式（marker/系统属性已在 BaneConfig.load 并入 safeMode）。 */
    public static boolean observationOnly() {
        try {
            // 【修698】读封条：第三方写 BaneConfig.safeMode=true 不再能让事件入口整体让路。
            return DefenseSeal.safeMode();
        } catch (Throwable t) {
            // 配置都读不到时按“只观测”处理：宁可少打一刀，不可在异常态改世界。
            return true;
        }
    }

    /** 研究档：普通剑基线，不做主动干预（除只读诊断/世界修复由各自负责）。 */
    public static boolean strictBaseline() {
        try {
            return DefenseSeal.labMode();
        } catch (Throwable t) {
            return true;
        }
    }

    /** 是否禁止一切主动干预（安全模式或研究档）。 */
    public static boolean noIntervention() {
        ModeSession.reconcile();
        return observationOnly() || strictBaseline();
    }

    /**
     * 统一入口：需要让路时记一笔并返回 true；可以动手时返回 false。
     * <p>用法（必须是方法体第一句）：`if (ModeGate.skip("HitAnyEntity")) return;`
     */
    public static boolean skip(String tag) {
        if (!noIntervention()) {
            return false;
        }
        noteSkip(tag);
        return true;
    }

    /** 只计数，不参与判定（给“已经进入但决定不动”的入口用）。 */
    public static void noteSkip(String tag) {
        try {
            String key = (tag == null || tag.isEmpty()) ? "?" : tag;
            SKIPPED.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许：计数失败不能反过来影响模式判定 */
        }
    }

    /** 某个入口被模式闸跳过多少次（诊断/测试用）。 */
    public static long skipped(String tag) {
        try {
            AtomicLong n = SKIPPED.get(tag);
            return n == null ? 0L : n.get();
        } catch (Throwable t) {
            return 0L;
        }
    }

    /** 清空计数（测试隔离用）。 */
    public static void reset() {
        try {
            SKIPPED.clear();
        } catch (Throwable ignored) {
            /* 允许：清理失败不影响判定 */
        }
    }

    /** 自证行：模式 + 最近跳过的入口（Top3）。 */
    public static String line() {
        try {
            if (!noIntervention()) {
                return "放行";
            }
            String mode = observationOnly() ? "安全" : "研究";
            StringBuilder sb = new StringBuilder();
            SKIPPED.entrySet().stream()
                    .sorted((a, b) -> Long.compare(b.getValue().get(), a.getValue().get()))
                    .limit(3)
                    .forEach(e -> {
                        if (sb.length() > 0) {
                            sb.append('/');
                        }
                        sb.append(e.getKey()).append(':').append(e.getValue().get());
                    });
            return mode + (sb.length() == 0 ? "(无跳过)" : "(" + sb + ")");
        } catch (Throwable t) {
            return "?";
        }
    }
}
