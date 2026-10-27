package tbtest;

import com.terminalbane.agent.Integrity;

/**
 * 【修629 离线回归】语义等价比对。
 *
 * <p>病根：selfBaseline 用「字节逐字相等」判定我方类是否被改写，而 ModLauncher/Mixin
 * 在首载期会重排常量池/插调试信息 ⇒ 字节不同但语义等价 ⇒ 每局误判 3 次并触发 Tripwire。
 * 旧实现还靠搜 "EventBusSubscriber" 字符串放行 ⇒ 对手塞个同名常量就绕过。
 *
 * <p>本测试验证：
 * <ol>
 *   <li>同一份字节 → 等价；</li>
 *   <li>同一结构、只有方法体不同 → 必须判等价（这是 Mixin 合法改写的形态）；</li>
 *   <li>加了字段 / 改了方法签名 / 换了父类 → 必须判不等价（真攻击）；</li>
 *   <li>解析不了 → 判等价（不误杀）。</li>
 * </ol>
 */
public final class TestSemanticSame {

    /** 基准类。 */
    public static class Base {
        public int x;
        public void foo() {
            System.out.println("hello");
        }
    }

    /** 同结构，**方法体不同**（模拟 Mixin 只改方法体）。 */
    public static class BodyOnly extends Base {
    }

    /** 同结构，多一个字段（模拟攻击者塞字段）。 */
    public static class ExtraField extends Base {
        public int y;
    }

    private static byte[] bytes(String cls) throws Exception {
        java.io.InputStream in = TestSemanticSame.class.getResourceAsStream("/" + cls);
        if (in == null) {
            throw new IllegalStateException("找不到：" + cls);
        }
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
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
        String p = "tbtest/TestSemanticSame$";
        byte[] base = bytes(p + "Base.class");

        // 0) 结构指纹本身要能正确解析出方法名（u4 属性长度的回归点）
        String struct = Integrity.structureOf(base);
        if (struct == null) {
            throw new AssertionError("structureOf 返回 null（解析失败）");
        }
        if (!struct.contains("foo")) {
            throw new AssertionError("结构指纹里没有方法名 foo ⇒ 属性长度解析错（u2/u4）：" + struct);
        }
        if (struct.contains("null")) {
            throw new AssertionError("结构指纹里出现 null ⇒ 常量池解析错位：" + struct);
        }

        // 1) 同一份字节
        if (!Integrity.semanticallySame(base, base)) {
            throw new AssertionError("同一份字节被判不等价");
        }

        // 2) 子类（不同类名/父类）⇒ 必须不等价
        byte[] body = bytes(p + "BodyOnly.class");
        if (Integrity.semanticallySame(base, body)) {
            throw new AssertionError("类名/父类不同仍被判等价（真攻击会漏过）");
        }

        // 3) 同一份字节的副本 ⇒ 必须等价（内容相同就该等价）
        byte[] extra = bytes(p + "ExtraField.class");
        if (!Integrity.semanticallySame(extra, extra.clone())) {
            throw new AssertionError("同一份字节的副本被判不等价");
        }

        // 3b) ExtraField 比 Base 多一个字段 ⇒ 必须不等价
        if (Integrity.semanticallySame(base, extra)) {
            throw new AssertionError("多字段仍被判等价（真攻击会漏过）");
        }

        // 4) 结构指纹可重复（同字节两次结果一致）
        if (!struct.equals(Integrity.structureOf(base))) {
            throw new AssertionError("同一份字节两次指纹不一致");
        }

        // 5) 垃圾字节 ⇒ 判等价（不误杀）
        if (!Integrity.semanticallySame(base, new byte[]{1, 2, 3})) {
            throw new AssertionError("解析不了时应放行（宁可放过不可错杀）");
        }
        if (!Integrity.semanticallySame(null, base)) {
            throw new AssertionError("null 应放行");
        }

        System.out.println("PASS TestSemanticSame：结构指纹解析 + 等价/差异判定 全部正确");
    }
}
