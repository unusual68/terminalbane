package com.terminalbane.core;

import java.security.CodeSource;
import java.security.ProtectionDomain;

/**
 * 【第32轮修241 b4】来源三证（mod 侧）：类名前缀 + {@code ProtectionDomain.codeSource} <b>双判据</b>。
 * <p>攻击面（攻防清单 #11）：对手实体类放进 {@code net.minecraft.x} 包（jar 在 /mods/）⇒ 旧判定只看类名前缀，
 * 判成"原版非第三方" ⇒ 清场/批量清理/物品扫描全部豁免；配合动态类名（每启动随机包名）连 typeBanned 也失效。
 * <p>判据②（结构性铁证）：原版/Forge 类永远住在 {@code .minecraft/libraries/} 或版本 jar 里，
 * <b>不会出现在 /mods/ 或可写目录</b> ⇒ 类名像原版/我方、来源却在 mods/或可写目录 = <b>包名伪装</b>，按第三方处理。
 * <p>与 agent 侧 ClassOrigin（修215）判据一致；mod 侧这次才补上（清单标注的缺口）。
 */
public final class ClassOrigin {
    /** 可写目录（对手可放任意 jar）：sdcard / storage / 临时 / 挂载。 */
    private static final String[] WRITABLE = {
            "/sdcard", "/storage", "/data/local/tmp", "/tmp", "/mnt"
    };

    private ClassOrigin() {
    }

    /** 【修993】来源判定缓存（通用做法 的 computeIfAbsent）：热路径不再每次问 ProtectionDomain。 */
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, String> SRC_CACHE =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, String>();
    private static final java.util.concurrent.ConcurrentHashMap<Class<?>, Boolean> SELF_CACHE =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, Boolean>();
    private static final int CACHE_MAX = 4096;

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void putCapped(java.util.Map m, Object k, Object v) {
        try {
            if (m.size() >= CACHE_MAX) {
                m.clear();
            }
            m.put(k, v);
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    /** codeSource 路径（小写；拿不到返回空串）。 */
    public static String codeSource(Class<?> c) {
        try {
            if (c == null) {
                return "";
            }
            String cached = SRC_CACHE.get(c);
            if (cached != null) {
                return cached;
            }
            String computed = codeSource0(c);
            putCapped(SRC_CACHE, c, computed);
            return computed;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String codeSource0(Class<?> c) {
        try {
            ProtectionDomain pd = c.getProtectionDomain();
            if (pd == null) {
                return "";
            }
            CodeSource cs = pd.getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return "";
            }
            String p = cs.getLocation().getPath();
            return p == null ? "" : p.toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 代码来源落在 /mods/（= 第三方 mod 铁证）。 */
    public static boolean fromMods(Class<?> c) {
        try {
            String src = codeSource(c);
            if (src.isEmpty()) {
                return false;
            }
            // 【2026-12-16】与 agent 侧同口径：只认“jar 所在目录名就是 mods”。
            //   旧的 contains("/mods/") 会命中 libraries/cpw/mods/…（ModLauncher 的库），把底座误判第三方。
            int bang = src.indexOf("!/");
            if (bang >= 0) src = src.substring(0, bang);
            int hash = src.indexOf("%23");
            if (hash >= 0) src = src.substring(0, hash);
            int jar = src.lastIndexOf(".jar");
            if (jar >= 0) src = src.substring(0, jar + 4);
            int slash = src.lastIndexOf('/');
            String dir = slash >= 0 ? src.substring(0, slash) : "";
            return dir.endsWith("/mods") || dir.equals("mods");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 代码来源落在可写目录（= 可疑铁证）。 */
    /**
     * 【修915】按**类名**判断是否"第三方模组类"（原版/Forge/JDK/我方/启动器 都算框架侧）。
     * 给"只有名字、没有 Class 引用"的调用点（栈帧字符串）用。
     */
    public static boolean fromMods498(String className) {
        try {
            if (className == null || className.isEmpty()) {
                return false;
            }
            String s = className.replace('\u0000', ' ').replace('/', '.').trim();
            return !(s.startsWith("net.minecraft.") || s.startsWith("net.minecraftforge.")
                    || s.startsWith("cpw.mods.") || s.startsWith("com.mojang.")
                    || s.startsWith("org.lwjgl.") || s.startsWith("com.google.")
                    || s.startsWith("io.netty.") || s.startsWith("org.spongepowered.")
                    || s.startsWith("oshi.") || s.startsWith("it.unimi.")
                    || s.startsWith("mio.") || s.startsWith("com.tungsten.")
                    || s.startsWith("kotlin.") || s.startsWith("org.jetbrains.")
                    || s.startsWith("java.") || s.startsWith("jdk.") || s.startsWith("sun.")
                    || s.startsWith("com.terminalbane."));
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean fromWritable(Class<?> c) {
        try {
            String src = codeSource(c);
            if (src.isEmpty()) {
                return false;
            }
            // 【第32轮修295】正经居所豁免（对齐 agent 侧修250 isLegitHome）：
            // FCL 把 libraries / versions / assets 全放在 /storage 下；不加豁免时，
            // Mixin 框架 / Guava / 游戏版本 jar 都会被判「可写目录 ⇒ 可疑」（修224 启动崩的根因模式）。
            if (src.contains("/libraries/") || src.contains("/versions/")
                    || src.contains("/assets/") || src.contains("/jrt/")) {
                return false;
            }
            for (int i = 0; i < WRITABLE.length; i++) {
                if (src.startsWith(WRITABLE[i])) {
                    return true;
                }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【b4 判据】类名像原版/框架/我方，但来源在 mods/或可写目录 ⇒ <b>包名伪装</b>（按第三方处理）。
     * <p>只对"名字像原版/我方"的类做此判定（普通第三方类本来就该被清）。
     * <p>【车45ET · 修610】★自家代码源豁免★ —— 判据②原样对**我方自己的类**也成立（terminalbane 的 jar
     * 本来就住在 {@code /mods/} 里），于是 {@code com.terminalbane.*}（剑御傀儡 SwordWarden / 自研闪电
     * TerminalBolt）被判成"包名伪装 ⇒ 第三方"，被自家「代码根除 / 批量清理」清掉并拖进首刀总攻 + 类型按住
     * （2026-10-03 14:11:28 日志铁证：`批量清理：第三方实体 3 个（TerminalBolt×1、SwordWarden×1、…）`）
     * ⇒ 傀儡反复被自家清、`傀儡哨兵`反复重建。修法：**与本类（ClassOrigin）同一个 codeSource = 同一个
     * jar = 自家 ⇒ 永不算伪装**（比"按 jar 文件名猜"稳，构建改名/换路径都不会误判）。
     */
    public static boolean disguised(String name, Class<?> c) {
        try {
            if (name == null || c == null) {
                return false;
            }
            boolean looksTrusted = name.startsWith("net.minecraft.")
                    || name.startsWith("net.minecraftforge.")
                    || name.startsWith("com.terminalbane.");
            if (!looksTrusted) {
                return false;
            }
            // 【修610】自家 jar 豁免（放在最前：本文件必然在我方 jar 里）
            if (sameCodeSourceAsSelf(c)) {
                return false;
            }
            return fromMods(c) || fromWritable(c);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【车45ET · 修610】该类是不是"与我方同一个 codeSource"（= 同一个 jar / 同一个 classpath 条目）。
     * <p>拿不到来源（空串）时**不算自家**（保守：宁可维持旧判定，也不要给对手留"来源不明"的豁免口子）。
     */
    public static boolean sameCodeSourceAsSelf(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            String self = codeSource(ClassOrigin.class);
            String me = codeSource(c);
            if (self.isEmpty() || me.isEmpty()) {
                return false;
            }
            return self.equals(me);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【车45ET · 修610】类名级"自家"判定（唯一口径，供清场/收尾/类型清场共用）。 */
    /** 【修626-AO】我们自己 jar 的位置（缓存；用于"冒充我方类名"的判定）。 */
    private static volatile String SELF_LOC = null;

    private static String selfLoc() {
        try {
            if (SELF_LOC == null) {
                java.security.CodeSource cs = ClassOrigin.class.getProtectionDomain().getCodeSource();
                SELF_LOC = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString();
            }
        } catch (Throwable ignored) {
        }
        return SELF_LOC == null ? "" : SELF_LOC;
    }

    /** 【修626-AO · 2026-10-11】★补漏★"自家类"必须**名字 + 来源**都对：
     *  <p>旧实现只看类名（{@code startsWith("com.terminalbane.")}）⇒ **对手只要把自己的类命名成
     *  {@code com.terminalbane.*}（从它自己的 jar 加载）就会被我们当自家**：`KillFinish` 跳过收尾、
     *  `TypePurge` 跳过类型清场、`PurgeKit` 排除、`BaneCore` 跳过 ⇒ 它直接对我们的剑免疫。
     *  <p>现在要求**来源 jar 就是我们自己那个**（agent jar 的 {@code com.terminalbane.agent.*} 也算自家）。
     *  拿不到自己的来源时退回旧行为（宁可不误伤自家）。 */
    public static boolean isSelfClass(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            // 【修993】结果缓存：类身份不可变，判一次就够（热路径每刀都要问）。
            Boolean cached = SELF_CACHE.get(c);
            if (cached != null) {
                return cached.booleanValue();
            }
            boolean v = isSelfClass0(c);
            putCapped(SELF_CACHE, c, Boolean.valueOf(v));
            return v;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isSelfClass0(Class<?> c) {
        try {
            if (!c.getName().startsWith("com.terminalbane.")) {
                return false;
            }
            String own = selfLoc();
            if (own.length() == 0) {
                // 【P0-3/K-39】拿不到自身来源时不能再 fail-open（否则任何 com.terminalbane.* 冒名者都算自家）。
                // 退化为类加载器身份：只有与我方 ClassOrigin 同一个 loader 才可能是自家。
                return c.getClassLoader() == ClassOrigin.class.getClassLoader();
            }
            java.security.CodeSource cs = c.getProtectionDomain().getCodeSource();
            String loc = (cs == null || cs.getLocation() == null) ? "" : cs.getLocation().toString();
            if (loc.length() == 0) {
                return false;  // 无来源（运行时生成/隐藏类）⇒ 绝不当自家
            }
            if (loc.equals(own)) {
                return true;
            }
            boolean agentish = c.getName().startsWith("com.terminalbane.agent.");
            if (agentish && loc.contains("terminalbane-agent")) {
                return true;
            }
            // ★冒名者：名字像我方、来源却不是我方 ⇒ 记账（一次）
            try {
                GuardEvents.reportThrottled("impostorSelf:" + c.getName(),
                        "[修626-AO 冒充我方] " + c.getName() + " 名字像我方，但来源=" + loc
                                + " ⇒ 判为冒名，不再享受自家保护");
                ActionLedger.record("impostorSelf", c.getName() + "｜来源=" + loc);
            } catch (Throwable ignored) {
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【车45ET · 修610】类名级"自家类型"判定（字符串形，供类型清场名单用）。 */
    /** 【审查 P2-3】**严格版**：类名解析不到时返回 **false**（原来的 fail-open 会让
     *  "名为 com.terminalbane.* 的不存在类"反而获得金身保护 ⇒ 给对手留了伪装入口）。 */
    public static boolean isSelfTypeStrict(String className) {
        try {
            if (className == null || !className.startsWith("com.terminalbane.")) {
                return false;
            }
            return isSelfClass(Class.forName(className, false, ClassOrigin.class.getClassLoader()));
        } catch (Throwable ignored) {
            return false;   // 严格：解析不到 ⇒ 不认
        }
    }

    public static boolean isSelfType(String className) {
        try {
            // 【修626-AO】字符串版没有 Class 对象 ⇒ 先按名字粗筛，再**解析成 Class 走来源校验**
            if (className == null || !className.startsWith("com.terminalbane.")) {
                return false;
            }
            try {
                return isSelfClass(Class.forName(className, false, ClassOrigin.class.getClassLoader()));
            } catch (Throwable ignored) {
                // 【修654g · 审计 K-03】旧实现 fail-open 返回 true ⇒ 对手把类命名成 com.terminalbane.*
                //   就能跳过压制阶梯/生成闸门/类型按住。自家判定必须 fail-closed（解析不到 = 不是自家）。
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }
}