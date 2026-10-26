package com.terminalbane.client.cosmic;

import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.terminalbane.TerminalBaneMod;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraftforge.client.event.RegisterShadersEvent;

import java.lang.reflect.Method;

/**
 * 「元设定权柄」剑的**自定义渲染层**（第30轮；第31轮修37 去针对化重写注释）：
 * <ul>
 *   <li>{@code bane_glow}   —— 辉光层：刃口 / 能量槽 / 宝石的软光（半透明混合，不依赖光照）；</li>
 *   <li>{@code bane_cosmic} —— 星空层：程序化星云 + 星星（附加混合，随镜头转）。</li>
 * </ul>
 * 两个着色器都是**普通 core shader**（没有自研 Uniform 类型、没有 mask 贴图依赖），
 * 只用 {@code time} / {@code opacity} 两个 float uniform —— 通过反射写（失败就退化为静态，不影响渲染）。
 * <p>
 * ⚠️ 手机上最稳的做法：所有失败路径都只是「少一层特效」，绝不抛异常。
 */
public final class BaneCosmicShaders {

    public static final ResourceLocation GLOW_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_glow");
    public static final ResourceLocation COSMIC_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_cosmic");
    /** 【第31轮修70】剑身闪电层（仿 ArcaneVortex 的剑闪电：贴图当 mask，电弧由 shader 程序化生成）。 */
    public static final ResourceLocation LIGHTNING_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_lightning");
    /** 【第31轮修75】剑身“深空底”（把剑体画成星空；照它家 cosmic_neo 的 mask 画法）。 */
    public static final ResourceLocation SPACE_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_space");
    /** 【修247】cosmic_neo 已砍（死重：模型 json 从未开 neo，28KB raymarch 启动白编译）；星图集 UV 保留喂 bane_cosmic 的 cu*。 */
    public static final ResourceLocation BOLT_GOLD_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_bolt_gold");
    public static final ResourceLocation BOLT_RAINBOW_ID = new ResourceLocation(TerminalBaneMod.MODID, "bane_bolt_rainbow");
    /** 【第32轮修138】闪电 shader 的全白纹理（Sampler0 全白 → 颜色由 fsh 生成）。 */
    public static final ResourceLocation BOLT_WHITE = new ResourceLocation(TerminalBaneMod.MODID, "textures/misc/bolt_white.png");
    private static volatile ShaderInstance glowShader;
    private static volatile ShaderInstance cosmicShader;
    private static volatile RenderType glowType;
    private static volatile RenderType cosmicType;
    private static volatile ShaderInstance lightningShader;
    private static volatile RenderType lightningType;
    private static volatile ShaderInstance spaceShader;
    private static volatile RenderType spaceType;
    /** 【第32轮修78】星图集 UV（喂给 bane_cosmic 的 cu* uniform；修247 后不再喂 neo）。 */
    private static volatile float[] cosmicUvs;
    /** 【车45BF ·修550】UV 是常量：只在着色器实例变化后喂一次（原来每帧写 5 个 vec4 + 每帧新建数组）。 */
    private static volatile Object uvsFedFor;
    /** 【第32轮修138】闪电着色器（照抄永爱）+ 各自 RenderType。 */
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

    private BaneCosmicShaders() {
    }

    // ------------------------------------------------------------------ 注册

    public static void onRegisterShaders(RegisterShadersEvent event) {
        // 【修247】着色器懒加载：按配置只注册真用得上的（shaderLazyLoad=false ⇒ 全量注册=旧行为）
        boolean lazy = com.terminalbane.core.BaneConfig.shaderLazyLoad;
        // 【2026-10-26 CR88l】space 层独立于 fancySword：用户配置 fancySword=false、swordSpace=true 时
        //   也必须注册 bane_space，否则「剑身星空底」永远没有着色器可用。
        boolean wantSword = !lazy || com.terminalbane.core.BaneConfig.fancySword
                || com.terminalbane.core.BaneConfig.swordSpace;
        boolean wantBladeLightning = !lazy || com.terminalbane.core.BaneConfig.swordLightning;
        int boltUseType = com.terminalbane.core.BaneConfig.hitLightningUseType;
        boolean wantBoltGold = !lazy || boltUseType == 4;
        boolean wantBoltRainbow = !lazy || boltUseType == 3;
        if (wantSword) {
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(), GLOW_ID, DefaultVertexFormat.NEW_ENTITY),
                    shader -> {
                        glowShader = shader;
                        TerminalBaneMod.LOGGER.info("[TerminalBane] 剑着色器已加载：bane_glow");
                    });
        } catch (Throwable t) {
            TerminalBaneMod.LOGGER.warn("[TerminalBane] 剑辉光着色器注册失败（将退回无光辉光）：{}", t.toString());
        }
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(), COSMIC_ID, DefaultVertexFormat.NEW_ENTITY),
                    shader -> {
                        cosmicShader = shader;
                        TerminalBaneMod.LOGGER.info("[TerminalBane] 剑着色器已加载：bane_cosmic（附加混合 one/one）");
                    });
        } catch (Throwable t) {
            TerminalBaneMod.LOGGER.warn("[TerminalBane] 剑星空着色器注册失败（将退回无星天空）：{}", t.toString());
        }
        // 【第31轮修75】剑身深空底
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(), SPACE_ID, DefaultVertexFormat.NEW_ENTITY),
                    shader -> {
                        spaceShader = shader;
                        TerminalBaneMod.LOGGER.info("[TerminalBane] 剑着色器已加载：bane_space（剑身星空底）");
                    });
        } catch (Throwable t) {
            TerminalBaneMod.LOGGER.warn("[TerminalBane] 剑星空底着色器注册失败（将退回普通剑体）：{}", t.toString());
        }
        } // wantSword（辉光/星空/深空底三剑层）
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
        } // wantBladeLightning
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
        } // wantBoltGold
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
        } // wantBoltRainbow
        TerminalBaneMod.LOGGER.info("[TerminalBane] [瘦身] 着色器注册策略：lazy={} | 剑层={} | 剑闪电={} | 金雷={} | 彩虹雷={}",
                lazy, wantSword, wantBladeLightning, wantBoltGold, wantBoltRainbow);
    }

    /** 任一附加层着色器就绪（渲染层才会挂上去）。【修78】改成“或”：不再依赖旧的两层。 */
    public static boolean ready() {
        return glowShader != null || cosmicShader != null || spaceShader != null || lightningShader != null;
    }

    /** 【第32轮修138】闪电 shader 是否就绪（金色 / 动态彩虹）。 */
    public static boolean readyBoltGold() {
        return boltGoldShader != null;
    }

    public static boolean readyBoltRainbow() {
        return boltRainbowShader != null;
    }
    /** 【第32轮修78】星图集 UV 表（float[40]；由 loader 在烘焙时写入）。 */
    public static void setCosmicUvs(float[] uvs) {
        cosmicUvs = uvs;
    }

    /** 【第31轮修75】深空底是否就绪。 */
    public static boolean readySpace() {
        return spaceShader != null;
    }

    /** 【第31轮修70】闪电层是否就绪。 */
    public static boolean readyLightning() {
        return lightningShader != null;
    }

    public static float timeSeconds() {
        return timeSeconds;
    }

    /** 每帧（RenderTick START）刷新一次 time/opacity/yaw/pitch。 */
    public static void tickFrame() {
        // 【修247】一个着色器都没注册（懒加载全不命中）⇒ 跳过全部 uniform 喂养（省 CPU）
        if (glowShader == null && cosmicShader == null && spaceShader == null
                && lightningShader == null && boltGoldShader == null && boltRainbowShader == null) {
            return;
        }
        if (startNanos < 0L) {
            startNanos = System.nanoTime();
        }
        timeSeconds = (float) ((System.nanoTime() - startNanos) / 1_000_000_000.0D);
        setFloat(glowShader, "time", timeSeconds);
        setFloat(glowShader, "opacity", 1.0F);
        setFloat(cosmicShader, "time", timeSeconds);
        setFloat(cosmicShader, "opacity", 1.0F);
        // 【第32轮修80】星空层不再用 yaw/pitch（采样坐标已改为模型本地坐标）⇒ 不再喂这两个 uniform

        setFloat(lightningShader, "time", timeSeconds); // 第31轮修70
        setFloat(lightningShader, "opacity", 1.0F);
        setFloat(spaceShader, "time", timeSeconds); // 第31轮修75
        setFloat(spaceShader, "opacity", 1.0F);
        // 第30轮修4：星空跟着镜头转（拿玩家的 yaw/pitch，弧度制）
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
        // 【第32轮修80】只喂**真正被 fsh 用到**的那 5 张（0/2/4/6/8）——
        //  其余 uniform 已从 json 删掉（喂了也只会白白触发 getUniform 返回 null）
        // 【车45BF ·修550】UV 是常量：只在着色器实例变化后喂一次（原来每帧 5 次 vec4 写入）
        if (cosmicUvs != null && cosmicUvs.length >= 40 && uvsFedFor != cosmicShader) {
            uvsFedFor = cosmicShader;
            for (int i = 0; i < 10; i += 2) {
                setVec4(cosmicShader, "cu" + i,
                        cosmicUvs[i * 4], cosmicUvs[i * 4 + 1], cosmicUvs[i * 4 + 2], cosmicUvs[i * 4 + 3]);
            }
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
    /** 屏幕宽(=0)/高(=1)；拿不到就退 1920×1080。 */
    private static float windowSize(int which) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            if (mc != null && mc.getWindow() != null) {
                return which == 0 ? (float) mc.getWindow().getWidth() : (float) mc.getWindow().getHeight();
            }
        } catch (Throwable ignored) {
        }
        return which == 0 ? 1920.0F : 1080.0F;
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
    /** 【第32轮修78】按参数表+候选名找 setter（运行时是 SRG 名，开发期是 set）。 */
    private static Method findSetter2(Class<?>[] params, String... candidates) {
        for (String candidate : candidates) {
            try {
                Method m = Uniform.class.getDeclaredMethod(candidate, params);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }
    private static void setInt(ShaderInstance shader, String name, int value) {
        if (shader == null) {
            return;
        }
        try {
            Uniform uniform = shader.getUniform(name);
            if (uniform == null) {
                return;
            }
            if (uniformSetInt == null) {
                if (intTried) {
                    return;
                }
                intTried = true;
                uniformSetInt = findSetter2(new Class<?>[]{int.class}, "set", "m_142617_");
            }
            if (uniformSetInt != null) {
                uniformSetInt.invoke(uniform, value);
            }
        } catch (Throwable ignored) {
        }
    }
    private static void setVec2(ShaderInstance shader, String name, float a, float b) {
        if (shader == null) {
            return;
        }
        try {
            Uniform uniform = shader.getUniform(name);
            if (uniform == null) {
                return;
            }
            if (uniformSetVec2 == null) {
                if (vec2Tried) {
                    return;
                }
                vec2Tried = true;
                uniformSetVec2 = findSetter2(new Class<?>[]{float.class, float.class}, "set", "m_7971_");
            }
            if (uniformSetVec2 != null) {
                uniformSetVec2.invoke(uniform, a, b);
            }
        } catch (Throwable ignored) {
        }
    }
    private static void setVec4(ShaderInstance shader, String name, float a, float b, float c, float d) {
        if (shader == null) {
            return;
        }
        try {
            Uniform uniform = shader.getUniform(name);
            if (uniform == null) {
                return;
            }
            if (uniformSetVec4 == null) {
                if (vec4Tried) {
                    return;
                }
                vec4Tried = true;
                uniformSetVec4 = findSetter2(new Class<?>[]{float.class, float.class, float.class, float.class}, "set", "m_5805_");
            }
            if (uniformSetVec4 != null) {
                uniformSetVec4.invoke(uniform, a, b, c, d);
            }
        } catch (Throwable ignored) {
        }
    }
    private static void setFloatArray(ShaderInstance shader, String name, float[] values) {
        if (shader == null || values == null) {
            return;
        }
        try {
            Uniform uniform = shader.getUniform(name);
            if (uniform == null) {
                return;
            }
            if (uniformSetArray == null) {
                if (arrTried) {
                    return;
                }
                arrTried = true;
                uniformSetArray = findSetter2(new Class<?>[]{float[].class}, "set", "m_5941_");
            }
            if (uniformSetArray != null) {
                uniformSetArray.invoke(uniform, (Object) values);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ RenderType

    /** 辉光层 RenderType（未就绪时返回 null）。 */
    public static RenderType glow() {
        RenderType type = glowType;
        if (type == null && glowShader != null) {
            try {
                type = glowType = RenderType.create("terminalbane_glow", DefaultVertexFormat.NEW_ENTITY,
                        VertexFormat.Mode.QUADS, 256, false, true,
                        RenderType.CompositeState.builder()
                                .setShaderState(new RenderStateShard.ShaderStateShard(() -> glowShader))
                                .setTextureState(new RenderStateShard.TextureStateShard(InventoryMenu.BLOCK_ATLAS, false, false))
                                .setTransparencyState(Shards.TRANSLUCENT)
                                .setCullState(Shards.NO_CULL)
                                .setLightmapState(Shards.NO_LIGHTMAP)
                                .setOverlayState(Shards.OVERLAY)
                                .createCompositeState(true));
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 辉光 RenderType 创建失败：{}", t.toString());
            }
        }
        return type;
    }

    /** 星空层 RenderType（未就绪时返回 null）。 */
    public static RenderType cosmic() {
        RenderType type = cosmicType;
        if (type == null && cosmicShader != null) {
            try {
                type = cosmicType = RenderType.create("terminalbane_cosmic", DefaultVertexFormat.NEW_ENTITY,
                        VertexFormat.Mode.QUADS, 256, false, true,
                        RenderType.CompositeState.builder()
                                .setShaderState(new RenderStateShard.ShaderStateShard(() -> cosmicShader))
                                .setTextureState(new RenderStateShard.TextureStateShard(InventoryMenu.BLOCK_ATLAS, false, false))
                                .setTransparencyState(Shards.ADDITIVE)
                                .setCullState(Shards.NO_CULL)
                                .setLightmapState(Shards.NO_LIGHTMAP)
                                .setOverlayState(Shards.OVERLAY)
                                .createCompositeState(true));
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 星空 RenderType 创建失败：{}", t.toString());
            }
        }
        return type;
    }

    /** 【第31轮修75】深空底 RenderType（普通 alpha 混合；未就绪时返回 null）。 */
    public static RenderType space() {
        RenderType type = spaceType;
        if (type == null && spaceShader != null) {
            try {
                type = spaceType = RenderType.create("terminalbane_space", DefaultVertexFormat.NEW_ENTITY,
                        VertexFormat.Mode.QUADS, 256, false, true,
                        RenderType.CompositeState.builder()
                                .setShaderState(new RenderStateShard.ShaderStateShard(() -> spaceShader))
                                .setTextureState(new RenderStateShard.TextureStateShard(InventoryMenu.BLOCK_ATLAS, false, false))
                                .setTransparencyState(Shards.TRANSLUCENT)
                                .setCullState(Shards.NO_CULL)
                                .setLightmapState(Shards.NO_LIGHTMAP)
                                .setOverlayState(Shards.OVERLAY)
                                .createCompositeState(true));
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 深空底 RenderType 创建失败：{}", t.toString());
            }
        }
        return type;
    }

    /** 【修247】cosmic_neo RenderType 已砍（死重）。 */

    /** 【第31轮修70】剑身闪电层 RenderType（附加混合；未就绪时返回 null）。 */
    public static RenderType lightning() {
        RenderType type = lightningType;
        if (type == null && lightningShader != null) {
            try {
                type = lightningType = RenderType.create("terminalbane_lightning", DefaultVertexFormat.NEW_ENTITY,
                        VertexFormat.Mode.QUADS, 256, false, true,
                        RenderType.CompositeState.builder()
                                .setShaderState(new RenderStateShard.ShaderStateShard(() -> lightningShader))
                                .setTextureState(new RenderStateShard.TextureStateShard(InventoryMenu.BLOCK_ATLAS, false, false))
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