package tbtest;

import com.terminalbane.agent.AgentConfig;
import com.terminalbane.agent.BytecodeEditor;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;

/**
 * 【修635 · 2026-10-28】A1 字段读闸**不得打自己人** —— 离线回归。
 *
 * <p>事故（10-27 18:47 局 actions.log 39 条 fieldRead，10-25 21:00 局 6 条）：
 * 我方 mixin 注入进原版类后，handler 名形如 `handler$zdk000$terminalbane$takeoverGetHealth`；
 * 它在 handler 里读 {@code BaneConfig.packetGuard} 判断"这个功能开没开"。
 * A1 的字段读闸只看"**被改写的类**是不是 com/terminalbane/*"，
 * 而 handler 的**宿主是 net.minecraft.*** ⇒ 被当成第三方 ⇒ 读点被改成 iconst_0=false
 * ⇒ 守卫自己把自己关了（packetGuard / hudRescue / dataWriteGuard / hmbAttackCompat /
 * voidDescent / wardDeathGuard / teleportGuard / kickGuard / invGuard / blockParticles …）。
 *
 * <p>本测试在**同一个类里**放两个方法做对照：
 * <ul>
 *   <li>{@code handler$zqa000$terminalbane$guard}：我方 handler ⇒ 必须读到真实值 true；</li>
 *   <li>{@code thirdPartyProbe}：第三方普通方法 ⇒ 必须读到默认值 false（A1 仍然有效）。</li>
 * </ul>
 * 只断言"字节里出现 iconst_0"不够：必须**真的加载改写后的类并调用**，
 * 否则栈错位 / VerifyError 要到真实游戏里才炸。
 */
public final class TestFieldReadSelfHarm {

    public static class Probe {
        /** 模拟我方 mixin handler：读真实开关（期望 true）。 */
        public static boolean handler$zqa000$terminalbane$guard(AgentConfig cfg) {
            return cfg.fieldReadGuard;
        }

        /** 模拟第三方读点：应被 A1 改成 false。 */
        public static boolean thirdPartyProbe(AgentConfig cfg) {
            return cfg.fieldReadGuard;
        }
    }

    private static final class L extends ClassLoader {
        L() {
            super(TestFieldReadSelfHarm.class.getClassLoader());
        }

        Class<?> def(byte[] b) {
            return defineClass(null, b, 0, b.length);
        }
    }

    private static byte[] bytes(String name) throws Exception {
        InputStream in = TestFieldReadSelfHarm.class.getResourceAsStream("/" + name);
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
        AgentConfig cfg = new AgentConfig();
        cfg.fieldReadGuard = true;   // 真实值 = true（"开关开着"）

        byte[] orig = bytes("tbtest/TestFieldReadSelfHarm$Probe.class");
        byte[] out = BytecodeEditor.process(orig, cfg, "tbtest/TestFieldReadSelfHarm$Probe");
        if (out == null) {
            throw new AssertionError("A1 回归：BytecodeEditor 完全没改写 Probe（连第三方读点都没动）");
        }

        Class<?> c = new L().def(out);
        Method ours = c.getMethod("handler$zqa000$terminalbane$guard", AgentConfig.class);
        Method third = c.getMethod("thirdPartyProbe", AgentConfig.class);

        boolean oursVal = (Boolean) ours.invoke(null, cfg);
        boolean thirdVal = (Boolean) third.invoke(null, cfg);

        if (!oursVal) {
            throw new AssertionError("A1 自伤未修：我方 handler 读 AgentConfig.fieldReadGuard 仍被改成 false");
        }
        if (thirdVal) {
            throw new AssertionError("A1 判据被削弱：第三方普通方法仍读到了真实开关 true");
        }
        System.out.println("PASS TestFieldReadSelfHarm：我方 handler 读到真实值 / 第三方读点仍被改默认值");
    }
}
