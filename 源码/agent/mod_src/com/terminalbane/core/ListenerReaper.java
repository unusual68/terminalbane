package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修807】对手监听器清理（对标对手的 {@code RegistryCleaner}）。
 *
 * <p>我方原来只有"保活"（{@link BusGuard#verifyAndResurrect} 把自己被摘的监听器补回），
 * 没有"反向"能力：**把对手注册在同一个事件总线上的监听器摘掉**。
 * 对手有 `RegistryCleaner`(22 KB) 做这件事，我们一件都没有——这是攻防对比里最明显的缺口。
 *
 * <p>设计约束（宁可不删，也不误删）：
 * <ul>
 *   <li><b>默认关闭</b>：{@link #enabled} 必须由桥端点显式打开（{@code /tb/reap?on=1}）；</li>
 *   <li><b>只删明确列出的包</b>：{@link #PREFIXES} 默认空表，由使用者显式配置；</li>
 *   <li><b>永不碰框架</b>：原版 / Forge / ModLauncher / Mixin / 我方 一律跳过（见 {@link #KEEP}）；</li>
 *   <li><b>每次都记账</b>：删了谁、属于哪个包，写台账 + 计数，可在 `/tb/state` 看到。</li>
 * </ul>
 *
 * <p>为什么要"默认关"：事件总线是全局的，误删一个第三方监听器会让对方 mod 静默失常，
 * 排查起来极其困难。这是**显式授权的对抗动作**，不是自动化行为。
 */
public final class ListenerReaper {

    /** 开关（默认关，只能由桥端点打开）。 */
    public static volatile boolean enabled = false;

    /** 可清理监听器包前缀（默认空，由使用者显式配置）。 */
    public static volatile String[] PREFIXES = new String[0];

    /** 永不触碰的框架/我方前缀。 */
    private static final String[] KEEP = {
            "net.minecraft", "net.minecraftforge", "cpw.mods", "org.spongepowered", "com.mojang",
            "com.terminalbane", "org.lwjgl", "java.", "javax.", "sun.", "jdk.", "it.unimi"
    };

    public static final AtomicLong REAPED = new AtomicLong();
    public static final AtomicLong ROUNDS = new AtomicLong();
    public static final AtomicLong SKIPPED_UNREADABLE = new AtomicLong();

    private ListenerReaper() {
    }

    /** 是否属于已知对手包。 */
    public static boolean isHostile(String className) {
        if (className == null) {
            return false;
        }
        for (String keep : KEEP) {
            if (className.startsWith(keep)) {
                return false;
            }
        }
        String[] prefixes = PREFIXES;
        if (prefixes == null) {
            return false;
        }
        for (String p : prefixes) {
            if (p != null && p.length() > 0 && className.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 扫一遍总线，摘掉已知对手的监听器。
     *
     * @return 本轮摘掉的条数
     */
    public static int reap() {
        if (!enabled) {
            return 0;
        }
        int removed = 0;
        try {
            Object bus = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            Map<?, ?> listeners = BusGuard.listenersOf(bus);
            if (listeners == null) {
                SKIPPED_UNREADABLE.incrementAndGet();
                return 0;
            }
            ROUNDS.incrementAndGet();
            com.terminalbane.core.CapabilityProof.call("listener");
            List<Object> doomed = new ArrayList<Object>();
            for (Object key : new ArrayList<Object>(listeners.keySet())) {
                if (key == null) {
                    continue;
                }
                String cn = key instanceof Class ? ((Class<?>) key).getName() : key.getClass().getName();
                if (!isHostile(cn)) {
                    continue;
                }
                doomed.add(key);
            }
            for (Object key : doomed) {
                try {
                    listeners.remove(key);
                    removed++;
                    REAPED.incrementAndGet();
                    String cn = key instanceof Class ? ((Class<?>) key).getName() : key.getClass().getName();
                    ActionLedger.record("修807 摘监听器", "移除对手监听器：" + cn);
                } catch (Throwable t) {
                    SilentWatch.note("ListenerReaper.remove", t);
                }
            }
            if (removed > 0) {
                com.terminalbane.core.CapabilityProof.hit("listener",
                        removed + " 个命中", "已摘除");
                GuardEvents.reportThrottled("reaper",
                        "【修807】已摘除 " + removed + " 个对手监听器（累计 " + REAPED.get() + "）");
            }
        } catch (Throwable t) {
            SilentWatch.note("ListenerReaper.reap", t);
        }
        return removed;
    }

    /** 一行状态（给 /tb/state 与界面）。 */
    public static String line() {
        return (enabled ? "开" : "关") + " ｜ 累计摘除 " + REAPED.get()
                + " ｜ 轮次 " + ROUNDS.get()
                + " ｜ 前缀 " + java.util.Arrays.toString(PREFIXES);
    }
}
