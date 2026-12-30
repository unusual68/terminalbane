package com.terminalbane.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修414 · 闭环执行端】读 agent 侧「回边探针热点台账」⇒ 用我方既有刀封印死循环类。
 *
 * <p><b>闭环链路</b>（用户指令：「冻结哨兵 ⇒ LoopSentinel.HOT ⇒ AllReturn.silence」）：
 * <pre>
 *   ① mod {@code ClientSentry} 冻结超过阈值（>10s，已过聚焦/二次确认）⇒ 抓全线程栈
 *      ⇒ 把栈上的**第三方 FQCN** 写进 {@code /storage/emulated/0/FCL/terminalbane-freeze-suspects.log}
 *   ② agent {@code FreezeLink} 读到新嫌疑类 ⇒ {@code LoopWeaver.attachProbe} 给它们装**回边探针**
 *      ⇒ 下次这些类再死循环，{@code LoopSentinel.probe} 就会计数并在超阈值时记 HOT
 *      ⇒ 写 {@code /storage/emulated/0/FCL/terminalbane-loop-hot.log}
 *   ③ 本源（mod 侧）读 HOT 台账 ⇒ 对点名类调用 {@link AllReturn#silence(Object, int)}
 *      ⇒ 该类所有方法变"空返回" ⇒ **循环被真正掐死**（探针只归因，封印动手——职责分离）
 * </pre>
 *
 * <p><b>安全边界</b>：
 * <ul>
 *   <li>只封印**第三方类**（跳过 net.minecraft/forge/cpw/com.mojang/com.terminalbane）；</li>
 *   <li>每类只封一次、总量上限 {@value #MAX_SILENCE}（防失控）；</li>
 *   <li>封印用的是既有 {@code AllReturn}（双证过的刀），本类不自己改字节码。</li>
 * </ul>
 */
public final class LoopHotArbiter {

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /** agent 侧热点台账（LoopSentinel.probe 写）。 */
    private static final String HOT_LEDGER = "/storage/emulated/0/FCL/terminalbane-loop-hot.log";
    private static final int MAX_SILENCE = 32;
    private static final long POLL_MS = 5_000L;

    private static final Set<String> DONE = Collections.synchronizedSet(new HashSet<String>());
    public static final AtomicLong SILENCED = new AtomicLong();
    public static volatile String last = "";

    private static long lastPoll;

    private LoopHotArbiter() {
    }

    /** agent 侧 woven 台账（LoopWeaver 写：该类确实被我方插过探针）。 */
    private static final String WOVEN_LEDGER = "/storage/emulated/0/FCL/terminalbane-woven.log";
    private static final Set<String> WOVEN = Collections.synchronizedSet(new HashSet<String>());
    private static long wovenReadAt;

    /** 【修420】读 woven 台账（2 秒缓存）：做"确实插桩过"的第二道校验。 */
    private static boolean wovenLedgerContains(String cls) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - wovenReadAt > 2000L) {
                wovenReadAt = now;
                File f = new File(WOVEN_LEDGER);
                if (f.isFile()) {
                    BufferedReader r = new BufferedReader(new FileReader(f));
                    try {
                        String line;
                        while ((line = r.readLine()) != null) {
                            String cn = line.trim();
                            if (cn.length() > 0) {
                                WOVEN.add(cn);
                            }
                        }
                    } finally {
                        r.close();
                    }
                }
            }
            return WOVEN.contains(cls);
        } catch (Throwable t) {
            SilentWatch.note("LoopHotArbiter.wovenLedger", t);
            return false;
        }
    }

    /** 供 ClientSentry 的哨兵线程每秒调用（内部自带 5 秒节流）。 */
    public static void poll() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastPoll < POLL_MS) {
                return;
            }
            lastPoll = now;
            File f = new File(HOT_LEDGER);
            if (!f.isFile() || f.length() <= 0L) {
                return;
            }
            BufferedReader r = new BufferedReader(new FileReader(f));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    handle(line);
                }
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            SilentWatch.note("LoopHotArbiter.poll", t);
        }
    }

    /** 台账行格式：{@code MM-dd HH:mm:ss | <类名> | 超<N>次} */
    private static void handle(String line) {
        try {
            if (line == null || line.length() == 0 || line.startsWith("#")) {
                return;
            }
            String[] parts = line.split("\\|");
            if (parts.length < 2) {
                return;
            }
            String cls = parts[1].trim();
            if (!looksLikeClass(cls) || DONE.contains(cls)) {
                return;
            }
            if (SILENCED.get() >= MAX_SILENCE) {
                return;
            }
            DONE.add(cls);
            Class<?> target = null;
            try {
                target = Class.forName(cls, false, LoopHotArbiter.class.getClassLoader());
            } catch (Throwable ignored) {
                try {
                    ClassLoader tccl = Thread.currentThread().getContextClassLoader();
                    target = tccl == null ? null : Class.forName(cls, false, tccl);
                } catch (Throwable ignored2) {
                    target = null;
                }
            // 从两个加载器都拿不到 ⇒ 跳过（原写法少了一个闭合括号，修419 一并修正）
            }
            if (target == null) {
                LOG.warn("[TerminalBane] 修414 闭环：热点类 {} 已卸载/找不到，跳过封印", cls);
                return;
            }
            if (isTrusted(cls)) {
                return;
            }
            // 【修419 · 缺口修复】只有"我方此前亲手点名过"的类才允许封印：
            //   否则对手只要往 HOT 台账里写几行类名（那个目录它也能写），就能诱导我们
            //   去全返回封印**任意第三方 mod**（= 借刀杀人，DoS 到我方"盟友"身上）。
            if (!ClientSentry.isSuspect(cls) || !wovenLedgerContains(cls)) {
                LOG.warn("[TerminalBane] 修420 双校验：HOT 点了 {}，但（嫌疑名单={}／插桩台账={}）不齐 ⇒ 拒绝封印",
                        cls, ClientSentry.isSuspect(cls), wovenLedgerContains(cls));
                GuardEvents.reportThrottled("loop419:" + cls,
                        "修420 双校验：拒绝封印未被我方点名+插桩过的类 " + cls);
                return;
            }
            // 【修423】★进游戏默认关闭「全返回」★：闭环自动封印也必须吃这个开关
            //   —— 否则开关关了，闭环还会自己动手把别人方法体压平（用户要求：默认关闭）。
            //   默认关时**只上报、不施放**（热点照样可见，需要时手动开）。
            if (!BaneConfig.allReturnEnabled) {
                LOG.info("[TerminalBane] 修423：检测到死循环热点 {}，但「全返回」默认关闭 ⇒ 未封印（需手动开）", cls);
                GuardEvents.reportThrottled("loop423:" + cls,
                        "修423：死循环热点 " + cls + " 已识别；「全返回」默认关闭 ⇒ 未施放封印");
                return;
            }
            boolean ok = AllReturn.silence(target, AllReturn.LEVEL_ALL);
            if (ok) {
                SILENCED.incrementAndGet();
                last = cls;
                LOG.warn("[TerminalBane] 修414 闭环封印：{}（回边探针判为死循环热点）⇒ 方法体已全返空，循环被掐死", cls);
                GuardEvents.reportThrottled("loop414:" + cls,
                        "修414 闭环：死循环热点 " + cls + " 已被全返回封印");
            }
        } catch (Throwable t) {
            SilentWatch.note("LoopHotArbiter.handle", t);
        }
    }

    /** 一行摘要（体检/stat）。 */
    public static String summary() {
        long n = SILENCED.get();
        return n <= 0L ? "闭环封印=0" : "闭环封印=" + n + "（最近 " + last + "）";
    }

    private static boolean looksLikeClass(String s) {
        return s.length() > 3 && s.indexOf('.') > 0 && !s.contains(" ") && !s.contains("#");
    }

    private static boolean isTrusted(String cn) {
        return cn.startsWith("net.minecraft") || cn.startsWith("net.minecraftforge")
                || cn.startsWith("cpw.mods") || cn.startsWith("com.mojang")
                || cn.startsWith("com.terminalbane") || cn.startsWith("java.")
                || cn.startsWith("javax.") || cn.startsWith("jdk.") || cn.startsWith("sun.");
    }
}