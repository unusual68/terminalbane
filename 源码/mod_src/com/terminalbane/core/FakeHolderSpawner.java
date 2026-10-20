package com.terminalbane.core;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AW · 2026-10-11】**真·假玩家**（无人操作的 `ServerPlayer`），专供"测试剑的防御"。
 *
 * <p><b>为什么要"真玩家"**：我们整套护体/防御逻辑都是以 **`Player`** 为键的
 * （`HolderWard.active` → `BaneGuard.protectedNow(p)`、`LivingWardMixin`、写血守卫、玩家传送闸、
 * 致命命令按目标拦截……）。用"玩家外形的怪"是测不出这些的 ✗ —— 所以改用 Forge 的
 * {@code FakePlayer}（**它就是 {@code ServerPlayer} 子类**，无人操作、无连接、可被攻击/可持物）。
 *
 * <p>生成时：① 名字 {@code 假·<你的名字>-N}（每次唯一，避免同 UUID 冲突）；
 * ② **手里拿着我方剑**（这样它会自动进入"持剑金身"判定 ⇒ 正好用来测防御）；
 * ③ 血量/无敌按配置；④ 加进所在维度（会被 tick、会被打）。
 *
 * <p>注意：它**不在玩家列表里**，所以**客户端看不见它**（没有联机追踪包）——测防御（服务端语义）
 * 完全够用；想要"能看见"的诱饵请用旧按钮（玩家外观的实体）。
 */
public final class FakeHolderSpawner {

    /** 已生成的假玩家（用来"全部移除"）。 */
    private static final Map<UUID, ServerPlayer> SPAWNED = new ConcurrentHashMap<UUID, ServerPlayer>();
    public static final AtomicLong SPAWN_COUNT = new AtomicLong();

    private FakeHolderSpawner() {
    }

    /**
     * 在 {@code owner} 身边生成一个真·假玩家。
     *
     * @return 生成出来的 ServerPlayer；失败返回 null
     */
    public static ServerPlayer spawn(ServerPlayer owner) {
        try {
            if (owner == null) {
                return null;
            }
            ServerLevel lv = owner.serverLevel();
            if (lv == null) {
                return null;
            }
            long n = SPAWN_COUNT.incrementAndGet();
            String nm = String.valueOf(BaneConfig.fakeHolderName) + owner.getGameProfile().getName() + "-" + n;
            // 名字唯一 ⇒ UUID 也唯一（FakePlayerFactory 以 GameProfile 为键，避免复用同一个假玩家）
            UUID id = UUID.nameUUIDFromBytes(("terminalbane-fakeholder-" + nm).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            com.mojang.authlib.GameProfile profile = new com.mojang.authlib.GameProfile(id, nm);
            net.minecraftforge.common.util.FakePlayer fp =
                    net.minecraftforge.common.util.FakePlayerFactory.get(lv, profile);
            if (fp == null) {
                return null;
            }
            fp.moveTo(owner.getX() + 1.5D, owner.getY(), owner.getZ(), owner.getYRot(), 0.0F);
            // 手里拿我方剑（⇒ 会进入"持剑金身"判定，正好用来测防御）
            try {
                fp.setItemInHand(InteractionHand.MAIN_HAND,
                        new ItemStack(com.terminalbane.TerminalBaneMod.BANE_SWORD.get()));
            } catch (Throwable ignored) {
            }
            try {
                fp.setCustomName(net.minecraft.network.chat.Component.literal("§7" + nm));
                fp.setCustomNameVisible(true);
            } catch (Throwable ignored) {
            }
            try {
                net.minecraft.world.entity.ai.attributes.AttributeInstance hp = fp.getAttribute(
                        net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
                if (hp != null) {
                    hp.setBaseValue((double) BaneConfig.fakeHolderHealth);
                }
                fp.setHealth((float) BaneConfig.fakeHolderHealth);
            } catch (Throwable ignored) {
            }
            try {
                fp.setInvulnerable(BaneConfig.fakeHolderInvulnerable);
            } catch (Throwable ignored) {
            }
            boolean visible = false;
            // 【修626-AX · 2】可见路径：进**玩家列表** ⇒ 服务端会给周围玩家发追踪包 ⇒ 客户端看得见
            try {
                if (BaneConfig.fakeHolderVisible) {
                    visible = joinPlayerList(owner, fp);
                }
            } catch (Throwable t) {
                try {
                    GuardEvents.reportThrottled("fakeHolderVisibleFail",
                            "[修626-AX 假玩家] 入玩家列表失败（退回隐形）：" + t);
                } catch (Throwable ignored) {
                }
            }
            if (!visible) {
                if (!lv.addFreshEntity(fp)) {
                    return null;
                }
            }
            SPAWNED.put(fp.getUUID(), fp);
            try {
                ActionLedger.record("fakeHolder", "生成真·假玩家 " + nm + "（手持我方剑，用于测试防御）");
            } catch (Throwable ignored) {
            }
            return fp;
        } catch (Throwable t) {
            try {
                com.terminalbane.core.GuardEvents.reportThrottled("fakeHolderFail",
                        "[修626-AW 假玩家] 生成失败：" + t);
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    /** 移除所有通过本功能生成的假玩家。 */
    public static int removeAll() {
        int n = 0;
        try {
            for (ServerPlayer sp : SPAWNED.values()) {
                try {
                    if (sp != null && !sp.isRemoved()) {
                        try {
                            net.minecraft.server.MinecraftServer srv = sp.getServer();
                            if (srv != null) {
                                srv.getPlayerList().remove(sp);   // 【修626-AX】从玩家列表摘掉（客户端也会移除）
                            }
                        } catch (Throwable ignored) {
                        }
                        sp.discard();
                        n++;
                    }
                } catch (Throwable ignored) {
                }
            }
            SPAWNED.clear();
        } catch (Throwable ignored) {
        }
        return n;
    }

    /**
     * 【P1 · 2026-10-20】移除**单个**假玩家（自检实弹用完就清）。
     *
     * <p>为什么不能只 `discard()`：`fakeHolderVisible=true` 时假玩家被放进了**玩家列表**，
     * 只 discard 实体不会摘列表项 ⇒ 会留下一个 ghost 玩家（TAB/玩家列表里一直挂着）。
     * 这里与 {@link #removeAll()} 同口径：先 `playerList.remove`，再 `discard`，最后从在册表摘掉。
     */
    public static boolean remove(ServerPlayer sp) {
        try {
            if (sp == null) {
                return false;
            }
            try {
                net.minecraft.server.MinecraftServer srv = sp.getServer();
                if (srv != null) {
                    srv.getPlayerList().remove(sp);
                }
            } catch (Throwable ignored) {
                /* 允许：摘玩家列表失败仍继续 discard（至少实体不会留在世界） */
            }
            try {
                sp.discard();
            } catch (Throwable ignored) {
                /* 允许：实体已被移除 */
            }
            SPAWNED.remove(sp.getUUID());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 一行摘要（体检页/按钮提示）。 */
    public static String line() {
        return "假玩家=生成" + SPAWN_COUNT.get() + "/在册" + SPAWNED.size();
    }

    /** 【修626-AX · 2】把假玩家**正式放进玩家列表**（于是客户端能看见）：假连接 + 丢弃出站包。 */
    private static boolean joinPlayerList(ServerPlayer owner, net.minecraft.server.level.ServerPlayer fp) {
        try {
            net.minecraft.server.MinecraftServer srv = owner.getServer();
            if (srv == null) {
                return false;
            }
            net.minecraft.network.Connection conn =
                    new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
            // 套一个 EmbeddedChannel：channel() 可用（placeNewPlayer 需要），且不会真的发网络
            new io.netty.channel.embedded.EmbeddedChannel(conn);
            FakeConnListener listener = new FakeConnListener(srv, conn, fp);
            fp.connection = listener;
            srv.getPlayerList().placeNewPlayer(conn, fp);
            try {
                ActionLedger.record("fakeHolder", "假玩家已入玩家列表（客户端可见）：" + fp.getGameProfile().getName());
            } catch (Throwable ignored) {
            }
            return true;
        } catch (Throwable t) {
            try {
                GuardEvents.reportThrottled("fakeHolderJoinFail",
                        "[修626-AX 假玩家] placeNewPlayer 失败：" + t);
            } catch (Throwable ignored) {
            }
            return false;
        }
    }
}
