package com.terminalbane.agent;

import java.util.Locale;

/**
 * 【修330 · 对手「攻击 / 清实体」链的即时封印】（车二·项 D）
 *
 * <p>背景：修328 的 {@link RebuildSilence} 掐的是「**重建**实体管理器」那条链（同时引用 ≥2 个
 * 实体管理器组件）。对手还有**另一半**：直接**清实体 / 打人** —— 迭代实体集合后逐个
 * {@code setRemoved} / {@code discard} / 直接改 health，或者对自己的玩家目标
 * {@code setHealth(0)} / {@code kill()}。这些操作**不走任何调用点**（它就是自己 new 出来的循环），
 * 调用点闸门（HookBridge）看不见 ⇒ 必须**字节形状即时封印**。
 *
 * <p>判据（客观、不点名任何对手；两段式）：
 * <ol>
 *   <li>必须命中一支「移除 / 抹除」面（{@code m_142467_} / {@code setRemoved} / {@code m_156822_} /
 *       {@code removeEntity} / {@code f_146795_} / {@code discard}）—— 先卡住，避免误伤只读血量的类；</li>
 *   <li>再分两种命中：
 *     <ul>
 *       <li>同时命中「击杀 / 清血」面（{@code m_21219_} / {@code setHealth} …）⇒ **整类封印**；</li>
 *       <li>只有移除面 ⇒ 还要求**类名带清场形状词**
 *           （helper / manager / clean / purge / remove / enemies）⇒ 才封印。</li>
 *     </ul>
 *   </li>
 * </ol>
 *
 * <p>安全护栏：本类只**返回判据结论**；真正的封印由调用方（{@code BaneTransformer}）走既有
 * 「类级封印」管线（非构造方法恒返回默认值），且仅在**第三方来源**（/mods 或可写目录）的类上生效；
 * 普通实体类自己的 {@code setRemoved} 调用（官方名 {@code discard()}）不会命中第一段之外的组合。
 *
 * <p>诚实边界：对手若把这套逻辑放在**同一个类**里（既重建又清场）⇒ 已被修328 覆盖；
 * 若它改用反射调用清场方法 ⇒ 由 {@link ReflectGuard} 面兜。
 */
public final class PurgeSilence {

    /** 「移除 / 抹除」面向量（SRG 名 + 官方名混用；全小写后 contains 比较）。 */
    static final String[] REMOVE_TOKENS = {
            "m_142467_",      // Entity.setRemoved（存在抹除汇合点）
            "setRemoved",
            "m_156822_",      // EntityLookup.remove
            "removeEntity",
            "removetheenemies",
            "f_146795_",      // Entity.removed 字段（直写抹除）
            "discard",
            "m_146870_"       // Entity.discard（官方名 discard 的 SRG）
    };

    /** 「击杀 / 清血」面向量。 */
    static final String[] KILL_TOKENS = {
            "m_21219_",       // LivingEntity.kill
            "setHealth",
            "sethurt",
            "m_6469_",        // hurt
            "m_6074_"         // die
    };

    /** 类名清场形状词（只有移除面时用的收窄判据）。 */
    static final String[] CLEAN_SHAPE = {
            "helper", "manager", "clean", "purge", "remove", "enemies", "killer", "reaper"
    };

    private PurgeSilence() {
    }

    /** 命中 ⇒ 返回原因字符串（调用方加入 sealClasses ⇒ 本次 transform 即生效）；否则 null。 */
    public static String instantReason(String className, byte[] bytes) {
        try {
            if (className == null || className.length() == 0 || bytes == null || bytes.length < 32) {
                return null;
            }
            if (className.startsWith("com/terminalbane/")
                    || className.startsWith("net/minecraft/") || className.startsWith("net/minecraftforge/")
                    || className.startsWith("org/spongepowered/") || className.startsWith("org/objectweb/")
                    || className.startsWith("cpw/") || className.startsWith("java/")
                    || className.startsWith("com/mojang/")) {
                return null;
            }
            String lower = new String(bytes, "ISO-8859-1").toLowerCase(Locale.ROOT);
            String rm = firstHit(lower, REMOVE_TOKENS);
            if (rm == null) {
                return null; // 先卡「移除 / 抹除」面 ⇒ 只读血量的类、普通实体类不受影响
            }
            String kl = firstHit(lower, KILL_TOKENS);
            if (kl != null) {
                return "攻击/清实体面（移除=" + rm + " × 击杀=" + kl + "）";
            }
            String cn = className.toLowerCase(Locale.ROOT);
            for (int i = 0; i < CLEAN_SHAPE.length; i++) {
                String w = CLEAN_SHAPE[i];
                if (cn.contains(w)) {
                    return "清实体移除面（移除=" + rm + " × 类名形状=" + w + "）";
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String firstHit(String lower, String[] toks) {
        try {
            for (int i = 0; i < toks.length; i++) {
                String w = toks[i];
                if (w != null && w.length() > 0 && lower.contains(w.toLowerCase(Locale.ROOT))) {
                    return w;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}