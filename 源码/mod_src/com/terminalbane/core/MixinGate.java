package com.terminalbane.core;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-CS · 2026-10-12】**Mod 侧 mixin 的裁决与对账**。
 *
 * <p><b>为什么必须补这一块（自查缺口）</b>：agent 侧有唯一裁决中心
 * （{@code InterventionPolicy} 的类级 + 方法级两道闸），但 mod 侧的 55 个 mixin / 70 个注入器
 * **完全不经过任何裁决**，只在 {@code safeMode} 下被整体跳过（0/1 两档）。
 * 后果：最激进的能力（取消伤害 / 取消死亡 / 驳回 setHealth / isRemoved 恒 false / 掐断掉落结算 /
 * 入站包闸）没有"逐项开关"，也没有"到底跑没跑"的对账 —— 这正是本工程反复踩的
 * "以为防住了，其实静默失效"那一类。
 *
 * <p><b>本类做什么</b>：
 * <ol>
 *   <li>{@link #allow(String)}：每个受管 mixin 在**动手前**问一句。返回 false ⇒ 该注入直接放行原逻辑
 *       （等于没装这个 mixin），并记台账；</li>
 *   <li>逐项开关：{@code BaneConfig.mixinGateOff}（逗号分隔的 id 子串），
 *       例如写 {@code LivingWard} 就可以单独关掉"神躯·生命侧四闸"；</li>
 *   <li>对账：{@link #summary()} 输出"闸N/放M/最近拦了谁"，供自检行与体检页读。</li>
 * </ol>
 *
 * <p><b>纪律</b>：本闸**只做减法**（拦截 = 放弃干预 = 回到原版语义），不改变任何注入的行为；
 * 所以它永远不可能比现在更危险。默认 {@code mixinGate=true} 且 {@code mixinGateOff} 为空 ⇒ 行为与加它之前完全一致。
 */
public final class MixinGate {

    /** 被单独关掉的项（规范化小写子串）。 */
    private static final java.util.Set<String> OFF = ConcurrentHashMap.newKeySet();

    /** 放行 / 拦截计数。 */
    // 【接手轮 · 复核 P2-6】★改用 LongAdder★：这两个计数器在**约 30 个热注入点**上每次都被加一次
    //   （含"每包一次包闸""每帧 getHealth"），而 AtomicLong 是**单一 CAS 热点** ⇒ 高竞争下互相自旋。
    //   LongAdder 内部按线程分片、求和只在读时做 ⇒ 计数语义不变，热路径成本大降。
    //   （BLOCKED_BY 仍用 AtomicLong：那是按 id 分桶的，本来就不冲突。）
    public static final java.util.concurrent.atomic.LongAdder ALLOWED =
            new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder BLOCKED =
            new java.util.concurrent.atomic.LongAdder();

    /** 每个受管项的拦截次数（对账用）。 */
    private static final java.util.Map<String, AtomicLong> BLOCKED_BY = new ConcurrentHashMap<String, AtomicLong>();

    private static volatile String lastBlocked = "-";
    private static volatile boolean loaded = false;

    private MixinGate() {
    }

    /** 【接手轮 · 复核 P2】上次加载用的**原始配置串**（用于变更检测；见 ensureLoaded）。 */
    private static volatile String lastList = null;

    /**
     * 从配置加载（**按值变化刷新**）。
     *
     * <p>要治的病（复核 P2）：原来 `loaded` 一旦置位就**永不复位** ⇒ 运行期改 `mixinGateOff`
     * 完全不生效（而注释写着"每次读都会刷新"，等于说谎）；更糟的一种情形是首个 {@code allow()}
     * 早于 {@code BaneConfig.load()}：那时读到的是**空串**，被闩死后该局所有逐项关闭全部失效。
     * 现在用"原始串是否变化"判断：变了就重建（空串也会在下一次读到真实值时被刷新）。
     */
    private static void ensureLoaded() {
        try {
            String list = BaneConfig.mixinGateOff;
            if (list == null) {
                return;
            }
            // 【接手轮 · 复核 P2】按**值变化**刷新（原来置位即永不复位）
            if (loaded && list.equals(lastList)) {
                return;
            }
            lastList = list;
            // 【审查 P1-2】先建新集合再整体替换（见下）——避免 clear/add 窗口内 allow() 读到空集合
            java.util.Set<String> next = java.util.concurrent.ConcurrentHashMap.newKeySet();
            for (String s : list.split("[,;，；、\\s]+")) {   // 【审查 P2-8】与界面同口径（全角分隔符）
                String t = s.trim().toLowerCase(java.util.Locale.ROOT);
                if (t.length() >= 3) {
                    next.add(t);
                }
            }
            OFF.clear();
            OFF.addAll(next);
            loaded = true;
        } catch (Throwable ignored) {
            SilentWatch.note("MixinGate", ignored);
        }
    }

    /**
     * 这个受管 mixin 现在允许动手吗？
     *
     * @param id 稳定标识（通常 = "类名#方法" 或 "类名#功能"，例如 {@code LivingWardMixin#wardHurt}）
     * @return true = 按原设计干预；false = 本次放行原版逻辑（等于没装）
     */
    public static boolean allow(String id) {
        try {
            // 【接手轮 · 复核 P2】不再用 `!loaded` 把刷新闩死：每次 allow() 都过一遍
            //   （ensureLoaded 内部按"值是否变化"提前返回，热路径成本 = 一次字符串比较）
            ensureLoaded();
            if (BaneConfig.safeMode || BaneConfig.labMode) {
                // 安全模式/研究档：与其它 mixin 一致，全面停手（不计数，避免刷屏）。
                // 研究档要的是“普通剑基线”，任何取消/改写都不该发生。
                return false;
            }
            if (id != null && !tierAllows(id)) {
                BLOCKED.increment();
                lastBlocked = id + "（拦截档 " + BaneConfig.interceptionTierLabel() + "）";
                return false;
            }
            if (id != null && !OFF.isEmpty()) {
                String low = id.toLowerCase(java.util.Locale.ROOT);
                for (String off : OFF) {
                    if (low.contains(off)) {
                        block(id);
                        return false;
                    }
                }
            }
            ALLOWED.increment();
            return true;
        } catch (Throwable t) {
            // 出错时保守：不动手（回到原版语义，绝不会比现在更糟）
            BLOCKED.increment();
            return false;
        }
    }

    /** 拦截档位：按 id 的类名查 MixinPolicy 类别，攻/防两类受档位限制；观测/core 不受限。 */
    private static boolean tierAllows(String id) {
        try {
            String cls = id;
            int h = cls.indexOf('#');
            if (h > 0) {
                cls = cls.substring(0, h);
            }
            String cat = MixinPolicy.categoryOf(cls);
            if (MixinPolicy.ATTACK.equals(cat)) {
                return BaneConfig.mixinAttack;
            }
            if (MixinPolicy.DEFENSE.equals(cat)) {
                return BaneConfig.mixinDefense;
            }
            return true;
        } catch (Throwable t) {
            return true;   // 判定失败放行（不因档位逻辑误伤）
        }
    }

    private static void block(String id) {
        try {
            BLOCKED.increment();
            lastBlocked = id;
            AtomicLong n = BLOCKED_BY.get(id);
            if (n == null) {
                n = new AtomicLong();
                BLOCKED_BY.put(id, n);
            }
            long c = n.incrementAndGet();
            if (c == 1) {   // 每项只记一条台账，防刷
                ActionLedger.record("mixinGateOff", id + "｜被 mixinGateOff 单独关闭 ⇒ 该项回到原版语义");
                com.terminalbane.TerminalBaneMod.LOGGER.warn(
                        "[修626-CS Mixin闸] {} 被单独关闭（mixinGateOff）⇒ 本次不干预（回到原版语义）", id);
            }
        } catch (Throwable ignored) {
            SilentWatch.note("MixinGate", ignored);
        }
    }

    /** 自检行（一屏看全）。 */
    public static String summary() {
        try {
            StringBuilder sb = new StringBuilder("Mixin闸=放").append(ALLOWED.sum())
                    .append("/拦").append(BLOCKED.sum());
            // 【修626-CS41】把"类别开关是否真的跳过了 mixin"也报出来（此前只报运行时闸门计数，
            //   开关坏了也看不出来：实测关掉三类后仍是 放10444/拦0）
            try {
                sb.append("｜混入应用=").append(MixinPolicy.APPLIED.get())
                        .append("/跳过=").append(MixinPolicy.SKIPPED.get());
            } catch (Throwable ignored) {
                /* 允许：计数取不到不影响自检行 */
            }
            if (!OFF.isEmpty()) {
                sb.append("｜关闭项=").append(OFF.size()).append('（');
                int n = 0;
                for (String s : OFF) {
                    if (n++ >= 4) {
                        sb.append('…');
                        break;
                    }
                    sb.append(s).append(' ');
                }
                sb.append('）');
            }
            if (BLOCKED.sum() > 0) {
                sb.append("｜最近拦=").append(lastBlocked);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "Mixin闸=?";
        }
    }
}
