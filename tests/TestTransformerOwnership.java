package tbtest;

import com.terminalbane.agent.TransformerEvictor;
import com.terminalbane.agent.TransformerProxy;

/**
 * 【修631 离线回归】「我方 transformer」身份判定。
 *
 * <p>病根：我方注册的是 TransformerProxy 用 Proxy.newProxyInstance 包出来的**动态代理**，
 * 运行时类名是 com.sun.proxy.$ProxyN，**不以 com.terminalbane. 开头**。
 * 旧判据 `t.getClass().getName().startsWith("com.terminalbane.")` 恒不成立
 * ⇒ 台账每局刷 70 次「疑被 removeTransformer 摘除」，全是误报。
 *
 * <p>本测试验证：
 * <ol>
 *   <li>代理实例能被 TransformerProxy.isOurs 认出；</li>
 *   <li>代理类名确实不是 com.terminalbane.* （证明旧判据必错）；</li>
 *   <li>TransformerEvictor.isOurs 对代理返回 true；</li>
 *   <li>陌生对象返回 false（不能把别人的 transformer 认成自己）。</li>
 * </ol>
 */
public final class TestTransformerOwnership {

    /** 最小委托：只要能被 wrap 即可。 */
    public static class Delegate {
        public byte[] transform(Object loader, String name, Object clazz, Object pd, byte[] b) {
            return null;
        }
    }

    public static void main(String[] args) throws Exception {
        Object proxy = TransformerProxy.wrap(new Delegate());
        if (proxy == null) {
            throw new AssertionError("wrap 返回 null（代理没包出来）");
        }

        String proxyName = proxy.getClass().getName();

        // 1) 证明旧判据必错：代理类名不是 com.terminalbane.*
        if (proxyName.startsWith("com.terminalbane.")) {
            throw new AssertionError("代理类名居然以 com.terminalbane. 开头（与 JDK 行为不符）：" + proxyName);
        }

        // 2) 新判据必须认出来
        if (!TransformerProxy.isOurs(proxy)) {
            throw new AssertionError("TransformerProxy.isOurs 没认出自家代理：" + proxyName);
        }

        // 3) Evictor 侧同样要认（它才是台账判据的调用方）
        java.lang.reflect.Method m = TransformerEvictor.class.getDeclaredMethod("isOurs", Object.class);
        m.setAccessible(true);
        Object r = m.invoke(null, proxy);
        if (!Boolean.TRUE.equals(r)) {
            throw new AssertionError("TransformerEvictor.isOurs 没认出自家代理（台账仍会误报「被摘除」）");
        }

        // 4) 陌生对象不能被认成我方
        if (Boolean.TRUE.equals(m.invoke(null, new Object()))) {
            throw new AssertionError("陌生对象被认成我方 transformer（会掩盖真正的摘除）");
        }
        if (Boolean.TRUE.equals(m.invoke(null, (Object) null))) {
            throw new AssertionError("null 被认成我方");
        }

        System.out.println("PASS TestTransformerOwnership：代理类名=" + proxyName
                + "（旧判据必错已证）；isOurs 正确认出自家代理，陌生对象不误认");
    }
}
