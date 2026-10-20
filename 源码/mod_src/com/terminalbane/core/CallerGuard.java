package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修343-W12 · 调用者来源守卫】（红队第四轮 W12「借刀杀人」）
 *
 * <p>推演结论：我方攻击性 API 全是 {@code public static}，而且**就在游戏类加载器里可见**：
 * {@code BaneCore.execute} / {@code EntityPurge.sweepInCaseTypes} / {@code TypePurge.sweepType} /
 * {@code StoragePurger.purge} … ⇒ 第三方 mod 可以**直接调用我方 API**（借我们的手执行处决/清场），
 * 甚至诱导我方把**玩家**当目标清掉（自家武器反打）。
 *
 * <p>刀法：在攻击性 API 入口加一道**调用者来源判定** —— 读调用栈，看「第一个真实调用者」是不是
 * {@code com.terminalbane.} 自己的类；不是就**拒绝执行并留证**（判据客观、不点名任何 mod）。
 *
 * <p>纪律：判定只读栈、不做任何副作用；本类**不得**用于 HookBridge 的桥方法（桥的调用者本来就是
 * 原版类，属于合法外部调用）。
 */
public final class CallerGuard {

    private static final AtomicLong EXTERNAL = new AtomicLong();
    private static volatile String lastNote = "";
    /** 【修425】最近一次被判"外部"的调用者类全名（定位借刀来源用）。 */
    private static volatile String lastCaller = "";

    private CallerGuard() {
    }

    /** 外部调用累计次数（可视面用）。 */
    public static long externalCalls() {
        return EXTERNAL.get();
    }

    /** 最近一次拦截描述。 */
    public static String lastNote() {
        return lastNote;
    }

    /** 一行摘要。 */
    public static String summary() {
        try {
            long n = EXTERNAL.get();
            if (n == 0L) {
                return "借刀拦截=0";
            }
            return "借刀拦截=" + n + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            return "借刀拦截=?";
        }
    }

    /**
     * 是否「我方内部调用」。
     *
     * @param selfClass 调用点所在类的全名（例如 {@code com.terminalbane.core.BaneCore}）
     * @return true = 我方自己调的（放行）；false = 外部（原版/框架/第三方）调用 ⇒ 应拒绝
     */
    /**
     * 【接手轮 · 复核 P1-4】**"自己人"必须是真自己人**：类名在我们包下 **且** 来源 jar 就是我们自己那个。
     *
     * <p>要治的病：原判据只看 `cn.startsWith("com.terminalbane.")` ⇒ 对手只要把类**命名**成
     * `com.terminalbane.任意`，它的栈帧就会被当成"我方内层"跳过 ⇒ 一路 `continue` 到框架帧
     * ⇒ 最终 `return true`（放行）⇒ **借刀调用我方致命 API 成功**。修603 设这道闸的整个目的就没了。
     *
     * <p>判据异常时**保守当外部**（宁可多拒一次，也不放行借刀）。
     */
    private static boolean isOurs(Class<?> c) {
        try {
            return c != null && c.getName().startsWith("com.terminalbane.")
                    && ClassOrigin.isSelfClass(c);
        } catch (Throwable t) {
            return false;   // 保守：判不出来就不当自己人
        }
    }

    public static boolean isInternalCaller(String selfClass) {
        try {
            // 【接手轮 · 复核 P1-4】改用 StackWalker 拿**类引用**（getStackTrace 只有类名，无法查来源）。
            //   显式打开 REFLECT/HIDDEN 帧，保持与原来 getStackTrace() 的帧集合一致（后面那些
            //   java.* / java.lang.invoke.* 白名单就是为它们写的）。
            java.util.List<java.lang.StackWalker.StackFrame> frames = java.lang.StackWalker.getInstance(
                            java.util.EnumSet.of(
                                    java.lang.StackWalker.Option.RETAIN_CLASS_REFERENCE,
                                    java.lang.StackWalker.Option.SHOW_REFLECT_FRAMES,
                                    java.lang.StackWalker.Option.SHOW_HIDDEN_FRAMES))
                    .walk(s -> s.collect(java.util.stream.Collectors.toList()));
            boolean seenSelf = false;
            for (int i = 0; i < frames.size(); i++) {
                java.lang.StackWalker.StackFrame fr = frames.get(i);
                if (fr == null) {
                    continue;
                }
                Class<?> declaring = fr.getDeclaringClass();
                String cn = declaring == null ? fr.getClassName() : declaring.getName();
                if (!seenSelf) {
                    if (cn.equals(selfClass)) {
                        seenSelf = true;
                    }
                    continue;
                }
                if (isOurs(declaring)) {
                    continue; // 我方内层继续往上找（★必须是真自己人，见 isOurs）
                }
                // JDK 基础设施（反射 / 线程 / lambda 调度）不算"真实调用者"，继续往上
                if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                        || cn.startsWith("java.lang.invoke.")) {
                    continue;
                }
                // 【修425】★误伤治理★：原版 / Forge / ModLauncher / 依赖库 也是**合法调用链**——
                //   我方攻击 API 绝大多数是被「事件分发」（ServerTick/AttackEntity/EntityJoin…）
                //   或原版玩法路径调起的，栈里必然有 net.minecraftforge.eventbus / net.minecraft.*
                //   帧。旧判据把这里当"外部"⇒ **自家的清场/处决被自己拒掉**（实机：
                //   BaneCore.execute 第 152 次、TypePurge.sweepType 第 167 次、
                //   EntityPurge.sweepInCaseTypes 第 172 次全被拒 ⇒ 复活型目标（混沌凋零）打不死）。
                //   现在：只有"第一个真实帧是**第三方模组**（不在框架白名单里）"才判外部。
                if (cn.startsWith("net.minecraft.") || cn.startsWith("net.minecraftforge.")
                        || cn.startsWith("cpw.mods.") || cn.startsWith("com.mojang.")
                        || cn.startsWith("org.lwjgl.") || cn.startsWith("com.google.")
                        || cn.startsWith("io.netty.") || cn.startsWith("org.spongepowered.")
                        || cn.startsWith("oshi.") || cn.startsWith("com.github.")
                        || cn.startsWith("it.unimi.") || cn.startsWith("net.fabricmc.")
                        // 【车45EV-TB ·修616-H1】启动器/宿主基础设施也属合法调用链：
                        //   实机铁证（2026-10-03 16:11:04）：**放傀儡**时栈里有 `mio.Wrapper`（FCL 启动器的
                        //   Hook 包装）⇒ 旧白名单没含它 ⇒ 被当成"第三方"⇒ 位置写入被误拦 ⇒ 傀儡落不到位。
                        || cn.startsWith("mio.") || cn.startsWith("com.tungsten.")
                        || cn.startsWith("kotlin.") || cn.startsWith("org.jetbrains.")
                        || cn.startsWith("org.slf4j.")) {
                    continue; // 合法调用链 ⇒ 继续往上，让"真凶"现形
                }
                lastCaller = cn;
                return false; // 第一个真实帧 = 第三方 ⇒ 借刀调用，拒绝
            }
            return true; // 栈里全是我方（或找不到 self）⇒ 放行
        } catch (Throwable t) {
            SilentWatch.note("CallerGuard.stack", t);
            return true; // 判定失败时放行（宁漏勿误伤自家逻辑）
        }
    }

    /** 拒绝一次外部调用并留证（节流）。 */
    public static void report(String api, String detail) {
        try {
            long n = EXTERNAL.incrementAndGet();
            lastNote = api;
            GuardEvents.reportThrottled("callerguard:" + api,
                    "[修343-W12 借刀拦截] 外部调用我方攻击性 API：" + api + "（第 " + n + " 次）⇒ 已拒绝执行"
                            + "｜调用者=" + lastCaller
                            + (detail == null || detail.length() == 0 ? "" : "｜" + detail));
        } catch (Throwable t) {
            SilentWatch.note("CallerGuard.report", t);
        }
    }
}