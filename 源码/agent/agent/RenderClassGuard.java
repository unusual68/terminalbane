package com.terminalbane.agent;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【修654d · 2026-10-30】**共享渲染/模型类不许整类封印** —— 共享渲染库 生物隐形的根因。
 *
 * <h2>本局实证（运行取证/rz-20261030-1124/latest_game.log）</h2>
 * <pre>
 *   [修626-P 前缀封印] software.bernie.共享渲染库.renderer.共享渲染器 封 4 个 ⇒ [点名: actuallyRender, …]
 *   [修626-P 前缀封印] software.bernie.共享渲染库.renderer.layer.共享渲染层 封 1 个 ⇒ [点名: preRender]
 *   [修626-P 前缀封印] 外部实体渲染层 封 3 个 ⇒ [整类: render, …]
 * </pre>
 * 这些类不是实体本身（{@link EntityGuard} 的 isEntity=true 护栏拦不到它们），而是**渲染/模型层**：
 * 它们被多个内容 mod 共享（共享渲染库 是库；内容 mod 的 Layer/Model 继承它），整类封印后
 * {@code render}/{@code actuallyRender}/{@code preRender} 变成 no-op ⇒ **所有 共享渲染库 生物画不出来**。
 *
 * <h2>判据（至少覆盖，纯结构，不点名具体 mod）</h2>
 * <ol>
 *   <li>包名前缀 {@code software/bernie/共享渲染库/} —— 共享渲染库 **整库**；</li>
 *   <li>类名以 {@code Renderer/Render/Model/Layer} 结尾，或包名含
 *       {@code /renderer/ /model/ /layer/ /client/}；</li>
 *   <li>常量池里出现渲染/模型类型：{@code EntityRenderer}、{@code 共享渲染器}、
 *       {@code 共享渲染器}、{@code 共享渲染层}、{@code EntityModel}、{@code 共享模型}
 *       （另加 {@code RenderType}/{@code PoseStack}/{@code MultiBufferSource}/Render*Event，
 *       用于覆盖只引用渲染类型、名字却不含渲染词的内容 mod 类，例如本局的
 *       {@code StarlightningChain}）。</li>
 * </ol>
 *
 * <h2>边界：不是“所有 client 类都不许动”</h2>
 * 对手把渲染 hook **注入进渲染代码**时（Mixin 生成的 {@code handler$…}、反向点名学到的
 * {@code foreign$…}），封这些注入方法正是我们的正当防线。所以本类只拒绝**类自己的方法**：
 * <ul>
 *   <li>类级（{@link InterventionPolicy#decide}）：共享渲染/模型类 ⇒ {@code DO_NOT_TOUCH}；</li>
 *   <li>方法级（{@link BytecodeEditor}）：类里若存在注入方法，允许封**注入方法**本身，
 *       其余方法一律拒绝（与 {@link EntityGuard#allowClassSeal} 同款结构）。</li>
 * </ul>
 *
 * <h2>逃生开关（默认关）</h2>
 * {@link AgentConfig#sharedRenderClassSeal} 默认 {@code false}。设为 {@code true} 会**关掉本护栏**，
 * 让 共享渲染库 等共享渲染/模型类重新可被整类封印 —— **开了会让所有 共享渲染库 生物隐形**，
 * 只在明确要牺牲可见性换取封印时才打开。
 *
 * <h2>纪律</h2>
 * 本类只做**常量池/类名字符串**判定，**不反射、不 Class.forName、不加载任何游戏类**
 * （2026-10-30 启动崩溃的教训：启动期猜 loader/反射游戏类会炸事件类）。判据本身失败 ⇒ 返回
 * “不是共享渲染类”（不装懂、不误拦）。
 */
public final class RenderClassGuard {

    private RenderClassGuard() {
    }

    /** 命中并拒绝的类（自检去重；达到上限后继续计数，但不再保存无界类名）。 */
    private static final Set<String> REFUSED = ConcurrentHashMap.newKeySet();
    static final int REFUSED_MAX = 512;
    static final int REFUSED_SAMPLE_MAX = 5;
    private static final java.util.List<String> REFUSED_SAMPLES = new java.util.concurrent.CopyOnWriteArrayList<String>();
    private static final java.util.concurrent.atomic.AtomicLong REFUSED_TOTAL = new java.util.concurrent.atomic.AtomicLong();
    private static boolean REFUSED_OVERFLOW;

    /** 渲染/模型类的**常量池证据**。前 6 个是需求指定的最低覆盖，后 7 个补内容 mod 的渲染类型引用。 */
    private static final String[] RENDER_BYTES = {
            "net/minecraft/client/renderer/entity/EntityRenderer",
            "net/minecraft/client/model/EntityModel",
            "net/minecraft/client/model/geom/ModelPart",
            // 只引用渲染管线类型、类名却不像渲染的类
            "net/minecraft/client/renderer/RenderType",
            "net/minecraft/client/renderer/RenderStateShard",
            "com/mojang/blaze3d/vertex/PoseStack",
            "net/minecraft/client/renderer/MultiBufferSource",
            "RenderLevelStageEvent",
            "RenderGuiOverlayEvent",
            "RenderLivingEvent",
    };

    /** 护栏是否生效（{@code sharedRenderClassSeal=true} = 显式逃生，默认 false = 生效）。 */
    static boolean enabled(AgentConfig cfg) {
        return cfg == null || !cfg.sharedRenderClassSeal;
    }

    /**
     * 包名/类名判据（**不需要字节**；供 {@link InterventionPolicy#decide} 在类加载早期使用）。
     *
     * <p>★自身/JDK 域必须排除★：`com/terminalbane/client/...` 会被 `/client/` 命中，
     * 但那些类走“铁壁”还原（jar 干净字节覆盖上游污染），提前 return null 会让上游污染留下。
     */
    static boolean isSharedRenderClass(String classSlash) {
        try {
            if (classSlash == null || classSlash.length() < 3) {
                return false;
            }
            String s = classSlash.replace('.', '/');
            String lower = s.toLowerCase(Locale.ROOT);
            if (isSelfOrJdk(lower)) {
                return false;
            }
            int slash = s.lastIndexOf('/');
            String simple = slash < 0 ? s : s.substring(slash + 1);
            if (endsWithWord(simple, "Renderer") || endsWithWord(simple, "Render")
                    || endsWithWord(simple, "Model") || endsWithWord(simple, "Layer")) {
                return true;
            }
            return lower.contains("/renderer/") || lower.contains("/model/")
                    || lower.contains("/layer/") || lower.contains("/client/");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 名字/包名 + 字节证据（常量池里的渲染/模型类型）。 */
    static boolean isSharedRenderClass(String classSlash, byte[] bytes) {
        try {
            if (isSharedRenderClass(classSlash)) {
                return true;
            }
            if (bytes == null || bytes.length < 16) {
                return false;
            }
            for (int i = 0; i < RENDER_BYTES.length; i++) {
                if (Integrity.containsAscii(bytes, RENDER_BYTES[i])) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 类里是否有**注入进渲染代码**的方法（{@code handler$…} / {@code foreign$…} 等）。
     *
     * <p>只解析方法名（ASM SKIP_CODE），不加载类、不执行任何代码。
     * 供回归/诊断使用；生产改写路径由 {@link BytecodeEditor} 在**逐方法**封印前用方法名裁决
     * （这样不会因为类里恰好有一个 handler 就放行整类）。
     */
    static boolean hasInjectedMethod(byte[] bytes) {
        try {
            if (bytes == null || bytes.length < 16) {
                return false;
            }
            final boolean[] found = new boolean[]{false};
            new org.objectweb.asm.ClassReader(bytes).accept(
                    new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        @Override
                        public org.objectweb.asm.MethodVisitor visitMethod(int access, String name,
                                String desc, String sig, String[] ex) {
                            if (EntityGuard.isInjectedMethodName(name)) {
                                found[0] = true;
                            }
                            return null;
                        }
                    }, org.objectweb.asm.ClassReader.SKIP_CODE | org.objectweb.asm.ClassReader.SKIP_DEBUG
                            | org.objectweb.asm.ClassReader.SKIP_FRAMES);
            return found[0];
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 方法级裁决（与 {@link EntityGuard#allowClassSeal} 同款结构）：
     * 共享渲染/模型类里，**只允许封注入方法**；类自己的方法一律拒绝。
     *
     * @param method 正在处理的方法名（{@code null} = 类级询问，没有“注入方法”例外）
     * @return true = 允许封印；false = 拒绝
     */
    static boolean allowClassSeal(AgentConfig cfg, String classSlash, byte[] bytes, String method) {
        return allowClassSeal(cfg, classSlash, method, isSharedRenderClass(classSlash, bytes));
    }

    /**
     * 已算好“是不是共享渲染类”的版本（{@link BytecodeEditor} 每类只扫描一次常量池）。
     */
    static boolean allowClassSeal(AgentConfig cfg, String classSlash, String method, boolean sharedRenderClass) {
        try {
            if (!enabled(cfg)) {
                return true;   // 显式逃生：恢复旧行为（会让 共享渲染库 生物隐形）
            }
            // 【20261224 · 回响物语加强】加载期被 CftShield 点名的第三方 CFT 不是渲染器；
            //   它的常量池里充满 HUD/渲染目标名（那正是它的 guard 规则），会被本护栏误判成共享渲染类
            //   ⇒ 拒绝封印 transform，CFT 盾被架空。对这类已点名的 CFT 放行。
            if (CftShield.isShielded(classSlash)) {
                return true;
            }
            if (!sharedRenderClass) {
                return true;
            }
            if (method != null && method.length() > 0 && EntityGuard.isInjectedMethodName(method)) {
                return true;   // ★例外：对手注入进渲染代码的 handler$/foreign$ 仍可封★
            }
            noteRefused(classSlash, method);
            return false;
        } catch (Throwable t) {
            // 【P0-7】判据出错时保守拒绝封印（true = 允许封印，不能 fail-open）。
            return false;
        }
    }

    /** 计数所有被拒类；启动日志只留五个例子，限制集合不超过 REFUSED_MAX。 */
    static void noteRefused(String classSlash, String method) {
        try {
            String dot = classSlash == null ? "?" : classSlash.replace('/', '.');
            synchronized (REFUSED) {
                if (REFUSED.contains(dot)) return;
                if (REFUSED.size() >= REFUSED_MAX) {
                    REFUSED_OVERFLOW = true;
                    return;
                }
                REFUSED_TOTAL.incrementAndGet();
                REFUSED.add(dot);
                if (REFUSED_SAMPLES.size() < REFUSED_SAMPLE_MAX) {
                    String at = (method == null || method.length() == 0) ? "" : ("#" + method);
                    String sample = dot + at;
                    synchronized (REFUSED_SAMPLES) {
                        if (REFUSED_SAMPLES.size() < REFUSED_SAMPLE_MAX) {
                            REFUSED_SAMPLES.add(sample);
                            AgentLog.warn("[修654d 渲染类护栏] 样例 " + sample
                                    + " ⇒ 拒绝整类封印（共享渲染/模型类）；注入 handler 仍可按方法级规则处理");
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：观测失败不能影响字节改写结论 */
        }
    }

    /** 已拒绝类数（供既有自检行使用）。 */
    static int refusedCount() { return REFUSED.size(); }

    static String summary() {
        synchronized (REFUSED) {
            return "渲染类护栏=拒绝至少" + REFUSED_TOTAL.get() + "次/去重" + REFUSED.size()
                    + "类/样例" + REFUSED_SAMPLES.size()
                    + (REFUSED_OVERFLOW ? "/集合已封顶" : "");
        }
    }

    static void reset() {
        synchronized (REFUSED) {
            REFUSED.clear();
            REFUSED_SAMPLES.clear();
            REFUSED_TOTAL.set(0L);
            REFUSED_OVERFLOW = false;
        }
    }

    /** 自身/JDK/ASM 域不参与本护栏（铁壁/永不触碰自己会处理）。 */
    private static boolean isSelfOrJdk(String lowerSlash) {
        return OursNamespace.isOursName(lowerSlash)
                || lowerSlash.startsWith("java/")
                || lowerSlash.startsWith("javax/")
                || lowerSlash.startsWith("jdk/")
                || lowerSlash.startsWith("sun/")
                || lowerSlash.startsWith("com/sun/")
                || lowerSlash.startsWith("org/objectweb/asm/")
                || (OursNamespace.isOursName(lowerSlash) && lowerSlash.startsWith("com/terminalbane/shaded/asm/"));
    }

    /**
     * 原版/Forge 渲染宿主**不在 decide 层整类冻结**。
     *
     * <p>原因：{@code LevelRenderer}/{@code GameRenderer}/{@code EntityRenderDispatcher} 等是对手
     * 渲染 hook 的**宿主**，封它们的 {@code handler$foreign$…} 正是修579/修302 的防线；
     * decide 层一刀切会让“对手渲染 hook”整条链失效。它们仍会由 BytecodeEditor 的方法级护栏
     * 拒绝封印自己的 render 方法（只放行注入方法），所以渲染本身不会被 no-op。
     */
    static boolean isVanillaOrFramework(String classSlash) {
        try {
            if (classSlash == null) {
                return false;
            }
            String s = classSlash.replace('.', '/');
            return s.startsWith("net/minecraft/") || s.startsWith("net/minecraftforge/")
                    || s.startsWith("cpw/") || s.startsWith("org/spongepowered/")
                    || s.startsWith("com/mojang/") || s.startsWith("org/lwjgl/");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 类名后缀：正常 CamelCase 精确匹配；全小写类名（mcreator/混淆风格）再按小写认一次。 */
    private static boolean endsWithWord(String simple, String word) {
        try {
            if (simple == null || word == null || simple.length() < word.length()) {
                return false;
            }
            if (simple.endsWith(word)) {
                return true;
            }
            String lower = simple.toLowerCase(Locale.ROOT);
            return lower.equals(simple) && lower.endsWith(word.toLowerCase(Locale.ROOT));
        } catch (Throwable t) {
            return false;
        }
    }
}
