package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 修664：原实例写前防护与只读在场审计。
 * 对伤害/写血/死亡/实体索引删除做入口拒绝；这里的 tick 只看真实数据，不执行修复。
 * 2026-11-06 本局日志证明：补血数高且注册表非空仍可能已经离场，不能当作成功证据。
 * 精确调用者尚未抓获；不能凭容器类型名推定具体第三方是删除者。
 */
public final class FakeHolderWard {

    /** 历史接口保留；修664不再增加它，巡检禁止补血。 */
    public static final AtomicLong REPINS = new AtomicLong();
    /** 驳回 {@code setHealth(≤0)} 的次数（自证）。 */
    public static final AtomicLong VETOES = new AtomicLong();
    /** 复核过的假玩家次数（自证）。 */
    public static final AtomicLong CHECKS = new AtomicLong();
    /** 【修663e】"在册但已不在世界里"的次数（自证：这是**闸没拦住**的证据）。 */
    public static final AtomicLong LOST = new AtomicLong();

    /** 【修663b】最近一次"没动手"的归因（下局一条 grep 就能定位：开关？没认出？没轮到？）。 */
    private static volatile String LAST_REASON = "未跑";
    /** 最近一次复核的结论（回满 / 健康 / 非我）。 */
    private static volatile String LAST_ACTION = "-";
    private static volatile long LAST_REPORT_MS = 0L;
    /** 【修704】段回调检查节流（5 秒；对手会把自己的 第三方死亡回调 装到假玩家上）。 */
    private static volatile long LAST_CALLBACK_CHECK_MS = 0L;

    private FakeHolderWard() {
    }

    /** 神躯是否生效（纯判据：{@link FakeHolderWardPolicy#wardActive}）。 */
    public static boolean active(Entity e) {
        try {
            // 【修861】裸装（无防御）假玩家：**不吃假玩家神躯**。
            //   这是之前漏掉的最后一环：`PlayerLifecycleCoordinator.shouldBlockDeath` 第 161 行
            //   直接用 `if (FakeHolderWard.active(sp)) return true;` 拦死亡 —— 修 849 只改了 HolderWard
            //   那四个判据（read/death/structural/noRemove），这一条没动，所以裸假人照样不死。
            // 【修1018】修1014 语义补齐：裸靶背包里带**我方剑** ⇒ 视为已武装，继续走下面的正常假玩家神躯判据；
            //   空手裸靶仍然可杀（保留"放剑才有防御"的测试语义）。不改这里的话，
            //   allowDeathProgress/修862 放行后 HolderWard 层永远轮不到 —— 11-29 11:57 局带剑裸靶被对手模组击杀。
            if (FakeHolderSpawner.isBareStrict(e) && !bareArmedBySword(e)) {
                return false;
            }
            // 【修1026 · M4】带剑裸靶（含最近持剑宽限）走**显式分支**：只受 defenseEnabled+holderWard 约束，
            //   不再依赖 fakeHolderInvulnerable（旧版关掉该键/新配置默认 false 时修1018 会静默不生效）。
            if (FakeHolderSpawner.isBareStrict(e)) {
                if (!DefenseSeal.defenseEnabled() || !DefenseSeal.holderWard()) return false;
                if (DefenseSeal.safeMode() || DefenseSeal.labMode()) return false;
                return !FakeHolderSpawner.removing();
            }
            // 【修726】我方假玩家：尊重用户总开关，但不再受 safeMode/labMode/在册表被掏空影响。
            // 【修1016】用登记表代替 `instanceof OwnedFakePlayer`：klass 被换成 ServerPlayer 后，
            //   类判据会失真，登记表（UUID/id）仍然认得它。
            if (com.terminalbane.core.FakeHolderSpawner.registeredKind(e) == 2
                    || e instanceof com.terminalbane.core.OwnedFakePlayer) {
                if (!DefenseSeal.fakeHolderInvulnerable() || !DefenseSeal.defenseEnabled()) return false;
                if (DefenseSeal.safeMode() || DefenseSeal.labMode()) return false;
                return !FakeHolderSpawner.removing();
            }
            // 开关前置；不能用“注册表为空”短路掉确定性身份回退。
            if (!DefenseSeal.fakeHolderInvulnerable() || !DefenseSeal.defenseEnabled()) return false;
            if (e == null || DefenseSeal.safeMode() || DefenseSeal.labMode()) return false;
            if (FakeHolderSpawner.removing()) return false;   // 用户正在移除 ⇒ 放行，别拦自己的按钮
            // 自有假玩家是否保护不由真人生命周期状态机决定。
            return FakeHolderWardPolicy.wardActive(
                    FakeHolderSpawner.isOurs(e),
                    DefenseSeal.fakeHolderInvulnerable(),
                    DefenseSeal.defenseEnabled(),
                    false);
        } catch (Throwable t) {
            return false;   // 允许：判据异常按"不启用"处理，别把活靶变成打不动的靶
        }
    }

    /** 【修1018】裸靶是否已用我方剑武装（与 HolderWard.bareWithoutSword 同口径；异常按"未武装"）。 */
    private static boolean bareArmedBySword(Entity e) {
        try {
            return e instanceof net.minecraft.world.entity.player.Player p
                    && FakeHolderSpawner.isOurs(e)
                    // 【修1021】总开关读封条快照（DefenseSeal），桥改 BaneConfig 关不掉。
                    // 【修1026 · M4】用"已武装"（此刻有剑 OR 最近持剑在宽限期内）；读背包异常沿用上次结论。
                    && PlayerLifecyclePolicy.bareSwordWard(
                            true, true,
                            FakeHolderSwordWard.armedForBare(p, DefenseSeal.wardHoldGraceMs()),
                            DefenseSeal.bareSwordWard());
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderWard.bareArmedBySword", t);
            return false;
        }
    }

    /** 每 server tick 由 {@code GuardTicker} 驱动。 */
    public static void tick(MinecraftServer server) {
        if (server == null) {
            LAST_REASON = "无服务端";
            return;
        }
        // 【修1033 · D1】持剑裸靶的"持剑神躯等价集"必须在 fakeHolderInvulnerable 早退**之前**跑：
        //   该开关默认 false（BaneConfig:943）⇒ 放后面等于修1033 从不执行（verify-bare 报告 §5 D1）。
        try {
            BareSwordBodyGuard.tick(server);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderWard.bareSwordBody", t);
        }
        if (!DefenseSeal.fakeHolderInvulnerable()) {
            LAST_REASON = "开关关(fakeHolderInvulnerable)";
            return;
        }
        if (!DefenseSeal.defenseEnabled()) {
            LAST_REASON = "总闸关(defenseEnabled)";
            return;
        }
        int seen = 0;
        for (ServerPlayer sp : FakeHolderSpawner.onlineSnapshot()) {
            seen++;
            try {
                CHECKS.incrementAndGet();
                repair(sp);
            } catch (Throwable t) {
                LAST_REASON = "复核异常:" + t.getClass().getSimpleName();
                SilentWatch.note("FakeHolderWard.repair", t);
            }
        }
        LAST_REASON = "巡" + seen + "/" + LAST_ACTION;
        // 【修663b】自证：有在册假玩家时每 10 秒报一次"在册/巡/护/驳"，否则这条链再静默失效也看不出来。
        try {
            long now = TrustedClock.monoMillis();
            if (now - LAST_REPORT_MS >= 10_000L && (seen > 0 || FakeHolderSpawner.registeredCount() > 0)) {
                LAST_REPORT_MS = now;
                GuardEvents.reportThrottled("fakeHolderWardState",
                        "假玩家神躯：" + FakeHolderSpawner.line() + line());
            }
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderWard.report", t);
        }
    }

    /** 按原实例、数字 id 和 UUID 同时核对真实世界索引；异常记失败，不伪报在场。 */
    public static boolean inWorld(ServerPlayer sp) {
        try {
            if (sp == null || sp.isRemoved()) {
                return false;
            }
            if (sp.level() == null) {
                return false;
            }
            return sp.level().getEntity(sp.getId()) == sp
                    && sp.serverLevel().getEntity(sp.getUUID()) == sp
                    && FakeHolderAnchor.inSection(sp);
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderWard.presence", t);
            return false;   // 未知不能伪装成“在场”
        }
    }

    /** 修664：只观测原实例；不补血、不清死亡位、不重加世界、不创建替身。 */
    private static void repair(ServerPlayer sp) {
        if (sp == null || sp.level() == null || sp.level().isClientSide() || !active(sp)) return;
        FakeHolderDataGuard.bind(sp);
        boolean present = inWorld(sp);
        boolean listed = sp.getServer() != null && sp.getServer().getPlayerList().getPlayer(sp.getUUID()) == sp;
        float raw = FakeHolderDataGuard.rawHealth(sp);
        if (!present || !listed || FakeHolderWardPolicy.brokenHealth(raw)) {
            LOST.incrementAndGet();
            // 【修666】把"世界"这个合成布尔拆成逐项结果：旧行只有 世界=false，
            //   21:25 局因此无法区分是 isRemoved、byId、byUuid 还是段容器丢的（详见账本）。
            LAST_ACTION = "失败:id=" + sp.getId() + "/世界=" + present + "/名单=" + listed + "/实血=" + raw
                    + "/" + FakeHolderAnchor.where(sp);
            GuardEvents.reportThrottled("fakeHolderBreach:" + sp.getUUID(),
                    "假玩家防线缺口：" + LAST_ACTION + "（不复活、不回插）");
        } else {
            LAST_ACTION = "在场:id=" + sp.getId() + "/实血=" + raw;
        }
        checkCallback(sp);
    }

    /** 【修704】段回调存量修复：假玩家的 levelCallback 被换成第三方回调 ⇒ 重绑原版回调（5 秒一次）。 */
    private static void checkCallback(ServerPlayer sp) {
        try {
            long now = TrustedClock.monoMillis();
            if (now - LAST_CALLBACK_CHECK_MS < 5000L) {
                return;
            }
            LAST_CALLBACK_CHECK_MS = now;
            if (com.terminalbane.core.CallbackGuard.callbackOk(sp)) {
                return;
            }
            String before = com.terminalbane.core.CallbackGuard.callbackClass(sp);
            boolean ok = com.terminalbane.core.CallbackGuard.repair(
                    com.terminalbane.core.ReadSurfaceAudit.manager(sp.serverLevel()),
                    com.terminalbane.core.ReadSurfaceAudit.sectionStorage(sp.serverLevel()), sp);
            GuardEvents.reportThrottled("fakeCallback:" + sp.getUUID(),
                    "【修704 段回调】假玩家 levelCallback=" + before + " ⇒ " + (ok ? "已写回原版回调" : "修复失败")
                            + "｜" + com.terminalbane.core.CallbackGuard.line());
        } catch (Throwable t) {
            SilentWatch.note("FakeHolderWard.callback", t);
        }
    }

    public static void blocked(String stage, Entity entity) {
        VETOES.incrementAndGet();
        // 【修1043】写入口被拦 = 需要立即复核一次（PlayerAnchor 已降频到每 2 tick）
        try {
            PlayerAnchor.requestNow("fakeBlocked:" + stage);
        } catch (Throwable ignored) {
            /* 允许：请求失败不影响拦截 */
        }
        // 【修1032】[防] 假人/裸靶被护住的每一次拦截都进诊断（按目标+阶段 2.5s 节流）
        try {
            CombatDiag.defense(entity, "(第三方/写入口)", "假人:" + stage, "假人神躯", true,
                    "VETOES=" + VETOES.get());
        } catch (Throwable ignored) {
            /* 允许：诊断失败不能影响拦截判定 */
        }
        GuardEvents.reportThrottled("fakeHolderBlock:" + stage + ":" + entity.getUUID(),
                "假玩家写前拦截：" + stage + " id=" + entity.getId() + " uuid=" + entity.getUUID()
                        + " caller=" + Exterminate.firstRealFrame());
    }

    /** 下层表移除/玩家列表移除也用同一判据；停服与显式清理让路。 */
    public static boolean preventDetach(Entity entity) {
        // 【修696d】客户端副本：对手模组 killEntity 会直删 ClientLevel 三表；只要能认出在册 UUID，
        //   就在 EntityLookup/EntityTickList.remove 的方法级入口先拦（不靠事后回插）。
        // 【修1033 · D4】客户端锚定判据扩到"已武装裸靶"：否则客户端副本被 DISCARDED 销毁后再也不回来
        //   （21:29 局 L:692：客户端 RemotePlayer 被销毁 ⇒ 玩家看到的"视觉死亡"）。
        if (entity != null && entity.level() != null && entity.level().isClientSide()
                && FakeHolderSpawner.clientAnchored(entity)) {
            blocked("client-detach", entity);
            return true;
        }
        // 【修724】归零兽：无条件摘除闸（只有显式退场/服停放行）。
        if (com.terminalbane.core.BeastWard.isBeast(entity)) {
            boolean block = com.terminalbane.core.BeastWard.blocked(entity);
            if (block) {
                blocked("detach", entity);
            }
            return block;
        }
        if (!active(entity)) return false;
        // 服停/关世界统一让路（假玩家/普通神躯共用这一行，测试的 shutdown 变异也盯它）。
        MinecraftServer server = entity.getServer();
        if (server == null || !server.isRunning() || server.isStopped()) return false;
        // 【修726】我方假玩家：除了 CHANGED_DIMENSION（由 preventRemoval 放行）外，任何 reason 都拦；
        // 良性 UNLOADED 也不放行（否则模组伪造 reason 就能摘）。
        if (entity instanceof com.terminalbane.core.OwnedFakePlayer) {
            blocked("detach", entity);
            return true;
        }
        Entity.RemovalReason reason = entity.getRemovalReason();
        if (reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                || reason == Entity.RemovalReason.CHANGED_DIMENSION) return false;
        blocked("detach", entity);
        return true;
    }

    public static boolean preventRemoval(Entity entity, Entity.RemovalReason reason) {
        // 【修726】我方假玩家：KILLED/DISCARDED/UNLOADED 都拦；CHANGED_DIMENSION 放行（正常跨维度）。
        if (entity instanceof com.terminalbane.core.OwnedFakePlayer && active(entity)) {
            if (reason == Entity.RemovalReason.CHANGED_DIMENSION) {
                return false;
            }
            return preventDetach(entity);
        }
        // 【修724】归零兽：任何 reason/任何调用栈都拦到显式退场/服停；不再有良性 reason 后门。
        if (com.terminalbane.core.BeastWard.isBeast(entity)) {
            return com.terminalbane.core.BeastWard.blocked(entity);
        }
        if (reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER
                || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK
                || reason == Entity.RemovalReason.CHANGED_DIMENSION) return false;
        return preventDetach(entity);
    }

    /** 自证行片段（含归因：最近一次为什么没动手）。 */
    public static String line() {
        return "｜假玩家原对象=拦" + VETOES.get() + "/巡" + CHECKS.get()
                + "/失" + LOST.get() + FakeHolderAnchor.line()
                + "（" + LAST_REASON + "）";
    }
}
