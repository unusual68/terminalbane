package com.terminalbane.core;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityInLevelCallback;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261226 · 学 某外部实现 的类级删除契约】**删除面在「类层」接管**：自家实体直接 override
 * {@code setRemoved}，{@code ServerPlayer} 由 {@code ServerPlayerRemovalSuperMixin} 声明同名方法软覆写。
 *
 * <p><b>为什么需要</b>：以前所有移除闸都是 {@code Entity.setRemoved} 的 HEAD 注入或 agent 调用点桥。
 * 目标若自己覆写 {@code setRemoved} 且不调 super（第三方模组常见；本工程 12-26 逆向的 某外部实现
 * {@code ListGodEntity#setRemoved} 就是），虚分派会直接落到子类覆写，Entity 上的 HEAD 注入根本不执行。
 * AT 去掉原版 {@code setRemoved/isRemoved} 的 final 后，我们可以在**自己的类**里声明 override：
 * 只要对象是 ServerPlayer/自家实体，任何调用方的虚分派都先到本类，不受注入优先级/对方取消 HEAD 影响。
 *
 * <p><b>判据</b>：不新增策略，逐条复用现有三道 Entity 级移除闸的语义与开关：
 * <ul>
 *   <li>{@code EntityRemovedGuardMixin#terminalbane$guardSetRemoved}：主权封印、BeastWard、
 *       FakeHolderWard.preventRemoval、RemoveGuard（第三方栈）；</li>
 *   <li>{@code HolderWardEntityMixin#terminalbane$wardNoRemove}：BeastWard、puppetLock/dummy 的
 *       良性 reason 矩阵、allowDeathProgress、HolderWard.noRemoveActive、第三方 KILLED；</li>
 *   <li>{@code PlayerRemoveGuardMixin#terminalbane$guardSetRemoved}：ServerPlayer 的良性 reason
 *       （UNLOADED_* / 非第三方 CHANGED_DIMENSION）、DefensePolicy.blockRemoval。</li>
 * </ul>
 * 每条都先问 {@link MixinPolicy#wasSkipped(String)}（启动时该 mixin 是否被有意跳过）与
 * {@link MixinGate#allow(String)}（运行期类别/单项开关/安全模式）；任一条判为拦截即拦。
 *
 * <p><b>放行路径</b>：调用 {@link SuperCalls#directSetRemoved(Entity, Entity.RemovalReason)}（非虚分派，
 * 不递归；{@code reason==null} 合法）。若该句柄不可用，再用本类自带 {@code findSpecial} 句柄；仍不可用则按
 * 1.20.1 原版 {@code Entity.setRemoved} 语义做**保守模拟**（removalReason 字段 + stopRiding + 乘客下车 +
 * levelCallback.onRemove），并留痕。整条路径任何判据异常都 fail-open 并留痕（保守放行正常登出/重生/换维/
 * 卸载/停服/死亡流程）；只有「判据明确判为受护」才拦，拦下时不再调原方法。
 *
 * <p><b>边界</b>：本类只挂在 {@code ServerPlayer}（软覆写）与四个自家实体（FakeHolder/AnnihilationBeast/
 * SwordWarden/TestDummy，直接 override setRemoved）；不覆盖 LocalPlayer（客户端本地玩家仍走
 * PlayerRemoveGuardMixin）。不覆写 {@code isRemoved}：读侧仍由现有 HEAD 注入/agent 重定向负责。
 */
public final class RemovalContract {

    private static final AtomicLong BLOCKED = new AtomicLong();
    private static final AtomicLong DIRECT_OK = new AtomicLong();
    private static final AtomicLong FALLBACK_HANDLE = new AtomicLong();
    private static final AtomicLong EMULATED = new AtomicLong();
    private static final AtomicLong FAILED = new AtomicLong();
    private static final AtomicLong FAIL_OPEN = new AtomicLong();
    private static final AtomicLong REENTRANT = new AtomicLong();

    /** 防递归：只在 {@link #serverPlayerSetRemoved} 的「软覆写 → 原方法」链上使用；按线程隔离。 */
    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    private static volatile MethodHandle H_OWN_SET_REMOVED;
    private static volatile boolean OWN_TRIED;
    private static volatile Field CALLBACK_FIELD;
    private static volatile boolean CALLBACK_TRIED;
    private static volatile boolean EMULATION_NOTED;

    private RemovalContract() {
    }

    /**
     * 类级 setRemoved 的唯一判据入口（ServerPlayer 软覆写与四个自家实体 override 共用）。
     *
     * @param self   正在被移除的实体
     * @param reason 移除原因；{@code null} = 原版「清移除态」，永远放行
     * @param where  调用方标识（只进日志）
     * @return true = 应拦下（调用方直接 return，不调 super/原方法）；false = 放行
     */
    public static boolean shouldBlockSetRemoved(Entity self, Entity.RemovalReason reason, String where) {
        if (self == null || reason == null) {
            return false;
        }
        try {
            // 【task-4】真实死亡推进（REAL_DEAD / 自伤测试 / 已放行裸靶）：总让路。
            // 这是全链唯一「连规则 A 都不跑」的早退，避免把正常死亡/重生摘除拦死。
            if (self instanceof ServerPlayer sp
                    && PlayerLifecycleCoordinator.allowDeathProgress(sp)) {
                return false;
            }
            boolean blocked = ruleEntityRemovedGuard(self, reason)
                    || ruleHolderWard(self, reason)
                    || rulePlayerRemoveGuard(self, reason);
            if (blocked) {
                BLOCKED.incrementAndGet();
            }
            return blocked;
        } catch (Throwable t) {
            // 保守放行 + 留痕：新契约宁可漏一次拦截，也不能把正常移除流程卡死。
            FAIL_OPEN.incrementAndGet();
            SilentWatch.note("RemovalContract.shouldBlockSetRemoved", t);
            GuardEvents.reportThrottled("removalContractFailOpen",
                    "[RemovalContract] 判据异常 → 放行并留痕（where=" + where + "）：" + t);
            return false;
        }
    }

    /**
     * ServerPlayer 软覆写入口：先判，拦下则 return；放行则直调原版 {@code Entity.setRemoved}。
     * 带重入保护（防任何意外自递归）与三级放行兜底。
     */
    public static void serverPlayerSetRemoved(ServerPlayer self, Entity.RemovalReason reason) {
        if (self == null) {
            return;
        }
        int[] d = DEPTH.get();
        if (d[0] > 0) {
            REENTRANT.incrementAndGet();
            SilentWatch.count("RemovalContract.reentrant");
            GuardEvents.reportThrottled("removalContractReentrant",
                    "[RemovalContract] 重入 setRemoved（已跳过嵌套调用，防递归）｜reason=" + reason);
            return;
        }
        d[0]++;
        try {
            if (shouldBlockSetRemoved(self, reason, "ServerPlayer.setRemoved")) {
                return;
            }
            performOriginalSetRemoved(self, reason, "ServerPlayer.setRemoved");
        } finally {
            d[0]--;
        }
    }

    // ------------------------------------------------------------------ 三条规则（逐条镜像现有 mixin）

    /** 镜像 EntityRemovedGuardMixin#terminalbane$guardSetRemoved。 */
    private static boolean ruleEntityRemovedGuard(Entity self, Entity.RemovalReason reason) {
        if (MixinPolicy.wasSkipped("EntityRemovedGuardMixin")) {
            return false;
        }
        // 原 mixin：主权封印在 MixinGate 之前，且不看 reason（reason==null 已在外层放行）。
        if (SovereigntySeal.protects(self)) {
            return true;
        }
        if (!MixinGate.allow("EntityRemovedGuardMixin#terminalbane$guardSetRemoved")) {
            return false;
        }
        if (Reentry.inside()) {
            return false;
        }
        if (BeastWard.blocked(self)) {
            GuardEvents.reportThrottled("beastrm724:" + self.getId(),
                    "[修724 归零兽] 已拦 setRemoved reason=" + reason + "（无条件存活）");
            return true;
        }
        if (isBenignReason(reason)) {
            return false;
        }
        if (FakeHolderWard.preventRemoval(self, reason)) {
            HolderWard.noteBlocked();
            GuardEvents.reportThrottled("fakerm:" + self.getId(),
                    "假玩家神躯：已拦下一次移除（reason=" + reason + "）");
            return true;
        }
        if ("com.terminalbane.entity.AnnihilationBeast".equals(self.getClass().getName())
                && FakeHolderWard.preventRemoval(self, reason)) {
            GuardEvents.reportThrottled("beastrm:" + self.getId(),
                    "[归零兽] 已拦 setRemoved reason=" + reason + "（不让移除态落地）");
            return true;
        }
        return RemoveGuard.shouldGuard(self);
    }

    /** 镜像 HolderWardEntityMixin#terminalbane$wardNoRemove。 */
    private static boolean ruleHolderWard(Entity self, Entity.RemovalReason reason) {
        if (MixinPolicy.wasSkipped("HolderWardEntityMixin")) {
            return false;
        }
        if (!MixinGate.allow("HolderWardEntityMixin#terminalbane$wardNoRemove")) {
            return false;
        }
        if (BeastWard.blocked(self)) {
            GuardEvents.reportThrottled("beastrm724h:" + self.getId(),
                    "[修724 归零兽] 已拦 setRemoved reason=" + reason + "（无条件存活）");
            return true;
        }
        boolean puppet = HolderWard.puppetLock(self);
        boolean dummy = HolderWard.dummySwordWardActive(self);
        boolean unload = reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK;
        if (puppet || dummy) {
            // 傀儡/靶子只放行真正无害的 UNLOADED 两理由；CHANGED_DIMENSION 一律走后面的闸。
            if (unload) {
                return false;
            }
        } else if (unload || reason == Entity.RemovalReason.CHANGED_DIMENSION) {
            return false;
        }
        if (self instanceof ServerPlayer sp
                && PlayerLifecycleCoordinator.allowDeathProgress(sp)) {
            return false;
        }
        boolean warded = HolderWard.noRemoveActive(self);
        boolean thirdPartyKill = reason == Entity.RemovalReason.KILLED && RemoveGuard.shouldGuard(self);
        if (warded && (reason != Entity.RemovalReason.KILLED || puppet || thirdPartyKill)) {
            if (puppet) {
                HolderWard.noteBlocked();
                GuardEvents.reportThrottled("ward-puppet:" + self.getId(),
                        "【同伴守卫】已拦下对剑御傀儡的移除（reason=" + reason + "）｜写入者栈="
                                + Exterminate.firstRealFrame());
            } else {
                GuardEvents.reportThrottled("ward-noremove:" + self.getId(),
                        "持剑神躯：已拦下一次结构性移除（" + reason + "）");
            }
            return true;
        }
        return false;
    }

    /** 镜像 PlayerRemoveGuardMixin#terminalbane$guardSetRemoved（客户端 LocalPlayer 不在本契约范围）。 */
    private static boolean rulePlayerRemoveGuard(Entity self, Entity.RemovalReason reason) {
        if (MixinPolicy.wasSkipped("PlayerRemoveGuardMixin")) {
            return false;
        }
        if (!MixinGate.allow("PlayerRemoveGuardMixin#terminalbane$guardSetRemoved")) {
            return false;
        }
        if (benignForPlayerRemove(self, reason)) {
            return false;
        }
        if (DefensePolicy.blockRemoval(self, "setRemoved")) {
            DeathGuard.noteRemovalBlocked(self, "setRemoved(" + reason + ")");
            return true;
        }
        return false;
    }

    /** 与 HolderWardEntityMixin.wardNoRemove / EntityRemovedGuardMixin 同口径的良性 reason。 */
    private static boolean isBenignReason(Entity.RemovalReason reason) {
        return reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                || reason == Entity.RemovalReason.CHANGED_DIMENSION;
    }

    /** 镜像 PlayerRemoveGuardMixin.terminalbane$benignReason：非 ServerPlayer 不适用。 */
    private static boolean benignForPlayerRemove(Entity self, Entity.RemovalReason reason) {
        try {
            if (!(self instanceof ServerPlayer)) {
                return false;
            }
            if (reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                    || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK) {
                return true;
            }
            if (reason != Entity.RemovalReason.CHANGED_DIMENSION) {
                return false;
            }
            return !BaneModRegistry.fromThirdParty(BaneModRegistry.snapshotStack());
        } catch (Throwable t) {
            SilentWatch.note("RemovalContract.benignForPlayerRemove", t);
            return true; // 原 mixin 同口径：栈判异常按原版流程放行（不能把玩家卡在维度门里）
        }
    }

    // ------------------------------------------------------------------ 放行：三级直调原版实现

    /** 仅放行路径使用：按三级兜底调原版 {@code setRemoved}（供软覆写自身的异常退路调用）。 */
    public static boolean applyOriginalSetRemoved(Entity self, Entity.RemovalReason reason, String where) {
        try {
            return performOriginalSetRemoved(self, reason, where);
        } catch (Throwable t) {
            SilentWatch.note("RemovalContract.applyOriginalSetRemoved", t);
            return false;
        }
    }

    private static boolean performOriginalSetRemoved(Entity self, Entity.RemovalReason reason, String where) {
        // ① SuperCalls（Entity.setRemoved 的 findSpecial 句柄；非虚分派，不递归）
        try {
            if (SuperCalls.directSetRemoved(self, reason)) {
                DIRECT_OK.incrementAndGet();
                return true;
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalContract.directSetRemoved", t);
        }
        // ② 本类自带句柄（SuperCalls 初始化失败时兜底）
        MethodHandle h = ownHandle();
        if (h != null) {
            try {
                h.invoke(self, reason);
                FALLBACK_HANDLE.incrementAndGet();
                return true;
            } catch (Throwable t) {
                SilentWatch.note("RemovalContract.ownHandle.invoke", t);
            }
        }
        // ③ 按 1.20.1 原版 Entity.setRemoved 语义模拟（字段 + stopRiding + 乘客下车 + levelCallback.onRemove）
        if (emulateVanillaSetRemoved(self, reason)) {
            EMULATED.incrementAndGet();
            return true;
        }
        FAILED.incrementAndGet();
        SilentWatch.count("RemovalContract.originalFailed");
        GuardEvents.reportThrottled("removalContractOriginalFailed",
                "[RemovalContract] 原版 Entity.setRemoved 调用失败（无句柄且模拟失败），无法完成移除："
                        + where + "｜" + self.getClass().getSimpleName() + "｜reason=" + reason);
        return false;
    }

    /** 本类自带的 findSpecial 句柄（与 SuperCalls 同机制；独立缓存，避免单点初始化失败）。 */
    private static MethodHandle ownHandle() {
        if (!OWN_TRIED) {
            synchronized (RemovalContract.class) {
                if (!OWN_TRIED) {
                    try {
                        Method m = null;
                        for (String name : new String[]{"m_142467_", "setRemoved"}) {
                            try {
                                m = Entity.class.getDeclaredMethod(name, Entity.RemovalReason.class);
                                break;
                            } catch (NoSuchMethodException ignored) {
                                // 映射差异：继续试下一个名字
                            }
                        }
                        if (m != null) {
                            MethodHandles.Lookup lk = MethodHandles.privateLookupIn(Entity.class, MethodHandles.lookup());
                            H_OWN_SET_REMOVED = lk.findSpecial(Entity.class, m.getName(),
                                    MethodType.methodType(void.class, Entity.RemovalReason.class), Entity.class);
                        }
                    } catch (Throwable t) {
                        SilentWatch.note("RemovalContract.ownHandle", t);
                    } finally {
                        OWN_TRIED = true;
                    }
                }
            }
        }
        return H_OWN_SET_REMOVED;
    }

    /**
     * 1.20.1 原版 {@code Entity.m_142467_} 等价语义（javap 核实）：
     * if (removalReason == null) removalReason = reason; if (removalReason.shouldDestroy()) stopRiding();
     * passengers.forEach(Entity::stopRiding); levelCallback.onRemove(reason)。
     * 仅在父类直调句柄不可用时使用；任何一步失败都只留痕并继续后面的步骤。
     */
    private static boolean emulateVanillaSetRemoved(Entity self, Entity.RemovalReason reason) {
        boolean any = false;
        try {
            Entity.RemovalReason cur = RawEntity.removal(self);
            if (cur == null && reason != null) {
                if (RawEntity.setRemovalRaw(self, reason)) {
                    any = true;
                }
                cur = reason;
            }
            if (cur != null && cur.shouldDestroy()) {
                try {
                    self.stopRiding();
                    any = true;
                } catch (Throwable t) {
                    SilentWatch.note("RemovalContract.emulate.stopRiding", t);
                }
            }
            try {
                List<Entity> passengers = new ArrayList<Entity>(self.getPassengers());
                for (Entity p : passengers) {
                    if (p == null) {
                        continue;
                    }
                    try {
                        p.stopRiding();
                        any = true;
                    } catch (Throwable t) {
                        SilentWatch.note("RemovalContract.emulate.passenger", t);
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("RemovalContract.emulate.passengers", t);
            }
            try {
                Field f = callbackField();
                if (f != null) {
                    Object cb = f.get(self);
                    if (cb instanceof EntityInLevelCallback callback) {
                        callback.onRemove(reason);
                        any = true;
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("RemovalContract.emulate.callback", t);
            }
            if (any && !EMULATION_NOTED) {
                EMULATION_NOTED = true;
                SilentWatch.count("RemovalContract.emulatedSetRemoved");
                GuardEvents.reportThrottled("removalContractEmulated",
                        "[RemovalContract] 父类直调不可用 → 已按原版 setRemoved 语义模拟执行（字段/下车/回调）");
            }
        } catch (Throwable t) {
            SilentWatch.note("RemovalContract.emulate", t);
        }
        return any;
    }

    private static Field callbackField() {
        if (!CALLBACK_TRIED) {
            try {
                Field f = null;
                for (String n : new String[]{"levelCallback", "f_146801_"}) {
                    try {
                        f = Entity.class.getDeclaredField(n);
                        break;
                    } catch (NoSuchFieldException ignored) {
                        // 映射差异：继续试下一个名字
                    }
                }
                if (f != null) {
                    f.setAccessible(true);
                    CALLBACK_FIELD = f;
                }
            } catch (Throwable t) {
                SilentWatch.note("RemovalContract.callbackField", t);
            } finally {
                CALLBACK_TRIED = true;
            }
        }
        return CALLBACK_FIELD;
    }

    public static String line() {
        return "删除契约=拦" + BLOCKED.get() + "/直调" + DIRECT_OK.get() + "/备用句柄" + FALLBACK_HANDLE.get()
                + "/模拟" + EMULATED.get() + "/失败" + FAILED.get() + "/放行异常" + FAIL_OPEN.get()
                + "/重入" + REENTRANT.get();
    }

    public static void reset() {
        BLOCKED.set(0L);
        DIRECT_OK.set(0L);
        FALLBACK_HANDLE.set(0L);
        EMULATED.set(0L);
        FAILED.set(0L);
        FAIL_OPEN.set(0L);
        REENTRANT.set(0L);
    }
}
