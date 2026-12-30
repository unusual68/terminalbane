package com.terminalbane.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修290 · 取长补短 B】All-return 工具（对手口中的「silence kill」技术）。
 * <p>
 * 四步：①取目标类的原始字节码 ②把**所有普通方法**体改写成「直接返回默认值」
 * （{@code <init>} 原样保留：JVM 要求构造器先调 {@code super()}，清空会直接 VerifyError；
 *   {@code <clinit>} 在【修1288】改成压平：{@link KlassPtr#swap} 必触发类初始化，
 *   保留它等于替对手把静态自检/注册跑一遍），类名、字段表、常量池引用保持原样
 * ③用一个隔离的 {@link ClassLoader} 定义同名副本类 ④用 {@link KlassPtr} 把目标实例的
 * klass 指针换成副本 ⇒ 该实例的一切方法调用都变成「空返回」，而**不改对手的类**、
 * 不触发对手的类转换器（对手的 transformer 也拦不住已经被换掉的实例）。
 * <p>
 * 安全性（为什么这样改是安全的）：
 * <ul>
 *   <li>只替换 Code 属性内容：类名/字段/常量池不动 ⇒ 副本与原名类**同名同字段**；
 *       【修1288】换前另过一道 {@link #layoutMismatch} 实测校验（逐字段比对运行期偏移），
 *       Mixin/他人 transformer 给原类加过字段时副本会缺字段 ⇒ 拒绝换类，而不是按错布局去写活对象；</li>
 *   <li>新方法体是直线 {@code return}（无分支、无异常表）⇒ 按 JVM 规范可省略 StackMapTable；</li>
 *   <li>{@code <clinit>} 也被清空 ⇒ 副本类初始化时**不会执行对手的静态代码**（不会触发它注册/自检）；</li>
 *   <li>字节码读不到（隐藏类无资源）或没有任何方法体时返回 null / false ⇒ 绝不误改。</li>
 * </ul>
 */
public final class AllReturn {

    /** 隔离加载器：同名类由**不同**加载器定义，不违反「一个加载器一个同名类」。 */
    private static final class TwinLoader extends ClassLoader {
        TwinLoader(ClassLoader parent) {
            super(parent);
        }

        Class<?> def(String name, byte[] bytes, int off, int len) {
            return defineClass(name, bytes, off, len);
        }
    }

    private static final Map<Class<?>, Class<?>> TWINS = new ConcurrentHashMap<>();

    /** 【修1288】父加载器 → 副本加载器：原来"一个目标类一个 TwinLoader"，几十个目标就是几十个常驻加载器。 */
    private static final Map<Object, TwinLoader> TWIN_LOADERS = new ConcurrentHashMap<>();
    private static final Object BOOT_LOADER_KEY = new Object();

    /** 【修1288】副本类 → 原类（撤销换类 / 换档时以原类为源，不拿副本再去造副本）。 */
    private static final Map<Class<?>, Class<?>> TWIN_ORIGIN = new ConcurrentHashMap<>();
    /** 【修1288】副本类 → 档位（同一实例重复施放时判"已哑火"，不再退化成处决链）。 */
    private static final Map<Class<?>, Integer> TWIN_LEVEL = new ConcurrentHashMap<>();

    /**
     * 【修1288】字段布局闸（默认开；{@code -Dtb.allReturnLayoutGate=0} 关）。
     * <p>为什么必须做：{@link #bytesOf} 取的是 **jar 资源**（所有 transformer 之前的那份字节），
     * 运行期类却可能被 Mixin / 他人 transformer 加过字段。文档里"字段布局完全一致"原来只是**假设**，
     * 一旦不成立，换 klass 指针就是按另一套布局读写活对象（静默内存破坏，不报错、不崩在这一行）。
     */
    private static final boolean LAYOUT_GATE =
            !"0".equals(String.valueOf(System.getProperty("tb.allReturnLayoutGate", "1")).trim());
    private static final java.util.concurrent.atomic.AtomicLong LAYOUT_REFUSED =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile String lastLayout = "";

    /** 【修1289】副本缓存上限（超过就整体清空；已被换类的实例不受影响）。 */
    private static final int TWIN_CACHE_MAX = 256;

    private static long okCount;
    private static long failCount;

    /** 【修402】我方“全返回”施放次数（供审计页/自检行）。 */
    private static long useCount;
    private static final java.util.concurrent.atomic.AtomicLong USE =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile String lastUse = "";

    /**
     * 【修426】★禁换类家族★：这些家族的**实例**一旦被换成 Twin 副本类，任何把它强转回原类的
     * 代码当场 {@code ClassCastException}：
     * <ul>
     *   <li>实体渲染器（{@code EntityRenderer.getTextureLocation} 里 {@code (Foo) entity}）；</li>
     *   <li>{@code EntityType} 反查 / {@code instanceof} 分派 / 存档与网络序列化。</li>
     * </ul>
     * 实机铁证（2026-09-26 22:25）：左键「全返回」对篡改型Boss施放成功 ⇒ 下一秒
     * 第三方渲染器强转 ⇒ 类型转换异常（来自隐藏类加载器）⇒ **崩客户端**。
     * <p>与第30~31轮结论一致：换**实体**的类会被 checkcast/instanceof 撕碎 ⇒ 实体一律不换类，
     * 改用常规处决 / 类型清场 / 总攻链条。判据是**类名层级**（不加载任何类）。
     */
    private static final String[] NO_SWAP_SUPERS = {
            "net.minecraft.world.entity.Entity",
            "net.minecraft.world.level.block.entity.BlockEntity",
            // 【修1288】这些"被原版代码按自身类型强转/按类分派"的框架对象，换类当场 CCE：
            //   ItemStack（背包/容器/网络到处是 (ItemStack) 强转）、NBT、网络包、Level、界面、容器菜单。
            "net.minecraft.world.item.ItemStack",
            "net.minecraft.nbt.Tag",
            "net.minecraft.network.protocol.Packet",
            "net.minecraft.world.level.Level",
            "net.minecraft.client.gui.screens.Screen",
            "net.minecraft.world.inventory.AbstractContainerMenu",
    };
    private static final Map<Class<?>, Boolean> FORBIDDEN = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong REFUSED =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile String lastRefusal = "";

    public static String stats() {
        return "AllReturn[ok=" + okCount + " fail=" + failCount + " twins=" + TWINS.size()
                + " 施放=" + USE.get() + " 修426拒=" + REFUSED.get()
                + " 修1288布局拒=" + LAYOUT_REFUSED.get() + "]";
    }

    /** 【修402】一行状态：开关/档位/施放次数（审计页用）。 */
    public static String statusLine() {
        try {
            return (BaneConfig.allReturnEnabled ? "§a开" : "§c关")
                    + "§7（" + levelLabel() + "，施放 " + USE.get() + " 次"
                    + (lastUse.isEmpty() ? "" : "，最近：" + lastUse)
                    + (REFUSED.get() > 0L ? "，§e修426 拒施放 " + REFUSED.get() + " 次"
                    + (lastRefusal.isEmpty() ? "" : "（最近：" + lastRefusal + "）") : "")
                    + (LAYOUT_REFUSED.get() > 0L ? "，§e修1288 布局拒 " + LAYOUT_REFUSED.get() + " 次"
                    + (lastLayout.isEmpty() ? "" : "（最近：" + lastLayout + "）") : "")
                    + "，§7字节源=" + RuntimeBytes.shortLabel()   // 【修1289】实时=用运行期字节造副本来着
                    + "）";
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 【修402】施放一次的台账（内部用）。 */
    public static void noteUse(String what) {
        try {
            USE.incrementAndGet();
            lastUse = what;
        } catch (Throwable ignored) {
        }
    }

    /** 【修402】当前施放次数。 */
    public static long uses() {
        return USE.get();
    }

    /**
     * 【修403】循环档位 1→2→3→4→1（游戏内「潜行+右键**短按**」与界面按钮都调它）。
     * <p>【修705】档 2 现在**真的**做 {@code super} 托管（通用做法ms91.wiki 的 AllSuper）：
     * 只对 **void** 方法生效；若该方法确实重写了父类/接口默认方法，就把方法体写成
     * {@code return super.foo(args)} / {@code return I.super.foo(args)}（直线代码 ⇒ 无需 StackMapTable）；
     * 否则仍返回默认值。档 3 仍把所有方法压成默认 return（最彻底，不做托管）。
     * <p>【学习外部模组 某外部实现】档 4 是「合法全返回」：**所有重写了父类/接口默认方法的
     * 方法**（不限返回类型）改成 {@code return super.foo(args)}，其余方法（子类独有/static/private）
     * 保持原样。这是四档里最不破坏对象基本盘的一档，类似外部模组按类别对子类做整方法回退父类实现。
     */
    public static int cycleLevel() {
        try {
            int lv = BaneConfig.allReturnLevel;
            lv = (lv < LEVEL_VOID || lv >= LEVEL_LEGIT) ? LEVEL_VOID : lv + 1;
            BaneConfig.allReturnLevel = lv;
            return lv;
        } catch (Throwable t) {
            return BaneConfig.allReturnLevel;
        }
    }

    /** 【修403】档位中文名（界面/提示用）。 */
    public static String levelLabel() {
        try {
            int lv = BaneConfig.allReturnLevel;
            if (lv <= LEVEL_VOID) {
                return "档1（只压 void，最隐蔽）";
            }
            if (lv == LEVEL_VOID_SUPER) {
                return "档2（void 方法优先托管父类/接口实现）";
            }
            if (lv == LEVEL_ALL) {
                return "档3（所有方法都返回默认值，最彻底）";
            }
            return "档4（合法全返回：重写方法回退父类/接口实现，其余保持原样）";
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 读目标类原始字节码（jar 资源；隐藏类拿不到 ⇒ null）。 */
    public static byte[] bytesOf(Class<?> target) {
        if (target == null) {
            return null;
        }
        // 【修1289】★优先运行期真实字节★：jar 资源是"所有 transformer 之前"的那份，运行期类可能被
        //   Mixin / 他人 transformer 加过字段 ⇒ 副本与真类布局不一致（上一轮只能靠布局闸拒绝）。
        //   走 agent 的 retransform 抓字节通道拿到"过完所有 transformer"的字节，副本与真类逐字节同源。
        //   agent 不在 / 拒绝 / 父类解析不到 ⇒ 返回 null，回落到下面的 jar 资源 + 布局闸（行为不变）。
        byte[] live = RuntimeBytes.of(target);
        if (live != null) {
            return live;
        }
        byte[] cached = RESOURCE_BYTES.get(target);
        if (cached != null) {
            return cached;
        }
        String res = target.getName().replace('.', '/') + ".class";
        try (InputStream in = target.getClassLoader() != null
                ? target.getClassLoader().getResourceAsStream(res)
                : ClassLoader.getSystemResourceAsStream(res)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            byte[] got = bos.toByteArray();
            if (RESOURCE_BYTES.size() >= 256) {
                RESOURCE_BYTES.clear();   // 简单上限：副本类本就不多，别为缓存把类钉住
            }
            RESOURCE_BYTES.put(target, got);
            return got;
        } catch (Throwable t) {
            SilentWatch.note("AllReturn.bytesOf", t);
            return null;
        }
    }

    /** 【修1289】jar 资源字节缓存（运行期字节走 {@link RuntimeBytes} 那张表）。 */
    private static final Map<Class<?>, byte[]> RESOURCE_BYTES = new ConcurrentHashMap<>();

    /** 造（并缓存）同名副本类；失败返回 null。 */
    public static Class<?> twin(Class<?> target) {
        if (target == null) {
            return null;
        }
        if (forbidden(target)) {
            refuse(target);
            return null; // 【修426】实体/方块实体家族：绝不造副本类
        }
        Class<?> cached = TWINS.get(target);
        if (cached != null) {
            return cached;
        }
        try {
            if (target.isArray() || target.isPrimitive() || target.isInterface()) {
                failCount++;
                return null;
            }
            byte[] src = bytesOf(target);
            if (src == null) {
                failCount++;
                return null;
            }
            byte[] out = strip(src);
            if (out == null) {
                failCount++;
                return null;
            }
            Class<?> twin = loaderFor(target.getClassLoader()).def(target.getName(), out, 0, out.length);
            if (TWINS.size() >= TWIN_CACHE_MAX) {
                // 【修1289】上限：清缓存只意味着"下次再定义一份副本"，**不影响**已经换过类的实例；
                //   TWIN_ORIGIN/TWIN_LEVEL 不清（撤销换类还要靠它们）。
                TWINS.clear();
            }
            TWINS.put(target, twin);
            TWIN_ORIGIN.put(twin, target);                 // 【修1288】撤销换类/换档都以原类为源
            TWIN_LEVEL.put(twin, Integer.valueOf(LEVEL_ALL));
            okCount++;
            return twin;
        } catch (Throwable t) {
            failCount++;
            SilentWatch.note("AllReturn.twin", t);
            return null;
        }
    }

    /** 【修965】剑的任意攻击入口统一先问全返回；返回 true 表示已哑火，调用方不要再走处决。 */
    public static boolean trySilence(net.minecraft.world.entity.Entity target,
                                     net.minecraft.world.entity.player.Player player) {
        try {
            if (!BaneConfig.allReturnEnabled || target == null || player == null || target == player) {
                return false;
            }
            if (!CombatPolicy.mayAttack(player, target)) {
                return false;
            }
            // 【本局修复】与控制器共用同一入口：结构全返回登记 / 实体实验 / 回落处决都走
            //   AllReturnActions.apply，所有用 trySilence 的剑侧入口（左键、挥剑判定、蓄力斩）
            //   因此一并“接到全返回上”。
            return AllReturnActions.apply(player, target, AllReturnActions.SOURCE_SWORD);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 该实例当前是否已被换成哑火 Twin（用于压力层/冻结层跳过全返回目标）。 */
    public static boolean isSilenced(Object o) {
        try {
            return o != null && TWIN_ORIGIN.containsKey(o.getClass());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把实例换成哑火副本（默认档位=3，全方法）。 */
    public static boolean silence(Object o) {
        return silence(o, LEVEL_ALL);
    }

    /** 【修401】按档位哑火：level<=2 只压 void 方法（更隐蔽、副作用更小）。 */
    public static boolean silence(Object o, int level) {
        if (o == null) {
            return false;
        }
        Class<?> cur = o.getClass();
        Class<?> origin = TWIN_ORIGIN.get(cur);
        if (origin != null) {
            // 【修1288】已经是我们的副本类：同档位 ⇒ 幂等成功（旧行为返回 false，调用方会当成"没哑火"
            //   继续走处决链，等于把刚哑火的目标又打一遍）。换档 ⇒ 以**原类**为源重造，不拿副本造副本。
            Integer lv = TWIN_LEVEL.get(cur);
            if (lv != null && lv.intValue() == level) {
                return true;
            }
        }
        Class<?> c = origin != null ? origin : cur;
        if (forbidden(c)) {
            // 【修426】拒施放：**不静默**——写台账 + 计数，让「按了没反应」可解释。
            refuse(c);
            return false;
        }
        Class<?> twin = twinFor(c, level);
        if (twin == null) {
            // 【修1288】换档失败（典型：档1 碰到"一个 void 方法都没有"的类 ⇒ 没有可压的方法体）：
            //   目标**本来就已经哑火**在旧档位上 ⇒ 仍报"已哑火"，别让调用方把它当"没哑火"去打处决链。
            return origin != null;
        }
        if (LAYOUT_GATE && origin == null) {
            // 【修1288】★换类前实测字段布局★：副本来自 jar 资源、运行期类可能被 Mixin 加过字段。
            //   只要一个字段的偏移对不上就拒绝（fail-closed），绝不带着错布局去写活对象。
            String why = layoutMismatch(c, twin);
            if (why != null) {
                refuseLayout(c, why);
                return false;
            }
        }
        return KlassPtr.swap(o, twin);
    }

    /**
     * 【修1288】撤销一个实例的「全返回」：把 klass 指针换回原类。
     * <p>副本类仍在缓存里（可再次施放）；只是让这个实例恢复真实行为——哑火后游戏表现异常时的
     * "后悔药"，也是做 A/B 对照（哑火前后同一目标）的唯一办法。
     */
    public static boolean unsilence(Object o) {
        if (o == null) {
            return false;
        }
        Class<?> origin = TWIN_ORIGIN.get(o.getClass());
        if (origin == null) {
            return false;
        }
        boolean ok = KlassPtr.swapRestore(o, origin);
        if (ok) {
            SilentWatch.note("AllReturn.unsilence", new IllegalStateException("已恢复 " + origin.getName()));
        }
        return ok;
    }

    /** 【修401】按档位造（并缓存）副本类。 */
    public static Class<?> twinFor(Class<?> target, int level) {
        if (target == null) {
            return null;
        }
        if (forbidden(target)) {
            refuse(target);
            return null; // 【修426】同上：入口一刀切，任何档位都不换实体类
        }
        if (level == LEVEL_ALL) {
            return twin(target);
        }
        Map<Integer, Class<?>> byLevel = TWINS_LEVELED.get(target);
        if (byLevel == null) {
            // 【修1288】缓存键从"类名字符串"改成 Class 对象：同名类来自两个加载器时，
            //   旧键会串台（第一个加载器的副本被拿去换第二个加载器的实例）。
            Map<Integer, Class<?>> fresh = new ConcurrentHashMap<>();
            Map<Integer, Class<?>> prev = TWINS_LEVELED.putIfAbsent(target, fresh);
            byLevel = prev != null ? prev : fresh;
        }
        Class<?> cached = byLevel.get(Integer.valueOf(level));
        if (cached != null) {
            return cached;
        }
        synchronized (byLevel) {
            cached = byLevel.get(Integer.valueOf(level));
            if (cached != null) {
                return cached;
            }
            try {
                if (target.isArray() || target.isPrimitive() || target.isInterface()) {
                    failCount++;
                    return null;
                }
                byte[] src2 = bytesOf(target);
                if (src2 == null) {
                    failCount++;
                    return null;
                }
                byte[] out = stripLevel(target, src2, level);
                if (out == null) {
                    failCount++;
                    return null;
                }
                Class<?> t = loaderFor(target.getClassLoader()).def(target.getName(), out, 0, out.length);
                TWIN_ORIGIN.put(t, target);
                TWIN_LEVEL.put(t, Integer.valueOf(level));
                byLevel.put(Integer.valueOf(level), t);
                okCount++;
                return t;
            } catch (Throwable t) {
                failCount++;
                SilentWatch.note("AllReturn.twinFor", t);
                return null;
            }
        }
    }

    /** 【修401】带档位的副本缓存（Class → 档位 → 副本类；【修1288】不再用类名字符串当键）。 */
    private static final Map<Class<?>, Map<Integer, Class<?>>> TWINS_LEVELED = new ConcurrentHashMap<>();

    /** 【修1288】一个父加载器共用一个副本加载器（加载器只增不减，按父加载器复用）。 */
    private static TwinLoader loaderFor(ClassLoader parent) {
        Object key = parent == null ? BOOT_LOADER_KEY : parent;
        TwinLoader tl = TWIN_LOADERS.get(key);
        if (tl != null) {
            return tl;
        }
        synchronized (TWIN_LOADERS) {
            tl = TWIN_LOADERS.get(key);
            if (tl == null) {
                tl = new TwinLoader(parent);
                TWIN_LOADERS.put(key, tl);
            }
            return tl;
        }
    }

    /**
     * 【修1288】★字段布局闸★：副本类必须与运行期原类**逐字段同偏移**，否则换 klass 指针就是
     * 按另一套布局解读活对象（Mixin 给原类加过字段时，jar 资源里的字节没有那些字段）。
     * <p>只做反射读 + {@link KlassPtr#fieldOffset}，不初始化任何类；任何异常都按"不一致"处理（fail-closed）。
     *
     * @return null = 一致；非 null = 拒绝原因（可直接打印/写台账）
     */
    public static String layoutMismatch(Class<?> target, Class<?> twin) {
        try {
            if (target == null || twin == null) {
                return "空类";
            }
            if (target.getSuperclass() != twin.getSuperclass()) {
                return "父类不同（原 " + nameOf(target.getSuperclass()) + " ≠ 副本 "
                        + nameOf(twin.getSuperclass()) + "）";
            }
            String itf = diffInterfaces(target, twin);
            if (itf != null) {
                return itf;
            }
            Map<String, Long> a = offsetsOf(target);
            Map<String, Long> b = offsetsOf(twin);
            if (a.size() != b.size()) {
                return "实例字段数不同（原 " + a.size() + " ≠ 副本 " + b.size() + "）";
            }
            for (Map.Entry<String, Long> e : a.entrySet()) {
                Long vb = b.get(e.getKey());
                if (vb == null) {
                    return "副本缺字段：" + e.getKey();
                }
                if (!vb.equals(e.getValue())) {
                    return "字段偏移不同：" + e.getKey() + "（原 " + e.getValue() + " ≠ 副本 " + vb + "）";
                }
            }
            return null;
        } catch (Throwable t) {
            return "校验异常(" + t.getClass().getSimpleName() + ")";
        }
    }

    /** 【修1288】实例字段 → 偏移（static 跳过；字段名+类型做键，天然对齐"同名字段"）。 */
    private static Map<String, Long> offsetsOf(Class<?> c) {
        Map<String, Long> out = new HashMap<>();
        for (java.lang.reflect.Field f : c.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            out.put(f.getName() + ":" + f.getType().getName(), Long.valueOf(KlassPtr.fieldOffset(f)));
        }
        return out;
    }

    /** 【修1288】直接接口集合比对（父类相同 + 接口相同 = 字段布局的族谱前提）。 */
    private static String diffInterfaces(Class<?> a, Class<?> b) {
        Set<String> x = new java.util.HashSet<>();
        for (Class<?> i : a.getInterfaces()) {
            x.add(i.getName());
        }
        Set<String> y = new java.util.HashSet<>();
        for (Class<?> i : b.getInterfaces()) {
            y.add(i.getName());
        }
        return x.equals(y) ? null : "接口集合不同";
    }

    private static String nameOf(Class<?> c) {
        return c == null ? "?" : c.getName();
    }

    /** 【修1288】布局不一致 ⇒ 拒绝一次换类（计数 + 留痕；界面/审计页可见）。 */
    private static void refuseLayout(Class<?> c, String why) {
        try {
            LAYOUT_REFUSED.incrementAndGet();
            lastLayout = (c == null ? "?" : c.getName()) + "（" + why + "）";
            GuardEvents.reportThrottled("allreturn1288:" + (c == null ? "?" : c.getName()),
                    "【修1288 布局闸】拒绝换类：" + (c == null ? "?" : c.getName()) + " —— " + why
                            + "（jar 字节与运行期字段表不一致：很可能是 Mixin 给原类加过字段；"
                            + "硬换会按错布局读写，已退回常规处决链）");
        } catch (Throwable t) {
            SilentWatch.note("AllReturn.refuseLayout", t);
        }
    }

    /** 【修1288】因布局不一致被拒的累计次数。 */
    public static long layoutRefused() {
        return LAYOUT_REFUSED.get();
    }

    /** 【修1288】最近一次布局被拒的"类名（原因）"。 */
    public static String lastLayoutRefusal() {
        return lastLayout == null ? "" : lastLayout;
    }

    /**
     * 【修426】按**类名层级**判断某类是否属于「禁换类家族」（纯名字比较 ⇒ 不触发任何类加载，
     * 也就能在 {@code ClassFileTransformer} / 服务端线程等敏感位置安全调用）。
     * <p>抽成公开方法是为了能离线单测（真 JVM 里定义同名 {@code net.minecraft.*} 之类的类来验判据）。
     */
    public static boolean hierarchyContains(Class<?> c, String... names) {
        if (c == null || names == null) {
            return false;
        }
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            String n = k.getName();
            for (String want : names) {
                if (want != null && want.equals(n)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 【修712·实验】**显式实验白名单**：只有用户在控制器上打开“实体全返回实验”才会加入。
     *
     * <p>修426 的硬事实不变：换实体 Twin 类会让渲染/存档/序列化强转 CCE（2026-09-26 实崩）。
     * 这个白名单只为“用户亲自复现/验证”存在：不改变默认路径，重启/退世界自动清空（静态集合）。
     */
    private static final java.util.Set<Class<?>> EXPERIMENT = ConcurrentHashMap.newKeySet();

    /** 【修974】把实验白名单写进配置（逗号分隔，可写类名，也可写包前缀并以 {@code .*} 结尾）。 */
    private static void persistExperiment(Class<?> c) {
        try {
            String n = c.getName();
            String cur = BaneConfig.allReturnExperimentClasses == null ? "" : BaneConfig.allReturnExperimentClasses;
            if (cur.contains(n)) {
                return;
            }
            BaneConfig.allReturnExperimentClasses = cur.isEmpty() ? n : (cur + "," + n);
            BaneConfigIO.save();
        } catch (Throwable ignored) {
            /* 允许：落盘失败不影响本次放行 */
        }
    }

    /**
     * 【修974】启动时按配置恢复实验白名单。
     * <p>用 {@code Class.forName(name, false, loader)} **不初始化**类（初始化会触发静态代码块，
     * 之前那次 5 秒停摆就是被这种"顺手初始化"咬的）。支持 {@code com.x.*} 前缀规则。
     */
    public static int restoreExperiment(String spec) {
        int n = 0;
        try {
            if (spec == null || spec.isEmpty()) {
                return 0;
            }
            ClassLoader cl = AllReturn.class.getClassLoader();
            for (String raw : spec.split(",")) {
                String one = raw == null ? "" : raw.trim();
                if (one.isEmpty()) {
                    continue;
                }
                boolean prefix = one.endsWith(".*");
                String name = prefix ? one.substring(0, one.length() - 2) : one;
                if (prefix) {
                    // 前缀规则：先记住，等真的遇到类时按名字放行（见 forbidden）
                    PREFIXES.add(name);
                    n++;
                    continue;
                }
                try {
                    Class<?> c = Class.forName(name, false, cl);
                    EXPERIMENT.add(c);
                    FORBIDDEN.remove(c);
                    n++;
                } catch (Throwable ignored) {
                    /* 允许：类还没加载，等它出现时按名字兜底 */
                    NAMES.add(name);
                    n++;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return n;
    }

    /** 【修974】前缀放行规则（{@code com.x.*}）与"还没加载"的类名。 */
    private static final java.util.Set<String> PREFIXES = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<String> NAMES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【修974】按名字判断是否在实验白名单（前缀 / 精确名）。 */
    private static boolean experimentByName(Class<?> c) {
        try {
            String n = c.getName();
            if (NAMES.contains(n)) {
                return true;
            }
            for (String pre : PREFIXES) {
                // 【修974b】前缀必须落在包边界上：旧版 `com.x` 也会命中 `com.xyz...`
                if (pre.isEmpty()) {
                    continue;
                }
                if (n.equals(pre) || n.startsWith(pre + ".")) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修712·实验】临时放行一个实体类的换类闸（高危；只给用户显式实验入口）。 */
    public static void allowExperiment(Class<?> c) {
        if (c == null) {
            return;
        }
        EXPERIMENT.add(c);
        FORBIDDEN.remove(c);
        persistExperiment(c);   // 【修974】落盘，重启后仍在
        try {
            GuardEvents.reportThrottled("allreturn712exp:" + c.getName(),
                    "[修712 实验] 已临时放行实体类换 Twin：" + c.getName()
                            + "（高危：若客户端崩 = 修426 的 CCE 复现；重启后自动清除）");
        } catch (Throwable ignored) {
            /* 允许：实验留痕失败不影响放行本身 */
        }
    }

    /** 【修712·实验】该类是否已被实验白名单放行。 */
    public static boolean isExperiment(Class<?> c) {
        return c != null && EXPERIMENT.contains(c);
    }

    /** 实验白名单当前大小（自证/界面用）。 */
    public static int experimentCount() {
        return EXPERIMENT.size();
    }

    /** 【修426】该类是否禁止换 Twin 类（结果按类缓存）。 */
    public static boolean forbidden(Class<?> c) {
        if (c == null) {
            return true;
        }
        if (EXPERIMENT.contains(c) || experimentByName(c)) {   // 【修974】实例 + 名字/前缀两条路
            return false; // 【修712·实验】用户显式放行的类
        }
        Boolean cached = FORBIDDEN.get(c);
        boolean hit;
        if (cached != null) {
            hit = cached.booleanValue();
        } else {
            // 【修1288】JDK 家族一律禁换：JDK 自己的代码到处按具体类强转/按类分派
            //   （java.util.* / Thread / ClassLoader / MethodHandle …），换了必炸且炸得很远。
            hit = hierarchyContains(c, NO_SWAP_SUPERS) || jdkFamily(c);
            FORBIDDEN.put(c, Boolean.valueOf(hit));
        }
        if (!hit) {
            return false;
        }
        // 【修966】★禁换族不再焊死★：配置开关 + 逐类放行可以真的打开它。
        //   修426 的事实没变（换实体的类会被 checkcast/instanceof 撕碎），所以默认仍是禁；
        //   但"打不开"和"能打开但会崩"是两件事 —— 前者让人以为这个手段根本不存在。
        return !entityExperimentAllows(c);
    }

    /**
     * 【修1288】是否属于 **JDK / 基础库** 家族（沿父类链做包前缀判断，不加载任何类）。
     * <p>判据是"谁在管这个对象"：JDK 与 fastutil 内部的强转、数组分派、锁与迭代器都按具体类写死，
     * 换掉 klass 指针等于让 JDK 处理一个"自称是别的类"的对象 —— 这条线没有安全实现，只能拒绝。
     */
    private static boolean jdkFamily(Class<?> c) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            String n = k.getName();
            if (n.startsWith("java.") || n.startsWith("javax.") || n.startsWith("jdk.")
                    || n.startsWith("sun.") || n.startsWith("com.sun.")
                    || n.startsWith("it.unimi.dsi.fastutil.")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 【修966】「实体全返回实验」总闸：{@code allReturnEntityExperiment=true} 时，**非 Player 的实体**放行。
     *
     * <p>为什么排除 Player：{@code ServerPlayer} 上的 {@code connection/advancement} 只存在于子类，
     * 换类后当场掉线；渲染侧第一人称与皮肤也是按原类强转的。其它实体（怪物）虽然仍有渲染器强转风险
     * （2026-09-26 的篡改型Boss CCE 就是这一类），但那是**打开开关的人自己承担**的代价，不是"手段不存在"。
     *
     * <p>纯**类名层级**比较（不触发新的类加载），因此仍可在 ClassFileTransformer / 服务端线程里安全调用。
     */
    private static boolean entityExperimentAllows(Class<?> c) {
        try {
            // 【修1283】隐藏类（动态生成实体等）即使开了实验开关也不放行换类：
            //   JVMTI 隐藏类的 klass 元数据不归 redefine/retransform 管，换类后 GC 扫描损坏指针（实机崩溃）。
            if (KlassPtr.isHiddenType(c)) {
                try {
                    GuardEvents.reportThrottled("allreturn966:hidden:" + (c == null ? "?" : c.getName()),
                            "【修1283 实体全返回】隐藏类不放行换类（防 GC 崩溃）："
                                    + (c == null ? "?" : c.getName()));
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                return false;
            }
            if (!BaneConfig.allReturnEntityExperiment) {
                return false;
            }
            if (!hierarchyContains(c, "net.minecraft.world.entity.Entity")) {
                return false;   // 只放开实体族；方块实体（BlockEntity）继续禁
            }
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                String n = k.getName();
                if ("net.minecraft.world.entity.player.Player".equals(n)) {
                    return false;   // Player 家族绝不换：connection/advancement 只存在于子类，换完当场掉线
                }
            }
            try {
                GuardEvents.reportThrottled("allreturn966:allow:" + c.getName(),
                        "【修966 实体全返回】按 allReturnEntityExperiment 放行换类：" + c.getName()
                                + "（高危：渲染/存档强转会 CCE，崩了就关掉这个开关）");
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修426】拒绝一次施放：计数 + 留痕（界面/审计页可见）。 */
    private static void refuse(Class<?> c) {
        try {
            REFUSED.incrementAndGet();
            lastRefusal = c == null ? "?" : c.getName();
            GuardEvents.reportThrottled("allreturn426:" + lastRefusal,
                    "【修426】拒绝「全返回」施放：目标类 " + lastRefusal
                            + " 属禁换类家族（换成副本类会被强转 → 崩客户端）⇒ 已交常规处决链");
        } catch (Throwable ignored) {
        }
    }

    /** 【修426】累计拒绝次数。 */
    public static long refused() {
        return REFUSED.get();
    }

    /** 【修426】最近一次被拒的类名（空＝本局没拒过）。 */
    public static String lastRefusalLabel() {
        return lastRefusal == null ? "" : lastRefusal;
    }

    // ------------------------------------------------------------------ 字节码改写

    /**
     * 【修401 · 取长补短】全返回**档位**（通用做法entityeraser 的 {@code allReturnLevel}）：
     * <ul>
     *   <li>{@link #LEVEL_VOID}=1：只把 <b>void 方法</b>压成 {@code return}（最隐蔽）；</li>
     *   <li>{@link #LEVEL_VOID_SUPER}=2：只压 void；其中**确实重写父类/接口默认方法**的，改成
     *       {@code return super.foo(args)} / {@code return I.super.foo(args)}（AllSuper 托管）——
     *       只允许 public/protected 的父实现（副本类由另一个 loader 定义，运行时包不同 ⇒ 包私有必 IllegalAccessError）；</li>
     *   <li>{@link #LEVEL_ALL}=3：**所有方法**都返回默认值（原行为，最彻底，不做托管）。</li>
     *   <li>{@link #LEVEL_LEGIT}=4（学习外部模组 某外部实现）：**所有确实重写了父类/接口默认实现的
     *       方法**（不限返回类型）改成 {@code return super.foo(args)}；子类独有/static/private 方法保持原样。
     *       这是“合法回退”档：不把对象弄得全是空返回，只在它想改写父类行为的地方退回父类规则。</li>
     * </ul>
     */
    public static final int LEVEL_VOID = 1;
    public static final int LEVEL_VOID_SUPER = 2;
    public static final int LEVEL_ALL = 3;
    public static final int LEVEL_LEGIT = 4;

    /** 把每个方法体替换成「返回默认值」（= {@link #LEVEL_ALL}）。 */
    public static byte[] strip(byte[] src) {
        return stripLevel(null, src, LEVEL_ALL);
    }

    /** 【修401】按档位改写（不带目标类 ⇒ 无法解析重写关系，档 2 退化为档 1、档 4 退化为档 3）。 */
    public static byte[] stripLevel(byte[] src, int level) {
        return stripLevel(null, src, level);
    }

    /**
     * 【修704/705】按档位改写；带 {@code target} 时档 2 会为“确实重写了父类/接口默认方法”的
     * **void** 方法生成 {@code return super.foo(args)}（AllSuper 托管）。
     * <p>【学习第三方模组 某外部实现】档 4 对**任意返回类型**的重写方法生成 super/接口 default 调用；
     * 没有父实现的子类独有方法原样保留（不像档 3 那样压成默认值），因此需要真实 {@code target}。
     *
     * <p>为什么生成的是**直线代码**（{@code aload_0; 参数 loads; invokespecial; return}）：
     * 副本方法永远哑火，不需要“运行期开关”分支 ⇒ 不产生跳转 ⇒ 按 JVM 规范可省略 StackMapTable
     * （这正是本工程先前“不做 super 转发”的原因；直线写法把它绕开了）。
     * 另外 {@code hasFrame} 的坑（{@code version & 0xFFFF} 屏蔽 minor，否则 V_PREVIEW 的 0xFFFF 会被判成负数）
     * 在本实现里也不会遇到——因为没有分支就完全不写 StackMapTable。
     */
    public static byte[] stripLevel(Class<?> target, byte[] src, int level) {
        final boolean onlyVoid = level == LEVEL_VOID || level == LEVEL_VOID_SUPER;
        final boolean legitMode = level == LEVEL_LEGIT && target != null;
        final boolean superMode = (level == LEVEL_VOID_SUPER || legitMode) && target != null;
        try {
            if (src == null || src.length < 16 || readInt(src, 0) != 0xCAFEBABE) {
                return null;
            }
            int p = 8;
            int cpCount = readU2(src, p);
            p += 2;
            int[] tag = new int[cpCount];
            int[] off = new int[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int t = src[p] & 0xFF;
                tag[i] = t;
                off[i] = p + 1;
                p++;
                switch (t) {
                    case 1:
                        p += 2 + readU2(src, p);
                        break;
                    case 3:
                    case 4:
                        p += 4;
                        break;
                    case 5:
                    case 6:
                        p += 8;
                        i++;
                        break;
                    case 7:
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        p += 2;
                        break;
                    case 15:
                        p += 3;
                        break;
                    default:
                        p += 4;
                        break;
                }
            }
            int cpEnd = p;
            p += 2;                       // access_flags
            p += 4;                       // this_class, super_class
            int ifCount = readU2(src, p);
            p += 2 + 2 * ifCount;         // interfaces
            int fieldCount = readU2(src, p);
            p += 2;
            for (int i = 0; i < fieldCount; i++) {
                p += 6;
                int attrs = readU2(src, p);
                p += 2;
                for (int a = 0; a < attrs; a++) {
                    p += 2;
                    int l = readInt(src, p);
                    p += 4 + l;
                }
            }
            int methodsCountPos = p;
            int methodsCount = readU2(src, p);
            p += 2;
            CpWriter cp = superMode ? new CpWriter(src, tag, off, cpCount) : null;
            ByteArrayOutputStream mOut = new ByteArrayOutputStream(Math.max(1024, src.length / 2));
            writeU2(mOut, methodsCount);
            int replaced = 0;
            for (int m = 0; m < methodsCount; m++) {
                int mAccess = readU2(src, p);
                p += 2;
                int nameIdx = readU2(src, p);
                p += 2;
                int descIdx = readU2(src, p);
                p += 2;
                int attrsCount = readU2(src, p);
                p += 2;
                // 【修290 单测实证】构造器**不能**改成 return —— JVM 要求 <init> 必须先调
                // super()/<init>（否则 VerifyError: Constructor must call super() before return）；
                // 我们从不 new 副本实例（只用 Unsafe.allocateInstance 造探针 + 换类指针），
                // 所以构造器原样保留即可，不影响哑火效果。
                String mName = utf8(src, off, tag, nameIdx);
                String mDesc = utf8(src, off, tag, descIdx);
                // 【修401】档位：构造器永不改（JVM 要求先调 super）；level<=2 时只压 void 方法
                // 【修1288】<clinit> 不再"原样保留"：KlassPtr.swap 对副本类必做 ensureClassInitialized
                //   （allocateInstance 本身也会触发初始化）⇒ 保留它 = 替对手把静态自检/注册/IO 跑一遍，
                //   而且 <clinit> 里的跨 nest 私有访问会因"副本在另一个加载器"抛 IllegalAccessError。
                //   压成 return 后语义无变化：副本的全部方法都已哑火，没人读它的静态字段。
                int[] maxStack = {2};
                byte[] ret;
                if ("<init>".equals(mName)) {
                    ret = null;
                } else if ("<clinit>".equals(mName)) {
                    ret = retOf(mDesc); // 副本类初始化必须不跑对手静态代码（修1288）
                } else if (legitMode) {
                    // 【学习第三方模组 某外部实现】只把“重写父类/接口默认实现”的方法改成 super 调用；
                    // 子类独有方法保持原样。与档 2 的区别：不限返回类型、也不把非重写方法压成空返回。
                    ret = null;
                    if (mDesc != null) {
                        boolean[] itf = {false};
                        String owner = overrideOwner(target, mName, mDesc, itf);
                        if (owner != null) {
                            ret = emitSuperCall(cp, owner, mName, mDesc, itf[0], maxStack);
                        }
                    }
                } else {
                    ret = (onlyVoid && (mDesc == null || !mDesc.endsWith(")V"))) ? null : retOf(mDesc);
                }
                if (ret != null && !legitMode && superMode && mDesc != null && mDesc.endsWith(")V")) {
                    boolean[] itf = {false};
                    String owner = overrideOwner(target, mName, mDesc, itf);
                    if (owner != null) {
                        byte[] code = emitSuperCall(cp, owner, mName, mDesc, itf[0], maxStack);
                        if (code != null) {
                            ret = code;
                        }
                    }
                }
                writeU2(mOut, mAccess);
                writeU2(mOut, nameIdx);
                writeU2(mOut, descIdx);
                writeU2(mOut, attrsCount);
                for (int a = 0; a < attrsCount; a++) {
                    int aName = readU2(src, p);
                    p += 2;
                    int aLen = readInt(src, p);
                    p += 4;
                    int aStart = p;
                    String an = utf8(src, off, tag, aName);
                    if ("Code".equals(an) && ret != null) {
                        int maxLocals = readU2(src, aStart + 2);
                        writeU2(mOut, aName);
                        writeInt(mOut, 2 + 2 + 4 + ret.length + 2 + 2);
                        writeU2(mOut, maxStack[0]);  // max_stack（托管调用按参数槽位算，其余=2）
                        writeU2(mOut, maxLocals);    // max_locals（保留原值）
                        writeInt(mOut, ret.length);  // code_length
                        mOut.write(ret, 0, ret.length);
                        writeU2(mOut, 0);            // exception_table_length
                        writeU2(mOut, 0);            // attributes_count（丢掉 StackMapTable 等）
                        replaced++;
                    } else {
                        writeU2(mOut, aName);
                        writeInt(mOut, aLen);
                        mOut.write(src, aStart, aLen);
                    }
                    p = aStart + aLen;
                }
            }
            int methodsEnd = p;
            ByteArrayOutputStream out = new ByteArrayOutputStream(src.length + 256);
            out.write(src, 0, 8);                       // magic / minor / major
            if (cp != null) {
                writeU2(out, cp.count());               // 新 cp_count（原条目索引不变，只追加）
                out.write(src, 10, cpEnd - 10);         // 原常量池
                out.write(cp.added());                  // 追加条目
            } else {
                out.write(src, 8, cpEnd - 8);           // cp_count + 原常量池
            }
            out.write(src, cpEnd, methodsCountPos - cpEnd);   // access..fields
            out.write(mOut.toByteArray());                    // methods（已改写）
            out.write(src, methodsEnd, src.length - methodsEnd); // 类级属性原样保留
            return replaced == 0 ? null : out.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 按描述符给出「返回默认值」的指令序列。 */
    private static byte[] retOf(String desc) {
        if (desc == null) {
            return null;
        }
        int i = desc.lastIndexOf(')');
        if (i < 0 || i + 1 >= desc.length()) {
            return null;
        }
        switch (desc.charAt(i + 1)) {
            case 'V':
                return new byte[]{(byte) 0xB1};                  // return
            case 'Z':
            case 'I':
            case 'S':
            case 'B':
            case 'C':
                return new byte[]{(byte) 0x03, (byte) 0xAC};     // iconst_0; ireturn
            case 'J':
                return new byte[]{(byte) 0x09, (byte) 0xAD};     // lconst_0; lreturn
            case 'F':
                return new byte[]{(byte) 0x0B, (byte) 0xAE};     // fconst_0; freturn
            case 'D':
                return new byte[]{(byte) 0x0E, (byte) 0xAF};     // dconst_0; dreturn
            default:
                return new byte[]{(byte) 0x01, (byte) 0xB0};     // aconst_null; areturn
        }
    }

    // ------------------------------------------------------------------ 【修705】AllSuper：托管父类/接口实现

    /**
     * 解析“这个方法能不能用 {@code super} 调父类/接口实现”。
     *
     * <p>规则（照 JVMS 的方法解析语义，并把“跨 ClassLoader 运行时包不同”这条真正会炸的规则算进去）：
     * <ol>
     *   <li>静态/私有/抽象/native/synthetic/bridge 的方法不托管；</li>
     *   <li>类链：沿父类**按顺序找第一处同名同描述符声明**，它就是 {@code super.foo()} 会解析到的那个
     *       ——不能越过它去调祖父类（这是 wiki 里点名的坑）。第一处若是 static/abstract/private、
     *       或**非 public/protected**（副本由另一个 loader 定义，运行时包不同 ⇒ 包私有必 IllegalAccessError），
     *       则整条类链都放弃托管；</li>
     *   <li>类链没有可用的，再找接口默认方法：在全部可达接口里取 maximally-specific 声明，
     *       必须**恰好一个具体默认实现**（多个 ⇒ 歧义 ICCE；抽象 ⇒ 不能调）；
     *       owner 必须填**直接父接口**（JVMS 对 {@code INVOKESPECIAL} 接口方法的限制）。</li>
     * </ol>
     *
     * @param itf 出参：true = 这次要发 InterfaceMethodref（接口默认方法）
     * @return 可填进 {@code INVOKESPECIAL} 的 owner 内部名；null = 不托管
     */
    private static String overrideOwner(Class<?> target, String name, String desc, boolean[] itf) {
        try {
            Method self = findDeclared(target, name, desc);
            if (self == null) {
                return null;
            }
            int sm = self.getModifiers();
            if (Modifier.isStatic(sm) || Modifier.isPrivate(sm) || Modifier.isAbstract(sm)
                    || Modifier.isNative(sm) || self.isSynthetic() || self.isBridge()) {
                return null;
            }
            Class<?> sup = target.getSuperclass();
            if (sup != null && sup != Object.class) {
                for (Class<?> c = sup; c != null && c != Object.class; c = c.getSuperclass()) {
                    Method m = findDeclared(c, name, desc);
                    if (m == null) {
                        continue;
                    }
                    int mm = m.getModifiers();
                    if (Modifier.isStatic(mm) || Modifier.isAbstract(mm) || Modifier.isPrivate(mm)) {
                        return null; // 第一处就挡路：不能越过父类调祖父类
                    }
                    if (!Modifier.isPublic(mm) && !Modifier.isProtected(mm)) {
                        return null; // 运行时包不同（不同 loader）⇒ 包私有必 IllegalAccessError
                    }
                    itf[0] = false;
                    return internal(sup); // super.foo() 的 owner = 直接父类（解析会沿链找到第一处声明）
                }
            }
            return interfaceOwner(target, name, desc, itf);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 接口默认方法：maximally-specific 里必须恰好一个具体实现；owner 必须是**直接父接口**。 */
    private static String interfaceOwner(Class<?> target, String name, String desc, boolean[] itf) {
        try {
            List<Class<?>> directs = new ArrayList<Class<?>>();
            for (Class<?> i : target.getInterfaces()) {
                if (i != null) {
                    directs.add(i);
                }
            }
            if (directs.isEmpty()) {
                return null;
            }
            List<Class<?>> all = new ArrayList<Class<?>>();
            collectInterfaces(directs, all, new HashSet<Class<?>>());
            List<Class<?>> decls = new ArrayList<Class<?>>();
            for (Class<?> i : all) {
                Method m = findDeclared(i, name, desc);
                if (m == null) {
                    continue;
                }
                int mm = m.getModifiers();
                if (Modifier.isStatic(mm) || Modifier.isPrivate(mm)) {
                    continue;
                }
                decls.add(i);
            }
            if (decls.isEmpty()) {
                return null;
            }
            // maximally-specific：被“子接口也声明”盖掉的去掉
            List<Class<?>> maximal = new ArrayList<Class<?>>();
            for (Class<?> a : decls) {
                boolean overridden = false;
                for (Class<?> b : decls) {
                    if (a != b && a.isAssignableFrom(b)) {
                        overridden = true;
                        break;
                    }
                }
                if (!overridden) {
                    maximal.add(a);
                }
            }
            Class<?> concrete = null;
            for (Class<?> a : maximal) {
                Method m = findDeclared(a, name, desc);
                if (m == null || Modifier.isAbstract(m.getModifiers())) {
                    continue;
                }
                if (concrete != null) {
                    return null; // 多个 maximally-specific 具体默认方法 ⇒ 歧义
                }
                concrete = a;
            }
            if (concrete == null) {
                return null;
            }
            for (Class<?> d : directs) {
                if (d.isAssignableFrom(concrete)) {
                    itf[0] = true;
                    return internal(d);
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void collectInterfaces(List<Class<?>> from, List<Class<?>> out, Set<Class<?>> seen) {
        for (Class<?> i : from) {
            if (i == null || !seen.add(i)) {
                continue;
            }
            out.add(i);
            collectInterfaces(java.util.Arrays.asList(i.getInterfaces()), out, seen);
        }
    }

    private static Method findDeclared(Class<?> c, String name, String desc) {
        try {
            if (c == null || name == null || desc == null) {
                return null;
            }
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name)) {
                    continue;
                }
                try {
                    if (desc.equals(methodDesc(m))) {
                        return m;
                    }
                } catch (Throwable ignored) {
                    /* 允许：描述符拼装失败时跳到下一个 */
                }
            }
        } catch (Throwable ignored) {
            /* 允许：目标类引用缺失（NoClassDefFoundError 等）⇒ 放弃托管，退回默认 return */
        }
        return null;
    }

    /** 反射拼 JVM 描述符（本工程按 Java 8 编译，不能用 {@code Method.descriptorString()}）。 */
    private static String methodDesc(Method m) {
        StringBuilder b = new StringBuilder("(");
        for (Class<?> pt : m.getParameterTypes()) {
            b.append(typeDesc(pt));
        }
        b.append(')').append(typeDesc(m.getReturnType()));
        return b.toString();
    }

    private static String typeDesc(Class<?> c) {
        if (c == null) {
            return "V";
        }
        if (c.isPrimitive()) {
            if (c == void.class) {
                return "V";
            }
            if (c == boolean.class) {
                return "Z";
            }
            if (c == byte.class) {
                return "B";
            }
            if (c == char.class) {
                return "C";
            }
            if (c == short.class) {
                return "S";
            }
            if (c == int.class) {
                return "I";
            }
            if (c == long.class) {
                return "J";
            }
            if (c == float.class) {
                return "F";
            }
            if (c == double.class) {
                return "D";
            }
        }
        if (c.isArray()) {
            return c.getName().replace('.', '/');
        }
        return "L" + c.getName().replace('.', '/') + ";";
    }

    private static String internal(Class<?> c) {
        return c == null ? null : c.getName().replace('.', '/');
    }

    /**
     * 生成 {@code aload_0; <参数 loads>; invokespecial owner.name desc; xreturn}。
     *
     * @param maxStack 出参：本方法需要的 max_stack
     * @return null = 放弃托管（参数超过 255 槽 / 常量池满等）
     */
    private static byte[] emitSuperCall(CpWriter cp, String owner, String name, String desc,
                                        boolean itf, int[] maxStack) {
        try {
            if (cp == null || owner == null || desc == null) {
                return null;
            }
            int close = desc.indexOf(')');
            if (close < 0 || close + 1 >= desc.length()) {
                return null;
            }
            ByteArrayOutputStream code = new ByteArrayOutputStream(24);
            code.write(0x2A); // aload_0
            int slot = 1;
            int stack = 1;
            int i = 1;
            while (i < close) {
                char c = desc.charAt(i);
                int shortBase;
                int generic;
                int width = 1;
                if (c == 'L' || c == '[') {
                    shortBase = 0x2A;
                    generic = 0x19;
                    if (c == '[') {
                        int j = i;
                        while (j < close && desc.charAt(j) == '[') {
                            j++;
                        }
                        if (j >= close) {
                            return null;
                        }
                        if (desc.charAt(j) == 'L') {
                            int semi = desc.indexOf(';', j);
                            if (semi < 0) {
                                return null;
                            }
                            i = semi + 1;
                        } else {
                            i = j + 1;
                        }
                    } else {
                        int semi = desc.indexOf(';', i);
                        if (semi < 0) {
                            return null;
                        }
                        i = semi + 1;
                    }
                } else if (c == 'J') {
                    shortBase = 0x1E;
                    generic = 0x16;
                    width = 2;
                    i++;
                } else if (c == 'D') {
                    shortBase = 0x26;
                    generic = 0x18;
                    width = 2;
                    i++;
                } else if (c == 'F') {
                    shortBase = 0x22;
                    generic = 0x17;
                    i++;
                } else if (c == 'Z' || c == 'B' || c == 'C' || c == 'S' || c == 'I') {
                    shortBase = 0x1A;
                    generic = 0x15;
                    i++;
                } else {
                    return null;
                }
                if (slot > 0xFF) {
                    return null;
                }
                if (slot <= 3) {
                    code.write(shortBase + slot);
                } else {
                    code.write(generic);
                    code.write(slot);
                }
                slot += width;
                stack += width;
            }
            int ref = cp.methodRef(owner, name, desc, itf);
            if (ref <= 0) {
                return null;
            }
            code.write(0xB7); // invokespecial
            writeU2(code, ref);
            char rt = desc.charAt(close + 1);
            switch (rt) {
                case 'V':
                    code.write(0xB1);
                    break;
                case 'Z':
                case 'B':
                case 'C':
                case 'S':
                case 'I':
                    code.write(0xAC);
                    break;
                case 'J':
                    code.write(0xAD);
                    break;
                case 'F':
                    code.write(0xAE);
                    break;
                case 'D':
                    code.write(0xAF);
                    break;
                default:
                    code.write(0xB0);
                    break;
            }
            maxStack[0] = Math.max(stack, 2);
            return code.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 常量池“追加器”：原条目索引**一律不变**，只在尾部追加 Class / NameAndType / Methodref。
     *
     * <p>为什么不改已有条目：这样 access_flags/字段/方法/属性里所有 CP 索引都不用重算；
     * 追加后把 {@code cp_count} 改大即可（JVMS 允许任意顺序的常量池条目）。
     */
    private static final class CpWriter {
        private final byte[] src;
        private final int[] tag;
        private final int[] off;
        private final int base;
        private int next;
        private final ByteArrayOutputStream add = new ByteArrayOutputStream(128);
        private final Map<String, Integer> utf8s = new HashMap<String, Integer>();
        private final Map<String, Integer> classes = new HashMap<String, Integer>();
        private final Map<String, Integer> nats = new HashMap<String, Integer>();
        private final Map<String, Integer> refs = new HashMap<String, Integer>();
        private boolean broken;

        CpWriter(byte[] src, int[] tag, int[] off, int cpCount) {
            this.src = src;
            this.tag = tag;
            this.off = off;
            this.base = cpCount;
            this.next = cpCount;
            for (int i = 1; i < cpCount; i++) {
                try {
                    switch (tag[i]) {
                        case 1: {
                            String s = AllReturn.utf8(src, off, tag, i);
                            if (s != null) {
                                utf8s.putIfAbsent(s, i);
                            }
                            break;
                        }
                        case 7: {
                            String s = AllReturn.utf8(src, off, tag, readU2(src, off[i]));
                            if (s != null) {
                                classes.putIfAbsent(s, i);
                            }
                            break;
                        }
                        case 12: {
                            String n = AllReturn.utf8(src, off, tag, readU2(src, off[i]));
                            String d = AllReturn.utf8(src, off, tag, readU2(src, off[i] + 2));
                            if (n != null && d != null) {
                                nats.putIfAbsent(n + " " + d, i);
                            }
                            break;
                        }
                        case 10:
                        case 11: {
                            int c = readU2(src, off[i]);
                            int nt = readU2(src, off[i] + 2);
                            refs.putIfAbsent(tag[i] + ":" + c + ":" + nt, i);
                            break;
                        }
                        default:
                            break;
                    }
                } catch (Throwable ignored) {
                    /* 允许：单条常量池解析失败不影响其它条目 */
                }
            }
        }

        int count() {
            return broken ? base : next;
        }

        byte[] added() {
            return add.toByteArray();
        }

        private int alloc() {
            if (broken || next >= 0xFFFF) {
                broken = true;
                return 0;
            }
            return next++;
        }

        int utf8(String s) {
            Integer i = utf8s.get(s);
            if (i != null) {
                return i;
            }
            int idx = alloc();
            if (idx == 0) {
                return 0;
            }
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            add.write(1);
            writeU2(add, b.length);
            add.write(b, 0, b.length);
            utf8s.put(s, idx);
            return idx;
        }

        int clazz(String internalName) {
            Integer i = classes.get(internalName);
            if (i != null) {
                return i;
            }
            int u = utf8(internalName);
            if (u == 0) {
                return 0;
            }
            int idx = alloc();
            if (idx == 0) {
                return 0;
            }
            add.write(7);
            writeU2(add, u);
            classes.put(internalName, idx);
            return idx;
        }

        int nat(String name, String desc) {
            String key = name + " " + desc;
            Integer i = nats.get(key);
            if (i != null) {
                return i;
            }
            int n = utf8(name);
            int d = utf8(desc);
            if (n == 0 || d == 0) {
                return 0;
            }
            int idx = alloc();
            if (idx == 0) {
                return 0;
            }
            add.write(12);
            writeU2(add, n);
            writeU2(add, d);
            nats.put(key, idx);
            return idx;
        }

        int methodRef(String owner, String name, String desc, boolean itf) {
            int c = clazz(owner);
            int nt = nat(name, desc);
            if (c == 0 || nt == 0) {
                return 0;
            }
            int t = itf ? 11 : 10;
            String key = t + ":" + c + ":" + nt;
            Integer i = refs.get(key);
            if (i != null) {
                return i;
            }
            int idx = alloc();
            if (idx == 0) {
                return 0;
            }
            add.write(t);
            writeU2(add, c);
            writeU2(add, nt);
            refs.put(key, idx);
            return idx;
        }
    }

    private static String utf8(byte[] src, int[] off, int[] tag, int idx) {
        try {
            if (idx <= 0 || idx >= tag.length || tag[idx] != 1) {
                return null;
            }
            int p = off[idx];
            int len = readU2(src, p);
            return new String(src, p + 2, len, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int readU2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static int readInt(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16)
                | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static void writeU2(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private static void writeInt(ByteArrayOutputStream out, int v) {
        out.write((v >>> 24) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    private AllReturn() {
    }
}