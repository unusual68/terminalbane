package com.terminalbane.core;

/**
 * 【修663 · 2026-11-04】**假玩家神躯的纯判据**（无 Minecraft 依赖 ⇒ 可离线跑真值表）。
 *
 * <p>为什么要把判据抽出来：2026-11-04 那局三条「假玩家血量 20.0 → 0.0、伤害来源为空」
 * 说明"无敌"这件事的判据本身写错了层（只挂在 hurt 上）。判据单独成类后，
 * {@code tests/test_fake_holder_ward.py} 能对"档位/开关/死亡流程"的每一种组合直接断言，
 * 不必把整台游戏拉起来。
 *
 * <p>纪律：这里只放**纯布尔/数值**判定，不读配置、不碰实体 —— 配置与实体状态由调用方换算成入参。
 */
public final class FakeHolderWardPolicy {

    private FakeHolderWardPolicy() {
    }

    /**
     * 假玩家神躯是否生效。
     *
     * @param ours                这是我们自己生成的假玩家（结构性事实，不看手里有没有剑）
     * @param invulnWanted        用户开了 {@code fakeHolderInvulnerable}（关掉=活靶，必须能被打死）
     * @param defenseEnabled      防御总闸
     * @param deathProgressAllowed 生命周期协调器已放行真实死亡（REAL_DEAD 期间不许把尸体救回来）
     */
    public static boolean wardActive(boolean ours, boolean invulnWanted, boolean defenseEnabled,
                                     boolean deathProgressAllowed) {
        return ours && invulnWanted && defenseEnabled && !deathProgressAllowed;
    }

    /**
     * 这一 tick 需不需要把血写回：神躯生效 + 血已被写到 0 及以下（或**非有限值**）+ 不在死亡动画里。
     *
     * <p>【修663b】2026-11-05 局对手写的是 {@code -Infinity}（不是 0）：{@code -Inf <= 0} 恰好成立，
     * 但 {@code NaN} 与原版 {@code Mth.clamp} 都会让"比大小"失效（{@code NaN <= 0} 恒 false）⇒
     * 必须显式把 {@code NaN / ±Infinity} 当成"血坏掉了"来修，不能靠比较蹭过去。
     */
    public static boolean shouldRepin(boolean wardActive, float health) {
        // 【修663c】不再看 deathTime：2026-11-05 17:00 局实证 `巡560/护0` —— 循环看得见它、却没回血，
        //   被 deathTime 那条"死亡动画里别抢"的判据挡掉了（假玩家根本没有"合法死亡"这回事，
        //   唯一合法消失是用户点「移除全部假玩家」⇒ removing() 放行）。
        return wardActive && brokenHealth(health);
    }

    /** 血量是否已经不能当作"活着的数"用（≤0 或 NaN 或 ±Infinity）。 */
    public static boolean brokenHealth(float health) {
        return health <= 0.0F || Float.isNaN(health) || Float.isInfinite(health);
    }

    /** 要不要驳回这次 {@code setHealth(≤0 或非有限值)}（模式无关，只对假玩家）。 */
    public static boolean vetoZeroWrite(boolean wardActive, float requested) {
        return wardActive && brokenHealth(requested);
    }

    /**
     * 我方**真人**玩家"被偷改血"该不该写回。
     *
     * <p>旧写法用 {@code isDeadOrDying()} 当"它在死亡流程里"的证据 —— 而它等价于 {@code getHealth() <= 0}，
     * 于是写回分支永远不可达（同局自证 {@code 护=0}）。现在改成看 {@code deathTime}（真死亡动画计时）
     * 与生命周期阶段：只有"上一次采样还活着、这一 tick 0 血、没有任何死亡流程痕迹"才写回。
     */
    public static boolean shouldRepairHolderHealth(boolean holding, boolean wasPositive, float health,
                                                   int deathTime, int hurtTime, boolean lifecycleActive) {
        return holding && wasPositive && health <= 0.0F
                && deathTime == 0 && hurtTime == 0 && lifecycleActive;
    }
}
