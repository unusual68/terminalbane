package com.wzz.forever_love_sword.core.hook;

import com.terminalbane.agent.AgentConfig;
import com.terminalbane.agent.BytecodeEditor;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 【CR88c · 底层手段 A1 离线回归】验证两件事：
 * 1) 永爱 {@code FieldHandler.getField} 的调用点被改指 {@code HookBridge.fwRealGet} 后，
 *    读回的是**真实字段值**，不是它 handler 返回的伪装值；
 * 2) 第三方类直接 {@code GETFIELD} 我方 {@code AgentConfig} 实例字段时，被改成类型默认值（false），
 *    不会把真实开关暴露给对手。
 *
 * <p>测试类故意放在 {@code com.wzz.forever_love_sword.core.hook} 包：这样 stub 的 owner 与
 * 永爱真实 handler 完全一致，能真正走到 {@code isYongaiFieldHandler} 分支。
 */
public final class TestFieldReadGuard {

    public static class Target {
        public String value = "REAL";
    }

    public static class Writer {
        public static Object read(Target t) {
            return FieldHandler.getField(t, "value");
        }

        public static void write(Target t, String v) {
            FieldHandler.setField(t, "value", v);
        }

        public static boolean readFlag(AgentConfig c) {
            return c.fieldWriteGuard;
        }
    }

    private static final class L extends ClassLoader {
        L() {
            super(TestFieldReadGuard.class.getClassLoader());
        }

        Class<?> def(byte[] b) {
            return defineClass(null, b, 0, b.length);
        }
    }

    private static byte[] bytes(String name) throws Exception {
        InputStream in = TestFieldReadGuard.class.getResourceAsStream("/" + name);
        if (in == null) {
            throw new IllegalStateException("找不到 class 资源：" + name);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("terminalbane.drill", "com.wzz.forever_love_sword");
        AgentConfig cfg = new AgentConfig();
        cfg.fieldReadGuard = true;
        cfg.onlyDrillScope = true;

        byte[] b = bytes("com/wzz/forever_love_sword/core/hook/TestFieldReadGuard$Writer.class");
        byte[] out = BytecodeEditor.process(b, cfg,
                "com/wzz/forever_love_sword/core/hook/TestFieldReadGuard$Writer");
        if (out == null) {
            throw new AssertionError("A1 测试：BytecodeEditor 没有改写 Writer");
        }
        Class<?> cw = new L().def(out);

        Target t = new Target();
        Object real = cw.getMethod("read", Target.class).invoke(null, t);
        if (!"REAL".equals(real)) {
            throw new AssertionError("A1 测试失败：FieldHandler.getField 未被改指真实读，返回=" + real);
        }

        cw.getMethod("write", Target.class, String.class).invoke(null, t, "NEW");
        if (!"NEW".equals(t.value)) {
            throw new AssertionError("A2 补强测试失败：FieldHandler.setField 未落到真实字段，值=" + t.value);
        }

        AgentConfig realCfg = new AgentConfig();
        realCfg.fieldWriteGuard = true;
        boolean flag = (Boolean) cw.getMethod("readFlag", AgentConfig.class).invoke(null, realCfg);
        if (flag) {
            throw new AssertionError("A1 测试失败：第三方 GETFIELD 仍读到我方真实开关 true");
        }
        System.out.println("PASS TestFieldReadGuard：真实读 + 真实写 + 配置读默认值");
    }
}

/** 与永爱真实 handler 同 owner 的 stub：返回伪装值，正常调用不应被业务看到。 */
final class FieldHandler {
    private FieldHandler() {
    }

    public static Object getField(Object o, String name) {
        return "FAKE";
    }

    public static void setField(Object o, String name, Object value) {
        // 故意什么都不做：若调用点没被改指，目标字段不会被写成 NEW
    }
}
