package com.terminalbane.core;

import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.entity.living.LivingDeathEvent;

/**
 * 【修834】假玩家死亡后**不重生、立刻摘除**（回答问题："假玩家死了会不会重生？"）。
 *
 * <p>为什么会卡：假玩家是 `ServerPlayer`，但没有真实连接。
 * 它的 `die()` 会把它置为死亡态（`deathTime` 一直涨），而"重生"要客户端发 respawn 包 ——
 * **假玩家永远发不出来**，于是尸体会一直躺在世界里，`SPAWNED` 表也留着一个死 UUID
 * （`/tbk fake info` 会把它当成"还在场"的假玩家列出来）。
 *
 * <p>做法：监听 `LivingDeathEvent`，若目标是我方假玩家 ⇒ 走 {@link FakeHolderSpawner#remove}
 * 立刻摘除 + 清表 + 记台账。这样"死了就没了，不会重生也不会留尸"。
 */
public final class FakeHolderDeathGuard {

    private FakeHolderDeathGuard() {
    }

    /** 【修864】裸靶子的摘除：直接 discard + 从玩家列表摘掉 + 清表（它不在 SPAWNED 里）。 */
    private static boolean discardBare(ServerPlayer sp) {
        try {
            sp.discard();
            boolean removed = sp.isRemoved();
            // 【修894】★光 discard 不够：必须同时从玩家列表摘掉★
            //   17:25 那局实测：靶子被打死后 `[修890] isRemoved=true` 明明成立，
            //   但 `PlayerAnchor.tick` 每 tick 仍会遍历 PlayerList 看到这个尸体 ⇒
            //   ①anchor() 把它当真人、把类换回原版（OwnedFakePlayer 的 hurt/remove 覆写全丢）
            //   ②ensureStoredForRealPlayer() 把它塞回实体段容器
            //   ⇒ 尸体永久挂在 `/forge entity list`，玩家看到"还有一只"。
            try {
                net.minecraft.server.MinecraftServer srv = sp.getServer();
                if (srv != null) {
                    srv.getPlayerList().remove(sp);
                }
            } catch (Throwable ignored) {
                /* 允许：列表摘除失败还有下面的清表与逐出兜底 */
            }
            FakeHolderSpawner.forgetBare(sp.getUUID());
            return removed || sp.isRemoved();
        } catch (Throwable t) {
            return false;
        }
    }

    @net.minecraftforge.eventbus.api.SubscribeEvent
    public static void onDeath(LivingDeathEvent event) {
        try {
            if (!(event.getEntity() instanceof ServerPlayer sp)) {
                return;
            }
            // 【修864】裸靶子不走 isOurs（它已经不算"我方假玩家"），单独判
            boolean bare = FakeHolderSpawner.isBareStrict(sp);
            if (!bare && !FakeHolderSpawner.isOurs(sp)) {
                return;
            }
            String name = sp.getName().getString();
            boolean removed = bare ? discardBare(sp) : FakeHolderSpawner.remove(sp);
            ActionLedger.record("修834 假玩家死亡",
                    name + " 已死亡 ⇒ " + (removed ? "已摘除（不会重生、不留尸体）" : "摘除失败（等下一轮巡检）"));
            GuardEvents.reportThrottled("fakeHolderDeath",
                    "假玩家 " + name + " 死亡，已按「不重生」处理");
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderDeathGuard.onDeath", t);
        }
    }
}
