package com.terminalbane.agent;

/**
 * 【修328】对手「**自我修复 / 重建实体链**」的即时封印判据。
 *
 * <p>实测背景（CFR 反编译 pig2mod 的 {@code MyHelper}）：对手被我们清掉之后会**自己重建实体链** ——
 * 直接 {@code level.entityManager.visibleEntities = new EntityLookup()}、
 * {@code new EntityTickList()}、{@code new LevelEntityGetterAdapter(...)}、
 * {@code new ClassInstanceMultiMap(...)} 再塞回管理器，甚至**直写** {@code f_146795_}。
 * 这些操作**不走调用点** ⇒ 我们挂在调用点上的闸门/桥看不见（日志实证：{@code 桥拦截 0 次}）。
 *
 * <p>刀法：**结构性判据 + 整类封印** —— 第三方类的字节里，若同时引用多个「实体管理器组件」
 * （`EntityLookup` / `EntityTickList` / `LevelEntityGetterAdapter` / `EntitySectionStorage` /
 * `PersistentEntitySectionManager`），那基本只有一种可能：**它在自己造实体管理器**（正常 mod 不会）。
 * 命中 ⇒ 调用方把该类加入 {@code sealClasses}（类内方法体整体 no-op）⇒ 「重建」这条链直接断掉。
 *
 * <p>判据全部客观（常量池引用形状），**不含任何 mod 名**；框架/我方/JDK 一律不碰；
 * 引用数不足 2 个的不动（避免误伤只是"用一下"的良性 mod）。
 */
public final class RebuildSilence {

    /** 实体管理器组件（引用这些 = 可能在造实体链）。 */
    private static final String[] EVIDENCE = {
            "net/minecraft/world/level/entity/EntityLookup",
            "net/minecraft/world/level/entity/EntityTickList",
            "net/minecraft/world/level/entity/LevelEntityGetterAdapter",
            "net/minecraft/world/level/entity/EntitySectionStorage",
            "net/minecraft/world/level/entity/PersistentEntitySectionManager"
    };

    private RebuildSilence() {
    }

    /**
     * 命中 ⇒ 返回原因（调用方把它加入 {@code sealClasses}，**本次 transform 即生效**）；否则 null。
     */
    public static String instantReason(String className, byte[] bytes) {
        try {
            if (className == null || className.length() == 0) {
                return null;
            }
            if (className.startsWith("com/terminalbane/") || className.startsWith("net/minecraft/")
                    || className.startsWith("net/minecraftforge/") || className.startsWith("org/spongepowered/")
                    || className.startsWith("org/objectweb/") || className.startsWith("cpw/")
                    || className.startsWith("java/") || className.startsWith("com/mojang/")
                    || className.startsWith("it/unimi/")) {
                return null;
            }
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            String text = new String(bytes, "ISO-8859-1");
            // 【车45BO ·修557】Mixin 注入器一律不判“重建链”（它们必然引用实体管理器组件 → 必然误命中；
            //  实机实证：SourceofAnnihilation 的 mixin 被整类封印 ⇒ 物品空白且无效果）。
            String low = className.toLowerCase(java.util.Locale.ROOT);
            if (low.contains("/mixin/") || low.startsWith("mixin/")) {
                return null;
            }
            int hits = 0;
            String first = null;
            for (int i = 0; i < EVIDENCE.length; i++) {
                if (text.contains(EVIDENCE[i])) {
                    hits++;
                    if (first == null) {
                        first = EVIDENCE[i];
                    }
                }
            }
            // 需要「重建铁证」而非仅仅引用一次：至少 2 个不同组件（正常 mod 不会同时 new 两个）
            if (hits >= 2) {
                return "重建实体链铁证（引用 " + hits + " 个实体管理器组件，含 " + shortName(first) + "）";
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String shortName(String s) {
        try {
            int i = s.lastIndexOf('/');
            return i < 0 ? s : s.substring(i + 1);
        } catch (Throwable t) {
            return s;
        }
    }
}