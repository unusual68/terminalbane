package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;

/**
 * 【第32轮修115】「元设定权柄」的第一人称自定义手部变换：
 * 蓄力（按住右键）时把剑**举到面前**——像举盾格挡那样（防砍姿态）。
 * <p>
 * 走的是 Forge 官方钩子 {@link IClientItemExtensions#applyForgeHandTransform}：
 * 返回 true = 跳过原版分支、按我们改过的 pose 渲染（手 + 剑一起动，与"拉弓举弓"同机制）。
 * <p>
 * 背景（源码实锤）：原版第一人称里 {@code UseAnim.BLOCK} 的 case 与 NONE 完全一样
 * （只做了一次 {@code applyItemArmTransform}），所以只返回 BLOCK 姿态不会"举剑"——
 * 必须在这里自己把 pose 举起来。
 */
public class BaneSwordClientExtensions implements IClientItemExtensions {

    /** 单例：由 {@code BaneSwordItem.getRenderPropertiesInternal()} 挂到物品上（1.20.1 的官方挂接点）。 */
    private static final BaneSwordClientExtensions INSTANCE = new BaneSwordClientExtensions();

    public static BaneSwordClientExtensions get() {
        return INSTANCE;
    }

    /**
     * 【第32轮修118】每个玩家的「举剑进度」平滑值（0..1）。
     * <p>入口（按下蓄力）与出口（松手）都从这张表平滑过渡——动作连贯、不再跳变。
     * 完全归零后会被移除（不积累）。
     */
    private static final java.util.Map<java.util.UUID, Float> RAISE = new java.util.concurrent.ConcurrentHashMap<>();

    /** 每帧进度步进（约 0.25~0.5 秒走完全程；随帧率略变，观感均匀）。 */
    private static final float RAISE_STEP = 0.07f;
    /** 【第32轮修135】弹刀脉冲起始时刻（ms）——「永爱式防砍」：被格挡时剑向上猛挑一下。 */
    private static final java.util.Map<java.util.UUID, Long> PARRY = new java.util.concurrent.ConcurrentHashMap<>();
    /** 【第32轮修135】上一帧的 swingProcess（用于捕捉「被挥手」的边沿）。 */
    private static final java.util.Map<java.util.UUID, Float> PREV_SWING = new java.util.concurrent.ConcurrentHashMap<>();
    /** 【第32轮修135】弹刀脉冲时长（ms）。 */
    private static final long PARRY_MS = 450L;

    /** 【第32轮修144】「永爱之刃」3D刀模型渲染器（TEISR）——懒加载单例（构造需 mc 已初始化）。 */
    private static net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer CUSTOM_RENDERER;
    /** 【第32轮修185】渲染诊断（每会话一次）：定位 3D 刀是否挂载。 */
    private static boolean TEISR_LOGGED;

    /**
     * 【第32轮修144】接管物品渲染：改画「永爱之刃」的3D刀模型（blade.obj，完全换造型）。
     * <p>=原版贴图模型不再渲染，转由 {@link BaneBladeTEISR} 逐面渲染 OBJ；
     * 关掉开关（bladeObjModel=false）时返回 null → 回退原版渲染。
     * <p>注意：applyForgeHandTransform 仍会先于本渲染被调用 —— 调好的"手位 / 举剑到中央"全部保留。
     */
    @Override
    public net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer getCustomRenderer() {
        try {
            if (!BaneConfig.bladeObjModel) {
                if (!TEISR_LOGGED) {
                    TEISR_LOGGED = true;
                    com.terminalbane.TerminalBaneMod.LOGGER.info("[3D刀] 未启用：bladeObjModel=false（回退贴图）");
                }
                return null;
            }
            if (CUSTOM_RENDERER == null) {
                CUSTOM_RENDERER = new BaneBladeTEISR();
            }
            if (!TEISR_LOGGED) {
                TEISR_LOGGED = true;
                com.terminalbane.TerminalBaneMod.LOGGER.info("[3D刀] 已启用：TEISR 挂载成功");
            }
            return CUSTOM_RENDERER;
        } catch (Throwable t) {
            if (!TEISR_LOGGED) {
                TEISR_LOGGED = true;
                com.terminalbane.TerminalBaneMod.LOGGER.info("[3D刀] 启用失败：" + t);
            }
            return null;
        }
    }

    @Override
    public boolean applyForgeHandTransform(PoseStack pose, LocalPlayer player, HumanoidArm arm, ItemStack stack,
                                           float partialTick, float equipProcess, float swingProcess) {
        try {
            if (!BaneConfig.swordStall || player == null || !BaneConfig.swordBlockAnim) {
                // 【第32轮修171】“防砍动画”关闭 → 直接归还原版渲染（格挡机制不受影响）
                return false;
            }
            java.util.UUID id = player.getUUID();
            // —— 目标进度：蓄力中使用 = 渐入到 1；其余 = 回落到 0 ——
            boolean using = player.isUsingItem()
                    && player.getUsedItemHand() == (player.getMainArm() == arm
                            ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND)
                    && ItemStack.matches(player.getUseItem(), stack)
                    && player.getUseItemRemainingTicks() > 0;
            float target = 0.0f;
            if (using) {
                int used = stack.getUseDuration() - player.getUseItemRemainingTicks();
                if (used >= 2) {
                    target = Mth.clamp((used - 1) / 8.0f, 0.0f, 1.0f);
                }
            }
            // —— 平滑跟随（入口/出口都从这里过渡，动作连贯）——
            float cur = RAISE.getOrDefault(id, 0.0f);
            float delta = target - cur;
            if (delta != 0.0f) {
                float step = Math.min(Math.abs(delta), RAISE_STEP);
                cur += Math.signum(delta) * step;
            }
            if (cur <= 0.01f && target <= 0.0f) {
                RAISE.remove(id);
                PREV_SWING.remove(id);
                return false; // 完全归零 → 归还给原版渲染（无任何跳变）
            }
            RAISE.put(id, cur);
            // —— 【第32轮修135】弹刀脉冲：「永爱式防砍」的被击演出 ——
            // 原理：服务端格挡成功时会广播一次挥手（swing）；这里捕捉 swingProcess「由静到动」的
            // 边沿 → 触发约 0.45 秒的「弹刀」动画（剑向上猛挑一下再回落）。零自定义网络。
            long nowMs = TrustedClock.monoMillis();
            if (!BaneConfig.swordParryPulse) {
                PARRY.remove(id); // 【第32轮修183】弹刀开关关闭 → 不触发
            }
            try {
                float prevSwing = PREV_SWING.getOrDefault(id, 0.0f);
                if (BaneConfig.swordParryPulse && cur > 0.35f && prevSwing < 0.10f && swingProcess > 0.10f) {
                    long last = PARRY.getOrDefault(id, 0L);
                    if (nowMs - last > PARRY_MS + 100L) {
                        PARRY.put(id, nowMs);
                    }
                }
                if (cur > 0.01f) {
                    PREV_SWING.put(id, swingProcess);
                }
            } catch (Throwable ignored) {
            }
            float parry = 0.0f;
            Long parryStart = BaneConfig.swordParryPulse ? PARRY.get(id) : null;
            if (parryStart != null) {
                long dt = nowMs - parryStart;
                if (dt >= 0L && dt < PARRY_MS) {
                    parry = (float) Math.sin(Math.PI * (dt / (double) PARRY_MS)); // 先升后降的脉冲
                } else if (dt >= PARRY_MS) {
                    PARRY.remove(id);
                }
            }
            // —— 应用姿态：【第32轮修121】平衡版"格挡举剑" ——
            // 修120 照抄 ArcaneVortex 后用户反馈两点：①"剑会向摄像机靠近"（它家 z 前移 0.60 太怼脸）；
            // ②"防砍动画没有"（它家几乎不转角度 = 挺剑，格挡读感弱）。
            // 本版：只近 0.18（不怼脸）+ 明确的格挡角度（斜挡 + 前倾 + 内收）——既有"防"的读感、又不夸张。
            // 位置目标 ≈ x0.38 / y-0.38 / z-0.54；剑斜挡在身前、剑尖朝左上。
            int side = arm == HumanoidArm.RIGHT ? 1 : -1;
            float baseY = -0.52f + equipProcess * -0.6f;
            // 1) 收放、微抬、退远些（全部乘平滑值 cur）
            // 【第32轮修142】"按永爱之刃的比例"改为**真·模型层**处理（贴图逐帧压窄——见 textures/item/）
            // —— 撤掉渲染层的压窄（scale），只保留：中央 + 退远。
            pose.translate(side * (0.56f - 0.56f * cur),
                    baseY + 0.08f * cur,
                    -0.72f - 0.30f * cur);
            // 2) 瞄准旋转：前倾 + 转侧 + 指向准心
            // 【第32轮修134】"做错了"（Z88 横躺）→ Z 88° → 78°（回到"竖直微斜"形状，远离横躺区）
            pose.mulPose(Axis.XP.rotationDegrees(-26.0f * cur));
            pose.mulPose(Axis.YP.rotationDegrees(side * 48.0f * cur));
            pose.mulPose(Axis.ZP.rotationDegrees(side * 78.0f * cur));
            // 3) 【第32轮修135】弹刀叠加：向上猛挑 + 微微外翻（「当」的一下把攻击弹开）
            if (parry > 0.0f) {
                float p = parry * cur;
                pose.translate(0.0f, 0.16f * p, 0.05f * p);
                pose.mulPose(Axis.XP.rotationDegrees(-20.0f * p));
                pose.mulPose(Axis.ZP.rotationDegrees(side * -12.0f * p));
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}