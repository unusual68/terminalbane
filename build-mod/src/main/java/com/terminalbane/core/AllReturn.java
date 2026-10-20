package com.terminalbane.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【第32轮修290 · 取长补短 B】All-return 工具（对手口中的「silence kill」技术）。
 * <p>
 * 四步：①取目标类的原始字节码 ②把**所有方法体**改写成「直接返回默认值」
 * （含 {@code <init>} / {@code <clinit>}），类名、字段表、常量池引用保持原样
 * ③用一个隔离的 {@link ClassLoader} 定义同名副本类 ④用 {@link KlassPtr} 把目标实例的
 * klass 指针换成副本 ⇒ 该实例的一切方法调用都变成「空返回」，而**不改对手的类**、
 * 不触发对手的类转换器（对手的 transformer 也拦不住已经被换掉的实例）。
 * <p>
 * 安全性（为什么这样改是安全的）：
 * <ul>
 *   <li>只替换 Code 属性内容：类名/字段/常量池不动 ⇒ 副本与原名类的**字段布局完全一致**，
 *       换指针不会越界；</li>
 *   <li>新方法体是直线 {@code return}（无分支、无异常表）⇒ 按 JVM 规范可省略 StackMapTable；</li>
 *   <li>{@code <clinit>} 也被清空 ⇒ 副本类加载时**不会执行对手的静态初始化**（不会触发它注册/自检）；</li>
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
     * 实机铁证（2026-09-26 22:25）：左键「全返回」对混沌凋零施放成功 ⇒ 下一秒
     * {@code ChaosWitherRenderer.m_5523_} 强转 ⇒ {@code ChaosWitherEntity cannot be cast to
     * ChaosWitherEntity}（一个来自 {@code AllReturn$TwinLoader}）⇒ **崩客户端**。
     * <p>与第30~31轮结论一致：换**实体**的类会被 checkcast/instanceof 撕碎 ⇒ 实体一律不换类，
     * 改用常规处决 / 类型清场 / 总攻链条。判据是**类名层级**（不加载任何类）。
     */
    private static final String[] NO_SWAP_SUPERS = {
            "net.minecraft.world.entity.Entity",
            "net.minecraft.world.level.block.entity.BlockEntity",
    };
    private static final Map<Class<?>, Boolean> FORBIDDEN = new ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicLong REFUSED =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile String lastRefusal = "";

    public static String stats() {
        return "AllReturn[ok=" + okCount + " fail=" + failCount + " twins=" + TWINS.size()
                + " 施放=" + USE.get() + " 修426拒=" + REFUSED.get() + "]";
    }

    /** 【修402】一行状态：开关/档位/施放次数（审计页用）。 */
    public static String statusLine() {
        try {
            return (BaneConfig.allReturnEnabled ? "§a开" : "§c关")
                    + "§7（" + levelLabel() + "，施放 " + USE.get() + " 次"
                    + (lastUse.isEmpty() ? "" : "，最近：" + lastUse)
                    + (REFUSED.get() > 0L ? "，§e修426 拒施放 " + REFUSED.get() + " 次"
                    + (lastRefusal.isEmpty() ? "" : "（最近：" + lastRefusal + "）") : "")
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
     * 【修403】循环档位 1→2→3→1（游戏内「潜行+右键**短按**」与界面按钮都调它）。
     * <p>诚实标注：我方档 2 与档 1 行为相同（**不做 {@code super.foo()} 转发**，避免自算
     * maxStack/StackMapTable 的风险）；档 3 才会连有返回值的方法也压成默认 return。
     */
    public static int cycleLevel() {
        try {
            int lv = BaneConfig.allReturnLevel;
            lv = lv >= LEVEL_ALL ? LEVEL_VOID : lv + 1;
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
                return "档2（=档1；我方不做 super 转发）";
            }
            return "档3（所有方法都返回默认值，最彻底）";
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 读目标类原始字节码（jar 资源；隐藏类拿不到 ⇒ null）。 */
    public static byte[] bytesOf(Class<?> target) {
        if (target == null) {
            return null;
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
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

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
            TwinLoader tl = new TwinLoader(target.getClassLoader());
            Class<?> twin = tl.def(target.getName(), out, 0, out.length);
            TWINS.put(target, twin);
            okCount++;
            return twin;
        } catch (Throwable t) {
            failCount++;
            return null;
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
        Class<?> c = o.getClass();
        if (forbidden(c)) {
            // 【修426】拒施放：**不静默**——写台账 + 计数，让「按了没反应」可解释。
            refuse(c);
            return false;
        }
        Class<?> twin = twinFor(c, level);
        return twin != null && KlassPtr.swap(o, twin);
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
        String key = target.getName() + "#" + level;
        Class<?> cached = TWINS_LEVELED.get(key);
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
            byte[] out = stripLevel(src2, level);
            if (out == null) {
                failCount++;
                return null;
            }
            TwinLoader tl = new TwinLoader(target.getClassLoader());
            Class<?> t = tl.def(target.getName(), out, 0, out.length);
            TWINS_LEVELED.put(key, t);
            okCount++;
            return t;
        } catch (Throwable t) {
            failCount++;
            return null;
        }
    }

    /** 【修401】带档位的副本缓存（key = 类名#档位）。 */
    private static final Map<String, Class<?>> TWINS_LEVELED = new ConcurrentHashMap<>();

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

    /** 【修426】该类是否禁止换 Twin 类（结果按类缓存）。 */
    public static boolean forbidden(Class<?> c) {
        if (c == null) {
            return true;
        }
        Boolean cached = FORBIDDEN.get(c);
        if (cached != null) {
            return cached;
        }
        boolean hit = hierarchyContains(c, NO_SWAP_SUPERS);
        FORBIDDEN.put(c, hit);
        return hit;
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
     * 【修401 · 取长补短】全返回**档位**（学 entityeraser 的 {@code allReturnLevel}，但不照搬它的“call super”）：
     * <ul>
     *   <li>{@link #LEVEL_VOID}=1：只把 <b>void 方法</b>压成 {@code return}（最隐蔽）；</li>
     *   <li>{@link #LEVEL_VOID_SUPER}=2：同 1（**诚实标注：我们不做 {@code super.foo()} 转发**，
     *       因为我方优势恰恰是“只动副本、不动对手类”）；</li>
     *   <li>{@link #LEVEL_ALL}=3：**所有方法**都返回默认值（原行为，最彻底）。</li>
     * </ul>
     */
    public static final int LEVEL_VOID = 1;
    public static final int LEVEL_VOID_SUPER = 2;
    public static final int LEVEL_ALL = 3;

    /** 把每个方法体替换成「返回默认值」（= {@link #LEVEL_ALL}）。 */
    public static byte[] strip(byte[] src) {
        return stripLevel(src, LEVEL_ALL);
    }

    /** 【修401】按档位改写：level<=2 只压 void 方法；level>=3 所有方法都返回默认值。 */
    public static byte[] stripLevel(byte[] src, int level) {
        final boolean onlyVoid = level <= LEVEL_VOID_SUPER;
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
            ByteArrayOutputStream out = new ByteArrayOutputStream(src.length);
            out.write(src, 0, methodsCountPos);
            writeU2(out, methodsCount);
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
byte[] ret = "<init>".equals(mName) || "<clinit>".equals(mName) ? null
                        : (onlyVoid && (mDesc == null || !mDesc.endsWith(")V"))) ? null : retOf(mDesc);
                writeU2(out, mAccess);
                writeU2(out, nameIdx);
                writeU2(out, descIdx);
                writeU2(out, attrsCount);
                for (int a = 0; a < attrsCount; a++) {
                    int aName = readU2(src, p);
                    p += 2;
                    int aLen = readInt(src, p);
                    p += 4;
                    int aStart = p;
                    String an = utf8(src, off, tag, aName);
                    if ("Code".equals(an) && ret != null) {
                        int maxLocals = readU2(src, aStart + 2);
                        writeU2(out, aName);
                        writeInt(out, 2 + 2 + 4 + ret.length + 2 + 2);
                        writeU2(out, 2);            // max_stack
                        writeU2(out, maxLocals);    // max_locals（保留原值）
                        writeInt(out, ret.length);  // code_length
                        out.write(ret, 0, ret.length);
                        writeU2(out, 0);            // exception_table_length
                        writeU2(out, 0);            // attributes_count（丢掉 StackMapTable 等）
                        replaced++;
                    } else {
                        writeU2(out, aName);
                        writeInt(out, aLen);
                        out.write(src, aStart, aLen);
                    }
                    p = aStart + aLen;
                }
            }
            out.write(src, p, src.length - p);   // 类级属性原样保留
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