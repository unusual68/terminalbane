package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【只排除自己】当前线程正在显式攻击的目标。
 *
 * <p>我方剑/处决链的语义：除攻击者本人外，不为任何目标类型设置“免打”闸。
 * 目标一旦进入 {@link BaneCore#execute}，本类在处决期间把它登记为活跃目标；
 * 下层的真人/自家实体/盟友/守护名单保护判据看到它是当前攻击目标就放行。
 *
 * <p>只对「当前这一个目标对象」生效：攻击者本人、其它实体、非攻击路径的世界保护不受影响。
 * 用栈式保存/恢复以支持处决链内的递归执行。
 */
public final class AttackScope {
    public static final class Frame {
        final Entity target;
        final Entity root;
        final Entity attacker;
        final Frame prev;

        Frame(Entity target, Entity root, Entity attacker, Frame prev) {
            this.target = target;
            this.root = root;
            this.attacker = attacker;
            this.prev = prev;
        }
    }

    private static final ThreadLocal<Frame> CURRENT = new ThreadLocal<Frame>();

    private AttackScope() {
    }

    /** 进入一次显式攻击，返回给 {@link #exit} 恢复上一层的凭据。 */
    public static Frame enter(Entity target, Entity root, Entity attacker) {
        Frame prev = CURRENT.get();
        // 【自伤保护】攻击者本人（真人）不建立攻击帧，避免下层把“自己”当成可绕过真人保护的目标。
        //    假人自伤（holder,holder）不是真人，仍走原有帧，DeathTickSweep 不受影响。
        if (target != null && !BaneCore.isSelfAttack(target, attacker instanceof Player p ? p : null)) {
            CURRENT.set(new Frame(target, root, attacker, prev));
        }
        return prev;
    }

    /** 退出一次显式攻击。 */
    public static void exit(Frame prev) {
        if (prev == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(prev);
        }
    }

    /** 目标对象是否是当前线程正在显式攻击的对象。 */
    public static boolean isAttackTarget(Entity e) {
        if (e == null) {
            return false;
        }
        Frame f = CURRENT.get();
        return f != null && f.target == e;
    }

    /** 当前线程是否处于显式攻击中。 */
    public static boolean active() {
        return CURRENT.get() != null;
    }

    /** 当前攻击者（没有则 null）。用于在连锁/部件收尾里只跳过攻击者本人。 */
    public static Entity attacker() {
        Frame f = CURRENT.get();
        return f == null ? null : f.attacker;
    }

    /** 指定实体是否是当前攻击者本人。 */
    public static boolean isAttacker(Entity e) {
        if (e == null) {
            return false;
        }
        Frame f = CURRENT.get();
        if (f == null || f.attacker == null) {
            return false;
        }
        if (f.attacker == e) {
            return true;
        }
        // 同一玩家的不同实例也按 UUID 认作攻击者本人，防“换壳/孪生 Player”绕过自排除。
        return f.attacker instanceof Player pa && e instanceof Player pe
                && pa.getUUID() != null && pa.getUUID().equals(pe.getUUID());
    }
}
