package com.terminalbane.console;

import android.content.Context;

/** 文案取用入口（i18n 骨架）。没迁移的页面仍用硬编码中文，迁移时把字面量换成这里。 */
public final class S {

    private S() {
    }

    public static String str(Context c, int resId) {
        try {
            return c.getString(resId);
        } catch (Throwable t) {
            return "";
        }
    }
}
