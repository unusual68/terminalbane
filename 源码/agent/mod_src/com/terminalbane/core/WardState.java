package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修899 · 车C/B4】**护体状态机**（把散落的判据收敛成一个可枚举的状态）。
 *
 * <p>原来"我现在有几层护体"要看 4 处：{@code HolderWard.deathActive/readActive/noRemoveActive}、
 * {@code FakeHolderWard.active}、{@code SwordShield.vulnerable}、{@code DefenseSeal.damageMode}。
 * 这里只做**读取收敛**（不改判据），并给 HUD/日志一个单一答案。
 */
public final class WardState {

    public enum State {
        NONE("无护体"),
        GRACE("剑契宽限"),
        HOLD("持剑金身"),
        SOULBOUND("魂绑加固"),
        VULNERABLE("破盾脆弱");

        public final String label;

        State(String label) {
            this.label = label;
        }
    }

    private WardState() {
    }

    /** 给一个实体算当前护体状态（只读，幂等）。 */
    public static State of(Entity e) {
        try {
            if (e == null || !DefenseSeal.enabled()) {
                return State.NONE;
            }
            if (!(e instanceof Player) && !FakeHolderWard.active(e)) {
                return State.NONE;
            }
            if (FakeHolderWard.active(e)) {
                return State.HOLD;
            }
            if (e instanceof Player p) {
                if (SwordShield.vulnerable(p)) {
                    return State.VULNERABLE;
                }
                if (DefenseBoost.active() && HolderWard.boostCovers(p)) {
                    return State.SOULBOUND;
                }
                if (HolderWard.noRemoveActive(e) || HolderWard.readActive(e)) {
                    return State.SOULBOUND;
                }
                if (HolderWard.deathActive(e)) {
                    return State.GRACE;
                }
            }
            return State.NONE;
        } catch (Throwable t) {
            SilentWatch.note("WardState.of", t);
            return State.NONE;
        }
    }

    public static String line() {
        return "护体状态机=就绪";
    }
}
