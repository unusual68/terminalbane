package com.terminalbane.console;

import android.app.Application;

/**
 * 进程入口：把"App 起来了没 / 崩在哪一行 / 装的是哪一版"写进日志。
 *
 * <p>手机上打不开悬浮窗时，用户只看到"没反应"；有了这份日志就能区分
 * 「App 没启动」「服务没起来」「权限没给」「addView 抛异常」。
 *
 * <p>【修1025-APK】K4：启动日志里落**真实版本**（PackageManager 元数据）：
 * versionName、versionCode、lastUpdateTime。旧版只有 {@code OverlayService} 里硬编码的
 * "onCreate v1.3.7"，导致日志无法自证装机版本（审查 K4/U11）。
 * 同时初始化私有目录：{@link BridgeTrust}（TOFU 指纹/token 私有缓存）与 {@link Trace}（完整动作日志）。
 */
public class TbApp extends Application {

    @Override
    public void onCreate() {
        super.onCreate();
        BridgeTrust.init(this);
        try {
            Trace.setPrivateDir(getFilesDir());
        } catch (Throwable t) {
            /* 允许：拿不到私有目录时 Trace 退回只写公共脱敏日志 */
        }
        Trace.log("app", "Application.onCreate ｜ v" + versionName() + "(" + versionCode()
                + ") upd=" + lastUpdateTime() + " ｜ pkg=" + getPackageName()
                + " ｜ sdk=" + android.os.Build.VERSION.SDK_INT);
        try {
            final Thread.UncaughtExceptionHandler def = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override
                public void uncaughtException(Thread t, Throwable e) {
                    Trace.error("uncaught/" + (t == null ? "?" : t.getName()), e);
                    if (def != null) {
                        def.uncaughtException(t, e);
                    }
                }
            });
        } catch (Throwable ignored) {
            /* 允许：装不上全局捕获只影响诊断，不影响运行 */
        }
    }

    /** 真实 versionName（读不到返回 "?"，不伪造）。 */
    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            /* 允许：元数据异常时显示 ?（下一步用 versionCode=-1 标识） */
            return "?";
        }
    }

    private int versionCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            /* 允许：元数据异常时用 -1 标识"读不到" */
            return -1;
        }
    }

    private long lastUpdateTime() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
        } catch (Throwable t) {
            /* 允许：元数据异常时用 -1 标识"读不到" */
            return -1L;
        }
    }
}
