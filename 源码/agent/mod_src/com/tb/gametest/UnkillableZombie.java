package com.tb.gametest;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.server.level.ServerLevel;

/**
 * 【CR85】真·不死夹具：拦掉伤害/死亡/移除三个入口，模拟对手的核心保命壳。
 *
 * <p><b>为什么放在 {@code com.tb.gametest} 而不是 {@code com.terminalbane.gametest}</b>：
 * TerminalBane 的 {@code ClassOrigin.isSelfClass} 会把 {@code com.terminalbane.*} 且同一 codeSource
 * 的类判成“自家实体”，{@code BaneCore.execute} 第一道硬闸直接拒绝。旧夹具是
 * {@code CoreBehaviorGameTests} 的私有嵌套类（名字仍在 com.terminalbane 下），所以
 * {@code unkillableFixtureIsSuppressed} 永远过不了 —— 它根本没进处决链。
 *
 * <p>放到 {@code com.tb.gametest}（不在我方命名空间）后，夹具才会被当成真正的对手实体，
 * 这条行为用例才真正验证“打不死也能被按住”。
 */
public final class UnkillableZombie extends Zombie {

    public UnkillableZombie(ServerLevel level) {
        super(EntityType.ZOMBIE, level);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        return false;
    }

    @Override
    public void die(DamageSource source) {
        /* 模拟空 die() */
    }

    @Override
    public void remove(Entity.RemovalReason reason) {
        /* 模拟空 remove() */
    }

    @Override
    public boolean isAlive() {
        return true;
    }
}
