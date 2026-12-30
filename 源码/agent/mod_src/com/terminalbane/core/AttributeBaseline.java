package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

import net.minecraft.world.entity.player.Player;

/**
 * 【修344-W13 · 玩家属性基线校验】（红队第四轮 W13）
 *
 * <p>推演结论：我方「带剑金身」的恢复动作是 {@code setHealth(player.getMaxHealth())}（BaneGuard 多处）。
 * 对手只要改玩家 **`max_health` 属性的 base 值**（例如改成 1），我方"补到满"就变成补到 1 ⇒
 * **金身形同虚设**（这是"改地基"式绕过，比直接打我有效）。
 *
 * <p>刀法（客观判据，不点名任何 mod）：每秒校验服务端玩家的
 * {@code Attributes.MAX_HEALTH.getBaseValue()} 是否等于基线（原版默认 20.0）；
 * 偏差 > 1 ⇒ **还原 base 值** ＋ 告警（可由 {@code DefenseSeal.attrBaselineFix()=false} 关闭还原，只告警）。
 *
 * <p>诚实边界：只校验 **base 值**，不碰 modifier（生命提升药水、装备加成是正常玩法）；
 * 若服务器确实装有"合法改血量"的 mod，请把 {@code attrBaselineFix} 关掉（改成只告警）。
 */
public final class AttributeBaseline {

    private static final float BASELINE_MAX_HEALTH = 20.0F;
    private static final float TOLERANCE = 1.0F;

    private static final AtomicLong FIXES = new AtomicLong();
    private static volatile long lastScanMs = 0L;
    private static volatile String lastNote = "";
    private static final Map<java.util.UUID, Long> MAX_HEALTH_SCANS = new ConcurrentHashMap<>();

    private AttributeBaseline() {
    }

    /** 每秒一次（由 BaneGuard 的玩家 tick 驱动调用）。 */
    public static void tick(Player player) {
        try {
            if (player == null) {
                return;
            }
            // 【修1081-M7】跳过我方假玩家：fakeHolderHealth=40 与基线还原自相矛盾——
            //   属性守护每秒把假人 max_health base 写回 20，配置的假人血量默认失效。
            //   假玩家是我方资产，不参与"基线校验"语义。
            if (FakeHolderSpawner.isOurs(player) || FakeHolderSpawner.isBare(player)) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastScanMs < 1000L) {
                return;
            }
            lastScanMs = now;
            // 【修 · 2026-10-20】移速基线：对手把 MOVEMENT_SPEED 的 base 改到接近 0 时，
            //   “走路很慢、飞起来正常”（飞行用 Abilities.flyingSpeed，不走这个属性）——这里还原。
            checkMovement(player);
            Object ai = null;
            try {
                Object attr = net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH;
                ai = player.getAttribute((net.minecraft.world.entity.ai.attributes.Attribute) attr);
            } catch (Throwable ignored) {
            }
            if (ai == null) {
                return;
            }
            double base = -1.0D;
            try {
                base = ((net.minecraft.world.entity.ai.attributes.AttributeInstance) ai).getBaseValue();
            } catch (Throwable t) {
                SilentWatch.note("AttributeBaseline.read", t);
                return;
            }
            if (Math.abs(base - BASELINE_MAX_HEALTH) <= TOLERANCE) {
                return;
            }
            long n = FIXES.incrementAndGet();
            lastNote = "max_health base " + base + " → " + BASELINE_MAX_HEALTH;
            if (DefenseSeal.attrBaselineFix()) {
                try {
                    ((net.minecraft.world.entity.ai.attributes.AttributeInstance) ai).setBaseValue(BASELINE_MAX_HEALTH);
                } catch (Throwable t) {
                    SilentWatch.note("AttributeBaseline.fix", t);
                }
                GuardEvents.reportThrottled("attrbase",
                        "[修344-W13 属性基线] 玩家 max_health 基线被改（" + base + "）⇒ 已还原为 "
                                + BASELINE_MAX_HEALTH + "（第 " + n + " 次）");
            } else {
                GuardEvents.reportThrottled("attrbase",
                        "[修344-W13 属性基线] 玩家 max_health 基线被改（" + base + "）⇒ 只告警（attrBaselineFix=false）");
            }
        } catch (Throwable t) {
            SilentWatch.note("AttributeBaseline.tick", t);
        }
    }

    /** Restore a poisoned/non-positive effective max-health attribute before a death recovery writes health. */
    public static boolean ensureSafeMaxHealth(Player player) {
        return ensureSafeMaxHealth(player, false);
    }

    public static boolean ensureSafeMaxHealth(Player player, boolean force) {
        if (player == null) return false;
        try {
            // 【修1081-M7】同 tick()：假玩家血量由 fakeHolderHealth 自主管理，不走基线还原。
            if (FakeHolderSpawner.isOurs(player) || FakeHolderSpawner.isBare(player)) {
                return false;
            }
            net.minecraft.world.entity.ai.attributes.AttributeInstance inst =
                    player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (inst == null) return false;
            double baseline = VanillaAttributes.playerBaseline(
                    net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            if (!Double.isFinite(baseline) || baseline <= 0.0D) baseline = BASELINE_MAX_HEALTH;
            double base = inst.getBaseValue();
            long now = TrustedClock.monoMillis();
            java.util.UUID id = player.getUUID();
            Long previous = MAX_HEALTH_SCANS.get(id);
            boolean scanModifiers = force || previous == null || now - previous.longValue() >= 1000L;
            if (scanModifiers) MAX_HEALTH_SCANS.put(id, Long.valueOf(now));
            boolean repaired = false;
            double safeBase = PlayerLifecyclePolicy.safeMaxHealth(base, baseline);
            if (DefenseSeal.attrBaselineFix() && VanillaAttributes.differs(base, baseline)) safeBase = baseline;
            if (safeBase != base) {
                inst.setBaseValue(safeBase);
                repaired = true;
            }
            if (scanModifiers) for (net.minecraft.world.entity.ai.attributes.AttributeModifier modifier
                    : new java.util.ArrayList<>(inst.getModifiers())) {
                double amount = modifier.getAmount();
                boolean invalid = !Double.isFinite(amount)
                        || (modifier.getOperation() == net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADDITION
                            && amount < -Math.max(1.0D, baseline))
                        || (modifier.getOperation() != net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADDITION
                            && amount <= -1.0D);
                if (invalid) {
                    inst.removeModifier(modifier);
                    repaired = true;
                    GuardEvents.reportThrottled("maxHealthModifier:" + player.getUUID(),
                            "金身恢复：移除导致 max_health 非正/非有限的异常 modifier（" + modifier.getId() + "）");
                }
            }
            double effective = inst.getValue();
            if (!Double.isFinite(effective) || effective <= 0.0D) {
                // Do not strip unrelated modifiers: remove only health modifiers proven invalid by sign/range.
                if (!scanModifiers) return false;
                for (net.minecraft.world.entity.ai.attributes.AttributeModifier modifier
                        : new java.util.ArrayList<>(inst.getModifiers())) {
                    if (!Double.isFinite(modifier.getAmount())
                            || (modifier.getOperation() == net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADDITION
                                && modifier.getAmount() < 0.0D)
                            || (modifier.getOperation() != net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADDITION
                                && modifier.getAmount() <= -1.0D)) {
                        inst.removeModifier(modifier);
                    }
                }
                inst.setBaseValue(baseline);
                effective = inst.getValue();
                repaired = true;
            }
            if (repaired) {
                FIXES.incrementAndGet();
                lastNote = "max_health effective " + effective + " baseline=" + baseline;
                GuardEvents.reportThrottled("maxHealthRepair:" + player.getUUID(),
                        "金身恢复：修复无效最大生命值（base=" + base + "，effective=" + effective + "）");
            }
            return Double.isFinite(effective) && effective > 0.0D;
        } catch (Throwable t) {
            SilentWatch.note("AttributeBaseline.ensureMaxHealth", t);
            return false;
        }
    }

    /** 【修 · 2026-10-20】移速基线（原版玩家 0.1；只拦“明显异常”的 base，正常药水/装备是 modifier 不动）。 */
    private static void checkMovement(Player player) {
        try {
            net.minecraft.world.entity.ai.attributes.AttributeInstance speed =
                    player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
            if (speed == null) {
                return;
            }
            double base = speed.getBaseValue();
            if (base >= 0.02D && base <= 0.3D) {
                return; // 正常范围（含轻微改速）
            }
            long n = FIXES.incrementAndGet();
            lastNote = "movement_speed base " + base + " → 0.1";
            if (DefenseSeal.attrBaselineFix()) {
                speed.setBaseValue(0.1D);
                GuardEvents.reportThrottled("attrbaseMove",
                        "[修 · 2026-10-20 属性基线] 移速 base 被改成 " + base
                                + "（走路会极慢、飞行不受影响）⇒ 已还原 0.1（第 " + n + " 次）");
            } else {
                GuardEvents.reportThrottled("attrbaseMove",
                        "[修 · 2026-10-20 属性基线] 移速 base 异常（" + base + "）⇒ 只告警（attrBaselineFix=false）");
            }
        } catch (Throwable t) {
            SilentWatch.note("AttributeBaseline.checkMovement", t);
        }
    }

    public static void forget(java.util.UUID id) {
        if (id != null) MAX_HEALTH_SCANS.remove(id);
    }

    /** 还原累计次数（可视面用）。 */
    public static long fixes() {
        return FIXES.get();
    }

    /** 最近一次命中描述。 */
    public static String lastNote() {
        return lastNote;
    }

    /** 一行摘要。 */
    public static String summary() {
        try {
            long n = FIXES.get();
            if (n == 0L) {
                return "属性基线=0";
            }
            return "属性基线=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "属性基线=?";
        }
    }
}