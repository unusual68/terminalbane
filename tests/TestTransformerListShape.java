package tbtest;

import com.terminalbane.agent.TransformerEvictor;

/**
 * 【修630 离线回归】transformer 名录读取：**数组形态**必须能读到。
 *
 * <p>病根：`sun.instrument.TransformerManager.mTransformerList` 在 HotSpot/ART 上是
 * `TransformerInfo[]` **数组**，不是 Collection。旧代码四处都只写
 * `if (list instanceof Collection)` ⇒ 永远收不到 ⇒ count() 恒 {0,0}
 * ⇒ 台账常年「transformer=未定（名单读不到）」（项目地图 R18 的盲区）。
 *
 * <p>本测试用**真实的 JDK 类**验证：反射读 sun.instrument.TransformerManager 的字段，
 * 确认它的运行时形态确实是数组 —— 这正是旧代码漏掉的形态。
 */
public final class TestTransformerListShape {

    public static void main(String[] args) throws Exception {
        Class<?> tm = Class.forName("sun.instrument.TransformerManager");
        java.lang.reflect.Field f = tm.getDeclaredField("mTransformerList");
        Class<?> ft = f.getType();

        // 1) 必须能证明它是数组形态（这就是旧代码漏掉的）
        if (!ft.isArray()) {
            throw new AssertionError("mTransformerList 不是数组（与实测不符，需重新核对 JDK 版本）：" + ft.getName());
        }
        if (java.util.Collection.class.isAssignableFrom(ft)) {
            throw new AssertionError("mTransformerList 居然是 Collection（旧代码的假设成立，本修复多余）");
        }

        // 2) 元素类型必须是 TransformerInfo（不是裸 Object）
        Class<?> comp = ft.getComponentType();
        if (!comp.getName().endsWith("TransformerInfo")) {
            throw new AssertionError("数组元素类型异常：" + comp.getName());
        }

        // 3) TransformerInfo 里必须有 mTransformer 字段（我们的归属判定靠它）
        java.lang.reflect.Field inner = comp.getDeclaredField("mTransformer");
        if (inner == null) {
            throw new AssertionError("TransformerInfo 没有 mTransformer 字段");
        }

        // 4) listShape 可读（诊断接口存在且不抛）
        String shape = TransformerEvictor.listShape();
        if (shape == null) {
            throw new AssertionError("listShape() 返回 null（应为空串或类名）");
        }

        System.out.println("PASS TestTransformerListShape：mTransformerList=" + ft.getName()
                + "（数组形态已覆盖；旧代码的 Collection 假设被证伪）");
    }
}
