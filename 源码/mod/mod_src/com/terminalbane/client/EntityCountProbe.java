package com.terminalbane.client;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * 【修682】<b>客户端实体数量探针</b>——为「FPS 0 / 操作不了」取证。
 *
 * <h2>为什么要它</h2>
 * 2026-11-09 13:27 局：客户端 47 秒没 tick，渲染线程 <b>RUNNABLE</b> 卡在
 * {@code LevelRenderer -> Frustum#m_194441_}；帧热点采样 40.4%（189/468）。
 * Frustum 本身是纯数学、没有循环 ⇒ **循环在调用方**，也就是逐帧遍历的实体/区段数量级异常。
 * 但日志里没有任何实体数量，只能靠猜。
 *
 * <h2>刀法</h2>
 * 每 5 秒用反射读一次 {@code ClientLevel.entityStorage.count()}（O(1)，内部是 byId.size()），
 * 记录**当前/峰值**；超过阈值才周期性告警。**只读、不清理**——先量化，再决定动谁。
 */
public final class EntityCountProbe {

    private static final AtomicLong ROUNDS = new AtomicLong();
    private static final AtomicLong PEAK = new AtomicLong();
    private static volatile long lastMs = 0L;
    private static volatile long lastBeatMs = 0L;
    private static volatile int lastCount = -1;
    private static volatile String last = "-";
    private static volatile Method countMethod;
    private static volatile Field storageField;
    private static volatile boolean broken;

    private EntityCountProbe() {
    }

    /** 由 ClientEvents 每 tick 调用（内部 5s 节流；只读一个 int）。 */
    public static void tick() {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks() || broken) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastMs < 5000L) {
                return;
            }
            lastMs = now;
            Minecraft mc = Minecraft.getInstance();
            ClientLevel lv = mc == null ? null : mc.level;
            if (lv == null) {
                return;
            }
            int n = count(lv);
            if (n < 0) {
                return;
            }
            ROUNDS.incrementAndGet();
            lastCount = n;
            if (n > PEAK.get()) {
                PEAK.set(n);
            }
            last = "当前=" + n + " 峰值=" + PEAK.get();
            // 【修684】每 60 秒留一行**心跳**：低于阈值也要能证明探针活着
            // （16:09 局整局没有一行实体数，FPS 掉到 3 时还是只能猜）。
            long nowBeat = System.currentTimeMillis();
            if (nowBeat - lastBeatMs >= 60_000L) {
                lastBeatMs = nowBeat;
                GuardEvents.reportThrottled("entcount682beat",
                        "【修682 实体数】客户端实体数 " + n + "（峰值 " + PEAK.get() + "）｜"
                                + census(Minecraft.getInstance()) + "｜探针在跑");
            }
            // 阈值只用来**限流告警**，不是判定：正常生存世界几百个实体很常见。
            if (n >= 400) {
                GuardEvents.reportThrottled("entcount682",
                        "【修682 实体数】客户端实体数 " + n + "（峰值 " + PEAK.get()
                                + "）⇒ 逐帧 Frustum 剔除量随它线性增长；FPS 掉到 0 时先看这个数");
            }
        } catch (Throwable t) {
            SilentWatch.note("EntityCountProbe.tick", t);
        }
    }

    /** 反射拿 TransientEntitySectionManager.count()（O(1)）。取不到就标记坏掉，不再重试。 */
    private static int count(ClientLevel lv) {
        try {
            Field f = storageField;
            if (f == null) {
                // 【修684】★旧字段名是错的★：修682 写的是 f_104603_，1.20.1 SRG 里
                //   ClientLevel 的 entityStorage 是 f_171631_（f_104603_ 根本不存在）。
                //   于是探针第一次调用就 NoSuchFieldException → broken=true → 整局静默，
                //   P1「FPS 0 / 实体数量级」到现在**一次数据都没有**（16:09 局线程栈依旧卡在 Frustum）。
                try {
                    f = ClientLevel.class.getDeclaredField("f_171631_");
                } catch (NoSuchFieldException dev) {
                    f = ClientLevel.class.getDeclaredField("entityStorage");
                }
                f.setAccessible(true);
                storageField = f;
            }
            Object mgr = f.get(lv);
            if (mgr == null) {
                return -1;
            }
            Method m = countMethod;
            if (m == null) {
                // 【修686】★方法名也要用 SRG★：生产环境运行时方法名是 m_157657_，没有 count()。
                //   17:06 局实证：NoSuchMethodException: TransientEntitySectionManager.count()
                //   ⇒ 探针又整体 broken（字段修好了、方法没修，同一类错误第二半）。
                try {
                    m = mgr.getClass().getMethod("m_157657_");
                } catch (NoSuchMethodException dev) {
                    m = mgr.getClass().getMethod("count");
                }
                m.setAccessible(true);
                countMethod = m;
            }
            Object r = m.invoke(mgr);
            return r instanceof Integer i ? i.intValue() : -1;
        } catch (Throwable t) {
            if (!broken) {
                broken = true;
                // 【修684】第一次失败必须留证：旧实现只进静默环，日志里看不出"探针从来没跑起来"。
                GuardEvents.report("【修682 实体数】探针不可用（字段/方法反射失败）⇒ 本局没有实体数："
                        + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
            SilentWatch.note("EntityCountProbe.count", t);
            return -1;
        }
    }

    /**
     * 【修686】渲染普查：客户端卡在 {@code LevelRenderer.setupRender} 时，只有实体数不够 ——
     * 那个方法逐帧遍历的是 **实体段/区块段**（{@code viewArea.chunks}），实体数正常也可能卡。
     * 同时把玩家坐标是否有限也带上：17:06 局客户端被写到 (-999,-999,-999) 再变 NaN，
     * 之后渲染线程就钉死在 setupRender（三局同一签名）。
     */
    private static String census(net.minecraft.client.Minecraft mc) {
        try {
            StringBuilder b = new StringBuilder();
            net.minecraft.client.renderer.LevelRenderer lr = mc == null ? null : mc.levelRenderer;
            if (lr == null) {
                return "渲染器=null";
            }
            int sections = -1;
            try {
                java.lang.reflect.Field vf = net.minecraft.client.renderer.LevelRenderer.class
                        .getDeclaredField("f_109469_");
                vf.setAccessible(true);
                Object viewArea = vf.get(lr);
                if (viewArea != null) {
                    java.lang.reflect.Field cf = viewArea.getClass().getDeclaredField("f_110843_");
                    cf.setAccessible(true);
                    Object arr = cf.get(viewArea);
                    sections = arr == null ? -1 : java.lang.reflect.Array.getLength(arr);
                }
            } catch (Throwable ignored) {
                /* 允许：字段名变化时只是少一项 */
            }
            b.append("区块段=").append(sections);
            b.append(" 渲染距离=").append(mc.options == null ? -1 : mc.options.getEffectiveRenderDistance());
            if (mc.player != null) {
                double x = mc.player.getX(), y = mc.player.getY(), z = mc.player.getZ();
                boolean finite = Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
                b.append(" 坐标=").append(finite
                        ? ((int) x + "," + (int) y + "," + (int) z)
                        : ("非有限(" + x + "," + y + "," + z + ")"));
            }
            return b.toString();
        } catch (Throwable t) {
            return "普查失败:" + t.getClass().getSimpleName();
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "实体数=巡" + ROUNDS.get() + "/峰" + PEAK.get()
                + (lastCount >= 0 ? "/末" + lastCount : "") + "（" + last + "）";
    }
}
