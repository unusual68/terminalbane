package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;

import java.io.File;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修749 · 事件时间线记录器】把目标 60 秒内的血量/位置/表/移除状态采样成 CSV。
 *
 * <p>来自 某状态模组 剑的“先看清再动手”：只读、可导出、不写目标状态。
 * 由 {@code EntityPurge.onServerTick} 每 tick 驱动（内部 4 tick 节流）。
 */
public final class TimelineRecorder {

    private static final int MAX_ACTIVE = 8;
    private static final long DURATION_MS = 60_000L;
    private static final int SAMPLE_EVERY = 4;
    private static final AtomicLong TICKS = new AtomicLong();
    private static final com.terminalbane.core.CanonicalMap<Rec> ACTIVE = new com.terminalbane.core.CanonicalMap<Rec>();

    private TimelineRecorder() {
    }

    private static final class Rec {
        final WeakReference<LivingEntity> ref;
        final UUID targetId;
        final UUID playerId;
        final String cls;
        final long startMono;
        final List<String> rows = new ArrayList<String>();

        Rec(LivingEntity e, ServerPlayer p) {
            this.ref = new WeakReference<LivingEntity>(e);
            this.targetId = e.getUUID();
            this.playerId = p.getUUID();
            this.cls = e.getClass().getName();
            this.startMono = TrustedClock.monoMillis();
        }
    }

    public static boolean start(ServerPlayer sp, LivingEntity target) {
        if (sp == null || target == null || target.level() == null || target.level().isClientSide()) {
            return false;
        }
        if (ACTIVE.size() >= MAX_ACTIVE && !ACTIVE.containsKey(target.getUUID())) {
            return false;
        }
        ACTIVE.put(target.getUUID(), new Rec(target, sp));
        return true;
    }

    public static void tick(MinecraftServer server) {
        if (server == null || ACTIVE.isEmpty()) {
            return;
        }
        if (TICKS.incrementAndGet() % SAMPLE_EVERY != 0) {
            return;
        }
        long now = TrustedClock.monoMillis();
        Iterator<Map.Entry<UUID, Rec>> it = ACTIVE.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Rec> en = it.next();
            Rec r = en.getValue();
            if (r == null) {
                it.remove();
                continue;
            }
            LivingEntity e = r.ref.get();
            sample(r, e);
            if (now - r.startMono < DURATION_MS) {
                continue;
            }
            it.remove();
            finish(server, r);
        }
    }

    private static void sample(Rec r, LivingEntity e) {
        long ms = TrustedClock.monoMillis() - r.startMono;
        if (e == null) {
            r.rows.add(ms + ",gone,0,0,0,0,0,0,0,0,0");
            return;
        }
        try {
            TrueHealth.Reading h = TrueHealth.read(e);
            boolean byId = e.level() != null && e.level().getEntity(e.getId()) == e;
            r.rows.add(ms + "," + r.cls.replace(',', '/') + ","
                    + h.api + "," + h.field + "," + h.sync + ","
                    + fmt(e.getX()) + "," + fmt(e.getY()) + "," + fmt(e.getZ()) + ","
                    + (e.isRemoved() ? 1 : 0) + "," + (BaneCore.stillInLevel(e) ? 1 : 0) + ","
                    + (byId ? 1 : 0));
        } catch (Throwable t) {
            r.rows.add(ms + ",sample_error,0,0,0,0,0,0,0,0,0");
        }
        if (r.rows.size() > 4096) {
            r.rows.remove(0);
        }
    }

    private static void finish(MinecraftServer server, Rec r) {
        try {
            File f = StateDir.file("terminalbane-timeline-" + r.targetId + ".csv");
            List<String> out = new ArrayList<String>();
            out.add("offset_ms,class,api_health,field_health,sync_health,x,y,z,removed,in_level,by_id");
            out.addAll(r.rows);
            Files.write(f.toPath(), out, StandardCharsets.UTF_8);
            ServerPlayer p = server.getPlayerList().getPlayer(r.playerId);
            if (p != null) {
                p.displayClientMessage(net.minecraft.network.chat.Component.literal(
                        "§5[元设定权柄] §a时间线已导出：" + f.getAbsolutePath()
                                + "（" + r.rows.size() + " 行）"), false);
            }
        } catch (Throwable t) {
            try {
                ServerPlayer p = server.getPlayerList().getPlayer(r.playerId);
                if (p != null) {
                    p.displayClientMessage(net.minecraft.network.chat.Component.literal(
                            "§c时间线导出失败：" + t), false);
                }
            } catch (Throwable ignored) {
                /* 允许：反馈失败不影响记录清理 */
            }
        }
    }

    public static String line() {
        return "时间线=录" + ACTIVE.size() + "/tick" + TICKS.get();
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.3f", v);
    }
}
