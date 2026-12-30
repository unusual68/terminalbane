package com.terminalbane.agent;

/**
 * 【第32轮修226】**总线审计（谁在拔我们的监听器）**。
 * <p>
 * 背景：mod 侧 BusGuard 的"监听器看门狗"原来靠**tick 心跳**推断"监听器被摘"，
 * 实测在服务端落后 298 ticks（14.9 秒）与**我们自己的时停**期间会误报（心跳源本来就该停）。
 * <p>
 * 本类做的是**取证**：扫第三方类的常量池，找出"会调用 {@code EventBus.unregister} 的手"，
 * 记一条带类名的日志（只审计、不改字节）。这样一旦 mod 侧的【总线探针】报出"确实被摘"，
 * 嫌疑人名单就在这里。
 */
public final class UnregisterAudit {

    private UnregisterAudit() {
    }

    /** 命中返回报告串（含证据），否则 null。 */
    public static String scan(byte[] classfileBuffer) {
        try {
            if (classfileBuffer == null || classfileBuffer.length < 32) {
                return null;
            }
            boolean hasUnregister = contains(classfileBuffer, "unregister".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (!hasUnregister) {
                return null;
            }
            boolean busOwner = contains(classfileBuffer,
                    "net/minecraftforge/eventbus".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    || contains(classfileBuffer,
                    "net.minecraftforge.eventbus".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (!busOwner) {
                return null;
            }
            return "常量池里同时出现 EventBus 与 unregister ⇒ 这个类**可能会摘监听器**（拔线嫌疑；若总线探针报“确实被摘”，优先查它）";
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean contains(byte[] hay, byte[] needle) {
        if (hay == null || needle == null || needle.length == 0 || hay.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}