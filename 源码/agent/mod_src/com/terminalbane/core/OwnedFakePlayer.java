package com.terminalbane.core;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.common.util.FakePlayer;

/** 修664：原实例在入口拒绝伤害/死亡/移除；不重建、不重生、不回插。 */
public final class OwnedFakePlayer extends FakePlayer {
    /** 【修963】身份标记：只认“本 JVM 真正 new 出来的实例”，
     *  防止第三方把真人对象的 klass 指针换成 OwnedFakePlayer 后冒充我方裸靶。
     *
     *  <p>【修966】从 {@code WeakHashMap} 改成**强引用集合**：弱引用在 GC 后会把还活着的裸靶
     *  从身份表里抹掉 ⇒ {@code isOwnInstance=false} ⇒ 它变成"疑似冒名" ⇒ 空手打不中、
     *  剑攻击被 CombatPolicy 拒、右键开不了背包。实机表现就是"打着打着靶子突然不可打"。
     *  代价是要显式注销，见 {@link #forget} —— 在移除/清理路径上调用。 */
    private static final java.util.Set<OwnedFakePlayer> INSTANCES =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【修966b】容量上限：每个实例都是 ServerPlayer 级对象（连接/背包/属性），只增不减会一直吃内存。 */
    private static final int MAX_INSTANCES = 256;

    /** 【修966b】剔除已移除的实例（周期调用；不指望每一处清理路径都记得 forget）。 */
    public static int pruneRemoved() {
        int n = 0;
        try {
            for (java.util.Iterator<OwnedFakePlayer> it = INSTANCES.iterator(); it.hasNext(); ) {
                OwnedFakePlayer p = it.next();
                try {
                    if (p == null || p.isRemoved()) {
                        it.remove();
                        n++;
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个实例判定失败跳过 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return n;
    }

    /** 【修966】显式注销一个裸靶实例（移除/清理后调用；幂等）。 */
    public static void forget(net.minecraft.world.entity.Entity e) {
        try {
            if (e instanceof OwnedFakePlayer op) {
                INSTANCES.remove(op);
            }
        } catch (Throwable ignored) {
            /* 允许：注销失败不影响主链 */
        }
    }
    private boolean armed;

    public static boolean isOwnInstance(net.minecraft.world.entity.Entity e) {
        return e instanceof OwnedFakePlayer && INSTANCES.contains((OwnedFakePlayer) e);
    }

    public OwnedFakePlayer(ServerLevel level, GameProfile profile) {
        super(level, profile);
        INSTANCES.add(this);
        // 【修966b】每次创建顺带体检：先剔已移除的；仍超上限就留一条 WARN（别静默吃内存）
        try {
            pruneRemoved();
            if (INSTANCES.size() > MAX_INSTANCES) {
                com.terminalbane.core.GuardEvents.reportThrottled("ownFake966b",
                        "[修966 身份表] 裸靶实例数 " + INSTANCES.size() + " 超过上限 " + MAX_INSTANCES
                                + "（有清理路径没走到 forget/prune）");
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        // 【修735】假玩家的 MAX_HEALTH 同样纳守卫：对手能对归零兽写 base=0，也能对假玩家写。
        AttributeWard.protect(this);
    }

    public void armProtection() {
        armed = true;
        FakeHolderDataGuard.bind(this);
        AttributeWard.protect(this);
        // 【修974】把身份写到实体自己身上：表丢了（对手 detach / 清表 / GC）也认得出
        IdentityStamp.stamp(this, "bare");
        DefensePolicy.registerGuarded(this, "bare");
    }

    private boolean protectedInstance() {
        return armed && FakeHolderWard.active(this);
    }

    /**
     * 【修954】Forge 的 FakePlayer 把 {@code isInvulnerableTo} 写死返回 true（所有伤害免疫），
     * 所以裸靶子空手/普通武器打上去永远是 20 血。裸靶必须放行伤害；
     * 只有"受保护实例"才继续走 hurt 里的 FakeHolderWard 拦截。
     */
    @Override
    public boolean isInvulnerableTo(DamageSource source) {
        return protectedInstance();
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        // 【修881】最硬的分界点：**只要伤害进来了就一定留痕**。
        //   有这行 ⇒ 攻击命中，卡在下面的判据；没这行 ⇒ 攻击根本没命中（客户端/准心问题）。
        try {
            com.terminalbane.core.GuardEvents.reportThrottled("bareHurt:" + getId(),
                    "[修881 裸靶子受伤] 进入 hurt｜armed=" + armed
                            + "｜fakeWardActive=" + com.terminalbane.core.FakeHolderWard.active(this)
                            + "｜protectedInstance=" + protectedInstance()
                            + "｜amount=" + amount
                            + "｜hp=" + super.getHealth()
                            + "｜源=" + (source == null ? "?" : source.toString()));
        } catch (Throwable ignored881) {
            /* 允许 */
        }
        if (protectedInstance()) {
            FakeHolderWard.blocked("hurt", this);
            return false;
        }
        return super.hurt(source, amount);
    }

    @Override
    public void setHealth(float value) {
        try {
            if (protectedInstance()) {
                com.terminalbane.core.GuardEvents.reportThrottled("bareSetHealth:" + getId(),
                        "[修881 裸靶子写血] protectedInstance=true ⇒ 可能被拒｜value=" + value
                                + "｜fakeWardActive=" + com.terminalbane.core.FakeHolderWard.active(this));
            }
        } catch (Throwable ignored881) {
            /* 允许 */
        }
        if (protectedInstance() && (FakeHolderWardPolicy.brokenHealth(value)
                || value < super.getHealth())) {
            FakeHolderWard.VETOES.incrementAndGet();
            return;
        }
        super.setHealth(value);
    }

    @Override
    public void die(DamageSource source) {
        if (protectedInstance()) {
            FakeHolderWard.blocked("die", this);
            return;
        }
        super.die(source);
    }

    @Override
    public void kill() {
        if (protectedInstance()) {
            FakeHolderWard.blocked("kill", this);
            return;
        }
        super.kill();
    }

    @Override
    public void remove(Entity.RemovalReason reason) {
        if (FakeHolderWard.preventRemoval(this, reason)) return;
        boolean benign = reason == Entity.RemovalReason.CHANGED_DIMENSION
                || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                || reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER;
        if (benign) FakeHolderSpawner.enterRemoving();
        try { super.remove(reason); }
        finally {
            if (benign) FakeHolderSpawner.exitRemoving();
            // 【修969】★撤销"移除即注销"★：对手只要 detach 一次（DISCARDED），身份就被永久抹掉，
            //   之后 isOwnInstance=false ⇒ 裸靶变"疑似冒名" ⇒ 右键开不了背包、空手打不中。
            //   身份只在**我方主动清理**时注销（FakeHolderSpawner 清场路径调 forget）。
        }
    }
}
