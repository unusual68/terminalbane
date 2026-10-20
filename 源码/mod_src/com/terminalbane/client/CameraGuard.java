package com.terminalbane.client;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.SilentWatch;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45EL · 修601】<b>相机守卫（CameraGuard）</b>——赛道B ①：无输入被迫转向 ⇒ 告警。
 *
 * <p>挂接：{@code MouseInputTraceMixin}（MouseHandler.onMove）在鼠标**真的产生位移**时打点；
 * 本类每 tick 比对玩家 yaw/pitch 变化：<b>鼠标无位移（>500ms 无打点）且</b>
 * 单拍 |Δyaw|>45°，或连续 3 拍同向 |Δyaw|≥15° ⇒ 告警（可选写回上一帧朝向，默认只告警）。
 *
 * <p>豁免（自家合法转视角）：GUI 打开／暂停／死亡／骑乘；<b>剑·锁定目标</b>（潜行持剑，视角被平滑拧向目标）。
 * 开关：{@code cameraGuard}（告警）／{@code cameraGuardRestore}（写回，默认关）。
 */
public final class CameraGuard {

    private static final AtomicLong SAMPLES = new AtomicLong();
    private static final AtomicLong ALERTS = new AtomicLong();
    private static final AtomicLong RESTORES = new AtomicLong();

    private static volatile long lastMouseMs;
    private static volatile float lastYaw;
    private static volatile float lastPitch;
    private static volatile float lastDelta;
    private static volatile int streak;
    private static volatile boolean hasLast;
    private static volatile String lastNote = "";
    /** 【修603】被拒的外部打点次数（防伪造自证）。 */
    private static final AtomicLong REJECTS = new AtomicLong();
    /** 【修603】传送/维度豁免用。 */
    private static volatile String lastDim = "";
    private static volatile boolean hasPos;
    private static volatile double lastX;
    private static volatile double lastY;
    private static volatile double lastZ;

    private CameraGuard() {
    }

    /** 鼠标真的产生位移时打点——【修603】只认 {@code MouseInputTraceMixin} 的调用（轻量栈验，防外部打卡屏蔽“被迫转向”告警）。 */
    public static void markMouseInput() {
        try {
            // 【接手轮 · 复核 P2】★限深 StackWalker★：原来 `new Throwable().getStackTrace()` 会把**整条栈**
            //   抓下来（主线程 50+ 帧），而本方法是**鼠标每次位移**都走的（MouseInputTraceMixin 转发）
            //   ⇒ 高频大分配。我们只需看最上面 8 帧里有没有那个 mixin；反伪造语义不变。
            boolean via = java.lang.StackWalker.getInstance()
                    .walk(frames -> frames.limit(8)
                            .anyMatch(fr -> "com.terminalbane.mixin.MouseInputTraceMixin".equals(fr.getClassName())));
            if (!via) {
                REJECTS.incrementAndGet();
                return;
            }
        } catch (Throwable ignored) {
        }
        lastMouseMs = TrustedClock.monoMillis();
    }

    /** 客户端每 tick 调用（由 ClientEvents 挂）。 */
    public static void tick() {
        try {
            if (!BaneConfig.clientHooks || !BaneConfig.cameraGuard) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) {
                return;
            }
            if (mc.screen != null || mc.isPaused()) {
                hasLast = false;
                return;
            }
            if (mc.player.isDeadOrDying() || mc.player.isPassenger() || mc.player.tickCount < 100) {
                hasLast = false;
                return;
            }
            // 【修603】传送/维度切换豁免：维度变化或一步位移 >16 格 ⇒ 重置基线（不告警）
            try {
                String dim = mc.level.dimension().location().toString();
                if (!dim.equals(lastDim)) {
                    lastDim = dim;
                    hasLast = false;
                    hasPos = false;
                }
                double px = mc.player.getX();
                double py = mc.player.getY();
                double pz = mc.player.getZ();
                if (hasPos) {
                    double ddx = px - lastX;
                    double ddy = py - lastY;
                    double ddz = pz - lastZ;
                    if (ddx * ddx + ddy * ddy + ddz * ddz > 256.0D) {
                        hasLast = false;
                        lastX = px;
                        lastY = py;
                        lastZ = pz;
                        return;
                    }
                }
                lastX = px;
                lastY = py;
                lastZ = pz;
                hasPos = true;
            } catch (Throwable ignored) {
            }
            // 自家锁定（剑·锁定目标：潜行持剑会把视角平滑拧向目标）⇒ 豁免
            if (BaneConfig.swordLockOn && mc.player.isShiftKeyDown()) {
                update(mc.player.getYRot(), mc.player.getXRot());
                return;
            }
            float yaw = mc.player.getYRot();
            float pitch = mc.player.getXRot();
            if (!hasLast) {
                update(yaw, pitch);
                return;
            }
            float dy = Mth.wrapDegrees(yaw - lastYaw);
            long now = TrustedClock.monoMillis();
            boolean mouseFresh = (now - lastMouseMs) <= 500L;
            SAMPLES.incrementAndGet();
            if (!mouseFresh && Math.abs(dy) > 45.0F) {
                alert("单拍 Δyaw=" + (int) dy + "°");
                if (BaneConfig.cameraGuardRestore) {
                    restore();
                }
            } else if (!mouseFresh && Math.abs(dy) >= 15.0F
                    && Math.abs(lastDelta) >= 15.0F
                    && Math.signum(dy) == Math.signum(lastDelta)) {
                if (++streak >= 3) {
                    streak = 0;
                    alert("连续同向急转（Δ≈" + (int) dy + "°×3）");
                    if (BaneConfig.cameraGuardRestore) {
                        restore();
                    }
                }
            } else {
                streak = 0;
            }
            lastDelta = dy;
            update(yaw, pitch);
        } catch (Throwable t) {
            SilentWatch.note("CameraGuard.tick", t);
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "相机=采" + SAMPLES.get() + "/警" + ALERTS.get() + "/回" + RESTORES.get()
                + "/拒" + REJECTS.get() + (lastNote.isEmpty() ? "" : "(" + lastNote + ")");
    }

    // ------------------------------------------------------------------ 内部

    private static void update(float yaw, float pitch) {
        lastYaw = yaw;
        lastPitch = pitch;
        hasLast = true;
    }

    private static void restore() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.player != null) {
                mc.player.setYRot(lastYaw);
                mc.player.setXRot(lastPitch);
                RESTORES.incrementAndGet();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void alert(String what) {
        try {
            ALERTS.incrementAndGet();
            lastNote = what;
            GuardEvents.reportThrottled("cam601",
                    "【相机守卫】无输入被迫转向：" + what + "｜写入者栈=" + firstFrame());
        } catch (Throwable ignored) {
        }
    }

    private static String firstFrame() {
        try {
            StackTraceElement[] st = new Throwable().getStackTrace();
            for (StackTraceElement f : st) {
                if (f == null) {
                    continue;
                }
                String cn = f.getClassName();
                if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                        || cn.startsWith("com.terminalbane.") || cn.startsWith("net.minecraft.")) {
                    continue;
                }
                return cn;
            }
        } catch (Throwable ignored) {
        }
        return "（未捕获）";
    }
}
