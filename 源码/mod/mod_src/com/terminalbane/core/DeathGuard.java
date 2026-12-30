package com.terminalbane.core;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修906 · 补1】★直杀/写死面守卫★
 *
 * <p>能杀死持剑玩家的东西不经过 {@code hurt}：{@code Entity.remove/discard/setRemoved/kill}、
 * {@code LivingEntity.setHealth(0)}、直杀 API（对手模组 {@code 外部收尾/killPlayer} 那类）。
 * 原来这些面**完全敞着**（我们只有探测 {@link DirectKillProbe}，挡不住）。
 *
 * <p>本类给出三个判据，由两个 Mixin 调用：
 * <ul>
 *   <li>{@link #isProtectedPlayer}：护体中的真人（持剑/剑契/宽限/攻防加护任一生效）；</li>
 *   <li>{@link #shouldBlockRemoval}：外部来源要把护体玩家移除 ⇒ 拒绝；</li>
 *   <li>{@link #shouldBlockHealthWrite}：外部来源要把护体玩家血量写低 ⇒ 拒绝并回填。</li>
 * </ul>
 * 内部调用（我方解封/清理）与"用户正在移除假人"永远放行，避免自己打自己。
 */
public final class DeathGuard {

    private static final java.util.concurrent.atomic.AtomicLong REMOVE_BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1115】抓栈/台账采样节流（热路径每秒数百次拦截时不重复取证）。 */
    private static final java.util.concurrent.atomic.AtomicLong LAST_TRACE_MS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong TRACE_SAMPLES =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong KILL_BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong HP_BLOCKED =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修976】判据异常次数（连续 ≥5 次 ⇒ 触发一次自检修复，并在"现场"里红字显示）。 */
    private static final java.util.concurrent.atomic.AtomicLong FAIL_CLOSED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile long lastFailMs = 0L;
    /** 被拦下后要回填的血量（uuid → 值）。 */
    private static final java.util.Map<java.util.UUID, Float> RESTORE =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Float>();

    private DeathGuard() {
    }

    /** 护体中的真人：任一层护体生效即算（不含裸靶与假人）。 */
    public static boolean isProtectedPlayer(Entity e) {
        try {
            if (!(e instanceof ServerPlayer sp)) {
                return false;
            }
            // 【修959】同 tick 换类：先还原再判；换类后 1.5s 内按保护处理（fail-closed）。
            PlayerAnchor.restoreClassIfNeeded(sp);
            // 【修966】先认"自家假人/裸靶"再判换类窗口：反过来的话，我方对裸靶做降级换类
            //   ⇒ 立刻进 1.5s 窗口 ⇒ isProtectedPlayer=true ⇒ 我方自己的写血/移除全被当"外部"拦掉。
            if (com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp)
                    || FakeHolderSpawner.isOurs(sp)) {
                return false;      // 假人自己走自己的链
            }
            if (ClassSwapGuard.inSwapWindow(sp)) {
                return true;
            }
            if (!DefenseSeal.enabled()) {
                return false;
            }
            return BaneGuard.protectedNow(sp)
                    || com.terminalbane.core.HolderWard.deathActive(sp)
                    || com.terminalbane.core.HolderWard.noRemoveActive(sp)
                    || com.terminalbane.core.HolderWard.readActive(sp);
        } catch (Throwable t) {
            // 【修959】fail-closed：判据异常时按“受保护”处理，绝不因为异常把护体放行。
            SilentWatch.note("DeathGuard.isProtectedPlayer", t);
            noteFailClosed("isProtected", t);
            GuardEvents.reportThrottled("dgFailClosed:isProtected", "[修959 死亡闸] 判据异常 ⇒ 保守按受保护处理：" + t);
            return true;
        }
    }

    /** 外部来源要移除护体玩家 ⇒ true（调用方 cancel）。 */
    public static boolean shouldBlockRemoval(Entity e, String where) {
        try {
            // 【修959】移除入口先做同 tick 换类还原/窗口判定；不能等每 tick 的 PlayerAnchor。
            if (e instanceof ServerPlayer sp959) {
                PlayerAnchor.restoreClassIfNeeded(sp959);
                if (!com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp959)
                        && !FakeHolderSpawner.isOurs(sp959)
                        && ClassSwapGuard.inSwapWindow(sp959)) {
                    noteRemovalBlocked(e, where + "/classSwap");
                    return true;
                }
            }
            if (!(e instanceof Player) || !isProtectedPlayer(e)) {
                return false;
            }
            if (FakeHolderSpawner.removing()) {
                return false;      // 我方清理流程
            }
            if (CallerGuard.isInternalCaller("com.terminalbane.core.DeathGuard")) {
                return false;      // 我方自身（抢救/摘除）
            }
            return true;
        } catch (Throwable t) {
            // 【修959】fail-closed：异常时拒绝外部移除；内部清理由 CallerGuard 在异常前放行。
            SilentWatch.note("DeathGuard.shouldBlockRemoval", t);
            noteFailClosed("removal", t);
            GuardEvents.reportThrottled("dgFailClosed:removal", "[修959 移除闸] 判据异常 ⇒ 保守拒绝移除：" + t);
            return true;
        }
    }

    /** 移除被拦下后的记账（含调用方栈）。
     *  <p>【修1115 · 2026-12-07】热路径节流：13:57 局对手的 {@code sile} 在
     *  {@code onInventoryTick} 里每 tick 调 {@code remove/setHealth}，实测 10 秒内
     *  {@code 移除 2372 次}（约 237 次/秒）。原实现**每次**都抓 12 帧栈 + 拼字符串 +
     *  写台账（每行约 300B）⇒ 台账 71KB/s、每秒 9 次落盘、帧时间 509ms。
     *  现在：前 3 次必采样，之后 2 秒最多一次；计数照常累加（自检行的"移除 N"不变）。 */
    public static void noteRemovalBlocked(Entity e, String where) {
        try {
            long n = REMOVE_BLOCKED.incrementAndGet();
            long now = System.currentTimeMillis();
            long last = LAST_TRACE_MS.get();
            if (n > 3L && now - last < 2000L) {
                return;   // 只计数：热路径不再抓栈、不再写台账
            }
            LAST_TRACE_MS.set(now);
            TRACE_SAMPLES.incrementAndGet();
            StringBuilder sb = new StringBuilder();
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (int i = 1; i < st.length && i < 12; i++) {
                sb.append(" ← ").append(st[i].getClassName()).append('.').append(st[i].getMethodName());
            }
            GuardEvents.reportThrottled("dgRem:" + e.getUUID(),
                    "[修906 移除闸] 外部移除护体玩家被拒｜闸=" + where + "｜栈：" + sb);
            ActionLedger.cause("修906 移除闸", where, safeName(e) + sb);
        } catch (Throwable t) {
            SilentWatch.note("DeathGuard.noteRemovalBlocked", t);
        }
    }

    /** 外部来源要把护体玩家的血写低 ⇒ true（调用方 cancel）。 */
    public static boolean shouldBlockHealthWrite(Entity e, float newValue) {
        try {
            if (e instanceof ServerPlayer sp959) {
                // 【修1109】先认“自家假人/裸靶”，再谈换类与还原：
                //   假玩家的 getInventory()/getGameProfile() 可能是 null（OwnedFakePlayer 未走完整登录栈），
                //   旧顺序先调 PlayerAnchor.restoreClassIfNeeded / sp959.getHealth() ⇒ 12-05 局在假人上
                //   连炸 4 个 NPE（DeathGuard.shouldBlockHealthWrite / noteHealthBlocked），
                //   写血闸被 fail-closed 拖成“全拒”。假人走自己的链，不在这里判。
                if (!com.terminalbane.core.OwnedFakePlayer.isOwnInstance(sp959)
                        && !FakeHolderSpawner.isOurs(sp959)) {
                    PlayerAnchor.restoreClassIfNeeded(sp959);
                    // 【修1245】这里的 getHealth() 原来在 try 外：retransform 后 外部模组 的
                    //   modifyGetHealth 注入读 SynchedEntityData 撞 DataItem=null 抛 NPE，
                    //   每次写血判据都构造异常（135次/秒 ⇒ 掉帧），断线清理路径未被吞 ⇒ 崩游戏。
                    //   改读原生同步槽 rawHealth（绕过所有 getHealth 覆写/Mixin）；读不到就按
                    //   "无法判断"放行（这里只是换类窗口的辅助判据，下方 159 行主判据仍会兜底）。
                    float swapCur = FakeHolderDataGuard.rawHealth(sp959);
                    if (ClassSwapGuard.inSwapWindow(sp959) && Float.isFinite(swapCur)
                            && newValue < swapCur - 0.01F) {
                        noteHealthBlocked(e, newValue);
                        return true;
                    }
                }
            }
            if (!(e instanceof ServerPlayer) || !isProtectedPlayer(e)) {
                return false;
            }
            if (FakeHolderSpawner.removing()) {
                return false;
            }
            if (CallerGuard.isInternalCaller("com.terminalbane.core.DeathGuard")) {
                return false;
            }
            float cur;
            try {
                // 【2026-12-16】与 DefensePolicy 同口径：优先读真同步槽 raw（getHealth 可被覆盖/篡改，
                //   旧实现读虚拟 getHealth：被覆写成 0 时会放行把真血 20 写成 10）。
                cur = FakeHolderDataGuard.rawHealth((net.minecraft.world.entity.LivingEntity) e);
                if (!Float.isFinite(cur)) {
                    cur = ((net.minecraft.world.entity.LivingEntity) e).getHealth();
                }
            } catch (Throwable t) {
                SilentWatch.note("DeathGuard.cur", t);
                cur = FakeHolderDataGuard.rawHealth((net.minecraft.world.entity.LivingEntity) e);
                if (!Float.isFinite(cur)) {
                    return true;
                }
            }
            if (newValue >= cur - 0.01F) {
                return false;      // 加血/持平放行
            }
            RESTORE.put(e.getUUID(), Float.valueOf(cur));
            HP_BLOCKED.incrementAndGet();
            return true;
        } catch (Throwable t) {
            // 【修959】fail-closed
            SilentWatch.note("DeathGuard.shouldBlockHealthWrite", t);
            noteFailClosed("health", t);
            GuardEvents.reportThrottled("dgFailClosed:health", "[修959 写血闸] 判据异常 ⇒ 保守拒绝写低：" + t);
            return true;
        }
    }

    /** 【修1109】安全取名：假玩家的 GameProfile 可能为 null（getName() 会炸），日志不能因此丢。 */
    private static String safeName(Entity e) {
        try {
            String n = e.getName().getString();
            if (n != null && !n.isEmpty()) {
                return n;
            }
        } catch (Throwable ignored) {
            /* 允许：落到类名+实体 id */
        }
        try {
            return e.getClass().getSimpleName() + "#" + e.getId();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    /** 【2026-12-16】写血被拒的台账节流（每 UUID 最多 1 秒一条）：对手每 tick 多次写血时
     *  旧实现每次都 ActionLedger.cause ⇒ 实测 300+ 条/秒（toString/EventStream/锁竞争），是掉帧源之一。 */
    private static final java.util.Map<java.util.UUID, Long> NOTE_HP_AT =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Long>();

    public static void noteHealthBlocked(Entity e, float newValue) {
        try {
            GuardEvents.reportThrottled("dgHp:" + e.getUUID(),
                    "[修906 写血闸] 外部把护体玩家血量写成 " + newValue + " 被拒（已回填）");
            // 【2026-12-16】台账节流：10 秒窗口内同一 UUID 只写 1 条（计数仍由 HP_BLOCKED 统计）
            long now = TrustedClock.monoMillis();
            java.util.UUID id = e.getUUID();
            Long prev = NOTE_HP_AT.get(id);
            if (prev == null || now - prev.longValue() >= 10_000L) {
                if (NOTE_HP_AT.size() > 512) {
                    NOTE_HP_AT.clear();
                }
                NOTE_HP_AT.put(id, Long.valueOf(now));
                ActionLedger.cause("修906 写血闸", "setHealth", safeName(e) + " → " + newValue);
            }
        } catch (Throwable t) {
            SilentWatch.note("DeathGuard.noteHealthBlocked", t);
        }
    }

    /** 每 tick 由 PlayerAnchor 调：把被拦下的血量回填（防对手下一 tick 再写）。 */
    public static void tickRestore(ServerPlayer sp) {
        try {
            Float v = RESTORE.remove(sp.getUUID());
            if (v != null) {
                float cur = FakeHolderDataGuard.rawHealth(sp);
                if (!Float.isFinite(cur)) {
                    cur = sp.getHealth();
                }
                if (cur < v - 0.01F) {
                    // 【修1298】同 PlayerFieldWatch：setHealth 会被我方数据写闸拦，改走 writeRaw
                    FakeHolderDataGuard.writeRaw(sp, v.floatValue());
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("DeathGuard.tickRestore", t);
        }
    }

    /**
     * 【修976】fail-closed 记账 + 自检恢复。
     *
     * <p>原来判据一抛异常就永久按"受保护"处理，**没有任何恢复路径** ——
     * 实机见过"异常一次、接下来一整天都在静默失效"。现在：连续/累计 5 次后做一次轻量自检
     * （清掉可能崩掉的缓存引用），并把状态暴露给"现场"按钮。
     */
    private static void noteFailClosed(String where, Throwable t) {
        try {
            FAIL_CLOSED.incrementAndGet();
            lastFailMs = TrustedClock.monoMillis();
            long n = FAIL_CLOSED.get();
            if (n % 5L == 0L) {
                // 【修1055】自检不再清 RESTORE：那是"被拦写血的待回填血量"，不是判据缓存——
                //   清掉后 tickRestore 永远消费不到，玩家血量停在低值（回填永久丢失）。
                //   fail-closed 的降级语义只作用于闸判定本身，与回填数据无关。
                GuardEvents.reportThrottled("dgSelfCheck:" + n,
                        "[修976 死亡闸自检] 判据已累计异常 " + n + " 次（最近 " + where
                                + "）⇒ 已重新判定（回填队列保留）；若持续出现请按 class="
                                + (t == null ? "?" : t.getClass().getSimpleName()) + " 查异常源");
            }
        } catch (Throwable ignored) {
            /* 允许：记账失败不影响判定 */
        }
    }

    /** 当前是否处于"判据异常 ⇒ 保守按受保护"的状态（现场按钮用）。 */
    public static String failClosedLine() {
        try {
            long n = FAIL_CLOSED.get();
            if (n == 0L) {
                return "fail-closed=0（正常）";
            }
            long age = TrustedClock.monoMillis() - lastFailMs;
            return "fail-closed=" + n + " 次（最近 " + (age / 1000L) + "s 前）";
        } catch (Throwable t) {
            return "fail-closed=?";
        }
    }

    public static String line() {
        return "直杀闸=移除" + REMOVE_BLOCKED.get() + "/kill" + KILL_BLOCKED.get()
                + "/写血" + HP_BLOCKED.get();
    }
}
