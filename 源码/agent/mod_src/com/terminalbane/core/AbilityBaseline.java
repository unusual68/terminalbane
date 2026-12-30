package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修358-W24 · 玩家 abilities 基线】（红队第八轮 W24）
 *
 * <p>推演结论：{@code Player.getAbilities()} 在全工程只被**读取**过两次
 * （虚空哨兵读到 {@code flying} 就跳过救援；MoveDiag 纯诊断）⇒ **既无基线也无回写**。三条真实杀招：
 * <ul>
 *   <li>{@code abilities.invulnerable = true} ⇒ 处决链若走 hurt **全免**（打不死）；</li>
 *   <li>{@code abilities.flying = true} ⇒ **把虚空救援"骗开"**（哨兵以为玩家在正常飞）；</li>
 *   <li>{@code mayfly=false} / {@code walkSpeed≈0} ⇒ 走不动、飞不动（玩家看到的是"卡死"，不是被打）。</li>
 * </ul>
 *
 * <p>刀法：每 2 秒与**首次见到的基线**比对 `invulnerable` / `mayfly` / `instabuild` / 行走速度 / 飞行速度，
 * 不一致 ⇒ 记账 ＋ 告警 ＋ 回写基线（{@code BaneConfig.abilityBaselineFix}，默认开）。
 * 另外单独一条**子判据**：`flying=true` 但基线 `mayfly=false` ⇒ 判「非法飞行」并把 `flying` 压回 false
 * （这条不误伤：合法飞行必然 `mayfly=true`——创造/旁观模式下也是）。
 */
public final class AbilityBaseline {

    private static final AtomicLong FIXES = new AtomicLong();
    private static volatile long lastCheck = 0L;
    private static volatile String lastNote = "";
    private static final java.util.Map<java.util.UUID, Object[]> BASE =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Object[]>();
    /** 【修384】上次见到的游戏模式（0=生存/冒险 1=创造 2=旁观）——模式一变就重采基线。 */
    private static final java.util.Map<java.util.UUID, Integer> LAST_MODE =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Integer>();

    private AbilityBaseline() {
    }

    /** 生命周期 epoch 切换：只丢弃该玩家的旧实例基线。 */
    public static void forget(java.util.UUID id) {
        if (id == null) return;
        BASE.remove(id);
        LAST_MODE.remove(id);
    }

    /** 【修384】清空**所有**基线（换世界：上一局创造模式的 invulnerable/instabuild 会当成本局基线）。 */
    public static void forgetAll() {
        try {
            BASE.clear();
            LAST_MODE.clear();
        } catch (Throwable ignored) {
        }
    }

    /** 每 2 秒一次（由 BaneGuard 的玩家 tick 驱动）。 */
    public static void tick(net.minecraft.server.level.ServerPlayer sp) {
        try {
            if (!BaneConfig.abilityBaselineFix || sp == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastCheck < 2000L) {
                return;
            }
            lastCheck = now;
            net.minecraft.world.entity.player.Abilities a = sp.getAbilities();
            if (a == null) {
                return;
            }
            java.util.UUID id = sp.getUUID();
            // 【学第三方模组 + funny · 按回去】按回期间 abilities 由 SwordPressBack 每 tick 主动授予，
            //   不能当“被篡改”压回基线；关掉 swordPressBack 后本类会自然把非法值还原。
            if (SwordPressBack.isActive(sp)) {
                return;
            }
            // 【修384】游戏模式感知：
            // ① 创造/旁观下 invulnerable=true、instabuild=true、mayfly=true **都是原版合法值**
            //    ⇒ 不审计（治实机 W33 误报「abilities 基线 invulnerable=true / instabuild=true」）、不还原、不采基线；
            // ② 模式一变（创造↔生存↔旁观）立即重采基线——否则「创造采到的 instabuild=true」会在切生存后
            //    被我们**改回 true**（比误报危险得多：生存里凭空获得创造能力）。
            int mode = 0;
            try {
                mode = sp.isCreative() ? 1 : (sp.isSpectator() ? 2 : 0);
            } catch (Throwable ignored) {
            }
            Integer prevMode = LAST_MODE.get(id);
            boolean modeChanged = prevMode == null || prevMode.intValue() != mode;
            LAST_MODE.put(id, Integer.valueOf(mode));
            if (mode != 0) {
                BASE.remove(id); // 创造/旁观：无基线（免疫误报，也绝不会把创造值带进生存）
                return;
            }
            if (modeChanged) {
                BASE.remove(id); // 刚回生存：重采一次干净基线
            }
            Object[] base = BASE.get(id);
            if (base == null) {
                BASE.put(id, new Object[]{Boolean.valueOf(a.invulnerable), Boolean.valueOf(a.mayfly),
                        Boolean.valueOf(a.instabuild), Boolean.valueOf(a.flying),
                        Double.valueOf(a.getWalkingSpeed()), Double.valueOf(a.getFlyingSpeed())});
                // 【修367-W33】基线合理性：invulnerable/instabuild/非法 flying/行走速度≈0 当基线 ⇒ 投毒告警
                BaselineAudit.checkAbilitiesBase(a.invulnerable, a.instabuild, a.mayfly, a.flying,
                        a.getWalkingSpeed());
                return;
            }
            boolean fInv = ((Boolean) base[0]).booleanValue();
            boolean fMay = ((Boolean) base[1]).booleanValue();
            boolean fInst = ((Boolean) base[2]).booleanValue();
            double fWalk = ((Double) base[4]).doubleValue();
            double fFly = ((Double) base[5]).doubleValue();
            // 【修1145 · v60】持剑飞行豁免：被 SwordFlight 授予飞行的玩家，mayfly/flying 是本类主动授予的合法值，
            //   不能当"被篡改"压回，否则刚授予的飞行会在下一轮被还原（表现为"飞不起来/飞一秒落地"）。
            //   注意只豁免 mayfly/flying 两项；invulnerable/instabuild/速度仍照常审计。
            boolean flightGranted = SwordFlight.isFlightGranted(id);
            String hit = null;
            if (a.invulnerable != fInv) {
                hit = "invulnerable " + fInv + "→" + a.invulnerable;
                a.invulnerable = fInv;
            }
            if (!flightGranted && a.mayfly != fMay) {
                hit = app(hit, "mayfly " + fMay + "→" + a.mayfly);
                a.mayfly = fMay;
            }
            if (a.instabuild != fInst) {
                hit = app(hit, "instabuild " + fInst + "→" + a.instabuild);
                a.instabuild = fInst;
            }
            if (Math.abs(a.getWalkingSpeed() - fWalk) > 1.0E-4D) {
                hit = app(hit, "walkSpeed " + fWalk + "→" + a.getWalkingSpeed());
                a.setWalkingSpeed((float) fWalk);
            }
            if (Math.abs(a.getFlyingSpeed() - fFly) > 1.0E-4D) {
                hit = app(hit, "flySpeed " + fFly + "→" + a.getFlyingSpeed());
                a.setFlyingSpeed((float) fFly);
            }
            // 子判据：非法 flying（mayfly=false 却 flying=true）⇒ 把 flying 压回 false（否则虚空救援被骗开）
            // 【修1145】持剑飞行豁免：本类授予的飞行 mayfly=true，不算非法，也不压回。
            if (!flightGranted && a.flying && !fMay) {
                hit = app(hit, "非法 flying（mayfly=false）→ 已压回");
                a.flying = false;
            }
            if (hit != null) {
                FIXES.incrementAndGet();
                lastNote = hit;
                GuardEvents.reportThrottled("abil358",
                        "[修358-W24 能力基线] abilities 被改 ⇒ 已还原：" + hit
                                + "（invulnerable=处决免伤 / flying=骗开虚空救援）");
            }
        } catch (Throwable t) {
            SilentWatch.note("AbilityBaseline.tick", t);
        }
    }

    private static String app(String hit, String add) {
        return hit == null ? add : hit + "; " + add;
    }

    /** 还原累计次数。 */
    public static long fixes() {
        return FIXES.get();
    }

    /** 一行摘要（自检行 / 页 11 用）。 */
    public static String summary() {
        try {
            long n = FIXES.get();
            if (n == 0L) {
                return "能力基线=0";
            }
            return "能力被改=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "能力基线=?";
        }
    }
}