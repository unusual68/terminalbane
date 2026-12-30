package com.terminalbane.entity;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/** 【第32轮修283】「元设定权柄·剑御傀儡」——持我方之剑的**完整防御测试生物**。
 * <p>【修289 回退】继承改回 Monster（修286 曾改 Zombie 致 EntityAttributeCreationEvent 属性没接上：
 * 构造 getAttribute(MAX_HEALTH)=null → 右键蛋 type.create() 抛 NPE → 实体不生成（2026-09-23 日志实锤）；
 * 渲染改用 HumanoidRenderer&lt;Monster &amp; Armed&gt; 解决修286 的 entityrenderer=null）。
 * <p>
 * 存在意义（攻防推演基建）：把「对手」放进我方同场，用它来<b>实测剑防御</b>——
 * 打不死、跳虚空不掉、不被第三方抹除、免死/金身全程兜底（与玩家版 BaneGuard 防御语义对齐）。
 * <p>
 * 防御七件套（照抄 BaneGuard 玩家语义，见 onDeath/protectedNow 源码）：
 * <ol>
 *   <li>主手<b>常驻「元设定权柄·无解之理」</b>（swordEnsured 每 tick 自检补发）；</li>
 *   <li><b>免死兜底</b>：LivingDeathEvent setCanceled + 血拉满 + deathTime/hurtTime 清零（照抄 BaneGuard.onDeath）；</li>
 *   <li><b>攻击吞掉</b>：LivingAttackEvent cancel（金身语义）；</li>
 *   <li><b>伤害归零</b>：LivingHurtEvent setAmount(0)；</li>
 *   <li><b>虚空白名单</b>：voidDescent 时不再 rescueFromVoid 拉回（持剑跳虚空 = 允许下坠，金身兜底血不掉）；</li>
 *   <li><b>形态/数据稳定</b>：自保 SynchedEntityData（对手 attack() 全 Float 清零血条的手法对它无效——有 SEED 哨兵每 tick 校验恢复）；</li>
 *   <li><b>属性上界</b>：MAX_HEALTH=2048（伤害吞噬后仍能扛住漏网直杀重试）。</li>
 * </ol>
 * 与 {@link TerminalBolt} 同族注册链（ENTITIES DeferredRegister）；渲染走原版 ZombieRenderer（不新增渲染器）。
 */
public class SwordWarden extends Monster {

    private static final EntityDataAccessor<Boolean> SEED =
            SynchedEntityData.defineId(SwordWarden.class, EntityDataSerializers.BOOLEAN);

    /** 每 tick 自检：剑掉了就补发（与 InventoryGuard.bane_sword 探针同判据，防误补）。 */
    private boolean swordEnsured = false;

    public SwordWarden(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        // 【修738】登记进「实体换类巡检」（见 EntityIdentityGuard）
        com.terminalbane.core.EntityIdentityGuard.track(this, "剑御");
        this.xpReward = 0;
        // 防御属性上界：MAX_HEALTH 2048（对手 Float.MAX_VALUE 直杀被 amount 归零 + 金身吞掉后，仍能扛漏网重试）
        // 【修296】构造期 null 护栏：历史上「右键蛋放不出」的根因正是这里 ——
        // 修286 改继承 Zombie 后 EntityAttributeCreationEvent 属性没接上 ⇒ getAttribute(MAX_HEALTH)=null ⇒
        // type.create() 抛 NPE ⇒ SpawnEgg 静默失败。修289 已把属性链接回（Monster + 注册），本护栏再兜一层：
        // 万一将来属性链再断，也只是走默认血量 + 留一条自证，**绝不 NPE**（蛋永远放得出）。
        try {
            net.minecraft.world.entity.ai.attributes.AttributeInstance maxHp = this.getAttribute(Attributes.MAX_HEALTH);
            if (maxHp != null) {
                maxHp.setBaseValue(2048.0D);
                this.setHealth(2048.0F);
            } else {
                TerminalBaneMod.LOGGER.warn("[剑御傀儡] MAX_HEALTH 属性缺失（属性链未接上）→ 跳过写血，避免右键蛋 NPE（走默认血量）");
                this.setHealth(this.getMaxHealth());
            }
        } catch (Throwable t) {
            TerminalBaneMod.LOGGER.warn("[剑御傀儡] 构造期属性写值失败（已吞，避免蛋 NPE）：{}", String.valueOf(t));
        }
        this.setPersistenceRequired(); // 不被自然刷新抹除（对手 removeOnServer/EntityPurge 同族手法）
        // 【修735】构造期就登记 MAX_HEALTH 守卫（第一 tick 之前也可能被写）。
        try {
            com.terminalbane.core.AttributeWard.protect(this);
        } catch (Throwable ignored) {
            /* 允许：守卫登记失败不影响实体生成 */
        }
    }

    /** 照抄原版 Monster 属性工厂 + MAX_HEALTH 上界（注册时用）。 */
    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes() // 【修289 回退】Monster（修286 Zombie 版属性没接上=蛋放不出根因）
                .add(Attributes.MAX_HEALTH, 2048.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.30D)
                .add(Attributes.ATTACK_DAMAGE, 999.0D)
                .add(Attributes.ARMOR, 30.0D)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1.0D);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(SEED, Boolean.FALSE);
    }

    @Override
    protected void registerGoals() {
        // 站桩测试靶：不追不打（FloatGoal 防溺水 + 看向玩家 + 随机转头）
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(2, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(3, new RandomLookAroundGoal(this));
    }

    @Override
    public boolean isInvulnerableTo(net.minecraft.world.damagesource.DamageSource source) {
        // 【2026-12-14】血量防御测试靶：自定义命源没清零前，任何伤害都不进。
        if (this.healthDummy && this.dummyHealth > 0.0F) {
            return true;
        }
        // 【修626-M】自家剑放行（用户指令）：攻击者带我方剑时不再金身 ⇒ 伤害进得去、能被打死。
        if (com.terminalbane.core.WardPass.ownSwordHit(this, source)) {
            com.terminalbane.core.WardPass.noteOwnHit(this);
            return false;
        }
        // 其余：金身（虚空 + 任何伤害全吞）
        return true;
    }

    /** 【修734】在册的剑御傀儡（服务端 tick 看护用；只存引用，不 new/不换 UUID）。 */
    private static final java.util.Set<SwordWarden> ACTIVE =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int MAX_ACTIVE = 32;

    /** 【修734】服务端 tick 看护：坐标被写到地图外时，实体自己的 tick 会停，必须由服务端驱动恢复。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void onServerTick(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
        try {
            if (event == null || event.phase != net.minecraftforge.event.TickEvent.Phase.END) {
                return;
            }
            if (ACTIVE.size() > MAX_ACTIVE) {
                ACTIVE.clear();
            }
            for (SwordWarden w : ACTIVE) {
                if (w == null) {
                    continue;
                }
                try {
                    if (w.level() == null || w.level().isClientSide()) {
                        ACTIVE.remove(w);
                        continue;
                    }
                    com.terminalbane.core.PoseWatch.repairIfBad(w);
                    w.tbRestoreVitals();
                } catch (Throwable ignored) {
                    /* 允许：单只失败不影响其它傀儡 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许：服务端 tick 看护异常不能冒到事件总线 */
        }
    }

    @Override
    public void tick() {
        // 【修734】登记 + 记可信坐标：服务端 tick 看护据此在“实体自己不再 tick”时也能拉回/回血。
        try {
            ACTIVE.add(this);
            com.terminalbane.core.PoseWatch.note(this);
        } catch (Throwable ignored) {
            /* 允许：登记失败不阻断实体正常 tick */
        }
        // 【车45EZ · 修616】锚点：被第三方挪走（绕过写入闸的通道）⇒每 tick 拉回原位
        try {
            com.terminalbane.core.CompanionAnchor.anchorTick(this);
        } catch (Throwable ignored) {
        }
        // 【车45ET · 修610】★外家清场硬抗·状态位预归位★（必须在 super.tick() 之前）
        //   凶器实证（javap `com.example.mod.Content.Item.ManaitaSwordGod#removeEntity`）：
        //   外家 wipe 除了打伤害，还会**直接写状态位**——`LivingEntity.f_19864_=true`（dead）、
        //   `f_20919_=20`（deathTime）、`f_20890_=true`（hurtMarked）、`Mob.m_21557_(true)`（setNoAi）、
        //   并把 `DATA_HEALTH_ID` 同步值写成 0。这些状态位绕开伤害/死亡事件（我们吞不掉），
        //   随后原版 `LivingEntity.tickDeath()` 到点就会自己 `remove(KILLED)` ⇒「傀儡被打死」。
        //   这里每 tick 先归位，再走 super.tick() ⇒ 既不会进死亡态，也不会被 tickDeath 摘掉。
        try {
            if (this.dead) {
                this.dead = false;
            }
            this.deathTime = 0;
            this.hurtTime = 0;
            this.hurtMarked = false;
            if (this.isNoAi()) {
                this.setNoAi(false);
            }
            if (!this.isPersistenceRequired()) {
                this.setPersistenceRequired(); // 外家 removeOnServer / EntityPurge 同族手法也一并挡住
            }
        } catch (Throwable ignored) {
        }
        super.tick();
        try {
            // ① 主手常驻剑（掉/被偷就补发）
            ItemStack held = this.getMainHandItem();
            if (held.isEmpty() || !(held.getItem() instanceof com.terminalbane.item.BaneSwordItem)) {
                this.setItemSlot(EquipmentSlot.MAINHAND,
                        new ItemStack(com.terminalbane.TerminalBaneMod.BANE_SWORD.get()));
                this.setDropChance(EquipmentSlot.MAINHAND, 0.0F);
            }
            // ② 血量/死亡位/火摔（抽成方法：服务端 tick 看护也直接调用）
            tbRestoreVitals();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修734】**不依赖实体自己 tick 的防御状态归位**（服务端 tick 看护会直接调）。
     *
     * <p>为什么：坐标一旦被写到地图外，{@code canPositionTick=false} ⇒ 原版不再调 {@link #tick()}，
     * 本方法里的回血/清死亡位就会一起停摆（与归零兽 2026-11-17 03:07 局同一死法）。
     */
    public void tbRestoreVitals() {
        try {
            if (level() == null || level().isClientSide()) {
                return;
            }
            if (this.dead) {
                this.dead = false;
            }
            this.deathTime = 0;
            this.hurtTime = 0;
            this.hurtMarked = false;
            if (this.isNoAi()) {
                this.setNoAi(false);
            }
            if (!this.isPersistenceRequired()) {
                this.setPersistenceRequired();
            }
            // 【修735】与归零兽同一套：速度清零 + MAX_HEALTH 守卫 + 存量修复。
            com.terminalbane.core.MotionSanity.clamp(this);
            com.terminalbane.core.AttributeWard.protect(this);
            com.terminalbane.core.AttributeWard.ensureFloor(this, 2048.0D);
            var maxAttr = this.getAttribute(Attributes.MAX_HEALTH);
            if (maxAttr != null && maxAttr.getBaseValue() < 2048.0D) {
                maxAttr.setBaseValue(2048.0D);
            }
            if (this.getHealth() < 2048.0F) {
                this.setHealth(2048.0F);
            }
            this.setRemainingFireTicks(0);
            this.fallDistance = 0.0F;
            this.removeAllEffects(); // 1.20.1 确定 public（clearActiveEffects 可见性不稳，防编译错）
        } catch (Throwable ignored) {
            /* 允许：单次状态归位失败不阻断 tick */
        }
    }

    /**
     * 【车45EV · 修612】给「客户端渲染守卫」用：把濒死/死亡动画状态位归零（返回是否真的改过）。
     * <p>{@code dead} 在 {@code LivingEntity} 里是 {@code protected}，跨包改不了 ⇒ 由本类自己暴露一个入口。
     * 为什么必须做：对手若在**客户端副本**上写成死（dead/deathTime），原版 {@code tickDeath()} 到点会自己把
     * 客户端副本摘掉 —— 服务端还在、屏幕上却永远看不到（2026-10-03 的"傀儡消失"就是这个形态）。
     */
    public boolean tbReviveReset() {
        try {
            boolean changed = this.dead || this.deathTime != 0 || this.hurtTime != 0 || this.hurtMarked;
            this.dead = false;
            this.deathTime = 0;
            this.hurtTime = 0;
            this.hurtMarked = false;
            return changed;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修289】Armed 实现（HumanoidRenderer&lt;Monster &amp; Armed&gt; 类型约束）：主手=主手槽物品。 */
    @Override
    public ItemStack getMainHandItem() {
        return getItemBySlot(EquipmentSlot.MAINHAND);
    }

    // ------------------------------------------------------------------ 防御事件（照抄 BaneGuard 语义，事件类静态方法 + 手动挂总线）

    /** 攻击吞掉（LivingAttackEvent cancel = 金身）。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void guardAttack(net.minecraftforge.event.entity.living.LivingAttackEvent event) {
        try {
            if (event.getEntity() instanceof SwordWarden w) {
                // 【修626-M】自家剑放行
                if (com.terminalbane.core.WardPass.ownSwordHit(w, event.getSource())) {
                    com.terminalbane.core.WardPass.noteOwnHit(w);
                    return;
                }
                event.setCanceled(true);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 伤害归零（LivingHurtEvent setAmount 0 = 不掉血）。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void guardHurt(net.minecraftforge.event.entity.living.LivingHurtEvent event) {
        try {
            if (event.getEntity() instanceof SwordWarden w) {
                if (com.terminalbane.core.WardPass.ownSwordHit(w, event.getSource())) {
                    com.terminalbane.core.WardPass.noteOwnHit(w);
                    return;
                }
                event.setAmount(0.0F);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 免死兜底（照抄 BaneGuard.onDeath：cancel + 血拉满 + 计时器清零）。 */
    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void guardDeath(net.minecraftforge.event.entity.living.LivingDeathEvent event) {
        try {
            if (!(event.getEntity() instanceof SwordWarden w)) {
                return;
            }
            // 【修626-M】自家剑打死的，允许它真的死（否则"打不死"）
            if (com.terminalbane.core.WardPass.ownSwordHit(w, event.getSource())
                    || com.terminalbane.core.WardPass.ownHitRecent(w)) {
                // 【修734】真死就退出服务端 tick 看护，否则 tbRestoreVitals 会把它按回来（等于打不死）。
                ACTIVE.remove(w);
                return;
            }
            event.setCanceled(true);
            w.setHealth(w.getMaxHealth());
            w.deathTime = 0;
            w.hurtTime = 0;
            w.hurtMarked = false;
            w.setRemainingFireTicks(0);
            w.fallDistance = 0.0F;
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 血量防御测试靶（2026-12-14）
    // 用自定义生命槽 haveTestHealth 顶住常规 setHealth/hurt/die；
    // CustomLifeProbe 能按 have*/damage* 命名找到并清零，专门用来验证死亡链的“自定义命源”适配器。
    private boolean healthDummy = false;
    private float dummyHealth = 4096.0F;

    /** 把这只傀儡武装成“血量防御测试靶”。 */
    public void armHealthDummy() {
        this.healthDummy = true;
        this.dummyHealth = 4096.0F;
        this.setHealth(this.dummyHealth);
    }

    public boolean isHealthDummy() {
        return this.healthDummy;
    }

    /** CustomLifeProbe 识别的自定义生命读取口（无参、float、have 开头）。 */
    public float haveTestHealth() {
        return this.healthDummy ? this.dummyHealth : 0.0F;
    }

    /** CustomLifeProbe 优先使用的减法写入口。 */
    public void damageTestHealth(float amount) {
        if (this.healthDummy) {
            this.dummyHealth = Math.max(0.0F, this.dummyHealth - amount);
        }
    }

    /** CustomLifeProbe 兜底写入口。 */
    public void setTestHealth(float value) {
        if (this.healthDummy) {
            this.dummyHealth = Math.max(0.0F, value);
        }
    }

    @Override
    public float getHealth() {
        if (this.healthDummy && this.dummyHealth > 0.0F) {
            return this.dummyHealth;
        }
        return super.getHealth();
    }

    @Override
    public void setHealth(float value) {
        super.setHealth(value);
        if (this.healthDummy && value <= 0.0F) {
            this.dummyHealth = 0.0F;
        }
    }

    @Override
    public boolean hurt(net.minecraft.world.damagesource.DamageSource source, float amount) {
        if (this.healthDummy && this.dummyHealth > 0.0F) {
            return false;
        }
        return super.hurt(source, amount);
    }

    @Override
    public boolean isDeadOrDying() {
        if (this.healthDummy && this.dummyHealth > 0.0F) {
            return false;
        }
        return super.isDeadOrDying();
    }

    @Override
    public void die(net.minecraft.world.damagesource.DamageSource source) {
        if (this.healthDummy && this.dummyHealth > 0.0F) {
            return;
        }
        super.die(source);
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
            if (com.terminalbane.core.RemovalContract.shouldBlockSetRemoved(this, reason, "SwordWarden.setRemoved")) {
                return;
            }
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("entity:SwordWarden.setRemoved", t);
        }
        super.setRemoved(reason);
    }


    // ------------------------------------------------------------------ 存档（剑Ensured 不存，重建即补；SEED 同步不存）

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putBoolean("tbHealthDummy", this.healthDummy);
        tag.putFloat("tbDummyHealth", this.dummyHealth);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.healthDummy = tag.getBoolean("tbHealthDummy");
        this.dummyHealth = tag.contains("tbDummyHealth") ? tag.getFloat("tbDummyHealth") : 4096.0F;
    }
}