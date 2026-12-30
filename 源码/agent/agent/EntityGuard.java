package com.terminalbane.agent;

import java.util.Locale;

/**
 * 【修642 · 2026-10-28】**实体类不许"整类封印"** —— 唯一的类级护栏。
 *
 * <h2>为什么要有这个类（修639 的复发）</h2>
 * 修639 已经定过一次因：{@link PurgeSilence}（修330）在**整类字节**上做 contains，
 * 而任何 {@code LivingEntity} 子类都必然覆写 {@code setRemoved} / {@code setHealth}
 * ⇒ 判据实际等于「所有第三方生物类」⇒ 整类封印后 tick/渲染/同步全 no-op：
 * <ul>
 *   <li>生物放出来**看不见**；</li>
 *   <li>{@code /say @e} 搜不到（存活/移除判定恒为默认值），但 {@code /forge entity list} 走另一张表 ⇒ 还能搜到；</li>
 *   <li>剑的左/右键**打不死**（封印把 {@code hurt} / {@code die} 也变成 no-op，容器摘除也摘不掉）。</li>
 * </ul>
 *
 * <p>修639 的修法是**给修330 这一条路加一个判据**。本轮（修642）实测：**它复发得一模一样**，
 * 因为把类送进封印的入口有 **9 处**（修626-AM 指纹追封 / 修326 渲染类 / 修328 重建链 /
 * 修329 表哑火 / 修330 清实体 / 修349 动态调用点 / 修311 补丁器 / 冒名者 / 行为追封），
 * 修639 只补了其中 1 处。本局统计：
 * <pre>
 *   修626-AM 指纹追封   114 条 / 52 个实体类   ← 主凶，修639 完全没覆盖
 *   修626-P 前缀封印     36 条 / 13 个实体类
 *   修330  清实体链      21 条 / 10 个实体类
 * </pre>
 *
 * <p>这就是账本 L-11 的第二次复发：**同一道防护只写在一条路上 = 其余路径裸奔**。
 * 所以这次不再补路，而是把判据放到**所有路径的唯一汇合点**：
 * {@link AutoSeal#add}（自动判据的唯一出口）与 {@code BaneTransformer#matchesSealConfig}（封印总闸）。
 *
 * <h2>判据（结构性，不点名任何 mod）</h2>
 * 看类的**父类链**（常量池事实），不看类名、不看包名：
 * 父类落在 {@code net/minecraft/world/entity/} 下，或父类名含 {@code LivingEntity} /
 * {@code Monster} / {@code PathfinderMob} / {@code Entity} ⇒ 这是实体类本身 ⇒ **不许整类封印**。
 *
 * <h2>诚实边界</h2>
 * 这只挡"整类封印"。方法级封印（{@code decideMethod}）另有禁封名单，仍然生效；
 * 对手把清场逻辑写进实体类**内部**时，我们靠容器摘除 / 语义击杀处理，不靠封这个实体类本身。
 */
public final class EntityGuard {

    /**
     * 【修644 诊断】是否打印每一次护栏判定（含放行）。
     *
     * <p>为什么需要：本局（10-28 21:43 局）护栏日志 **0 条**，但实体照旧被封 15 个。
     * "没打日志"有两种可能：①`seal=false` 根本没走到护栏；②走到了但判成"非实体"放行。
     * 这两种的修法完全不同，而光看现有日志分不出来。开关默认开（只在**有封印意图时**才打，
     * 量很小），确认无问题后可关。
     */
    static boolean traceEnabled() {
        return TRACE;
    }

    private static final boolean TRACE = !"0".equals(System.getProperty("tb.entityGuardTrace", "1"));

    /** 已警告过的类（每个类只刷一条，防日志刷屏）。 */
    private static final java.util.Set<String> WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * 【修643】**已确认是实体基类**的类名（斜杠形式）。
     *
     * <p>为什么需要这个缓存（本轮实机 10-28 19:43 局定因）：
     * 运行时**取不到** mod 类的上层字节（`loader.getResourceAsStream` 对 mod jar 常返回 null，
     * 日志里 `[修633 保活] 运行期字节读不到` 已累计 40 条），于是判据退化成"只看直接父类名"。
     * 而真实继承链是：
     * <pre>
     *   BallEntity → Titangodentity → AnimatedEntity → net.minecraft.world.entity.PathfinderMob
     * </pre>
     * 直接父类 `Titangodentity` 的名字**不含** entity 形状词（它只是恰好以 Entity 结尾），
     * 于是子类全被判成"不是实体" ⇒ 护栏形同虚设 ⇒ 本局仍然封了 141 个实体类。
     *
     * <p>修法：**见过一次就记住**。父类先被加载时（`Titangodentity` 以 Entity 结尾 ⇒ 判为实体），
     * 把它的名字记进这个集合；子类再来看直接父类名时，先查这个集合 ⇒ 命中。
     * 这样即使拿不到上层字节，也能沿"已见过的父类"传递实体性。
     */
    private static final java.util.Set<String> ENTITY_BASES = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 【修654】按类缓存"是不是实体类本身"：本局实测 isEntityBytes ≈31µs/次，
     *  而 allowClassSeal 对**每个方法**都调一次（902 条判定 → 数万次）。
     *  实体的继承链不会在运行期改变，缓存安全；上限 4096，超出清空。 */
    private static final java.util.Map<String, Boolean> ENTITY_MEMO =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();
    private static final int ENTITY_MEMO_MAX = 4096;

    /** 缓存上限（防病态场景无限增长；超出就整体清空重来，宁可少拦不要吃内存）。 */
    private static final int ENTITY_BASES_MAX = 4096;

    private EntityGuard() {
    }

    /**
     * 这个类本身是不是实体/生物（看**父类链**，不只看直接父类）。
     *
     * <p>★为什么必须沿链走（本轮测试替身抓出来的真缺口）★：
     * 本局真正被封的实体，父类链是这样的 ——
     * <pre>
     *   BallEntity → Titangodentity → AnimatedEntity → net.minecraft.world.entity.PathfinderMob
     * </pre>
     * 直接父类 {@code net/mcreator/外部模组/Titangodentity} 里**一个 entity 形状词都没有**。
     * 只判直接父类的第一版判据，对本局这 141 个实体**一个都拦不住** ——
     * 而当时的"通过"只是因为我用 ASM 造的替身直接继承了 {@code LivingEntity}。
     * 这正是账本 L-13（替身必须复现事故）要防的事，这次是测试替身自己先暴露了判据的缺口。
     *
     * @param bytes 类字节；{@code null} 或解析失败 ⇒ **返回 false（不拦）**，不装懂。
     */
    static boolean isEntityBytes(byte[] bytes) {
        return isEntityBytes(bytes, null);
    }

    /**
     * @param loader 用于向上取父类字节；{@code null} 时只看直接父类的名字形状
     *               （够用：mcreator/共享渲染库 的中间基类名字里通常带 Entity/Animated/Mob，
     *                但**不能保证**，所以正式路径一定传 loader）。
     */
    static boolean isEntityBytes(byte[] bytes, ClassLoader loader) {
        try {
            if (bytes == null || bytes.length < 16) {
                return false;
            }
            String sup = superNameOf(bytes);
            // 逐层向上走（最多 16 层，防环形/病态继承）
            for (int depth = 0; depth < 16; depth++) {
                if (sup == null || sup.length() == 0) {
                    return false;
                }
                if (isEntitySuper(sup)) {
                    rememberEntityBase(sup);
                    return true;
                }
                // 【修643】先查"已见过的实体基类"缓存 —— 运行时取不到上层字节时，这是唯一能传递实体性的途径
                if (ENTITY_BASES.contains(sup)) {
                    return true;
                }
                // 名字不像实体 ⇒ 再往上取一层（能取到就继续，取不到就停）
                String next = loader == null ? null : superNameOfLoad(loader, sup);
                if (next == null) {
                    // 【P0-6】正式路径（有 loader）父链取不到 = UNKNOWN：按“实体”处理（拒绝整类封印）。
                    // 历史上 MobBase/AbstractBoss 这类中间基类名字不像实体 ⇒ 返回 false ⇒ 实体被整类封成隐形。
                    // 无 loader 的测试/旧调用保持名字形状判据（否则所有非实体类都会被误判成实体）。
                    if (loader == null) {
                        boolean looks = looksLikeEntityName(sup);
                        if (looks) {
                            rememberEntityBase(sup);
                        }
                        return looks;
                    }
                    // 框架/JDK 父类（Item/Block/Helper…）不是实体；只有“mod 自定义中间基类”才按 UNKNOWN 处理。
                    if (isFrameworkPackage(sup)) {
                        return false;
                    }
                    rememberEntityBase(sup);
                    return true;
                }
                sup = next;
            }
            return false;
        } catch (Throwable t) {
            // 解析异常按“不是实体”保持旧行为；父链 UNKNOWN 的分支已在上面显式处理。
            return false;
        }
    }

    /** 框架/JDK 父类：即使父链读不到，也不该被当成“未知实体基类”。 */
    private static boolean isFrameworkPackage(String slash) {
        if (slash == null) {
            return false;
        }
        return slash.startsWith("java/") || slash.startsWith("javax/") || slash.startsWith("jdk/")
                || slash.startsWith("sun/") || slash.startsWith("kotlin/")
                || slash.startsWith("org/slf4j/") || slash.startsWith("com/google/")
                || slash.startsWith("org/objectweb/") || slash.startsWith("net/minecraft/")
                || slash.startsWith("net/minecraftforge/") || slash.startsWith("com/mojang/")
                || slash.startsWith("cpw/") || slash.startsWith("org/spongepowered/");
    }

    /**
     * 这个方法名看起来是不是「对手注入进来的代码」。
     *
     * <p>判据：{@code handler$<hash>$…}（Mixin 生成），或含 {@code $} 的前缀点名形状
     * （{@code foreign$void} 这类反向点名学到的方法）。这些**不是实体自己的方法**，
     * 封它们不会让实体消失，反而是我们最主要的防线之一。
     */
    static boolean isInjectedMethodName(String method) {
        try {
            if (method == null) {
                return false;
            }
            if (method.startsWith("handler$")) {
                return true;      // Mixin 生成的回调
            }
            int dollar = method.indexOf('$');
            if (dollar > 0 && dollar < method.length() - 1) {
                String prefix = method.substring(0, dollar).toLowerCase(Locale.ROOT);
                return !prefix.equals("lambda") && !prefix.equals("accessor")
                        && !prefix.equals("invoker") && !prefix.startsWith("val$");
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修643】记住一个"已确认是实体基类"的类名（供它的子类查询）。 */
    private static void rememberEntityBase(String sup) {
        try {
            if (sup == null || sup.length() == 0) {
                return;
            }
            if (ENTITY_BASES.size() >= ENTITY_BASES_MAX) {
                ENTITY_BASES.clear();
            }
            ENTITY_BASES.add(sup);
        } catch (Throwable ignored) {
            /* 允许：缓存是纯优化，写不进去只影响"子类能不能命中"，不影响正确性 */
        }
    }

    /** 【修643】自检/测试用：清空缓存。 */
    static void resetEntityBaseCache() {
        ENTITY_BASES.clear();
        ENTITY_MEMO.clear();
        WARNED.clear();
    }

    /**
     * 中间基类的名字形状（取不到上层字节时的兜底判据）。
     *
     * <p>★必须大小写不敏感（修643 的真根因）★：实测 `外部实体类`
     * 的类名结尾是**小写** `entity`（`Titangodentity`，不是 `TitangodEntity`）。
     * 第一版写 `endsWith("Entity")`（大写 E、大小写敏感）⇒ 漏掉它 ⇒ 它的所有子类
     * （`BallEntity` / `WardentitanEntity` / `StarshockEntity` …）全部被判成"不是实体"
     * ⇒ 护栏形同虚设 ⇒ 本局仍然封了 141 个实体类。
     *
     * <p>这与账本 L-01 同源：**手写的名字常量/判据看起来对，实际差一个字母大小写就静默失效**。
     */
    static boolean looksLikeEntityName(String s) {
        try {
            if (s == null || s.length() == 0) {
                return false;
            }
            String simple = s.substring(s.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (simple.length() < 4) {
                return false;
            }
            // 以 entity 结尾（大小写不敏感）：Entity / entity / EntityBase / MobEntity / AnimatedEntity …
            if (simple.endsWith("entity") || simple.endsWith("entitybase")) {
                return true;
            }
            if (simple.startsWith("entity")) {
                return true;
            }
            // 常见中间层基类的形状词（同样大小写不敏感）
            return simple.contains("mobentity") || simple.contains("creatureentity")
                    || simple.contains("bossentity") || simple.contains("animatedentity")
                    || simple.endsWith("mob") || simple.contains("pathfindermob");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读一个类字节的直接父类名。 */
    private static String superNameOf(byte[] bytes) {
        try {
            final String[] sup = new String[1];
            new org.objectweb.asm.ClassReader(bytes).accept(
                    new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        @Override
                        public void visit(int version, int access, String name, String sig,
                                          String superName, String[] interfaces) {
                            sup[0] = superName;
                        }
                    }, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG
                            | org.objectweb.asm.ClassReader.SKIP_FRAMES);
            return sup[0];
        } catch (Throwable t) {
            return null;
        }
    }

    /** 从加载器取某个类的字节，再读它的父类名（取不到 ⇒ null）。 */
    private static String superNameOfLoad(ClassLoader loader, String slash) {
        try {
            java.io.InputStream in = loader.getResourceAsStream(slash + ".class");
            if (in == null) {
                return null;
            }
            try {
                byte[] b = readAll(in);
                return superNameOf(b);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(4096);
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** 父类名是否是"实体基类"形状。 */
    static boolean isEntitySuper(String superName) {
        try {
            if (superName == null || superName.length() == 0) {
                return false;
            }
            return superName.startsWith("net/minecraft/world/entity/")
                    || superName.startsWith("net/minecraft/entity/")
                    || superName.contains("LivingEntity")
                    || superName.contains("PathfinderMob")
                    || superName.contains("Monster")
                    // 直接继承 Entity 的（投射物/坐骑/自定义实体）：父类名以 Entity 结尾
                    || superName.endsWith("/Entity")
                    || superName.endsWith("EntityBase")
                    || superName.contains("MobEntity")
                    || superName.contains("CreatureEntity");
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * **类级护栏**：这个类能不能被"整类封印"。
     *
     * @return true = 可以封印；false = 它是实体类本身 ⇒ 拒绝整类封印
     */
    static boolean allowClassSeal(String classSlash, byte[] bytes) {
        return allowClassSeal(classSlash, bytes, null, false);
    }

    /** 带加载器、非显式点名。 */
    static boolean allowClassSeal(String classSlash, byte[] bytes, ClassLoader loader) {
        return allowClassSeal(classSlash, bytes, loader, false);
    }

    /**
     * 带加载器的版本：能沿父类链向上取字节（正式路径用这个）。
     *
     * @param explicitlyNamed 这个类是否是**用户/配置显式点名**要封印的（sealClasses 命中）。
     *        ★修650c 把语义收窄了★：点名对**非实体类**照旧放行；
     *        对**实体类本身**则**一律拒绝整类封印**（点名只作用于单个方法 / 注入方法）。
     *        原因：实体类被整类封印的后果（看不见 + /say @e 搜不到 + 剑打不死）
     *        **没有任何用户意图能成立** —— 用户不可能真的想要"这个生物消失"而不是"杀掉它"。
     *        历史教训（2026-10-29 17:30 局）：批准文件里积着 93 条用户早忘了的批准，
     *        它们把 642 个实体方法放行成「整类封印」，症状原样复发。
     */
    static boolean allowClassSeal(String classSlash, byte[] bytes, ClassLoader loader, boolean explicitlyNamed) {
        return allowClassSeal(classSlash, bytes, loader, explicitlyNamed, null);
    }

    /**
     * @param method 正在处理的方法名（{@code null} = 类级询问）。
     *        ★必须传★：对手注入进实体类的方法（{@code handler$xxx$…} / 前缀点名如 {@code foreign$…}）
     *        要**照封** —— 实体护栏拦的是「整类封掉实体」，不是「不许封注入进来的对手代码」。
     */
    static boolean allowClassSeal(String classSlash, byte[] bytes, ClassLoader loader, boolean explicitlyNamed,
                                  String method) {
        try {
            // 【修650c · 2026-10-29】**实体类不接受任何来源的「整类封印」**，包括用户点名。
            //   事故（17:30 局，用户第五次报同症状）：修650 把「界面批准」也算成用户意图，
            //   而 terminalbane-approved.txt 里积着 93 条历史残留（用户早不记得点过），
            //   于是 642 条「isEntity=true namedByUser=true ⇒ 放行」又把实体整类封了。
            //   ★根因不是"批准该不该算用户意图"，而是**实体类根本不该被整类封印**★：
            //     封掉一个实体类 = 它的 tick/渲染/同步/死亡链全 no-op ⇒
            //     看不见、/say @e 搜不到、剑打不死。这个后果**没有任何用户意图能成立**。
            //   所以点名在这里只作用于「单个方法」，不作用于「整类」：
            //     · 想封实体里的对手注入方法（handler$/foreign$）⇒ 下面那条仍放行；
            //     · 想封实体里的某个具体方法（如它自己写的清场逻辑）⇒ 也可放行（按方法点名，见下）。
            boolean entityClass650;
            Boolean memo = classSlash == null ? null : ENTITY_MEMO.get(classSlash);
            if (memo != null) {
                entityClass650 = memo.booleanValue();
            } else {
                entityClass650 = isEntityBytes(bytes, loader);
                // 【P0-6】只缓存阳性；阴性可能是“父链读不到”的 UNKNOWN，缓存后永不重试。
                if (entityClass650 && classSlash != null) {
                    if (ENTITY_MEMO.size() >= ENTITY_MEMO_MAX) {
                        ENTITY_MEMO.clear();
                    }
                    ENTITY_MEMO.put(classSlash, Boolean.TRUE);
                }
            }
            if (explicitlyNamed && !entityClass650) {
                return true;   // 用户点名 + 不是实体 ⇒ 尊重，不拦
            }
            // ★方法级判据优先：封的是「对手注入进这个类的方法」⇒ 必须照封★
            //   实体护栏治的是「把**实体类本身**整类封掉 ⇒ tick/渲染/同步全 no-op」，
            //   而不是「不许封注入进实体的对手代码」。把后者也拦掉等于把防线关掉：
            //   实测（本轮）它让 ④b 封印 opcode 5 条判红 —— 那些测的正是
            //   `LivingEntity#foreign$void()` 这类**注入方法**必须被改写成恒返回。
            if (method != null && !method.isEmpty() && isInjectedMethodName(method)) {
                return true;
            }
            if (!entityClass650) {
                return true;
            }
            String dot = classSlash == null ? "?" : classSlash.replace('/', '.');
            if (WARNED.add(dot)) {
                AgentLog.warn("[修642 实体类护栏] " + dot
                        + " 是实体/生物类本身 ⇒ **拒绝整类封印**（整类封了它就不存在了：看不见、/say @e 搜不到、"
                        + "剑也打不死）。改用容器摘除 / 语义击杀。"
                        + "【修639 只挡了修330 一条路，指纹追封等 8 条路仍在封 —— 这就是复发的原因】");
                ActionLedger.record("entityGuard", dot + "｜拒绝整类封印（实体类本身）");
            }
            return false;
        } catch (Throwable t) {
            // 【P0-6】判据出错时拒绝整类封印（true = 允许封印，绝不能 fail-open 到这里）。
            return false;
        }
    }

    /** 日志里累计拒绝了多少次（自检行用）。 */
    static int warnedCount() {
        return WARNED.size();
    }

    /** 供自检行展示。 */
    static String summary() {
        return "实体类护栏=拒绝" + WARNED.size() + "类";
    }
}
