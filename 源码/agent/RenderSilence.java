package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * 【修302 · 深挖「渲染回调画假模型」】把对手的**渲染事件回调**从「只审计」升级为**可拦**。
 *
 * <p>定因（CFR 反编译实锤）：omnimobs 的 {@code MetaBeamRender} 是
 * {@code @SubscribeEvent public static void render(RenderLevelStageEvent)}，在
 * {@code Stage.AFTER_ENTITIES} 画光束/假模型 —— **不走实体系统** ⇒ 登记闸门 / 幽灵清除 / 类型连坐**全部够不着**。
 * 更关键：它的门控是 {@code !CoreModMain.SUCCESSFUL_OPERATIONS.containsKey("metapotent_flashfur")}
 * —— 即「对手自己 agent 没成功时才走事件兜底」（游戏内提示 “using events as a fallback”）。
 * ⇒ 我们封掉它的 agent 面，**反而**切到它的兜底渲染路径（这就是「猫模型有时打不掉」的另一半）。
 *
 * <p>刀法：**方法级哑火**（复用现成管线：{@code cfg.sealTargets} 的「类#方法」精确封印 ＋
 * {@link TBAgent#retrofitClassesByNames}），判据全部客观、**不点名任何对手**：
 * <ul>
 *   <li>来源：{@link ClassOrigin} 第三方（/mods 或可写目录），排除我方 / 框架 / bootstrap；</li>
 *   <li>形状①：方法的**参数类型名含 {@code Render}**（即 Render*Event 回调）；</li>
 *   <li>形状②（默认开）：类名或参数类型名含渲染形状词
 *       （render/beam/shockwave/vfx/particle/trail/aura/lightning/explosion/camera/shader/glow…）
 *       ⇒ 只掐「画东西」的回调，不碰对手的逻辑回调；{@code renderSilenceAll=true} 可放开这层。</li>
 * </ul>
 *
 * <p>安全护栏：命中数超阈值 ⇒ 只记账不改写。开关：{@code renderSilence=false} 整项关闭。
 * <p>诚实边界：①对**实例**监听器（非静态）哑火方法体同样有效（事件仍会进方法，但方法立刻返回）；
 * ②对手若把渲染改为 coremod 注入原版 LevelRenderer（本 jar 里确有 {@code RenderLevelMethodVisitor}），
 * 另有「反注入·字节码还原」面兜（修12/273 线）。
 */
public final class RenderSilence {

    /** 渲染形状词（默认档用的收窄判据）。 */
    static final String[] SHAPE_WORDS = {
            "render", "beam", "shockwave", "vfx", "particle", "trail", "aura", "lightning", "explosion",
            "camera", "shader", "glow", "flash", "slash", "wave"
    };

    /** 【修326】类加载即判（instant）：对**正在加载的第三方类**跑同一套渲染形状判据，
     * 命中 ⇒ 返回原因（调用方把它加入 {@code sealClasses} ⇒ **本次 transform 即生效**）。
     * <p>为什么必须加这条：{@link #run(AgentConfig)} 只在**启动时**扫“已加载类”，
     * 而对手的渲染回调类往往**世界期才加载** ⇒ 实机日志一直是
     * `[修302 渲染回调哑火] 已加载类里未命中第三方渲染回调（0 个）`（那条链等于没工作）。
     */
    public static String instantReason(String className, byte[] bytes) {
        try {
            if (className == null || className.length() == 0) {
                return null;
            }
            if (className.startsWith("com/terminalbane/") || className.startsWith("net/minecraft/")
                    || className.startsWith("net/minecraftforge/") || className.startsWith("org/spongepowered/")
                    || className.startsWith("org/objectweb/") || className.startsWith("cpw/")
                    || className.startsWith("java/") || className.startsWith("com/mojang/")) {
                return null;
            }
            // 【修369】★判据收窄（本车定因的**崩因本体**）★
            // 原来这里把**整条斜杠类名（含包名）**丢进 contains 判形状词 ⇒
            //   对手包名 `flashfur/…` 自带形状词 `flash` ⇒ 它**每一个类**都命中（init/Config/物品类一律中招）
            //   ⇒ 整类封印（非构造方法恒返回默认值）⇒ `ItemInit` 里注册用的方法返回 null
            //   ⇒ 注册进注册表的是 null ⇒ `Can't add null-object to the registry` ⇒ 启动崩（本车实机铁证）。
            // 收窄三条：①形状词**只看简单类名**（不碰包名）；②必须有**渲染上下文常量池证据**；
            //   ③「注册 / 初始化 / 配置 / 胶水」形状的类**不整类封印**（封了会把注册动作一起封掉）。
            String simple = simpleName(className);
            String lower = simple.toLowerCase(java.util.Locale.ROOT);
            if (!containsShapeWord(lower)) {
                return null; // 简单类名不含渲染形状词 ⇒ 放过（默认档收窄）
            }
            if (registrationGlue(lower)) {
                return null; // 【修369】注册/初始化/配置/胶水类：绝不整类封印（封了 = 注册 null = 启动崩）
            }
            if (bytes == null || bytes.length == 0) {
                return null; // 【修369】没有字节证据 ⇒ 不封（原来返回「渲染形状类名」⇒ 纯名字层整类封印，误伤最大）
            }
            String text = new String(bytes, "ISO-8859-1");
            if (text.contains("RenderLevelStageEvent") || text.contains("RenderGuiOverlayEvent")
                    || text.contains("RenderGuiEvent") || text.contains("RenderLivingEvent")
                    || text.contains("RenderTooltipEvent") || text.contains("RenderType")
                    || text.contains("PoseStack") || text.contains("MultiBufferSource")
                    || text.contains("EntityRenderer")) {
                return "渲染回调形状（简单类名含渲染词＋常量池含渲染类型）";
            }
            return null; // 【修369】名字层不再整类封印（这类"像渲染"的类改由启动扫描/世界就绪重扫按**方法级**处理）
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【修326】类名是否含渲染形状词。 */
    private static boolean containsShapeWord(String lower) {
        try {
            for (int i = 0; i < SHAPE_WORDS.length; i++) {
                String w = SHAPE_WORDS[i];
                if (w != null && w.length() > 0 && lower.contains(w)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【修369】简单类名（斜杠名最后一段）——形状词判定**只看它**，不看包名。 */
    static String simpleName(String slashName) {
        try {
            int i = slashName.lastIndexOf('/');
            return i < 0 ? slashName : slashName.substring(i + 1);
        } catch (Throwable ignored) {
            return slashName == null ? "" : slashName;
        }
    }

    /**
     * 【修636 · 2026-10-28】简单类名，但**对 lambda / 隐藏类回退到宿主名**。
     *
     * <p>定因（10-28 11:12 局，237 命中）：{@link #simpleName} 对合成 lambda 类返回的是
     * {@code 0x00000008012121c8} —— 因为 JVM 给它们起的名字形如
     * <pre>
     *   committee/nova/mods/avaritia/init/registry/ModEntities$$Lambda$7488/0x00000008011ab050
     * </pre>
     * 最后一段是**地址哈希**，不是类名。后果是连锁的：
     * <ol>
     *   <li>{@link #registrationGlue} 在 {@code 0x…} 上永远为假 ⇒ 「注册/初始化类绝不封印」
     *       这道护栏对**所有 lambda 完全失效**；</li>
     *   <li>而真正的宿主 {@code ModEntities} 明明在 {@code init/registry} 里。</li>
     * </ol>
     * 实机代价：136 条命中是 {@code EntityRendererProvider.create}（SRG {@code m_174009_}）
     * 的注册 lambda —— 封掉它们等于**实体渲染器注册不上**，怪直接被画成隐形。
     *
     * <p>做法：名字里含 {@code $$Lambda$} / {@code $/0x} 时，取 {@code $$} 之前的**宿主简单名**。
     * 这是结构性判据（JVM 的隐藏类命名规则），不点名任何 mod。
     */
    static String simpleNameForJudgement(String slashName) {
        String sn = simpleName(slashName);
        try {
            if (sn.indexOf("0x") == 0) {
                // 形如 <宿主>$$Lambda$NNN/0xADDR ⇒ 回到 $$Lambda$ 之前的宿主名
                int lam = slashName.indexOf("$$Lambda$");
                if (lam > 0) {
                    return simpleName(slashName.substring(0, lam));
                }
            }
        } catch (Throwable ignored) {
            /* 允许：解析失败就用原简单名（与改名前行为一致，不额外放宽） */
        }
        return sn;
    }

    /** 【修369】「注册 / 初始化 / 配置 / 胶水」形状词：这些类一旦整类封印，会把**注册动作**一起封掉
     *  ⇒ 注册进注册表的是 null ⇒ `Can't add null-object to the registry` ⇒ 启动崩（本车实机铁证）。 */
    static final String[] GLUE_WORDS = {
            "init", "config", "regist", "setup", "loader", "factory", "provider", "renderers"
    };

    /**
     * 【修636】**包路径**里是否含注册/初始化形状的**路径段**（{@code /init/}、{@code /registry/}、
     * {@code /init}、{@code /registry}）。
     *
     * <p>为什么必须单独看路径：实机 136 条注册 lambda 的**类简单名**是
     * {@code ModEntities} / {@code ModTileEntities} / {@code SSModEntityRenderers} ——
     * 名字里一个 init/registry 都没有，但它们的**包**正是
     * {@code committee/nova/mods/avaritia/init/registry/}。
     * 只看简单名 ⇒ 这道护栏对这些类完全失效（它们正是"注册渲染器"的那批）。
     *
     * <p>判据用**路径段**而不是子串：避免 {@code myinitpack} 这类误伤，
     * 也避免 {@code initialize()} 这种方法名混进来。
     */
    static boolean registrationGluePath(String lowerSlash) {
        try {
            if (lowerSlash == null) {
                return false;
            }
            return lowerSlash.contains("/init/") || lowerSlash.contains("/registry/")
                    || lowerSlash.endsWith("/init") || lowerSlash.endsWith("/registry")
                    || lowerSlash.startsWith("init/") || lowerSlash.startsWith("registry/");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 【修369】简单类名是否是「注册 / 初始化 / 配置 / 胶水」形状。 */
    static boolean registrationGlue(String lowerSimple) {
        try {
            for (int i = 0; i < GLUE_WORDS.length; i++) {
                String w = GLUE_WORDS[i];
                if (w != null && w.length() > 0 && lowerSimple.contains(w)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private RenderSilence() {
    }

    /** 启动时调用一次（必须在 INST 赋值 + transformer 注册之后）。 */
    public static void run(AgentConfig cfg) {
        try {
            Instrumentation inst = TBAgent.instRef();
            if (inst == null) {
                return;
            }
            if (!cfg.renderSilence) {
                AgentLog.info("[修302 渲染回调哑火] 开关关闭（renderSilence=false）—— 本轮不动任何类");
                return;
            }
            Class<?>[] all = inst.getAllLoadedClasses();
            List<String> hits = new ArrayList<String>();       // 类斜杠名#方法名
            List<String> classNames = new ArrayList<String>();
            java.util.LinkedHashMap<String, String> why = new java.util.LinkedHashMap<String, String>();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive() || c.isInterface() || c.isEnum() || c.isAnnotation()) {
                    continue;
                }
                if (c.getClassLoader() == null) {
                    continue; // bootstrap：原版 / JDK，绝不动
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本加载器名不含 terminalbane，这条拦不住它
                    continue;
                }
                // 【CR87d】后台线程**不要**对 AppClassLoader 下的第三方类做 getDeclaredMethods()：
                //   反射枚举会解析方法签名并**加载**签名里的类型（javassist CtMethod/CtBehavior…），
                //   而 Forge 的 EventSubclassTransformer 按 AppClassLoader 解析同 jar 父类失败
                //   ⇒ 20:39 局那 14 条 Could not find parent 就是这条扫描触发的首载。
                if (LoadedIndex.isAppLoaderThirdParty(c)) {
                    continue;
                }
                String name = c.getName();
                if (name.contains("terminalbane")) {
                    continue; // 我方（mod / agent / 桥）绝不动
                }
                if (!isThirdParty(c)) {
                    continue; // 铁律：来源判定，不写名单
                }
                Method[] ms;
                try {
                    ms = c.getDeclaredMethods();
                } catch (Throwable t) {
                    continue;
                }
                for (int j = 0; j < ms.length; j++) {
                    Method m = ms[j];
                    if (m == null || m.isBridge() || m.isSynthetic()) {
                        continue;
                    }
                    String reason = renderCallbackReason(c, m, cfg);
                    if (reason == null) {
                        continue;
                    }
                    String slash = name.replace('.', '/');
                    String key = slash + "#" + m.getName();
                    if (!hits.contains(key)) {
                        hits.add(key);
                        why.put(key, reason);
                    }
                    if (!classNames.contains(slash)) {
                        classNames.add(slash);
                    }
                }
            }

            if (hits.isEmpty()) {
                AgentLog.infoOnce("noHit302", "[修302 渲染回调哑火] 已加载类里未命中第三方渲染回调（0 个）");
                return;
            }
            if (hits.size() > cfg.renderSilenceMax) {
                AgentLog.warn("[修302 渲染回调哑火] 命中 " + hits.size() + " 个 > 阈值 " + cfg.renderSilenceMax
                        + " ⇒ 判据可能过宽，本轮**只记账不改写**：" + hits);
                return;
            }
            for (int i = 0; i < hits.size(); i++) {
                if (!cfg.sealTargets.contains(hits.get(i))) {
                    cfg.sealTargets.add(hits.get(i));
                }
            }
            int ok = 0;
            for (int from = 0; from < classNames.size(); from += 16) {
                List<String> batch = classNames.subList(from, Math.min(from + 16, classNames.size()));
                ok += TBAgent.retrofitClassesByNames(batch);
            }
            AgentLog.info("[修302 渲染回调哑火] 命中 " + hits.size() + " 个第三方渲染回调方法 → 已哑火 " + ok
                    + " 个（判据 = 第三方来源 × Render*Event 形参 × 渲染形状词，**不点名任何对手**）");
            for (java.util.Map.Entry<String, String> e : why.entrySet()) {
                AgentLog.info(" · " + e.getKey() + " → 恒返回默认值（" + e.getValue() + "）");
            }
        } catch (Throwable t) {
            ErrWatch.report("renderSilence", t);
        }
    }

    /** 命中则返回「理由」字符串，否则 null。 */
    static String renderCallbackReason(Class<?> c, Method m, AgentConfig cfg) {
        try {
            Class<?>[] ps = m.getParameterTypes();
            // 【修303 · 判据②：**渲染钩子**】第三方类里形参含 PoseStack / Camera 的方法 —— 典型是
            // 对手 coremod 往原版渲染链插的绘制入口（CFR 实锤：CoreModHooks.renderAfterEntities(PoseStack, Camera)
            // 内部就是 renderMetapotentFlashfurs + MetaBeamRender.render ⇒ 「每帧画猫本体」）。
            // 只认「渲染上下文形参」⇒ 它的 tickServer()/逻辑方法没有 PoseStack，不会误伤。
            boolean poseOrCam = false;
            for (int i = 0; ps != null && i < ps.length; i++) {
                if (ps[i] != null) {
                    String pn = ps[i].getName();
                    if (pn.contains("PoseStack") || pn.contains("Camera")) {
                        poseOrCam = true;
                        break;
                    }
                }
            }
            if (poseOrCam) {
                // 【CR88o · 2026-10-27】★收紧判据★
                //   实机铁证（18:49 latest_game.log）：
                //     [修302 渲染回调哑火] 命中 411 个 > 阈值 48 ⇒ 判据可能过宽，本轮**只记账不改写**
                //   411 个里绝大多数是**正常的渲染器/模型**：
                //     committee/nova/mods/avaritia/client/model/entity/InfinityArmorModel#render
                //     committee/nova/mods/avaritia/client/render/entity/InfinityElytraLayer#render
                //     committee/nova/mods/avaritia/client/model/loader/CosmicBakeModel#renderItem
                //   原因：这一段只要「形参含 PoseStack/Camera」且「类名含 coremod/hook 或方法名含 render」
                //   就命中 —— 而任何 EntityRenderer / BakedModel 的 render 方法**天然**带 PoseStack。
                //   ⇒ 判据实际是「所有第三方渲染器」，超阈值后整条防线放弃，等于没开。
                //
                //   收紧：必须**同时**满足下面两条才算「渲染钩子」——
                //     ① 类名含 coremod/hook（真正往原版渲染链插桩的那类），**或**
                //        方法名以 render 开头且类名含 hook/after/before/override 这类注入形状词；
                //     ② 类**不是**注册型渲染器（EntityRenderer/ModelRenderer/BakedModel 的子类一律放过）——
                //        这些是正常的模型绘制，哑火它们等于把正常画面砍掉。
                if (!isRegisteredRendererShape(c)) {
                    String cn0 = c.getName().toLowerCase(java.util.Locale.ROOT);
                    String mn0 = m.getName().toLowerCase(java.util.Locale.ROOT);
                    boolean hookish = cn0.contains("coremod") || cn0.contains("hook")
                            || cn0.contains("afterentities") || cn0.contains("renderhook");
                    if (hookish) {
                        return "渲染钩子（形参含 PoseStack/Camera × 类名含 coremod/hook）";
                    }
                }
            }
            boolean renderParam = false;
            for (int i = 0; ps != null && i < ps.length; i++) {
                if (ps[i] != null && ps[i].getName().contains("Render")) {
                    renderParam = true;
                    break;
                }
            }
            if (!renderParam) {
                return null; // 只掐「带 Render*Event 形参」的回调（订阅其它事件的逻辑回调不动）
            }
            // 【修369】「注册 / 初始化 / 配置 / 胶水」形状的第三方类 ⇒ **整类跳过（方法级也不碰）**：
            //   封掉「注册渲染器 / 注册粒子 / commonSetup」这类方法 ⇒ 注册进去的是 null ⇒ 启动崩（本车实机铁证）。
            // 【修636】两处都要修：
            //   ① lambda 合成类的简单名是 0x 哈希 ⇒ 用 simpleNameForJudgement 还原宿主；
            //   ② 光看**简单名**不够：实机 136 条注册 lambda 的宿主叫 ModEntities / ModTileEntities /
            //      SSModEntityRenderers —— 名字里没有 init/registry，但**包路径**里有
            //      （committee/nova/mods/avaritia/init/registry/…）⇒ 必须连包路径一起看。
            //      这正是「注册/初始化类绝不封印」那道护栏原本要保护的东西。
            String full636 = c.getName().replace('.', '/').toLowerCase(java.util.Locale.ROOT);
            if (registrationGlue(simpleNameForJudgement(full636))
                    || registrationGluePath(full636)) {
                return null;
            }
            // 【修636】正常渲染实现（Renderer/Layer/Model 的标准入口、形参无 *Event）⇒ 不哑火。
            //   这一条治的是「237 命中里 ~100 条是正常渲染器」——判据宽到超阈值后整条防线放弃，
            //   等于既没保护画面、也没拦住对手。
            if (isNormalRenderImplementation(c, m)) {
                return null;
            }
            boolean sub = false;
            try {
                java.lang.annotation.Annotation[] as = m.getAnnotations();
                for (int i = 0; as != null && i < as.length; i++) {
                    if (as[i] != null && as[i].annotationType().getName().contains("SubscribeEvent")) {
                        sub = true;
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!cfg.renderSilenceAll) {
                // 【修369】形状词只看**简单类名**：包名常自带渲染词（对手包名 flashfur 含 flash ⇒ 整包中招）
                String cn = simpleNameForJudgement(c.getName().replace('.', '/')).toLowerCase(java.util.Locale.ROOT);
                StringBuilder sig = new StringBuilder();
                for (int i = 0; ps != null && i < ps.length; i++) {
                    if (ps[i] != null) {
                        sig.append(ps[i].getName().toLowerCase(java.util.Locale.ROOT)).append(',');
                    }
                }
                boolean shape = TableSilence.containsAny(cn, SHAPE_WORDS)
                        || TableSilence.containsAny(sig.toString(), SHAPE_WORDS);
                if (!shape) {
                    return null;
                }
            }
            return (sub ? "SubscribeEvent × " : "") + "Render*Event 回调";
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 【CR88o · 2026-10-27】是不是**正常的注册型渲染器**（EntityRenderer / BakedModel / ModelPart 等）。
     *
     * <p>为什么要这一条：修302 的「渲染钩子」判据（形参含 PoseStack/Camera）会命中**所有**渲染器，
     * 因为任何绘制方法天然带 PoseStack。实机 411 个命中里绝大多数是 avaritia 的
     * {@code InfinityArmorModel#render} / {@code CosmicBakeModel#renderItem} 这类正常模型 ——
     * 哑火它们等于把正常画面砍掉，而超阈值后整条防线又直接放弃 ⇒ 两头都错。
     *
     * <p>做法：沿父类链看**祖先类名**是否落在已知的渲染基类形状里。
     * 只看名字不看 Class 对象 ⇒ 不会因为某个渲染基类没加载就 NPE（本方法在后台扫描线程跑）。
     */
    static boolean isRegisteredRendererShape(Class<?> c) {
        try {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                String n = k.getName();
                if (n.contains("EntityRenderer")
                        || n.contains("TileEntityRenderer")
                        || n.contains("BlockEntityRenderer")
                        || n.contains("BakedModel")
                        || n.contains("ModelPart")
                        || n.contains("RenderLayer")
                        || n.contains("EntityModel")
                        || n.contains("ModelRenderer")
                        || n.contains("LayerRenderer")
                        || n.contains("ItemRenderer")) {
                    return true;
                }
            }
            // 直接实现 BakedModel / EntityModel 接口的（父类链里可能只有 Object）
            for (Class<?> itf : allInterfaces(c)) {
                String n = itf.getName();
                if (n.contains("BakedModel") || n.contains("EntityModel") || n.contains("ItemRenderer")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：判据失败时按「不是注册渲染器」处理 ⇒ 落到旧行为，不会误放过 */
        }
        return false;
    }

    /**
     * 【修636 · 2026-10-28】按**方法形状**认「这是正常的渲染器实现，不是对手的渲染回调」。
     *
     * <p>为什么 {@link #isRegisteredRendererShape} 不够：它只沿**父类链**看名字，
     * 对下面三类完全无效（10-28 11:12 局 237 命中里约 100 条属于它们）：
     * <ul>
     *   <li>{@code EntityRendererProvider.create} 的注册 lambda（父类是 Object，名字是 0x 哈希）；</li>
     *   <li>{@code RenderLayer.render}（不是 EntityRenderer 子类，是 {@code RenderLayer} 抽象基类的实现）；</li>
     *   <li>{@code *armor#render} / {@code *Layer#render}（mcreator 生成的正常盔甲/图层模型）。</li>
     * </ul>
     *
     * <p>判据（三条，全部客观、不点名任何 mod）：
     * <ol>
     *   <li>方法签名里**没有** {@code Render*Event} 之外的「事件回调」特征 ——
     *       正常的 render 方法形参是 {@code PoseStack/VertexConsumer/MultiBufferSource/…}，
     *       而事件回调的形参里必有 {@code *Event}；</li>
     *   <li>方法名是渲染器**标准入口**（render / renderRecursively / renderForBone / addLayer /
     *       getTextureLocation / create / register*）—— 这些是「被框架调用去画东西」，
     *       哑火它们 = 画面消失，而不是「对手偷偷画假模型」；</li>
     *   <li>类名（含 lambda 宿主）落在渲染形状里（Renderer / Layer / Model / armor）。</li>
     * </ol>
     *
     * <p>只要 ①②③ 同时成立 ⇒ 这是正常渲染实现 ⇒ 不哑火。
     * 对手真正用来画假模型的事件回调（形参是 {@code *Event}）不满足 ①，照旧被处理。
     */
    static boolean isNormalRenderImplementation(Class<?> c, Method m) {
        try {
            // ① 形参里有 *Event ⇒ 这是事件回调，不是正常渲染入口
            Class<?>[] ps = m.getParameterTypes();
            for (int i = 0; ps != null && i < ps.length; i++) {
                if (ps[i] != null && ps[i].getName().endsWith("Event")) {
                    return false;
                }
            }
            // ② 方法名必须是渲染器标准入口
            String mn = m.getName();
            boolean standardEntry = "render".equals(mn) || "renderRecursively".equals(mn)
                    || "renderForBone".equals(mn) || "addLayer".equals(mn)
                    || "getTextureLocation".equals(mn) || "create".equals(mn)
                    || "renderItem".equals(mn) || "renderModel".equals(mn)
                    || mn.startsWith("register");
            if (!standardEntry) {
                return false;
            }
            // ③ 类名（含 lambda 宿主）落在渲染形状里
            String host = simpleNameForJudgement(c.getName().replace('.', '/'))
                    .toLowerCase(java.util.Locale.ROOT);
            return host.contains("render") || host.contains("layer") || host.contains("model")
                    || host.contains("armor") || host.contains("baked") || host.contains("provider");
        } catch (Throwable ignored) {
            /* 允许：判据失败按「不是正常渲染实现」处理 ⇒ 落到旧行为，不额外放宽拦截 */
        }
        return false;
    }

    /** 【CR88o】递归收集一个类的全部接口（含父接口）。 */
    private static java.util.Set<Class<?>> allInterfaces(Class<?> c) {
        java.util.Set<Class<?>> out = new java.util.LinkedHashSet<Class<?>>();
        try {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                collectItf(k, out);
            }
        } catch (Throwable ignored) {
            /* 允许：接口枚举失败返回已收集项 */
        }
        return out;
    }

    private static void collectItf(Class<?> c, java.util.Set<Class<?>> out) {
        for (Class<?> i : c.getInterfaces()) {
            if (i != null && out.add(i)) {
                collectItf(i, out);
            }
        }
    }

    /** 第三方来源判据（与 TableSilence 同口径：/mods 或可写目录）。 */
    static boolean isThirdParty(Class<?> c) {
        return TableSilence.isThirdParty(c);
    }
}