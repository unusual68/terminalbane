package com.terminalbane.client.cosmic;

import com.terminalbane.TerminalBaneMod;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * 把**原版生成的剑模型**包一层（第30轮）：
 * <ul>
 *   <li>pass 1 = 原版模型（layer0 剑体，原版 cutout 渲染）；</li>
 *   <li>pass 2 = 辉光层（{@code bane_glow} 着色器，半透明混合）；</li>
 *   <li>pass 3 = 星空层（{@code bane_cosmic} 着色器，附加混合）。</li>
 * </ul>
 * 附加层的几何体由 {@link BaneCosmicLoader} 用 {@code ItemModelGenerator#processFrames} 从各自贴图
 * 的像素轮廓生成（和原版生成物一模一样的“整面 + 侧边条”），所以：
 * <ul>
 *   <li>不会在透明区域多画方块（不会出现“方形光斑”）；</li>
 *   <li>附魔光效（glint）只会落在剑身上；</li>
 *   <li>贴图动画（.mcmeta）照常播放 —— 附加层用的是同一张动画精灵。</li>
 * </ul>
 */
public final class BaneCosmicModel implements BakedModel {

    private final BakedModel base;
    private final List<BakedModel> extras;
    private static boolean loggedOnce;
    /** 【CR85q】附加层“真的被提交去画”的次数（每次 getRenderTypes 命中一次 +1）。
     *  <p>用来区分两种“星空层看不见”：① 根本没提交（模型/pass 链断）② 提交了但画出来是空的
     *  （着色器/纹理问题）。每 10 秒随 D14 摘要打一行。 */
    private static final java.util.concurrent.atomic.AtomicLong SUBMITTED =
            new java.util.concurrent.atomic.AtomicLong();

    public static long submitted() {
        return SUBMITTED.get();
    }

    public BaneCosmicModel(BakedModel base, List<BakedModel> extras) {
        this.base = base;
        this.extras = extras;
    }

    // ------------------------------------------------------------------ Forge 多 pass 入口

    @Override
    public List<BakedModel> getRenderPasses(ItemStack stack, boolean fabulous) {
        try {
            if (!loggedOnce) {
                loggedOnce = true;
                TerminalBaneMod.LOGGER.info("[TerminalBane] 剑渲染 pass 决策：extras={} | fancySword={} | swordSpace={} | 着色器就绪={}",
                        extras.size(), BaneConfig.fancySword, BaneConfig.swordSpace, BaneCosmicShaders.ready());
            }
            // 【2026-10-26 CR88l】space 层有自己的开关 swordSpace；不能因为 fancySword=false
            //   把「剑身星空底」也一起关掉（用户配置：fancySword=false、swordSpace=true）。
            boolean anyEnabled = false;
            for (BakedModel extra : extras) {
                if (extra instanceof PassModel pm && pm.enabled()
                        && (BaneConfig.fancySword || "space".equals(pm.kind()))) {
                    anyEnabled = true;
                    break;
                }
            }
            if (!extras.isEmpty() && BaneCosmicShaders.ready() && anyEnabled) {
                List<BakedModel> list = new ArrayList<>(1 + extras.size());
                // 【CR85b】starSwordSkin 开 ⇒ 星尘底图**替代** base（同轮廓、同位置，避免 z-fighting）
                boolean star = false;
                for (BakedModel extra : extras) {
                    if (extra instanceof PassModel pm && "star".equals(pm.kind()) && pm.enabled()) {
                        star = true;
                        break;
                    }
                }
                if (!star) {
                    list.add(base);
                }
                for (BakedModel extra : extras) {
                    // 【第31轮修70】闪电层按开关挂
                    if (extra instanceof PassModel pm) {
                        if (!pm.enabled()) {
                            continue;
                        }
                        // fancySword=false 时只保留 space；glow/cosmic 仍按华丽层总闸关闭。
                        if (!BaneConfig.fancySword && !"space".equals(pm.kind())) {
                            continue;
                        }
                    }
                    list.add(extra);
                }
                return list;
            }
        } catch (Throwable ignored) {
        }
        return List.of(base);
    }

    // ------------------------------------------------------------------ 其余全部委托原版模型

    @Override
    public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource rand) {
        return base.getQuads(state, side, rand);
    }

    @Override
    public boolean useAmbientOcclusion() {
        return base.useAmbientOcclusion();
    }

    @Override
    public boolean isGui3d() {
        return base.isGui3d();
    }

    @Override
    public boolean usesBlockLight() {
        return base.usesBlockLight();
    }

    @Override
    public boolean isCustomRenderer() {
        return base.isCustomRenderer();
    }

    @Override
    public TextureAtlasSprite getParticleIcon() {
        return base.getParticleIcon();
    }

    @Override
    public ItemTransforms getTransforms() {
        return base.getTransforms();
    }

    @Override
    public ItemOverrides getOverrides() {
        return base.getOverrides();
    }

    // ------------------------------------------------------------------ 附加 pass 模型

    /** 只带“固定几何 + 指定 RenderType”的极简 pass 模型。 */
    static final class PassModel implements BakedModel {

        private final List<BakedQuad> quads;
        private final Supplier<RenderType> renderType;
        private final BakedModel template;
        private final String kind;

        PassModel(List<BakedQuad> quads, Supplier<RenderType> renderType, String kind, BakedModel template) {
            this.quads = quads;
            this.renderType = renderType;
            this.kind = kind;
            this.template = template;
        }

        /** 【第31轮修70】这一层当前是否要画。 */
        boolean enabled() {
            if ("lightning".equals(kind)) {
                return BaneConfig.swordLightning;
            }
            if ("space".equals(kind)) {
                return BaneConfig.swordSpace; // 【第31轮修75】深空底开关
            }
            if ("star".equals(kind)) {
                return BaneConfig.starSwordSkin; // 【CR85b】星尘底图开关
            }
            if ("neo".equals(kind)) {
                return BaneConfig.swordSpace; // 【第32轮修78】剑身星空（cosmic_neo）复用同一个开关
            }
            return true;
        }
        /** 【第32轮修80】层名（供 loader 打日志用：之前日志文案写死了「neo 星空 / …」，与实际层序不符，容易误判）。 */
        String kind() {
            return kind;
        }

        @Override
        public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource rand) {
            // 与原版 SimpleBakedModel 一致：无 cullface 的 quad 只在 side == null 时返回（渲染一次）
            return side == null ? quads : Collections.emptyList();
        }

        @Override
        public List<RenderType> getRenderTypes(ItemStack stack, boolean fabulous) {
            try {
                SUBMITTED.incrementAndGet(); // 【CR85q】提交计数（诊断用，不影响渲染）
                RenderType type = renderType.get();
                if (type != null) {
                    return List.of(type);
                }
            } catch (Throwable ignored) {
            }
            return Collections.emptyList();
        }

        @Override
        public List<BakedModel> getRenderPasses(ItemStack stack, boolean fabulous) {
            return List.of(this);
        }

        @Override
        public boolean useAmbientOcclusion() {
            return false;
        }

        @Override
        public boolean isGui3d() {
            return template.isGui3d();
        }

        @Override
        public boolean usesBlockLight() {
            return template.usesBlockLight();
        }

        @Override
        public boolean isCustomRenderer() {
            return false;
        }

        @Override
        public TextureAtlasSprite getParticleIcon() {
            return template.getParticleIcon();
        }

        @Override
        public ItemTransforms getTransforms() {
            return template.getTransforms();
        }

        @Override
        public ItemOverrides getOverrides() {
            return ItemOverrides.EMPTY;
        }
    }
}