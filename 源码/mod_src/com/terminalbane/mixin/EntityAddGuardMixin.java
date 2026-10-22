package com.terminalbane.mixin;

import com.terminalbane.core.Suppressor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * **禁止"被我方压制中的实体"重新加入世界**（第31轮修38）。
 * <p>
 * 用途：目标被处决后由它自己的代码每 tick 重新 {@code addFreshEntity} 回来（实测能满血复活，
 * 单靠"移除 + 掏容器"永远追不上它）⇒ 在**入口**直接拒绝，它就只能消失。
 * <p>
 * 判据只看 **UUID 是否在压制名单里**（{@link Suppressor#isSuppressed(Entity)}），不看名字/不看类型 ⇒ 通用。
 * 压制期结束（默认 12 秒，赖皮目标会自动延长）后自动放行，不会长期干扰世界。
 * <p>
 * SRG 核对：{@code ServerLevel.m_7967_(Lnet/minecraft/world/entity/Entity;)Z} = {@code addFreshEntity} ✓、
 * {@code m_143334_(Lnet/minecraft/world/entity/Entity;)V} = 加入实体的底层入口 ✓（javap 实测）。
 */
@Mixin(value = ServerLevel.class, remap = false)
public class EntityAddGuardMixin {

    @Inject(method = "m_7967_(Lnet/minecraft/world/entity/Entity;)Z",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockAddFresh(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        if (!com.terminalbane.core.MixinGate.allow("EntityAddGuardMixin#terminalbane$blockAddFresh")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityAddGuardMixin#terminalbane$blockAddFresh");
        try {
            // 【车45DN · 修584】加入链取证（观测；不改行为）：2s 节流 + 仅第三方才记「谁在加」
            com.terminalbane.core.TracePoint.noteThirdParty("加入",
                    "实体=" + (entity == null ? "?" : entity.getClass().getSimpleName()),
                    "add", 2000L, com.terminalbane.core.TracePoint.JOIN);
            if (Suppressor.shouldReject(entity, "实体加入(addFreshEntity)")) {
                cir.setReturnValue(false);
            }
            // 【修626-AP · A】行为级追封：第三方**把实体重新加回来**是典型"复活/重建"行为
            //   ⇒ 把调用者投递给 agent（同一调用者 5 秒内 3 次 ⇒ 当场封它，不管它叫什么名字）。
            try {
                // 【接手轮 · 复核 P1-3】★热路径前置采样★：`thirdPartyCaller()` 内部是
                //   `new Throwable().getStackTrace()`（整栈抓取 + 遍历），而本方法在
                //   **每次 addFreshEntity** 上都会跑 ⇒ 生成/复活风暴时这是实打实的开销。
                //   加 250ms 采样：一秒最多 4 次抓栈，检测仍留（"同调用者 5 秒内 3 次"照样能攒到）。
                String caller626ap = com.terminalbane.core.TracePoint.sample("apAddFresh626", 250L)
                        ? com.terminalbane.core.SpillGate.thirdPartyCaller() : null;
                if (caller626ap != null && entity != null) {
                    String cls = null;
                    try {
                        cls = entity.getClass().getName();
                    } catch (Throwable ignored) {
                    }
                    // 【修626-AR · ①】**纯行为判据**：不看它属于哪个 mod、不看名字 ——
                    //   只要它在把**我们清掉/按住过的**实体加回来，就是"复活/重建"行为（我们的记录说了算）。
                    //   （原来还要求"来自点名对手命名空间" ⇒ 没被点名的 mod 就躲过了这条，现在去掉了。）
                    boolean suspicious = false;
                    try {
                        suspicious = com.terminalbane.core.StoreSentinel.shouldDrop(entity)
                                || com.terminalbane.core.TypePurge.typeBannedLoose(cls == null ? "" : cls);
                    } catch (Throwable ignored) {
                    }
                    if (suspicious) {
                        com.terminalbane.client.AgentBridge.noteBehavior(caller626ap, "把被清掉的实体加回来");
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "m_143334_(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockAddEntity(Entity entity, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("EntityAddGuardMixin#terminalbane$blockAddEntity")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityAddGuardMixin#terminalbane$blockAddEntity");
        try {
            if (Suppressor.shouldReject(entity, "实体加入(levelAdd)")) {
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
