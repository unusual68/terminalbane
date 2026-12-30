package com.terminalbane.core;

/**
 * 【第32轮修156】“深层免删”共享判定（通用做法：外部防打击实现实体保护套的“段回调层”；加我们的来源判定）。
 *
 * <p>目标 = 我方玩家 / 受保护的剑掉落物；且“由第三方发起” → 拦截（取消这次摘除）。
 * 原版流程（如玩家捡起自己的剑）不受影响。
 */
public final class RemoveGuard {

    private RemoveGuard() {
    }

    /** 【第32轮修156】是否应拦截“这次摘除”（供段回调 / 实体回调 mixin 调用）。
     *  <p><b>【修626-CS22 · 2026-10-12】先判目标，再抓栈。</b>本方法此前是
     *  {@code return shouldGuardWithStack(o, snapshotStack())} —— **抓栈发生在目标判定之前**，
     *  而它被挂在 {@code EntityRemovedGuardMixin} / {@code SectionRemoveGuardPersistentMixin} /
     *  {@code SectionRemoveGuardTransientMixin} / {@code ServerCallbacksRemoveGuardMixin} 上
     *  （**实体每次离开区块段都会走**）⇒ 普通怪/掉落物/箭矢每次移除都白抓一个完整调用栈。
     *  <p>帧热点采样实证（2026-10-13 00:38 窗口）：{@code BaneModRegistry#snapshotStack}
     *  占服务端采样 3.3%+3.3%、客户端 3.0%，其上方帧就是 {@code Throwable#fillInStackTrace}
     *  / {@code StackTraceElement#initStackTraceElements}（即**造栈**本身）。
     *  <p>改法与 {@link #shouldGuardWithStack} 的注释承诺一致：**只有真目标才需要抓栈**。 */
    public static boolean shouldGuard(Object o) {
        if (!isGuardTarget(o)) {
            return false; // 非目标 ⇒ 零成本（普通实体不再抓栈）
        }
        return shouldGuardWithStack(o, BaneModRegistry.snapshotStack());
    }

    /**
     * 【修316】把「调用栈」作为参数传入的版本 —— 供**调用点桥**（HookBridge）使用。
     * <p>为什么必须这样：桥把调用点归一化成了 {@code HookBridge} 自己（栈顶只剩桥与判定类），
     * 但只要**在桥入口**就抓栈（那时真实调用者还在栈上），{@code fromThirdParty} 会跳过
     * {@code com.terminalbane.*} 的帧 ⇒ 近端第一帧仍是真实调用者 ⇒ 判据与原 mixin **等价**。
     * <p>成本控制：目标判定（{@link #isGuardTarget}）先跑，**只有真目标**才需要抓栈。
     */
    public static boolean shouldGuardWithStack(Object o, StackTraceElement[] stack) {
        try {
            if (!isGuardTarget(o)) {
                return false;
            }
            if (BaneModRegistry.fromThirdParty(stack)) {
                GuardEvents.reportThrottled("deeprm:" + System.identityHashCode(o),
                        "深层免删：拦截一次第三方摘除我方目标");
                return true;
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 【修316】“这次摘除的目标是不是我们要保的”（我方玩家 / 受保护剑掉落物 / 我方命名空间实体），
     * 且要求：反删开关开 ＋ 服务端侧（客户端侧另有对象守护）。
     * <p>**不含栈判定** ⇒ 桥拿它做**廉价前置过滤**：普通实体的移除/卸载路径完全不走抓栈。
     */
    public static boolean isGuardTarget(Object o) {
        try {
            // 【修626-BW】原为 "if (!<常量>) { … }" 的死块（常量恒真 ⇒ 永不执行），已移除
            if (!(o instanceof net.minecraft.world.entity.Entity e)) {
                return false;
            }
            try {
                if (e.level() != null && e.level().isClientSide()) {
                    return false; // 仅服务端主拦（客户端侧另有对象守护）
                }
            } catch (Throwable ignored) {
            }
            if (e instanceof net.minecraft.world.entity.player.Player) {
                return true;
            }
            if (e instanceof net.minecraft.world.entity.item.ItemEntity ie) {
                if (BaneConfig.swordDropGuard) {
                    try {
                        return ie.getItem().getItem() instanceof com.terminalbane.item.BaneSwordItem;
                    } catch (Throwable ignored) {
                    }
                }
                return false;
            }
            // 【P0-3】自家实体必须按 codeSource 判定；名字前缀可被对手冒名（会反过来保护对手）。
            return com.terminalbane.core.ClassOrigin.isSelfClass(e.getClass());
        } catch (Throwable ignored) {
            return false;
        }
    }
}