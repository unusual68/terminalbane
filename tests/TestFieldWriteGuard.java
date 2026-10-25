package tbtest;

import com.terminalbane.agent.AgentConfig;
import com.terminalbane.agent.BytecodeEditor;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;

/**
 * 【CR88b · 底层手段 A2 离线回归】验证两件事：
 * 1) 第三方类直接 PUTFIELD 我方 AgentConfig 字段 → 被原地丢弃（字段值不变）；
 * 2) 第三方类 Field.setBoolean 写我方 AgentConfig 字段 → 改指 HookBridge 写闸后拒绝（字段值不变）。
 *
 * <p>为什么必须用"加载改写后的字节再真的调用"：只检查字节里出现 `POP` 不够——
 * 栈错一位就会 VerifyError，而 VerifyError 会在**真实游戏类加载时**才炸。这里用自定义 loader
 * 定义改写后的类，等于把那次校验前移到离线。
 */
public final class TestFieldWriteGuard {

    public static class Writer {
        public static void write(AgentConfig c) {
            c.fieldWriteGuard = false;
        }
    }

    public static class ReflectWriter {
        public static void write(AgentConfig c) throws Exception {
            Field f = AgentConfig.class.getField("fieldWriteGuard");
            f.setBoolean(c, false);
        }
    }

    private static final class L extends ClassLoader {
        L() {
            super(TestFieldWriteGuard.class.getClassLoader());
        }

        Class<?> def(byte[] b) {
            return defineClass(null, b, 0, b.length);
        }
    }

    private static byte[] bytes(String name) throws Exception {
        InputStream in = TestFieldWriteGuard.class.getResourceAsStream("/" + name);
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
        // 反射写闸只对"点名对手"生效；用系统属性把测试类自身点成靶（DrillTargets 会缓存）。
        System.setProperty("terminalbane.drill", "tbtest");
        AgentConfig cfg = new AgentConfig();
        cfg.fieldWriteGuard = true;
        cfg.onlyDrillScope = true;

        AgentConfig direct = new AgentConfig();
        direct.fieldWriteGuard = true;
        byte[] w = bytes("tbtest/TestFieldWriteGuard$Writer.class");
        byte[] w2 = BytecodeEditor.process(w, cfg, "tbtest/TestFieldWriteGuard$Writer");
        if (w2 == null) {
            throw new AssertionError("直写测试：BytecodeEditor 没有改写 Writer");
        }
        Class<?> cw = new L().def(w2);
        cw.getMethod("write", AgentConfig.class).invoke(null, direct);
        if (!direct.fieldWriteGuard) {
            throw new AssertionError("直写测试失败：第三方 PUTFIELD 仍改到了我方字段");
        }

        AgentConfig reflect = new AgentConfig();
        reflect.fieldWriteGuard = true;
        byte[] r = bytes("tbtest/TestFieldWriteGuard$ReflectWriter.class");
        byte[] r2 = BytecodeEditor.process(r, cfg, "tbtest/TestFieldWriteGuard$ReflectWriter");
        if (r2 == null) {
            throw new AssertionError("反射测试：BytecodeEditor 没有改写 ReflectWriter");
        }
        Class<?> cr = new L().def(r2);
        cr.getMethod("write", AgentConfig.class).invoke(null, reflect);
        if (!reflect.fieldWriteGuard) {
            throw new AssertionError("反射测试失败：Field.setBoolean 仍改到了我方字段");
        }
        System.out.println("PASS TestFieldWriteGuard：直写丢弃 + 反射写拒绝");
    }
}
