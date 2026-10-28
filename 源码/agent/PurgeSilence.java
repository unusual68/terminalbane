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
            // 【修639 · 2026-10-28】★先判"这是不是实体/生物类本身"★ —— 是本轮"生物放出来看不见"的根因。
            //   旧判据在**整类字节**上做 contains，而任何 LivingEntity 子类（mcreator/geckolib 生成的怪物）
            //   的字节里必然同时出现 setRemoved 与 setHealth —— 因为它们**继承并覆写**这些方法。
            //   ⇒ 判据无法区分「我循环里调用别人的 setHealth」（对手行为）
            //      和「我自己是实体，别人调用我的 setHealth」（正常生物）。
            //   实证（10-28 15:09 局）：15 个类被这条判据整类封印，其中 11 个是
            //   net.mcreator.ultimateskeletons 的实体（Titangodentity / StarlightDeathEntity /
            //   GiantskeletonEntity …）⇒ 封了 = 实体的 tick/渲染/同步全变 no-op
            //   ⇒ 放出来看不见、/say @e 搜不到（因为 isRemoved/存活判定也成了默认值），
            //      而 /forge entity list 走的是另一条表 ⇒ 还能搜到。
            if (isEntityClassBytes(bytes)) {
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

    /**
     * 【修639】**这个类本身是不是实体/生物**（结构性判据：看它的**父类**，不看类名）。
     *
     * <p>为什么必须排除实体类：{@link #REMOVE_TOKENS} 与 {@link #KILL_TOKENS} 匹配的是**整类字节**，
     * 而任何 {@code LivingEntity} 子类都必然覆写/调用 {@code setRemoved} 与 {@code setHealth}。
     * 不排除的话，判据实际等于「所有第三方生物类」——把它们整类封印之后：
     * <ul>
     *   <li>{@code tick} / 渲染 / 同步全变 no-op ⇒ **放出来看不见**；</li>
     *   <li>存活/移除判定恒为默认值 ⇒ {@code /say @e} **搜不到**，
     *       但 {@code /forge entity list} 走另一张表 ⇒ **还能搜到**（本局实测正是这个现象）。</li>
     * </ul>
     *
     * <p>判据用常量池里的 **superName 字符串**（javap 级事实），不依赖任何 mod 名：
     * 父类名里出现 {@code net/minecraft/world/entity/} 或已知实体基类形状 ⇒ 是实体。
     * 只解析类头，不做完整字节码遍历（热路径，每类只跑一次）。
     */
    static boolean isEntityClassBytes(byte[] bytes) {
        try {
            if (bytes == null || bytes.length < 16) {
                return false;
            }
            // 用 ASM 只读类头（agent 已打包 org.objectweb.asm，不引入新依赖）
            final String[] sup = new String[1];
            new org.objectweb.asm.ClassReader(bytes).accept(
                    new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        @Override
                        public void visit(int version, int access, String name, String sig,
                                          String superName, String[] interfaces) {
                            sup[0] = superName;
                        }
                    }, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG
                            | org.objectweb.asm.ClassReader.SKIP_FRAMES);
            String s = sup[0];
            if (s == null) {
                return false;   // java/lang/Object 之外没有父类信息 ⇒ 保守按"不是实体"
            }
            // 原版实体基类全在 net/minecraft/world/entity/ 下（Entity/LivingEntity/Mob/…）
            return s.startsWith("net/minecraft/world/entity/")
                    || s.startsWith("net/minecraft/entity/")
                    // 中间层实体基类（部分 mod 会再抽象一层；仍以原版实体为根）
                    || s.contains("LivingEntity") || s.contains("Monster") || s.contains("PathfinderMob");
        } catch (Throwable t) {
            // 解析失败 ⇒ 保守按"不是实体"处理？不 —— 这里必须**偏向不封**：
            // 解析失败说明我们没看清这个类，那就别动它（与 SealGate 的保守方向一致）。
            return true;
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