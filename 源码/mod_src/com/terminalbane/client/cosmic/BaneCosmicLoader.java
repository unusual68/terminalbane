package com.terminalbane.client.cosmic;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.mojang.blaze3d.vertex.PoseStack;
import com.terminalbane.TerminalBaneMod;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockElement;
import net.minecraft.client.renderer.block.model.BlockElementFace;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.renderer.block.model.FaceBakery;
import net.minecraft.client.renderer.block.model.ItemModelGenerator;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.Material;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ModelState;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraftforge.client.model.geometry.IGeometryBakingContext;
import net.minecraftforge.client.model.geometry.IGeometryLoader;
import net.minecraftforge.client.model.geometry.IUnbakedGeometry;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 「元设定权柄」剑的**自研模型 loader**（第30轮；第31轮修37 去针对化重写注释）：
 *
 * <pre>
 * {
 *   "parent": "minecraft:item/handheld",
 *   "textures": { "layer0": "terminalbane:item/bane_sword" },
 *   "loader": "terminalbane:bane_cosmic",
 *   "cosmic": {
 *     "glow":  "terminalbane:item/bane_sword_glow",
 *     "stars": "terminalbane:item/bane_sword_cosmic"
 *   }
 * }
 * </pre>
 *
 * 做法：先把去掉 loader/cosmic 之后的 JSON 当普通 {@link BlockModel} 烘出（= 原版手持剑），
 * 再为 {@code glow} / {@code stars} 两张贴图各生成一份「和原版像素轮廓一致」的几何体 + 附加 pass。
 */
public final class BaneCosmicLoader implements IGeometryLoader<BaneCosmicLoader.Geometry> {

    public static final BaneCosmicLoader INSTANCE = new BaneCosmicLoader();

    private BaneCosmicLoader() {
    }

    @Override
    public Geometry read(JsonObject json, JsonDeserializationContext context) throws JsonParseException {
        JsonObject cosmic = json.getAsJsonObject("cosmic");
        if (cosmic == null) {
            throw new JsonParseException("terminalbane:bane_cosmic 模型缺少 'cosmic' 对象");
        }
        // 【CR85c】minimal=true：只画 base + 一个 cosmic mask 层（寰宇支配之剑同款），不叠 space/glow/lightning。
        boolean minimal = cosmic.has("minimal") && cosmic.get("minimal").getAsBoolean();
        // 【第31轮修70】cosmic.lightning（默认 true）：额外加一层「剑身闪电」，几何复用辉光层。
        boolean lightning = !cosmic.has("lightning") || cosmic.get("lightning").getAsBoolean();
        List<ResourceLocation> layers = new ArrayList<>(2);
        for (String key : new String[]{"glow", "stars"}) {
            if (cosmic.has(key) && cosmic.get(key).isJsonPrimitive()) {
                layers.add(new ResourceLocation(cosmic.get(key).getAsString()));
            }
        }
        // 【CR85b】星空皮肤：星尘底图单独一层（cutout，不是附加混合），由 starSwordSkin 实时开关
        ResourceLocation starTexture = cosmic.has("star") && cosmic.get("star").isJsonPrimitive()
                ? new ResourceLocation(cosmic.get("star").getAsString()) : null;
        // 【第32轮修78】cosmic.neo：照抄它家的剑身星空（bane_cosmic_neo）
        boolean neo = false;
        List<ResourceLocation> neoTextures = new ArrayList<>(10);
        String layer0 = null;
        try {
            JsonObject tex = json.getAsJsonObject("textures");
            if (tex != null) {
                for (int i = 0; i < 10; i++) {
                    String key = "cosmic" + i;
                    if (tex.has(key)) {
                        neoTextures.add(new ResourceLocation(tex.get(key).getAsString()));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        JsonObject clean = json.deepCopy();
        clean.remove("cosmic");
        clean.remove("loader");
        BlockModel base = context.deserialize(clean, BlockModel.class);
        return new Geometry(base, layers, lightning, neo, layer0, neoTextures, starTexture, minimal);
    }

    /** 未烘焙几何：原版模型 + 附加层贴图。 */
    public static final class Geometry implements IUnbakedGeometry<Geometry> {

        private static final ItemModelGenerator ITEM_MODEL_GENERATOR = new ItemModelGenerator();
        private static final FaceBakery FACE_BAKERY = new FaceBakery();

        private final BlockModel baseModel;
        private final List<ResourceLocation> layers;
        private final boolean lightning;
        /** 【第32轮修78】cosmic_neo（剑身星空）/ layer0 贴图 / 10 张星图集。 */
        private final boolean neo;
        private final String layer0;
        private final List<ResourceLocation> neoTextures;
        /** 【CR85b】星尘底图（starSwordSkin 开时替代原紫色剑体贴图）。 */
        private final ResourceLocation starTexture;
        /** 【CR85c】只画 base + cosmic mask（寰宇同款 2D），不叠额外层。 */
        private final boolean minimal;
        Geometry(BlockModel baseModel, List<ResourceLocation> layers, boolean lightning,
                 boolean neo, String layer0, List<ResourceLocation> neoTextures,
                 ResourceLocation starTexture, boolean minimal) {
            this.baseModel = baseModel;
            this.layers = layers;
            this.lightning = lightning;
            this.neo = neo;
            this.layer0 = layer0;
            this.neoTextures = neoTextures;
            this.starTexture = starTexture;
            this.minimal = minimal;
        }

        @Override
        public void resolveParents(Function<ResourceLocation, UnbakedModel> modelGetter, IGeometryBakingContext context) {
            baseModel.resolveParents(modelGetter);
        }

        @Override
        public BakedModel bake(IGeometryBakingContext context, ModelBaker baker,
                               Function<Material, TextureAtlasSprite> spriteGetter,
                               ModelState state, net.minecraft.client.renderer.block.model.ItemOverrides overrides,
                               ResourceLocation modelLocation) {
            BakedModel base = baseModel.bake(baker, baseModel, spriteGetter, state, modelLocation, true);
            // 【CR85c】minimal：只挂一个 cosmic mask 层，完全照寰宇支配之剑的 base + mask 结构。
            if (minimal) {
                try {
                    // 【CR85d】minimal 也要喂星图集 UV；否则 cu* 还是默认值 ⇒ 星空层采样错位/花屏。
                    feedCosmicUvs(spriteGetter);
                    if (!layers.isEmpty()) {
                        TextureAtlasSprite sprite = spriteGetter.apply(
                                new Material(InventoryMenu.BLOCK_ATLAS, layers.get(0)));
                        List<BakedQuad> quads = buildQuads(sprite, 0, state, modelLocation);
                        if (quads != null && !quads.isEmpty()) {
                            List<BakedModel> extras = new ArrayList<>(1);
                            extras.add(new BaneCosmicModel.PassModel(quads,
                                    BaneCosmicShaders::cosmic, "cosmic", base));
                            TerminalBaneMod.LOGGER.info("[TerminalBane] 2D cosmic 模型：base + mask（1 层）");
                            return new BaneCosmicModel(base, extras);
                        }
                    }
                } catch (Throwable t) {
                    TerminalBaneMod.LOGGER.warn("[TerminalBane] 2D cosmic mask 构建失败：{}", t.toString());
                }
                return base;
            }
            try {
                List<BakedModel> extras = new ArrayList<>(layers.size() + 1);
                List<BakedQuad> glowQuads = null; // 第31轮修70：闪电层复用辉光层的几何
                // 【修247】neo 剑体分支已砍（cosmic_neo 死重）；星图集 UV 计算**只留一份**（CR85 收口）
                // 【第32轮修79】10 张星图集的 UV 矩形（float[40]）——供“仿它家”的星空层取样
                // （与 neo 无关：json 里有 cosmic0..9 贴图键就算，星图集会被 stitch 进 atlas）
                // 【CR85e · 去重】原来这里与 feedCosmicUvs() 是**同一段逻辑抄了两份**（含一个裸空 catch）；
                //   现在只调那一份：少 24 行、少一个吞异常点，日志/行为不变。
                feedCosmicUvs(spriteGetter);
                for (int i = 0; i < layers.size(); i++) {
                    TextureAtlasSprite sprite = spriteGetter.apply(new Material(InventoryMenu.BLOCK_ATLAS, layers.get(i)));
                    if (sprite == null) {
                        continue;
                    }
                    List<BakedQuad> quads = buildQuads(sprite, i, state, modelLocation);
                    if (quads.isEmpty()) {
                        continue;
                    }
                    boolean glowPass = i == 0;
                    if (glowPass) {
                        glowQuads = quads;
                    }
                    extras.add(new BaneCosmicModel.PassModel(quads,
                            glowPass ? BaneCosmicShaders::glow : BaneCosmicShaders::cosmic,
                            glowPass ? "glow" : "cosmic", base));
                }
                // 【第31轮修75】剑身深空底：把剑体本身画成星空（排在最前，先铺底）
                if (glowQuads != null) {
                    extras.add(0, new BaneCosmicModel.PassModel(glowQuads,
                            BaneCosmicShaders::space, "space", base));
                }
                // 【CR85b】星尘底图：alpha 轮廓与原版完全一致；starSwordSkin 开时**替代** base（避免 z-fighting）
                if (starTexture != null) {
                    try {
                        TextureAtlasSprite starSprite = spriteGetter.apply(
                                new Material(InventoryMenu.BLOCK_ATLAS, starTexture));
                        if (starSprite != null) {
                            List<BakedQuad> starQuads = buildQuads(starSprite, 3, state, modelLocation);
                            if (!starQuads.isEmpty()) {
                                extras.add(0, new BaneCosmicModel.PassModel(starQuads,
                                        () -> RenderType.entityCutoutNoCull(InventoryMenu.BLOCK_ATLAS),
                                        "star", base));
                            }
                        }
                    } catch (Throwable t) {
                        TerminalBaneMod.LOGGER.warn("[TerminalBane] 星尘剑贴图层构建失败：{}", t.toString());
                    }
                }
                // 【第31轮修70】剑身闪电：用辉光层的几何 + 闪电 RenderType（电弧由 shader 算）
                // 【第31轮修73】这里**不能再查 readyLightning()** —— 模型烘焙发生在着色器注册之前，
                // 那样这一层永远加不上（日志实证：extras=2）。RenderType 由 supplier 惰性解析，
                // 着色器没就绪时 getRenderTypes() 返回空 ⇒ 只是这一层不画，安全。
                // 【第32轮修78】闪电几何优先用新剑体（baseQuads），没有再回退旧辉光层
                List<BakedQuad> boltQuads = glowQuads;
                if (lightning && boltQuads != null) {
                    extras.add(new BaneCosmicModel.PassModel(boltQuads,
                            BaneCosmicShaders::lightning, "lightning", base));
                }
                if (!extras.isEmpty()) {
                    // 【第32轮修80】按**实际层名**打日志（旧文案写死「neo 星空 / 剑身闪电 / 旧：…」，与实际层序不符）
                    StringBuilder kinds = new StringBuilder();
                    for (BakedModel m : extras) {
                        if (m instanceof BaneCosmicModel.PassModel) {
                            if (kinds.length() > 0) {
                                kinds.append(" / ");
                            }
                            kinds.append(((BaneCosmicModel.PassModel) m).kind());
                        }
                    }
                    TerminalBaneMod.LOGGER.info("[TerminalBane] 剑附加渲染层已构建：{} 层（{}）", extras.size(), kinds);
                    return new BaneCosmicModel(base, extras);
                }
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 剑附加渲染层为空（贴图未取到？），退回原版模型");
            } catch (Throwable t) {
                TerminalBaneMod.LOGGER.warn("[TerminalBane] 剑的附加渲染层构建失败，回退原版模型：{}", t.toString());
            }
            return base;
        }

        /** 【CR85d】把 10 张星图集的 UV 矩形喂给 bane_cosmic 的 cu* uniforms。 */
        private void feedCosmicUvs(Function<Material, TextureAtlasSprite> spriteGetter) {
            if (neoTextures.isEmpty()) {
                return;
            }
            try {
                float[] uvs = new float[40];
                for (int i = 0; i < 10; i++) {
                    ResourceLocation rl = i < neoTextures.size()
                            ? neoTextures.get(i)
                            : new ResourceLocation(TerminalBaneMod.MODID, "item/misc/cosmic_" + i);
                    TextureAtlasSprite s = spriteGetter.apply(new Material(InventoryMenu.BLOCK_ATLAS, rl));
                    if (s == null) {
                        return;
                    }
                    uvs[i * 4] = s.getU0();
                    uvs[i * 4 + 1] = s.getU1();
                    uvs[i * 4 + 2] = s.getV0();
                    uvs[i * 4 + 3] = s.getV1();
                }
                BaneCosmicShaders.setCosmicUvs(uvs);
                TerminalBaneMod.LOGGER.info("[TerminalBane] 星图集 UV 已计算（10 张，2D minimal）");
            } catch (Throwable ignored) {
            }
        }

        /**
         * 用原版 {@link ItemModelGenerator#processFrames} 从贴图像素轮廓生成 quad（整面 + 侧边条），
         * 和原版生成物一模一样 —— 附魔光效/透明区域都不会跑出剑身。
         */
        private List<BakedQuad> buildQuads(TextureAtlasSprite sprite, int layerIndex,
                                           ModelState state, ResourceLocation modelLocation) {
            List<BlockElement> elements = ITEM_MODEL_GENERATOR.processFrames(layerIndex, "layer" + layerIndex, sprite.contents());
            List<BakedQuad> quads = new ArrayList<>(elements.size() * 2);
            for (BlockElement element : elements) {
                for (Map.Entry<Direction, BlockElementFace> entry : element.faces.entrySet()) {
                    quads.add(FACE_BAKERY.bakeQuad(element.from, element.to, entry.getValue(), sprite,
                            entry.getKey(), state, element.rotation, element.shade, modelLocation));
                }
            }
            return quads;
        }
    }
}