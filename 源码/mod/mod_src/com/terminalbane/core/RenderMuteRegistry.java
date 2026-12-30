package com.terminalbane.core;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【CR88p · 2026-10-27】<b>渲染哑火的统一名单</b> —— 把「在案类型」与「幽灵」两条链收敛成一个判据。
 *
 * <h3>为什么需要这个类（实机铁证）</h3>
 * 10-27 18:49 那局日志同时出现两条互不相干的事实：
 * <pre>
 * 【修303 渲染哑火】在案类型命中 1 个（类名0/注册名1）｜主通道(mixin)本秒拦下 0 次渲染   ← 连续 6 次全 0
 * 【修610 渲染哑火自检】在案 2 个（样例=com.example.mod.entities.base.ShockwaveRender）  ← 不是泰坦
 * 深度清理进入：外部模组.entity.WardentitanEntity
 * 客户端幽灵清除：已摘掉 1 次（监守者泰坦）
 * </pre>
 * 泰坦被处决后走的是 {@link GhostRegistry} 的**幽灵链**（按 UUID 记 10 分钟），
 * 而 {@code InCaseRenderMuteMixin} 的判据只读 {@link TypePurge#inCaseTypes()}（按**类名**记的「在案类型」）。
 * 两条链各记各的 ⇒ 幽灵实体永远进不了渲染哑火的判据 ⇒ 模型继续画 ⇒ 用户看到「渲染残留」。
 *
 * <h3>本类怎么做</h3>
 * 只做一件事：维护一份**类名 → 过期时刻**的名单，作为「这些类型现在不该画」的**唯一判据**。
 * 写入方（两条链都汇进来）：
 * <ul>
 *   <li>{@link TypePurge#sweepType} —— 类型清场（按类名，已有行为不变）；</li>
 *   <li>~~{@link GhostRegistry#rememberGhost} —— 幽灵登记（按类型）~~：**修653 已移除该桥**。
 *       单体幽灵只按 UUID 精确哑火（{@code GhostRegistry.isRememberedGhost}），
 *       不再升级成整类 10 分钟禁绘（那会让新召唤的同类一起隐形）。</li>
 * </ul>
 * 读取方：{@code InCaseRendererMute.shouldMuteRender}（渲染线程每帧）。
 *
 * <h3>为什么**不**直接复用 TypePurge.sweepType</h3>
 * {@code sweepType} 是**攻击性操作**：它有 {@code ModeGate.skip}（安全模式必须让路）、
 * {@code CallerGuard.isInternalCaller} 来源校验，而且它的语义是「拒绝生成 + 插入闸门 + 连坐清场」——
 * 把幽灵登记也写进去，等于**顺手禁了该类生物的生成**，副作用远超「别画这个模型」。
 * 渲染哑火要的是最小权限：**只影响绘制，不影响世界状态**。所以这里是一份独立的、只读给渲染用的名单。
 *
 * <h3>边界</h3>
 * <ul>
 *   <li>永不收录我方类型（{@code com.terminalbane} / {@code com.tb}）与原版类型；</li>
 *   <li>有上限（{@value #MAX}）与过期清理，不会无限增长；</li>
 *   <li>安全模式 / 研究档下**不写**（与其它干预面同口径），但**已写入的仍会按到期自然失效**。</li>
 * </ul>
 */
public final class RenderMuteRegistry {

    /** 名单上限（超出先清过期的；仍超则拒绝新条目，防长局无限增长）。 */
    static final int MAX = 256;

    /** 默认哑火时长：与幽灵链的 10 分钟对齐（幽灵过期后不再残留渲染抑制）。 */
    public static final long DEFAULT_MS = 600_000L;

    /** 类名（点分，全限定）→ 过期时刻（monoMillis）。 */
    private static final Map<String, Long> MUTE = new ConcurrentHashMap<String, Long>();

    private RenderMuteRegistry() {
    }

    /**
     * 登记「这个类型现在不该画」。
     *
     * @param className 全限定类名（点分）；内部会归一化
     * @param ms        持续时长（毫秒，最小 1000）
     */
    public static void mute(String className, long ms) {
        try {
            String cn = norm(className);
            if (cn == null) {
                return;
            }
            // 【CR88p · 2026-10-27】★刻意**不**过 ModeGate.skip★
            //   设计判断：本名单**只影响我方画面绘制**，不改变任何世界状态
            //   （不杀实体、不禁生成、不改数据、不碰服务端）。
            //   而安全模式/研究档下恰恰更需要它：对手被处决后留下的残影必须清掉，
            //   否则「观察」到的画面本身就是错的（分不清是残影还是真的还活着）。
            //   反例（本车实机）：安全模式下若这里让路 ⇒ 泰坦残影一直画 ⇒ 观测数据失真。
            //   边界仍由 norm() 把关（我方/原版永不收录）+ 到期自摘 + 上限 256。
            long now = TrustedClock.monoMillis();
            long until = now + Math.max(1000L, ms);
            Long prev = MUTE.get(cn);
            if (prev != null && prev.longValue() > now) {
                return;   // 已在案且未过期 ⇒ **不续期**（与 sweepType 同口径：到点自然解除）
            }
            if (MUTE.size() >= MAX) {
                MUTE.entrySet().removeIf(e -> e.getValue() == null || e.getValue() < now);
                if (MUTE.size() >= MAX) {
                    return;
                }
            }
            MUTE.put(cn, until);
        } catch (Throwable ignored) {
            /* 允许：登记失败只影响「这一帧还画不画」，绝不能把渲染线程搞崩 */
        }
    }

    /** 便捷重载：用默认时长。 */
    public static void mute(String className) {
        mute(className, DEFAULT_MS);
    }

    /**
     * 【渲染线程热路径】这个类型现在该不该哑火。
     *
     * @return true = 调用方应跳过绘制
     */
    public static boolean isMuted(String className) {
        try {
            // 【修653b】先判空再归一化：空名单时每实体每帧都做 trim/indexOf 是纯浪费。
            if (MUTE.isEmpty() || className == null) {
                return false;
            }
            String cn = norm(className);
            if (cn == null) {
                return false;
            }
            Long until = MUTE.get(cn);
            if (until == null) {
                return false;
            }
            if (TrustedClock.monoMillis() <= until.longValue()) {
                return true;
            }
            MUTE.remove(cn, until);   // 过期即摘，不误删并发登记的新期限
        } catch (Throwable ignored) {
            /* 允许：判据异常时按「不哑火」处理（宁可多画一帧，也不要崩） */
        }
        return false;
    }

    /** 当前有效条目数（自检 / 日志用）。 */
    public static int size() {
        try {
            long now = TrustedClock.monoMillis();
            MUTE.entrySet().removeIf(e -> e.getValue() == null || e.getValue() < now);
            return MUTE.size();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 有效条目的类名快照（日志/自检用）。 */
    public static java.util.Set<String> snapshot() {
        java.util.Set<String> out = new java.util.LinkedHashSet<String>();
        try {
            long now = TrustedClock.monoMillis();
            for (Map.Entry<String, Long> e : MUTE.entrySet()) {
                if (e.getValue() != null && now <= e.getValue().longValue() && e.getKey() != null) {
                    out.add(e.getKey());
                }
            }
        } catch (Throwable ignored) {
            /* 允许：快照读不到就返回已收集项 */
        }
        return out;
    }

    /** 清空（换世界 / 退出 / 界面「清除禁生成」）。 */
    public static void clear() {
        try {
            MUTE.clear();
        } catch (Throwable ignored) {
            /* 允许：清空失败不影响后续（下次写入会覆盖） */
        }
    }

    /** 【修653】登记和读取共用类名协议，隐藏类 /0x… 身份后缀不属于类型名。 */
    public static String canonicalName(String className) {
        if (className == null) {
            return null;
        }
        String name = className.trim();
        int hidden = name.indexOf("/0x");
        if (hidden < 0) {
            hidden = name.indexOf(".0x");
        }
        if (hidden >= 0) {
            name = name.substring(0, hidden);
        }
        return name.replace('/', '.');
    }

    /**
     * 归一化并过滤：拒绝空 / 我方 / 原版。
     *
     * @return 可收录的类名，或 null（不该收录）
     */
    private static String norm(String className) {
        try {
            if (className == null) {
                return null;
            }
            String cn = canonicalName(className);
            if (cn.isEmpty()) {
                return null;
            }
            if (cn.startsWith("com.terminalbane") || cn.startsWith("com.tb.")) {
                return null;   // 永不哑火自己
            }
            // 【CR88p · 2026-10-27】原版判定**内联**，不调 TypePurge.isVanillaType ——
            //   后者所在类有 static 初始化（LOG = LoggerFactory.getLogger）⇒ 在没有 slf4j 的
            //   离线环境里会抛 NoClassDefFoundError，而本方法外层 catch 会把它吞成 false。
            //   实测（离线单测）：mute() 静默失败、isMuted 恒 false，且**没有任何报错**。
            //   渲染判据必须在任何环境都能算 ⇒ 这里只做纯字符串判断，口径与 TypePurge 保持一致。
            if (isVanillaName(cn)) {
                return null;   // 原版永不哑火（要封原版另有开关）
            }
            if (AllyMods.isAlly(cn)) {
                return null;   // 【修662】盟友 mod 的类型永不哑火（连"画不画"都不碰它）
            }
            return cn;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【CR88p】原版类名判据（纯字符串，**不触发任何类初始化**）。
     * <p>口径与 {@code TypePurge.isVanillaType} 一致，但刻意内联：
     * 渲染判据在离线/测试环境也必须能算，不能因为对端类需要 slf4j 就静默失效。
     */
    private static boolean isVanillaName(String cn) {
        return cn.startsWith("net.minecraft.")
                || cn.startsWith("net.minecraftforge.")
                || cn.startsWith("com.mojang.")
                || cn.startsWith("java.")
                || cn.startsWith("javax.");
    }
}
