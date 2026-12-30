package com.terminalbane.client.cosmic;

import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.terminalbane.TerminalBaneMod;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.RegisterShadersEvent;

import java.lang.reflect.Method;

/**
 * 我方**自建**的 core shader 注册与每帧 uniform 喂养。
 *
 * <p>【修641 · 2026-10-28】★大瘦身：删掉三层已经不存在资源的着色器注册★
 * <p>修640 走「替换原版 shader」路线后，{@code bane_glow} / {@code bane_cosmic} / {@code bane_space}
 * 的 .json/.fsh/.vsh 已经从资源里删掉了，但本类仍在 {@code RegisterShadersEvent} 里注册它们。
 * 后果不是崩，而是**每次启动刷三条注册失败**：
 * <pre>
 * [TerminalBane] 剑辉光着色器注册失败（将退回无光辉光）：…
 * [TerminalBane] 剑星空着色器注册失败（将退回无星天空）：…
 * [TerminalBane] 剑星空底着色器注册失败（将退回普通剑体）：…
 * </pre>
 * 用户看到"注册失败"会以为特效只是没开——而真正的星空早就改走原版管线了。
 * ⇒ 现在只注册**资源确实存在**的三个：{@code bane_lightning} / {@code bane_bolt_gold} / {@code bane_bolt_rainbow}。
 *
 * <p>判据已经做成门禁：{@code tools/asset-conflict-audit.py} 会比对
 * 「代码里 registerShader 的 id」与「assets/terminalbane/shaders/core/&lt;id&gt;.json 是否存在」，
 * 缺一个就判红。**别再让"注册了不存在的资源"靠人眼发现。**
 *
 * <p>剑身星空（替换原版管线）不在这里——它在 {@code assets/minecraft/shaders/core/rendertype_*}，
 * 由原版自己注册，我们只提供资源 + 每帧喂 {@code CosmicEnabled} 开关（见 {@link #tickFrame()}）。
 */
public final class BaneCosmicShaders {

    /** 【第31轮修70】剑身闪电层（仿 外部模组 的剑闪电：贴图当 mask，电弧由 shader 程序化生成）。 */
    public static final ResourceLocation LIGHTNING_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_lightning");
    /** 【第32轮修138】闪电 shader（照抄对手模组 cosmic_gold / cosmic_dynamic_rainbow）。 */
    public static final ResourceLocation BOLT_GOLD_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_bolt_gold");
    public static final ResourceLocation BOLT_RAINBOW_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_bolt_rainbow");
    /** 【第32轮修138】闪电 shader 的全白纹理（Sampler0 全白 → 颜色由 fsh 生成）。 */
    public static final ResourceLocation BOLT_WHITE = new ResourceLocation(TerminalBaneMod.MODID, "textures/misc/bolt_white.png");

    private static volatile ShaderInstance lightningShader;
    private static volatile RenderType lightningType;
    private static volatile ShaderInstance boltGoldShader;
    private static volatile RenderType boltGoldType;
    private static volatile ShaderInstance boltRainbowShader;
    private static volatile RenderType boltRainbowType;
    private static Method uniformSetFloat;
    private static Method uniformSetInt;
    private static Method uniformSetVec2;
    private static Method uniformSetVec4;
    private static Method uniformSetArray;
    private static boolean reflectBroken;
    /** 【车45DL · 修583】每帧热路径：float setter 升级 MethodHandle（unreflect 失败则回退 Method）。 */
    private static java.lang.invoke.MethodHandle mhSetFloat;
    /** 【车45DL · 修583】其余 setter 的"已尝试"标记（运行时方法名固定，失败不重试）。 */
    private static boolean intTried, vec2Tried, vec4Tried, arrTried;
    private static long startNanos = -1L;
    private static volatile float timeSeconds;
    /**
     * 【修641】我们替换掉的三个原版 shader 的注册名（不含命名空间，GameRenderer 用它当 key）。
     * <p>★必须声明在 {@code cosmicEnabledAppliedFor} **之前**：Java 静态字段按文本顺序初始化，
     * 放后面会让 {@code COSMIC_SHADER_IDS.length} 读到 null ⇒ 类初始化 NPE（整个客户端直接崩）。
     */
    private static final String[] COSMIC_SHADER_IDS = {
            "rendertype_item_entity_translucent_cull",
            "rendertype_entity_translucent_cull",
            "rendertype_armor_cutout_no_cull"
    };
    /** 【修641】替换式星空的总开关当前值（0=关 / 1=开）。只在值变化时才写 uniform。 */
    private static volatile float cosmicEnabledApplied = -1.0F;
    /** 【修653】星空接线一次性自证：开关到底有没有到 GPU，日志里必须能看出来。 */
    private static volatile boolean cosmicDiagLogged;
    private static volatile boolean cosmicMissingUniformLogged;

    /** 【修641】上次写过的 ShaderInstance 身份。资源重载会换实例 ⇒ 必须重写（否则开关静默回默认）。 */
    private static final ShaderInstance[] cosmicEnabledAppliedFor = new ShaderInstance[COSMIC_SHADER_IDS.length];

    // ---------------------------------------------------------------- 【perf653】自建 shader 的 uniform 句柄缓存
    //
    // 原实现每帧对 3 个自建 shader 调 14 次 `getUniform(name)`（HashMap 查表）+ 每帧 `new ShaderInstance[]{…}`。
    // 这些 uniform 在 ShaderInstance 构造后**身份不变**（资源重载 = 新实例 ⇒ 用 owner 身份判失效），
    // 所以句柄可以缓存：稳态每帧 0 次查表、0 次数组分配，写入次数与顺序完全不变。
    private static final BoltUniforms[] BOLTS = {new BoltUniforms(), new BoltUniforms()};
    private static final ShaderInstance[] BOLT_SHADERS = new ShaderInstance[2];
    private static final BladeUniforms BLADE = new BladeUniforms();

    /** 剑身闪电层（bane_lightning）的两个 uniform。 */
    private static final class BladeUniforms {
        private ShaderInstance owner;
        private Uniform time;
        private Uniform opacity;

        void bind(ShaderInstance shader) {
            owner = shader;
            time = shader.getUniform("time");
            opacity = shader.getUniform("opacity");
        }
    }

    /** 金色/彩虹闪电的 6 个 uniform（同实例复用，实例变了才重查）。 */
    private static final class BoltUniforms {
        private ShaderInstance owner;
        private Uniform time;
        private Uniform yaw;
        private Uniform pitch;
        private Uniform externalScale;
        private Uniform opacity;
        private Uniform colorShift;

        void bind(ShaderInstance shader) {
            owner = shader;
            time = shader.getUniform("time");
            yaw = shader.getUniform("yaw");
            pitch = shader.getUniform("pitch");
            externalScale = shader.getUniform("externalScale");
            opacity = shader.getUniform("opacity");
            colorShift = shader.getUniform("colorShift");
        }
    }

    private BaneCosmicShaders() {
    }

    // ------------------------------------------------------------------ 注册

    public static void onRegisterShaders(RegisterShadersEvent event) {
        // 【修247】着色器懒加载：按配置只注册真用得上的（shaderLazyLoad=false ⇒ 全量注册=旧行为）
        boolean lazy = com.terminalbane.core.BaneConfig.shaderLazyLoad;
        boolean wantBladeLightning = !lazy || com.terminalbane.core.BaneConfig.swordLightning;
        int boltUseType = com.terminalbane.core.BaneConfig.hitLightningUseType;
        boolean wantBoltGold = !lazy || boltUseType == 4;
        boolean wantBoltRainbow = !lazy || boltUseType == 3;
        if (wantBladeLightning) {
            // 【第31轮修70】剑身闪电层
            try {
                event.registerShader(new ShaderInstance(event.getResourceProvider(), LIGHTNING_ID, DefaultVertexFormat.NEW_ENTITY),
                        shader -> {
                            lightningShader = shader;
                            TerminalBaneMod.LOGGER.info("[TerminalBane] 剑着色器已加载：bane_lightning（剑身闪电）");
                        });
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 剑闪电着色器注册失败（将退回无闪电）：{}", t.toString());
            }
        }
        // 【第32轮修138】闪电 shader（照抄对手模组：cosmic_gold / cosmic_dynamic_rainbow）
        if (wantBoltGold) {
            try {
                event.registerShader(new ShaderInstance(event.getResourceProvider(), BOLT_GOLD_ID, DefaultVertexFormat.NEW_ENTITY),
                        shader -> {
                            boltGoldShader = shader;
                            TerminalBaneMod.LOGGER.info("[TerminalBane] 闪电着色器已加载：bane_bolt_gold（照抄 cosmic_gold）");
                        });
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 金色闪电着色器注册失败（将退回旧闪电渲染）：{}", t.toString());
            }
        }
        if (wantBoltRainbow) {
            try {
                event.registerShader(new ShaderInstance(event.getResourceProvider(), BOLT_RAINBOW_ID, DefaultVertexFormat.NEW_ENTITY),
                        shader -> {
                            boltRainbowShader = shader;
                            TerminalBaneMod.LOGGER.info("[TerminalBane] 闪电着色器已加载：bane_bolt_rainbow（照抄 cosmic_dynamic_rainbow）");
                        });
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 动态彩虹闪电着色器注册失败（将退回旧闪电渲染）：{}", t.toString());
            }
        }
        TerminalBaneMod.LOGGER.info("[TerminalBane] [瘦身] 着色器注册策略：lazy={} | 剑闪电={} | 金雷={} | 彩虹雷={} | 剑身星空=原版替换式(不在此注册)",
                lazy, wantBladeLightning, wantBoltGold, wantBoltRainbow);
    }

    /** 【第32轮修138】闪电 shader 是否就绪（金色 / 动态彩虹）。 */
    public static boolean readyBoltGold() {
        return boltGoldShader != null;
    }

    public static boolean readyBoltRainbow() {
        return boltRainbowShader != null;
    }

    /** 【第31轮修70】闪电层是否就绪。 */
    public static boolean readyLightning() {
        return lightningShader != null;
    }

    public static float timeSeconds() {
        return timeSeconds;
    }

    /**
     * 【修641】替换式星空的总开关：{@code fancySword || swordSpace}。
     * <p>替换原版 shader 之后，星空**不再受"有没有挂附加层"控制**（原版自己就会调用我们的 fsh），
     * 所以原来那两个开关必须改由 uniform 传进 shader，否则「关掉 fancySword 也没用」——
     * 那正好是"改了却无效"这一类缺陷。
     */
    public static boolean cosmicEnabled() {
        return com.terminalbane.core.BaneConfig.fancySword || com.terminalbane.core.BaneConfig.swordSpace;
    }

    /** P2：资源 reload 后清空 shader 实例身份，下一帧重新查找并写开关。 */
    public static void resetForReload() {
        for (int i = 0; i < cosmicEnabledAppliedFor.length; i++) {
            cosmicEnabledAppliedFor[i] = null;
        }
        cosmicEnabledApplied = -1.0F;
        cosmicDiagLogged = false;
        BLADE.owner = null;
        BOLT_SHADERS[0] = null;
        BOLT_SHADERS[1] = null;
    }

    /** 每帧（RenderTick START）刷新一次 time/opacity 等 uniform。 */
    public static void tickFrame() {
        // 【修653】替换式星空由原版加载，与三个自建闪电 shader 是否注册无关。
        // 即使 shaderLazyLoad 让闪电全为空，也必须更新 CosmicEnabled 和资源重载实例。
        if (startNanos < 0L) {
            startNanos = System.nanoTime();
        }
        timeSeconds = (float) ((System.nanoTime() - startNanos) / 1_000_000_000.0D);
        // 【perf653】句柄缓存：实例没换就不查表；写入值与次数保持原样（time + opacity）。
        ShaderInstance blade = lightningShader;
        if (blade != null) {
            if (BLADE.owner != blade) {
                BLADE.bind(blade);
            }
            setFloat(BLADE.time, timeSeconds); // 第31轮修70
            setFloat(BLADE.opacity, 1.0F);
        }

        // 【修641】把「星空开关」喂给**原版管线**里那三个替换式 shader。
        //   替换式 shader 由原版注册，我们拿不到它的 ShaderInstance 引用，
        //   所以只能在渲染线程上用 GameRenderer 的公开查询接口逐个取（拿不到就跳过）。
        //
        //   ⚠️ 只判「值变了才写」是不够的：**资源重载会重建 ShaderInstance**，
        //   新实例的 uniform 回到 json 默认值（1.0）。只判值 ⇒ 用户关掉星空、重载资源包，
        //   星空又自己回来了，而且没有任何日志 —— 这正是本仓库最恨的"静默失效"。
        //   所以同时判「实例身份变了」。
        float want = cosmicEnabled() ? 1.0F : 0.0F;
        for (int i = 0; i < COSMIC_SHADER_IDS.length; i++) {
            ShaderInstance s = cosmicShaderInstance(COSMIC_SHADER_IDS[i]);
            if (s == null) {
                continue;
            }
            if (s != cosmicEnabledAppliedFor[i] || want != cosmicEnabledApplied) {
                // 先确认实际写入成功再缓存；资源包覆盖/丢 uniform 时不能谎记“已应用”。
                cosmicEnabledAppliedFor[i] = null;
                Uniform enabled = s.getUniform("CosmicEnabled");
                if (enabled != null) {
                    enabled.set(want);
                    cosmicEnabledAppliedFor[i] = s;
                }
            }
        }
        cosmicEnabledApplied = want;
        // 【修653】自证：把「三个替换式 shader 是否取到 / uniform 是否存在 / 写入值」落一行日志。
        //   为什么需要：星空不显示时无法区分「开关没下发」「资源包覆盖了 shader」「原版没加载我们的 json」，
        //   过去只能靠猜。这里只在**至少取到一个 shader**时打印一次，避免启动早期误报“未找到”。
        try {
            if (!cosmicDiagLogged) {
                StringBuilder sb = new StringBuilder("[修653 星空自证] enabled=").append(want)
                        .append("（fancySword=").append(com.terminalbane.core.BaneConfig.fancySword)
                        .append("，swordSpace=").append(com.terminalbane.core.BaneConfig.swordSpace).append("）");
                int found = 0;
                int missing = 0;
                for (int i = 0; i < COSMIC_SHADER_IDS.length; i++) {
                    ShaderInstance s = cosmicShaderInstance(COSMIC_SHADER_IDS[i]);
                    sb.append(" | ").append(COSMIC_SHADER_IDS[i]).append('=');
                    if (s == null) {
                        sb.append("未取到");
                        continue;
                    }
                    found++;
                    Uniform u = s.getUniform("CosmicEnabled");
                    if (u == null) {
                        missing++;
                        sb.append("缺uniform");
                    } else {
                        sb.append("已写入").append((int) want);
                    }
                }
                if (found > 0) {
                    cosmicDiagLogged = true;
                    TerminalBaneMod.LOGGER.info(sb.toString());
                    if (missing > 0 && !cosmicMissingUniformLogged) {
                        cosmicMissingUniformLogged = true;
                        TerminalBaneMod.LOGGER.warn("[修653 星空自证] 有 {} 个替换式 shader 取到但缺 CosmicEnabled uniform "
                                + "⇒ 极可能被其它资源包覆盖了 shaders/core 同名文件（星空的 json 必须带这个 uniform）", missing);
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：自证日志失败绝不影响渲染 */
        }

        // 第30轮修4：闪电 shader 跟着镜头转（拿玩家的 yaw/pitch，弧度制）
        float yaw = 0.0F;
        float pitch = 0.0F;
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                yaw = (float) Math.toRadians(mc.player.getYRot());
                pitch = (float) Math.toRadians(mc.player.getXRot());
            }
        } catch (Throwable ignored) {
        }
        // 【第32轮修138】闪电 shader（照抄对手模组）：time 喂**毫秒**；colorShift 走 1.5 秒周期正弦（它们的公式）。
        float boltTimeMs = timeSeconds * 1000.0F;
        float boltColorShift = (float) (Math.sin(timeSeconds * 1000.0D / 1500.0D) * 0.5D + 0.5D);
        // 【perf653】复用静态槽位（不再每帧 new 数组）；uniform 句柄同样按实例身份缓存。
        BOLT_SHADERS[0] = boltGoldShader;
        BOLT_SHADERS[1] = boltRainbowShader;
        for (int i = 0; i < BOLT_SHADERS.length; i++) {
            ShaderInstance s = BOLT_SHADERS[i];
            if (s == null) {
                BOLTS[i].owner = null;   // 注销后重注册会换实例 ⇒ 下次必须重查
                continue;
            }
            BoltUniforms u = BOLTS[i];
            if (u.owner != s) {
                u.bind(s);
            }
            setFloat(u.time, boltTimeMs);
            setFloat(u.yaw, yaw);
            setFloat(u.pitch, pitch);
            setFloat(u.externalScale, 1.0F);
            setFloat(u.opacity, 0.4F);
            setFloat(u.colorShift, boltColorShift);
        }
    }

    /**
     * 【修641】按名字取原版注册的 ShaderInstance。
     * <p>走 {@code GameRenderer#getShader(String)} 这个**公开**方法（1.20.1 存在，SRG 名 m_172734_）；
     * 取不到（换版本/映射不符）就返回 null —— 调用方跳过，绝不让渲染崩。
     */
    private static ShaderInstance cosmicShaderInstance(String id) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc == null || mc.gameRenderer == null) {
                return null;
            }
            return mc.gameRenderer.getShader(id);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【perf653】写入一个已缓存的 uniform 句柄（setter 解析逻辑与原实现逐字相同）。 */
    private static void setFloat(Uniform uniform, float value) {
        if (uniform == null) {
            return;
        }
        try {
            if (uniformSetFloat == null && mhSetFloat == null) {
                if (reflectBroken) {
                    return;
                }
                // ⚠️ 开发期是 MCP 名（set），运行时是 SRG 名（m_5985_）——两个都试（交接卡的"反射别写 MCP 名"坑）
                uniformSetFloat = findSetter();
                if (uniformSetFloat == null) {
                    reflectBroken = true;
                    TerminalBaneMod.LOGGER.info("[TerminalBane] uniform setter 反射不可用（特效静态化，不影响渲染）");
                    return;
                }
                // 【车45DL · 修583】每帧热路径：解析一次 Method 后升级为 MethodHandle（失败回退 Method）
                try {
                    mhSetFloat = java.lang.invoke.MethodHandles.lookup().unreflect(uniformSetFloat);
                } catch (Throwable ignored) {
                    mhSetFloat = null;
                }
            }
            if (mhSetFloat != null) {
                try {
                    mhSetFloat.invokeExact(uniform, value);
                } catch (Throwable t) {
                    mhSetFloat = null; // 签名不合 ⇒ 永久回退 Method 调用
                    uniformSetFloat.invoke(uniform, value);
                }
            } else {
                uniformSetFloat.invoke(uniform, value);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Method findSetter() {
        for (String candidate : new String[]{"set", "m_5985_"}) {
            try {
                Method m = Uniform.class.getDeclaredMethod(candidate, float.class);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ RenderType

    /** 【第31轮修70】剑身闪电层 RenderType（附加混合；未就绪时返回 null）。 */
    public static RenderType lightning() {
        RenderType type = lightningType;
        if (type == null && lightningShader != null) {
            try {
                type = lightningType = RenderType.create("terminalbane_lightning", DefaultVertexFormat.NEW_ENTITY,
                        VertexFormat.Mode.QUADS, 256, false, true,
                        RenderType.CompositeState.builder()
                                .setShaderState(new RenderStateShard.ShaderStateShard(() -> lightningShader))
                                .setTextureState(new RenderStateShard.TextureStateShard(net.minecraft.world.inventory.InventoryMenu.BLOCK_ATLAS, false, false))
                                .setTransparencyState(Shards.ADDITIVE)
                                .setCullState(Shards.NO_CULL)
                                .setLightmapState(Shards.NO_LIGHTMAP)
                                .setOverlayState(Shards.OVERLAY)
                                .createCompositeState(true));
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 闪电 RenderType 创建失败：{}", t.toString());
            }
        }
        return type;
    }

    // ------------------------------------------------------------------ 【第32轮修138】闪电着色器 RenderType（照抄对手模组 cosmic_gold / cosmic_dynamic_rainbow）

    /** 闪电 RenderType 通用构建（照它家：srcalpha/1-srcalpha 混合 + 白图 + 不剔除；未就绪返回 null）。 */
    private static RenderType boltType(boolean gold) {
        RenderType type = gold ? boltGoldType : boltRainbowType;
        ShaderInstance shader = gold ? boltGoldShader : boltRainbowShader;
        if (type == null && shader != null) {
            try {
                final ShaderInstance sh = shader;
                type = RenderType.create("terminalbane_bolt_" + (gold ? "gold" : "rainbow"), DefaultVertexFormat.NEW_ENTITY,
                        VertexFormat.Mode.QUADS, 256, false, true,
                        RenderType.CompositeState.builder()
                                .setShaderState(new RenderStateShard.ShaderStateShard(() -> sh))
                                .setTextureState(new RenderStateShard.TextureStateShard(BOLT_WHITE, false, false))
                                .setTransparencyState(Shards.TRANSLUCENT)
                                .setCullState(Shards.NO_CULL)
                                .setLightmapState(Shards.NO_LIGHTMAP)
                                .setOverlayState(Shards.OVERLAY)
                                .createCompositeState(true));
                if (gold) {
                    boltGoldType = type;
                } else {
                    boltRainbowType = type;
                }
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 闪电 RenderType 创建失败：{}", t.toString());
            }
        }
        return type;
    }

    /** 【第32轮修138】金色闪电（cosmic_gold；未就绪返回 null）。 */
    public static RenderType boltGold() {
        return boltType(true);
    }

    /** 【第32轮修138】动态彩虹闪电（cosmic_dynamic_rainbow；未就绪返回 null）。 */
    public static RenderType boltRainbow() {
        return boltType(false);
    }

    /**
     * 借壳取货：{@code ADDITIVE_TRANSPARENCY} 等是 {@code RenderStateShard} 的 protected 字段，
     * 只能从子类里拿（和「无尽混沌」的做法一致）。
     */
    private static final class Shards extends RenderStateShard {
        static final TransparencyStateShard ADDITIVE = RenderStateShard.ADDITIVE_TRANSPARENCY;
        static final TransparencyStateShard TRANSLUCENT = RenderStateShard.TRANSLUCENT_TRANSPARENCY;
        static final CullStateShard NO_CULL = RenderStateShard.NO_CULL;
        static final LightmapStateShard NO_LIGHTMAP = RenderStateShard.NO_LIGHTMAP;
        static final OverlayStateShard OVERLAY = RenderStateShard.OVERLAY;

        private Shards() {
            super("terminalbane_shards", () -> {
            }, () -> {
            });
        }
    }
}
