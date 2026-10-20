package com.terminalbane.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * 【修487 · 车24】**强制生成通道**：绕过被“变空气”的物品使用链。
 *
 * <p><b>为什么要它</b>（2026-09-27 23:39~23:40 局实证）：
 * 手持 spawn egg 右键**放不出生物**，而同局日志给出三条硬线索：
 * <ol>
 *   <li>服务端侧压根没生成：`[Artemis 巡检] 心跳：实体总数 1`（整局恒为 1＝只有玩家）；</li>
 *   <li>双端物品栏不同步：`[修263 双端对账] 不同步 1 槽（3: 服务端=空 / 客户端=supersteve:super_steve_spawn_egg）`
 *       ⇒ **服务端手里是空的**，走原版 use 链等于空手；</li>
 *   <li>它那套开关全开：`[Artemis 彻底拦截] 动态拦截所有代码→空气`、`[Artemis 全面拦截]总开关=开启`、
 *       `[Artemis 线程拦截]/[反射UNSAFE拦截]`、`[Artemis 防御模式] HUD全隐藏+第三方GUI拦截`（配置里
 *       `wrapall/allreturn/megaint/totalint/threadint/reflectstrip` 皆“开”）。</li>
 * </ol>
 *
 * <p><b>本通道怎么做</b>：不碰原版 use 链 —— 在**客户端**读手持物品，解析出它对应的
 * {@link EntityType}（先按 {@link SpawnEggItem#byId(EntityType)} 反查，再退化为按注册名去 `_spawn_egg` 查实体注册表），
 * 然后**直接在单机服务端 `ServerLevel.addFreshEntity`**（FCL 单机＝客户端与服务端同进程）。
 *
 * <p>诚实边界：① 只在**单机集成服务器**存在时生效（`Minecraft.getSingleplayerServer()` 为空则不做）；
 * ② 只认“蛋类”物品（解析不出实体类型就完全不动，不干扰其它物品使用）；③ 防连点 250ms；
 * ④ 生成位置优先用准星指向的方块面上方一格，否则玩家视线前方 2 格；⑤ 全程 try/catch，绝不因本通道崩游戏。
 */
@OnlyIn(Dist.CLIENT)
public final class ForceSpawnClient {

    private static volatile long lastMs = 0L;

    private ForceSpawnClient() {
    }

    /**
     * 由输入钩子调用（右键/使用键按下）。返回 true＝已发起强制生成（调用方可将原路径取消，避免双生成）。
     */
    public static boolean trySpawn(ItemStack stack) {
        try {
            // 【车45AV · 修544】★强制生成通道已停用（用户点名「之前的强制放出生物不要了」）★
            // 要临时启用：terminalbane.properties 里 forceSpawnRescue=true
            if (!com.terminalbane.core.BaneConfig.forceSpawnRescue) {
                return false;
            }
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            if (now - lastMs < 250L) {
                return false;
            }
            EntityType<?> type = resolveType(stack);
            if (type == null) {
                return false;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return false;
            }
            final MinecraftServer srv = mc.getSingleplayerServer();
            if (srv == null) {
                report("单机服务端不在（跳过）");
                return false;
            }
            final Vec3 pos = spawnPos(mc);
            final float yaw = mc.player == null ? 0f : mc.player.getYRot();
            lastMs = now;
            srv.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        ServerLevel lvl = srv.overworld();
                        Entity ent = type.create(lvl);
                        if (ent == null) {
                            report("创建失败：type=" + type);
                            return;
                        }
                        ent.moveTo(pos.x, pos.y, pos.z, yaw, 0f);
                        boolean ok = lvl.addFreshEntity(ent);
                        report("已生成 " + id(type) + " @ (" + ((int) pos.x) + "," + ((int) pos.y) + ","
                                + ((int) pos.z) + ") addFreshEntity=" + ok + "（绕过 use 链）");
                    } catch (Throwable t) {
                        report("服务端生成异常：" + t);
                    }
                }
            });
            return true;
        } catch (Throwable t) {
            report("异常：" + t);
            return false;
        }
    }

    /**
     * 解析手持物品对应的实体类型。
     * ① 用 {@link SpawnEggItem#byId(net.minecraft.world.entity.EntityType)} 反查（对模组蛋同样有效）；
     * ② 退化：按物品注册名去掉 {@code _spawn_egg} 后缀查实体注册表。
     */
    private static EntityType<?> resolveType(ItemStack stack) {
        try {
            for (EntityType<?> t : BuiltInRegistries.ENTITY_TYPE) {
                try {
                    if (SpawnEggItem.byId(t) == stack.getItem()) {
                        return t;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (id != null && id.getPath().endsWith("_spawn_egg")) {
                String base = id.getPath().substring(0, id.getPath().length() - "_spawn_egg".length());
                EntityType<?> t = BuiltInRegistries.ENTITY_TYPE.get(new ResourceLocation(id.getNamespace(), base));
                if (t != null) {
                    return t;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 生成点：准星指向的方块面上方一格；否则玩家视线前方 2 格。 */
    private static Vec3 spawnPos(Minecraft mc) {
        try {
            if (mc.player != null) {
                HitResult hit = mc.hitResult;
                if (hit != null && hit.getType() == HitResult.Type.BLOCK) {
                    BlockHitResult b = (BlockHitResult) hit;
                    BlockPos p = b.getBlockPos().relative(b.getDirection());
                    return new Vec3(p.getX() + 0.5, p.getY(), p.getZ() + 0.5);
                }
                Vec3 look = mc.player.getLookAngle();
                Vec3 p = mc.player.position().add(look.scale(2.0));
                return new Vec3(p.x, mc.player.getY() + 0.2, p.z);
            }
        } catch (Throwable ignored) {
        }
        return new Vec3(0.0, 64.0, 0.0);
    }

    private static String id(EntityType<?> t) {
        try {
            ResourceLocation k = BuiltInRegistries.ENTITY_TYPE.getKey(t);
            return k == null ? String.valueOf(t) : k.toString();
        } catch (Throwable ignored) {
            return String.valueOf(t);
        }
    }

    private static void report(String msg) {
        try {
            com.terminalbane.core.GuardEvents.report("[修487 强制生成] " + msg);
        } catch (Throwable ignored) {
        }
    }
}