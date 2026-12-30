package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修435 · 现场定因】<b>借刀闸门按"目标类型"细化</b>。
 *
 * <p><b>定因（02:48 那局日志铁证）</b>：场上的第三方 javaagent
 * {@code MioLibPatcher.jar}（其入口 {@code mio.Wrapper#main}）反复调用
 * {@link BaneCore#execute(Entity, Player)} 想清掉 {@code ExperienceOrb}，
 * 被我们的「借刀拦截（修343-W12）」判定为<b>外部调用攻击性 API</b> ⇒ <b>拒绝执行</b>
 * ⇒ 经验球没人清 ⇒ 用户看到"球的渲染和碰撞箱还在"。
 *
 * <p><b>判据修正（结构性、不点名任何 mod）</b>：
 * {@code execute()} 对<b>生物/玩家</b>是"攻击性 API"（借刀杀人风险）；但对
 * <b>非生物目标</b>（经验球 / 掉落物 / 其它非 {@link LivingEntity} 实体）它只是"清理 API" ——
 * 让别人帮忙清掉这些无害目标，不构成借刀杀人。所以：
 * <ul>
 *   <li>目标是 {@link LivingEntity} 或 {@link Player} ⇒ <b>照旧拦</b>（这才是真风险）；</li>
 *   <li>目标是其它实体（非生物）⇒ <b>放行</b>，但只走"清理路径"：
 *       {@code discard()} + {@link StoragePurger#purge} + {@link RemovalPacket#broadcast}
 *       + {@link GhostRegistry#rememberGhost}；<b>绝不</b>触发攻击链（连锁/追猎/播报/回血/记账）。</li>
 * </ul>
 *
 * <p>计数进自证行：{@code 借刀=放N/清M/拦K}（放=放行的外部调用、清=真的摘干净、拦=仍被拦的攻击性调用）。
 */
public final class BorrowGate {

    /** 放行的"清理型"外部调用次数。 */
    public static final AtomicLong ALLOW = new AtomicLong();
    /** 放行后真的摘干净的次数（purge 命中或已 removed）。 */
    public static final AtomicLong CLEANED = new AtomicLong();
    /** 仍被拦下的攻击性外部调用次数（目标是生物/玩家）。 */
    public static final AtomicLong BLOCK = new AtomicLong();

    private BorrowGate() {
    }

    /** 这个目标是不是"清理型"（非生物、非玩家）——判据只有类型，不看 mod。 */
    public static boolean isCleanableNonLiving(Entity e) {
        if (e == null) {
            return false;
        }
        try {
            return !(e instanceof LivingEntity) && !(e instanceof Player);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 走"只清理、不攻击"的路径（外部借用时的唯一允许动作）。
     *
     * @return 是否摘掉（或确认已没了）
     */
    public static boolean cleanup(Entity target) {
        if (target == null) {
            return false;
        }
        ALLOW.incrementAndGet();
        boolean ok = false;
        try {
            if (target.isRemoved()) {
                CLEANED.incrementAndGet();
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            target.discard();
        } catch (Throwable ignored) {
        }
        try {
            if (StoragePurger.purge(target.level(), target)) {
                ok = true;
            }
        } catch (Throwable ignored) {
        }
        try {
            RemovalPacket.broadcast(target.level(), target);
        } catch (Throwable ignored) {
        }
        try {
            GhostRegistry.rememberGhost(target);
        } catch (Throwable ignored) {
        }
        try {
            if (target.isRemoved()) {
                ok = true;
            }
        } catch (Throwable ignored) {
        }
        if (ok) {
            CLEANED.incrementAndGet();
        }
        return ok;
    }

    /** 记一次"拦下的攻击性调用"（供 {@link BaneCore} 拦人时调用）。 */
    public static void noteBlocked() {
        BLOCK.incrementAndGet();
    }

    /** 自证行片段。 */
    public static String line() {
        return "借刀=放" + ALLOW.get() + "/清" + CLEANED.get() + "/拦" + BLOCK.get();
    }
}