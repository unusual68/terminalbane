package com.terminalbane.client;

import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/** P2：统一一次性按钮的成功/失败反馈，避免异常被吞后按钮继续显示旧状态。 */
public final class UiAction {
    private UiAction() {}

    public static void run(Button button, String success, java.util.function.Consumer<Button> action) {
        try {
            if (action == null) {
                fail(button, "§c无动作");
                return;
            }
            action.accept(button);
            if (button != null && success != null && !success.isEmpty()) {
                button.setMessage(Component.literal(success));
            }
        } catch (Throwable t) {
            fail(button, "§c失败：" + t.getClass().getSimpleName());
            try {
                com.terminalbane.core.SilentWatch.note("UiAction." + (button == null ? "unknown" : button.getMessage().getString()), t);
            } catch (Throwable ignored) {
                /* UI 反馈失败不能影响游戏 */
            }
        }
    }

    public static void fail(Button button, String text) {
        if (button != null) {
            button.setMessage(Component.literal(text == null ? "§c失败" : text));
        }
    }
}
