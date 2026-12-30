package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EZ · 修616】<b>傀儡锚定</b>——「剑御傀儡被别的模组的剑/手段传送走」的两道闸。
 *
 * <p>现象（用户确认）：傀儡不是被清掉、也不是渲染被抹，而是**被抓着挪到别处去了**（用户能自己传送回来）。
 * 说明对手走的是**位置写入链**（{@code teleportTo/setPos/absMoveTo}），而不是移除链。
 *
 * <p>两道闸（互补，任一拦到都算数）：
 * <ol>
 *   <li><b>写入闸（精确）</b>：{@code mixin/SetPosTraceMixin} 已经在 {@code m_6034_(setPos)} /
 *       {@code m_20343_(setPosRaw)} / {@code m_20248_(absMoveTo)} / {@code m_19890_(absMoveTo+角度)}
 *       上挂了钩子 ⇒ 现在多问一句 {@link #blocked}：目标是**我方傀儡**、且**栈里有第三方帧**
 *       （{@link CallerGuard#isInternalCaller} 判为外部）⇒ **cancel 这次位置写入**。
 *       原版 / Forge / 命令（含玩家自己 {@code /tp} 把傀儡放回来）都在框架白名单里 ⇒ **照常放行**。</li>
 *   <li><b>锚点回传（兜底）</b>：万一对手走的是我们没挂钩的通道（直接写字段 / 区块级搬运）⇒
 *       {@link #anchorTick} 每 tick 看一次：对**同一个 UUID**，位移 &gt; {@code SNAP_BACK} 格
 *       ⇒ 直接 {@code moveTo} 拉回锚点（此调用栈里有我方帧 ⇒ 不会被写入闸误拦）。</li>
 * </ol>
 *
 * <p>开关：{@code puppetAnchor}（默认开；关掉 = 两道闸都停）。自证：{@code 傀儡锚=挡N/回M}。
 */
public final class CompanionAnchor {

    /** 写入闸拦截次数。 */
    public static final AtomicLong BLOCKED = new AtomicLong();
    /** 锚点回传次数。 */
    public static final AtomicLong RETURNED = new AtomicLong();

    /** 位移超过这么多格 = 被瞬移 ⇒ 回传（平方比较）。 */
    private static final double SNAP_BACK = 24.0D;
    /** 位移小于这么多格 = 正常小挪 ⇒ 允许并刷新锚点。 */
    private static final double DRIFT_OK = 8.0D;
    /** 锚点表上限（防泄漏）。 */
    private static final int MAX_ANCHORS = 64;

    /** UUID → {x,y,z}。 */
    private static final Map<UUID, double[]> ANCHORS = new ConcurrentHashMap<UUID, double[]>();
    /** [616-H2] UUID -> first-seen ms (first 2s = placement grace window). */
    private static final com.terminalbane.core.CanonicalMap<Long> FIRST_SEEN = new com.terminalbane.core.CanonicalMap<Long>();
    /** [616-H2] UUID -> stable tick counter (needs >=40 to count as "settled"). */
    private static final Map<UUID, int[]> STABLE = new ConcurrentHashMap<UUID, int[]>();
    /** [616-H2] placement grace window (ms). */
    private static final long GRACE_MS = 2000L;
    /** [616-H2] stable ticks required before a jump may be called a teleport. */
    private static final int SETTLED_TICKS = 40;

    private CompanionAnchor() {
    }

    /** 是不是我方傀儡。 */
    public static boolean isPuppet(Object o) {
        try {
            // 【接手轮 · 复核 P1-4】前缀信任封口：判成"傀儡"会白拿免移除/免死/外抛豁免
            //   ⇒ 必须是**真自己人**（名字在包下 + 来源 jar 是我们自己那段）。
            if (!(o instanceof Entity)) {
                return false;
            }
            String n = o.getClass().getName();
            // 【修696b】归零兽也享受“写入闸 + 锚点回传”（防第三方把它传走/丢虚空）。
            return (n.startsWith("com.terminalbane.entity.SwordWarden")
                    || n.startsWith("com.terminalbane.entity.AnnihilationBeast"))
                    && com.terminalbane.core.ClassOrigin.isSelfClass(o.getClass());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 写入闸是否已启用。 */
    public static boolean enabled() {
        try {
            return BaneConfig.puppetAnchor;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【写入闸】这次位置写入要不要拦？
     *
     * @return true ⇒ 调用方应 {@code ci.cancel()}（拦住这次 setPos/absMoveTo）
     */
    public static boolean blocked(Object o, double x, double y, double z, String what) {
        try {
            if (!enabled()) {
                return false;
            }
            // 【修703】我方修复动作（RawEntity.forcePos / 再入世界）不得被自己的写入闸 cancel：
            //   22:50:52 局实证 “moveTo(good) 之后 getX() 还是 NaN”，且 CompanionAnchor 的日志键
            //   被同秒的另一条占住 ⇒ 拦了也不留痕。修复动作必须用 Reentry 明确标出来。
            if (com.terminalbane.core.Reentry.inside()) {
                return false;
            }
            // 【修626-AD · 2026-10-11】**玩家传送闸**（实机反馈：篡改型Boss的死亡掉落物会把我传送走）。
            //   旧逻辑开头就是 `!isPuppet(o) ⇒ false` ⇒ **只保我方傀儡，玩家完全没保护**。
            //   这里补上玩家分支，判据用"调用栈里有没有第三方帧"（SpillGate.外部模组Caller）：
            //   原版 / Forge / 我方 / 命令（/tp、传送门、末影珍珠、重生、进世界）**一律放行**，
            //   只有"第三方 mod 的代码在移动你"才拦 —— 玩家自己与正常游戏机制不受影响。
            boolean targetSane = PoseSanity.sane(x, y, z);
            if (BaneConfig.playerTpGate && o instanceof net.minecraft.world.entity.player.Player) {
                return playerBlocked((net.minecraft.world.entity.Entity) o, x, y, z, what, targetSane);
            }
            if (!isPuppet(o)) {
                return false;
            }
            Entity e = (Entity) o;
            // 【修734】写到地图外的坐标（-999999/NaN/超界）没有“落位宽限”可言：
            //   2026-11-17 03:07 局的第一次瞬移正是被 2 秒宽限/未落稳放行的，随后实体落到世界外
            //   ⇒ canPositionTick=false ⇒ 它自己的 tick 永远不再跑，锚点回传也一起停摆。
            if (!targetSane) {
                if (CallerGuard.isInternalCaller("com.terminalbane.core.CompanionAnchor")) {
                    return false;   // 我方修复/命令/原版照常放行
                }
                long nBad = BLOCKED.incrementAndGet();
                GuardEvents.reportThrottled("puppetAnchor734",
                        "【修734 傀儡锚定】拦下第三方把我方实体写到地图外（" + what + " → "
                                + PoseSanity.fmt(x, y, z) + "，判据=" + PoseSanity.why(x, y, z)
                                + "）⇒ 不做落位宽限｜累计 " + nBad + " 次");
                return true;
            }
            double dx = x - e.getX();
            double dy = y - e.getY();
            double dz = z - e.getZ();
            if (dx * dx + dy * dy + dz * dz < DRIFT_OK * DRIFT_OK) {
                return false; // 小挪（正常跟随/校正）不拦
            }
            // [616-H1/H2] 实机教训（2026-10-03 16:11:04）：放傀儡时栈里有 mio.Wrapper（启动器 Hook），
            //   实体从"未落位"跳到目标位 ⇒ 旧逻辑误判成第三方瞬移并把落位拦了。
            //   现在两道保险：①首次见到后 2 秒内不拦；②尚未落稳（连续小位移 <40 tick）不拦。
            long nowMs = TrustedClock.monoMillis();
            Long fs = FIRST_SEEN.get(e.getUUID());
            if (fs == null) {
                FIRST_SEEN.put(e.getUUID(), Long.valueOf(nowMs));
                return false;
            }
            if (nowMs - fs.longValue() < GRACE_MS) {
                return false;
            }
            int[] st = STABLE.get(e.getUUID());
            if (st == null || st[0] < SETTLED_TICKS) {
                return false;
            }
            // 栈里若有第三方帧 ⇒ 外部调用者 ⇒ 拦；我方/原版/Forge/命令 一律放行（玩家仍可 /tp 放回来）
            if (CallerGuard.isInternalCaller("com.terminalbane.core.CompanionAnchor")) {
                return false;
            }
            long n = BLOCKED.incrementAndGet();
            GuardEvents.reportThrottled("puppetAnchor610",
                    "【修616 傀儡锚定】已拦下第三方对剑御傀儡的位置写入（" + what + " → "
                            + fmt(x) + "," + fmt(y) + "," + fmt(z) + "）｜累计 " + n + " 次");
            return true;
        } catch (Throwable t) {
            return false; // 判定失败放行（宁漏勿误伤）
        }
    }

    /** 玩家传送闸的拦下次数（自证/体检页）。 */
    /** 【修626-AU · 3】进世界宽限是否已用过（只生效一次）。 */
    private static volatile boolean JOIN_GRACE_USED = false;

    public static final java.util.concurrent.atomic.AtomicLong PLAYER_BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【修626-AD】玩家传送闸：只有"**第三方代码**在写你的位置"才拦。 */
    private static boolean playerBlocked(net.minecraft.world.entity.Entity e, double x, double y, double z,
                                         String what, boolean targetSane) {
        try {
            double dx = x - e.getX();
            double dy = y - e.getY();
            double dz = z - e.getZ();
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 < DRIFT_OK * DRIFT_OK) {
                return false;                       // 正常小挪（走路/跟随校正）不拦
            }
            // 【修734】地图外坐标（-999999/NaN/超界）不走落位宽限：玩家/假玩家一旦被写出去，
            //   同样会掉出 canPositionTick 而停止 tick（与归零兽同一个死法）。
            if (!targetSane) {
                String callerBad = com.terminalbane.core.SpillGate.thirdPartyCaller();
                if (callerBad == null) {
                    return false;                   // 原版/Forge/我方/命令
                }
                long nb = PLAYER_BLOCKED.incrementAndGet();
                try {
                    ActionLedger.record("playerTp", "拦下第三方地图外传送｜调用者=" + callerBad + "｜" + what
                            + " → " + PoseSanity.fmt(x, y, z) + "｜第 " + nb + " 次");
                } catch (Throwable ignored) {
                    /* 允许：台账失败不影响拦截 */
                }
                GuardEvents.reportThrottled("playerTpGate734",
                        "【修734 玩家传送闸】第三方 " + callerBad + " 想把玩家/假玩家写到地图外 "
                                + PoseSanity.fmt(x, y, z) + "（" + what + "，判据=" + PoseSanity.why(x, y, z)
                                + "）⇒ 已拦下（不做落位宽限）");
                return true;
            }
            // 【修626-AU · 3】进世界宽限**只在本次会话生效一次**（原来每次都放行 40 tick ⇒ 对手可反复利用）
            if (e.tickCount < 40 && !JOIN_GRACE_USED) {
                return false;
            }
            if (e.tickCount >= 40) {
                JOIN_GRACE_USED = true;
            }
            String caller = com.terminalbane.core.SpillGate.thirdPartyCaller();
            if (caller == null) {
                return false;                       // 没有第三方帧 ⇒ 原版/Forge/我方/命令 ⇒ 放行
            }
            long n = PLAYER_BLOCKED.incrementAndGet();
            try {
                ActionLedger.record("playerTp", "拦下第三方传送｜调用者=" + caller + "｜" + what
                        + " → " + fmt(x) + "," + fmt(y) + "," + fmt(z) + "｜第 " + n + " 次");
            } catch (Throwable ignored) {
            }
            GuardEvents.reportThrottled("playerTpGate",
                    "【修626-AD 玩家传送闸】第三方 " + caller + " 想把你传送到 " + fmt(x) + "," + fmt(y) + "," + fmt(z)
                            + "（" + what + "）⇒ 已拦下（你自己 /tp、传送门、珍珠、重生不受影响）");
            return true;
        } catch (Throwable t) {
            return false;                            // 判定失败放行（宁漏勿误伤）
        }
    }

    /**
     * 【锚点回传】每 tick 调一次（由 {@code SwordWarden.tick()} 在最前面调）。
     * <p>不拦正常小挪（顺带刷新锚点）；位移 &gt;24 格 ⇒ 判定被瞬移 ⇒ 拉回并计数。
     */
    public static void anchorTick(Object o) {
        try {
            if (!enabled() || !isPuppet(o)) {
                return;
            }
            Entity e = (Entity) o;
            UUID id = e.getUUID();
            if (id == null) {
                return;
            }
            if (ANCHORS.size() > MAX_ANCHORS) {
                ANCHORS.clear(); // 极简清理（傀儡数量恒定很少，清空代价可忽略）
            }
                        if (FIRST_SEEN.get(id) == null) {
                FIRST_SEEN.put(id, Long.valueOf(TrustedClock.monoMillis()));
            }
double[] a = ANCHORS.get(id);
            double ex = e.getX();
            double ey = e.getY();
            double ez = e.getZ();
            // 【修734】当前位置已经不可用（地图外/NaN/-999 哨兵）：锚点还在就直接拉回，
            //   不等“落稳 40 tick / 24 格”的常规判据 —— 否则实体落在地图外后
            //   canPositionTick=false，它自己的 tick 不再执行，这里永远没机会跑。
            if (!PoseSanity.sane(ex, ey, ez)) {
                if (a != null && PoseSanity.sane(a[0], a[1], a[2])) {
                    boolean ok = RawEntity.forcePos(e, a[0], a[1], a[2]);
                    long nb = RETURNED.incrementAndGet();
                    GuardEvents.reportThrottled("puppetAnchor734b",
                            "【修734 傀儡锚定】我方实体坐标被写到地图外（" + PoseSanity.fmt(ex, ey, ez)
                                    + "，判据=" + PoseSanity.why(ex, ey, ez) + "）⇒ "
                                    + (ok ? "已按锚点拉回 " : "拉回失败，仍为 ") + PoseSanity.fmt(a[0], a[1], a[2])
                                    + "｜累计 " + nb + " 次");
                }
                return;
            }
            if (a == null || !PoseSanity.sane(a[0], a[1], a[2])) {
                // 锚点本身是坏的（历史遗留）：绝不能把坏坐标当锚，改用当前可用坐标重建。
                ANCHORS.put(id, new double[]{ex, ey, ez});
                return;
            }
            double dx = e.getX() - a[0];
            double dy = e.getY() - a[1];
            double dz = e.getZ() - a[2];
            double d2 = dx * dx + dy * dy + dz * dz;
            int[] st = STABLE.computeIfAbsent(id, k -> new int[]{0});
            if (d2 <= DRIFT_OK * DRIFT_OK) {
                a[0] = e.getX();
                a[1] = e.getY();
                a[2] = e.getZ();
                if (st[0] < 1000) {
                    st[0]++;
                }
                return;
            }
            if (st[0] >= SETTLED_TICKS && d2 > SNAP_BACK * SNAP_BACK) {
                // 已落稳过、又被大位移 ⇒ 判为被瞬移 ⇒ 拉回锚点
                e.moveTo(a[0], a[1], a[2], e.getYRot(), e.getXRot());
                st[0] = 0;
                long n = RETURNED.incrementAndGet();
                GuardEvents.reportThrottled("puppetAnchor611",
                        "【修616 傀儡锚定】剑御傀儡被挪离锚点 " + (int) Math.sqrt(d2)
                                + " 格 ⇒ 已回传原位｜累计 " + n + " 次");
                return;
            }
            // 尚未落稳 / 中等位移 ⇒ 视为合法重定位：刷新锚点、稳定计数归零
            a[0] = e.getX();
            a[1] = e.getY();
            a[2] = e.getZ();
            st[0] = 0;
        } catch (Throwable t) {
            SilentWatch.note("CompanionAnchor.anchorTick", t);
        }
    }

    /** 忘记某个傀儡（重建后换 UUID；防锚点表涨）。 */
    public static void forget(UUID id) {
        try {
            if (id != null) {
                ANCHORS.remove(id);
                FIRST_SEEN.remove(id);
                STABLE.remove(id);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String fmt(double v) {
        try {
            return String.valueOf(Math.round(v));
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return ("玩家传送闸=拦" + PLAYER_BLOCKED.get() + "｜" + "傀儡锚=挡" + BLOCKED.get() + "/回" + RETURNED.get());
    }
}