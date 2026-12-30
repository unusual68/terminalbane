package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

/**
 * 【D4 · 2026-10-20】**防御有效性自检**：把“防御到底有没有在生效”从“看日志猜”变成**断言 + 自动修复**。
 *
 * <p>两类检查：
 * <ol>
 *   <li><b>周期状态断言</b>（每 60 秒，零实体、零副作用）：对每个带剑玩家断言
 *       {@code protectedNow / HolderWard.active / 剑契} 为真；断言 {@code BaneGuard} 与
 *       {@code InventoryPulseEvents} 还在总线表里；断言事件 tick 心跳、防御心跳没有停摆。
 *       任一项失败 ⇒ 记台账 + <b>当场修复</b>（补注册监听器 + 走一次 {@code driveEmergency}）。</li>
 *   <li><b>假人实弹</b>（仅手动按钮触发）：生成一个手持我方剑的假玩家，做**对照 + 测试**两刀
 *       （先无剑挨一刀、再有剑挨一刀），验证“有剑真的挡下、无剑真的掉血”。测完立刻移除。</li>
 * </ol>
 *
 * <p>为什么不做“每 5 分钟自动生成假人”：那会在玩家世界里周期性冒出实体，副作用大于收益。
 * 自动部分只做**无副作用断言**；真刀真枪的验证放在手动按钮里。
 */
public final class DefenseSelfCheck {

    public static final AtomicLong RUNS = new AtomicLong();
    public static final AtomicLong ISSUES = new AtomicLong();
    public static final AtomicLong REPAIRS = new AtomicLong();
    private static volatile long lastRunMs = 0L;
    private static volatile long lastOkMs = 0L;
    private static volatile String lastLine = "未运行";

    private DefenseSelfCheck() {
    }

    /** 由 GuardTicker 每 tick 调用（内部 60 秒节流）。 */
    public static void tick(MinecraftServer server) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastRunMs < 60_000L) {
                return;
            }
            run(server, false);
        } catch (Throwable t) {
            SilentWatch.note("DefenseSelfCheck.tick", t);
        }
    }

    /** 立即运行（绕过节流；界面按钮用）。 */
    public static String runNow(MinecraftServer server) {
        return run(server, true);
    }

    private static String run(MinecraftServer server, boolean force) {
        try {
            long now = TrustedClock.monoMillis();
            if (!force && now - lastRunMs < 60_000L) {
                return lastLine;
            }
            lastRunMs = now;
            RUNS.incrementAndGet();
            if (server == null) {
                return lastLine = "防御自检=跳过（无服务端）";
            }
            // 【P1 · 2026-10-20】防御被有意关闭时不报“异常”（否则研究档/关闭档会一直红）
            if (DefenseSeal.labMode() || DefenseSeal.damageMode() == 2) {
                return lastLine = "防御自检=已关闭（" + (DefenseSeal.labMode() ? "研究档" : "关闭档") + "，跳过）";
            }
            List<String> issues = new ArrayList<>();
            boolean anyoneHolding = false;
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                try {
                    if (p == null || !BaneGuard.holding(p)) {
                        continue;
                    }
                    // 【修1033】我方假人/裸靶：protectedNow/HolderWard/剑契是"真人"判据，对假人恒 false，
                    //   21:32 局 D4 因此每 60 秒报一次 protectedNow=false(裸靶子) 的假异常。假人走自己的神躯判据。
                    if (FakeHolderSpawner.isOurs(p)) {
                        if (FakeHolderSpawner.isBareStrict(p) && !FakeHolderWard.active(p)) {
                            boolean armed = com.terminalbane.core.FakeHolderSwordWard.armedForBare(
                                    p, DefenseSeal.wardHoldGraceMs());   // ServerPlayer 本身就是 Player
                            if (armed) {
                                issues.add("FakeHolderWard=false(" + p.getName().getString() + ")");
                            }
                        } else if (!FakeHolderSpawner.isBareStrict(p) && !FakeHolderWard.active(p)) {
                            issues.add("FakeHolderWard=false(" + p.getName().getString() + ")");
                        }
                        continue;
                    }
                    anyoneHolding = true;
                    // 剑契续期独立做：即使护盾档的脆弱期（protectedNow 故意 false）也要续
                    if (DefenseSeal.swordPact()) {
                        SwordPact.refresh(p);
                    }
                    // 【P1】护盾档破盾后的 2 秒脆弱期是**设计行为**，不能算异常
                    boolean vulnerable = DefenseSeal.damageMode() == 1 && SwordShield.vulnerable(p);
                    if (!vulnerable && !BaneGuard.protectedNow(p)) {
                        issues.add("protectedNow=false(" + p.getName().getString() + ")");
                    }
                    if (DefenseSeal.damageMode() == 0 && !HolderWard.active(p)) {
                        issues.add("HolderWard=false(" + p.getName().getString() + ")");
                    }
                    // 【P0-1】护盾档：读取锚定/硬免疫让路是设计，但移除闸必须仍然生效。
                    if (DefenseSeal.damageMode() == 1 && !HolderWard.noRemoveActive(p)) {
                        issues.add("HolderWard.noRemove=false(" + p.getName().getString() + ")");
                    }
                    if (DefenseSeal.swordPact() && !SwordPact.active(p)) {
                        issues.add("剑契未续期(" + p.getName().getString() + ")");
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个玩家读失败不中断自检 */
                }
            }
            if (!anyoneHolding) {
                lastLine = "防御自检=无带剑玩家（跳过）";
                return lastLine;
            }
            if (!BusGuard.isListenerPresent(BaneGuard.class)) {
                issues.add("BaneGuard 不在总线表");
            }
            if (!BusGuard.isListenerPresent(InventoryPulseEvents.class)) {
                issues.add("InventoryPulseEvents 不在总线表");
            }
            if (BusGuard.serverTickAgeMs() > 3000L) {
                issues.add("服务端事件 tick 停摆 >3s");
            }
            // 【P1】应急维持正在跑（总线被拔、agent 兜底）⇒ 心跳旧是预期的，不报异常
            boolean emergencyActive = DefenseHeartbeat.emergencyAgeMs() <= 3000L;
            if (DefenseHeartbeat.tickAgeMs() > 3000L && !emergencyActive) {
                issues.add("防御心跳停摆 >3s");
            }
            if (issues.isEmpty() && BusGuard.serverTickAgeMs() > 3000L && emergencyActive) {
                return lastLine = "防御自检=降级-正常（事件 tick 停摆，应急维持中）";
            }
            if (issues.isEmpty()) {
                lastOkMs = now;
                lastLine = "防御自检=OK（保护/移除闸/剑契/监听器/心跳在线；读取锚定按档位）";
                return lastLine;
            }
            // ---- 自动修复 ----
            ISSUES.incrementAndGet();
            int revived = BusGuard.verifyAndResurrectNow();
            try {
                BaneGuard.driveEmergency(server);
            } catch (Throwable ignored) {
                /* 允许：兜底维持失败不影响自检结论 */
            }
            if (revived > 0) {
                REPAIRS.incrementAndGet();
            }
            String msg = "[D4 防御自检] 发现 " + issues.size() + " 项异常：" + issues
                    + " ⇒ 已补注册 " + revived + " 个监听器 + 兜底维持一次";
            lastLine = "防御自检=异常" + issues.size() + "项（已修复" + revived + "）";
            try {
                ActionLedger.record("defenseSelfCheck", msg);
            } catch (Throwable ignored) {
                /* 允许：台账失败不影响自检 */
            }
            GuardEvents.reportThrottled("defenseSelfCheck", msg);
            return lastLine;
        } catch (Throwable t) {
            SilentWatch.note("DefenseSelfCheck.run", t);
            return lastLine = "防御自检=异常（内部错误）";
        }
    }

    /**
     * 【D4】**假人实弹**：对照 + 测试两刀。仅应在服务端线程调用（界面按钮会 server.execute）。
     *
     * @return 人话结论
     */
    public static String runFakeHolderTest(MinecraftServer server, ServerPlayer owner) {
        ServerPlayer fake = null;
        try {
            if (server == null) {
                return "假人自检=跳过（无服务端）";
            }
            fake = FakeHolderSpawner.spawn(owner);
            if (fake == null) {
                return "假人自检=生成失败（看日志 fakeHolderFail）";
            }
            // ① 对照：无剑挨一刀 —— 必须掉血，否则“假人本身不可测”
            fake.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            fake.setInvulnerable(false);
            fake.invulnerableTime = 0;
            fake.hurtTime = 0;
            float h0 = fake.getHealth();
            boolean hurt0 = fake.hurt(fake.damageSources().generic(), 5.0F);
            float h1 = fake.getHealth();
            boolean controlTakes = hurt0 && h1 < h0 - 0.01F;

            // ② 测试：手持我方剑挨一刀 —— 应该被金身/锚定挡下
            fake.setItemInHand(InteractionHand.MAIN_HAND,
                    new ItemStack(com.terminalbane.TerminalBaneMod.BANE_SWORD.get()));
            fake.setHealth(fake.getMaxHealth());
            fake.invulnerableTime = 0;
            fake.hurtTime = 0;
            float h2 = fake.getHealth();
            boolean hurt1 = fake.hurt(fake.damageSources().generic(), 5.0F);
            float h3 = fake.getHealth();
            boolean blocked = !hurt1 && h3 >= h2 - 0.01F;

            String verdict;
            if (!controlTakes) {
                verdict = "不确定：对照刀也打不动（假人本身不吃伤害）⇒ 本次不能证明金身";
            } else if (blocked) {
                verdict = "✓ 通过：无剑 5 点伤害打进（" + h0 + "→" + h1 + "），有剑同一刀被挡（" + h2 + "→" + h3 + "）";
            } else {
                verdict = "✗ 失败：有剑仍被打进（hurt=" + hurt1 + "，" + h2 + "→" + h3 + "）⇒ 防御链没生效";
            }
            String line = "假人自检=" + verdict;
            try {
                ActionLedger.record("defenseProbe", line);
            } catch (Throwable ignored) {
                /* 允许：台账失败不影响结论 */
            }
            GuardEvents.reportThrottled("defenseProbe", line);
            return line;
        } catch (Throwable t) {
            SilentWatch.note("DefenseSelfCheck.fakeHolderTest", t);
            return "假人自检=异常（" + t.getClass().getSimpleName() + "）";
        } finally {
            try {
                if (fake != null) {
                    FakeHolderSpawner.remove(fake); // 【P1】必须走 remove：可见假玩家还要从玩家列表摘掉
                }
            } catch (Throwable ignored) {
                /* 允许：清理失败不影响结论 */
            }
        }
    }

    public static String line() {
        try {
            return "自检=" + lastLine + (lastOkMs > 0L ? "" : "")
                    + "（跑" + RUNS.get() + "/异常" + ISSUES.get() + "/修复" + REPAIRS.get() + "）";
        } catch (Throwable t) {
            return "自检=?";
        }
    }
}
