package com.terminalbane.core;

/**
 * 【修314-B】插入闸门的**判定类**（mod 专属）。
 *
 * <p>为什么要单独一个类：{@code HookBridge} 是 **agent/mod 共用源码**（agent 用 {@code --release 8} 单独编译进
 * agent jar 作跳板）⇒ 它**不能引用 net.minecraft 类型**；而“拒收判定”需要 {@link Suppressor}（依赖原版类）。
 * ⇒ 把判定放这里，由 {@code HookBridge} 反射调用（问不到就当“不拦”）。
 *
 * <p>复刻的是被对手 coremod 拔掉的两个 mixin 的判据（{@code EntityLookupGuardMixin} /
 * {@code ClassInstanceMultiMapAddGuardMixin}）：名单内实体（{@link Suppressor#shouldReject}）⇒ 拒。
 */
public final class AddGuard {

    /** 桥拦截计数（与 HookBridge 内的计数并行记录，便于界面/日志对照）。 */
    private static long rejected = 0L;

    private AddGuard() {
    }

    /**
     * 该对象是否应当被“插入闸门”拒收。
     * <p>只对 {@code net.minecraft.world.entity.Entity} 生效（其余对象一律放行）；真玩家永不拦
     * （由 {@link Suppressor#shouldReject} 内部保证）。
     */
    public static boolean reject(Object o) {
        try {
            if (!(o instanceof net.minecraft.world.entity.Entity)) {
                return false;
            }
            net.minecraft.world.entity.Entity e = (net.minecraft.world.entity.Entity) o;
            // 【20261222 · P0-1/P0-3】统一隐藏态门：已 ERASED / 中和会话 / 灭绝类型 / 记名幽灵
            //   一律不许重新进入实体表；不再只靠 Suppressor 的压制名单。
            if (EntityReadFilter.isHiddenTarget(e)) {
                rejected++;
                return true;
            }
            // 【20261227 · C-D】统一处决点封禁预检：独立于 suppressKill，服务端判断在 KillSiteSeal 内；
            //   命中计 rejected 并直接拒收（不再进 Suppressor，避免同一目标重复计数）。
            try {
                if (KillSiteSeal.reject(e)) {
                    rejected++;
                    return true;
                }
            } catch (Throwable t) {
                SilentWatch.note("AddGuard.reject.killSite", t);
            }
            // 【20261227 · C-F】随身禁生场预检：所有经过 AddGuard 的实体加入入口都先问场。
            try {
                if (SpawnField.reject(e)) {
                    rejected++;
                    return true;
                }
            } catch (Throwable t) {
                SilentWatch.note("AddGuard.reject.spawnField", t);
            }
            boolean r = Suppressor.shouldReject(e, "桥·实体加入");
            if (r) {
                rejected++;
            }
            return r;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修316】移除链闸门①：{@code Entity.setRemoved(RemovalReason)} 的调用点桥判定。
     * <p>等价原 {@code EntityRemovedGuardMixin}：只有 {@code DISCARDED}（存在抹除）＋ 我方目标
     * ＋ 第三方发起 ⇒ 拦（桥不调原方法 = 实体不进移除态）。
     * <p>正常死亡 KILLED / 区块卸载 UNLOADED / 池化 REMOVED_TO_POOL 一律放行（与 mixin 同口径）。
     */
    public static boolean blockSetRemoved(Object entity, String reasonName) {
        try {
            if (entity instanceof net.minecraft.world.entity.Entity e
                    && ("KILLED".equals(reasonName) || "DISCARDED".equals(reasonName))
                    && FakeHolderWard.preventDetach(e)) return true;
            if (!"DISCARDED".equals(reasonName)) {
                return false;
            }
            if (!RemoveGuard.isGuardTarget(entity)) {
                return false; // 非目标 ⇒ 不抓栈（普通实体零成本）
            }
            boolean r = RemoveGuard.shouldGuardWithStack(entity, BaneModRegistry.snapshotStack());
            if (r) {
                rejected++;
            }
            return r;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修316】移除链闸门②：移除正门（{@code PersistentEntitySectionManager.removeEntity}）
     * 与实体表移除（{@code EntityLookup.remove}）的调用点桥判定。
     * <p>判据同上（我方目标 ＋ 第三方发起 ⇒ 拦）；非目标不抓栈。
     */
    public static boolean blockRemove(Object entity) {
        try {
            if (entity instanceof net.minecraft.world.entity.Entity e && FakeHolderWard.preventDetach(e)) return true;
            if (!RemoveGuard.isGuardTarget(entity)) {
                return false;
            }
            boolean r = RemoveGuard.shouldGuardWithStack(entity, BaneModRegistry.snapshotStack());
            if (r) {
                rejected++;
            }
            return r;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修326】渲染闸门计数（可视面/日志用）。 */
    private static long renders = 0L;

    /** 【修326】已拦下的“在案类型”渲染次数。 */
    public static long renderBlockedCount() {
        return renders;
    }

    /**
     * 【修326】渲染闸门：**在案类型**（{@code TypePurge} 清场名单未过期）⇒ **不画**。
     * <p>与「换空渲染器」等价，但走的是**调用点**（`EntityRenderer.m_7392_` 的调用点被换成桥）
     * ⇒ **完全不依赖 `EntityRenderDispatcher.renderers` 分发表** ⇒ 对手改表 / 换实例都绕不开。
     * <p>开关与换渲染器同一项：{@code rendererMute}。
     */
    public static boolean rejectRender(Object o) {
        try {
            if (!BaneConfig.rendererMute) {
                return false;
            }
            if (!(o instanceof net.minecraft.world.entity.Entity)) {
                return false;
            }
            boolean r = TypePurge.typeBanned(o.getClass().getName());
            if (r) {
                renders++;
            }
            return r;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 已拒收次数（界面/日志用）。 */
    public static long rejectedCount() {
        return rejected;
    }
}