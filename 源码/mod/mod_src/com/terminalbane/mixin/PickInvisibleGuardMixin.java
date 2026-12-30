package com.terminalbane.mixin;

import com.terminalbane.client.ClientPickGuard;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修1125】**准星拾取闸**：{@code GameRenderer.pick} 结束后，把"不可见实体"从 {@code mc.hitResult} 里剔掉。
 *
 * <p>为什么选这个点（javap 反编译 srg 铁证，1.20.1）：
 * <pre>
 * public void m_109087_(float);          // = pick(partialTicks)，返回 void
 *   41: putfield Minecraft.f_91076_     // crosshairPickEntity = null
 *  320: invokestatic ProjectileUtil.m_37287_(... Predicate ...)
 *  459: putfield Minecraft.f_91076_     // 命中实体时写 crosshairPickEntity
 * </pre>
 * 原版每帧先清空、再按谓词（{@code !isSpectator && isPickable}）选实体。
 * 但那套谓词**不认识**"我方判定为幽灵/已摘除/模型隐藏"的副本 ⇒
 * 已摘掉的悦灵仍会被写回 {@code hitResult}，{@code Minecraft.startUseItem} 随即发
 * {@code ServerboundInteractPacket}，服务端查无此人再丢掉——玩家看到的就是"打没了还能右键打到"。
 *
 * <p>在 RETURN 处做事而不是改谓词，原因：
 * <ul>
 *   <li>谓词是 lambda，注入点不稳定；RETURN 是稳定边界；</li>
 *   <li>只需要处理"已经命中且确实不可见"的极少数帧，正常帧零开销。</li>
 * </ul>
 *
 * <p>剔掉之后**不是简单清空**：拿原命中点做一次方块 clip，把准星还给目标背后的方块
 * （贴着墙打幽灵时，右键仍然能正常开门/放方块），只有背后什么都没有时才置 null。
 *
 * <p>{@code require = 0}：注入点找不到时静默跳过，不制造启动崩溃；此时
 * {@code InteractInvisibleGuardMixin} 仍会在发包前兜住。
 */
@Mixin(value = GameRenderer.class, remap = false)
public class PickInvisibleGuardMixin {

    @Inject(method = "m_109087_(F)V", at = @At("RETURN"), remap = false, require = 0)
    private void terminalbane$dropInvisiblePick(float partialTicks, CallbackInfo ci) {
        try {
            if (!BaneConfig.pickInvisibleGuard) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) {
                return;
            }
            HitResult hr = mc.hitResult;
            if (!(hr instanceof EntityHitResult ehr)) {
                return;
            }
            Entity target = ehr.getEntity();
            if (target == null || !ClientPickGuard.invisible(target)) {
                return;
            }
            String why = ClientPickGuard.reasonOf(target);
            if (why == null) {
                return;
            }
            // 用原命中点重算方块：视线终点保持不变，只是把"实体"换成"它挡住的方块"。
            BlockHitResult block = null;
            try {
                Vec3 from = mc.player.getEyePosition(partialTicks);
                Vec3 to = ehr.getLocation();
                block = mc.level.clip(new ClipContext(from, to,
                        ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
            } catch (Throwable ignored) {
                /* 允许：方块重算失败 ⇒ 直接清空准星（比留在幽灵身上好） */
            }
            mc.hitResult = block;
            mc.crosshairPickEntity = null;
            ClientPickGuard.notePick(target, why);
        } catch (Throwable ignored) {
            /* 允许：本闸只做减法，异常时保留原版 pick 结果 */
        }
    }
}
