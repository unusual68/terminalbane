package com.terminalbane.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;

/**
 * 【修779】客户端指标取数（**强类型**）。
 *
 * <p>为什么不放在 core：这些 API 是客户端类，common 侧的类在专用服加载会触发 RuntimeDistCleaner。
 * 为什么不用反射：Forge 运行期方法名是 SRG（`m_260875_`），按 Mojang 名反射永远打不中
 * （1.4.x 里 fps 一直是 -1、实体数一直是 0 就是这个原因）。
 * 现在由 common 侧反射**本类**的类名（我方类名不受 reobf 影响），本类内部强类型调用。
 */
public final class BaneClientMetrics {

    private BaneClientMetrics() {
    }

    /** 当前帧率；拿不到返回 -1。 */
    public static int fps() {
        try {
            return Minecraft.getInstance().getFps();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 客户端渲染实体数；拿不到返回 -1。 */
    public static int entities() {
        try {
            Minecraft mc = Minecraft.getInstance();
            ClientLevel level = mc.level;
            if (level == null) {
                return -1;
            }
            int n = 0;
            for (Entity ignored : level.entitiesForRendering()) {
                if (++n > 20000) {
                    break;
                }
            }
            return n;
        } catch (Throwable t) {
            return -1;
        }
    }
}
