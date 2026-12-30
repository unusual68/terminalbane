package com.terminalbane.core;

/**
 * 【修1221 / 修1224】对抗态势统一审计台（只观测、不改行为）。
 *
 * <p>【修1224 兼容性重写】本机实测：初版依赖的部分 JDK 并发/集合类型会触发第三方 coremod
 * （对手模组 2.6crk 的通用类变换）在启动期生成坏字节码，使 eca 的事件包装类校验失败 ⇒ 进不去游戏。
 * <p>本版只依赖 java.lang 与本项目类：固定数组环形缓冲 + volatile long + synchronized，
 * 不使用任何并发原子类、集合框架、函数式语法或栈查询 API。对外方法签名保持不变，
 * 调用方（SelfCheck/各 mixin/桥接/APK）无需改动。
 */
public final class WarfareAudit {

    private static final int MAX = 64;
    /** 环形缓冲：每项编码为 "at|type|detail"，避免额外内部类。 */
    private static final String[] EVENTS = new String[MAX];
    private static int head;
    private static int count;
    private static volatile long tamper;
    private static volatile long disarms;
    private static volatile long packets;
    private static volatile String last = "-";

    private WarfareAudit() {
    }

    private static synchronized void add(String type, String detail) {
        EVENTS[head] = TrustedClock.monoMillis() + "|" + type + "|" + detail;
        head++;
        if (head >= MAX) {
            head = 0;
        }
        if (count < MAX) {
            count++;
        }
        last = type + ": " + detail;
    }

    /**
     * 栈净化检测（保守版）：只从直读栈里找"隐藏类帧"或"假帧"迹象，
     * 不调用任何公开的栈查询 API（那几条路被对手包装，且会触发第三方 coremod 的坏变换）。
     */
    public static void checkStackTamper() {
        try {
            StackTraceElement[] raw = BaneModRegistry.snapshotStack();
            if (raw == null || raw.length == 0) {
                return;
            }
            for (int i = 0; i < raw.length; i++) {
                String cn = raw[i].getClassName();
                if (cn != null && (cn.indexOf("/0x") >= 0 || cn.indexOf(".0x") >= 0)) {
                    tamper++;
                    add("stack", "直读栈含隐藏类帧 " + cn + " ⇒ 疑似栈变换");
                    GuardEvents.reportThrottled("warfareStack1224",
                            "[修1224 对抗态势] 直读栈出现隐藏类帧，疑似被第三方变换器改写");
                    return;
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("WarfareAudit.checkStackTamper", t);
        }
    }

    /** 由防御判据在"检测到防御态被外部关闭"时调用。 */
    public static void noteDisarm(String where) {
        try {
            disarms++;
            add("disarm", where);
        } catch (Throwable t) {
            SilentWatch.note("WarfareAudit.noteDisarm", t);
        }
    }

    /** 由包闸在拒收/放行对手通道包时调用（只记通道名与次数）。 */
    public static void notePacket(String channel, boolean blocked) {
        try {
            packets++;
            add("packet", channel + (blocked ? " 已拦" : " 已放行"));
        } catch (Throwable t) {
            SilentWatch.note("WarfareAudit.notePacket", t);
        }
    }

    /** EntityTableFields.check() 发现异常时转发一条。 */
    public static void noteEntityTable(String detail) {
        try {
            add("table", detail);
        } catch (Throwable t) {
            SilentWatch.note("WarfareAudit.noteEntityTable", t);
        }
    }

    public static long stackTamperCount() {
        return tamper;
    }

    public static long disarmCount() {
        return disarms;
    }

    public static long packetCount() {
        return packets;
    }

    /** 返回 JSON 数组字符串（每条 {at,type,detail}），新→旧。 */
    public static String snapshotJson() {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('[');
        synchronized (WarfareAudit.class) {
            int n = count;
            for (int i = 0; i < n; i++) {
                int idx = (head - 1 - i + MAX * 2) % MAX;
                String e = EVENTS[idx];
                if (e == null) {
                    continue;
                }
                int p1 = e.indexOf('|');
                int p2 = p1 < 0 ? -1 : e.indexOf('|', p1 + 1);
                if (p1 < 0 || p2 < 0) {
                    continue;
                }
                if (sb.length() > 1) {
                    sb.append(',');
                }
                sb.append("{\"at\":").append(e.substring(0, p1))
                  .append(",\"type\":\"").append(BaneBridgeCore.jsonEscape(e.substring(p1 + 1, p2)))
                  .append("\",\"detail\":\"").append(BaneBridgeCore.jsonEscape(e.substring(p2 + 1)))
                  .append("\"}");
            }
        }
        return sb.append(']').toString();
    }

    /** 自证行。 */
    public static String line() {
        return "对抗态势=栈净化" + tamper + "/撤防" + disarms + "/包" + packets + "（末次 " + last + "）";
    }
}
