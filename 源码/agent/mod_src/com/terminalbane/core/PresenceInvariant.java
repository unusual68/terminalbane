package com.terminalbane.core;

/**
 * 【修732】**在场不变量（只读版）**：把“归零兽还在不在”拆成固定顺序的 13 个源，
 * 只计算位图与首个偏离，<b>不写任何字段、不补任何表、不修任何移除态</b>。
 *
 * <p>为什么要单开一层：724–731 反复出现“某个源丢了、自证却全绿”——血、在册、身份账本、
 * 命令面、选择器、段、tick、类型、UUID、id、碰撞箱、维度、移除态各是一条独立读口
 * （见本仓库 L-192/L-193/L-194/L-195/L-199）。修复动作仍留在现有链路里；本类只负责
 * <b>在修复之前</b>留下“到底哪个源先丢”的证据。
 *
 * <p>纪律：本类只做读；调用方 {@link BeastPresenceProbe} 也禁止调用任何 repair/write。
 * 采样顺序/接线由 {@code tests/test_732_presence_invariant.py} 的源码门禁锁死。
 */
public final class PresenceInvariant {

    /** 位序固定；改顺序必须同时改位图/测试（位置一变，读日志的人就会看错）。 */
    public static final String[] NAMES = {
            "血", "册", "账", "命", "选", "段", "tk", "型", "U", "ID", "盒", "维", "删"
    };

    public static final int COUNT = NAMES.length;

    /** 13 位全 1 = 全部源都在。 */
    public static final int FULL = (1 << COUNT) - 1;

    private PresenceInvariant() {
    }

    /**
     * 只读探针。实现方必须只读；任一读口抛异常时由实现方捕获并返回 false
     * （“读不出来”按“该源缺失”记，不能把异常冒到服务器 tick）。
     */
    public interface Probe {
        boolean health();

        boolean registered();

        boolean ledgered();

        boolean commandVisible();

        boolean selectorVisible();

        boolean sectionVisible();

        boolean ticking();

        boolean typeOk();

        boolean uuidOk();

        boolean idOk();

        boolean boxOk();

        boolean dimensionOk();

        boolean notRemoved();
    }

    /** 按 {@link #NAMES} 的固定顺序算位图；只读，不产生任何副作用。 */
    public static int bits(Probe p) {
        if (p == null) {
            return 0;
        }
        int m = 0;
        if (p.health()) {
            m |= 1;
        }
        if (p.registered()) {
            m |= 1 << 1;
        }
        if (p.ledgered()) {
            m |= 1 << 2;
        }
        if (p.commandVisible()) {
            m |= 1 << 3;
        }
        if (p.selectorVisible()) {
            m |= 1 << 4;
        }
        if (p.sectionVisible()) {
            m |= 1 << 5;
        }
        if (p.ticking()) {
            m |= 1 << 6;
        }
        if (p.typeOk()) {
            m |= 1 << 7;
        }
        if (p.uuidOk()) {
            m |= 1 << 8;
        }
        if (p.idOk()) {
            m |= 1 << 9;
        }
        if (p.boxOk()) {
            m |= 1 << 10;
        }
        if (p.dimensionOk()) {
            m |= 1 << 11;
        }
        if (p.notRemoved()) {
            m |= 1 << 12;
        }
        return m;
    }

    /** 第一个缺失的源（按固定顺序）；全在返回 {@code "-"}。 */
    public static String firstMiss(int mask) {
        for (int i = 0; i < COUNT; i++) {
            if ((mask & (1 << i)) == 0) {
                return NAMES[i];
            }
        }
        return "-";
    }

    /** 一行账本：{@code 位图=血1/册1/...｜缺=N｜首个偏离=...}。 */
    public static String line(int mask) {
        StringBuilder sb = new StringBuilder("位图=");
        for (int i = 0; i < COUNT; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(NAMES[i]).append((mask & (1 << i)) != 0 ? '1' : '0');
        }
        sb.append("｜缺=").append(Integer.bitCount((~mask) & FULL));
        sb.append("｜首个偏离=").append(firstMiss(mask));
        return sb.toString();
    }
}
