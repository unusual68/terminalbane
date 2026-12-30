package com.terminalbane.entity.twin;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.Collections;

/**
 * 【修1092】**孪生类 · LivingEntity**（非 Mob 活体的兜底层）。
 *
 * <p>为什么补它：{@link TwinMob} / {@link TwinPathfinderMob} / {@link TwinMonster} 只覆盖
 * {@code Mob} 家族。很多 mod 的 boss 直接 {@code extends LivingEntity}（不经过 Mob），
 * 这类目标既没有孪生类可换，{@link com.terminalbane.core.ClassDowngrade} 也降不了——
 * 它的父类是抽象类 {@code LivingEntity}，{@code Unsafe.allocateInstance(抽象类)} 直接抛，
 * klass 写不进去，两条换类攻击同时失效。
 *
 * <p>布局安全：**不声明任何实例字段**，字段布局是 {@code LivingEntity} 的严格子集；
 * 换过去只会让对象"变简单"，不会越界。
 *
 * <p>语义：{@code die()} 直接 {@code setRemoved(KILLED)}、{@code isDeadOrDying()} 恒 true、
 * {@code isAlive()} 恒 false —— 换完即"必死"，不给对手任何复活/免死逻辑执行的机会。
 * 构造器永远抛异常：本类只用于 klass 指针替换，绝不该被 {@code new} 出来。
 */
public class TwinLivingEntity extends LivingEntity {

    private TwinLivingEntity(EntityType<? extends LivingEntity> type, Level level) {
        super(type, level);
        throw new UnsupportedOperationException("twin class: never instantiated");
    }

    // ── LivingEntity 的四个抽象方法 ─────────────────────────────────────
    @Override
    public Iterable<ItemStack> getArmorSlots() {
        return Collections.emptyList();
    }

    @Override
    public ItemStack getItemBySlot(EquipmentSlot slot) {
        return ItemStack.EMPTY;
    }

    @Override
    public void setItemSlot(EquipmentSlot slot, ItemStack stack) {
        /* 空壳：不持有装备 */
    }

    @Override
    public HumanoidArm getMainArm() {
        return HumanoidArm.RIGHT;
    }

    @Override
    protected float getStandingEyeHeight(Pose pose, EntityDimensions dim) {
        return dim.height * 0.85F;
    }

    // ── Entity 的抽象方法 ───────────────────────────────────────────────
    @Override
    public EntityDimensions getDimensions(Pose pose) {
        return EntityDimensions.fixed(0.6F, 1.8F);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        /* 空壳：不读写存档 */
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        /* 空壳：不读写存档 */
    }

    @Override
    public Packet<ClientGamePacketListener> getAddEntityPacket() {
        return new ClientboundAddEntityPacket(this);
    }

    // ── 击杀语义 ────────────────────────────────────────────────────────
    @Override
    public boolean hurt(DamageSource source, float amount) {
        try {
            return super.hurt(source, amount);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void die(DamageSource source) {
        try {
            setRemoved(Entity.RemovalReason.KILLED);
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    @Override
    public boolean isDeadOrDying() {
        return true;
    }

    @Override
    public boolean isAlive() {
        return false;
    }
}
