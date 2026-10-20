package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修351-W18 · 注册表校验】（红队第六轮 W18）
 *
 * <p>推演结论：比「用命令打我」更底层的一招是 —— **让我的东西不存在**：把 **`terminalbane:bane_sword`
 * 从物品注册表移除 / 改名 / 顶替**（或让 `BANE_SWORD.get()` 返回别的实例）⇒ 存档里的剑在加载时
 * **找不到对应物品** ⇒ 变成空气，**带剑金身静默失效**（玩家只看到"剑没了"，看不出原因）。
 *
 * <p>刀法（客观判据，不点名任何 mod）：每 10 秒校验三件事 ——
 * ① `BuiltInRegistries.ITEM.getKey(BANE_SWORD.get())` 仍是 `terminalbane:bane_sword`；
 * ② 注册表仍**含**该键；③ 按该键反查拿到的**仍是同一个物品实例**（防"顶替"）。
 * 任一不成立 ⇒ 告警 `[修351-W18 注册表校验]`（并进自检行）。
 *
 * <p>诚实边界：只**发现**、不自动重建注册表（注册表不可安全回写）；发现后建议重进世界 / 重启。
 */
public final class RegistryGuard {

    private static final String NS = "terminalbane";
    private static final String PATH = "bane_sword";

    private static final AtomicLong BAD = new AtomicLong();
    private static volatile long lastCheckMs = 0L;
    private static volatile String lastNote = "";
    private static volatile boolean lastOk = true;

    private RegistryGuard() {
    }

    /** 每 10 秒一次（由 GuardPulse.audit 驱动）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastCheckMs < 10000L) {
                return;
            }
            lastCheckMs = now;
            boolean ok = true;
            String note = "";
            try {
                net.minecraft.world.item.Item sword = com.terminalbane.TerminalBaneMod.BANE_SWORD.get();
                net.minecraft.resources.ResourceLocation rl =
                        net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(sword);
                String s = rl == null ? "null" : rl.toString();
                if (rl == null || !(NS + ":" + PATH).equals(s)) {
                    ok = false;
                    note = "剑注册名=" + s;
                } else {
                    net.minecraft.resources.ResourceLocation want =
                            new net.minecraft.resources.ResourceLocation(NS, PATH);
                    if (!net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(want)) {
                        ok = false;
                        note = "注册表缺少 " + NS + ":" + PATH;
                    } else if (net.minecraft.core.registries.BuiltInRegistries.ITEM.get(want) != sword) {
                        ok = false;
                        note = "注册表里 " + NS + ":" + PATH + " 已被顶替（不是我方物品实例）";
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("RegistryGuard.read", t);
                return;
            }
            if (!ok) {
                BAD.incrementAndGet();
                lastNote = note;
                GuardEvents.reportThrottled("regguard",
                        "[修351-W18 注册表校验] 我方剑注册项异常：" + note
                                + " ⇒ 剑会变空气（带剑金身静默失效）");
            }
            lastOk = ok;
        } catch (Throwable t) {
            SilentWatch.note("RegistryGuard.tick", t);
        }
    }

    /** 上次校验是否正常。 */
    public static boolean ok() {
        return lastOk;
    }

    /** 异常累计次数。 */
    public static long badCount() {
        return BAD.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = BAD.get();
            if (n == 0L) {
                return "注册表=正常";
            }
            return "注册表异常=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "注册表=?";
        }
    }
}