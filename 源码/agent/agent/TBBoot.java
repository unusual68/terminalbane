package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationTargetException;

/**
 * 【P2-11】极小的明文引导入口（manifest 的 Premain-Class / Agent-Class）。
 *
 * <p>先解密并定义加密类载荷，再反射调用真正的 {@link TBAgent} 入口；
 * 这样 TBAgent 及其引用的关键类在类加载时已经就位，避免 JVM 先解析到缺失的类。
 */
public final class TBBoot {

    private TBBoot() {
    }

    public static void premain(String args, Instrumentation inst) {
        boot("premain", args, inst);
    }

    public static void agentmain(String args, Instrumentation inst) {
        boot("agentmain", args, inst);
    }

    private static void boot(String entry, String args, Instrumentation inst) {
        try {
            EncPayload.install();
        } catch (Throwable t) {
            System.err.println("[P2-11 加密载荷] 安装失败，agent 不启动：" + t);
            t.printStackTrace();
            return;
        }
        try {
            Class<?> c = Class.forName("com.terminalbane.agent.TBAgent", true, TBBoot.class.getClassLoader());
            c.getMethod(entry, String.class, Instrumentation.class).invoke(null, args, inst);
        } catch (Throwable t) {
            Throwable cause = t;
            if (t instanceof InvocationTargetException && ((InvocationTargetException) t).getCause() != null) {
                cause = ((InvocationTargetException) t).getCause();
            }
            System.err.println("[P2-11 引导] 调用 TBAgent." + entry + " 失败：" + cause);
            cause.printStackTrace();
        }
    }
}
