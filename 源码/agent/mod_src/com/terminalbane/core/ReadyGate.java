package com.terminalbane.core;

/**
 * 【修422】★就绪门控（ReadyGate）★
 *
 * <p><b>治什么</b>：实机崩溃 {@code Description: Ticking player} /
 * {@code IllegalStateException: Can not retrieve LootModifierManager until resources have loaded once.}
 * ——调用链为 {@code Entity.tick → kill → LivingEntity.die → dropFromLootTable → ForgeHooks.modifyLoot
 * → ForgeInternalHandler.getLootModifierManager}。
 * 含义：**资源尚未加载完成时，有实体"死亡并掉落战利品"**，而 Forge 的战利品管理器还没就绪。
 *
 * <p><b>怎么治</b>：我方所有"主动致死"路径（{@link Suppressor} 处决、{@link BaneCore} 补刀）
 * 在**服务端就绪前**一律不执行致命动作（写血 0 / die），只保留非致命压制
 * （{@code setRemoved}/{@code discard} 不掉战利品，安全）。
 *
 * <p><b>就绪判定</b>：Forge {@code ServerStartedEvent} 置位（该事件在资源加载完成、服务端启动后触发）；
 * {@code ServerStoppingEvent} 复位（单人退出再进世界会重新触发 ServerStartedEvent）。
 *
 * <p><b>纪律</b>：铁律⑩（启动期禁止重操作）在本处的具体落地——启动期不许有"致死掉落"这类
 * 会触碰数据包/战利品管理器的动作。
 */
public final class ReadyGate {

    private static volatile boolean serverReady = false;
    private static final java.util.concurrent.atomic.AtomicLong BLOCKED =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private static volatile boolean loggedOnce = false;

    /** Forge ServerStartedEvent ⇒ 就绪。 */
    public static void markReady() {
        serverReady = true;
        // 【修1105】每局计数复位：BLOCKED 原来跨局不清零（第二局 summary 显示的
        //   "已拦致命动作 N 次"是两局累计值，与 SessionDigest.beginWorld 的"新局"语义冲突）；
        //   loggedOnce 也一并复位 —— 否则第二局的"启动期拦下"完全无声（修422 留证据的初衷落空）。
        //   先取值再复位：日志里报告的是"上一局/本局开门前拦下的次数"，随后归零重计。
        long b = BLOCKED.getAndSet(0L);
        loggedOnce = false;
        // 【CR86a】进入世界 ⇒ 会话摘要开新的一局（digest.txt 里"局"这一列 +1）。
        //   放在这里而不是各种 Entry 事件：ServerStartedEvent 是"资源已加载完、真的能玩了"的唯一判据，
        //   而且单人模式退出重进会再次触发（ReadyGate 注释里已有这条纪律）。
        try {
            com.terminalbane.core.SessionDigest.beginWorld();
        } catch (Throwable ignored) {
            /* 允许：摘要不影响就绪判定 */
        }
        // 【修422】就绪时留一行证据：若此前拦下过致命动作，一并交代（否则这事没人知道）
        //   【修1105】语义更正为"本局开门前"：每局开门时拦下数从 0 重计。
        com.terminalbane.TerminalBaneMod.LOGGER.info(
                "[修422 就绪门控] 服务端/资源已就绪 ⇒ 恢复致死类动作（本局开门前拦下 " + b + " 次）");
    }

    /** Forge ServerStoppingEvent / ServerStoppedEvent ⇒ 复位。 */
    public static void markNotReady() {
        serverReady = false;
    }

    /** 服务端 + 资源是否已就绪。 */
    public static boolean ready() {
        return serverReady;
    }

    /** 致命动作是否被允许（不允许时调用方只做非致命压制）。 */
    public static boolean lethalOk() {
        return serverReady;
    }

    /** 记一次"因未就绪而拦下致命动作"（供体检/审计页读取）。 */
    public static void noteBlocked() {
        BLOCKED.incrementAndGet();
        if (!loggedOnce) {
            loggedOnce = true;
            com.terminalbane.TerminalBaneMod.LOGGER.info(
                    "[修422 就绪门控] 服务端/资源未就绪 ⇒ 已拦下致命动作（只做非致命压制）。"
                            + "这是治「LootModifierManager 未就绪崩溃」的门闸，正常现象。");
        }
    }

    public static long blockedCount() {
        return BLOCKED.get();
    }

    /** 一行摘要（供统计/审计页）。 */
    public static String summary() {
        return "就绪门控=" + (serverReady ? "就绪" : "未就绪") + "／已拦致命动作" + BLOCKED.get() + " 次";
    }

    private ReadyGate() {
    }
}