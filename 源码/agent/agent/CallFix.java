package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 第28轮修18：「调用点修复」规则 —— 把**任意类**（含原版类 net/minecraft/…）里对某个方法的调用
 * 就地改写成别的东西。用于收拾「对手把它的坏调用注入进了原版类」这类修不到的情形
 * （19:08 崩溃：外部模组 把 {@code com.example.api.dx2d.OverlayRenderer.loadImage} 的调用塞进了
 * 原版 {@code net.minecraft.world.item.ItemStack#m_41666_}，而我们只能按前缀封对手自己的类）。
 *
 * <p>配置语法（一行多条，用 {@code ~} 分隔；写在 properties 的 {@code callFixes} 键里）：
 * <pre>
 *   规则 := 类过滤#owner|方法|描述 = 动作
 *   类过滤 := 逗号分隔的子串（contains 匹配，点号会转斜杠）或 * （任意类）
 *   owner/方法/描述 := 子串匹配（owner 大小写不敏感）/ 精确匹配 / 精确匹配；* 表示任意
 *   可选类过滤记号 := 在类过滤里写 {@code @op=virtual|special|static|interface}（可多条）⇒ 只命中
 *                       对应 invoke 形态（0xB6/0xB7/0xB8/0xB9）；防止 super.getHealth()（invokespecial）
 *                       被改指桥后递归、或静态同名调用被换成收 receiver 的桥而破坏栈。
 *   动作 := NEUTER  |  新owner|新方法|新描述
 * </pre>
 *
 * <p><b>NEUTER</b>（推荐）：把那条 invoke 指令**原地换成等长的“堆栈等价”字节码**，
 * 让这次调用**根本不会发生**，但操作数栈的效果与原来完全一致（所以 StackMapTable 无需重算）：
 * <ul>
 *   <li>弹出全部实参（含 invokevirtual 的 receiver）——必要时用 pop2 合并两个 1 槽值；</li>
 *   <li>有返回值时压入一个同类型的常量（int/float/long/double 的 0、引用 null）；</li>
 *   <li>剩余字节用 nop 补齐到 3 字节（invokestatic / invokevirtual / invokespecial 都是 3 字节）。</li>
 * </ul>
 * 例：把 dx2d/dx3d 的全部 native 覆盖层调用（安卓上没有 native 库，一调必 UnsatisfiedLinkError）
 * 整体哑火：{@code *#com/example/api/dx2d/OverlayRenderer|*|*=NEUTER}
 *
 * <p>默认规则见 {@link AgentConfig#DEFAULT_CALL_FIXES}。
 */
public final class CallFix {

    /** 类过滤（小写、斜杠形式）；空 = 任意类。 */
    public final List<String> classFilters;
    /** 【第31轮修8】只作用于「第三方类」（= 排除原版/Forge/JDK/框架/我们自己）——「通用、不针对」的关键。 */
    public final boolean thirdPartyOnly;
    /** 被调用方 owner 子串（小写斜杠形式）；"*" = 任意。 */
    public final String ownerPattern;
    /** 【第32轮修151】NEUTER_TRUE：哑火且“恒真”（boolean/int 族压 1）——用于破解“canRemoveEntity 之类”的保护判定。 */
    public boolean neuterTrue;
    /** 方法名（精确匹配）；"*" = 任意。 */
    public final String methodPattern;
    /** 描述符（精确匹配）；"*" = 任意。 */
    public final String descPattern;
    /** true = 堆栈等价“消除这次调用”；false = 等长替换成新方法。 */
    public final boolean neuter;
    /**
     * 【20261224】可选 opcode 过滤：0 = 任意；否则位掩码（1=invokevirtual 0xB6、2=invokespecial 0xB7、
     * 4=invokestatic 0xB8、8=invokeinterface 0xB9）。规则左侧类过滤里写 {@code @op=virtual}
     * （可写多个 {@code @op=...}，也支持 special/static/interface 或 0xB6 形式的单值）即可只让
     * 指定调用形态命中。用于避免 {@code super.getHealth()}（invokespecial）被改指 HookBridge 后
     * 形成递归、或静态同名调用被换成“收 receiver”的桥而破坏栈。
     * <p>只影响“是否命中规则”；NEUTER 的语义与既有规则不变。
     */
    public int allowedOps = 0;
    /**
     * 【20261227】结构标记：本规则由 agent **自动安装**（autoMixinGuard / 渲染链封堵 / @Overwrite封堵 /
     * 断链 / 容器门 等），不是用户显式配置的 callFixes。
     * <p>命中点若落在「Mixin 注入生成的方法体」内（handler$/mixin$/foreign$ 等，见
     * {@link EntityGuard#isInjectedMethodName(String)}），则**跳过**这条规则：这类方法体里的调用是
     * 模组自己的正常 API 调用，不是对手注入进原版方法体的调用；自动哑火会把正常返回值换成
     * null/0（20261227 20:43 实机：handler 里取配置对象被换成 null ⇒ NPE）。
     * <p>显式规则（{@link #parse(String)} 解析）保持 false ⇒ System.exit / Unsafe / Instrumentation
     * 等安全防护照旧在注入方法体里生效。
     */
    public boolean skipInjectedBodies;
    /** 替换目标（neuter=false 时有效）。 */
    public final String newOwner;
    public final String newMethod;
    public final String newDesc;
    /**
     * 【第31轮修51】命中的调用名里**含有这个子串就放过**（小写匹配）。
     * <p>专用于「拦截 Mixin 注入」：Mixin 生成的处理器叫 {@code handler$<hash>$<modid>$<name>}，
     * 我们把第三方的一律哑火、只放过含自己 modid（terminalbane）的那些。
     */
    public final String excludeSubstr;
    /**
     * 【车45CL ·修566】**点名范围**（逗号分隔的 modid 段；空/null = 不做范围限制，旧行为）。
     * <p>专用于「拦截 Mixin 注入」：只有当 handler$ 名字里的 **modid 段**命中本名单时才哑火
     * ⇒ 友军/内容 mod 的注入不再被误拔。
     * <p><b>病根（45CK 实测）</b>：`handler$…$source_of_annihilation$…` 这类身份不在 {@link #excludeSubstr}
     * 里 ⇒ 被一律哑火 ⇒ 内容 mod 注入到 `TextureAtlas / ItemRenderer / ItemInHandRenderer / ParticleEngine`
     * 的整条渲染链被拔掉 ⇒ **物品图标全空白**（原版物品走别的路径，所以看起来“只有内容 mod 物品空白”）。
     */
    public String onlySubstr;
    /** 【第32轮修197】类排除：**调用方类名**含这些子串（小写斜杠）时放过（与类过滤相反；规则里以 ! 前缀书写）。 */
    public java.util.List<String> classExcludes = java.util.Collections.emptyList();
    /** 【第32轮修105】字段规则（{@code "field:"} 前缀）：NEUTER = GETSTATIC → aconst_null;nop;nop（等长、栈效果相同）。 */
    public boolean isField;

    private CallFix(List<String> classFilters, String ownerPattern, String methodPattern, String descPattern,
                    boolean neuter, String newOwner, String newMethod, String newDesc,
                    boolean thirdPartyOnly) {
        this(classFilters, ownerPattern, methodPattern, descPattern, neuter, newOwner, newMethod, newDesc,
                thirdPartyOnly, null);
    }

    private CallFix(List<String> classFilters, String ownerPattern, String methodPattern, String descPattern,
                    boolean neuter, String newOwner, String newMethod, String newDesc,
                    boolean thirdPartyOnly, String excludeSubstr) {
        this.excludeSubstr = excludeSubstr;
        this.classFilters = classFilters;
        this.thirdPartyOnly = thirdPartyOnly;
        this.ownerPattern = ownerPattern;
        this.methodPattern = methodPattern;
        this.descPattern = descPattern;
        this.neuter = neuter;
        this.newOwner = newOwner;
        this.newMethod = newMethod;
        this.newDesc = newDesc;
    }

    /** 解析一条规则；非法返回 null（agent 只记日志、不抛错）。 */
    public static CallFix parse(String raw) {
        try {
            if (raw == null) {
                return null;
            }
            String s = raw.trim();
            if (s.length() == 0 || s.startsWith("#")) {
                return null;
            }
            // 【20261224】规则分隔 '=' 不能误吃类过滤里的 {@code @op=...}（值在同侧）：
            //   跳过形如 @op=xxx 的 '='，只认真正的“规则=动作”分隔符。
            int eq = -1;
            for (int k = s.indexOf('='); k >= 0; k = s.indexOf('=', k + 1)) {
                if (k >= 3 && s.charAt(k - 3) == '@'
                        && (s.charAt(k - 2) == 'o' || s.charAt(k - 2) == 'O')
                        && (s.charAt(k - 1) == 'p' || s.charAt(k - 1) == 'P')) {
                    continue;
                }
                eq = k;
                break;
            }
            if (eq <= 0 || eq >= s.length() - 1) {
                return null;
            }
            String left = s.substring(0, eq).trim();
            String right = s.substring(eq + 1).trim();

            String classPart = "*";
            String callPart = left;
            int hash = left.indexOf('#');
            if (hash >= 0) {
                classPart = left.substring(0, hash).trim();
                callPart = left.substring(hash + 1).trim();
            }
            // 【第31轮修8】类过滤 = @third：只作用于「第三方类」（排除原版/Forge/JDK/框架/我们自己）
            // 【第32轮修197】新增“类排除”：以 ! 开头的过滤项 = “调用方类名含该子串就放过”
            //   （例：@third,!com/example/othermod/api/SSUtil —— 第三方类，但排除 SSUtil 自己）
            boolean thirdOnly = false;
            int allowedOps = 0;
            List<String> excludes = new ArrayList<String>();
            if (classPart.length() > 0 && !"*".equals(classPart)) {
                StringBuilder keep = new StringBuilder();
                for (String f : classPart.split(",")) {
                    String t = f.trim();
                    if (t.length() == 0) {
                        continue;
                    }
                    if ("@third".equalsIgnoreCase(t)) {
                        thirdOnly = true;
                        continue;
                    }
                    if (t.toLowerCase(Locale.ROOT).startsWith("@op=")) {
                        int mask = parseOpMask(t.substring(4));
                        if (mask == 0) {
                            return null; // 非法 @op 值 ⇒ 整条规则不生效（防止过滤静默失效变成“任意形态”）
                        }
                        allowedOps |= mask;
                        continue;
                    }
                    if (t.startsWith("!")) {
                        String ex = normalizeName(t.substring(1)).toLowerCase(Locale.ROOT);
                        if (ex.length() > 0) {
                            excludes.add(ex);
                        }
                        continue;
                    }
                    if (keep.length() > 0) {
                        keep.append(',');
                    }
                    keep.append(t);
                }
                classPart = keep.length() == 0 ? "*" : keep.toString();
            }
            // 【第32轮修105】字段规则：callPart 以 "field:" 开头 → 字段哑火（GETSTATIC 原地三字节替换）
            boolean isFieldRule = false;
            if (callPart.startsWith("field:")) {
                isFieldRule = true;
                callPart = callPart.substring("field:".length()).trim();
            }
            String[] cp = callPart.split("\\|", -1);
            if (cp.length < 3) {
                return null;
            }
            String owner = normalizeName(cp[0]);
            String method = cp[1].trim();
            String desc = cp[2].trim();
            if (owner.length() == 0) {
                owner = "*";
            }
            if (method.length() == 0) {
                method = "*";
            }
            if (desc.length() == 0) {
                desc = "*";
            }

            boolean neuterTrue = "NEUTER_TRUE".equalsIgnoreCase(right); // 【第32轮修151】
            boolean neuter = neuterTrue || "NEUTER".equalsIgnoreCase(right);
            String no = null;
            String nm = null;
            String nd = null;
            if (!neuter) {
                String[] rp = right.split("\\|", -1);
                if (rp.length < 3) {
                    return null;
                }
                no = normalizeName(rp[0]);
                nm = rp[1].trim();
                nd = rp[2].trim();
                if (no.length() == 0 || nm.length() == 0 || nd.length() == 0) {
                    return null;
                }
            }

            List<String> filters = new ArrayList<String>();
            if (classPart.length() > 0 && !"*".equals(classPart)) {
                for (String f : classPart.split(",")) {
                    String t = normalizeName(f);
                    if (t.length() > 0) {
                        filters.add(t);
                    }
                }
            }
            CallFix fx = new CallFix(filters, owner.toLowerCase(Locale.ROOT), method, desc,
                    neuter, no, nm, nd, thirdOnly);
            fx.neuterTrue = neuterTrue; // 【第32轮修151】
            fx.isField = isFieldRule;
            fx.classExcludes = excludes; // 【第32轮修197】类排除
            fx.allowedOps = allowedOps; // 【20261224】可选 opcode 过滤
            return fx;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【20261227】解析一条**自动安装**的规则 = {@link #parse(String)} + 标记 {@link #skipInjectedBodies}。
     * <p>只给 agent 程序化安装的“自动调用点规则”用（渲染链封堵 / @Overwrite封堵 / 断链 / 容器门…）；
     * 用户配置里的 callFixes 一律走 {@link #parse(String)}（显式安全规则必须在注入方法体里也生效）。
     */
    public static CallFix parseAuto(String raw) {
        CallFix fx = parse(raw);
        if (fx != null) {
            fx.skipInjectedBodies = true;
        }
        return fx;
    }

    private static String normalizeName(String s) {
        return s == null ? "" : s.trim().replace('.', '/');
    }

    /** 【20261224】单个 {@code @op=...} 记号 → 位掩码（1=virtual 2=special 4=static 8=interface）；非法返回 0。 */
    private static int parseOpMask(String s) {
        try {
            if (s == null) {
                return 0;
            }
            String t = s.trim().toLowerCase(Locale.ROOT);
            if (t.length() == 0) {
                return 0;
            }
            if ("virtual".equals(t) || "invokevirtual".equals(t) || "0xb6".equals(t) || "182".equals(t)) {
                return 1;
            }
            if ("special".equals(t) || "invokespecial".equals(t) || "0xb7".equals(t) || "183".equals(t)) {
                return 2;
            }
            if ("static".equals(t) || "invokestatic".equals(t) || "0xb8".equals(t) || "184".equals(t)) {
                return 4;
            }
            if ("interface".equals(t) || "invokeinterface".equals(t) || "0xb9".equals(t) || "185".equals(t)) {
                return 8;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** 这条规则是否允许该 invoke opcode（0xB6/0xB7/0xB8/0xB9）；allowedOps=0 恒允许。 */
    public boolean allowsOp(int opcode) {
        if (allowedOps == 0) {
            return true;
        }
        int bit = 0;
        if (opcode == 0xB6) {
            bit = 1;
        } else if (opcode == 0xB7) {
            bit = 2;
        } else if (opcode == 0xB8) {
            bit = 4;
        } else if (opcode == 0xB9) {
            bit = 8;
        }
        return bit != 0 && (allowedOps & bit) != 0;
    }

    /** 空 classFilters = 任意类。 */
    public boolean anyClass() {
        return classFilters.isEmpty();
    }

    /** 这条规则是否可能作用于该类（传入可为点号或斜杠形式，大小写不敏感）。 */
    public boolean matchesClass(String className) {
        return matchesClass(className, false);
    }

    /**
     * 【20261224 来源三证·规则补口】带来源判定的版本。
     * 包名伪装成 net.minecraft.* / 框架前缀、但实际来自 mods/ 可写目录的类，调用点规则也必须按“第三方”处理。
     * 否则 {@code @third} 规则（Unsafe 头写闸等）会被包名白名单静默放过。
     */
    public boolean matchesClass(String className, boolean forceThirdParty) {
        return matchesNormalized(normalize(className), forceThirdParty, null);
    }

    // 批量筛选时，同一类名只需归一化一次；排除表仍逐条实时读取。
    boolean matchesNormalized(String c, boolean forceThirdParty, Boolean framework) {
        // 【第32轮修197】类排除：含任一排除子串 → 放过
        for (int i = 0; i < classExcludes.size(); i++) {
            if (c.contains(classExcludes.get(i))) {
                return false;
            }
        }
        if (thirdPartyOnly) {
            // 【第31轮修8】通用规则：只改第三方类，绝不碰原版/Forge/JDK/框架/我们自己
            // 【20261224】forceThirdParty = 来源三证已判定为“包名伪装”，即使包名像框架也按第三方处理
            return forceThirdParty || !(framework != null ? framework.booleanValue() : isFrameworkClass(c));
        }
        if (classFilters.isEmpty()) {
            return true;
        }
        for (int i = 0; i < classFilters.size(); i++) {
            if (c.contains(classFilters.get(i))) {
                return true;
            }
        }
        return false;
    }

    /** 把类名统一成小写斜杠形式。 */
    static String normalize(String className) {
        return className == null ? "" : className.replace('.', '/').toLowerCase(Locale.ROOT);
    }

    /** 【第31轮修8】是否属于「原版 / Forge / JDK / 框架 / 我们」（第三方判定的白名单；点号/斜杠均可）。 */
    public static boolean isFrameworkClass(String className) {
        String classSlash = normalize(className);
        if (classSlash.length() == 0) {
            return true;
        }
        return classSlash.startsWith("net/minecraft/")
                || classSlash.startsWith("net/minecraftforge/")
                || classSlash.startsWith("com/mojang/")
                || classSlash.startsWith("cpw/mods/")
                || classSlash.startsWith("org/spongepowered/")
                // 【CR87a】阴影 javassist（如 com/example/othermod/api/javassist/…）是**库**，不是对手：
                //   17:30 局实测，死循环拦截改写 CtBehavior 后，Forge 重建事件 handler 时按 AppClassLoader
                //   解析同 jar 的兄弟类（AttributeInfo / CtMember…）失败 ⇒ 14 条 Could not find parent。
                //   库类不参与"对手改写"，与 org/objectweb/asm 同口径。
                || classSlash.startsWith("javassist/")
                || classSlash.contains("/javassist/")
                || classSlash.startsWith("java/")
                || classSlash.startsWith("javax/")
                || classSlash.startsWith("jdk/")
                || classSlash.startsWith("sun/")
                || classSlash.startsWith("com/sun/")
                || classSlash.startsWith("com/google/")
                || classSlash.startsWith("org/slf4j/")
                || classSlash.startsWith("org/apache/")
                || classSlash.startsWith("it/unimi/")
                || classSlash.startsWith("io/netty/")
                || classSlash.startsWith("org/lwjgl/")
                || classSlash.startsWith("org/jetbrains/")
                // 【20261227】常见通用库根（数学 / 字节码库）——通用库类别，不点名任何模组。
                //   与 BytecodeEditor.isFrameworkClass / BaneTransformer.isLibraryPackage / OwnerWhitelist 对齐。
                || classSlash.startsWith("org/joml/")
                || classSlash.startsWith("org/objectweb/")
                || classSlash.startsWith("kotlin/")
                || OursNamespace.isOursName(classSlash);
    }

    /**
     * 廉价预筛：类字节里是否出现过 owner 的字面量（常量池 UTF8）。
     * 只有 ownerPattern 不是 "*" 时才有值；返回 null 表示“无法廉价预筛”（此时调用方应保守跳过）。
     */
    public String prefilterPattern() {
        if ("*".equals(ownerPattern) || ownerPattern.length() == 0) {
            // 【第32轮修151】owner=* 时：若方法名不是通配，用方法名做廉价值预筛
            //（方法名一定出现在调用点的常量池里 → 可先按字符串筛类字节）
            if (methodPattern != null && !"*".equals(methodPattern)) {
                String m = methodPattern;
                int star = m.indexOf('*');
                if (star >= 0) {
                    m = m.substring(0, star);
                }
                m = m.trim();
                if (m.length() >= 4) {
                    return m;
                }
            }
            return null;
        }
        return ownerPattern;
    }

    /** 这条调用是否命中本规则。 */
    public boolean matchesCall(String owner, String method, String desc) {
        try {
            if (!"*".equals(ownerPattern)) {
                if (owner == null || !owner.toLowerCase(Locale.ROOT).contains(ownerPattern)) {
                    return false;
                }
            }
            // 第31轮修46：方法/描述改为**通配匹配**（支持 `(*)Z` 这种写法）——
            // 自动检测生成的规则需要“任意名字 + 返回 boolean”这种结构性表达。
            if (!globMatch(methodPattern, method)) {
                return false;
            }
            // 第31轮修51/52：拦截 Mixin注入时，**放过自己人 / 框架的 handler**
            // （修63：判据从“名字里含任一子串”改成“按 $ 分段精确比 modid”，避免 tb/fcl/mio/fml
            //   这种短词元把第三方 handler 误判成自己人而放过）
            if (excludeSubstr != null && excludeSubstr.length() > 0 && method != null
                    && isAllowedHandler(method, excludeSubstr)) {
                return false;
            }
            // 【车45CL ·修566】点名范围：只对「名单内身份」的 handler$ 动手（onlySubstr 为空 = 旧行为，不限制）
            if (onlySubstr != null && onlySubstr.length() > 0 && method != null
                    && !handlerMatchesCsv(method, onlySubstr)) {
                return false;
            }
            if (!globMatch(descPattern, desc)) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【第31轮修63】这个方法名是不是「自己人 / 框架」的 mixin handler（=要放过）。
     * <p>Mixin 生成的处理器统一命名 {@code handler$<hash5~6>$<modid>$<name>}：
     * <ol>
     *   <li>**精确**：把名字按 {@code $} 拆段（跳过 hash 段），任一段与名单项**相等** ⇒ 放过
     *       （例：{@code handler$zzh000$tb$setPosRaw} 的 {@code tb} 段 = 我们自己）；</li>
     *   <li>**兜底**：仅对 **长度 ≥ 5** 的词元（terminalbane / forge / minecraft / spongepowered…）
     *       保留旧的字串包含匹配 —— 防某些框架模块名不叫 modid 而被打断游戏本身；
     *       短的 tb / fcl / mio / fml **只认精确段**（它们正是之前误放过的来源）。</li>
     * </ol>
     * <p>非 {@code handler$…} 结构的方法名：退化为旧的「整串包含」（保持行为不变）。
     */
    public static boolean isAllowedHandler(String methodName, String allowCsv) {
        if (methodName == null || allowCsv == null || allowCsv.length() == 0) {
            return false;
        }
        String lower = methodName.toLowerCase(Locale.ROOT);
        if (lower.startsWith("handler$")) {
            // 【20261226 · 回响拦截豁免】盟友（含内置 优化模组）注入的 handler$
            // 与 mixinGuardAllow 里的自己人/框架同等放过：整类盟友已在裁决点放过，
            // 但 handler 方法在宿主类里，必须按方法名里的 modid 段再放一道。
            return handlerMatchesCsv(lower, allowCsv) || AllyMods.isAllyMixinHandler(lower);
        }
        return matchesTokens(lower, allowCsv);
    }

    /**
     * 【车45CL ·修566】handler$ 名字里的 **modid 段**是否命中 CSV（逐段精确比 + 长词元兜底）。
     * <p>非 {@code handler$} 结构：退化为整串包含（与 {@link #isAllowedHandler} 同口径）。
     * <p>用途一：`mixinGuard` 的「点名范围」——只有**命中**的才允许动手；
     * 用途二：靶/友军识别（`DrillTargets.modidCsv()` 推导出的 modid 段）。
     */
    public static boolean handlerMatchesCsv(String methodName, String csv) {
        if (methodName == null || csv == null || csv.length() == 0) {
            return false;
        }
        return matchesTokens(methodName.toLowerCase(Locale.ROOT), csv);
    }

    // 按内容缓存，配置热改无须显式清理；不保留任意数量或超大 CSV。
    private static final java.util.concurrent.ConcurrentMap<String, String[]> HANDLER_TOKENS =
            new java.util.concurrent.ConcurrentHashMap<String, String[]>();

    private static boolean matchesTokens(String lower, String csv) {
        String[] tokens = HANDLER_TOKENS.get(csv);
        if (tokens == null) {
            tokens = csv.split(",");
            for (int i = 0; i < tokens.length; i++) tokens[i] = tokens[i].trim().toLowerCase(Locale.ROOT);
            if (csv.length() <= 4096 && HANDLER_TOKENS.size() < 64) HANDLER_TOKENS.putIfAbsent(csv, tokens);
        }
        boolean handler = lower.startsWith("handler$");
        for (String t : tokens) {
            if (t.isEmpty()) continue;
            if (!handler || t.length() >= 5) {
                // 原长词兜底作用于整串（包括 hash），已覆盖精确段命中。
                if (lower.contains(t)) return true;
            } else if (t.indexOf('$') < 0) {
                // 第 0 段 handler 长于短词；跳过第 1 段 hash，从第 2 段逐段比。
                for (int sep = lower.indexOf('$', 8); sep >= 0; ) {
                    int start = sep + 1;
                    sep = lower.indexOf('$', start);
                    int end = sep < 0 ? lower.length() : sep;
                    if (end - start == t.length() && lower.startsWith(t, start)) return true;
                }
            }
        }
        return false;
    }

    /**
     * 【第31轮修51】**拦截 Mixin 注入**：把第三方注入到本类里的处理器调用哑火。
     * <p>Mixin 给注入代码生成的处理器统一命名 {@code handler$<hash>$<modid>$<name>}；
     * 注入到原版方法里的代码会在开头/中间调它 ——**把这条调用哑火**，
     * 那个 mixin 的逻辑就等于没执行（`@Inject` 的 cancel 也失效；返回值型注入会拿到默认值）。
     * <p>只放过方法名里含 {@code allowSubstr}（默认 terminalbane = 我们自己）的那些。
     */
    public static CallFix autoMixinGuard(String classSlashLower, String allowSubstr) {
        return autoMixinGuard(classSlashLower, allowSubstr, null);
    }

    /**
     * 【车45CL ·修566】带**点名范围**的版本：{@code onlySubstr} 非空 ⇒ 只有命中该名单的 handler$ 才哑火
     * （名单为空字符串时由调用方直接跳过，不生成规则）。
     */
    public static CallFix autoMixinGuard(String classSlashLower, String allowSubstr, String onlySubstr) {
        try {
            List<String> filters = new ArrayList<String>();
            filters.add(classSlashLower);
            CallFix fx = new CallFix(filters, classSlashLower, "handler$*", "*", true, null, null, null, false,
                    allowSubstr == null || allowSubstr.length() == 0
                            ? "terminalbane" : allowSubstr.toLowerCase(Locale.ROOT));
            if (onlySubstr != null && onlySubstr.length() > 0) {
                fx.onlySubstr = onlySubstr.toLowerCase(Locale.ROOT);
            }
            // 【20261227】自动规则：不得作用在 Mixin 注入生成的方法体内部
            //（否则会把 handler 里对第三方 API 的调用当“对手调用”哑火 ⇒ 20:43 NPE）
            fx.skipInjectedBodies = true;
            return fx;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 通配匹配：`*` 表示任意长度（不含 `*` 时等价于 equals）。 */
    public static boolean globMatch(String pattern, String value) {
        try {
            if (pattern == null || pattern.length() == 0 || "*".equals(pattern)) {
                return true;
            }
            if (value == null) {
                return false;
            }
            int star = pattern.indexOf('*');
            if (star < 0) {
                return pattern.equals(value);
            }
            if (star == pattern.lastIndexOf('*')) {
                // 首尾不可重叠，保留原来逐段推进 idx 的语义。
                int tail = pattern.length() - star - 1;
                return value.length() >= pattern.length() - 1
                        && value.regionMatches(0, pattern, 0, star)
                        && value.regionMatches(value.length() - tail, pattern, star + 1, tail);
            }
            if (!pattern.startsWith("*") && !value.startsWith(pattern.substring(0, star))) {
                return false;
            }
            if (!pattern.endsWith("*")
                    && !value.endsWith(pattern.substring(pattern.lastIndexOf('*') + 1))) {
                return false;
            }
            String[] parts = pattern.split("\\*", -1);
            int idx = 0;
            for (String p : parts) {
                if (p.length() == 0) {
                    continue;
                }
                int at = value.indexOf(p, idx);
                if (at < 0) {
                    return false;
                }
                idx = at + p.length();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【第31轮修46】**自动检测**专用：给“容器子类”生成一条规则 ——
     * 把**本类内部**那些「返回 boolean 的自调用」全部哑火。
     * <p>
     * 结构含义：类 X 直接继承 JDK/fastutil 容器（Map/Set/List/…），且它的写操作（remove/put/clear…）
     * 里会先问一句“该不该拦”（返回 boolean 的私有判断）—— 把判断哑火（恒为 false），它就不再拦住
     * 原版与我们自己的移除。
     * <p>判据完全是**结构性的**：不含任何 mod 名、不含任何方法名。
     */
    public static CallFix autoGateContainers(String classSlashLower) {
        try {
            List<String> filters = new ArrayList<String>();
            filters.add(classSlashLower);
            // owner = 本类自身（子串匹配）；方法任意；描述 = 任意参数 + 返回 boolean
            CallFix fx = new CallFix(filters, classSlashLower, "*", "(*)Z", true, null, null, null, false);
            // 【20261227】自动规则：不得作用在 Mixin 注入生成的方法体内部
            fx.skipInjectedBodies = true;
            return fx;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 日志用的简短描述。 */
    public String describe() {
        String call = (allowedOps == 0 ? "" : ("[op=" + allowedOps + "]"))
                + (ownerPattern + "|" + methodPattern + "|" + descPattern);
        if (neuter) {
            return call + " → 哑火";
        }
        return call + " → " + newOwner + "|" + newMethod + "|" + newDesc;
    }

    /** 规则是否配置完整可用（通配全部又无法预筛的一定会拖慢全局，直接拒绝）。 */
    public boolean usable() {
        if (anyClass()) {
            return prefilterPattern() != null;
        }
        return true;
    }
}
