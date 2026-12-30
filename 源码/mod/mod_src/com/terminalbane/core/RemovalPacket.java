package com.terminalbane.core;

import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修433 · 取长补短】<b>发移除包</b>（通用做法 {@code 外部收尾} 的最后一步）。
 *
 * <p>动机：外部模组 把实体从**八张表**摘干净之后，还会
 * {@code for (ServerPlayer sp : serverLevel.m_6907_()) entity.m_6452_(sp);} ——
 * <b>主动把"移除"同步给每个玩家</b>。
 *
 * <p>我们这边的缺口：{@link StoragePurger#purge} 只做"服务端表摘除"，不发包；
 * 于是客户端如果没收到移除包（被对手的混入/拦截吃掉，例如对 {@code ClientboundRemoveEntitiesPacket}
 * 或 {@code ClientPacketListener#handleRemoveEntities} 动手的 mod），就会留下**幽灵实体**：
 * 服务端已经没有它了，客户端却还在画、还能被点。
 *
 * <p>本类做四件事：
 * <ol>
 *   <li>广播 {@link ClientboundRemoveEntitiesPacket}（服务端 ⇒ 全部玩家）；</li>
 *   <li>顺手 {@link GhostRegistry#rememberGhost(Entity)} 登记，让客户端"幽灵清除"链也知道这个 UUID；</li>
 *   <li>确认发出后交给 {@link RemovalReplay#schedule(Entity)} 登记节拍重播（登记失败只留痕，不影响本次语义）；</li>
 *   <li>计数（{@code 移除包=N}），进自证行。</li>
 * </ol>
 *
 * <p>纪律：只在**服务端**发包；客户端层/拿不到服务器时静默跳过（记账不报错）；不点名任何 mod。
 */
public final class RemovalPacket {

    /** 成功广播次数。 */
    public static final AtomicLong SENT = new AtomicLong();
    /** 跳过次数（客户端层 / 拿不到 server / 异常）。 */
    public static final AtomicLong SKIPPED = new AtomicLong();

    private RemovalPacket() {
    }

    /**
     * 把"这个实体已经没了"同步给所有玩家。
     *
     * @return 是否真的发出去了
     */
    public static boolean broadcast(Level level, Entity e) {
        if (level == null || e == null) {
            return false;
        }
        // 幽灵登记（客户端清除链用；两边都记无害）
        try {
            GhostRegistry.rememberGhost(e);
        } catch (Throwable ignored) {
        }
        try {
            if (level.isClientSide()) {
                SKIPPED.incrementAndGet();
                return false;
            }
        } catch (Throwable t) {
            SKIPPED.incrementAndGet();
            return false;
        }
        try {
            MinecraftServer server = level.getServer();
            if (server == null) {
                SKIPPED.incrementAndGet();
                return false;
            }
            server.getPlayerList().broadcastAll(new ClientboundRemoveEntitiesPacket(e.getId()));
            SENT.incrementAndGet();
            // 【20261227 · C-E】确认发出后登记节拍重播；登记失败只留痕，不影响本次 SENT/SKIPPED 语义。
            try {
                RemovalReplay.schedule(e);
            } catch (Throwable t) {
                SilentWatch.note("RemovalPacket.replaySchedule", t);
            }
            return true;
        } catch (Throwable t) {
            SKIPPED.incrementAndGet();
            return false;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "移除包=" + SENT.get();
    }
}