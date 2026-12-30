package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.TerminalBaneMod;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 【第32轮修141】"左键击中任何实体（含掉落物）"——**客户端补一条攻击路径**。
 * <p>
 * 根因（源码实锤）：{@code Entity.isPickable()} 默认 false、{@code ItemEntity} 等不 override——
 * 原版 {@code Minecraft.startAttack} 的前提是"准心选中了实体"（pickable）⇒ 掉落物**永远进不了攻击流程**，
 * 服务端的 {@code AttackEntityEvent} 也就收不到（修139 的事件因此从未触发）。
 * <p>
 * 做法：左键按下时（原版没选中实体的情况下）做一次**自定义拾取**（包含不可 pick 的实体），
 * 选中后手动发一次"攻击包"（{@code MultiPlayerGameMode.attack}）——
 * 服务端会走 {@code Player.attack → AttackEntityEvent}（Forge 钩子在 isAttackable 判定之外）→
 * 交给 {@code HitAnyEntityEvents} 清除 + 雷电。
 */
@Mod.EventBusSubscriber(modid = TerminalBaneMod.MODID, value = Dist.CLIENT)
public final class AnyEntityAttackClient {

    private AnyEntityAttackClient() {
    }
    // ------------------------------------------------------------------ 【第32轮修184】左键诊断（临时，定位“挖不了”用）
    private static long CLICK_DIAG_LAST;
    /** 【修1103】30 秒聚合窗口：窗口内按下次数（进汇总行），上限照旧 300ms 节流。 */
    private static long CLICK_DIAG_WINDOW;
    private static int CLICK_DIAG_COUNT;
    private static String CLICK_DIAG_RESULT;
    private static void clickDiag(InputEvent.InteractionKeyMappingTriggered event) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - CLICK_DIAG_LAST < 300L) {
                return;
            }
            CLICK_DIAG_LAST = now;
            Minecraft mc = Minecraft.getInstance();
            String hit = (mc == null || mc.hitResult == null) ? "null" : String.valueOf(mc.hitResult.getType());
            String held = "?";
            if (mc != null && mc.player != null) {
                ItemStack st = mc.player.getMainHandItem();
                held = st.isEmpty() ? "empty" : String.valueOf(st.getItem());
            }
            // 【修892】★空手打不中：先把"客户端有没有选中实体"钉死★
            //   hit=ENTITY ⇒ 原版会发包，问题在服务端；hit=MISS/BLOCK ⇒ 客户端根本没选中，
            //   那就是准心/碰撞箱/可见性问题，跟处决链无关。
            String tgt = "none";
            if (mc != null && mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult hr892
                    && hr892.getEntity() != null) {
                tgt = hr892.getEntity().getName().getString()
                        + "@" + String.format(java.util.Locale.ROOT, "%.2f", mc.player == null ? -1.0F
                        : mc.player.distanceTo(hr892.getEntity()));
            }
            // 【修1103】本局 662 条（占 8%）：按住左键连点时每 300ms 一行太吵。
            //   改成 30 秒聚合一条（带窗口计数与最后一次结果），结果变化时立即打。
            String result1103 = "attack=" + event.isAttack() + " hit=" + hit + " held=" + held + " 目标=" + tgt;
            CLICK_DIAG_COUNT++;
            if (now - CLICK_DIAG_WINDOW >= 30_000L) {
                com.terminalbane.TerminalBaneMod.LOGGER.info("[修892 左键诊断] 近30秒按下 {} 次｜本次 {}",
                        CLICK_DIAG_COUNT, result1103);
                CLICK_DIAG_WINDOW = now;
                CLICK_DIAG_COUNT = 0;
            } else if (!result1103.equals(CLICK_DIAG_RESULT)) {
                com.terminalbane.TerminalBaneMod.LOGGER.info("[修892 左键诊断] 结果变化：{}", result1103);
            }
            CLICK_DIAG_RESULT = result1103;
        } catch (Throwable ignored) {
        }
    }

    @SubscribeEvent
    public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
        try {
            clickDiag(event); // 【修892】重新开启：空手打不中要分清"客户端没选中"还是"服务端没收到"
            // 【第32轮修189/190】防踢：准心锁定“幽灵/刚被清除”实体 → 取消本次交互（攻击/右键/中键都不发包）
            try {
                Minecraft mcG = Minecraft.getInstance();
                if (mcG != null && mcG.hitResult instanceof net.minecraft.world.phys.EntityHitResult eG) {
                    net.minecraft.world.entity.Entity tG = eG.getEntity();
                    if (com.terminalbane.core.Suppressor.isClientGhostOnly(tG)
                            || com.terminalbane.core.BaneCore.isRecentlyPurged(tG)) {
                        event.setCanceled(true);
                        try {
                            // 【接手轮·为何这里**不用** KillService】本类是客户端预测/自卫路径
                            //   （移除的是客户端这份副本），KillService 明确拒绝客户端调用。
                            tG.setRemoved(net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                        } catch (Throwable ignored) {
                        }
                        return;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!event.isAttack()) {
                return;
            }
            if (!BaneConfig.leftClickKill || !BaneConfig.leftClickHitAny) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null || mc.gameMode == null) {
                return;
            }
            // 原版已选中实体（pickable）→ 交给原版（生物等），不干预。
            if (mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.ENTITY) {
                return;
            }
            ItemStack held = mc.player.getMainHandItem();
            if (held.isEmpty() || !held.is(TerminalBaneMod.BANE_SWORD.get())) {
                return;
            }
            Entity target = pickAnyEntity(mc);
            if (target == null || target == mc.player) {
                return;
            }
            // 发"攻击包"：服务端 → Player.attack →（Forge）AttackEntityEvent → 我们清除 + 雷电
            mc.gameMode.attack(mc.player, target);
            mc.player.swing(InteractionHand.MAIN_HAND); // 本机挥一下手（有反馈）
            event.setCanceled(true);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 自定义拾取：视线射线，含"不可 pick"与"超出原版准星距离"的实体；返回最近的一个。
     * 【20261225】剑的延伸攻击范围：客户端直接拉到 specialRange（默认 64）；服务端的
     * SwordInteractGate 接管 >6 格的攻击包，真正是否生效仍由服务端判定。
     */
    private static Entity pickAnyEntity(Minecraft mc) {
        try {
            double range = Math.max(2.7D, Math.min(64.0D, BaneConfig.specialRange));
            Vec3 eye = mc.player.getEyePosition(1.0F);
            Vec3 look = mc.player.getViewVector(1.0F);
            Vec3 end = eye.add(look.x * range, look.y * range, look.z * range);
            // 【接手轮 · 复核 P1】★方块遮挡★：原来只拿实体盒做 clip ⇒（a）能**隔墙**打实体；
            //   （b）瞄准方块时也会挑到墙后实体 ⇒ 命中后 `event.setCanceled(true)` ⇒ **原版挖矿被吞**。
            //   先把方块射线打出来，把 end 收到撞点（墙后的实体不再算命中）。
            try {
                net.minecraft.world.level.ClipContext ctx = new net.minecraft.world.level.ClipContext(
                        eye, end, net.minecraft.world.level.ClipContext.Block.COLLIDER,
                        net.minecraft.world.level.ClipContext.Fluid.NONE, mc.player);
                net.minecraft.world.phys.BlockHitResult bh = mc.level.clip(ctx);
                if (bh != null && bh.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
                    end = bh.getLocation();
                }
            } catch (Throwable ignored) {
                /* 允许：拿不到方块射线时退回旧行为（只看实体），不阻断攻击 */
            }
            Entity best = null;
            double bestD = range * range;
            for (Entity e : mc.level.getEntities(mc.player,
                    mc.player.getBoundingBox().inflate(range + 1.0D),
                    // 【20261225】远程左键：不再限制 isAlive()/isPickable()/原版 2.7 格拾取距离；
                    //   任何未 removed 的 LivingEntity/ArmorStand 只要在视线与 64 格内都会被选中。
                    //   真正的射程/准入由服务端 SwordInteractGate + onLeftClickEntity 再判。
                    x -> x != mc.player && !x.isRemoved()
                            // 【接手轮 · 2026-10-16 实机被踢定因】原版服务端对"攻击"分支里
                            //   非 LivingEntity 且非 ArmorStand 的目标**直接 disconnect**
                            //   （日志 `Player {} tried to attack an invalid entity`）。
                            //   【修1056】排除清单改成**正向白名单**：只对 LivingEntity / ArmorStand
                            //   发包（原版允许的两类）。旧清单只排除 ItemEntity/ExperienceOrb/
                            //   AbstractArrow 三类，mod 新增的不可选中实体（自定义投射物/掉落物
                            //   变体等）命中即被踢回主界面——排除法永远追不完，白名单才是闭环。
                            && (x instanceof net.minecraft.world.entity.LivingEntity
                                || x instanceof net.minecraft.world.entity.decoration.ArmorStand)
                            && !com.terminalbane.core.Suppressor.isClientGhostOnly(x)
                            && !com.terminalbane.core.BaneCore.isRecentlyPurged(x))) {
                try {
                    var clip = e.getBoundingBox().inflate(Math.max(0.3D, e.getPickRadius())).clip(eye, end);
                    if (clip.isPresent()) {
                        double d = eye.distanceToSqr(clip.get());
                        if (d < bestD) {
                            bestD = d;
                            best = e;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }
}