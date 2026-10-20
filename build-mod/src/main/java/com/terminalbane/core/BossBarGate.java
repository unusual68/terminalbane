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
 * 但对手（supersteve 的 {@code SSThread}）在<b>服务端持续重加</b>同一血条（{@code ServerBossEvent.addPlayer}），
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

    private static boolean matchesGhost(String title) {
        try {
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