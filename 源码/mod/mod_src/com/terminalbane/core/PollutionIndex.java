package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

/**
 * 【修899 · 车B/A4】**污染指纹优先**（反向因果）。
 *
 * <p>agent 的 `[原版类审计]` 已经证明：本安装里 **25 个原版类被第三方改写**（ItemStack / PlayerTeam /
 * LocalPlayer / TransientEntitySectionManager$Callback …），并且能点名到 `xl.elysia.*` 这类注入引用。
 *
 * <p>含义：**谁的类出现在原版类里，谁就有能力改原版** —— 这类 mod 的生物/物品在范围斩里应该
 * **优先处理**（它们最可能带反制）。本类把"是不是第三方来源"变成**排序权重**，供
 * {@link BaneCore#domain} 使用；不改任何伤害逻辑，只改处理顺序。
 */
public final class PollutionIndex {

    private static final java.util.concurrent.atomic.AtomicLong PROMOTED =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private PollutionIndex() {
    }

    /** 是否应当优先处理：第三方 mod 的类（codeSource 落在 /mods/ 或可写目录）。 */
    public static boolean promote(Entity e) {
        try {
            if (e == null) {
                return false;
            }
            Class<?> c = e.getClass();
            if (ClassOrigin.isSelfClass(c)) {
                return false;   // 自家类不优先（自家生物不该被范围斩优先盯上）
            }
            boolean p = ClassOrigin.fromMods(c) || ClassOrigin.fromWritable(c);
            if (p) {
                PROMOTED.incrementAndGet();
                last = c.getSimpleName();
            }
            return p;
        } catch (Throwable t) {
            SilentWatch.note("PollutionIndex.promote", t);
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "污染优先=" + PROMOTED.get() + "（末次 " + last + "）";
    }
}
