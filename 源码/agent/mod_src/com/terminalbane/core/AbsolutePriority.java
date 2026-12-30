package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修867】**绝对优先权·多路径重试**：一条路不通就换下一条，并报告"死在第几层"。
 *
 * <p>路径顺序（从轻到重）：
 * <ol>
 *   <li>1️⃣ 全链处决 {@link BaneCore#execute}</li>
 *   <li>2️⃣ 改血钉死 {@link HealthOnlyAttack#strikePin}</li>
 *   <li>3️⃣ 移除 + 验证 {@link KillService}</li>
 *   <li>4️⃣ 底层除名 {@link StoragePurger}</li>
 * </ol>
 *
 * <p>判成功的标准统一为「不在了」：`isRemoved() && !BaneCore.stillInLevel(e)`；
 * 改血那层额外接受「血已归零」。
 */
public final class AbsolutePriority {

    private AbsolutePriority() {
    }

    /** 【修961】防递归：AbsolutePriority 的“全链”会回调 BaneCore.execute；
     *  execute 又按画像调用 AbsolutePriority ⇒ 双方无 guard 会无限递归（服务端 tick 停摆）。
     *  同一线程进入本链后，内层 execute 不再触发画像直杀。 */
    private static final ThreadLocal<Boolean> ACTIVE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static boolean active() {
        return ACTIVE.get();
    }

    public static String strike(Entity target, Player actor) {
        if (ACTIVE.get()) {
            return "已在优先权链内";
        }
        ACTIVE.set(Boolean.TRUE);
        try {
            return strike0(target, actor);
        } finally {
            ACTIVE.remove();
        }
    }

    private static String strike0(Entity target, Player actor) {
        if (target == null) {
            return "目标为空";
        }
        StringBuilder sb = new StringBuilder();
        // 1️⃣ 全链
        try {
            KillContext.nextTrigger("priority"); // 【修1131】标注出手来源
            boolean ok = BaneCore.execute(target, actor);
            sb.append("1️⃣全链=").append(ok ? "✓" : "✗").append(' ');
            if (gone(target)) {
                return sb.append("⇒ 已除名").toString();
            }
        } catch (Throwable t) {
            sb.append("1️⃣全链=异常 ");
        }
        // 2️⃣ 改血
        try {
            // 【修1085】血量非法（Infinity/NaN）⇒ 改血层直接跳过：
            //   12-03 局 第三方终端实体 的 getHealth() override 成 Infinity，钉 0 被压回 Infinity，
            //   `hp <= 0` 恒 false ⇒ 每轮都白跑一遍 setter/直写/Unsafe 三路（160 次守护证据刷屏）。
            //   这种目标只能靠"移除 + 断重建源"，改血是纯浪费。
            boolean badHealth = false;
            try {
                badHealth = target instanceof LivingEntity leHp && !Float.isFinite(leHp.getHealth());
            } catch (Throwable ignored) {
                /* 允许：读不到血量就按正常流程走 */
            }
            if (badHealth) {
                sb.append("2️⃣改血=跳过(血量非法) ");
            } else {
                boolean ok = HealthOnlyAttack.strikePin(target, actor);
                boolean zero = target instanceof LivingEntity le && le.getHealth() <= 0.0F;
                sb.append("2️⃣改血=").append(ok ? "✓" : "✗").append(zero ? "(血已0)" : "").append(' ');
                if (gone(target)) {
                    return sb.append("⇒ 已除名").toString();
                }
            }
        } catch (Throwable t) {
            sb.append("2️⃣改血=异常 ");
        }
        // 3️⃣ 移除 + 验证
        try {
            // 【修867】走公开入口：移除 + 验证（内部已含 eraseVerified 的双参逻辑）
            boolean ok = KillService.eraseAndReport(target, false);
            sb.append("3️⃣移除=").append(ok ? "✓" : "✗").append(' ');
            if (gone(target)) {
                return sb.append("⇒ 已除名").toString();
            }
        } catch (Throwable t) {
            sb.append("3️⃣移除=异常 ");
        }
        // 4️⃣ 底层除名
        try {
            net.minecraft.world.level.Level lv = target.level();
            if (lv == null) {
                sb.append("4️⃣底层除名=跳过(维度为空)");
            } else {
                StoragePurger.purge(lv, target);
                sb.append("4️⃣底层除名=").append(gone(target) ? "✓" : "✗");
            }
        } catch (Throwable t) {
            sb.append("4️⃣底层除名=异常");
        }
        ActionLedger.record("修867 绝对优先权", target.getName().getString() + " ⇒ " + sb);
        return sb.toString();
    }

    private static boolean gone(Entity e) {
        try {
            return e == null || (e.isRemoved() && !BaneCore.stillInLevel(e));
        } catch (Throwable t) {
            return false;
        }
    }
}
