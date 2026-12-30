package com.terminalbane.entity;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.Level;

/**
 * 【修626-AV · 2026-10-11】**假玩家**（手持我方剑的诱饵）。
 *
 * <p>用户需求原文：「在界面中做一个按钮，内容是生成一个假玩家手上有剑模组的剑」。
 *
 * <p>做法：一个**人类形态**的实体（渲染用**玩家模型 + 默认皮肤**，见客户端 {@code FakeHolderRenderer}），
 * 生成时就**把手里的剑设为我方剑**（`BaneSwordItem`）。默认**不主动攻击、不移动**（`setNoAi`），
 * 用于：① 当诱饵，把对手的攻击/复活链引到它身上；② 测试对手机制（打死它/对它放技能，看对手做什么）。
 *
 * <p>可配：{@code fakeHolderHealth}（默认 40）、{@code fakeHolderName}（默认前缀「假·」）、
 * {@code fakeHolderInvulnerable}（默认关：默认**可以被杀死**，否则没法当"活靶"用）。
 */
public class FakeHolder extends Monster {

    /**
     * 【审查修复 P1-2 · 2026-12-01】必须注册属性，否则 {@code new FakeHolder(...)} 在
     * {@code LivingEntity} 构造期就抛（{@code DefaultAttributes.getSupplier} 拿不到 supplier）。
     * <p>后果是「生成假玩家」按钮点了没反应、{@code /summon terminalbane:fake_holder} 直接失败 ——
     * 整条假玩家功能线从未真正跑起来过。
     */
    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 40.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.0D)
                .add(Attributes.ATTACK_DAMAGE, 0.0D)
                .add(Attributes.FOLLOW_RANGE, 16.0D);
    }

    public FakeHolder(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        // 【修738】登记进「实体换类巡检」（见 EntityIdentityGuard）
        com.terminalbane.core.EntityIdentityGuard.track(this, "持剑神躯");
        this.setNoAi(true);                 // 站着不动（诱饵/活靶）
        this.setPersistenceRequired();      // 不会被自然清除
        this.xpReward = 0;
    }

    @Override
    protected void registerGoals() {
        // 不注册任何 AI 目标：它只站着（要打架就由用户自己控制/由对手来打它）
    }

    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        try {
            if (com.terminalbane.core.DefenseSeal.fakeHolderInvulnerable()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return super.isInvulnerableTo(source);
    }

    /** 不能被推走（当活靶时别被撞飞）。 */
    @Override
    public boolean isPushable() {
        return false;
    }

    /** 被攻击时不要转向/反击（保持"假玩家"的静态观感；免伤与否由配置决定）。 */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        try {
            if (com.terminalbane.core.DefenseSeal.fakeHolderInvulnerable()) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        return super.hurt(source, amount);
    }

    /**
     * 【2026-10-21 · 假玩家剑模型】假玩家被第三方武器打死时**不掉任何东西**。
     *
     * <p>实机症状：假玩家模型消失后，地上只剩一把剑模型；界面「移除全部假玩家」
     * 只清假玩家实体，清不到这个掉落物。这里从源头禁止掉落；旧版已经掉在地上的
     * 剑由 {@code FakeHolderSpawner.removeAll()} 的标记清理兜底。
     */
    @Override
    protected void dropAllDeathLoot(DamageSource source) {
        // 假玩家是测试诱饵，不产出战利品/不掉手里的剑。
    }

    /**
     * 【20261226 · 学 某外部实现 的类级删除契约】类层删除闸：直接 override {@code setRemoved}。
     *
     * <p>判据全部委托 {@link com.terminalbane.core.RemovalContract#shouldBlockSetRemoved}（逐条复用
     * EntityRemovedGuard/HolderWard/PlayerRemoveGuard 三道既有移除闸的语义；含 BeastWard /
     * FakeHolderWard.preventRemoval / HolderWard.puppetLock / 第三方 KILLED 等）。被拦就不调 super，
     * 实体不进移除态；未拦走 {@code super.setRemoved(reason)}（{@code reason==null} 也放行）。
     * 判据异常 fail-open 并留痕，避免把正常卸载/停服/死亡流程卡死。
     */
    @Override
    public void setRemoved(net.minecraft.world.entity.Entity.RemovalReason reason) {
        try {
            if (com.terminalbane.core.RemovalContract.shouldBlockSetRemoved(this, reason, "FakeHolder.setRemoved")) {
                return;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("entity:FakeHolder.setRemoved", t);
        }
        super.setRemoved(reason);
    }
}
