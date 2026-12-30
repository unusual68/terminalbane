package com.terminalbane.core;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 【修1016 · klass 指纹巡检】只做两件事：**看**和**留证**，不改类。
 *
 * <p>为什么不"换回去"：对手把我们的 `OwnedFakePlayer` 换成 `ServerPlayer` 是往**简单**方向换（安全），
 * 我们反向换回子类会缺字段（`FakePlayer` 的连接/背包），换回去等于自造 NPE。正确做法是
 * **让身份判据不依赖类**（{@link Identity} + {@link FakeHolderSpawner#registeredKind}），
 * 巡检只负责"把换类这件事记下来"。
 */
public final class ClassPatrol {

    private static int counter;
    private static final Set<String> REPORTED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private ClassPatrol() {
    }

    /** 由 GuardTicker 每 tick 驱动，内部 40 次≈4 秒一次。 */
    public static void tick(MinecraftServer server) {
        try {
            if (++counter % 40 != 0 || server == null) {
                return;
            }
            // ① 我方假人：登记表认得，但类已经不是 OwnedFakePlayer ⇒ 被换过
            Set<Integer> seen = new HashSet<Integer>();
            for (ServerPlayer sp : FakeHolderSpawner.allRegistered()) {
                if (sp == null || !seen.add(Integer.valueOf(sp.getId()))) {
                    continue;
                }
                Class<?> c = sp.getClass();
                if (c == com.terminalbane.core.OwnedFakePlayer.class) {
                    continue;
                }
                String key = "fake:" + sp.getUUID() + ":" + c.getName();
                if (REPORTED.add(key)) {
                    GuardEvents.reportThrottled("classPatrol:" + key,
                            "§5[元设定权柄] §e【修1016】我方假人类被换："
                                    + sp.getName().getString() + "｜class=" + c.getName()
                                    + "｜身份按登记表接管（护体/开背包不受影响）");
                    ActionLedger.record("classPatrol", "假人换类 " + c.getName() + "｜" + sp.getUUID());
                }
            }
            // ② 真人：玩家列表里类不是 ServerPlayer ⇒ 有人把真人换成了别的类
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                if (sp == null) {
                    continue;
                }
                Class<?> c = sp.getClass();
                if (c == ServerPlayer.class || c == com.terminalbane.core.OwnedFakePlayer.class) {
                    continue;
                }
                String key = "real:" + sp.getUUID() + ":" + c.getName();
                if (REPORTED.add(key)) {
                    GuardEvents.reportThrottled("classPatrol:" + key,
                            "§5[元设定权柄] §c【修1016】真人玩家类异常：" + sp.getName().getString()
                                    + "｜class=" + c.getName() + "（按 UUID/档案继续当真人处理）");
                    ActionLedger.record("classPatrol", "真人换类 " + c.getName() + "｜" + sp.getUUID());
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("ClassPatrol.tick", t);
        }
    }

    public static String line() {
        return "类巡检=已报" + REPORTED.size();
    }
}
