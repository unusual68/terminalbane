package com.terminalbane.entity;

import com.terminalbane.TerminalBaneMod;
import com.terminalbane.core.KillContext; // 【修1131】出手来源标注
import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.BaneCore;
import com.terminalbane.core.EntityAddProbe;
import com.terminalbane.core.StoreSentinel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.UUID;

/** 【修750】研究台六种生物共用一个实体类，靠 Mode 区分。 */
public class ResearchMob extends Monster {

    public enum Mode {
        OBSERVER,
        ANCHOR_EATER,
        DECOY,
        SCRIBE,
        SILKWORM,
        TABLE_WARDEN,
        NULLIFIER_PRIME,
        ANCHOR_EATER_SWARM,
        TABLE_COLOSSUS,
        MIRROR_ENVOY,
        TIME_WORM,
        CAUSAL_DRAGON,
        CONTAINMENT_WARDEN,
        MIRROR_LEGION,
        WORLD_SAPLING,
        CAUSAL_DRAGON_PRIME,
        TIME_DEVOURER,
        ANCHOR_HIVE,
        NULLIFIER_GOD
    }

    private Mode mode = Mode.OBSERVER;
    private UUID ownerUUID;
    private boolean phaseTriggered;

    public ResearchMob(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        this.setPersistenceRequired();
        this.xpReward = 0;
        this.setCustomNameVisible(true);
    }

    public void setOwner(Player p) {
        this.ownerUUID = p == null ? null : p.getUUID();
    }

    public void setMode(Mode mode) {
        this.mode = mode == null ? Mode.OBSERVER : mode;
        this.setNoGravity(this.mode == Mode.OBSERVER);
        this.setNoAi(this.mode == Mode.OBSERVER || this.mode == Mode.SCRIBE
                || this.mode == Mode.TABLE_WARDEN || this.mode == Mode.NULLIFIER_PRIME
                || this.mode == Mode.TABLE_COLOSSUS);
        this.setInvulnerable(this.mode == Mode.DECOY);
        try {
            double hp = switch (this.mode) {
                case NULLIFIER_PRIME -> 4096.0D;
                case NULLIFIER_GOD -> 8192.0D;
                case TABLE_COLOSSUS -> 200.0D;
                case CAUSAL_DRAGON -> 500.0D;
                case CAUSAL_DRAGON_PRIME -> 1000.0D;
                case WORLD_SAPLING -> 100.0D;
                case CONTAINMENT_WARDEN, ANCHOR_HIVE -> 300.0D;
                default -> 20.0D;
            };
            var attr = this.getAttribute(Attributes.MAX_HEALTH);
            if (attr != null) {
                attr.setBaseValue(hp);
                this.setHealth((float) hp);
            }
            var armor = this.getAttribute(Attributes.ARMOR);
            if (armor != null && (this.mode == Mode.NULLIFIER_PRIME || this.mode == Mode.NULLIFIER_GOD)) {
                armor.setBaseValue(this.mode == Mode.NULLIFIER_GOD ? 50.0D : 30.0D);
            }
        } catch (Throwable ignored) {
            /* 允许：属性链未接上时走默认血量 */
        }
        this.setCustomName(Component.literal(nameOf(this.mode)));
    }

    public Mode mode() {
        return mode;
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, 0.25D)
                .add(Attributes.FOLLOW_RANGE, 32.0D)
                .add(Attributes.ARMOR, 0.0D);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(2, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(3, new RandomLookAroundGoal(this));
    }

    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide()) {
            return;
        }
        if ((this.mode == Mode.NULLIFIER_PRIME && !BaneConfig.nullifierPrimeEnabled)
                || (this.mode == Mode.NULLIFIER_GOD && !BaneConfig.nullifierGodEnabled)) {
            this.discard();
            return;
        }
        if (this.mode == Mode.ANCHOR_EATER || this.mode == Mode.ANCHOR_EATER_SWARM) {
            if (this.tickCount % 20 == 0) {
                eatAnchor();
            }
            if (this.tickCount > 1200) {
                this.discard();
            }
        } else if (this.mode == Mode.DECOY) {
            if (this.tickCount > 600) {
                this.discard();
            }
        } else if (this.mode == Mode.TABLE_WARDEN && this.tickCount % 40 == 0) {
            report(EntityAddProbe.line() + " ｜ " + StoreSentinel.summaryLine());
        } else if (this.mode == Mode.NULLIFIER_PRIME) {
            if (this.tickCount % 20 == 0) protectAura(32.0D, 5000L);
            if (this.tickCount % 100 == 0) {
                strikeNearest(32.0D, true);
                breakAnchors(32.0D);
            }
            if (this.tickCount % 40 == 0) followOwner();
            if (this.tickCount > 3600) this.discard();
        } else if (this.mode == Mode.TABLE_COLOSSUS) {
            if (this.tickCount % 20 == 0) protectAura(24.0D, 5000L);
            if (this.tickCount % 60 == 0) report("守表：" + EntityAddProbe.line());
            if (this.tickCount > 2400) this.discard();
        } else if (this.mode == Mode.TIME_WORM && this.tickCount % 20 == 0) {
            timeWorm();
            if (this.tickCount > 1200) this.discard();
        } else if (this.mode == Mode.MIRROR_ENVOY && this.tickCount > 1200) {
            this.discard();
        } else if (this.mode == Mode.CAUSAL_DRAGON && this.tickCount % 40 == 0) {
            report("因果龙：血=" + this.getHealth() + "（记录型 Boss，不主动攻击）");
        } else if (this.mode == Mode.CONTAINMENT_WARDEN) {
            if (this.tickCount % 20 == 0) containNearest();
            if (this.tickCount > 2400) this.discard();
        } else if (this.mode == Mode.WORLD_SAPLING) {
            if (this.tickCount % 20 == 0) protectAura(16.0D, 5000L);
            if (this.tickCount > 2400) this.discard();
        } else if (this.mode == Mode.CAUSAL_DRAGON_PRIME) {
            if (this.tickCount % 40 == 0) report("因果龙·完全体：血=" + this.getHealth() + "（记录/阶段占位）");
            if (this.tickCount > 3600) this.discard();
        } else if (this.mode == Mode.TIME_DEVOURER) {
            if (this.tickCount % 20 == 0) devour();
            if (this.tickCount > 1800) this.discard();
        } else if (this.mode == Mode.ANCHOR_HIVE) {
            if (this.tickCount % 100 == 0) spawnMinion(ResearchMob.Mode.ANCHOR_EATER);
            if (this.tickCount > 2400) this.discard();
        } else if (this.mode == Mode.NULLIFIER_GOD) {
            if (this.tickCount % 20 == 0) protectAura(48.0D, 8000L);
            if (this.tickCount % 100 == 0) strikeNearest(48.0D, true);
            if (this.tickCount % 200 == 0) {
                chainStrike(48.0D, 3);
                breakAnchors(48.0D);
            }
            if (this.tickCount % 40 == 0) followOwner();
            if (!this.phaseTriggered && this.getHealth() <= this.getMaxHealth() * 0.5F) {
                this.phaseTriggered = true;
                spawnPrime(2);
                report("归零兽·神：50% 阶段，召唤 2 只完全体");
            }
            if (this.tickCount > 6000) this.discard();
        } else if (this.mode == Mode.MIRROR_LEGION && this.tickCount > 1200) {
            this.discard();
        }
    }

    private void eatAnchor() {
        // 通用手段：只对最近的敌对活体目标走处决链，不反射第三方对象的 owner()/kill()/id()。
        if (strikeNearest(32.0D, true)) {
            report("噬锚：已按通用处决链处理最近目标");
        }
    }

    private ServerPlayer ownerPlayer() {
        try {
            if (this.ownerUUID == null) return null;
            MinecraftServer srv = this.getServer();
            return srv == null ? null : srv.getPlayerList().getPlayer(this.ownerUUID);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean hostile(Entity e, ServerPlayer owner) {
        if (e == null || e == this || !(e instanceof net.minecraft.world.entity.LivingEntity)) return false;
        if (e.getClass().getName().startsWith("com.terminalbane")) return false;
        if (e instanceof Player p) {
            if (owner != null && (p == owner || (p.getTeam() != null && p.getTeam() == owner.getTeam()))) {
                return false;
            }
        }
        return true;
    }

    private boolean strikeNearest(double radius, boolean lethal) {
        if (!(this.level() instanceof ServerLevel sl)) return false;
        ServerPlayer owner = ownerPlayer();
        net.minecraft.world.entity.LivingEntity best = null;
        double bestD = radius * radius;
        for (Entity e : sl.getEntities().getAll()) {
            if (!hostile(e, owner)) continue;
            double d = e.distanceToSqr(this);
            if (d < bestD) {
                bestD = d;
                best = (net.minecraft.world.entity.LivingEntity) e;
            }
        }
        if (best == null) return false;
        try {
            if (lethal && owner != null) {
                KillContext.nextTrigger("mob"); // 【修1131】标注出手来源
                BaneCore.execute(best, owner);
            } else {
                best.hurt(this.damageSources().mobAttack(this), 200.0F);
            }
            report("点名：" + best.getType().toShortString() + (lethal ? "（处决链）" : "（重击）"));
        } catch (Throwable ignored) {
            /* 允许：单次点名失败不影响光环 */
        }
        return true;
    }

    private void chainStrike(double radius, int max) {
        for (int i = 0; i < max; i++) {
            if (!strikeNearest(radius, true)) break;
        }
    }

    private void breakAnchors(double radius) {
        // 通用范围处决：快照后对半径内敌对活体目标逐个走处决链，不解析任何第三方隐藏对象。
        if (!(this.level() instanceof ServerLevel sl)) return;
        ServerPlayer owner = ownerPlayer();
        double r2 = radius * radius;
        java.util.List<Entity> snapshot = new java.util.ArrayList<Entity>();
        for (Entity x : sl.getEntities().getAll()) {
            snapshot.add(x);
        }
        int n = 0;
        for (Entity e : snapshot) {
            if (!hostile(e, owner) || e.distanceToSqr(this) > r2
                    || !(e instanceof net.minecraft.world.entity.LivingEntity le)) {
                continue;
            }
            try {
                if (owner != null) {
                    KillContext.nextTrigger("mob");
                    BaneCore.execute(le, owner);
                } else {
                    le.hurt(this.damageSources().mobAttack(this), 200.0F);
                }
                n++;
            } catch (Throwable ignored) {
                /* 允许：单个目标失败不影响其余目标 */
            }
            if (n >= 8) {
                break;
            }
        }
        if (n > 0) {
            report("范围处决：" + n + " 个目标");
        }
    }

    private void followOwner() {
        ServerPlayer owner = ownerPlayer();
        if (owner == null || owner.level() == this.level() && owner.distanceToSqr(this) < 576.0D) return;
        try {
            if (owner.level() instanceof ServerLevel sl) {
                this.teleportTo(sl, owner.getX(), owner.getY(), owner.getZ(),
                        java.util.Set.of(), owner.getYRot(), owner.getXRot());
            }
        } catch (Throwable ignored) {
            /* 允许：传送失败下次再试 */
        }
    }

    private void spawnPrime(int count) {
        if (!(this.level() instanceof ServerLevel sl)) return;
        for (int i = 0; i < count; i++) {
            ResearchMob m = new ResearchMob(TerminalBaneMod.RESEARCH_MOB.get(), sl);
            m.setMode(ResearchMob.Mode.NULLIFIER_PRIME);
            if (this.ownerUUID != null) m.ownerUUID = this.ownerUUID;
            m.moveTo(this.getX() + i - 0.5D, this.getY(), this.getZ() + 1.0D, 0.0F, 0.0F);
            sl.addFreshEntity(m);
        }
    }

    @Override
    public void die(DamageSource source) {
        try {
            ServerPlayer owner = ownerPlayer();
            if (owner != null) {
                int ms = this.mode == Mode.NULLIFIER_GOD ? 30_000 : 12_000;
                com.terminalbane.core.SovereigntySeal.protect(owner, ms);
                report("阵亡护主：" + owner.getName().getString() + " 获得 " + (ms / 1000) + " 秒主权封印");
            }
        } catch (Throwable ignored) {
            /* 允许：护主失败仍正常死亡 */
        }
        super.die(source);
    }

    private void protectAura(double radius, long ms) {
        if (!BaneConfig.nullifierAuraEnabled) return;
        if (!(this.level() instanceof ServerLevel sl)) return;
        ServerPlayer owner = ownerPlayer();
        double r2 = radius * radius;
        int n = 0;
        for (Entity e : sl.getEntities().getAll()) {
            if (e == this || e.distanceToSqr(this) > r2) continue;
            boolean mine = e.getClass().getName().startsWith("com.terminalbane");
            if (e instanceof ServerPlayer sp) {
                mine = owner != null && (sp == owner
                        || (sp.getTeam() != null && sp.getTeam() == owner.getTeam()));
            }
            if (mine) {
                com.terminalbane.core.SovereigntySeal.protect(e, ms);
                n++;
            }
        }
        if (n > 0) report("主权光环：护住 " + n + " 个我方实体");
    }

    private void timeWorm() {
        if (!(this.level() instanceof ServerLevel sl)) return;
        net.minecraft.world.entity.LivingEntity best = null;
        double bestD = 64.0D;
        for (Entity e : sl.getEntities().getAll()) {
            if (!(e instanceof net.minecraft.world.entity.LivingEntity le) || le == this) continue;
            double d = le.distanceToSqr(this);
            if (d < bestD) { bestD = d; best = le; }
        }
        if (best != null) {
            best.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                    net.minecraft.world.effect.MobEffects.MOVEMENT_SLOWDOWN, 60, 2));
            best.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                    net.minecraft.world.effect.MobEffects.WEAKNESS, 60, 1));
            report("时间蠕虫：拖慢 " + best.getType().toShortString());
        }
    }

    private void containNearest() {
        if (!(this.level() instanceof ServerLevel sl)) return;
        double best = 64.0D;
        net.minecraft.world.entity.LivingEntity target = null;
        for (Entity e : sl.getEntities().getAll()) {
            if (!(e instanceof net.minecraft.world.entity.LivingEntity le) || le == this) continue;
            if (e.getClass().getName().startsWith("com.terminalbane") || e instanceof Player) continue;
            double d = e.distanceToSqr(this);
            if (d < best) { best = d; target = le; }
        }
        if (target != null) {
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                    net.minecraft.world.effect.MobEffects.MOVEMENT_SLOWDOWN, 100, 6));
            target.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                    net.minecraft.world.effect.MobEffects.WEAKNESS, 100, 3));
            com.terminalbane.core.SovereigntySeal.protect(target, 5000L);
            report("收容者：压住 " + target.getType().toShortString());
        }
    }

    private void devour() {
        if (!(this.level() instanceof ServerLevel sl)) return;
        int n = 0;
        for (Entity e : sl.getEntities().getAll()) {
            if (!(e instanceof net.minecraft.world.entity.LivingEntity le) || e == this) continue;
            if (le.distanceToSqr(this) > 256.0D) continue;
            if (e.getClass().getName().startsWith("com.terminalbane") || e instanceof Player) continue;
            le.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                    net.minecraft.world.effect.MobEffects.MOVEMENT_SLOWDOWN, 60, 4));
            n++;
        }
        if (n > 0) report("时间吞噬者：拖慢 " + n + " 个非我方实体");
    }

    private void spawnMinion(ResearchMob.Mode mode) {
        if (!(this.level() instanceof ServerLevel sl)) return;
        ResearchMob m = new ResearchMob(com.terminalbane.TerminalBaneMod.RESEARCH_MOB.get(), sl);
        m.setMode(mode);
        m.moveTo(this.getX() + 1.0D, this.getY(), this.getZ() + 1.0D, 0.0F, 0.0F);
        sl.addFreshEntity(m);
    }

    private void report(String s) {
        try {
            for (Player p : this.level().players()) {
                if (p instanceof ServerPlayer sp && p.distanceToSqr(this) < 144.0D) {
                    sp.displayClientMessage(Component.literal("§5[元设定权柄] §b" + s), false);
                }
            }
        } catch (Throwable ignored) {
            /* 允许：反馈失败不影响行为 */
        }
    }

    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (this.level().isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        if (this.mode == Mode.SCRIBE && player instanceof ServerPlayer sp) {
            sp.displayClientMessage(Component.literal("§5[元设定权柄] §b记录官："
                    + StoreSentinel.summaryLine() + " ｜ " + EntityAddProbe.line()), false);
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString("tbMode", this.mode.name());
        if (this.ownerUUID != null) tag.putUUID("tbOwner", this.ownerUUID);
        tag.putBoolean("tbPhase", this.phaseTriggered);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        try {
            this.setMode(Mode.valueOf(tag.getString("tbMode")));
        } catch (Throwable ignored) {
            this.setMode(Mode.OBSERVER);
        }
        try {
            if (tag.hasUUID("tbOwner")) this.ownerUUID = tag.getUUID("tbOwner");
            this.phaseTriggered = tag.getBoolean("tbPhase");
        } catch (Throwable ignored) {
            /* 允许：旧存档没有 owner/phase */
        }
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    private static String nameOf(Mode mode) {
        return switch (mode) {
            case OBSERVER -> "元设定权柄 · 观测体";
            case ANCHOR_EATER -> "元设定权柄 · 噬锚兽";
            case DECOY -> "元设定权柄 · 替身傀儡";
            case SCRIBE -> "元设定权柄 · 记录官";
            case SILKWORM -> "元设定权柄 · 因果蚕";
            case TABLE_WARDEN -> "元设定权柄 · 守表兽";
            case NULLIFIER_PRIME -> "元设定权柄 · 归零兽·完全体";
            case ANCHOR_EATER_SWARM -> "元设定权柄 · 噬锚兽群";
            case TABLE_COLOSSUS -> "元设定权柄 · 守表巨像";
            case MIRROR_ENVOY -> "元设定权柄 · 镜界使者";
            case TIME_WORM -> "元设定权柄 · 时间蠕虫";
            case CAUSAL_DRAGON -> "元设定权柄 · 因果龙";
            case CONTAINMENT_WARDEN -> "元设定权柄 · 收容者";
            case MIRROR_LEGION -> "元设定权柄 · 镜界军团";
            case WORLD_SAPLING -> "元设定权柄 · 世界树苗";
            case CAUSAL_DRAGON_PRIME -> "元设定权柄 · 因果龙·完全体";
            case TIME_DEVOURER -> "元设定权柄 · 时间吞噬者";
            case ANCHOR_HIVE -> "元设定权柄 · 噬锚母巢";
            case NULLIFIER_GOD -> "元设定权柄 · 归零兽·神";
        };
    }
}
