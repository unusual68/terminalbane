package com.terminalbane.client;

import net.minecraft.client.Minecraft;

/** 【CR73】客户端状态行；core 通过反射调用，避免 DEDICATED_SERVER 类验证加载 Minecraft。 */
public final class ClientDiag {

    private ClientDiag() {
    }

    public static String quickClientInfo() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return "(无 Minecraft 实例)";
            }
            StringBuilder b = new StringBuilder();
            b.append("level=").append(mc.level == null ? "null" : "OK");
            if (mc.player != null) {
                b.append(" 玩家=").append((int) mc.player.getX()).append(',')
                        .append((int) mc.player.getY()).append(',')
                        .append((int) mc.player.getZ());
            } else {
                b.append(" 玩家=null");
            }
            return b.toString();
        } catch (Throwable t) {
            return "(读取失败 " + t.getClass().getSimpleName() + ")";
        }
    }
}
