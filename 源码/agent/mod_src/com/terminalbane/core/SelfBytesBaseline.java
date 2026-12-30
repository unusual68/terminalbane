package com.terminalbane.core;

import java.io.InputStream;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.CRC32;

/**
 * 【修385 · 红队第十二轮 W39】mod 自身字节自基线（治「我方自己的类被 All-return/清空方法」）。
 *
 * <p><b>为什么必须做（解剖铁证）</b>：对手模组 {@code AllReturnTransformer} 用一张
 * {@code Guava Multimap}（类→方法清单）把目标方法改成**恒返默认值**，另有
 * {@code MadnessEntitiesFixTransformer$EmptyingMethodVisitor} 直接**清空方法体**。
 * 我方 agent 有「自我基线」（修177，管 agent 自己的类），**但 mod 侧自己的类没有任何基线**：
 * 补课只有扫原版类 ⇒ 我们自己的 {@code com/terminalbane/**} 被改是**完全静默**的。
 *
 * <p><b>刀法</b>：启动后（世界就绪、首个 60 秒轮）把我们**关键类**的 class 字节做
 * CRC32+长度快照（从 classpath 读，读不到就记「不可得」——诚实处理 union 文件系统），
 * 之后每 60 秒重读比对：长度/CRC 变了 ⇒ 告警并点名类。
 *
 * <p>注意：本判据是**观测级**——它抓的是“我方类字节在运行期被改过”，
 * 可以被我方自己的合法 mixin 影响（若将来我方给自己的类加 mixin，需把该类加入豁免）。
 */
public final class SelfBytesBaseline {

    /** 关键类（最容易被第三方 All-return/清空刀瞄准的那批）。 */
    private static final String[] CRITICAL = {
            "com.terminalbane.TerminalBaneMod",
            "com.terminalbane.core.BaneGuard",
            "com.terminalbane.core.InventoryGuard",
            "com.terminalbane.core.SwordGuard",
            "com.terminalbane.core.SwordIdentity",
            "com.terminalbane.core.SlotRollback",
            "com.terminalbane.core.GuardPulse",
            "com.terminalbane.core.GuardEvents",
            "com.terminalbane.core.TrustedClock",
            "com.terminalbane.core.RegistryGuard",
            "com.terminalbane.core.ServerObjectGuard",
            "com.terminalbane.core.EntityPurge",
            "com.terminalbane.core.AgentLedger",
            "com.terminalbane.core.BaselineAudit",
            "com.terminalbane.core.AbilityBaseline",
            "com.terminalbane.core.SilentWatch",
            "com.terminalbane.item.BaneSwordItem",
            "com.terminalbane.client.HudRescueOverlay",
    };

    private static final java.util.Map<String, long[]> BASE = new java.util.HashMap<String, long[]>();
    private static final java.util.Map<String, String> BASE_NAME = new java.util.HashMap<String, String>();
    private static final AtomicLong CHANGED = new AtomicLong();
    private static volatile String lastNote = "";
    private static volatile long lastTickMs;
    private static volatile int captured;
    private static volatile int unavailable;

    private SelfBytesBaseline() {
    }

    /** 读 classpath 上的自身字节（不可得返 null，绝不抛）。 */
    private static byte[] read(String dotName) {
        try {
            String path = "/" + dotName.replace('.', '/') + ".class";
            InputStream in = SelfBytesBaseline.class.getClassLoader().getResourceAsStream(path);
            if (in == null) {
                return null;
            }
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(8192);
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static long[] stamp(byte[] b) {
        try {
            CRC32 c = new CRC32();
            c.update(b);
            return new long[]{b.length, c.getValue()};
        } catch (Throwable t) {
            return null;
        }
    }

    /** 每 60 秒一轮（由 GuardPulse.audit 驱动）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastTickMs < 60_000L) {
                return;
            }
            lastTickMs = now;
            for (String cls : CRITICAL) {
                byte[] b = read(cls);
                if (b == null) {
                    if (!BASE.containsKey(cls)) {
                        unavailable++;
                    }
                    continue;
                }
                long[] st = stamp(b);
                if (st == null) {
                    continue;
                }
                long[] old = BASE.get(cls);
                if (old == null) {
                    BASE.put(cls, st);
                    BASE_NAME.put(cls, cls.substring(cls.lastIndexOf('.') + 1));
                    captured++;
                    continue;
                }
                if (old[0] != st[0] || old[1] != st[1]) {
                    BASE.put(cls, st); // 记新值，避免每轮重复告警
                    long n = CHANGED.incrementAndGet();
                    String simple = cls.substring(cls.lastIndexOf('.') + 1);
                    lastNote = simple;
                    GuardEvents.reportThrottled("selfbytes385:" + simple,
                            "[修385-W39 自身字节] " + simple + " 的 class 字节在运行期变了（长度 "
                                    + old[0] + "→" + st[0] + "，CRC " + Long.toHexString(old[1]) + "→"
                                    + Long.toHexString(st[1]) + "，第 " + n + " 次）⇒ 疑第三方"
                                    + "All-return/清空方法刀命中我方自己的类（若为我方合法 mixin，请把该类加入豁免）");
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("SelfBytesBaseline.tick", t);
        }
    }

    /** 一行摘要（自检行用）。 */
    public static String summary() {
        try {
            if (captured == 0) {
                return "自身字节=基线不可得(0/" + CRITICAL.length + ")";
            }
            long n = CHANGED.get();
            if (n == 0L) {
                return "自身字节=" + captured + "类基线·未变";
            }
            return "自身字节=⚠被改" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "自身字节=?";
        }
    }
}