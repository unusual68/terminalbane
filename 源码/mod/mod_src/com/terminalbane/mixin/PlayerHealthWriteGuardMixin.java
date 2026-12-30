package com.terminalbane.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 【修906 · 补2】**写血面闸门**：外部来源把护体玩家的血写低 ⇒ 拒绝并回填。
 *
 * <p>原来读取层有截断（别人读我们永远是满血），但**写路径敞着**：反射写
 * {@code DATA_HEALTH}/{@code setHealth(0)} 立刻就能把我们写死（服务端读真值）。
 *
 * <p>判据：{@link com.terminalbane.core.DeathGuard#shouldBlockHealthWrite}（只拦"写低"，
 * 加血/持平放行；内部调用与正在清假人放行），回填由 {@code PlayerAnchor} 每 tick 的
 * {@code DeathGuard.tickRestore} 完成。
 */
@Mixin(value = LivingEntity.class, remap = false)
public class PlayerHealthWriteGuardMixin {

    @Inject(method = "m_21153_(F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$guardSetHealth(float value, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("PlayerHealthWriteGuardMixin#terminalbane$guardSetHealth")) {
            return;
        }
        Entity self = (Entity) (Object) this;
        if (com.terminalbane.core.DefensePolicy.blockHealthWrite(self, value)) {
            com.terminalbane.core.DeathGuard.noteHealthBlocked(self, value);
            ci.cancel();
        }
    }
}
