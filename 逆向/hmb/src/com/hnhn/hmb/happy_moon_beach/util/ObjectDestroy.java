/*
 * Decompiled with CFR 0.152.
 */
package com.hnhn.hmb.happy_moon_beach.util;

import com.hnhn.hmb.happy_moon_beach.entity.RainbowLightningEntity;
import com.hnhn.hmb.happy_moon_beach.init.Entities;
import com.hnhn.hmb.happy_moon_beach.init.Items;
import com.hnhn.hmb.happy_moon_beach.item.HMBItem;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.EntityEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.EntityTeleportEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingExperienceDropEvent;
import net.minecraftforge.event.entity.living.LivingHealEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.living.LivingKnockBackEvent;
import net.minecraftforge.event.entity.living.LootingLevelEvent;
import net.minecraftforge.eventbus.api.Event;
import org.apache.commons.lang3.reflect.FieldUtils;

public final class ObjectDestroy {
    private static final float f = Float.MAX_VALUE;
    private static final double DO = -999.0;
    private static final UUID MyUUID = UUID.fromString("00000000-0000-0000-0000-000000000000");
    private static final CompoundTag tag = new CompoundTag();
    private static final ListTag list = new ListTag();
    private static final Entity.RemovalReason DI = Entity.RemovalReason.DISCARDED;

    public static void doInteract(Player player, Entity entity2) {
        if (player != null) {
            if (entity2 != null) {
                ObjectDestroy.interactWithNow(entity2);
            } else {
                int n = new Random().nextInt(7, 20);
                Level level = player.m_9236_();
                Vec3 vec3 = player.m_20182_();
                AABB aABB = new AABB(vec3.f_82479_ - (double)n, vec3.f_82480_ - (double)n, vec3.f_82481_ - (double)n, vec3.f_82479_ + (double)n, vec3.f_82480_ + (double)n, vec3.f_82481_ + (double)n);
                HashSet hashSet = new HashSet();
                List list = level.m_6443_(Entity.class, aABB, entity -> entity != player);
                hashSet.addAll(list);
                hashSet.remove(player);
                for (Entity entity3 : hashSet) {
                    ObjectDestroy.interactWithNow(entity3);
                }
            }
        }
    }

    private static void interactWithNow(Entity entity) {
        ServerLevel serverLevel;
        if (ObjectDestroy.shouldNotAttack(entity)) {
            return;
        }
        Level level = entity.m_9236_();
        DamageSource damageSource = level.m_269111_().m_287172_();
        int n = entity.m_19879_();
        for (int i = 0; i < new Random().nextInt(5, 7); ++i) {
            if (!(level instanceof ServerLevel)) continue;
            serverLevel = (ServerLevel)level;
            ((EntityType)Entities.RAINBOW_LIGHTNING.get()).m_262496_(serverLevel, BlockPos.m_274561_((double)entity.m_20185_(), (double)entity.m_20186_(), (double)entity.m_20189_()), MobSpawnType.MOB_SUMMONED);
        }
        if (entity instanceof LivingEntity) {
            serverLevel = (LivingEntity)entity;
            serverLevel.f_20919_ = 0;
            serverLevel.f_20916_ = 0;
            serverLevel.m_21153_(0.0f);
            if (serverLevel.m_21051_(Attributes.f_22276_) != null) {
                serverLevel.m_21051_(Attributes.f_22276_).m_22100_(0.0);
            }
            serverLevel.m_21219_();
            serverLevel.m_147244_(true);
            serverLevel.m_5796_();
            serverLevel.m_147240_(12.0, 12.0, 12.0);
            serverLevel.m_6053_(12.0f);
            if (serverLevel instanceof Player) {
                LocalPlayer localPlayer;
                Player player = (Player)serverLevel;
                player.m_150109_().m_6211_();
                player.setForcedPose(Pose.DYING);
                player.m_150110_().f_35934_ = false;
                player.m_6885_();
                if (player instanceof LocalPlayer) {
                    localPlayer = (LocalPlayer)player;
                    localPlayer.m_108711_(true);
                    localPlayer.m_108760_(0.0f);
                    localPlayer.m_108644_(0.0f, 0, 0);
                }
                if (player instanceof ServerPlayer) {
                    localPlayer = (ServerPlayer)player;
                    localPlayer.m_143403_(GameType.SURVIVAL);
                    localPlayer.f_8944_ = false;
                    localPlayer.f_8940_ = 0;
                    localPlayer.f_8943_ = 0;
                    localPlayer.m_8098_();
                    if (level instanceof ServerLevel) {
                        ServerLevel serverLevel2 = (ServerLevel)level;
                        serverLevel2.m_5503_((Packet)new ClientboundSetHealthPacket(0.0f, 0, 0.0f));
                        serverLevel2.m_5503_((Packet)new ClientboundSetExperiencePacket(0.0f, 0, 0));
                        serverLevel2.m_143261_((ServerPlayer)localPlayer, DI);
                    }
                }
            } else {
                serverLevel.m_6667_(damageSource);
            }
            ObjectDestroy.forgePostAll(() -> ObjectDestroy.lambda$interactWithNow$1((LivingEntity)serverLevel, damageSource), () -> ObjectDestroy.lambda$interactWithNow$2((LivingEntity)serverLevel), () -> ObjectDestroy.lambda$interactWithNow$3((LivingEntity)serverLevel), () -> ObjectDestroy.lambda$interactWithNow$4((LivingEntity)serverLevel), () -> ObjectDestroy.lambda$interactWithNow$5((LivingEntity)serverLevel, damageSource), () -> ObjectDestroy.lambda$interactWithNow$6((LivingEntity)serverLevel, damageSource), () -> ObjectDestroy.lambda$interactWithNow$7((LivingEntity)serverLevel, damageSource), () -> ObjectDestroy.lambda$interactWithNow$8((LivingEntity)serverLevel, damageSource));
        }
        if (level instanceof ServerLevel) {
            serverLevel = (ServerLevel)level;
            serverLevel.m_7726_().m_8443_(entity);
            entity.m_146870_();
            serverLevel.m_269196_(entity, damageSource);
            serverLevel.m_7605_(entity, (byte)3);
            entity.m_142687_(DI);
            entity.m_142467_(DI);
        }
        if (level instanceof ClientLevel) {
            serverLevel = (ClientLevel)level;
            entity.m_142036_();
            serverLevel.m_171642_(entity.m_19879_(), DI);
            serverLevel.m_6580_(0);
        }
        entity.m_20197_().forEach(Entity::m_8127_);
        entity.m_6842_(true);
        entity.canUpdate(false);
        entity.m_20124_(Pose.DYING);
        entity.m_6469_(damageSource, Float.MAX_VALUE);
        entity.m_142535_(Float.MAX_VALUE, Float.MAX_VALUE, damageSource);
        entity.m_6074_();
        entity.m_269138_(damageSource);
        entity.m_20340_(false);
        entity.m_20225_(true);
        entity.m_20324_(-999.0, -999.0, -999.0);
        entity.onRemovedFromWorld();
        entity.m_146915_(false);
        entity.m_20331_(false);
        entity.invalidateCaps();
        entity.m_146850_(GameEvent.f_223707_);
        ObjectDestroy.forgePostAll(() -> new EntityEvent.EnteringSection(entity, SectionPos.m_175568_((BlockPos)entity.m_20183_()), SectionPos.m_175568_((BlockPos)new BlockPos(-999, -999, -999))), () -> new EntityTeleportEvent(entity, -999.0, -999.0, -999.0), () -> new EntityLeaveLevelEvent(entity, level));
    }

    private static void killData(Entity entity) {
        block43: {
            if (ObjectDestroy.shouldNotAttack(entity)) {
                return;
            }
            try {
                Object object;
                CompoundTag compoundTag;
                FieldUtils.writeField((Object)entity, (String)"isAddedToWorld", (Object)false, (boolean)true);
                FieldUtils.writeField((Object)entity, (String)"canUpdate", (Object)false, (boolean)true);
                FieldUtils.writeField((Object)entity, (String)"valid", (Object)false, (boolean)true);
                FieldUtils.writeField((Object)entity, (String)"initialized", (Object)false, (boolean)true);
                FieldUtils.writeField((Object)entity, (String)"isLazy", (Object)false, (boolean)true);
                for (Object object2 : compoundTag = entity.getClass().getDeclaredFields()) {
                    ((Field)object2).setAccessible(true);
                    int n = ((Field)object2).getModifiers();
                    if (Modifier.isFinal(n)) continue;
                    Class<?> clazz = ((Field)object2).getType();
                    object = Modifier.isStatic(n) ? null : entity;
                    try {
                        Iterable iterable;
                        if (clazz == Boolean.TYPE) {
                            ((Field)object2).setBoolean(object, false);
                            continue;
                        }
                        if (clazz == Byte.TYPE) {
                            ((Field)object2).setByte(object, (byte)0);
                            continue;
                        }
                        if (clazz == Short.TYPE) {
                            ((Field)object2).setShort(object, (short)0);
                            continue;
                        }
                        if (clazz == Integer.TYPE) {
                            ((Field)object2).setInt(object, 0);
                            continue;
                        }
                        if (clazz == Long.TYPE) {
                            ((Field)object2).setLong(object, 0L);
                            continue;
                        }
                        if (clazz == Float.TYPE) {
                            ((Field)object2).setFloat(object, 0.0f);
                            continue;
                        }
                        if (clazz == Double.TYPE) {
                            ((Field)object2).setDouble(object, 0.0);
                            continue;
                        }
                        if (clazz == Boolean.class) {
                            ((Field)object2).set(object, Boolean.FALSE);
                            continue;
                        }
                        if (clazz == Byte.class) {
                            ((Field)object2).set(object, (byte)0);
                            continue;
                        }
                        if (clazz == Short.class) {
                            ((Field)object2).set(object, (short)0);
                            continue;
                        }
                        if (clazz == Integer.class) {
                            ((Field)object2).set(object, 0);
                            continue;
                        }
                        if (clazz == Long.class) {
                            ((Field)object2).set(object, 0L);
                            continue;
                        }
                        if (clazz == Float.class) {
                            ((Field)object2).set(object, Float.valueOf(0.0f));
                            continue;
                        }
                        if (clazz == Double.class) {
                            ((Field)object2).set(object, 0.0);
                            continue;
                        }
                        if (Collection.class.isAssignableFrom(clazz)) {
                            iterable = (Collection)((Field)object2).get(object);
                            if (iterable == null) continue;
                            iterable.clear();
                            continue;
                        }
                        if (!Iterable.class.isAssignableFrom(clazz) || (iterable = (Iterable)((Field)object2).get(object)) == null) continue;
                        Iterator iterator = iterable.iterator();
                        while (iterator.hasNext()) {
                            iterator.next();
                            try {
                                iterator.remove();
                            }
                            catch (Throwable throwable) {}
                        }
                    }
                    catch (Throwable throwable) {
                        throwable.printStackTrace();
                    }
                }
                try {
                    CompoundTag compoundTag2 = new CompoundTag();
                    entity.m_20240_(compoundTag2);
                    CompoundTag compoundTag3 = new CompoundTag();
                    for (Object object2 : compoundTag2.m_128431_()) {
                        Tag tag = compoundTag2.m_128423_((String)object2);
                        if (tag == null) continue;
                        byte by = tag.m_7060_();
                        object = ((String)object2).toLowerCase();
                        if ((((String)object).contains("health") || ((String)object).contains("armor")) && (by == 4 || by == 5 || by == 6 || by == 3)) {
                            if (by == 5) {
                                compoundTag3.m_128350_((String)object2, 0.0f);
                                continue;
                            }
                            if (by == 6) {
                                compoundTag3.m_128347_((String)object2, 0.0);
                                continue;
                            }
                            if (by == 4) {
                                compoundTag3.m_128356_((String)object2, 0L);
                                continue;
                            }
                            compoundTag3.m_128405_((String)object2, 0);
                            continue;
                        }
                        if ((((String)object).contains("pos") || ((String)object).contains("position")) && (by == 3 || by == 4 || by == 6)) {
                            if (by == 3) {
                                compoundTag3.m_128405_((String)object2, -999);
                                continue;
                            }
                            if (by == 4) {
                                compoundTag3.m_128356_((String)object2, -999L);
                                continue;
                            }
                            compoundTag3.m_128347_((String)object2, -999.0);
                            continue;
                        }
                        if (((String)object).contains("name") && by == 8) {
                            compoundTag3.m_128359_((String)object2, "");
                            continue;
                        }
                        compoundTag3.m_128365_((String)object2, tag.m_6426_());
                    }
                    compoundTag3.m_128379_("CustomNameVisible", false);
                    compoundTag3.m_128379_("Invulnerable", false);
                    compoundTag3.m_128379_("OnGround", false);
                    compoundTag3.m_128379_("Silent", true);
                    compoundTag3.m_128379_("CanUpdate", false);
                    compoundTag3.m_128379_("HasVisualFire", false);
                    compoundTag3.m_128379_("Glowing", false);
                    compoundTag3.m_128379_("HasVisualFire", false);
                    compoundTag3.m_128359_("CustomName", "");
                    compoundTag3.m_128376_("Fire", (short)Short.MAX_VALUE);
                    compoundTag3.m_128376_("Air", (short)Short.MIN_VALUE);
                    compoundTag3.m_128405_("TicksFrozen", Integer.MAX_VALUE);
                    compoundTag3.m_128362_("UUID", MyUUID);
                    ListTag listTag = new ListTag();
                    for (int i = 0; i < 3; ++i) {
                        listTag.add((Object)DoubleTag.m_128500_((double)-999.0));
                    }
                    compoundTag3.m_128365_("Pos", (Tag)listTag);
                    compoundTag3.m_128359_("id", "0");
                    compoundTag3.m_128365_("ForgeCaps", (Tag)compoundTag3);
                    compoundTag3.m_128365_("ForgeData", (Tag)compoundTag3);
                    compoundTag3.m_128365_("Tags", (Tag)list);
                    compoundTag3.m_128365_("Passengers", (Tag)list);
                    if (entity instanceof LivingEntity) {
                        LivingEntity livingEntity = (LivingEntity)entity;
                        compoundTag3.m_128350_("Health", 0.0f);
                        compoundTag3.m_128376_("HurtTime", (short)Short.MAX_VALUE);
                        compoundTag3.m_128405_("HurtByTimestamp", Integer.MAX_VALUE);
                        compoundTag3.m_128376_("DeathTime", (short)Short.MAX_VALUE);
                        compoundTag3.m_128365_("Attributes", (Tag)list);
                        compoundTag3.m_128350_("AbsorptionAmount", 0.0f);
                        compoundTag3.m_128405_("SleepingX", -999);
                        compoundTag3.m_128405_("SleepingY", -999);
                        compoundTag3.m_128405_("SleepingZ", -999);
                        compoundTag3.m_128365_("ActiveEffects", (Tag)list);
                        compoundTag3.m_128365_("Brain", (Tag)compoundTag3);
                        compoundTag3.m_128473_("Team");
                        compoundTag3.m_128379_("FallFlying", false);
                        if (livingEntity instanceof Mob) {
                            Mob mob = (Mob)livingEntity;
                            compoundTag3.m_128379_("CanPickUpLoot", false);
                            compoundTag3.m_128379_("PersistenceRequired", false);
                            compoundTag3.m_128379_("LeftHanded", true);
                            compoundTag3.m_128379_("NoAI", true);
                            compoundTag3.m_128356_("DeathLootTableSeed", 0L);
                            compoundTag3.m_128365_("ArmorItems", (Tag)list);
                            compoundTag3.m_128365_("HandItems", (Tag)list);
                            compoundTag3.m_128365_("ArmorDropChances", (Tag)list);
                            compoundTag3.m_128365_("HandDropChances", (Tag)list);
                            compoundTag3.m_128365_("Leash", (Tag)compoundTag3);
                            compoundTag3.m_128365_("DeathLootTable", (Tag)compoundTag3);
                            compoundTag3.m_128359_("forge:spawn_type", "");
                            mob.m_20258_(compoundTag3);
                        } else if (livingEntity instanceof Player) {
                            Player player = (Player)livingEntity;
                            compoundTag3.m_128365_("Inventory", (Tag)list);
                            compoundTag3.m_128405_("SelectedItemSlot", 0);
                            compoundTag3.m_128350_("XpP", 0.0f);
                            compoundTag3.m_128405_("XpLevel", 0);
                            compoundTag3.m_128405_("XpTotal", 0);
                            compoundTag3.m_128405_("XpSeed", 0);
                            compoundTag3.m_128405_("Score", 0);
                            compoundTag3.m_128473_("EnderItems");
                            compoundTag3.m_128473_("ShoulderEntityLeft");
                            compoundTag3.m_128473_("ShoulderEntityRight");
                            if (player instanceof ServerPlayer) {
                                object = (ServerPlayer)player;
                                compoundTag3.m_128405_("playerGameType", 0);
                                compoundTag3.m_128405_("previousPlayerGameType", 0);
                                compoundTag3.m_128365_("recipeBook", (Tag)compoundTag3);
                                compoundTag3.m_128473_("enteredNetherPosition");
                                compoundTag3.m_128365_("RootVehicle", (Tag)compoundTag3);
                                compoundTag3.m_128359_("Dimension", "minecraft:overworld");
                                compoundTag3.m_128405_("SpawnX", -999);
                                compoundTag3.m_128405_("SpawnY", -999);
                                compoundTag3.m_128405_("SpawnZ", -999);
                                compoundTag3.m_128379_("SpawnForced", false);
                                compoundTag3.m_128350_("SpawnAngle", -999.0f);
                                compoundTag3.m_128473_("SpawnDimension");
                                compoundTag3.m_128473_("warden_spawn_tracker");
                                compoundTag3.m_128379_("seenCredits", false);
                                object.m_20258_(compoundTag3);
                            } else {
                                player.m_20258_(compoundTag3);
                            }
                        } else {
                            livingEntity.m_20258_(compoundTag3);
                        }
                        break block43;
                    }
                    entity.m_20258_(compoundTag3);
                }
                catch (Exception exception) {
                    exception.printStackTrace();
                }
            }
            catch (Exception exception) {
                exception.printStackTrace();
            }
        }
    }

    private static boolean shouldNotAttack(Entity entity) {
        Player player;
        if (entity == null || entity instanceof ItemFrame || entity instanceof RainbowLightningEntity || entity instanceof ItemEntity || entity instanceof ExperienceOrb) {
            return true;
        }
        return entity instanceof Player && (HMBItem.isP((player = (Player)entity).m_7755_().getString()) || player.m_150109_().m_36063_(new ItemStack((ItemLike)Items.HMB.get())));
    }

    private static void forgePostAll(Supplier<Event> ... supplierArray) {
        if (supplierArray == null) {
            return;
        }
        for (Supplier<Event> supplier : supplierArray) {
            Event event = supplier.get();
            if (event == null) continue;
            MinecraftForge.EVENT_BUS.post(event);
        }
    }

    private static native long objectToAddress(Object var0);

    private static native Map<Class<?>, String> collectAllClass();

    private static native int killEvents(Class<?> var0);

    private static native int initializeAndIntercept(Entity var0);

    private static /* synthetic */ Event lambda$interactWithNow$8(LivingEntity livingEntity, DamageSource damageSource) {
        return new LivingDeathEvent(livingEntity, damageSource);
    }

    private static /* synthetic */ Event lambda$interactWithNow$7(LivingEntity livingEntity, DamageSource damageSource) {
        return new LivingAttackEvent(livingEntity, damageSource, Float.MAX_VALUE);
    }

    private static /* synthetic */ Event lambda$interactWithNow$6(LivingEntity livingEntity, DamageSource damageSource) {
        return new LivingDamageEvent(livingEntity, damageSource, Float.MAX_VALUE);
    }

    private static /* synthetic */ Event lambda$interactWithNow$5(LivingEntity livingEntity, DamageSource damageSource) {
        return new LootingLevelEvent(livingEntity, damageSource, 1);
    }

    private static /* synthetic */ Event lambda$interactWithNow$4(LivingEntity livingEntity) {
        return new LivingKnockBackEvent(livingEntity, 12.0f, 12.0, 12.0);
    }

    private static /* synthetic */ Event lambda$interactWithNow$3(LivingEntity livingEntity) {
        return new LivingHealEvent(livingEntity, Float.NEGATIVE_INFINITY);
    }

    private static /* synthetic */ Event lambda$interactWithNow$2(LivingEntity livingEntity) {
        return new LivingExperienceDropEvent(livingEntity, null, 1);
    }

    private static /* synthetic */ Event lambda$interactWithNow$1(LivingEntity livingEntity, DamageSource damageSource) {
        return new LivingHurtEvent(livingEntity, damageSource, Float.MAX_VALUE);
    }
}

