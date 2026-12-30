package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * 【P2-11】加密类载荷加载器：关键 3~5 类在 jar 里只以密文（com/terminalbane/enc/eN.enc）存在，
 * 启动极早期由本类解密并用 MethodHandles.Lookup.defineClass 定义进同一个应用类加载器。
 *
 * <p>为什么：jar 明文反编译即可见封印名单/判据/阈值表。加密后至少先要知道密钥并自行解密；
 * 这不是密码学强度保护，只是把"直接读字符串/反编译"的成本抬高。
 *
 * <p>调试开关：
 * <ul>
 *   <li>构建期 TB_PLAIN_PAYLOAD=1 ⇒ 不加密，jar 里保留明文关键类（勿出货）；</li>
 *   <li>运行期 -Dtb.plainClass=1 或环境变量 TB_PLAIN_CLASS=1 ⇒ 跳过解密定义（也只对明文调试包有效）。</li>
 * </ul>
 */
public final class EncPayload {

    private static final byte[] KEY = {
            (byte) 0x5D, (byte) 0xA3, (byte) 0x17, (byte) 0xE9,
            (byte) 0x6B, (byte) 0x2F, (byte) 0xC4, (byte) 0x8E,
            (byte) 0x39, (byte) 0xF1, (byte) 0x74, (byte) 0xA8,
            (byte) 0x0E, (byte) 0xB6, (byte) 0xD2, (byte) 0x4C
    };

    /** 与 agent/build/enc-list.txt 顺序严格一致。 */
    private static final String[] CLASSES = {
            "com.terminalbane.agent.AgentObf",
            "com.terminalbane.agent.NameMatch",
            "com.terminalbane.agent.AllReturnShape",
            "com.terminalbane.agent.BanePipeline"
    };

    private static volatile boolean installed = false;
    private static volatile String STATUS = "未安装";

    private EncPayload() {
    }

    /** 把密文类载荷解密并定义进当前类加载器；幂等。 */
    public static synchronized void install() {
        if (installed) {
            return;
        }
        String plain = System.getProperty("tb.plainClass");
        if (plain == null) {
            plain = System.getenv("TB_PLAIN_CLASS");
        }
        if (plain != null && !"0".equals(plain)) {
            STATUS = "明文调试（-Dtb.plainClass=1，跳过解密定义）";
            installed = true;
            System.err.println("[P2-11 加密载荷] " + STATUS);
            return;
        }
        // 明文调试包（TB_PLAIN_PAYLOAD=1 构建）：密文不存在但明文类在
        boolean hasEnc = resource("/com/terminalbane/enc/e0.enc") != null;
        if (!hasEnc) {
            boolean hasPlain = resource("/com/terminalbane/agent/AgentObf.class") != null;
            if (hasPlain) {
                STATUS = "明文调试包（未加密）";
                installed = true;
                System.err.println("[P2-11 加密载荷] " + STATUS);
                return;
            }
            STATUS = "失败：缺少密文资源且无明文类";
            throw new IllegalStateException("[P2-11 加密载荷] " + STATUS);
        }
        Method defineClass;
        try {
            defineClass = MethodHandlesLookupDefine.resolve();
        } catch (Throwable t) {
            STATUS = "失败：当前 JVM 不支持 Lookup.defineClass（需要 Java 9+）";
            throw new IllegalStateException("[P2-11 加密载荷] " + STATUS, t);
        }
        int ok = 0;
        for (int idx = 0; idx < CLASSES.length; idx++) {
            String cn = CLASSES[idx];
            try {
                byte[] enc = readAll(resource("/com/terminalbane/enc/e" + idx + ".enc"));
                if (enc == null || enc.length < 32) {
                    throw new IllegalStateException("密文缺失或过短: e" + idx + ".enc");
                }
                byte[] dec = decrypt(enc, idx);
                if (dec.length < 8 || (dec[0] & 0xFF) != 0xCA || (dec[1] & 0xFF) != 0xFE) {
                    throw new IllegalStateException("解密后不是合法 class 头: " + cn);
                }
                defineClass.invoke(MethodHandles.lookup(), (Object) dec);
                ok++;
            } catch (Throwable t) {
                Throwable cause = t;
                if (t instanceof InvocationTargetException && ((InvocationTargetException) t).getCause() != null) {
                    cause = ((InvocationTargetException) t).getCause();
                }
                STATUS = "失败@第" + idx + "类 " + cn + "：" + cause;
                installed = true;
                System.err.println("[P2-11 加密载荷] " + STATUS);
                throw new IllegalStateException("[P2-11 加密载荷] " + STATUS, cause);
            }
        }
        installed = true;
        STATUS = "已解密定义 " + ok + "/" + CLASSES.length + " 类";
        System.err.println("[P2-11 加密载荷] " + STATUS);
    }

    /** 统计行片段。 */
    public static String line() {
        return STATUS;
    }

    private static byte[] decrypt(byte[] enc, int idx) {
        byte[] out = new byte[enc.length];
        int mask = (idx * 0x3B + 0xA5) & 0xFF;
        for (int i = 0; i < enc.length; i++) {
            out[i] = (byte) (enc[i] ^ KEY[(i + idx * 7) % KEY.length] ^ mask);
        }
        return out;
    }

    private static InputStream resource(String path) {
        try {
            return EncPayload.class.getResourceAsStream(path);
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
                /* 允许忽略关闭异常 */
            }
        }
    }

    /** 通过反射拿 MethodHandles.Lookup.defineClass（release 8 编译期无此 API）。 */
    private static final class MethodHandlesLookupDefine {
        private MethodHandlesLookupDefine() {
        }

        static Method resolve() throws Exception {
            Class<?> lk = Class.forName("java.lang.invoke.MethodHandles$Lookup");
            return lk.getMethod("defineClass", byte[].class);
        }
    }
}
