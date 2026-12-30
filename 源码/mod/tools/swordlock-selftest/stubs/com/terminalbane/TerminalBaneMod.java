package com.terminalbane;

/** 自测桩：只提供自有剑注册项的稳定身份。 */
public final class TerminalBaneMod {

    private TerminalBaneMod() {
    }

    public static final SwordRef BANE_SWORD = new SwordRef();

    public static final class SwordRef {
        public Object get() {
            return this;
        }
    }
}
