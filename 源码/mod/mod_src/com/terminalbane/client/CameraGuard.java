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
    /** 【20261222】最近一次本地玩家朝向写入现场（写入方法 + 完整调用栈），告警时打印。 */
    private static volatile String lastWriterStack = "";
    private static volatile long lastWriterAt = 0L;
    /** 我们自己在 restore() 里写回朝向时置位，避免把“回写”误记成外部写入者。 */
    private static volatile boolean restoring = false;

    private CameraGuard() {
    }

    /**
     * 鼠标真的产生位移时打点。
     * <p>【20261224 · 实机修复】旧实现只认栈里出现 {@code com.terminalbane.mixin.MouseInputTraceMixin}；
     * 但 Mixin 的 {@code @Inject} 会**内联进目标类** {@code MouseHandler.m_91561_}，生产栈帧是
     * {@code net.minecraft.client.MouseHandler#handler$...$terminalbane$mouseInput} 或内联后的
     * {@code MouseHandler#m_91561_}，mixin 类名永远不会出现 ⇒ 每次鼠标位移都被当伪造拒收
     * （REJECTS++、lastMouseMs 永不更新）⇒ CameraGuard 把**正常鼠标转视角**误报成“无输入被迫转向”
     * （上一局 13 条告警的写入者栈全部实锤来自 MouseHandler.turn）。
     * <p>现在接受：①开发/未内联时的 mixin 类帧；②内联后的 MouseHandler 帧（方法名含本 mixin 的唯一
     * handler 名，或就是 {@code m_91561_/onMove}）。仍拒绝其它任意第三方调用（不能靠随便调
     * markMouseInput 洗白被迫转向）。
     */
    public static void markMouseInput() {
        try {
            // 【接手轮 · 复核 P2】★限深 StackWalker★：原来 `new Throwable().getStackTrace()` 会把**整条栈**
            //   抓下来（主线程 50+ 帧），而本方法是**鼠标每次位移**都走的（MouseInputTraceMixin 转发）
            //   ⇒ 高频大分配。我们只需看最上面 8 帧里有没有真实鼠标输入帧；反伪造语义不变。
            boolean via = java.lang.StackWalker.getInstance()
                    .walk(frames -> frames.limit(8)
                            .anyMatch(fr -> {
                                String cn = fr.getClassName();
                                if ("com.terminalbane.mixin.MouseInputTraceMixin".equals(cn)) {
                                    return true;
                                }
                                if ("net.minecraft.client.MouseHandler".equals(cn)) {
                                    String mn = fr.getMethodName();
                                    return mn != null && (mn.contains("terminalbane$mouseInput")
                                            || "m_91561_".equals(mn) || "onMove".equals(mn));
                                }
                                return false;
                            }));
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
            if (!com.terminalbane.core.DefenseSeal.clientHooks() || !BaneConfig.cameraGuard) {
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
            // 【20261224】第二道兜底：写入者栈明确是 MouseHandler（m_91561_ 鼠标输入路径）且写入刚发生
            //   ⇒ 这是真实鼠标转视角（即使 onMove 打点因内联/改名/热重载漏了一次）。
            if (!mouseFresh && lastWriterAt > 0L && now - lastWriterAt <= 500L) {
                String ws = lastWriterStack;
                if (ws != null && ws.contains("net.minecraft.client.MouseHandler#m_91561_")) {
                    mouseFresh = true;
                }
            }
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

    /** 【20261222】最近一次本地玩家朝向写入现场（doctor 显示；无则空串）。 */
    public static String lastWriterStack() {
        String s = lastWriterStack;
        return s == null ? "" : s;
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
                restoring = true;
                try {
                    mc.player.setYRot(lastYaw);
                    mc.player.setXRot(lastPitch);
                } finally {
                    restoring = false;
                }
                RESTORES.incrementAndGet();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【20261222】由 {@code RotationWriteTraceMixin} 在本地玩家 setYRot/setXRot 的 HEAD 调用：
     * 只有值真的变了才记，并把**写入那一刻的完整调用栈**存下来（最近一次）。
     * 告警时不再抓 tick 末尾的栈（那时真正的写入者早已返回，只能抓到 ASMEventHandler）。
     */
    public static void noteRotationWrite(Object self, boolean yaw, float newValue) {
        try {
            if (restoring) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || self != mc.player) {
                return;
            }
            float cur = yaw ? mc.player.getYRot() : mc.player.getXRot();
            if (Math.abs(newValue - cur) < 0.05F) {
                return;
            }
            String stack = fullWriteStack(16);
            if (stack.isEmpty()) {
                return;
            }
            lastWriterStack = (yaw ? "setYRot" : "setXRot") + " Δ=" + Math.round(newValue - cur) + "°｜" + stack;
            lastWriterAt = TrustedClock.monoMillis();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 写入现场完整栈（从调用者开始，过滤掉本类与 mixin 的转发帧；保留类#方法:行）。
     * <p>【20261222 · 参考 ms91《StackWalker》】改用 {@code StackWalker(SHOW_HIDDEN_FRAMES)}：
     * {@code new Throwable().getStackTrace()} 默认拿不到隐藏帧（lambda 代理 / MethodHandle / 反射生成类），
     * 对方若经隐藏类/句柄转调，写入者会从栈上消失；StackWalker 的 SHOW_HIDDEN_FRAMES 能把它们列出来。
     */
    private static String fullWriteStack(int max) {
        try {
            String s = java.lang.StackWalker.getInstance(
                    java.util.Set.of(java.lang.StackWalker.Option.SHOW_HIDDEN_FRAMES))
                    .walk(frames -> {
                        StringBuilder sb = new StringBuilder(256);
                        int[] shown = {0};
                        boolean[] started = {false};
                        frames.forEach(f -> {
                            if (shown[0] >= max) {
                                return;
                            }
                            String cn = f.getClassName();
                            if (!started[0]) {
                                if (cn.startsWith("java.lang.Throwable") || cn.equals("java.lang.Thread")
                                        || cn.startsWith("com.terminalbane.client.CameraGuard")
                                        || cn.startsWith("com.terminalbane.mixin.RotationWriteTraceMixin")) {
                                    return;
                                }
                                started[0] = true;
                            }
                            if (shown[0] > 0) {
                                sb.append(" ← ");
                            }
                            sb.append(cn).append('#').append(f.getMethodName()).append(':').append(f.getLineNumber());
                            shown[0]++;
                        });
                        return sb.toString();
                    });
            return s == null ? "" : s;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void alert(String what) {
        try {
            ALERTS.incrementAndGet();
            lastNote = what;
            String ws = lastWriterStack;
            if (ws == null || ws.isEmpty()) {
                ws = "（未捕获到朝向写入；可能是直接改字段）";
            } else if (ws.length() > 1400) {
                ws = ws.substring(0, 1400) + "…";
            }
            long age = lastWriterAt > 0L ? Math.max(0L, TrustedClock.monoMillis() - lastWriterAt) : -1L;
            GuardEvents.reportThrottled("cam601",
                    "【相机守卫】无输入被迫转向：" + what + "｜写入者栈=" + ws
                            + (age >= 0L ? "｜距上次朝向写入=" + age + "ms" : ""));
        } catch (Throwable ignored) {
        }
    }
}
