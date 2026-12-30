package com.terminalbane.core;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45CZ · 修574】<b>Boss 条点名闸 ＋ 重加取证</b>。
 *
 * <p>背景（车45CX/45CY 遗留）：「剑打生物，屏幕上方血条还在」—— 我方客户端清道夫（修100）在清，
 * 但对手（外部模组 的 {@code 第三方线程}）在<b>服务端持续重加</b>同一血条（{@code ServerBossEvent.addPlayer}），
 * 形成「清了又加」的拉锯，且谁都不知道是谁在重加。
 *
 * <p>本类把这件事收口成两件（都在**服务端**这一侧）：
 * <ol>
 *   <li><b>点名闸</b>：{@code ServerBossEvent#addPlayer} 命中「我方已处决过的目标名」（{@link Suppressor#ghostNames()}）
 *       ⇒ 就地取消 + 记账（开关 {@code bossBarGate}，默认开）；</li>
 *   <li><b>重加取证</b>：同一标题在 60 秒窗内被拒 ≥3 次 ⇒ 点名台账，附<b>写入者</b>
 *       （第一个非 JDK/非原版/非我方的栈帧）—— 这就是「谁在重加血条」的定责铁证。</li>
 * </ol>
 *
 * <p>纪律：判据只看「标题是不是我方在案目标名」，不认任何 mod 名；热路径（每次 addPlayer）只做一次短名单
 * contains 判断；取证/台账全部节流；全部 try/catch，失败不影响主流程。
 * 计数进自证行：{@code 血条闸=拒N/清M/重K}。
 */
public final class BossBarGate {

    /** 服务端 addPlayer 被我们取消的次数。 */
    public static final AtomicLong REFUSED = new AtomicLong();
    /** 客户端清道夫移除残留血条的次数。 */
    public static final AtomicLong CLEARED = new AtomicLong();
    /** 「反复重加」被点名的次数（同一标题 60s 内 ≥3 次）。 */
    public static final AtomicLong READDS = new AtomicLong();
    /** 【车45DC/DD · 修576】客户端「直发包闸」拦截次数（服务端没拒到、客户端拦下的 ADD 包）。 */
    public static final AtomicLong CLIENT_BLOCKED = new AtomicLong();

    /** 触发点名的阈值。 */
    private static final int HEAVY = 3;
    /** 重加窗口。 */
    private static final long WINDOW_MS = 60_000L;
    /** 台账条数上限（防灌爆）。 */
    private static final int MAX_TITLES = 64;

    /** title -> {计数, 窗口起点, 最后一次}。 */
    private static final Map<String, long[]> HITS = new ConcurrentHashMap<String, long[]>();
    private static volatile long LAST_NOTE_MS;
    /** 【车45DB · 修575】直发包旁路探针：{清N, 拒M}。 */
    private static final Map<String, int[]> BYPASS = new ConcurrentHashMap<String, int[]>();
    private static volatile long LAST_BYPASS_MS;
    /** 【修1107】陈旧 update 包忽略计数与节流时间戳。 */
    public static final AtomicLong STALE_IGNORED = new AtomicLong();
    private static volatile long LAST_STALE_MS;

    private BossBarGate() {
    }

    /** 自证行片段。 */
    public static String line() {
        return "血条闸=拒" + REFUSED.get() + "/清" + CLEARED.get() + "/重" + READDS.get() + "/直拦" + CLIENT_BLOCKED.get();
    }

    /** 总闸（默认开）。 */
    public static boolean on() {
        try {
            return BaneConfig.bossBarGate;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 服务端闸门：由 {@code ServerBossEventGateMixin} 在 {@code m_6543_}(addPlayer) 的 HEAD 调用。
     *
     * @return true = 应取消本次写入（调用方 {@code ci.cancel()}）
     */
    public static boolean gateAdd(BossEvent bar, ServerPlayer player) {
        try {
            if (!on() || bar == null) {
                return false;
            }
            String title = titleOf(bar);
            if (title == null || title.length() < 2) {
                return false;
            }
            if (!matchesGhost(title)) {
                return false;
            }
            REFUSED.incrementAndGet();
            bumpProbe(title, false);
            note(title, true);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 客户端清道夫每清一条记一次（用来判读「清了多少 / 对面重加了几轮」）。 */
    public static void noteCleared(String title) {
        try {
            if (title == null) {
                return;
            }
            CLEARED.incrementAndGet();
            bumpProbe(title, true);
            note(title, false);
        } catch (Throwable ignored) {
        }
    }

    /** 当前被点名的标题数（判读用）。 */
    public static int tracked() {
        return HITS.size();
    }

    // ------------------------------------------------------------------ 内部

    private static String titleOf(BossEvent bar) {
        try {
            Component c = bar.getName();
            return c == null ? null : strip(c.getString());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【20261222 · P0-1/P1-8】客户端渲染层判据：标题命中已处决目标（含旧血条绘制路径）。 */
    public static boolean hideTitle(Component title) {
        try {
            if (!on() || title == null) {
                return false;
            }
            String t = strip(title.getString());
            return t != null && matchesGhost(t);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 兼容字符串入口（部分客户端绘制层只拿得到已渲染文本）。 */
    public static boolean hideTitleText(String title) {
        try {
            if (!on() || title == null) {
                return false;
            }
            return matchesGhost(strip(title));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean matchesGhost(String title) {
        try {
            // 【修1297】已登记待清目标：标题按别名/尾号 id 匹配（形如 "前缀:61"）也拦
            if (BossBarPurge.isDeadTitle(title)) {
                return true;
            }
            List<String> names = Suppressor.ghostNames();
            if (names == null || names.isEmpty()) {
                return false;
            }
            for (String n : names) {
                if (n != null && n.length() >= 4 && title.contains(n)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 记账 + 重加取证（同一标题 60s 内 ≥3 次 ⇒ 点名）。 */
    private static void note(String title, boolean withWriterStack) {
        try {
            long now = TrustedClock.monoMillis();
            long[] st = HITS.get(title);
            if (st == null) {
                if (HITS.size() >= MAX_TITLES) {
                    HITS.clear();
                }
                st = new long[]{0L, now, now};
                HITS.put(title, st);
            }
            if (now - st[1] > WINDOW_MS) {
                st[0] = 0L;
                st[1] = now;
            }
            st[0]++;
            st[2] = now;
            if (st[0] >= HEAVY && now - LAST_NOTE_MS > 2000L) {
                LAST_NOTE_MS = now;
                READDS.incrementAndGet();
                GuardEvents.reportThrottled("bossbar:" + title,
                        "[车45CZ 血条点名] 同一血条被反复「加/清」：标题=" + title
                                + "（60 秒内第 " + st[0] + " 次）⇒ 对手在持续重加"
                                + (withWriterStack ? "｜最近写入者=" + writerOf() : ""));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【车45DB · 修575】F4 直发包旁路探针：同一标题「客户端清了≥3次」而「服务端 addPlayer 一次没拒到」
     *  ⇒ 疑对手直发 ADD 包绕过闸门（闸门只管 addPlayer 路径）。只做点名留证、自我复位、不改变行为。 */
    private static void bumpProbe(String title, boolean cleared) {
        try {
            int[] c = BYPASS.get(title);
            if (c == null) {
                if (BYPASS.size() >= MAX_TITLES) {
                    BYPASS.clear();
                }
                c = new int[]{0, 0};
                BYPASS.put(title, c);
            }
            if (cleared) {
                c[0]++;
            } else {
                c[1]++;
            }
            long now = TrustedClock.monoMillis();
            if (c[0] >= 3 && c[1] == 0 && now - LAST_BYPASS_MS > 2000L) {
                LAST_BYPASS_MS = now;
                c[0] = 0;
                c[1] = 0;
                GuardEvents.reportThrottled("bossbar-bypass:" + title,
                        "[车45CZ 血条闸·旁路探针] 标题=" + title
                                + "：客户端已清 ≥3 次而服务端 addPlayer 拒 0 次 ⇒ 疑对手直发 ADD 包绕过闸门（客户端清道夫兜底中）");
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【车45DC/DD · 修576】<b>客户端侧「直发包闸」</b>：由 {@code BossHealthOverlayGateMixin} 在
     * {@code m_93711_}(BossHealthOverlay.update) 的 HEAD 调用。
     * <p>若该包是 <b>ADD 型</b>且事件名命中我方在案目标名 ⇒ 取消（血条根本不会进 overlay）
     * —— 覆盖「对手直发 ADD 包绕过服务端 addPlayer 闸」的路径（修574 旁路探针的兑现）。
     * <p>结构判据：操作类型名含 "add" 才动手；移除/进度/改名包一律放行。全部反射 + try/catch。
     *
     * @return true = 应取消本包
     */
    public static boolean guardClientPacket(Object packet) {
        if (!on() || packet == null) {
            return false;
        }
        try {
            Object op = firstFieldByType(packet, "Operation");
            if (op == null) {
                return false;
            }
            String opName = op.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
            if (opName.indexOf("add") < 0) {
                return false; // 只管 ADD 型
            }
            Object event = firstFieldByType(op, "BossEvent");
            if (event == null) {
                return false;
            }
            String title = null;
            try {
                java.lang.reflect.Method m = event.getClass().getMethod("getName");
                m.setAccessible(true);
                Object c = m.invoke(event);
                if (c instanceof net.minecraft.network.chat.Component cc) {
                    title = strip(cc.getString());
                }
            } catch (Throwable ignored) {
            }
            if (title == null || title.length() < 2 || !matchesGhost(title)) {
                return false;
            }
            CLIENT_BLOCKED.incrementAndGet();
            long now = TrustedClock.monoMillis();
            if (now - LAST_BYPASS_MS > 2000L) {
                LAST_BYPASS_MS = now;
                GuardEvents.reportThrottled("bossbar-direct:" + title,
                        "[车45CZ 血条闸·直发包拦截] 标题=" + title
                                + "：服务端没拒到、客户端拦下 ADD 包 ⇒ 坐实对手直发（累计 " + CLIENT_BLOCKED.get() + " 次）");
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修1107 血条防御】**陈旧 update 包防御**（Boss 血条 NPE 根修）。
     *
     * <p>12-04 局 13:03:59 实证 8 条：boss 血条被移除（我方处决链/对手清理）后，
     * 对手仍给这个 id 刷 UPDATE_PROGRESS / UPDATE_NAME 包 ⇒ 原版
     * {@code BossHealthOverlay} 匿名 Handler 在 {@code events.get(id)} 返回 null 上直接调
     * {@code setProgress/setName} ⇒ Render thread NPE ×8（每次都打全栈，卡渲染线程）。
     *
     * <p>口径：operation 是 update 类（类名不含 add/remove）且 {@code events} 里查无此 id
     * ⇒ 忽略整个包（血条都不存在了，进度/名字无从谈起）；id 还在 ⇒ 一律放行（零行为变化）。
     * add 类交给 {@link #guardClientPacket}（修576 直发包闸）；remove 类无害放行。
     *
     * <p>参数 {@code overlay} 是 mixin 传进来的 {@code BossHealthOverlay} 实例（Object 进反射桥，
     * 与修576 同款零符号引用模式）；{@code events} 用 firstFieldByType 找（该类唯一 Map 字段）。
     *
     * @return true = 应忽略本包（原版在此必 NPE）
     */
    public static boolean guardStaleUpdate(Object packet, Object overlay) {
        if (!on() || packet == null || overlay == null) {
            return false;
        }
        try {
            Object op = firstFieldByType(packet, "Operation");
            if (op == null) {
                return false;
            }
            String opName = op.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
            if (opName.indexOf("add") >= 0 || opName.indexOf("remove") >= 0) {
                return false; // add/remove 类走原语义（guardClientPacket 管 add）
            }
            Object id = firstFieldByType(packet, "UUID");
            if (!(id instanceof java.util.UUID uuid)) {
                return false; // 拿不到 id ⇒ 宁可放行（fail-open，不拦正常包）
            }
            Object map = firstFieldByType(overlay, "Map");
            if (!(map instanceof java.util.Map<?, ?> events)) {
                return false;
            }
            if (events.containsKey(uuid)) {
                return false; // 血条还在 ⇒ 正常处理
            }
            STALE_IGNORED.incrementAndGet();
            long now = TrustedClock.monoMillis();
            if (now - LAST_STALE_MS > 5000L) {
                LAST_STALE_MS = now;
                GuardEvents.reportThrottled("bossbar-stale",
                        "[修1107 血条防御] update 类包查无此血条（id=" + uuid + "）⇒ 已忽略（原版此处必 NPE）"
                                + "｜血条已被移除后对手仍刷进度/改名包（累计 " + STALE_IGNORED.get() + " 次）");
            }
            return true;
        } catch (Throwable t) {
            return false; // 防御自身异常绝不连累正常包
        }
    }

    /** 取第一个「类型名含 token」的字段值（含父类链）。 */
    private static Object firstFieldByType(Object o, String token) {
        try {
            for (Class<?> k = o.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (java.lang.reflect.Field f : k.getDeclaredFields()) {
                    if (f.getType() != null && f.getType().getName().contains(token)) {
                        try {
                            f.setAccessible(true);
                            return f.get(o);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String strip(String s) {
        try {
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\u00a7') {
                    i++;
                    continue;
                }
                sb.append(c);
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return s;
        }
    }

    /** 第一个「不是 JDK / 不是原版 / 不是我方闸门」的栈帧 = 写入者（取证用）。 */
    private static String writerOf() {
        try {
            for (StackTraceElement s : new Throwable().getStackTrace()) {
                String c = s.getClassName();
                if (c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.")
                        || c.startsWith("net.minecraft.")
                        || c.startsWith("com.terminalbane.core.BossBarGate")) {
                    continue;
                }
                return c + "#" + s.getMethodName() + ":" + s.getLineNumber();
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }
}