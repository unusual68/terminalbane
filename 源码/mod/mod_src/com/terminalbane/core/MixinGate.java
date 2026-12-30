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

    /**
     * 被单独关掉的项（规范化小写子串）。
     *
     * <p>【CR85e · 原子替换】原来是 {@code final} 的并发集 + {@code clear()/addAll()}：
     * 两次写之间有一个**空窗**，此刻并发的 {@link #allow(String)} 会看到"没有关闭项"⇒ fail-open
     * （正是本工程最怕的那种"看着关了、其实放行了一瞬"）。现在只发布**不可变快照**，
     * 整块换引用（volatile 写），任何时刻读到的都是一个完整状态：要么旧、要么新，不存在半截。
     */
    private static volatile java.util.Set<String> OFF = java.util.Collections.<String>emptySet();

    /** 【CR88m】每个受管 id 的静态部分（小写 id + 类别）缓存：
     *  以前每次 allow() 都 indexOf/substring/Map 查 + （OFF 非空时）toLowerCase 分配；
     *  这些只跟 id 有关，跟运行期开关无关。配置串一变就整表清空。 */
    private static final ConcurrentHashMap<String, GateInfo> GATE_CACHE =
            new ConcurrentHashMap<String, GateInfo>();

    private static final class GateInfo {
        final String lowerId;
        final String category;
        private volatile OffMatch match;

        GateInfo(String lowerId, String category) {
            this.lowerId = lowerId;
            this.category = category;
        }

        // 仅缓存不可变名单上的子串匹配；旧线程晚写入也不能污染新版判定。
        boolean disabledBy(java.util.Set<String> snapshot) {
            OffMatch cached = match;
            if (cached != null && cached.snapshot == snapshot) {
                return cached.disabled;
            }
            boolean disabled = false;
            for (String token : snapshot) {
                if (lowerId.contains(token)) {
                    disabled = true;
                    break;
                }
            }
            match = new OffMatch(snapshot, disabled);
            return disabled;
        }
    }

    private record OffMatch(java.util.Set<String> snapshot, boolean disabled) {
    }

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

    /** 【修698】单个 token 最多允许命中的受管 id 数；超过视为“过宽”拒绝（terminalbane=99 会被拒）。 */
    private static final int MAX_TOKEN_MATCHES = 24;

    private MixinGate() {
    }

    /** 【修698】token 命中了多少个受管 id（大小写不敏感）。 */
    private static int matchCount(String token) {
        try {
            int n = 0;
            for (String id : MixinIds.IDS) {
                if (id != null && id.toLowerCase(java.util.Locale.ROOT).contains(token)) {
                    n++;
                }
            }
            return n;
        } catch (Throwable t) {
            return Integer.MAX_VALUE;   // 判不出来按“过宽”处理（安全侧）
        }
    }

    /** 【修698】拒绝过宽 token：留台账 + 一条 warn；不改变 OFF 的不可变快照语义。 */
    private static void rejectBroadToken(String token, int matches) {
        try {
            ActionLedger.record("mixinGateOffBroad", token + "｜命中 " + matches + " 项");
            org.slf4j.LoggerFactory.getLogger("TerminalBane").warn(
                    "[TerminalBane] 【修698】拒绝过宽的单向关闭 token：{}（命中 {} 项 > {}）"
                            + " ⇒ 该 token 不生效；请逐个列具体注入点 id",
                    token, matches, MAX_TOKEN_MATCHES);
        } catch (Throwable t) {
            SilentWatch.note("MixinGate.rejectBroadToken", t);
        }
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
            // 【修698】读封条值：第三方直接写 BaneConfig.mixinGateOff 不生效；
            //   只有 BaneConfig.load/save（用户改配置/界面保存）触发的 DefenseSeal.refresh 才更新。
            String list = DefenseSeal.mixinGateOff();
            if (list == null) {
                return;
            }
            // 【接手轮 · 复核 P2】按**值变化**刷新（原来置位即永不复位）
            if (loaded && list.equals(lastList)) {
                return;
            }
            // 【审查 P1-2 / CR85e】先建新集合、再**整块换引用**：不可变快照 ⇒ 任何时刻读到的都是完整状态
            java.util.Set<String> next = new java.util.HashSet<String>();
            for (String s : list.split("[,;，；、\\s]+")) {   // 【审查 P2-8】与界面同口径（全角分隔符）
                String t = s.trim().toLowerCase(java.util.Locale.ROOT);
                if (t.length() < 3) {
                    continue;
                }
                // 【修698】过宽 token 会一枚字符串关掉全部防线（例如 "terminalbane" 命中所有 handler）。
                //   命中数超过 MAX_TOKEN_MATCHES 的 token 拒绝，并留一条可查的台账。
                int matches = matchCount(t);
                if (matches > MAX_TOKEN_MATCHES) {
                    rejectBroadToken(t, matches);
                    continue;
                }
                next.add(t);
            }
            OFF = java.util.Collections.unmodifiableSet(next);
            // 【CR88m】关闭项变了 ⇒ 缓存的“是否被 OFF 命中”不能沿用；整表清空（最多 87 个 id）。
            GATE_CACHE.clear();
            // 【CR85e】lastList **在 OFF 发布之后**才记：否则并发线程会看到"串已更新、集合还是旧的"
            //   而直接 return ⇒ 新配置被静默丢掉（这正是"改了没生效"的一种成因）。
            lastList = list;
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
            // 【修698】模式读封条：第三方写 BaneConfig.safeMode=true 不再能让 108 个 handler 全部让路。
            if (DefenseSeal.safeMode() || DefenseSeal.labMode()) {
                // 安全模式/研究档：与其它 mixin 一致，全面停手（不计数，避免刷屏）。
                // 研究档要的是“普通剑基线”，任何取消/改写都不该发生。
                return false;
            }
            if (id == null) {
                ALLOWED.increment();
                return true;
            }
            // 【CR88m】静态部分缓存：小写 id / 类别只算一次；运行期开关仍是每次现读，
            //   避免“改了 mixinAttack/Defense 却因缓存不生效”。
            GateInfo gi = GATE_CACHE.get(id);
            if (gi == null) {
                String cls = id;
                int h = cls.indexOf('#');
                if (h > 0) {
                    cls = cls.substring(0, h);
                }
                gi = new GateInfo(id.toLowerCase(java.util.Locale.ROOT), MixinPolicy.categoryOf(cls));
                GateInfo prev = GATE_CACHE.putIfAbsent(id, gi);
                if (prev != null) {
                    gi = prev;
                }
            }
            if (!tierAllows(gi)) {
                return blockedByTier(id);
            }
            java.util.Set<String> off0 = OFF; // 【CR85e】读一次快照：同一次判定不会跨两次刷新
            if (!off0.isEmpty() && gi.disabledBy(off0)) {
                block(id);
                return false;
            }
            ALLOWED.increment();
            return true;
        } catch (Throwable t) {
            // 防御/攻击类出错时继续干预，避免异常静默变成死亡/移除/伤害保护失效。
            BLOCKED.increment();
            return failClosedForSafety(id);
        }
    }

    private static boolean failClosedForSafety(String id) {
        if (id == null) {
            return false;
        }
        try {
            String cls = id;
            int hash = cls.indexOf('#');
            if (hash > 0) {
                cls = cls.substring(0, hash);
            }
            String category = MixinPolicy.categoryOf(cls);
            return MixinPolicy.ATTACK.equals(category) || MixinPolicy.DEFENSE.equals(category);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【CR88m】档位判定：类别已缓存，开关运行期现读（改 mixinAttack/Defense 立即生效）。
     *  S112 静态门禁按方法名 `tierAllows` 核对“运行期档位真的还在”。 */
    private static boolean tierAllows(GateInfo gi) {
        if (MixinPolicy.ATTACK.equals(gi.category)) {
            return BaneConfig.mixinAttack;
        }
        if (MixinPolicy.DEFENSE.equals(gi.category)) {
            return BaneConfig.mixinDefense;
        }
        return true;
    }

    /** 挡位拦截：计数 + 最近拦截原因。 */
    private static boolean blockedByTier(String id) {
        BLOCKED.increment();
        lastBlocked = id + "（拦截档 " + BaneConfig.interceptionTierLabel() + "）";
        return false;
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
            // 【CR85r】文案澄清：这三个数不是一回事 ——
            //   放/拦 = **闸门裁决次数**（被闸门管住的高危注入点每次进入都算一次，开局没触发就是 0）；
            //   混入应用 = **成功挂上的 mixin 数**（58 个是启动期就定了的，跟裁决计数无关）。
            //   旧文案把两者并排，评审据此判"放0/拦0 与 58 个混入矛盾 ⇒ 指标没接线"——其实只是读法问题。
            StringBuilder sb = new StringBuilder("Mixin闸=放").append(ALLOWED.sum())
                    .append("/拦").append(BLOCKED.sum())
                    .append("（闸门裁决次数；与右侧“混入应用”是两回事）");
            // 【修626-CS41】把"类别开关是否真的跳过了 mixin"也报出来（此前只报运行时闸门计数，
            //   开关坏了也看不出来：实测关掉三类后仍是 放10444/拦0）
            try {
                sb.append("｜混入应用=").append(MixinPolicy.APPLIED.get())
                        .append("/跳过=").append(MixinPolicy.SKIPPED.get());
            } catch (Throwable ignored) {
                /* 允许：计数取不到不影响自检行 */
            }
            java.util.Set<String> off1 = OFF;
            if (!off1.isEmpty()) {
                sb.append("｜关闭项=").append(off1.size()).append('（');
                int n = 0;
                for (String s : off1) {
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
