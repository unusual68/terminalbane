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

    /** 【第31轮修70】剑身闪电层（仿 ArcaneVortex 的剑闪电：贴图当 mask，电弧由 shader 程序化生成）。 */
    public static final ResourceLocation LIGHTNING_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_lightning");
    /** 【第32轮修138】闪电 shader（照抄永爱 cosmic_gold / cosmic_dynamic_rainbow）。 */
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
    /** 【修641】上次写过的 ShaderInstance 身份。资源重载会换实例 ⇒ 必须重写（否则开关静默回默认）。 */
    private static final ShaderInstance[] cosmicEnabledAppliedFor = new ShaderInstance[COSMIC_SHADER_IDS.length];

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
        // 【第32轮修138】闪电 shader（照抄永爱：cosmic_gold / cosmic_dynamic_rainbow）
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

    /** 每帧（RenderTick START）刷新一次 time/opacity 等 uniform。 */
    public static void tickFrame() {
        // 【修247】一个着色器都没注册（懒加载全不命中）⇒ 跳过全部 uniform 喂养（省 CPU）
        if (lightningShader == null && boltGoldShader == null && boltRainbowShader == null) {
            return;
        }
        if (startNanos < 0L) {
            startNanos = System.nanoTime();
        }
        timeSeconds = (float) ((System.nanoTime() - startNanos) / 1_000_000_000.0D);
        setFloat(lightningShader, "time", timeSeconds); // 第31轮修70
        setFloat(lightningShader, "opacity", 1.0F);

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
                cosmicEnabledAppliedFor[i] = s;
                setFloat(s, "CosmicEnabled", want);
            }
        }
        cosmicEnabledApplied = want;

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
        // 【第32轮修138】闪电 shader（照抄永爱）：time 喂**毫秒**；colorShift 走 1.5 秒周期正弦（它们的公式）。
        float boltTimeMs = timeSeconds * 1000.0F;
        float boltColorShift = (float) (Math.sin(timeSeconds * 1000.0D / 1500.0D) * 0.5D + 0.5D);
        for (ShaderInstance s : new ShaderInstance[]{boltGoldShader, boltRainbowShader}) {
            if (s == null) {
                continue;
            }
            setFloat(s, "time", boltTimeMs);
            setFloat(s, "yaw", yaw);
            setFloat(s, "pitch", pitch);
            setFloat(s, "externalScale", 1.0F);
            setFloat(s, "opacity", 0.4F);
            setFloat(s, "colorShift", boltColorShift);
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

    private static void setFloat(ShaderInstance shader, String name, float value) {
        if (shader == null) {
            return;
        }
        try {
            Uniform uniform = shader.getUniform(name);
            if (uniform == null) {
                return;
            }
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

    // ------------------------------------------------------------------ 【第32轮修138】闪电着色器 RenderType（照抄永爱 cosmic_gold / cosmic_dynamic_rainbow）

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
