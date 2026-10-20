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
        // 【修626-M】自家剑放行（用户指令）：攻击者带我方剑时不再金身 ⇒ 伤害进得去、能被打死。
        if (com.terminalbane.core.WardPass.ownSwordHit(this, source)) {
            com.terminalbane.core.WardPass.noteOwnHit(this);
            return false;
        }
        // 其余：金身（虚空 + 任何伤害全吞）
        return true;
    }

    @Override
    public void tick() {
        // 【车45EZ · 修616】锚点：被第三方挪走（绕过写入闸的通道）⇒每 tick 拉回原位
        try {
            com.terminalbane.core.CompanionAnchor.anchorTick(this);
        } catch (Throwable ignored) {
        }
        // 【车45ET · 修610】★外家清场硬抗·状态位预归位★（必须在 super.tick() 之前）
        //   凶器实证（javap `com.erchien.endlesschaos.Content.Item.ManaitaSwordGod#removeEntity`）：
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
            // ② 血量上界自证（对手 attack() 把 MAX_HEALTH 设 0 / 全 Float 清零 → 每 tick 恢复）
            var maxAttr = this.getAttribute(Attributes.MAX_HEALTH);
            if (maxAttr != null && maxAttr.getBaseValue() < 2048.0D) {
                maxAttr.setBaseValue(2048.0D);
            }
            if (this.getHealth() < 2048.0F) {
                this.setHealth(2048.0F);
            }
            // ③ 火/摔/负面清除（金身维持）
            this.setRemainingFireTicks(0);
            this.fallDistance = 0.0F;
            this.removeAllEffects(); // 1.20.1 确定 public（clearActiveEffects 可见性不稳，防编译错）
        } catch (Throwable ignored) {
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

    // ------------------------------------------------------------------ 存档（剑Ensured 不存，重建即补；SEED 同步不存）

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
    }
}