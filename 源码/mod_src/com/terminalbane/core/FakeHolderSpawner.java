package com.terminalbane.core;

import com.terminalbane.entity.FakeHolder;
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
    /** 【2026-10-21】玩家外观的实体假人（FakeHolder）也要纳入「移除全部假玩家」。 */
    private static final Map<UUID, FakeHolder> SPAWNED_VISUAL = new ConcurrentHashMap<UUID, FakeHolder>();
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
                fp.setItemInHand(InteractionHand.MAIN_HAND, fakeSword());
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

    /** 登记玩家外观的实体假人（BanePages 生成后调用；旧版没登记 ⇒ 「移除全部假玩家」清不到）。 */
    public static void trackVisual(FakeHolder fh) {
        try {
            if (fh != null) {
                SPAWNED_VISUAL.put(fh.getUUID(), fh);
            }
        } catch (Throwable ignored) {
            /* 允许：登记失败最多清不到这个假人，不影响生成 */
        }
    }

    /** 给假玩家手里的剑打标记：只清"假玩家掉的剑"，不碰玩家自己丢的剑。 */
    public static ItemStack fakeSword() {
        ItemStack st = new ItemStack(com.terminalbane.TerminalBaneMod.BANE_SWORD.get());
        try {
            st.getOrCreateTag().putBoolean("terminalbane_fake_holder", true);
        } catch (Throwable ignored) {
            /* 允许：NBT 打标失败不影响生成 */
        }
        return st;
    }

    /** 在**服务端线程**清全部假玩家（UI 从客户端线程调用时用这个，避免跨线程 discard）。 */
    public static void removeAllAsync() {
        try {
            net.minecraft.server.MinecraftServer srv =
                    net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            if (srv != null) {
                srv.execute(FakeHolderSpawner::removeAll);
                return;
            }
        } catch (Throwable ignored) {
            /* 允许：拿不到服务端就退回当前线程清理 */
        }
        removeAll();
    }

    /** 移除所有通过本功能生成的假玩家（含玩家外观的 FakeHolder 与标记过的掉剑）。 */
    public static int removeAll() {
        int n = 0;
        try {
            // ① 玩家外观的实体假人（旧版漏掉的正是这一批）
            for (FakeHolder fh : SPAWNED_VISUAL.values()) {
                try {
                    if (fh != null && !fh.isRemoved()) {
                        fh.discard();
                        n++;
                    }
                } catch (Throwable ignored) {
                    /* 允许：单个假人清理失败不阻断其余 */
                }
            }
            SPAWNED_VISUAL.clear();
            // ② 真·假玩家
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
            // ③ 已经掉在地上的「假玩家的剑」：只清带标记的，不碰玩家自己丢的剑
            try {
                net.minecraft.server.MinecraftServer srv =
                        net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                if (srv != null) {
                    for (ServerLevel lv : srv.getAllLevels()) {
                        for (net.minecraft.world.entity.Entity e : StoragePurger.copyAll(lv.getAllEntities())) {
                            if (e instanceof FakeHolder fh && !fh.isRemoved()) {
                                // 旧版生成、没进 SPAWNED_VISUAL 的假人也一并清掉
                                fh.discard();
                                n++;
                            } else if (e instanceof net.minecraft.world.entity.item.ItemEntity ie && isFakeSword(ie.getItem())) {
                                ie.discard();
                                n++;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                /* 允许：清掉落物失败不影响已清的假玩家 */
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    private static boolean isFakeSword(ItemStack st) {
        try {
            return st != null && !st.isEmpty() && st.hasTag()
                    && st.getTag().getBoolean("terminalbane_fake_holder");
        } catch (Throwable t) {
            return false;
        }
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
        return "假玩家=生成" + SPAWN_COUNT.get() + "/在册" + SPAWNED.size()
                + "/外观" + SPAWNED_VISUAL.size();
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
