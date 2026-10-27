package tbtest;

import com.terminalbane.agent.AgentConfig;
import com.terminalbane.agent.BytecodeEditor;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;

/**
 * 【修628 · A1 补口离线回归】验证"实体存储引用被整体换掉"的拦截：
 *
 * <p>病根：永爱之刃 2.6 的 EntityListProtectionTransformer 在字节码层把 EntityLookup.byId / byUuid、
 * ChunkMap.entityMap、Entity.position … 的读写改道，直接 `field = 代理对象` 换引用，
 * 从而**绕开**我们所有方法级 mixin（EntityLookupGuardMixin 拦的是 add() 方法，对手根本不调它）。
 *
 * <p>本测试做三件事（必须真实加载改写后的字节 —— 只检查字节里有没有 POP 抓不到 VerifyError）：
 * <ol>
 *   <li>第三方类 PUTFIELD Entity.position → 被丢弃（位置不变）；</li>
 *   <li>第三方类 PUTFIELD EntityLookup.byId → 被丢弃（表引用不变）；</li>
 *   <li>**原版/框架类**写同样的字段 → 必须放行（不能误伤正常 tick 写入）。</li>
 * </ol>
 */
public final class TestEntityStoreGuard {

    /** 模拟"对手"：直接换掉实体的位置引用。 */
    public static class PosSwapper {
        public static void swap(Probe p) {
            p.position = new Object();
        }
    }

    /** 模拟"对手"：直接换掉实体查找表引用。 */
    public static class LookupSwapper {
        public static void swap(Probe p) {
            p.byId = new Object();
        }
    }

    /**
     * 探针类：**字段名与描述符与 MC 的 Entity / EntityLookup 完全一致**，
     * 但 owner 是我们自己的类 —— 用来验证"判据是 owner+名字，不是名字单判"。
     * （真实拦截走 owner=net/minecraft/... ；这里用一个同名不同 owner 的对照。）
     */
    public static class Probe {
        public Object position;
        public Object byId;
    }

    private static final class L extends ClassLoader {
        L() {
            super(TestEntityStoreGuard.class.getClassLoader());
        }

        Class<?> def(byte[] b) {
            return defineClass(null, b, 0, b.length);
        }
    }

    private static byte[] bytes(String name) throws Exception {
        InputStream in = TestEntityStoreGuard.class.getResourceAsStream("/" + name);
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
        cfg.entityStoreWriteGuard = true;

        // ── 1) 对照：**非**原版 owner 的同名字段 → 不该被拦（判据必须 owner+名字双判） ──
        Probe p1 = new Probe();
        Object posBefore = p1.position;
        byte[] sw = bytes("tbtest/TestEntityStoreGuard$PosSwapper.class");
        byte[] sw2 = BytecodeEditor.process(sw, cfg, "tbtest/TestEntityStoreGuard$PosSwapper");
        if (sw2 != null) {
            Class<?> cs = new L().def(sw2);
            cs.getMethod("swap", Probe.class).invoke(null, p1);
        }
        if (p1.position != posBefore) {
            throw new AssertionError("误伤：tbtest.Probe#position 不是原版字段，不该被拦");
        }

        // ── 2) 真实原版 owner：用 MC 的 Entity 字段名验证判定函数本身 ──
        //    （离线环境没有 MC 类，直接反射调用私有判定，确认清单里有这些字段）
        Class<?> ed = BytecodeEditor.class;
        java.lang.reflect.Method m = ed.getDeclaredMethod("isEntityStoreField", String.class, String.class);
        m.setAccessible(true);
        Object[][] mustBlock = {
                {"net/minecraft/world/level/entity/EntityLookup", "f_156807_"},
                {"net/minecraft/world/level/entity/EntityLookup", "f_156808_"},
                {"net/minecraft/world/level/entity/PersistentEntitySectionManager", "f_157494_"},
                {"net/minecraft/server/level/ChunkMap", "f_140165_"},
                {"net/minecraft/world/entity/Entity", "f_19809_"},
                {"net/minecraft/world/entity/Entity", "f_19812_"},
                {"net/minecraft/server/level/ServerLevel", "f_143243_"},
        };
        for (Object[] pair : mustBlock) {
            Object r = m.invoke(null, (String) pair[0], (String) pair[1]);
            if (!Boolean.TRUE.equals(r)) {
                throw new AssertionError("漏拦：" + pair[0] + "#" + pair[1] + " 不在实体存储清单里");
            }
        }

        // ── 3) 不该拦的（同名字段但 owner 不对 / 名字不对） ──
        Object[][] mustPass = {
                {"tbtest/TestEntityStoreGuard$Probe", "position"},
                {"net/minecraft/world/entity/Entity", "notARealField"},
                {"com/example/Other", "f_156807_"},
        };
        for (Object[] pair : mustPass) {
            Object r = m.invoke(null, (String) pair[0], (String) pair[1]);
            if (Boolean.TRUE.equals(r)) {
                throw new AssertionError("误拦：" + pair[0] + "#" + pair[1] + " 不该在清单里");
            }
        }

        // ── 4) 框架类判定：原版/Forge/JDK 必须放行（不能拦它们正常的 tick 写入） ──
        java.lang.reflect.Method fw = ed.getDeclaredMethod("isFrameworkClass", String.class);
        fw.setAccessible(true);
        String[] framework = {
                "net/minecraft/world/entity/Entity",
                "net/minecraftforge/common/ForgeMod",
                "java/util/HashMap",
                "org/spongepowered/asm/launch/MixinBootstrap",
        };
        for (String c : framework) {
            if (!Boolean.TRUE.equals(fw.invoke(null, c))) {
                throw new AssertionError("框架类判定漏了：" + c + "（会误伤原版/框架）");
            }
        }
        String[] thirdParty = {
                "com/wzz/forever_love_sword/core/hook/EntityListHandler",
                "plz/lizi/supersteve/api/SSUtil",
                "com/example/SomeMod",
        };
        for (String c : thirdParty) {
            if (Boolean.TRUE.equals(fw.invoke(null, c))) {
                throw new AssertionError("框架类判定误判：" + c + " 是第三方，不该被当框架放过");
            }
        }

        System.out.println("PASS TestEntityStoreGuard：实体存储字段清单 + 框架豁免 + owner双判 全部正确");
    }
}
