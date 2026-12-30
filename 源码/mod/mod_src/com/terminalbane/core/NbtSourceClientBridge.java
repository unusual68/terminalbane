package com.terminalbane.core;

/**
 * Client UI reflection bridge for the common-side NBT item.
 * Dedicated servers load this class but never resolve the client screen class unless the client branch runs.
 */
public final class NbtSourceClientBridge {
    private NbtSourceClientBridge() {
    }

    public static void open() {
        invoke("open", new Class<?>[0], new Object[0]);
    }

    public static void duplicateHeld() {
        invoke("duplicateHeld", new Class<?>[0], new Object[0]);
    }

    private static void invoke(String methodName, Class<?>[] signature, Object[] args) {
        try {
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist
                    != net.minecraftforge.api.distmarker.Dist.CLIENT) {
                return;
            }
            Class<?> c = Class.forName("com.terminalbane.client.NbtSourceScreen", false,
                    NbtSourceClientBridge.class.getClassLoader());
            java.lang.reflect.Method m = c.getMethod(methodName, signature);
            m.invoke(null, args);
        } catch (Throwable t) {
            SilentWatch.note("NbtSourceClientBridge." + methodName, t);
        }
    }
}
