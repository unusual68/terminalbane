package com.terminalbane.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.Level;

/**
 * 【第31轮修74】「元设定权柄」自己的闪电实体（**完全照 外部模组 的 {@code 外部闪电实体} 复刻**）。
 * <p>
 * 它家的做法：{@code class 外部闪电实体 extends LightningBolt} + 一个同步的 {@code USE_TYPE}(int)
 * （用 {@code setUseType(3)} 选配色），再用**自己的渲染器** {@code RainbowLightningRender} 逐段画彩虹闪电。
 * <p>
 * 我们这边同样做：本类只负责“类型 + 配色参数 + 存档/同步”，画法交给
 * {@code com.terminalbane.client.renderer.TerminalBoltRenderer}（专属渲染器）+ {@code BoltColorState}（配色状态）。
 * <p>
 * 配色（useType）：{@code 0}=主题色（跟随【视觉】页的彩虹/颜色设置）、{@code 1}=青白、{@code 2}=紫罗兰、{@code 3}=彩虹（逐段变色）。
 */
public class TerminalBolt extends LightningBolt {

    private static final EntityDataAccessor<Integer> USE_TYPE =
            SynchedEntityData.defineId(TerminalBolt.class, EntityDataSerializers.INT);

    public TerminalBolt(EntityType<? extends LightningBolt> type, Level level) {
        super(type, level);
        // 【修1092】补进实体换类巡检：此前剑御/神躯/湮灭兽/假玩家都有，只有终端闪电漏了。
        com.terminalbane.core.EntityIdentityGuard.track(this, "终端闪电");
        // 【第32轮修137】"完全抄对手模组"：初始 life=5 / flashes=30（配置可调）——两端构造都会跑。
        initBoltFields();
        if (F_LIFE != null && F_FLASHES != null) {
            setIntF(F_LIFE, this, 5);
            setIntF(F_FLASHES, this, Math.max(1, com.terminalbane.core.BaneConfig.hitLightningFlashes));
        }
    }

    public TerminalBolt(Level level) {
        this(com.terminalbane.TerminalBaneMod.TERMINAL_BOLT.get(), level);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(USE_TYPE, 0);
    }

    public int getUseType() {
        return this.entityData.get(USE_TYPE);
    }

    public void setUseType(int type) {
        this.entityData.set(USE_TYPE, type);
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("BaneUseType", getUseType());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.contains("BaneUseType")) {
            setUseType(tag.getInt("BaneUseType"));
        }
    }

    // ------------------------------------------------------------------ 第32轮修137：完全照抄「外部模组」的"长雷电"

    /** 反射缓存：LightningBolt 的私有字段（SRG 名 / 官方名 双试；失败=兜底走原版 tick）。 */
    private static java.lang.reflect.Field F_LIFE, F_FLASHES, F_SEED;
    private static boolean F_TRIED = false;

    /** 解析一次并缓存（两端各自进程内缓存）。 */
    private static void initBoltFields() {
        if (F_TRIED) {
            return;
        }
        F_TRIED = true;
        F_LIFE = findField("f_20860_", "life");
        F_FLASHES = findField("f_20861_", "flashes");
        F_SEED = findField("f_20859_", "seed");
    }

    private static java.lang.reflect.Field findField(String srg, String mojmap) {
        for (String n : new String[]{srg, mojmap}) {
            try {
                java.lang.reflect.Field f = net.minecraft.world.entity.LightningBolt.class.getDeclaredField(n);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static int getIntF(java.lang.reflect.Field f, Object o, int fallback) {
        try {
            return f.getInt(o);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static void setIntF(java.lang.reflect.Field f, Object o, int v) {
        try {
            f.setInt(o, v);
        } catch (Throwable ignored) {
        }
    }

    private static void setLongF(java.lang.reflect.Field f, Object o, long v) {
        try {
            f.setLong(o, v);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【第32轮修137】"完全抄"「外部模组」的雷电 tick（逐行对照它的 {@code m_8119_}）：
     * <ul>
     *   <li>不调 {@code super.tick()}（它家也不调）——纯视觉：无伤害 / 无点火 / 不引雷 / 不闪天空；</li>
     *   <li>{@code life} 从 5 递减；进入负值后 <b>每 tick</b> {@code flashes-1} 并换形状种子 →
     *       30 次连闪约 1.8 秒内爆完；</li>
     *   <li>雷声只在最初（{@code life==5}）由客户端播一次：THUNDER（音量 10000）+ IMPACT；</li>
     *   <li>闪完 {@code discard()} 并挪到 -999（照它家防残留）。</li>
     * </ul>
     * 反射失败 = 兜底走 {@code super.tick()}（原版 1~3 闪，不至于坏掉）。
     */
    @Override
    public void tick() {
        initBoltFields();
        if (F_LIFE == null || F_FLASHES == null || F_SEED == null) {
            super.tick();
            return;
        }
        try {
            this.xo = this.getX();
            this.yo = this.getY();
            this.zo = this.getZ();
            int life = getIntF(F_LIFE, this, 0);
            if (life == 5 && this.level().isClientSide()) {
                this.level().playLocalSound(this.getX(), this.getY(), this.getZ(),
                        net.minecraft.sounds.SoundEvents.LIGHTNING_BOLT_THUNDER,
                        net.minecraft.sounds.SoundSource.WEATHER, 10000.0F,
                        0.8F + java.util.concurrent.ThreadLocalRandom.current().nextFloat() * 0.2F, false);
                this.level().playLocalSound(this.getX(), this.getY(), this.getZ(),
                        net.minecraft.sounds.SoundEvents.LIGHTNING_BOLT_IMPACT,
                        net.minecraft.sounds.SoundSource.WEATHER, 2.0F,
                        0.5F + java.util.concurrent.ThreadLocalRandom.current().nextFloat() * 0.2F, false);
            }
            --life;
            if (life < 0) {
                int flashes = getIntF(F_FLASHES, this, 0);
                if (flashes == 0) {
                    this.discard();
                    this.moveTo(-999.0D, -999.0D, -999.0D);
                } else {
                    setIntF(F_FLASHES, this, flashes - 1);
                    setLongF(F_SEED, this, java.util.concurrent.ThreadLocalRandom.current().nextLong());
                }
            }
            setIntF(F_LIFE, this, life);
        } catch (Throwable t) {
            try {
                super.tick();
            } catch (Throwable ignored) {
            }
        }
    }
}