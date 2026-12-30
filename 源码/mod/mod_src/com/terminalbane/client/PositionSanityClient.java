package com.terminalbane.client;

import com.terminalbane.core.GuardEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * 【修686】<b>客户端坐标合理性护栏</b>。
 *
 * <h2>为什么要有它</h2>
 * 2026-11-09 17:06 局：对手先用 {@code EntityReflectionUtils} 把玩家写到
 * {@code (-999,-999,-999)}（服务端传送闸拦到一次，客户端还是落到了这个值），随后又变成
 * {@code x=NaN,y=NaN,z=NaN}（日志原文：{@code Entity LocalPlayer[...] x=NaN ... wasn't found in
 * section SectionPos{x=-63,y=-63,z=-63}}）。紧接着渲染线程钉死在
 * {@code LevelRenderer.setupRender → Frustum}（13:27 / 16:09 / 17:06 三局同一签名），
 * 客户端 tick 计数停止。
 *
 * <p>NaN 坐标会污染摄像机矩阵、区块段索引与实体段归属 —— 渲染线程那圈"逐段剔除 + 部分更新队列"
 * 是唯一可能被这种坏值拖成死循环的地方。**先在坏值进入渲染前把它按回上一个有效坐标**，
 * 比事后猜渲染循环便宜得多。</p>
 *
 * <p>只读/只改本地玩家坐标；服务端真值不受影响（服务端有自己的位置闸）。</p>
 */
public final class PositionSanityClient {

    private static double lastX, lastY, lastZ;
    private static float lastYRot, lastXRot;
    private static boolean hasLast;
    private static long lastLogMs;
    private static long fixes;
    private static long rotFixes;

    private PositionSanityClient() {
    }

    /** 由 {@link ClientEvents#onClientTick} 每 tick 调用（O(1)，无反射）。 */
    public static void tick() {
        try {
            Minecraft mc = Minecraft.getInstance();
            LocalPlayer p = mc == null ? null : mc.player;
            if (p == null) {
                return;
            }
            ensureValid(p, true);
        } catch (Throwable ignored) {
            /* 允许：护栏本身绝不允许连累客户端 tick */
        }
    }

    /**
     * 【修1299】发移动包前调用：LocalPlayer#sendPosition 会把当前坐标/朝向塞进
     * ServerboundMovePlayerPacket；原版服务端 containsInvalidValues 看到 NaN/Inf 会直接
     * disconnect（"收到了包含非法玩家移动的数据包"）。这里先修复再放行；无法修复则取消发包。
     *
     * @return true = 当前坐标/朝向合法，可以继续发；false = 已取消发包。
     */
    public static boolean ensureValidForSend(LocalPlayer p) {
        try {
            if (p == null) {
                return true;
            }
            return ensureValid(p, true);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("PositionSanityClient.ensureValidForSend", t);
            return false;
        }
    }

    private static boolean ensureValid(LocalPlayer p, boolean log) {
        double x = p.getX(), y = p.getY(), z = p.getZ();
        boolean finite = Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
        boolean posOk = finite && sane(p, x, y, z);
        float yRot = p.getYRot(), xRot = p.getXRot();
        boolean rotOk = Float.isFinite(yRot) && Float.isFinite(xRot);
        if (posOk && rotOk) {
            lastX = x;
            lastY = y;
            lastZ = z;
            lastYRot = yRot;
            lastXRot = xRot;
            hasLast = true;
            return true;
        }
        if (!hasLast) {
            lastX = 0.0D;
            lastY = 64.0D;
            lastZ = 0.0D;
            lastYRot = 0.0F;
            lastXRot = 0.0F;
        }
        boolean did = false;
        if (!posOk) {
            p.setPos(lastX, lastY, lastZ);
            p.setDeltaMovement(0.0D, 0.0D, 0.0D);
            p.fallDistance = 0.0F;
            fixes++;
            did = true;
        }
        if (!rotOk) {
            p.setYRot(lastYRot);
            p.setXRot(lastXRot);
            rotFixes++;
            did = true;
        }
        if (did && log) {
            long now = System.currentTimeMillis();
            if (now - lastLogMs >= 5000L) {
                lastLogMs = now;
                GuardEvents.reportThrottled("posfix686",
                        "【修686/1299 坐标护栏】客户端坐标/朝向不可用（"
                                + (posOk ? "位置正常" : (finite ? (int) x + "," + (int) y + "," + (int) z : "位置非有限"))
                                + (rotOk ? "" : "｜朝向非有限")
                                + "）⇒ 已按回上一个有效点 "
                                + ((int) lastX + "," + (int) lastY + "," + (int) lastZ)
                                + "｜朝向(" + lastYRot + "," + lastXRot + ")（累计 " + fixes
                                + " 次/朝向 " + rotFixes + " 次）");
            }
        }
        return true;
    }

    /**
     * 【修1062】x/z 也查地图外：旧实现只查 y 上下界，修686 局的 {@code (-999, 100, -999)}
     * （对手把玩家写到 x/z=-999 而 y 合法）会漏拦，污染区块索引后渲染线程钉死。
     * ±30,000,000 是 1.20.1 世界边界外（默认边界 ~29,999,984）；判定异常按" sane"处理（宁可放过）。
     * 【修1299】第三方模组的 (-999,-999,-999) 哨兵也判为不 sane，不能让它成为 last 有效点。
     */
    private static boolean sane(LocalPlayer p, double x, double y, double z) {
        try {
            if (Math.abs(x) > 30_000_000.0D || Math.abs(z) > 30_000_000.0D) {
                return false;
            }
            if (Math.abs(x + 999.0D) < 0.01D && Math.abs(y + 999.0D) < 0.01D && Math.abs(z + 999.0D) < 0.01D) {
                return false;
            }
            int min = p.level().getMinBuildHeight();
            int max = p.level().getMaxBuildHeight();
            return y >= min - 256.0D && y <= max + 256.0D;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "坐标护栏=修" + fixes + "/朝向" + rotFixes;
    }
}
