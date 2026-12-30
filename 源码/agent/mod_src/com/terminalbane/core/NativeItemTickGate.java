package com.terminalbane.core;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * 第三方物品**客户端 tick 原生依赖闸**（通用行为判据，不点名任何模组）。
 *
 * <p>判据：物品类（及其非原版父类）覆写了 {@code inventoryTick}，且其字节码引用到
 * 声明了 {@code native} 方法的第三方类。Android 上这类 native 库通常没有实现，
 * 客户端 tick 一次就会抛 {@code UnsatisfiedLinkError} 拖垮渲染线程。
 *
 * <p>命中后只取消客户端 {@code ItemStack.inventoryTick}（纯视觉/覆盖层 tick），服务端行为不动。
 * 判据完全由类结构/字节码得出，不依赖包名、类名、物品 id 或注册命名空间。
 */
public final class NativeItemTickGate {

    /** 客户端被取消 tick 的次数。 */
    public static final AtomicLong BLOCKED = new AtomicLong();
    private static final java.util.LinkedHashSet<String> SEEN = new java.util.LinkedHashSet<>();
    private static final ConcurrentHashMap<Class<?>, Boolean> CACHE = new ConcurrentHashMap<>();

    private NativeItemTickGate() {
    }

    /** {@code ItemStack.inventoryTick} HEAD 调用；true = 已取消这次 tick。 */
    public static boolean block(ItemStack stack, Level level) {
        try {
            if (level == null || !level.isClientSide) {
                return false;
            }
            if (stack == null || stack.isEmpty() || !isNativeRiskItem(stack)) {
                return false;
            }
            long n = BLOCKED.incrementAndGet();
            String id = idOf(stack);
            synchronized (SEEN) {
                if (SEEN.size() < 4) {
                    SEEN.add(id);
                }
            }
            if (n <= 8L) {
                GuardEvents.reportThrottled("nativeItemTick:" + id,
                        "§5[元设定权柄] §e【修1002】客户端已取消第三方物品 tick：§f" + id
                                + "§e（其 inventoryTick 引用了 native 方法，Android 上无实现）");
            }
            ActionLedger.record("nativeItemTickGate", "客户端取消 " + id + " 的 inventoryTick（第" + n + "次）");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("NativeItemTickGate.block", t);
            return false;
        }
    }

    public static boolean isNativeRiskItem(ItemStack stack) {
        try {
            Item item = stack == null ? null : stack.getItem();
            if (item == null) {
                return false;
            }
            return isNativeRiskItem(item);
        } catch (Throwable t) {
            SilentWatch.note("NativeItemTickGate.isNativeRiskItem", t);
            return false;
        }
    }

    public static boolean isNativeRiskItem(Item item) {
        if (item == null) {
            return false;
        }
        Class<?> c = item.getClass();
        Boolean cached = CACHE.get(c);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean v;
        try {
            v = compute(c);
        } catch (Throwable t) {
            SilentWatch.note("NativeItemTickGate.compute", t);
            v = false;
        }
        CACHE.put(c, Boolean.valueOf(v));
        return v;
    }

    private static boolean compute(Class<?> start) {
        String n0 = start.getName();
        if (isExcluded(n0)) {
            return false;
        }
        Class<?> c = start;
        for (int depth = 0; depth < 6 && c != null && c != Object.class; depth++, c = c.getSuperclass()) {
            String cn = c.getName();
            if (isExcluded(cn)) {
                break;
            }
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isNative(m.getModifiers())) {
                    return true;
                }
            }
            if (scanBytecode(c)) {
                return true;
            }
        }
        return false;
    }

    /** 读类字节码，检查它引用到的第三方类是否声明 native 方法。 */
    private static boolean scanBytecode(Class<?> c) {
        InputStream in = null;
        try {
            String res = c.getName().replace('.', '/') + ".class";
            ClassLoader cl = c.getClassLoader();
            if (cl != null) {
                in = cl.getResourceAsStream(res);
            }
            if (in == null) {
                in = c.getResourceAsStream("/" + res);
            }
            if (in == null) {
                return false;
            }
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            Set<String> owners = new HashSet<>();
            for (MethodNode mn : node.methods) {
                if (mn.instructions == null) {
                    continue;
                }
                for (AbstractInsnNode ins = mn.instructions.getFirst(); ins != null; ins = ins.getNext()) {
                    if (ins instanceof MethodInsnNode mi) {
                        owners.add(mi.owner);
                    } else if (ins instanceof FieldInsnNode fi) {
                        owners.add(fi.owner);
                    } else if (ins instanceof TypeInsnNode ti) {
                        owners.add(ti.desc);
                    }
                }
            }
            for (String o : owners) {
                String cn = normalizeOwner(o);
                if (cn == null || isExcluded(cn)) {
                    continue;
                }
                try {
                    Class<?> oc = Class.forName(cn, false, c.getClassLoader());
                    for (Method m : oc.getDeclaredMethods()) {
                        if (Modifier.isNative(m.getModifiers())) {
                            return true;
                        }
                    }
                } catch (Throwable ignored) {
                    /* 类不可加载：跳过，不据此判危 */
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("NativeItemTickGate.scan", t);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    private static String normalizeOwner(String owner) {
        if (owner == null || owner.isEmpty()) {
            return null;
        }
        String s = owner.replace('/', '.');
        while (s.startsWith("[")) {
            s = s.substring(1);
        }
        if (s.startsWith("L") && s.endsWith(";")) {
            s = s.substring(1, s.length() - 1);
        }
        if (s.isEmpty() || s.length() == 1 || "V".equals(s) || "Z".equals(s) || "I".equals(s)
                || "J".equals(s) || "F".equals(s) || "D".equals(s) || "B".equals(s)
                || "C".equals(s) || "S".equals(s)) {
            return null;
        }
        return s;
    }

    private static boolean isExcluded(String cn) {
        if (cn == null) {
            return true;
        }
        return cn.startsWith("net.minecraft.") || cn.startsWith("net.minecraftforge.")
                || cn.startsWith("cpw.mods.") || cn.startsWith("com.mojang.")
                || cn.startsWith("com.terminalbane.") || cn.startsWith("java.")
                || cn.startsWith("javax.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                || cn.startsWith("org.objectweb.asm") || cn.startsWith("org.lwjgl.")
                || cn.startsWith("org.slf4j.") || cn.startsWith("org.apache.logging.")
                || cn.startsWith("com.google.") || cn.startsWith("it.unimi.");
    }

    private static String idOf(ItemStack stack) {
        try {
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            return key == null ? String.valueOf(stack.getItem()) : key.toString();
        } catch (Throwable ignored) {
            return "?";
        }
    }

    public static String line() {
        String seen;
        synchronized (SEEN) {
            seen = SEEN.isEmpty() ? "无" : String.join(",", SEEN);
        }
        return "原生依赖物品tick闸=拦" + BLOCKED.get() + "（见过：" + seen + "）";
    }

    public static void reset() {
        BLOCKED.set(0L);
        synchronized (SEEN) {
            SEEN.clear();
        }
    }
}
