package com.terminalbane.mixin;

import com.terminalbane.core.AppliedMark;
import com.terminalbane.core.MixinGate;
import com.terminalbane.core.SilentWatch;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 【稳定性护栏 · 寻路空指针】PathNavigation.trimPath/moveTo 并发置空 {@code path} 导致
 * {@code trimPath(PathNavigation.java:346)} / {@code moveTo(PathNavigation.java:180)} NPE 崩服。
 *
 * <p>现场（2026-12-20 16:51 服务端 crash）：实体加入全返回/拆守护流程时，另一线程把路径清空，
 * 服务端线程的 MeleeAttackGoal 正好在 moveTo → trimPath 之间读到 null。判据只看 Path 是否为 null，
 * 不针对任何模组；正常寻路行为完全保持原版语义。
 *
 * <p>做法：在 HEAD 注入并取消原方法，内部用局部变量 {@code p} 固化 path，后续所有节点读取只走 p；
 * 并发置空最多让本次寻路返回 false，不再把服务端线程炸崩。gate 关闭时不 cancel，回到原版。
 */
@Mixin(value = PathNavigation.class, remap = false, priority = 15000)
public abstract class PathNavigationNullGuardMixin {

    /** SRG 字段名（remap=false，运行期 srg 环境）。 */
    @Shadow @Final protected Level f_26495_;
    @Shadow protected Path f_26496_;
    @Shadow protected double f_26497_;
    @Shadow protected int f_26498_;
    @Shadow protected int f_26499_;
    @Shadow protected Vec3 f_26500_;

    @Shadow protected abstract Vec3 m_7475_();

    @Shadow protected abstract void m_6804_();

    @Shadow public abstract boolean m_26571_();

    @Inject(method = "m_6804_()V", at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$trimPathNullGuard(CallbackInfo ci) {
        if (!MixinGate.allow("PathNavigationNullGuardMixin#terminalbane$trimPathNullGuard")) {
            return;
        }
        try {
            AppliedMark.hit("PathNavigationNullGuardMixin#terminalbane$trimPathNullGuard");
            final Path p = this.f_26496_;
            if (p == null || this.f_26495_ == null) {
                ci.cancel();
                return;
            }
            final int count = p.getNodeCount();
            for (int i = 0; i < count; ++i) {
                final Node node = p.getNode(i);
                if (node == null) {
                    continue;
                }
                final Node next = (i + 1 < count) ? p.getNode(i + 1) : null;
                final BlockState state = this.f_26495_.getBlockState(new BlockPos(node.x, node.y, node.z));
                if (state.is(BlockTags.CAULDRONS)) {
                    p.replaceNode(i, node.cloneAndMove(node.x, node.y + 1, node.z));
                    if (next != null && node.y >= next.y) {
                        p.replaceNode(i + 1, node.cloneAndMove(next.x, node.y + 1, next.z));
                    }
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("PathNavigationNullGuardMixin#trimPath", t);
        } finally {
            // 只要本护栏接管，就不能回落到可能再次 NPE 的原版方法
            ci.cancel();
        }
    }

    @Inject(method = "m_26536_(Lnet/minecraft/world/level/pathfinder/Path;D)Z",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void terminalbane$moveToNullGuard(Path path, double speed, CallbackInfoReturnable<Boolean> cir) {
        if (!MixinGate.allow("PathNavigationNullGuardMixin#terminalbane$moveToNullGuard")) {
            return;
        }
        try {
            AppliedMark.hit("PathNavigationNullGuardMixin#terminalbane$moveToNullGuard");
            if (path == null) {
                this.f_26496_ = null;
                cir.setReturnValue(Boolean.FALSE);
                return;
            }
            if (!path.sameAs(this.f_26496_)) {
                this.f_26496_ = path;
            }
            final Path current = this.f_26496_;
            // 保留子类对 isDone() 的覆盖语义：并发把 path 清空最多让这里返回 false，不再炸服。
            if (current == null || this.m_26571_()) {
                cir.setReturnValue(Boolean.FALSE);
                return;
            }
            this.m_6804_();
            final Path after = this.f_26496_;
            if (after == null || after.getNodeCount() <= 0) {
                cir.setReturnValue(Boolean.FALSE);
                return;
            }
            this.f_26497_ = speed;
            final Vec3 pos = this.m_7475_();
            this.f_26499_ = this.f_26498_;
            this.f_26500_ = pos;
            cir.setReturnValue(Boolean.TRUE);
        } catch (Throwable t) {
            SilentWatch.note("PathNavigationNullGuardMixin#moveTo", t);
            try {
                cir.setReturnValue(Boolean.FALSE);
            } catch (Throwable ignored) {
            }
        }
    }
}
