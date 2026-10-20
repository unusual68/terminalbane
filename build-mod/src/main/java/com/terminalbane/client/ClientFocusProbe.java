package com.terminalbane.client;

import net.minecraft.client.Minecraft;

/**
 * 【修377】客户端「窗口是否聚焦」探针（给 {@code core/ClientSentry} 用）。
 *
 * <p>为什么要它：客户端冻结哨兵的判据是「连续 >5 秒没有客户端 tick」。但在安卓嵌入启动器
 * （FCL / Cacio）下，**把游戏切到后台 / 失焦时，客户端 tick 本来就会停** ⇒ 哨兵每次都会喊
 * 「客户端冻结」（实测：静默挂机期间累计 12 次，栈全是 {@code CacioEventPump} 事件泵）
 * —— 这是**真·误报**，会让真正的冻结被埋掉。
 *
 * <p>做法：{@code core} 不能符号引用 client 包（铁律 9）⇒ 由 core 侧**反射调本方这个类**，
 * 由它用编译期直接调用读取窗口聚焦状态（直接调用会被 Forge 正确重映射成 SRG）。
 */
public final class ClientFocusProbe {

    private ClientFocusProbe() {
    }

    /** 窗口是否聚焦；拿不到 ⇒ true（fail-secure：宁可当“真的在跑”，也不要吞掉真冻结）。 */
    public static boolean focused() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return true;
            }
            // 【修377·编译修正】1.20.1 没有 Window.isFocused()；正确 API 是 Minecraft.isWindowActive()
            // （SRG m_91302_；官方名 isWindowActive ⇒ 直接调用会被正确重映射）
            return mc.isWindowActive();
        } catch (Throwable t) {
            return true;
        }
    }
}