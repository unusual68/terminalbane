package com.terminalbane.core;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【修769】附近生物雷达：给 APK 的「雷达」视图用。
 *
 * <p>只用客户端侧实体列表（{@link ClientReflect#clientEntities()}），按距离由近到远，最多 20 条。
 * 每条形如 {@code {"name":"僵尸","hp":18.0,"dist":3.2,"hostile":true}}。
 */
public final class BaneRadar {

    private static final int MAX = 20;

    private BaneRadar() {
    }

    public static String json() {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"ok\":true,\"items\":[");
        try {
            Object player = ClientReflect.player();
            if (!(player instanceof Entity)) {
                sb.append("],\"err\":\"no-player\"}");
                return sb.toString();
            }
            Entity self = (Entity) player;
            Iterable<Entity> it = ClientReflect.clientEntities();
            if (it == null) {
                sb.append("],\"err\":\"no-world\"}");
                return sb.toString();
            }
            java.util.List<String> rows = new java.util.ArrayList<String>();
            java.util.List<Double> dists = new java.util.ArrayList<Double>();
            int scanned = 0;
            for (Entity e : it) {
                if (e == null || e == self || !(e instanceof LivingEntity)) {
                    continue;
                }
                if (++scanned > 400) {
                    break;
                }
                LivingEntity le = (LivingEntity) e;
                double d = Math.sqrt(le.distanceToSqr(self));
                String name = le.getName() == null ? "?" : le.getName().getString();
                // 【修1212】相对玩家视线的水平方位角：0=正前，+90=正右，-90=正左。
                // 旧格式只有 dist，APK 只能画同心环、看不出敌人在哪一侧；补 yaw 才能画方位雷达。
                double yawDeg = bearing(self, le);
                String row = "{\"name\":\"" + BaneBridgeCore.jsonEscape(name)
                        + "\",\"hp\":" + round1(le.getHealth())
                        + ",\"max\":" + round1(le.getMaxHealth())
                        + ",\"dist\":" + round1(d)
                        + ",\"yaw\":" + round1(yawDeg)
                        + ",\"player\":" + (le instanceof net.minecraft.world.entity.player.Player)
                        + "}";
                int at = 0;
                while (at < dists.size() && dists.get(at) <= d) {
                    at++;
                }
                dists.add(at, Double.valueOf(d));
                rows.add(at, row);
                if (rows.size() > MAX * 2) {
                    rows = rows.subList(0, MAX);
                    dists = dists.subList(0, MAX);
                }
            }
            int n = Math.min(MAX, rows.size());
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(rows.get(i));
            }
            sb.append("],\"count\":").append(n).append('}');
            return sb.toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"err\":\"" + BaneBridgeCore.jsonEscape(String.valueOf(t)) + "\"}";
        }
    }

    static double round1(double v) {
        return Math.round(v * 10.0D) / 10.0D;
    }

    /**
     * 【修1212】目标相对玩家视线的水平角（度）。
     *
     * <p>MC 的水平朝向 forward = (-sin(yaw), cos(yaw))（yRot=0 朝 +Z）；右手向 right 由
     * forward 绕 +Y 顺时针 90° 得 (-cos(yaw), -sin(yaw))——注意不是 +X，yaw=0 面向 +Z 时
     * 右手边是 -X（西）。投影后取 atan2(右, 前)：0=正前、+90=正右、±180=正后。
     */
    static double bearing(Entity self, Entity target) {
        try {
            double dx = target.getX() - self.getX();
            double dz = target.getZ() - self.getZ();
            double yaw = Math.toRadians(self.getYRot());
            double sin = Math.sin(yaw);
            double cos = Math.cos(yaw);
            double f = -dx * sin + dz * cos;
            double r = -dx * cos - dz * sin;
            return Math.toDegrees(Math.atan2(r, f));
        } catch (Throwable t) {
            return 0.0D;
        }
    }
}
