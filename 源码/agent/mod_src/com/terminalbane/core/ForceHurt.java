package com.terminalbane.core;

import net.minecraft.world.entity.LivingEntity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修433 · 取长补短】<b>手搓受伤流程</b>（通用做法 {@code 外部受伤(target, source, damage)}）。
 *
 * <p>动机：外部模组 的 {@code forceHurt} 完全不依赖原版 {@code hurt()} 是否放行 ——
 * 它把「清受伤帧 → 写血量数据项 → 触发受伤事件/音效 → 记 lastHurtByPlayer」这一串自己走一遍。
 * 我们的 {@link BaneCore#execute} 里虽然有 {@code hurt(genericKill, 20000)}，但那一步
 * <b>可能被对手拦住或架空</b>（覆盖 hurt 方法、恢复 invulnerableTime、把血表读回旧值）。
 *
 * <p>本类在正常 {@code hurt()} 之后做"兜底重放"：
 * <ol>
 *   <li>清 {@code invulnerableTime} / {@code hurtTime} / {@code deathTime}（不受对手恢复影响）；</li>
 *   <li><b>同步层扣血</b>：{@link HealthFieldProbe#debitByDataItem} —— 把这口血直接落到 SynchedEntityData；</li>
 *   <li>实体自身口径：{@code setHealth(目标值)}，若仍读回更高 ⇒ 用<b>行为指纹</b>（{@link HealthFieldProbe#writeHealth}）改写；</li>
 *   <li>只做判读（{@code READY}）不在本类里触发死亡 —— 死亡流程仍由 {@link BaneCore#execute} 统一走
 *       （那里有 {@code ReadyGate} 就绪门控，避免资源未加载即掉落战利品）。</li>
 * </ol>
 *
 * <p>纪律：结构性、不点名；只由"已判定为敌人"的处决链调用；全程 try/catch，失败只记账不影响主流程。
 * 计数进自证行：{@code 强制伤=调N/扣M/字K}。
 */
public final class ForceHurt {

    /** 调用次数。 */
    public static final AtomicLong STRIKES = new AtomicLong();
    /** 同步层扣血成功的次数。 */
    public static final AtomicLong SYNC = new AtomicLong();
    /** 行为指纹改写字段成功的次数。 */
    public static final AtomicLong FIELD = new AtomicLong();
    /** 【车45EM ·修602】连击穿透：追加拍数累计。 */
    public static final AtomicLong COMBO = new AtomicLong();
    /** 兜底后读数已到"该死"状态的次数（判读用，不代表真的死了）。 */
    public static final AtomicLong READY = new AtomicLong();

    private ForceHurt() {
    }

    /**
     * 兜底重放：把这些伤害"实打实"地扣下去。
     *
     * @param target 已判定为敌人的目标
     * @param damage 本次应扣的量（我们处决链一般给 20000）
     */
    public static void escalate(LivingEntity target, float damage) {
        escalate(target, damage, true);
    }

    /**
     * 【20261224 性能】comboPierce=false：只做 1 拍。给"每 250ms 会重复施压"的
     * {@link SustainedPressure} 用——那一层本身就会反复落地，不需要每次再额外连击 3 拍
     * （16:16 局实测 GT:SustainedPressure 11.36s/分钟、单次峰 2.3s，ForceHurt 是主要成本）。
     */
    public static void escalate(LivingEntity target, float damage, boolean comboPierce) {
        if (target == null || damage <= 0.0F) {
            return;
        }
        try {
            STRIKES.incrementAndGet();
        } catch (Throwable ignored) {
        }
        // 【车45EI ·修599】攻击端·拆甲：本次兜底重放期间，让目标的读取层护体失效
        try {
            ArmorBreak.open(target, 6000L);
        } catch (Throwable ignored) {
        }
        // 1) 清受伤/无敌/死亡帧（对手把 invulnerableTime 恢复也没用，我们每次处决都重清）
        try {
            target.invulnerableTime = 0;
        } catch (Throwable ignored) {
        }
        try {
            target.hurtTime = 0;
        } catch (Throwable ignored) {
        }
        try {
            target.deathTime = 0;
        } catch (Throwable ignored) {
        }
        // 2) 同步层扣血（外部同步数据 式：账目落到数据项）
        float debited = 0.0F;
        try {
            debited = HealthFieldProbe.debitByDataItem(target, damage);
        } catch (Throwable ignored) {
        }
        if (debited > 0.0F) {
            try {
                SYNC.incrementAndGet();
            } catch (Throwable ignored) {
            }
        }
        // 3) 实体自身血量口径：先 setHealth，读回更高就用行为指纹改写
        float want;
        try {
            want = Math.max(0.0F, target.getHealth() - damage);
        } catch (Throwable t) {
            want = 0.0F;
        }
        try {
            if (target.getHealth() > want) {
                target.setHealth(want);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (target.getHealth() > want + 0.01F) {
                if (HealthFieldProbe.writeHealth(target, want) > 0) {
                    FIELD.incrementAndGet();
                }
            }
        } catch (Throwable ignored) {
        }
        // 4) 判读（不在这里 die()）
        try {
            if (target.getHealth() <= 0.0F || target.isDeadOrDying()) {
                READY.incrementAndGet();
            }
        } catch (Throwable ignored) {
        }
        // 【车45EM ·修602】连击穿透档：同一挥内 3 拍（每拍重清帧 + 再扣一次）——
        //   治“对手在两次处决之间把帧/血量恢复回去”。开关 comboPierce。
        try {
            if (comboPierce && BaneConfig.comboPierce) {
                for (int i = 1; i < 3; i++) {
                    COMBO.incrementAndGet();
                    try {
                        target.invulnerableTime = 0;
                    } catch (Throwable ignored) {
                    }
                    try {
                        target.hurtTime = 0;
                    } catch (Throwable ignored) {
                    }
                    try {
                        target.deathTime = 0;
                    } catch (Throwable ignored) {
                    }
                    try {
                        HealthFieldProbe.debitByDataItem(target, damage);
                    } catch (Throwable ignored) {
                    }
                    float want2 = Math.max(0.0F, target.getHealth() - damage);
                    try {
                        if (target.getHealth() > want2) {
                            target.setHealth(want2);
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        if (target.getHealth() > want2 + 0.01F) {
                            HealthFieldProbe.writeHealth(target, want2);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "强制伤=调" + STRIKES.get() + "/扣" + SYNC.get() + "/字" + FIELD.get() + "/连" + COMBO.get();
    }
}