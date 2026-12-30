package com.terminalbane.core;

/**
 * 【修960】时停·全局视觉冻结的单一判据。
 *
 * <p>只影响客户端观感（雨/云/光照更新/贴图动画/拾取动画/实体渲染插值），
 * 不改服务端 tick、不改任何攻防判定。由四个客户端 mixin 共同读取。
 */
public final class ClientVisualFreeze {

    private ClientVisualFreeze() {
    }

    public static boolean active() {
        try {
            return BaneConfig.swordStallVisualFreeze
                    && TimeStall.isActive()
                    && !ModeGate.noIntervention();
        } catch (Throwable t) {
            return false;
        }
    }
}
