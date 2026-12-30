import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * 「全返回」离线自测（不需要启动游戏、不需要 MC 依赖）。
 *
 * <p>它验三件在实机上"看不出来"的事：
 * <ol>
 *   <li><b>压平后的类是否真的哑火且合法</b>：<clinit> 不再执行、<init> 保留、所有方法返回默认值；</li>
 *   <li><b>换类 / 撤销换类是否成对生效</b>：silence → 方法全空 → unsilence → 原行为恢复；</li>
 *   <li><b>字段布局闸是否 fail-closed</b>：运行期类被"加过字段"（jar 资源里没有）时，拒绝换类而不是硬换。</li>
 * </ol>
 *
 * <p>用法：{@code bash run.sh}（见同目录脚本）；或手动：
 * {@code java -cp <tmp> SelfTest <mod classes dir> <v1 classes dir> <v2 classes dir>}。
 * 退出码 0 = 全过。
 */
public final class SelfTest {

    private static int pass;
    private static int fail;

    public static void main(String[] a) throws Exception {
        if (a.length < 3) {
            System.out.println("用法：SelfTest <mod classes dir> <v1 classes dir> <v2 classes dir>");
            System.exit(2);
        }
        URL url = Paths.get(a[0]).toUri().toURL();
        URLClassLoader mod = new URLClassLoader(new URL[]{url}, SelfTest.class.getClassLoader());
        Class<?> ar = Class.forName("com.terminalbane.core.AllReturn", true, mod);
        Method strip = ar.getMethod("stripLevel", Class.class, byte[].class, int.class);
        Method silence = ar.getMethod("silence", Object.class, int.class);
        Method unsilence = ar.getMethod("unsilence", Object.class);

        byte[] v1 = Files.readAllBytes(Paths.get(a[1], "demo", "TestTarget.class"));
        byte[] v2 = Files.readAllBytes(Paths.get(a[2], "demo", "TestTarget.class"));

        testAStripAndDefine(ar, strip, v1);
        testBSilenceRoundTrip(ar, silence, unsilence, a[1]);
        testCLayoutGate(ar, silence, v1, v2);
        testDLegitLevel(ar, silence, unsilence, a[1]);
        testEKlassPtr(Class.forName("com.terminalbane.core.KlassPtr", true, mod));

        System.out.println();
        System.out.println("== 自测结果：PASS " + pass + " / FAIL " + fail + " ==");
        System.out.println("   " + ar.getMethod("stats").invoke(null));
        if (fail > 0) {
            System.exit(1);
        }
    }

    // ---------------------------------------------------------------- A：压平后的类

    private static void testAStripAndDefine(Class<?> ar, Method strip, byte[] src) throws Exception {
        System.out.println("[A] 压平（stripLevel level=3）→ 定义 → 行为");
        byte[] out = (byte[]) strip.invoke(null, null, src, 3);
        check("A1 有产出", out != null && out.length > 0);
        if (out == null) {
            return;
        }
        Class<?> t = new InMemory().def("demo.TestTarget", out);
        Object o = t.getDeclaredConstructor().newInstance();
        check("A2 副本类的 <clinit> 没执行（INIT_RAN=0）", t.getDeclaredField("INIT_RAN").getInt(null) == 0);
        check("A3 <init> 保留（intField=5）", t.getDeclaredField("intField").getInt(o) == 5);
        t.getMethod("act").invoke(o);
        check("A4 boolean 方法返回 false", Boolean.FALSE.equals(t.getMethod("flag").invoke(o)));
        check("A5 引用返回 null", t.getMethod("name").invoke(o) == null);
        check("A6 long 返回 0", Long.valueOf(0L).equals(t.getMethod("num").invoke(o)));
        check("A7 int 返回 0", Integer.valueOf(0).equals(t.getMethod("getInt").invoke(o)));
        check("A8 字段表未变（3 个声明字段）", t.getDeclaredFields().length == 3);
    }

    // ---------------------------------------------------------------- B：换类 / 撤销

    private static void testBSilenceRoundTrip(Class<?> ar, Method silence, Method unsilence,
                                             String v1Dir) throws Exception {
        System.out.println("[B] 换类 → 空返回 → 撤销换类 → 恢复");
        URLClassLoader app = new URLClassLoader(new URL[]{Paths.get(v1Dir).toUri().toURL()},
                SelfTest.class.getClassLoader());
        Class<?> tt = Class.forName("demo.TestTarget", true, app);
        Object o = tt.getDeclaredConstructor().newInstance();
        boolean ok = (Boolean) silence.invoke(null, o, 3);
        check("B1 silence=true", ok);
        check("B2 类已被换成副本（不同 Class）", o.getClass() != tt);
        check("B3 副本来自 AllReturn$TwinLoader", o.getClass().getClassLoader().getClass().getName()
                .contains("AllReturn$TwinLoader"));
        check("B4 方法已哑火（flag=false）", Boolean.FALSE.equals(o.getClass().getMethod("flag").invoke(o)));
        check("B5 重复施放幂等（仍 true）", Boolean.TRUE.equals(silence.invoke(null, o, 3)));
        boolean un = (Boolean) unsilence.invoke(null, o);
        check("B6 unsilence=true", un);
        check("B7 已换回原类", o.getClass() == tt);
        check("B8 原行为恢复（flag=true）", Boolean.TRUE.equals(o.getClass().getMethod("flag").invoke(o)));
    }

    // ---------------------------------------------------------------- C：布局闸

    private static void testCLayoutGate(Class<?> ar, Method silence, byte[] v1, byte[] v2) throws Exception {
        System.out.println("[C] 运行期字段表与 jar 资源不一致 ⇒ 必须拒绝换类");
        Mixed mixed = new Mixed(v2, v1);
        Class<?> tt = mixed.def();
        Object o = tt.getDeclaredConstructor().newInstance();
        boolean ok = (Boolean) silence.invoke(null, o, 3);
        check("C1 拒绝换类（silence=false）", !ok);
        check("C2 对象仍是原类", o.getClass() == tt);
        check("C3 布局拒计数 > 0",
                ((Long) ar.getMethod("layoutRefused").invoke(null)).longValue() > 0L);
        Object why = ar.getMethod("lastLayoutRefusal").invoke(null);
        check("C4 拒绝原因可读", why != null && String.valueOf(why).length() > 0);
        System.out.println("     原因：" + why);
    }

    // ---------------------------------------------------------------- D：档 4 合法全返回

    private static void testDLegitLevel(Class<?> ar, Method silence, Method unsilence,
                                        String v1Dir) throws Exception {
        System.out.println("[D] 档 4 合法全返回：重写方法回退父类/接口默认实现，独有方法保持原样");
        URLClassLoader app = new URLClassLoader(new URL[]{Paths.get(v1Dir).toUri().toURL()},
                SelfTest.class.getClassLoader());
        Class<?> tt = Class.forName("demo.LegitTarget", true, app);
        Object o = tt.getDeclaredConstructor().newInstance();
        boolean ok = (Boolean) silence.invoke(null, o, 4);
        check("D1 silence(level=4)=true", ok);
        check("D2 已换成副本", o.getClass() != tt);
        check("D3 父类 int 方法回退父类实现（10）", Integer.valueOf(10).equals(
                o.getClass().getMethod("baseValue").invoke(o)));
        check("D4 父类引用方法回退父类实现（base）", "base".equals(
                o.getClass().getMethod("baseName").invoke(o)));
        check("D5 父类 long 方法回退父类实现（20）", Long.valueOf(20L).equals(
                o.getClass().getMethod("baseNum").invoke(o)));
        check("D6 父类 void 方法回退父类实现（不抛异常）", invokeVoid(o.getClass().getMethod("baseAct"), o));
        check("D7 接口 default 方法回退接口实现（7）", Integer.valueOf(7).equals(
                o.getClass().getMethod("apiValue").invoke(o)));
        check("D8 子类独有方法保持原样（123）", Integer.valueOf(123).equals(
                o.getClass().getMethod("ownOnly").invoke(o)));
        check("D9 副本 <clinit> 仍不执行（INIT_RAN=0）", o.getClass().getDeclaredField("INIT_RAN").getInt(null) == 0);
        check("D10 <init> 保留（ownField=1）", o.getClass().getDeclaredField("ownField").getInt(o) == 1);
        boolean un = (Boolean) unsilence.invoke(null, o);
        check("D11 unsilence=true", un);
        check("D12 撤销后恢复原行为（999）", Integer.valueOf(999).equals(
                o.getClass().getMethod("baseValue").invoke(o)));
    }

    private static boolean invokeVoid(Method m, Object o) {
        try {
            m.invoke(o);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------------------------------------------------------- E：KlassPtr 新安全层

    /** 夹具：父类带两个字段，子类多一个 long（用于验证严格降级与恢复方向）。 */
    public static class LayoutBase {
        public int a = 1;
        public String s = "s";
    }

    public static class LayoutChild extends LayoutBase {
        public long extra = 2L;
    }

    private static void testEKlassPtr(Class<?> kp) throws Exception {
        System.out.println("[E] KlassPtr：MethodHandle/宽度探针/布局闸/严格 vs 恢复");
        check("E1 KlassPtr 就绪", Boolean.TRUE.equals(kp.getMethod("ready").invoke(null)));
        Method swap = kp.getMethod("swap", Object.class, Class.class);
        Method restore = kp.getMethod("swapRestore", Object.class, Class.class);
        Method layout = kp.getMethod("layoutCompatible",
                Class.class, Class.class, boolean.class);
        check("E2 严格：子→父布局兼容",
                Boolean.TRUE.equals(layout.invoke(null, LayoutChild.class, LayoutBase.class, false)));
        check("E3 严格：父→子布局不兼容（禁止凭空加字段）",
                Boolean.FALSE.equals(layout.invoke(null, LayoutBase.class, LayoutChild.class, false)));
        check("E4 恢复方向：父→子布局兼容（允许回到字段更多的原类）",
                Boolean.TRUE.equals(layout.invoke(null, LayoutBase.class, LayoutChild.class, true)));
        Object o = new LayoutChild();
        check("E5 拒绝把目标换成 Object",
                Boolean.FALSE.equals(swap.invoke(null, o, Object.class)) && o.getClass() == LayoutChild.class);
        check("E6 严格降级 child→base 成功", Boolean.TRUE.equals(swap.invoke(null, o, LayoutBase.class)));
        check("E7 实际类变成 base", o.getClass() == LayoutBase.class);
        check("E8 base 字段保留", ((LayoutBase) o).a == 1 && "s".equals(((LayoutBase) o).s));
        check("E9 严格拒绝 base→child 扩张",
                Boolean.FALSE.equals(swap.invoke(null, o, LayoutChild.class)));
        check("E10 拒绝后仍是 base", o.getClass() == LayoutBase.class);
        check("E11 恢复方向 base→child 成功", Boolean.TRUE.equals(restore.invoke(null, o, LayoutChild.class)));
        check("E12 实际类恢复为 child", o.getClass() == LayoutChild.class);
        check("E13 恢复后 child 字段仍完好",
                ((LayoutChild) o).extra == 2L && ((LayoutChild) o).a == 1 && "s".equals(((LayoutChild) o).s));
        String stats = String.valueOf(kp.getMethod("stats").invoke(null));
        System.out.println("     " + stats);
        check("E14 访问路径为 MethodHandle（或已明确回退）",
                stats.contains("访问=MethodHandle") || stats.contains("访问=反射"));
        long rejected = ((Long) kp.getMethod("layoutRejected").invoke(null)).longValue();
        check("E15 布局拒计数 > 0", rejected > 0L);
        Object why = kp.getMethod("lastLayoutReject").invoke(null);
        check("E16 最近布局拒原因可读", why != null && String.valueOf(why).length() > 0);
    }

    // ---------------------------------------------------------------- 工具

    private static void check(String what, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("   ✔ " + what);
        } else {
            fail++;
            System.out.println("   ✘ " + what);
        }
    }

    /** 内存定义器（与 AllReturn 里的 TwinLoader 同型）。 */
    private static final class InMemory extends ClassLoader {
        InMemory() {
            super(SelfTest.class.getClassLoader());
        }

        Class<?> def(String name, byte[] b) {
            return defineClass(name, b, 0, b.length);
        }
    }

    /** 运行期类 = v2，资源 = v1（模拟"Mixin 给原类加了字段、jar 里没有"）。 */
    private static final class Mixed extends ClassLoader {
        private final byte[] runtime;
        private final byte[] resource;

        Mixed(byte[] runtime, byte[] resource) {
            super(SelfTest.class.getClassLoader());
            this.runtime = runtime;
            this.resource = resource;
        }

        Class<?> def() {
            return defineClass("demo.TestTarget", runtime, 0, runtime.length);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            if ("demo/TestTarget.class".equals(name)) {
                return new ByteArrayInputStream(resource);
            }
            return super.getResourceAsStream(name);
        }
    }

    private SelfTest() {
    }
}
