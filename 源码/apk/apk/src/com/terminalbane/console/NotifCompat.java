package com.terminalbane.console;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * 通知兼容层：Android 8+ 必须有 NotificationChannel，而 android.jar 里这个类按版本可能缺失
 * ⇒ 全部走反射，编译期不依赖新 SDK。
 *
 * <p>【修1025-APK】P2-8：
 * <ul>
 *   <li>前台/常驻通知：`ongoing=true`、点击打开主界面（旧版点了没反应）；</li>
 *   <li>告警通知：`ongoing=false` + `autoCancel=true` + 点击打开主界面（旧版划不掉）。</li>
 * </ul>
 */
public final class NotifCompat {

    public static final int ID = 0x7B10;
    private static final String CHANNEL = "tb-console";

    private NotifCompat() {
    }

    public static void ensureChannel(Context c) {
        try {
            Object nm = c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            Class<?> nc = Class.forName("android.app.NotificationChannel");
            Object channel = nc.getConstructor(String.class, CharSequence.class, int.class)
                    .newInstance(CHANNEL, "TerminalBane 控制台", Integer.valueOf(2));
            nm.getClass().getMethod("createNotificationChannel", nc).invoke(nm, channel);
        } catch (Throwable ignored) {
            /* 允许：低版本没有 channel 概念 */
        }
    }

    /** 前台服务/常驻通知（不可划掉，点击打开主界面）。 */
    public static Notification build(Context c, String title, String text) {
        return build(c, title, text, true, true);
    }

    /** 告警通知：可划掉、点击打开主界面。 */
    public static Notification buildAlert(Context c, String title, String text) {
        return build(c, title, text, false, true);
    }

    @SuppressWarnings("deprecation")
    private static Notification build(Context c, String title, String text,
                                      boolean ongoing, boolean openApp) {
        Notification n;
        try {
            Class<?> builderCls = Class.forName("android.app.Notification$Builder");
            Object b = builderCls.getConstructor(Context.class).newInstance(c);
            builderCls.getMethod("setSmallIcon", int.class)
                    .invoke(b, Integer.valueOf(android.R.drawable.ic_menu_compass));
            builderCls.getMethod("setContentTitle", CharSequence.class).invoke(b, title);
            builderCls.getMethod("setContentText", CharSequence.class).invoke(b, text);
            builderCls.getMethod("setOngoing", boolean.class).invoke(b, Boolean.valueOf(ongoing));
            builderCls.getMethod("setAutoCancel", boolean.class).invoke(b, Boolean.valueOf(!ongoing));
            if (openApp) {
                try {
                    Intent i = new Intent(c, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    PendingIntent pi = PendingIntent.getActivity(c, ID, i,
                            PendingIntent.FLAG_UPDATE_CURRENT);
                    builderCls.getMethod("setContentIntent", PendingIntent.class).invoke(b, pi);
                } catch (Throwable t) {
                    /* 允许：PendingIntent 建不出来只少一个点击入口，不影响通知本体 */
                }
            }
            try {
                builderCls.getMethod("setChannelId", String.class).invoke(b, CHANNEL);
            } catch (Throwable ignored) {
                /* 允许：API26 之前没有这个方法 */
            }
            n = (Notification) builderCls.getMethod("build").invoke(b);
        } catch (Throwable t) {
            n = new Notification();
        }
        return n;
    }

    /** 发一条告警通知（可划掉、点击打开主界面）。 */
    public static void notifyAlert(Context c, int id, String title, String text) {
        try {
            Object nm = c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm instanceof NotificationManager) {
                ((NotificationManager) nm).notify(id, buildAlert(c, title, text));
            }
        } catch (Throwable ignored) {
            /* 允许：通知失败只影响提示 */
        }
    }
}
