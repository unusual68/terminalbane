package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-Y · F1】**背包外抛拦截**（"清包"的一种：不是杀你，而是**把你的背包丢到地上**）。
 *
 * <p><b>要治的病</b>：对手的"清包"有时走的是 {@code Inventory.dropAll()} /
 * {@code Player.drop(ItemStack, boolean, boolean)}——把玩家的东西**丢到地上**。若我们只拦"清"不拦"丢"，
 * 就会出现"东西掉一地、而且拦一次掉一次"（与之前那个掉落物越拦越多同族）。
 *
 * <p><b>关键安全阀**：只在"**立即调用者确实是第三方 mod**"时才拦 —— 用调用栈判定
 * （跳过 {@code net.minecraft./net.minecraftforge./java./com.terminalbane./框架} 帧找第一个"外来帧"）。
 * 这样**玩家自己按 Q 丢东西、原版逻辑丢东西**都不受影响，只有第三方在替你"清包"时才被拦。
 *
 * <p>开关 {@code inventorySpillGate}（默认开）；自证 {@code line()}；台账 tag {@code spillGate}。
 */
public final class SpillGate {

    public static final AtomicLong BLOCKED = new AtomicLong();
    public static final AtomicLong SEEN = new AtomicLong();
    private static volatile String lastNote = "无";

    private SpillGate() {
    }

    private static boolean framework(String cn) {
        return cn.startsWith("com.terminalbane.")
                || cn.startsWith("net.minecraft.")
                || cn.startsWith("net.minecraftforge.")
                || cn.startsWith("java.")
                || cn.startsWith("javax.")
                || cn.startsWith("sun.")
                || cn.startsWith("jdk.")
                || cn.startsWith("com.mojang.")
                || cn.startsWith("org.spongepowered.")
                || cn.startsWith("cpw.mods.")
                || cn.startsWith("it.unimi.")
                || cn.startsWith("org.slf4j.")
                || cn.startsWith("org.apache.")
                // 【审查 mixin P1-8】补上实际会出现在调用栈里的框架/库：
                //   漏了它们会把"正常 Q/清包/自身 /tp"判成第三方（Player.drop 先移除物品再建掉落物 ⇒ 物品永久丢失）。
                || cn.startsWith("io.netty.")
                || cn.startsWith("org.lwjgl.")
                || cn.startsWith("org.lwjgl.system.")
                || cn.startsWith("mio.")
                || cn.startsWith("org.jetbrains.")
                || cn.startsWith("kotlin.")
                || cn.startsWith("oshi.")
                || cn.startsWith("com.github.")
                || cn.startsWith("com.google.");
    }

    /** 立即调用者是不是第三方（跳过原版/Forge/我方/框架帧后的第一个外来帧）。 */
    public static String thirdPartyCaller() {
        try {
            // 【接手轮 · 复核 P1-4】两个修正：
            //   ① 用 StackWalker 拿**类引用**（原来只有类名，查不了来源）；
            //   ② framework() 的"我方包"分支必须**来源校验** —— 否则对手把类命名成
            //      `com.terminalbane.*` 就永远被当成"框架帧"跳过 ⇒ 追封/投递**看不见它**（隐身）。
            java.util.List<java.lang.StackWalker.StackFrame> frames = java.lang.StackWalker.getInstance(
                            java.lang.StackWalker.Option.RETAIN_CLASS_REFERENCE)
                    .walk(s -> s.limit(32).collect(java.util.stream.Collectors.toList()));
            for (int i = 0; i < frames.size(); i++) {
                java.lang.StackWalker.StackFrame fr = frames.get(i);
                Class<?> c = fr.getDeclaringClass();
                String cn = c == null ? fr.getClassName() : c.getName();
                if (frameworkClass(c, cn)) {
                    continue;
                }
                return cn + "#" + fr.getMethodName();
            }
        } catch (Throwable ignored) {
            /* 允许：取证失败返回 null（调用方按"拿不到调用者"处理） */
        }
        return null;
    }

    /** 【接手轮】来源感知版：名字像框架**并且**（是原版/JDK 那种不可能伪造的，或真·我方类）。 */
    private static boolean frameworkClass(Class<?> c, String cn) {
        if (cn == null) {
            return true;
        }
        if (cn.startsWith("com.terminalbane.")) {
            // ★我方包必须查来源★：伪造名 ⇒ 不当框架（会被当第三方抓出来）
            try {
                return com.terminalbane.core.ClassOrigin.isSelfClass(c);
            } catch (Throwable t) {
                return false;
            }
        }
        return framework(cn);
    }

    /** 该不该拦这次"外抛"。 */
    public static boolean shouldBlock(Entity owner) {
        try {
            SEEN.incrementAndGet();
            if (!BaneConfig.inventorySpillGate || owner == null) {
                return false;
            }
            if (!(HolderWard.readActive(owner) || HolderWard.puppetLock(owner) || HolderWard.companion(owner))) {
                return false;
            }
            String caller = thirdPartyCaller();
            if (caller == null) {
                return false;
            }
            BLOCKED.incrementAndGet();
            lastNote = caller;
            // 【修626-AI】拦下之后把"它那个物品"从背包清出去（调用者就是物品类本身 ⇒ 判定最准）
            try {
                purgeOwner(owner, caller);
            } catch (Throwable ignored) {
            }
            ActionLedger.record("spillGate", "拦下第三方外抛背包：调用者=" + caller
                    + "｜对象=" + owner.getName().getString());
            GuardEvents.reportThrottled("spillGate",
                    "[修626-Y F1 背包外抛] 第三方 " + caller + " 试图把神躯/傀儡的背包丢到地上 ⇒ 已拦下"
                            + "（玩家自己按 Q 不受影响）");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 一行摘要。 */
    public static String line() {
        return "外抛拦截=" + BLOCKED.get() + "/" + SEEN.get() + "（最近：" + lastNote + "）";
    }

    /** 【修626-AI】拦下外抛后：把调用者所属物品从玩家背包清出去（调用者=物品类 ⇒ 判定最准）。 */
    private static void purgeOwner(net.minecraft.world.entity.Entity owner, String caller) {
        try {
            if (!(owner instanceof net.minecraft.world.entity.player.Player p)) {
                return;
            }
            ItemQuarantine.purgeFrom(p, caller, "把你的背包丢到地上", false); // 【修718】明确破坏场景的反制，不要求“新出现”证据
        } catch (Throwable ignored) {
        }
    }
}
