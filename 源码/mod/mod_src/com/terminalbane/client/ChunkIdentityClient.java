package com.terminalbane.client;

import com.terminalbane.core.ChunkIdentityGuard;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/** 【CR76】ChunkIdentityGuard 的客户端半边（core 只反射调用，避免专用服加载 ClientLevel）。 */
public final class ChunkIdentityClient {

    private ChunkIdentityClient() {
    }

    public static void tick() {
        try {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel cl = mc == null ? null : mc.level;
            if (cl == null || mc.player == null) {
                return;
            }
            int cx = mc.player.getBlockX() >> 4;
            int cz = mc.player.getBlockZ() >> 4;
            String key = cl.dimension().location() + ":" + cx + "," + cz;
            Object ch = null;
            try {
                ch = cl.getChunkSource().getChunkNow(cx, cz);
            } catch (Throwable ignored) {
                /* 允许：客户端区块表暂时没有该区块 */
            }
            ChunkIdentityGuard.noteClient(key, ch == null ? -1 : System.identityHashCode(ch));
        } catch (Throwable ignored) {
            /* 允许：客户端哨兵失败不影响主循环 */
        }
    }
}
