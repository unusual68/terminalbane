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
            // 【20261222】写入者「类#方法」先喂给断源定位：自愈类实体被处决/收容时可当场装方法级哑火，不等 5 次阈值。
            String writer584 = com.terminalbane.core.TracePoint.noteThirdParty("加入",
                    "实体=" + (entity == null ? "?" : entity.getClass().getSimpleName()),
                    "add", 2000L, com.terminalbane.core.TracePoint.JOIN);
            if (writer584 != null && entity != null) {
                com.terminalbane.core.LifeSourceTrace.noteWriter(entity, writer584);
            }
            if (com.terminalbane.core.AddGuard.reject(entity)) {
                cir.setReturnValue(false);
            }
            // 【C-F】随身禁生场：场主周围命中已选类型的实体拒绝加入世界。
            if (com.terminalbane.core.SpawnField.reject(entity)) {
                cir.setReturnValue(false);
                return;
            }
            // 【修1133】持久化灭绝：落盘的类型名单命中即拒绝再次加入（默认关）。
            if (com.terminalbane.core.ExtinctionStore.isExtinct(entity)) {
                cir.setReturnValue(false);
            }
            // 【修687】固定生成点闸：第三方实体被"空投"到原点柱（对手模组的蛋固定生成在 (0,70+yOffset,0)）
            //   ⇒ 在**加入世界之前**拒绝（不 new、不换 UUID、不事后追杀）。
            if (com.terminalbane.core.AnchorSpawnGuard.shouldBlock(entity)) {
                com.terminalbane.core.AnchorSpawnGuard.noteBlocked(entity);
                cir.setReturnValue(false);
                return;
            }
            // 【修626-AP · A】行为级追封：第三方**把实体重新加回来**是典型"复活/重建"行为
            //   ⇒ 把调用者投递给 agent（同一调用者 5 秒内 3 次 ⇒ 当场封它，不管它叫什么名字）。
            try {
                // 【接手轮 · 复核 P1-3】★热路径前置采样★：`外部模组Caller()` 内部是
                //   `new Throwable().getStackTrace()`（整栈抓取 + 遍历），而本方法在
                //   **每次 addFreshEntity** 上都会跑 ⇒ 生成/复活风暴时这是实打实的开销。
                //   加 250ms 采样：一秒最多 4 次抓栈，检测仍留（"同调用者 5 秒内 3 次"照样能攒到）。
                String caller626ap = com.terminalbane.core.TracePoint.sample("apAddFresh626", 250L)
                        ? com.terminalbane.core.SpillGate.thirdPartyCaller() : null;
                if (caller626ap != null && entity != null) {
                    String cls = null;
                    try {
                        cls = entity.getClass().getName();
                    } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityAddGuardMixin#1", ignored);}
                    // 【修626-AR · ①】**纯行为判据**：不看它属于哪个 mod、不看名字 ——
                    //   只要它在把**我们清掉/按住过的**实体加回来，就是"复活/重建"行为（我们的记录说了算）。
                    //   （原来还要求"来自点名对手命名空间" ⇒ 没被点名的 mod 就躲过了这条，现在去掉了。）
                    boolean suspicious = false;
                    try {
                        suspicious = com.terminalbane.core.StoreSentinel.shouldDrop(entity)
                                || com.terminalbane.core.TypePurge.typeBannedLoose(cls == null ? "" : cls);
                    } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityAddGuardMixin#2", ignored);}
                    if (suspicious) {
                        com.terminalbane.client.AgentBridge.noteBehavior(caller626ap, "把被清掉的实体加回来");
                    }
                }
            } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityAddGuardMixin#3", ignored);}
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityAddGuardMixin#4", ignored);}
    }

    @Inject(method = "m_143334_(Lnet/minecraft/world/entity/Entity;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$blockAddEntity(Entity entity, CallbackInfo ci) {
        if (!com.terminalbane.core.MixinGate.allow("EntityAddGuardMixin#terminalbane$blockAddEntity")) {
            return;
        }
        com.terminalbane.core.AppliedMark.hit("EntityAddGuardMixin#terminalbane$blockAddEntity");
        try {
            if (com.terminalbane.core.AddGuard.reject(entity)) {
                ci.cancel();
            }
            // 【C-F】随身禁生场：底层加入入口同样拒绝。
            if (com.terminalbane.core.SpawnField.reject(entity)) {
                ci.cancel();
                return;
            }
            // 【修1133】持久化灭绝（底层加入入口也挡）。
            if (com.terminalbane.core.ExtinctionStore.isExtinct(entity)) {
                ci.cancel();
            }
            // 【修687】同上：底层加入入口也挡（有的 mod 绕开 addFreshEntity 走 levelAdd）
            if (com.terminalbane.core.AnchorSpawnGuard.shouldBlock(entity)) {
                com.terminalbane.core.AnchorSpawnGuard.noteBlocked(entity);
                ci.cancel();
                return;
            }
        } catch (Throwable ignored) { com.terminalbane.core.SilentWatch.note("mixin:EntityAddGuardMixin#5", ignored);}
    }
}
