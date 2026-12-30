package com.terminalbane.core;

/**
 * 【接手轮 · 复核 P2-5】**重入标记**（线程级）。
 *
 * <p>要治的病：有两个混入在"拦下一次非法写"之后会**自己去改动世界**（例如
 * {@code SynchedEntityDataGuardMixin} 调 {@code inventoryMenu.sendAllDataToRemote()} 重推真实状态、
 * {@code LivingEntityHealthGateMixin} 调 {@code ItemQuarantine.purgeFrom(...)} 清脏物）——
 * 这些"修复动作"本身又会触发同一批 {@code set} 调用 ⇒ **再次进入同一个守卫**：
 * 轻则重复判定/重复记账，重则把修复动作自己也拦掉（修不好）。
 *
 * <p>用法：把"修复动作"包进 {@code try { Reentry.enter(); ... } finally { Reentry.exit(); }}，
 * 并在守卫入口写 {@code if (Reentry.inside()) return;}（放行我们自己触发的嵌套调用）。
 *
 * <p>为什么用 {@link ThreadLocal}：守卫分布在服务端/客户端两条线程上，标记必须按线程隔离。
 */
public final class Reentry {

    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    private Reentry() {
    }

    /** 当前线程是否处于"我方修复动作"内部。 */
    public static boolean inside() {
        try {
            return DEPTH.get()[0] > 0;
        } catch (Throwable t) {
            /* 允许：判据异常时按"不在内部"处理（与旧行为一致） */
            return false;
        }
    }

    /** 进入（可嵌套）。 */
    public static void enter() {
        // 【修693】调用者闸：只允许我方类，或“确实注入了的原版目标类里的 mixin handler”。
        //   mixin 合并后直接调用者帧是 LivingEntity/SynchedEntityData（方法名带 terminalbane$/handler$），
        //   不能只按包名认；第三方也不能给已加载的原版类加方法。
        if (!CallerGuard.isInternalOrMixinHandler()) {
            CallerGuard.report("Reentry.enter", "外部进入修复放行态");
            return;
        }
        try {
            DEPTH.get()[0]++;
        } catch (Throwable t) {
            /* 允许：标记失败不影响修复动作本身 */
        }
    }

    /** 退出（可嵌套）。 */
    public static void exit() {
        try {
            int[] d = DEPTH.get();
            if (d[0] > 0) {
                d[0]--;
            }
        } catch (Throwable t) {
            /* 允许：标记失败不影响主流程 */
        }
    }
}
