package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

public final class RuntimeSmokeTest {

    private static int pass;
    private static int fail;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("PASS " + name);
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static void resetAll() {
        BaneConfig.removalReplay = true;
        BaneConfig.removalReplayMaxTargets = 256;
        BaneConfig.removalReplayPacketsPerTick = 8;
        RemovalReplay.reset();
        KillStateTable.erased.clear();
        GhostRegistry.ghosts.clear();
        GuardEvents.logs.clear();
        SilentWatch.notes = 0;
        RemovalPacket.SENT.set(0);
        RemovalPacket.SKIPPED.set(0);
    }

    private static Level serverLevel(MinecraftServer s) {
        Level l = new Level();
        l.clientSide = false;
        l.server = s;
        return l;
    }

    private static Entity entity(MinecraftServer s, int id) {
        return new Entity(UUID.randomUUID(), id, serverLevel(s));
    }

    private static boolean firstPacketIs(MinecraftServer s, int index, int... expected) {
        if (index < 0 || index >= s.getPlayerList().sent.size()) {
            return false;
        }
        int[] got = s.getPlayerList().sent.get(index);
        if (got.length != expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if (got[i] != expected[i]) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        // 1) 入口边界：客户端 / 真玩家 / 无服务端 / 配置关闭
        resetAll();
        MinecraftServer s = new MinecraftServer();
        s.tickCount = 100;
        Level client = new Level();
        client.clientSide = true;
        client.server = s;
        check("client:skip", !RemovalReplay.schedule(new Entity(UUID.randomUUID(), 1, client))
                && RemovalReplay.SKIPPED_CLIENT.get() == 1);
        Entity player = entity(s, 2);
        player.realPlayer = true;
        check("player:skip", !RemovalReplay.schedule(player) && RemovalReplay.SKIPPED_PLAYER.get() == 1);
        check("noserver:skip", !RemovalReplay.schedule(new Entity(UUID.randomUUID(), 3, new Level()))
                && RemovalReplay.SKIPPED_NO_SERVER.get() == 1);
        BaneConfig.removalReplay = false;
        check("disabled:skip", !RemovalReplay.schedule(entity(s, 4))
                && RemovalReplay.SKIPPED_DISABLED.get() == 1);
        BaneConfig.removalReplay = true;
        // 【20261227 热修回归】普通实体 getParts()==null（Forge 默认）：不得 NPE，应只登记主实体 id。
        Entity nullParts = entity(s, 5);
        nullParts.partsNull = true;
        long partsFailBefore = RemovalReplay.PARTS_FAILS.get();
        check("nullParts:schedule", RemovalReplay.schedule(nullParts)
                && RemovalReplayTable.size() == 1
                && RemovalReplay.PARTS_FAILS.get() == partsFailBefore
                && RemovalReplay.SCHEDULED.get() == 1);

        // 2) 多部位 id 去重；未进 ERASED/幽灵名单 ⇒ 到期丢弃不重播
        resetAll();
        s = new MinecraftServer();
        s.tickCount = 100;
        UUID u = UUID.randomUUID();
        Entity e = new Entity(u, 10, serverLevel(s));
        e.parts.add(e);
        e.parts.add(new Entity(UUID.randomUUID(), 11, serverLevel(s)));
        e.parts.add(new Entity(UUID.randomUUID(), 12, serverLevel(s)));
        e.parts.add(new Entity(UUID.randomUUID(), 11, serverLevel(s)));
        check("parts:schedule", RemovalReplay.schedule(e) && RemovalReplayTable.size() == 1
                && RemovalReplay.SCHEDULED.get() == 1);
        s.tickCount = 101;
        RemovalReplay.tick(s);
        check("state:dropNoTrack", s.getPlayerList().sent.isEmpty()
                && RemovalReplay.SKIPPED_STATE.get() == 1 && RemovalReplay.REPLAY_PACKETS.get() == 0
                && RemovalReplayTable.size() == 0);

        // 3) 幽灵名单命中：连续节拍重播，状态消失后中途丢弃
        resetAll();
        s = new MinecraftServer();
        s.tickCount = 200;
        UUID ug = UUID.randomUUID();
        Entity g = new Entity(ug, 20, serverLevel(s));
        g.parts.add(new Entity(UUID.randomUUID(), 21, serverLevel(s)));
        g.parts.add(new Entity(UUID.randomUUID(), 22, serverLevel(s)));
        check("ghost:schedule", RemovalReplay.schedule(g));
        GhostRegistry.ghosts.add(ug);
        s.tickCount = 201;
        RemovalReplay.tick(s);
        check("ghost:wave1", firstPacketIs(s, 0, 20, 21, 22)
                && RemovalReplay.REPLAY_PACKETS.get() == 1 && RemovalReplay.SENT.get() == 1);
        s.tickCount = 202;
        RemovalReplay.tick(s);
        check("ghost:wave2", s.getPlayerList().sent.size() == 2 && RemovalReplay.SENT.get() == 2);
        GhostRegistry.ghosts.remove(ug);
        s.tickCount = 203;
        RemovalReplay.tick(s);
        check("ghost:dropMidWay", s.getPlayerList().sent.size() == 2
                && RemovalReplay.SKIPPED_STATE.get() == 1);
        s.tickCount = 204;
        RemovalReplay.tick(s);
        check("ghost:noMore", s.getPlayerList().sent.size() == 2);

        // 4) ERASED 状态命中同样重播
        resetAll();
        s = new MinecraftServer();
        s.tickCount = 250;
        UUID ue = UUID.randomUUID();
        Entity er = new Entity(ue, 30, serverLevel(s));
        check("erased:schedule", RemovalReplay.schedule(er));
        KillStateTable.erased.add(ue);
        s.tickCount = 251;
        RemovalReplay.tick(s);
        check("erased:wave1", firstPacketIs(s, 0, 30) && RemovalReplay.SENT.get() == 1);

        // 5) 每 tick 包预算：预选按到期顺序，被保留的下 tick 优先补发
        resetAll();
        s = new MinecraftServer();
        s.tickCount = 400;
        BaneConfig.removalReplayPacketsPerTick = 1;
        UUID ua = UUID.randomUUID();
        UUID ub = UUID.randomUUID();
        Entity a = new Entity(ua, 40, serverLevel(s));
        Entity b = new Entity(ub, 41, serverLevel(s));
        check("budget:schedule", RemovalReplay.schedule(a) && RemovalReplay.schedule(b));
        GhostRegistry.ghosts.add(ua);
        GhostRegistry.ghosts.add(ub);
        s.tickCount = 401;
        RemovalReplay.tick(s);
        check("budget:onePerTick", s.getPlayerList().sent.size() == 1 && firstPacketIs(s, 0, 40));
        s.tickCount = 402;
        RemovalReplay.tick(s);
        check("budget:secondNext", s.getPlayerList().sent.size() == 2 && firstPacketIs(s, 1, 41));

        // 6) 单目标一次到期超整 tick 预算：128 分片一次发完，不饿死
        resetAll();
        s = new MinecraftServer();
        s.tickCount = 500;
        BaneConfig.removalReplayPacketsPerTick = 1;
        UUID ubg = UUID.randomUUID();
        Entity big = new Entity(ubg, 500, serverLevel(s));
        for (int i = 1; i < 300; i++) {
            big.parts.add(new Entity(UUID.randomUUID(), 500 + i, serverLevel(s)));
        }
        check("chunked:schedule", RemovalReplay.schedule(big));
        GhostRegistry.ghosts.add(ubg);
        s.tickCount = 501;
        RemovalReplay.tick(s);
        check("chunked:solo3packets", s.getPlayerList().sent.size() == 3
                && s.getPlayerList().sent.get(0).length == 128
                && s.getPlayerList().sent.get(1).length == 128
                && s.getPlayerList().sent.get(2).length == 44
                && RemovalReplay.REPLAY_PACKETS.get() == 3 && RemovalReplay.SENT.get() == 1);

        // 7) 广播异常 fail-safe：不推进节拍，下一 tick 重试
        resetAll();
        s = new MinecraftServer();
        s.tickCount = 600;
        UUID uf = UUID.randomUUID();
        Entity f = new Entity(uf, 60, serverLevel(s));
        check("send:schedule", RemovalReplay.schedule(f));
        GhostRegistry.ghosts.add(uf);
        s.getPlayerList().failNext = true;
        s.tickCount = 601;
        RemovalReplay.tick(s);
        check("send:failSafe", s.getPlayerList().sent.isEmpty() && RemovalReplay.FAILED.get() == 1
                && RemovalReplay.SENT.get() == 0 && RemovalReplayTable.size() == 1);
        s.tickCount = 602;
        RemovalReplay.tick(s);
        check("send:retryNextTick", s.getPlayerList().sent.size() == 1 && RemovalReplay.SENT.get() == 1
                && RemovalReplay.REPLAY_PACKETS.get() == 1 && RemovalReplay.FAILED.get() == 1);

        // 8) 服务端切换 / tick 回退 / 停服 / 非服务端线程 / 关闭开关
        resetAll();
        MinecraftServer s1 = new MinecraftServer();
        s1.tickCount = 700;
        UUID usw = UUID.randomUUID();
        check("switch:schedule", RemovalReplay.schedule(new Entity(usw, 70, serverLevel(s1))));
        GhostRegistry.ghosts.add(usw);
        MinecraftServer s2 = new MinecraftServer();
        s2.tickCount = 5;
        RemovalReplay.tick(s2);
        check("switch:clears", RemovalReplayTable.size() == 0 && s2.getPlayerList().sent.isEmpty()
                && RemovalReplay.SERVER_CLEARS.get() == 1);

        resetAll();
        s = new MinecraftServer();
        s.tickCount = 800;
        UUID urb = UUID.randomUUID();
        check("rollback:schedule", RemovalReplay.schedule(new Entity(urb, 80, serverLevel(s))));
        GhostRegistry.ghosts.add(urb);
        s.tickCount = 100;
        RemovalReplay.tick(s);
        check("rollback:clears", RemovalReplayTable.size() == 0 && s.getPlayerList().sent.isEmpty()
                && RemovalReplay.ROLLBACK_CLEARS.get() == 1);

        resetAll();
        s = new MinecraftServer();
        s.tickCount = 900;
        UUID ust = UUID.randomUUID();
        check("stop:schedule", RemovalReplay.schedule(new Entity(ust, 90, serverLevel(s))));
        GhostRegistry.ghosts.add(ust);
        s.stopped = true;
        RemovalReplay.tick(s);
        check("stop:clears", RemovalReplayTable.size() == 0 && s.getPlayerList().sent.isEmpty()
                && RemovalReplay.STOP_CLEARS.get() == 1);

        resetAll();
        s = new MinecraftServer();
        s.tickCount = 950;
        UUID uot = UUID.randomUUID();
        check("offthread:schedule", RemovalReplay.schedule(new Entity(uot, 95, serverLevel(s))));
        GhostRegistry.ghosts.add(uot);
        s.sameThread = false;
        s.tickCount = 951;
        RemovalReplay.tick(s);
        check("offthread:skip", RemovalReplayTable.size() == 1 && s.getPlayerList().sent.isEmpty()
                && RemovalReplay.SKIPPED_OFF_THREAD.get() == 1);
        s.sameThread = true;
        s.tickCount = 952;
        RemovalReplay.tick(s);
        check("offthread:resume", s.getPlayerList().sent.size() == 1 && RemovalReplay.SENT.get() == 1);

        resetAll();
        s = new MinecraftServer();
        s.tickCount = 1000;
        UUID uds = UUID.randomUUID();
        check("disabledTick:schedule", RemovalReplay.schedule(new Entity(uds, 100, serverLevel(s))));
        GhostRegistry.ghosts.add(uds);
        BaneConfig.removalReplay = false;
        s.tickCount = 1001;
        RemovalReplay.tick(s);
        check("disabledTick:clears", RemovalReplayTable.size() == 0 && s.getPlayerList().sent.isEmpty()
                && RemovalReplay.DISABLED_CLEARS.get() == 1);

        // 9) RemovalPacket 集成：确认发出后登记重播；客户端不发；真玩家不重播
        resetAll();
        s = new MinecraftServer();
        s.tickCount = 1100;
        Level lv = serverLevel(s);
        UUID up = UUID.randomUUID();
        Entity pe = new Entity(up, 110, lv);
        boolean ok = RemovalPacket.broadcast(lv, pe);
        check("packet:sentAndScheduled", ok && RemovalPacket.SENT.get() == 1
                && RemovalReplayTable.size() == 1 && GhostRegistry.isRememberedGhost(up));
        s.tickCount = 1101;
        RemovalReplay.tick(s);
        check("packet:replay", s.getPlayerList().sent.size() == 2 && firstPacketIs(s, 0, 110)
                && firstPacketIs(s, 1, 110) && RemovalReplay.REPLAY_PACKETS.get() == 1
                && RemovalReplay.SENT.get() == 1);

        resetAll();
        s = new MinecraftServer();
        Level cl = new Level();
        cl.clientSide = true;
        cl.server = s;
        boolean cok = RemovalPacket.broadcast(cl, new Entity(UUID.randomUUID(), 111, cl));
        check("packet:clientSkip", !cok && RemovalPacket.SKIPPED.get() == 1
                && RemovalReplayTable.size() == 0);

        resetAll();
        s = new MinecraftServer();
        s.tickCount = 1200;
        Level pl = serverLevel(s);
        Entity rp = new Entity(UUID.randomUUID(), 112, pl);
        rp.realPlayer = true;
        boolean rok = RemovalPacket.broadcast(pl, rp);
        check("packet:playerNoReplay", rok && RemovalPacket.SENT.get() == 1
                && RemovalReplayTable.size() == 0 && RemovalReplay.SKIPPED_PLAYER.get() == 1);

        // 10) line()/reset()
        String line = RemovalReplay.line();
        check("line:summary", line.contains("移除重播=") && line.contains("重播表="));
        RemovalReplay.reset();
        check("reset:clears", RemovalReplay.SCHEDULED.get() == 0 && RemovalReplay.REPLAY_PACKETS.get() == 0
                && RemovalReplay.SENT.get() == 0 && RemovalReplay.SKIPPED_STATE.get() == 0
                && RemovalReplay.FAILED.get() == 0 && RemovalReplayTable.size() == 0
                && RemovalReplayTable.stored() == 0);

        System.out.println("PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
