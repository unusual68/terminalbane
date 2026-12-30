package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修1125】**"看不见" = "选不中"**：把客户端不可见的实体从准星拾取与右键交互里摘出去。
 *
 * <p><b>实机问题（2026-12-07 20:10 局）</b>：
 * <pre>
 * 20:10:33 [客户端当场摘除] 幽灵名单 · Allay ⇒ 已摘掉本地副本
 * 20:10:36 [修1104 幽灵实锤] 服务端按 id=11 查交互目标 ⇒ 实体表查无此人
 * 20:10:37 [修1104 幽灵实锤] id=11 客户端也无此副本
 * </pre>
 * 悦灵被剑打死后，客户端副本已经 {@code setRemoved(DISCARDED)}、模型与血条都不画了，
 * 但玩家的右键<b>仍然对着那个位置发出了交互包</b>。原因是三件事各管一段、没有一处管"拾取"：
 * <ol>
 *   <li>{@code ModRenderFilter} / {@code EntityPurgeClient.modelHidden} 只管<b>画不画</b>（渲染层 cancel）；</li>
 *   <li>{@code HealthBarOverlay} 的 {@code isRemoved/modelHidden/PHANTOM} 三闸只管<b>血条</b>（HUD 层）；</li>
 *   <li>原版 {@code GameRenderer.pick} 的筛选只认 {@code isSpectator/isPickable}，
 *       而 {@code isPickable} 在 1.20.1 并不排除"我方判定为幽灵/已摘除"的副本
 *       ⇒ {@code mc.hitResult} 照样指向它 ⇒ {@code startUseItem} 照样发 {@code ServerboundInteractPacket}。</li>
 * </ol>
 *
 * <p>本类只做一件事：给出一个**统一、可解释**的"这个实体在客户端还存不存在"判据，
 * 供拾取闸（{@code PickInvisibleGuardMixin}）与交互闸（{@code InteractInvisibleGuardMixin}）共用。
 *
 * <p>判据按"证据强度"排序，任一命中即不可见：
 * <ol>
 *   <li>{@link Entity#isRemoved()} —— 已被移除（我方摘除、或服务端移除包已到）；</li>
 *   <li>{@link EntityPurgeClient#ghostHidden} —— 幽灵名命中 / 类型被压制（**不含**「模组生物渲染屏蔽」）；</li>
 *   <li>（20261227 起已移除）{@code ServerEntityRoster#known} —— 该名册对玩家新生成的实体存在误判，
 *       曾把真实体判成"服务端无此实体"并在 pickInvisibleGuard 下连渲染/拾取一起藏掉；改为 fail-open。</li>
 * </ol>
 *
 * <p><b>为什么第 2 条不用 {@link EntityPurgeClient#modelHidden}</b>：{@code hideModMobRender}
 * 的产品语义是"画面里不画、但还能盲打"（v46 用户明确要求）。若把它也算进"不可选中"，
 * 一开「屏蔽所有模组生物渲染」所有模组生物就都打不到了，等于废掉 v46。
 * 这里只认"幽灵 / 类型压制"这类<b>真的不该存在</b>的目标。
 *
 * <p><b>玩家永久豁免</b>（含假玩家/第三方玩家子类）：PVP 目标绝不能被这三条判据误吞，
 * 否则会把"能打对手"变成"准星跳过对手"，属于比原问题更严重的回归。
 *
 * <p><b>失败方向</b>：任何判据抛异常 ⇒ 一律按"可见"放行。宁可偶尔多选中一个幽灵，
 * 也不能因为判据自身出错把准星整体搞坏。
 */
public final class ClientPickGuard {

    private ClientPickGuard() {
    }

    /** 准星拾取被摘掉的累计次数（自检读）。 */
    public static final AtomicLong PICK_DROPPED = new AtomicLong();

    /** 右键/左键交互被拦下的累计次数（自检读）。 */
    public static final AtomicLong INTERACT_BLOCKED = new AtomicLong();

    /**
     * true = 这个实体在客户端"不可见/不该被选中"。
     *
     * <p>开关关掉时**恒 false**（零行为变化，退回 v52）。
     */
    public static boolean invisible(Entity e) {
        try {
            if (!BaneConfig.pickInvisibleGuard) {
                return false;
            }
            if (e == null) {
                return true;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                if (e == mc.player || e == mc.getCameraEntity()) {
                    return false;
                }
            }
            // 玩家豁免：真人 / 假玩家 / 第三方玩家子类一律不参与"不可见"判定。
            if (e instanceof Player) {
                return false;
            }
            return reasonOf(e) != null;
        } catch (Throwable ignored) {
            /* 允许：判据异常按可见放行——本闸只做减法，绝不能让准星因为自己出错而失效 */
            return false;
        }
    }

    /**
     * 不可见的原因；{@code null} = 可见/可选中。
     *
     * <p>返回值直接进日志，所以用短句（"已摘除"/"模型已隐藏"/"服务端无此实体"）。
     */
    public static String reasonOf(Entity e) {
        if (e == null) {
            return "空实体";
        }
        try {
            if (e.isRemoved()) {
                return "已摘除";
            }
        } catch (Throwable ignored) {
            /* 允许：读不到移除态 ⇒ 继续看下一条 */
        }
        try {
            // 【修1125】用 ghostHidden（幽灵名/类型压制），**不是** modelHidden：
            //   后者含「屏蔽所有模组生物渲染」，而 v46 明确要求那个开关下"不画但还能盲打"。
            if (EntityPurgeClient.ghostHidden(e)) {
                return "幽灵/类型压制";
            }
        } catch (Throwable ignored) {
            /* 允许：判据异常 ⇒ 继续看下一条 */
        }
        // 【20261227 热修】不再用 ServerEntityRoster.known 作为"不可见/不可选中"的硬判据：
        //   实机（15:12/15:16 局）该名册对玩家用生蛋新生成的实体返回"未知"，
        //   一旦用户打开 pickInvisibleGuard，会连渲染 + 拾取/交互一起被取消，
        //   表现为"刚生成的实体完全看不见、打不到"。名册只是纯客户端幽灵的启发式，误判代价是
        //   把真实体彻底藏掉；改为 fail-open（只保留已摘除/幽灵/类型压制/状态隐藏这些硬判据）。
        return null;
    }

    /** 准星闸记一笔（同一类实体 10 秒内只打一条，防每帧刷屏）。 */
    public static void notePick(Entity e, String why) {
        PICK_DROPPED.incrementAndGet();
        GuardEvents.reportThrottled("pickInvisible:" + keyOf(e),
                "[修1125 拾取同步] 准星目标不可见 ⇒ 已从拾取中排除：" + nameOf(e)
                        + "｜原因=" + why + "｜累计=" + PICK_DROPPED.get());
    }

    /** 交互闸记一笔（带路径：interact / interactAt / attack）。 */
    public static void noteInteract(Entity e, String why, String path) {
        INTERACT_BLOCKED.incrementAndGet();
        GuardEvents.reportThrottled("interactInvisible:" + keyOf(e),
                "[修1125 拾取同步] 已拦下对不可见目标的 " + path + " 交互：" + nameOf(e)
                        + "｜原因=" + why + "｜累计=" + INTERACT_BLOCKED.get()
                        + "（不向服务端发 ServerboundInteractPacket）");
    }

    /** 自检行（面板/体检读）。 */
    public static String line() {
        return "拾取排除 " + PICK_DROPPED.get() + "｜交互拦下 " + INTERACT_BLOCKED.get()
                + "｜开关=" + (BaneConfig.pickInvisibleGuard ? "开" : "关");
    }

    private static String keyOf(Entity e) {
        if (e == null) {
            return "-";
        }
        try {
            return e.getClass().getName();
        } catch (Throwable ignored) {
            return "-";
        }
    }

    private static String nameOf(Entity e) {
        if (e == null) {
            return "-";
        }
        try {
            return e.getName().getString() + "（id=" + e.getId() + "，"
                    + e.getClass().getSimpleName() + "）";
        } catch (Throwable ignored) {
            return "-";
        }
    }
}
