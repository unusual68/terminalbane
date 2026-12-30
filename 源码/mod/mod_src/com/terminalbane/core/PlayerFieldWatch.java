package com.terminalbane.core;

import java.lang.reflect.Field;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;

/**
 * 【修933】**护体玩家字段级写监控**（补 DeathGuard 的方法闸缺口）。
 *
 * <p>攻击侧我们知道：`Unsafe.objectFieldOffset + putX` 可以**绕过 `setHealth`/`remove` 方法**
 * 直接改字段。`DeathGuard` 拦的是方法调用，拦不到这条路；目前只有"每 tick 回填"这层兜底，
 * 既不知道被写、也不知道写了多少。
 *
 * <p>本类每 tick 给护体玩家拍一份指纹（血量 / 死亡标记 / deathTime / removalReason），
 * 下一 tick 比对：
 * <ul>
 *   <li>血量在**没有我方写入**的情况下变低 ⇒ 立刻回填 + 报警 + 台账；</li>
 *   <li>死亡标记/deathTime/removalReason 被外部置位 ⇒ 清零 + 报警。</li>
 * </ul>
 * 只对护体玩家生效（`DeathGuard.isProtectedPlayer`），成本 = 每 tick 每玩家一次字段读。
 */
public final class PlayerFieldWatch {

    private static final class Snap {
        float hp;
        boolean dead;
        int deathTime;
        String removal;
        long at;

        Snap(float hp, boolean dead, int deathTime, String removal) {
            this.hp = hp;
            this.dead = dead;
            this.deathTime = deathTime;
            this.removal = removal;
            this.at = TrustedClock.monoMillis();
        }
    }

    private static final Map<java.util.UUID, Snap> LAST =
            new java.util.concurrent.ConcurrentHashMap<java.util.UUID, Snap>();
    private static final java.util.concurrent.atomic.AtomicLong HP_HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong DEATH_HITS =
            new java.util.concurrent.atomic.AtomicLong();
    /** 【修1090】合法受击（hurtTime/invulnerableTime 有值）⇒ 不回填，只计数。 */
    private static final java.util.concurrent.atomic.AtomicLong LEGIT =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private PlayerFieldWatch() {
    }

    /** 每 tick（PlayerAnchor 里）调用。 */
    public static void check(ServerPlayer sp) {
        try {
            if (sp == null || !DeathGuard.isProtectedPlayer(sp)) {
                LAST.remove(sp == null ? null : sp.getUUID());
                return;
            }
            float hp = sp.getHealth();
            boolean dead = sp.isDeadOrDying();
            int deathTime = sp.deathTime;
            String removal = removalOf(sp);
            Snap prev = LAST.get(sp.getUUID());
            if (prev == null) {
                LAST.put(sp.getUUID(), new Snap(hp, dead, deathTime, removal));
                return;
            }
            // ① 血量被外部写低（没有我方写入记录）
            //   【修1090】归属判据：合法伤害一定走 hurt()，会留下 hurtTime/invulnerableTime；
            //   对手用 Unsafe 直写字段时这两个值通常是 0。以前"任何掉血都回填"等于把坠落/虚空/
            //   饥饿一起豁免，而且伤害事件已经触发（击退/音效/仇恨），只是血被补回去。
            //   现在只在「掉到 0 附近」或「一次掉 ≥2 且没有受击痕迹」时救。
            float drop = prev.hp - hp;
            boolean legitHurt = sp.hurtTime > 0 || sp.invulnerableTime > 0;
            boolean dangerous = hp <= 0.01F || (drop >= 2.0F && !legitHurt);
            boolean restored = false;
            if (drop > 0.01F && dangerous) {
                HP_HITS.incrementAndGet();
                last = sp.getName().getString() + "：" + prev.hp + "→" + hp
                        + (legitHurt ? "（受击帧内·按直写处理）" : "");
                try {
                    // 【修1298】必须走 writeRaw（自带 Reentry + 直写真实同步槽）：
                    //   setHealth 落到 SynchedEntityData 时会被我方 blockDataWrite/数据写闸拦掉
                    //   （PlayerAnchor 调用链不在 Reentry 内），导致本类一直把失败报成"已回填"、
                    //   服务端真血停在 1.0（14:44–14:52 局 修354-W21 连续 3 轮实证）。
                    restored = FakeHolderDataGuard.writeRaw(sp, prev.hp)
                            && FakeHolderDataGuard.rawHealth(sp) >= prev.hp - 0.01F;
                } catch (Throwable ignored) {
                    /* 允许：回填失败保留旧基线，下一 tick 再试 */
                }
                GuardEvents.reportThrottled("fieldWatchHp:" + sp.getUUID(),
                        "[修933 字段写监控] 血量被外部直写（" + last + "）⇒ "
                                + (restored ? "已回填" : "回填失败（writeRaw 未生效）"));
                try {
                    ActionLedger.cause("修933 字段写监控", "血量直写", last);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            } else if (drop > 0.01F && legitHurt) {
                LEGIT.incrementAndGet();
            }
            // ② 死亡标记/移除态被外部置位
            if ((!prev.dead && dead) || (prev.removal == null && removal != null) || deathTime > prev.deathTime) {
                DEATH_HITS.incrementAndGet();
                last = sp.getName().getString() + "：dead=" + dead + "｜deathTime=" + deathTime
                        + "｜removal=" + removal;
                try {
                    sp.deathTime = 0;
                    sp.hurtTime = 0;
                    Field f = removalField();
                    if (f != null) {
                        f.set(sp, null);
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                GuardEvents.reportThrottled("fieldWatchDeath:" + sp.getUUID(),
                        "[修933 字段写监控] 死亡/移除态被外部置位（" + last + "）⇒ 已清零");
                try {
                    ActionLedger.cause("修933 字段写监控", "死亡态直写", last);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            }
            // 【修1090】回填失败时不要把"被写低的血"记成新基线——否则下一 tick 就不再救了。
            float nextHp = sp.getHealth();
            if (drop > 0.01F && dangerous && !restored) {
                nextHp = prev.hp;
            }
            LAST.put(sp.getUUID(), new Snap(nextHp, sp.isDeadOrDying(), sp.deathTime, removalOf(sp)));
        } catch (Throwable t) {
            SilentWatch.note("PlayerFieldWatch.check", t);
        }
    }

    /** 【修935】removalReason 字段缓存（旧实现每 tick 调两次 getDeclaredField，纯浪费）。 */
    private static volatile Field REMOVAL_FIELD;
    private static volatile boolean removalTried;

    private static Field removalField() {
        if (!removalTried) {
            removalTried = true;
            try {
                Field f = net.minecraft.world.entity.Entity.class.getDeclaredField("removalReason");
                f.setAccessible(true);
                REMOVAL_FIELD = f;
            } catch (Throwable t) {
                REMOVAL_FIELD = null;
            }
        }
        return REMOVAL_FIELD;
    }

    private static String removalOf(ServerPlayer sp) {
        try {
            Field f = removalField();
            if (f == null) {
                return null;
            }
            Object v = f.get(sp);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return "?";
        }
    }

    public static String line() {
        return "字段写监控=血" + HP_HITS.get() + "/死亡态" + DEATH_HITS.get()
                + (LEGIT.get() > 0L ? "/合法受击放行" + LEGIT.get() : "")
                + "（末次 " + last + "）";
    }
}
