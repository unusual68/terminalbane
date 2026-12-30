package com.terminalbane.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.reflect.Method;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修626-W · D1】**剥掉对手实体类的死亡链覆写**（让原版实现 / 直调 super 接手）。
 *
 * <p><b>为什么必须"删方法/改方法体"而不是"封印"</b>：对手的实体类**直接覆写**了整条死亡链：
 * {@code hurt / actuallyHurt / setHealth / getHealth / die / remove(RemovalReason) / kill /
 * isAlive / isDeadOrDying}。若把这些方法"封印成返回默认值"，{@code hurt} 会变成"返回 false
 * **且不调 super**"⇒ **反而永远免伤**。正确做法是让调用落到 {@code LivingEntity}/{@code Entity}
 * 的**原版实现**上 —— 这样"打不死"的根就断了。
 *
 * <p><b>【20261223 · 重转换自证与 schema 安全】</b>主机 OpenJDK 17 实测：
 * <ul>
 *   <li>对**已加载且仍声明该方法**的类 retransform，删方法必抛
 *       {@code UnsupportedOperationException: class redefinition failed: attempted to delete a method}；
 *       但 transformer **回调已经发生**（日志"回调=1"不代表生效）。</li>
 *   <li>若类**首载**时就被删方法，之后 retransform 再删同批方法是**成功**的（schema 一致）。</li>
 *   <li>把方法体改写为 {@code invokespecial super.<同名同描述符>()}（**保留方法槽**）在已加载类上
 *       retransform **必成功**，行为与"删掉覆写"等价（调用跳过本类自定义语义，直落父类实现）。</li>
 * </ul>
 * 因此 {@link #strip(String, byte[], Class)} 按**承载类当前的已加载形态**逐方法选择刀法：
 * <ul>
 *   <li>首载（loadedClass == null）：删方法（旧行为；类里彻底没有该覆写）。</li>
 *   <li>重转换：反射看 {@code getDeclaredMethod} —— 已加载类仍声明该方法 ⇒ **改写方法体为直调 super**
 *       （保留方法槽，重转换不增删方法，必过）；已加载类已无该方法（首载删过）⇒ 继续删（保持一致）。</li>
 * </ul>
 * 这样既保住"首载删法"的防回填属性（对手不带我方 transformer 重转换时无法把方法加回来），
 * 又不会在"加载时没剥到、运行期 retrofit"的场景里静默失败。
 *
 * <p><b>只动这几个方法**（其余一律不碰）**：不碰构造函数、不碰 {@code tick}、不碰 NBT/网络序列化，
 * 否则会把实体玩坏（渲染/存档/同步全崩）。只处理**已知 SRG 签名**（同名不同描述符的重载不动）。
 *
 * <p>命中判据：类名 contains {@code stripOverrides} 里任一条；或"点名对手"+覆写死亡链；
 * 或来源在 mods/（非盟友）+ 自己声明了血量/判死读取覆写（getHealth/isDeadOrDying/isAlive）。
 * 台账 tag {@code stripOverrides}；日志（限次）一行说明删/改了哪几个。
 */
final class OverrideStripper {

    /** 【修626-W】要剥的死亡链方法（SRG 名；实证取自对手实体类的 javap 输出）。 */
    static final String[] DEATH_CHAIN = {
            "m_6469_",   // hurt(DamageSource, float): boolean
            "m_6475_",   // actuallyHurt(DamageSource, float): void
            "m_21153_",  // setHealth(float): void
            "m_21223_",  // getHealth(): float
            "m_6667_",   // die(DamageSource): void
            "m_6153_",   // tickDeath(): void（【20261225】原版死亡计时收尾；不剥则自定义空实现会永远到不了 deathTime>=20）
            "m_142687_", // remove(Entity.RemovalReason): void
            "m_6074_",   // kill(): void
            "m_6084_",   // isAlive(): boolean
            "m_21224_",  // isDeadOrDying(): boolean
            "m_213877_", // isRemoved(): boolean（【20261223】Read 侧"我还在/没被摘"）
            "m_142467_"  // setRemoved(RemovalReason): void（【20261223】存在抹除汇合点）
    };

    /**
     * 【20261225】身份链覆写（getId / getUUID）：只在显式目标上剥。
     * <p>实证：真终端 某实体Entity#m_20148_ 每次返回随机 UUID、#m_19879_ 每次返回随机 id
     * ⇒ 客户端攻击包带的是幽灵 id（服务端查无此人）、服务端移除包也无法按 id 送达，于是“改血成功但打不死”。
     * 自动/隐式目标不碰（保留模组自己的身份实现）。
     */
    static final String[][] IDENTITY_SIGS = {
            {"m_20148_", "()Ljava/util/UUID;"}, // getUUID
            {"m_19879_", "()I"}                 // getId
    };

    /** 【20261223】死亡链的精确 (SRG 名, 描述符) 对 —— 只改这些签名，防同名重载误伤。 */
    static final String[][] DEATH_SIGS = {
            {"m_6469_", "(Lnet/minecraft/world/damagesource/DamageSource;F)Z"},
            {"m_6475_", "(Lnet/minecraft/world/damagesource/DamageSource;F)V"},
            {"m_21153_", "(F)V"},
            {"m_21223_", "()F"},
            {"m_6667_", "(Lnet/minecraft/world/damagesource/DamageSource;)V"},
            {"m_6153_", "()V"},
            {"m_142687_", "(Lnet/minecraft/world/entity/Entity$RemovalReason;)V"},
            {"m_6074_", "()V"},
            {"m_6084_", "()Z"},
            {"m_21224_", "()Z"},
            {"m_213877_", "()Z"},
            {"m_142467_", "(Lnet/minecraft/world/entity/Entity$RemovalReason;)V"}
    };

    /** 【20261223】剥过/改过的类名（斜杠形态）→ 最近一次时间戳（自证/对账用）。 */
    static final ConcurrentHashMap<String, Long> STRIPPED = new ConcurrentHashMap<String, Long>();

    private OverrideStripper() {
    }

    /** 该（斜杠）类是否被本类处理过（删或改写）。 */
    static boolean wasStripped(String slash) {
        return slash != null && STRIPPED.containsKey(slash);
    }

    /** 【20261225】读血/写血/判死四件：自动/隐式目标不剥（保留自定义血量实现）；仅显式目标剥。 */
    static boolean isHealthCore(String name) {
        return "m_21223_".equals(name)   // getHealth
                || "m_21153_".equals(name)   // setHealth
                || "m_21224_".equals(name)   // isDeadOrDying
                || "m_6084_".equals(name);   // isAlive
    }

    /** 【20261225】身份链覆写（getId/getUUID）：仅显式目标剥。 */
    static boolean isIdentityCore(String name) {
        return "m_20148_".equals(name) || "m_19879_".equals(name);
    }

    /** 精确签名查表：死亡链或身份链。 */
    private static String knownDescAny(String name) {
        String d = knownDesc(name);
        if (d != null) {
            return d;
        }
        for (int i = 0; i < IDENTITY_SIGS.length; i++) {
            if (IDENTITY_SIGS[i][0].equals(name)) {
                return IDENTITY_SIGS[i][1];
            }
        }
        return null;
    }

    /**
     * 【20261225 · 04:00 局护栏】这个类是否是**显式目标**（只有显式目标才允许剥读血/写血/判死四件）。
     *
     * <p>显式来源（任一命中即可）：
     * <ul>
     *   <li>{@code structuralTargets}（结构全返回点名；隐藏类按归一化基类名匹配）；</li>
     *   <li>{@code sealClasses} / {@code sealTargets}（显式封印点名）；</li>
     *   <li>{@code stripOverrides} 列表；</li>
     *   <li>{@code DrillTargets} 点名前缀（用户配置的对练靶 = 对局点名）；</li>
     *   <li>{@code OpponentLedger} 处决档案（玩家用剑实际打过的实体 = 剑命中目标）。</li>
     * </ul>
     * 纯自动来源（{@code AllReturnAuto.eligible} 自动覆盖、仅 mods 来源 + 读血覆写形状）不算显式。
     * 纯字符串/配置查询，不加载类。
     */
    static boolean explicitTarget(AgentConfig cfg, String slash) {
        try {
            if (cfg == null || slash == null) {
                return false;
            }
            String base = HiddenAccess.isHiddenName(slash) ? HiddenAccess.toSlashBase(slash) : slash;
            if (base == null || base.isEmpty()) {
                return false;
            }
            if (cfg.stripOverrides != null) {
                for (String p : cfg.stripOverrides) {
                    if (p != null && p.length() > 3 && base.contains(p)) {
                        return true;
                    }
                }
            }
            if (cfg.structuralTargets != null) {
                for (int i = 0; i < cfg.structuralTargets.size(); i++) {
                    String t = cfg.structuralTargets.get(i);
                    if (t != null && !t.isEmpty() && NameMatch.structuralHit(base, t)) {
                        return true;
                    }
                }
            }
            if (NameMatch.isNamedClass(cfg, base) || NameMatch.isNamedTargetClass(cfg, base)) {
                return true;
            }
            // 【20261225】对练靶前缀（drillTargets）不再算“显式目标”：
            //   它仍能通过 wanted() 的第一道 drillCovers 门，但只允许剥非读血死亡链（hurt/die/remove/isRemoved），
            //   读血/写血/判死四件（getHealth/setHealth/isAlive/isDeadOrDying）保留，避免 BossEntity 0 血回归。
            //   真正被剑打过的具体类仍由 OpponentLedger（处决档案）成为显式目标；stripOverrides 显式名单照旧。
            try {
                if (OpponentLedger.isOpponent(base.replace('/', '.'))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 字节里是否声明了**非读血**的死亡链覆写（隐式目标只剥这些）。 */
    private static boolean overridesDeathChainNonHealth(byte[] in) {
        if (in == null || in.length < 16) {
            return false;
        }
        try {
            final boolean[] hit = new boolean[]{false};
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                   String sig, String[] ex) {
                    if (hit[0] || isHealthCore(name)) {
                        return null;
                    }
                    for (int i = 0; i < DEATH_CHAIN.length; i++) {
                        if (DEATH_CHAIN[i].equals(name)) {
                            hit[0] = true;
                            return null;
                        }
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return hit[0];
        } catch (Throwable t) {
            return false;
        }
    }

    /** 这个类是否要剥覆写：① 显式点名；② 【修626-AB/修1095】**自动点名** —— 对手范围里、字节中真的覆写了死亡链的类。 */
    static boolean wanted(AgentConfig cfg, String slash, byte[] bytes, ProtectionDomain pd) {
        try {
            if (cfg == null || slash == null) {
                return false;
            }
            // 【20261225】隐藏类按归一化基类名匹配（/0x、+0x 兼容）
            if (HiddenAccess.isHiddenName(slash)) {
                String hb = HiddenAccess.toSlashBase(slash);
                if (hb != null && !hb.isEmpty()) {
                    slash = hb;
                }
            }
            if (cfg.stripOverrides != null) {
                for (String p : cfg.stripOverrides) {
                    if (p != null && p.length() > 3 && slash.contains(p)) {
                        return true;
                    }
                }
            }
            // 【修626-AB】自动点名：不用人手写类名 —— 只要是"点名对手"的 jar 里、父类是原版实体的类，
            //   它就是对手的实体类（死亡链覆写正是它"打不死"的根）。非实体类一律不碰。
            if (!cfg.stripOverridesAuto) {
                return false;
            }
            // 【20261223 · 通用加固】★包名伪装不再豁免★：第三方 mod 可以把类塞进 net.minecraft.* 命名空间
            //   （来源仍在 mods/）。旧实现一刀切 slash.startsWith("net/minecraft/") 当原版宿主跳过，
            //   导致这类实体自己覆写的 getHealth/isDeadOrDying/hurt/die 永远剥不掉（"基类插桩对它无效"）。
            //   现在改为按**来源**判原版：名字像原版但 jar 在 mods/ ⇒ 仍按第三方实体处理；真正原版类不受影响。
            boolean disguised = false;
            try {
                disguised = ClassOrigin.looksDisguised(slash, pd);
            } catch (Throwable ignored) {
            }
            if (OursNamespace.isOursName(slash)) {
                return false;
            }
            // 原版宿主永远不剥；伪装的第三方类按第三方处理
            if (slash.startsWith("net/minecraft/") && !disguised) {
                return false;
            }
            try {
                if (NeverTouch.isProtected(slash) && !disguised) {
                    return false;
                }
            } catch (Throwable ignored) {
                /* 允许：白名单判据失败只会多剥一个第三方类，strip 内部还有缓冲区校验 */
            }
            String dot = slash.replace('/', '.');
            // 【20261223 · 不针对】★通用兜底★：不靠 drillTargets 点名——任何从 mods/ 加载的第三方实体，
            //   只要字节里确实自己声明了 getHealth / isDeadOrDying / isAlive，就属于"用覆写绕过原版死亡判定"
            //   的形状；剥掉整条死亡链覆写，让原版实现 + 我方 LivingEntity Mixin 接管。
            //   （只覆写 hurt/remove 做动画/特性的普通实体不在此列；盟友来源不碰。）
            boolean thirdSource = false;
            try {
                thirdSource = ClassOrigin.fromMods(pd) && !AllyMods.isAllySource(pd);
            } catch (Throwable ignored) {
            }
            boolean healthCheat = thirdSource && overridesHealthRead(bytes);
            boolean explicit = explicitTarget(cfg, slash);
            // 【20261225 · 04:00 局护栏】不再让 "来源 mods + 覆写读血" 单独绕过点名限制：
            //   旧实现 !drillCovers && !disguised && !healthCheat ⇒ 任意第三方实体只要覆写 getHealth
            //   就被剥掉整条死亡链（omnimobs BossEntity 0 血的根）。现在隐式来源必须落在点名的范围里。
            if (!cfg.drillCovers(dot) && !disguised && !explicit) {
                return false;
            }
            // 【20261225】隐式/自动来源：不剥读血/写血/判死四件（保留自定义血量实现），
            //   只剥 hurt/actuallyHurt/die/remove/kill/isRemoved/setRemoved；显式目标照旧全剥。
            if (!explicit && !overridesDeathChainNonHealth(bytes)) {
                if (healthCheat) {
                    AgentLog.throttled("overrideHealthAutoSkip:" + slash,
                            "[修626-W 剥覆写][自动-跳过读血覆写] " + slash.replace('/', '.')
                                    + " 仅命中来源+读血覆写形状（未显式点名）⇒ 不剥读血/判死四件，保留自定义血量");
                }
                return false;
            }
            // ① 直接父类是原版实体 ⇒ 一定是实体类
            String sup = superNameOf(bytes);
            if (sup != null && sup.startsWith("net/minecraft/world/entity/")) {
                return true;
            }
            // ② 【修1095】★继承链中间有基类时，子类自己的覆写才是"打不死"的真凶★
            //   实机 12-03 局实证：只剥了 BossEntity（父类），某实体模组 / IronGolem 自己覆写的
            //   getHealth / isDeadOrDying 照样生效（虚分派先看子类）⇒ 血写 0 仍站着。
            //   删父类的方法不会影响子类的覆写，所以这里必须按"字节里有没有覆写"判，而不是看父类是谁。
            //   安全性：非实体类不会覆写 m_6469_ 这类 LivingEntity 方法；strip 内部 removed.isEmpty() 也会兜底。
            return overridesDeathChain(bytes);
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 取父类内部名（廉价：只读类头）。 */
    private static String superNameOf(byte[] in) {
        try {
            return in == null ? null : new ClassReader(in).getSuperName();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【20261223】字节里是否自己声明了血量/判死读取覆写（getHealth / isDeadOrDying / isAlive）。 */
    private static boolean overridesHealthRead(byte[] in) {
        if (in == null || in.length < 16) {
            return false;
        }
        try {
            final boolean[] hit = new boolean[]{false};
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                   String sig, String[] ex) {
                    if ("m_21223_".equals(name) || "m_21224_".equals(name) || "m_6084_".equals(name)) {
                        hit[0] = true;
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return hit[0];
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修1095】字节里是否真的声明了死亡链方法（只看方法名，不解析指令 ⇒ 一次类头+方法表遍历）。 */
    private static boolean overridesDeathChain(byte[] in) {
        if (in == null || in.length < 16) {
            return false;
        }
        try {
            final boolean[] hit = new boolean[]{false};
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                   String sig, String[] ex) {
                    if (hit[0]) {
                        return null;
                    }
                    for (int i = 0; i < DEATH_CHAIN.length; i++) {
                        if (DEATH_CHAIN[i].equals(name)) {
                            hit[0] = true;
                            return null;
                        }
                    }
                    return null;   // 只扫方法名：不往下看指令，但 visitMethod 本身就会回调每个方法
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return hit[0];
        } catch (Throwable t) {
            return false;
        }
    }

    /** 给定 SRG 方法名返回已知描述符；未知返回 null。 */
    static String knownDesc(String name) {
        if (name == null) {
            return null;
        }
        for (int i = 0; i < DEATH_SIGS.length; i++) {
            if (DEATH_SIGS[i][0].equals(name)) {
                return DEATH_SIGS[i][1];
            }
        }
        return null;
    }

    /** 人类可读短名（自证日志用）。 */
    static String label(String name) {
        if ("m_6469_".equals(name)) return "hurt";
        if ("m_6475_".equals(name)) return "actuallyHurt";
        if ("m_21153_".equals(name)) return "setHealth";
        if ("m_21223_".equals(name)) return "getHealth";
        if ("m_6667_".equals(name)) return "die";
        if ("m_142687_".equals(name)) return "remove";
        if ("m_6074_".equals(name)) return "kill";
        if ("m_6084_".equals(name)) return "isAlive";
        if ("m_21224_".equals(name)) return "isDeadOrDying";
        if ("m_213877_".equals(name)) return "isRemoved";
        if ("m_142467_".equals(name)) return "setRemoved";
        return name;
    }

    /**
     * 【20261223】反射判断**已加载的类**当前是否仍声明某死亡链方法。
     * @return TRUE=仍声明；FALSE=已无；null=无法判定（反射失败）
     */
    static Boolean loadedDeclares(Class<?> c, String name, String desc) {
        if (c == null || name == null || desc == null) {
            return null;
        }
        try {
            Class<?>[] ps = paramTypes(c, desc);
            if (ps != null) {
                try {
                    c.getDeclaredMethod(name, ps);
                    return Boolean.TRUE;
                } catch (NoSuchMethodException nsme) {
                    return Boolean.FALSE;
                }
            }
        } catch (Throwable ignored) {
        }
        // 反射解析签名失败 ⇒ 退回 getDeclaredMethods 按名字+类型名比对（不依赖解析入参）
        try {
            Method[] ms = c.getDeclaredMethods();
            for (int i = 0; i < ms.length; i++) {
                Method m = ms[i];
                if (m == null || !name.equals(m.getName())) {
                    continue;
                }
                if (desc.equals(methodDesc(m))) {
                    return Boolean.TRUE;
                }
            }
            return Boolean.FALSE;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 把描述符里的入参解析成 Class[]（不支持数组时返回 null）。 */
    private static Class<?>[] paramTypes(Class<?> c, String desc) {
        try {
            int end = desc.indexOf(')');
            if (end < 0) {
                return null;
            }
            List<Class<?>> out = new ArrayList<Class<?>>();
            int i = 1;
            while (i < end) {
                char ch = desc.charAt(i);
                if (ch == 'J') {
                    out.add(Long.TYPE);
                    i++;
                } else if (ch == 'D') {
                    out.add(Double.TYPE);
                    i++;
                } else if (ch == 'F') {
                    out.add(Float.TYPE);
                    i++;
                } else if (ch == 'I') {
                    out.add(Integer.TYPE);
                    i++;
                } else if (ch == 'Z') {
                    out.add(Boolean.TYPE);
                    i++;
                } else if (ch == 'B') {
                    out.add(Byte.TYPE);
                    i++;
                } else if (ch == 'C') {
                    out.add(Character.TYPE);
                    i++;
                } else if (ch == 'S') {
                    out.add(Short.TYPE);
                    i++;
                } else if (ch == 'L') {
                    int semi = desc.indexOf(';', i);
                    if (semi < 0) {
                        return null;
                    }
                    String dot = desc.substring(i + 1, semi).replace('/', '.');
                    out.add(Class.forName(dot, false, c.getClassLoader()));
                    i = semi + 1;
                } else {
                    return null;   // 数组/非法字符：不在死亡链签名里，放弃
                }
            }
            return out.toArray(new Class<?>[0]);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 方法参数类型 → 描述符（反射兜底比对用）。 */
    private static String methodDesc(Method m) {
        try {
            StringBuilder sb = new StringBuilder("(");
            Class<?>[] ps = m.getParameterTypes();
            for (int i = 0; i < ps.length; i++) {
                sb.append(typeDesc(ps[i]));
            }
            sb.append(')').append(typeDesc(m.getReturnType()));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String typeDesc(Class<?> t) {
        if (t == null) {
            return "?";
        }
        if (t == Float.TYPE) return "F";
        if (t == Double.TYPE) return "D";
        if (t == Long.TYPE) return "J";
        if (t == Integer.TYPE) return "I";
        if (t == Boolean.TYPE) return "Z";
        if (t == Byte.TYPE) return "B";
        if (t == Character.TYPE) return "C";
        if (t == Short.TYPE) return "S";
        if (t == Void.TYPE) return "V";
        if (t.isArray()) return t.getName().replace('.', '/');
        return "L" + t.getName().replace('.', '/') + ";";
    }

    /**
     * 【20261223】retransform 之后的**即时反射自证**（返回 null = 不是 LivingEntity 家族，不用打）。
     * 输出：父类链、getHealth/isDeadOrDying/isAlive/setHealth/hurt/die/remove/kill/actuallyHurt 的
     * 实际声明类、本类仍声明哪些死亡链方法、父类链（LivingEntity 以下）上的残留覆写、结论。
     * <b>不改任何字节、只读</b>；必须由调用方包 try/catch。
     */
    static String selfProof(Class<?> c) {
        try {
            if (c == null) {
                return null;
            }
            StringBuilder chain = new StringBuilder();
            Class<?> k = c;
            boolean le = false;
            for (int d = 0; k != null && d < 16; d++) {
                if (chain.length() > 0) {
                    chain.append(" → ");
                }
                chain.append(k.getName());
                if ("net.minecraft.world.entity.LivingEntity".equals(k.getName())) {
                    le = true;
                    break;
                }
                k = k.getSuperclass();
            }
            if (!le) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            sb.append(c.getName());
            // ① 每个死亡链方法的实际声明类（getMethod 走虚分派：谁声明，调用就落到谁）
            String[] labels = {"getHealth", "isDeadOrDying", "isAlive", "setHealth", "hurt", "actuallyHurt", "die", "remove", "kill", "isRemoved", "setRemoved"};
            String[] names = {"m_21223_", "m_21224_", "m_6084_", "m_21153_", "m_6469_", "m_6475_", "m_6667_", "m_142687_", "m_6074_", "m_213877_", "m_142467_"};
            sb.append("｜声明类={");
            for (int i = 0; i < names.length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(labels[i]).append("=").append(declaringClass(c, names[i], knownDesc(names[i])));
            }
            sb.append("}");
            // ② 本类当前仍声明哪些死亡链方法
            List<String> own = new ArrayList<String>();
            for (int i = 0; i < DEATH_SIGS.length; i++) {
                Boolean d = loadedDeclares(c, DEATH_SIGS[i][0], DEATH_SIGS[i][1]);
                if (Boolean.TRUE.equals(d)) {
                    own.add(label(DEATH_SIGS[i][0]));
                }
            }
            sb.append("｜本类仍声明=").append(own.isEmpty() ? "无" : own.toString());
            // ③ 父类链（LivingEntity 以下）残留覆写
            List<String> residual = new ArrayList<String>();
            Class<?> p = c.getSuperclass();
            for (int d = 0; p != null && d < 12; d++) {
                if ("net.minecraft.world.entity.LivingEntity".equals(p.getName())
                        || "java.lang.Object".equals(p.getName())) {
                    break;
                }
                for (int i = 0; i < DEATH_SIGS.length; i++) {
                    Boolean pd2 = loadedDeclares(p, DEATH_SIGS[i][0], DEATH_SIGS[i][1]);
                    if (Boolean.TRUE.equals(pd2)) {
                        residual.add(p.getName() + "#" + label(DEATH_SIGS[i][0]));
                    }
                }
                p = p.getSuperclass();
            }
            sb.append("｜父类链=").append(chain);
            sb.append("｜残留覆写=").append(residual.isEmpty() ? "无" : residual.toString());
            boolean clean = own.isEmpty() && residual.isEmpty();
            sb.append("｜结论=").append(clean ? "本类与父类链均无死亡链覆写（调用落原版）"
                    : (own.isEmpty() ? "本类已无覆写，但父类链仍有残留（见上）" : "本类仍声明死亡链覆写"));
            return sb.toString();
        } catch (Throwable t) {
            return c.getName() + "｜自证异常=" + t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
        }
    }

    private static String declaringClass(Class<?> c, String name, String desc) {
        try {
            Class<?>[] ps = paramTypes(c, desc);
            if (ps == null) {
                return "?";
            }
            Method m = c.getMethod(name, ps);
            return m.getDeclaringClass().getName();
        } catch (Throwable t) {
            return "-";
        }
    }

    /**
     * 【20261223】父类链（LivingEntity 以下）里仍自己声明死亡链方法、且来源在 mods/（非盟友、非隐藏类）的已加载父类。
     * 调用方据此对父类追加一次 retrofit —— 只剥叶子类不够时把整条链补齐（不写任何具体类名）。
     */
    static List<Class<?>> residualAncestors(Class<?> c) {
        List<Class<?>> out = new ArrayList<Class<?>>();
        try {
            if (c == null) {
                return out;
            }
            Class<?> k = c.getSuperclass();
            for (int d = 0; k != null && d < 12; d++) {
                if ("net.minecraft.world.entity.LivingEntity".equals(k.getName())
                        || "java.lang.Object".equals(k.getName())) {
                    break;
                }
                boolean hit = false;
                for (int i = 0; i < DEATH_SIGS.length && !hit; i++) {
                    if (Boolean.TRUE.equals(loadedDeclares(k, DEATH_SIGS[i][0], DEATH_SIGS[i][1]))) {
                        hit = true;
                    }
                }
                if (hit) {
                    boolean third = false;
                    boolean hidden = false;
                    try {
                        third = ClassOrigin.fromMods(k.getProtectionDomain()) && !AllyMods.isAllySource(k);
                    } catch (Throwable ignored) {
                    }
                    try {
                        hidden = LoadedIndex.isHiddenClass(k);
                    } catch (Throwable ignored) {
                    }
                    if (third && !hidden && !out.contains(k)) {
                        out.add(k);
                    }
                }
                k = k.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 执行剥离；返回新字节（没动到任何方法则返回 null = 无需改写）。 */
    static byte[] strip(String slash, byte[] in) {
        return strip(slash, in, null, true);
    }

    /**
     * 执行剥离/改写。
     *
     * @param loadedClass 重转换时传入承载类（classBeingRedefined）；首载传 null。
     *                    非 null 时按"已加载类是否仍声明该方法"逐方法选刀法：
     *                    仍声明 ⇒ 方法体改写为直调 super（保留方法槽）；已无 ⇒ 删（与首载一致）。
     */
    static byte[] strip(String slash, byte[] in, final Class<?> loadedClass) {
        return strip(slash, in, loadedClass, true);
    }

    /**
     * 【20261225】带显式/自动区分的剥离：allowHealth=false（自动/隐式目标）时**保留**
     * getHealth/setHealth/isDeadOrDying/isAlive 四件（方法体原样复制，不删不改），只剥其余死亡链；
     * allowHealth=true（显式目标）时与旧行为一致全剥。
     */
    static byte[] strip(String slash, byte[] in, final Class<?> loadedClass, final boolean allowHealth) {
        if (in == null || in.length == 0) {
            return null;
        }
        try {
            // 【修626-CS · 2026-10-12】★缓冲区/类名一致性自检★
            //   实机疑点：日志里出现过 `[修626-W D1 剥覆写] net.example.othermod.util.ExternalList
            //   删掉死亡链覆写 9 个 ⇒ [m_6074_…]`，但那个类**根本没有**这些方法（javap 实证：只有
            //   register/unregister/updateBackup/getTrackedBackup/hasBackupForUUID）。
            //   要么是字节与类名错配（并发/缓存），要么是上报口径错。无论是哪种，都说明
            //   "我们对某个类动了手"这句话可能不成立 —— 所以这里加一道硬校验：
            //   字节里自报的类名与调用方给的类名不一致 ⇒ **拒绝改写 + 记台账**，绝不改错类。
            ClassReader cr0 = new ClassReader(in);
            String self = cr0.getClassName();
            if (slash != null && self != null && !slash.equals(self)) {
                AgentLog.warn("[修626-CS 缓冲区错配] D1 收到 className=" + slash.replace('/', '.')
                        + "，但字节里自报的类是 " + self.replace('/', '.') + " ⇒ 拒绝改写（防「改错类」）");
                ActionLedger.record("stripMismatch", slash.replace('/', '.') + "｜字节内类=" + self.replace('/', '.'));
                return null;
            }
            final String sup = cr0.getSuperName();
            final boolean isInterface = (cr0.getAccess() & Opcodes.ACC_INTERFACE) != 0;
            final List<String> removed = new ArrayList<String>();
            final List<String> rewritten = new ArrayList<String>();
            final List<String> skipped = new ArrayList<String>();
            ClassWriter cw = new ClassWriter(cr0, 0);
            cr0.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                   String sig, String[] ex) {
                    String known = knownDescAny(name);
                    if (known == null || !known.equals(desc)) {
                        return super.visitMethod(access, name, desc, sig, ex);
                    }
                    // 【20261225 · 04:00 局护栏】自动/隐式目标：保留读血/写血/判死四件（原样复制方法体）
                    if (!allowHealth && isHealthCore(name)) {
                        skipped.add(label(name) + "(" + desc + "：自动-跳过读血覆写)");
                        return super.visitMethod(access, name, desc, sig, ex);
                    }
                    // 【20261225】身份覆写同样只对显式目标剥（自动目标保留原身份实现）
                    if (!allowHealth && isIdentityCore(name)) {
                        skipped.add(label(name) + "(" + desc + "：自动-跳过身份覆写)");
                        return super.visitMethod(access, name, desc, sig, ex);
                    }
                    // 抽象/本地/静态：没有可改写的实例方法体（也绝不会是实体覆写）
                    if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_STATIC)) != 0) {
                        skipped.add(label(name) + "(" + desc + "：抽象/本地/静态)");
                        return super.visitMethod(access, name, desc, sig, ex);
                    }
                    if (sup == null || isInterface) {
                        skipped.add(label(name) + "（无父类/接口）");
                        return super.visitMethod(access, name, desc, sig, ex);
                    }
                    boolean keepSlot;
                    if (loadedClass == null) {
                        keepSlot = false;   // 首载：删方法（旧语义）
                    } else {
                        Boolean decl = loadedDeclares(loadedClass, name, desc);
                        if (decl == null) {
                            keepSlot = false;   // 已加载形态未知：保守按首载一致处理（删）
                            skipped.add(label(name) + "(已加载形态未知)");
                        } else {
                            keepSlot = decl.booleanValue();
                        }
                    }
                    if (!keepSlot) {
                        removed.add(name + desc);
                        return null;   // ★ 删掉这个覆写（调用将落到父类/原版实现）
                    }
                    // 重转换且已加载类仍声明该方法 ⇒ 保留方法槽，方法体换成“直调 super 同名同签名”
                    MethodVisitor mv = super.visitMethod(access, name, desc, sig, ex);
                    emitSuperDelegate(mv, sup, name, desc);
                    rewritten.add(name + desc);
                    return null;   // 原方法体丢弃（不转发给 ClassWriter）
                }
            }, 0);
            if (removed.isEmpty() && rewritten.isEmpty()) {
                return null;
            }
            byte[] out = cw.toByteArray();
            String dot = slash == null ? String.valueOf(self).replace('/', '.') : slash.replace('/', '.');
            String supDot = sup == null ? "?" : sup.replace('/', '.');
            StringBuilder msg = new StringBuilder();
            // 【20261225】日志可审计：显式-剥覆写 vs 自动-跳过读血覆写
            msg.append("[修626-W D1 剥覆写]").append(allowHealth ? "[显式-剥覆写] " : "[自动-跳过读血覆写] ")
                    .append(dot).append("（父类=").append(supDot).append("）");
            if (!removed.isEmpty()) {
                msg.append("删掉死亡链覆写 ").append(removed.size()).append(" 个⇒").append(removed);
            }
            if (!rewritten.isEmpty()) {
                if (!removed.isEmpty()) {
                    msg.append("；");
                }
                msg.append("改写 ").append(rewritten.size()).append(" 个死亡链覆写为直调 super⇒").append(rewritten)
                        .append("（保留方法槽，重转换安全）");
            }
            msg.append(" —— 调用不再落到它的自定义「不死」语义");
            if (!skipped.isEmpty()) {
                msg.append("｜跳过=").append(skipped);
            }
            AgentLog.warn(msg.toString());
            ActionLedger.record("stripOverrides", (allowHealth ? "显式-剥覆写 " : "自动-跳过读血覆写 ") + dot
                    + " ⇒ 删 " + removed + " / 改直调super " + rewritten
                    + (skipped.isEmpty() ? "" : " / 跳过 " + skipped));
            STRIPPED.put(slash == null ? self : slash, Long.valueOf(TrustedClock.monoMillis()));
            return out;
        } catch (Throwable t) {
            AgentLog.warn("[修626-W D1 剥覆写] " + slash + " 失败（保持原字节）：" + t);
            return null;
        }
    }

    /**
     * 把方法体写成：aload_0; <按描述符加载全部入参>; invokespecial super.<name><desc>; <return>。
     * 只对已知死亡链签名调用（入参只含基本类型/单个对象引用），无分支 ⇒ 不需要 StackMapTable。
     */
    private static void emitSuperDelegate(MethodVisitor mv, String sup, String name, String desc) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        int slot = 1;
        int argSlots = 0;
        int end = desc.indexOf(')');
        int i = 1;
        while (i < end) {
            char ch = desc.charAt(i);
            if (ch == 'J') {
                mv.visitVarInsn(Opcodes.LLOAD, slot);
                slot += 2;
                argSlots += 2;
                i++;
            } else if (ch == 'D') {
                mv.visitVarInsn(Opcodes.DLOAD, slot);
                slot += 2;
                argSlots += 2;
                i++;
            } else if (ch == 'F') {
                mv.visitVarInsn(Opcodes.FLOAD, slot);
                slot++;
                argSlots++;
                i++;
            } else if (ch == 'I' || ch == 'Z' || ch == 'B' || ch == 'C' || ch == 'S') {
                mv.visitVarInsn(Opcodes.ILOAD, slot);
                slot++;
                argSlots++;
                i++;
            } else if (ch == 'L') {
                int semi = desc.indexOf(';', i);
                mv.visitVarInsn(Opcodes.ALOAD, slot);
                slot++;
                argSlots++;
                i = semi < 0 ? end : semi + 1;
            } else {
                // 未知类型：理论上到不了这里（knownDesc 白名单），保险起见放弃剩余指令
                break;
            }
        }
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, sup, name, desc, false);
        char ret = end + 1 < desc.length() ? desc.charAt(end + 1) : 'V';
        if (ret == 'V') {
            mv.visitInsn(Opcodes.RETURN);
        } else if (ret == 'F') {
            mv.visitInsn(Opcodes.FRETURN);
        } else if (ret == 'Z' || ret == 'B' || ret == 'C' || ret == 'S' || ret == 'I') {
            mv.visitInsn(Opcodes.IRETURN);
        } else if (ret == 'J') {
            mv.visitInsn(Opcodes.LRETURN);
        } else if (ret == 'D') {
            mv.visitInsn(Opcodes.DRETURN);
        } else {
            mv.visitInsn(Opcodes.ARETURN);
        }
        int max = 1 + argSlots;
        mv.visitMaxs(max, max);
        mv.visitEnd();
    }
}
