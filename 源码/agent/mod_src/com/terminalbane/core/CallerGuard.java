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

    /**
     * 【修1119】StackWalker 实例**静态复用**。
     *
     * <p>旧写法在每个判定方法里现取 {@code StackWalker.getInstance(...)}：实例本身不贵，但配合
     * {@code collect(Collectors.toList())} 会把**整个栈帧列表**分配一遍。本方法有 40 个调用点，
     * 其中 {@code Suppressor.enterBypass}（每次自家写血）、{@code MassKill}、{@code Exterminate}、
     * {@code DeathGuard} 都在伤害热路径上 ⇒ 每秒数百次全栈分配，是手机端 GC 抖动的来源之一。
     *
     * <p><b>注意（不要做缓存）</b>：判据必须每次直读真实栈。对手会改写
     * {@code Throwable.getStackTrace} / {@code Thread.getStackTrace} / {@code StackWalker.walk} /
     * {@code Thread.getAllStackTraces} 四条路来隐藏帧（见 {@code BaneModRegistry} 修1220），
     * 把结果缓存起来等于把校验键交给对手。这里只省"实例创建 + 全栈拷贝"，不省"每次重读"。
     */
    private static final java.lang.StackWalker WALKER = java.lang.StackWalker.getInstance(
            java.util.EnumSet.of(
                    java.lang.StackWalker.Option.RETAIN_CLASS_REFERENCE,
                    java.lang.StackWalker.Option.SHOW_REFLECT_FRAMES,
                    java.lang.StackWalker.Option.SHOW_HIDDEN_FRAMES));

    /**
     * 只保留类引用（**不含**反射/隐藏帧）——给 {@code skip(n)} 语义敏感的调用点用。
     * 帧集合必须与旧写法逐帧一致，否则 skip(2) 会落到另一帧上（修696 就踩过这个坑）。
     */
    private static final java.lang.StackWalker WALKER_PLAIN = java.lang.StackWalker.getInstance(
            java.util.EnumSet.of(java.lang.StackWalker.Option.RETAIN_CLASS_REFERENCE));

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

    /** 【修696】白名单帧的**来源**校验：名字像框架、来源却在 /mods/ 或可写目录 = 冒充。
     *  修696 之前这一侧只按类名前缀跳过 ⇒ 第三方在自己 jar 里定义 com.google.foo.X 就能让
     *  "第一个真实帧" 被跳过、一路 return true。判不出来时保守当冒充（宁可多拒）。 */
    private static boolean spoofedFramework(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            return ClassOrigin.fromMods(c) || ClassOrigin.fromWritable(c);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 【修952】栈上是否有指定我方类（供 BaneBridge 这类"内部 HTTP 写面"证明自己）。 */
    public static boolean stackHasOurs(String fqcn) {
        try {
            StackTraceElement[] st = Thread.currentThread().getStackTrace();
            for (int i = 0; i < st.length; i++) {
                if (st[i] != null && fqcn.equals(st[i].getClassName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return false;
    }

    /**
     * 【修1029】只校验"直接调用者"是否我方（StackWalker 版）。
     *
     * <p>为什么需要单独的直调版本：{@link #isInternalCaller} 是全栈扫描——只要链上有第三方帧就判外部。
     * 但 {@code AgentBridge.noteBehavior} 的合法调用链是"我方 mixin 注入在第三方类里 → 我方 mixin 方法
     * → AgentBridge"，栈上必然有第三方帧；全栈扫描会把合法证据投递也拒掉（agent 侧因此改用
     * requireDirectCaller）。本方法只认紧扣 AgentBridge 的那一帧，并且必须是我方 jar 的真类
     * （命名伪装挡在外面）。
     */
    public static boolean directCallerIsOurs(Class<?> selfClass) {
        try {
            // 【修1119】静态 WALKER + 惰性迭代（不 collect 全栈）
            return WALKER.walk(frames -> {
                boolean seenSelf = false;
                java.util.Iterator<java.lang.StackWalker.StackFrame> it = frames.iterator();
                while (it.hasNext()) {
                    java.lang.StackWalker.StackFrame fr = it.next();
                    if (fr == null) {
                        continue;
                    }
                    Class<?> declaring = fr.getDeclaringClass();
                    String cn = declaring == null ? fr.getClassName() : declaring.getName();
                    if (!seenSelf) {
                        if (selfClass != null && cn.equals(selfClass.getName())) {
                            seenSelf = true;
                        }
                        continue;
                    }
                    if (cn.startsWith("java.") || cn.startsWith("jdk.") || cn.startsWith("sun.")
                            || cn.startsWith("com.sun.")) {
                        continue;
                    }
                    return isOurs(declaring);
                }
                return false;   // 判不出来 ⇒ 保守当外部
            });
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isInternalCaller(String selfClass) {
        try {
            // 【接手轮 · 复核 P1-4】改用 StackWalker 拿**类引用**（getStackTrace 只有类名，无法查来源）。
            //   显式打开 REFLECT/HIDDEN 帧，保持与原来 getStackTrace() 的帧集合一致（后面那些
            //   java.* / java.lang.invoke.* 白名单就是为它们写的）。
            // 【修1119】静态 WALKER + 惰性迭代：不再把整个栈 collect 成 List。
            //   判据逻辑与旧版逐行一致，只换遍历方式；**不要加结果缓存**（见类注释）。
            return WALKER.walk(s -> {
                boolean seenSelf = false;
                java.util.Iterator<java.lang.StackWalker.StackFrame> it = s.iterator();
                while (it.hasNext()) {
                    java.lang.StackWalker.StackFrame fr = it.next();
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
                    //   EntityPurge.sweepInCaseTypes 第 172 次全被拒 ⇒ 复活型目标（篡改型Boss）打不死）。
                    // 【修1244】盟友 mod 的调用链视为合法（用户明确整体信任的白名单）：
                    //   否则盟友经事件链调我方 API 会被当"借刀"拒绝，导致其功能失效。
                    if (AllyMods.isAlly(cn)) {
                        continue;
                    }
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
                        // 【修696】名字像框架 ≠ 来源是框架：/mods/ 或可写目录里的同名包是冒充。
                        if (spoofedFramework(declaring)) {
                            lastCaller = cn;
                            return false;
                        }
                        continue; // 合法调用链 ⇒ 继续往上，让"真凶"现形
                    }
                    lastCaller = cn;
                    return false; // 第一个真实帧 = 第三方 ⇒ 借刀调用，拒绝
                }
                return true; // 栈里全是我方（或找不到 self）⇒ 放行
            });
        } catch (Throwable t) {
            SilentWatch.note("CallerGuard.stack", t);
            return true; // 判定失败时放行（宁漏勿误伤自家逻辑）
        }
    }

    /**
     * 【修693】**只看直接调用者**是否是“真自己人”。
     *
     * <p>为什么不能一律用 {@link #isInternalCaller(String)}：恢复/清理 API 常常跑在**对手的调用栈里**
     * （ExternalEntity.killPlayer → ServerPlayer.die → 我方 shouldBlockDeath → writeRaw）。全栈判定会看到
     * 深层的对手帧，把“我方在对手栈里自救”误判成借刀 ⇒ 修复写不进去。对这些 API，只要求**直接调用者**
     * 是我方类；第三方直接调用仍然会被拒。
     *
     * <p>【修696 · 关键】栈帧：0 = 本方法，1 = 调用本方法的**被守卫 API 方法**（writeRaw / markRealDeath /
     * Reentry.enter…），2 才是“API 的调用者”。修693 写成了 skip(1)，实际检查的是被守卫方法自己（永远是我方）
     * ⇒ 所有入口在行为上全放行（账本 L-141；出货 jar 离线复现）。
     */
    public static boolean isImmediateInternalCaller() {
        try {
            Class<?> caller = WALKER_PLAIN
                    .walk(s -> s.skip(2).findFirst()
                            .map(java.lang.StackWalker.StackFrame::getDeclaringClass)
                            .orElse(null));
            return isOurs(caller);
        } catch (Throwable t) {
            SilentWatch.note("CallerGuard.immediate", t);
            return false; // 判不出来就不放行（这些 API 被误拒的后果是“少一次修复”，不是误杀）
        }
    }

    /**
     * 【修693】**直接调用者是“我方 mixin handler”**也算自己人。
     *
     * <p>背景：mixin 方法被合并进原版目标类，调用 {@code Reentry.enter()} 时直接调用者帧是
     * {@code net.minecraft.world.entity.LivingEntity} 而不是 {@code com.terminalbane.mixin.*}；
     * 只认包名的闸会把我们自己的清理动作误拒。
     *
     * <p>判据：直接调用者类必须是**我们确实注入过的原版目标类**，且方法名带 mixin 痕迹
     * （{@code terminalbane$} / {@code handler$}）。第三方无法给已加载的原版类加方法；
     * 若它用 agent 改了原版类，那已经是执行代层，不在本闸的承诺内。
     *
     * <p>【修696】与 isImmediateInternalCaller 同型：0 = 本方法，1 = Reentry.enter，2 = enter 的调用者；
     * 修693 的 skip(1) 查的是 Reentry.enter 自己（我方）⇒ 外部可以 enter 并永久留在放行态。
     */
    private static final java.util.Set<String> MIXIN_REENTRY_TARGETS =
            new java.util.HashSet<>(java.util.Arrays.asList(
                    "net.minecraft.world.entity.LivingEntity",
                    "net.minecraft.network.syncher.SynchedEntityData"));

    public static boolean isInternalOrMixinHandler() {
        try {
            java.lang.StackWalker.StackFrame f = WALKER_PLAIN
                    .walk(s -> s.skip(2).findFirst().orElse(null));
            if (f == null) {
                return false;
            }
            Class<?> caller = f.getDeclaringClass();
            if (isOurs(caller)) {
                return true;
            }
            if (caller == null || !MIXIN_REENTRY_TARGETS.contains(caller.getName())) {
                return false;
            }
            String m = f.getMethodName();
            return m != null && (m.contains("terminalbane$") || m.startsWith("handler$"));
        } catch (Throwable t) {
            SilentWatch.note("CallerGuard.mixinHandler", t);
            return false;
        }
    }

    // ================= 【修993】借刀三档：定深判定（通用做法：within1/5/10） =================
    //
    // 全栈判定每次要收集整条栈（分配 List）；热路径上只在"顶层进入"用得起。
    // 外部模组 的做法是只走最近 N 帧，并单独处理 mixin 注入帧（handler$ / terminalbane$）——
    // 这里补一组定深版本：成本固定，适合放进每次执行前的快速判定。

    /** 这一帧是否"不值得当调用者"：我方、JDK、框架、mixin 注入帧。 */
    private static boolean boringFrame(Class<?> c, String method) {
        try {
            if (c == null) {
                return true;
            }
            if (isOurs(c)) {
                return true;
            }
            String n = c.getName();
            // 【修1244】盟友帧视为"无趣帧"（合法调用链），不当外部借刀来源
            if (AllyMods.isAlly(n)) {
                return true;
            }
            if (n.startsWith("java.") || n.startsWith("jdk.") || n.startsWith("sun.")
                    || n.startsWith("net.minecraft.") || n.startsWith("net.minecraftforge.")
                    || n.startsWith("cpw.mods.") || n.startsWith("com.mojang.")
                    || n.startsWith("org.spongepowered.") || n.startsWith("it.unimi.")
                    || n.startsWith("io.netty.") || n.startsWith("org.lwjgl.")
                    || n.startsWith("mio.") || n.startsWith("com.tungsten.")) {
                return true;
            }
            // mixin 注入帧：方法名带 terminalbane$ / handler$（外部模组 的 isCalledFromOtherModWithin1ExceptMixin 同款）
            String m = method == null ? "" : method;
            return m.contains("terminalbane$") || m.startsWith("handler$");
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 【修993】只看最近 {@code depth} 个"真实帧"，命中第三方模组 ⇒ true（借刀）。
     *
     * <p>成本固定（不收集整栈）；判定与 {@link #isInternalCaller(String)} 同源：跳过我方/JDK/框架/
     * mixin 注入帧后，第一个真实帧属于第三方就判借刀。
     *
     * @param depth 1 / 5 / 10 这类小窗口；内部钳到 [1,64]
     */
    public static boolean calledByOtherMod(final int depth) {
        try {
            final int d = Math.max(1, Math.min(64, depth));
            return WALKER_PLAIN
                    .walk(s -> s.skip(1)
                            .filter(fr -> fr != null && !boringFrame(fr.getDeclaringClass(), fr.getMethodName()))
                            .limit(d)
                            .anyMatch(fr -> {
                                Class<?> c = fr.getDeclaringClass();
                                return c != null && !isOurs(c) && !boringFrame(c, fr.getMethodName());
                            }));
        } catch (Throwable t) {
            SilentWatch.note("CallerGuard.depth", t);
            return false;
        }
    }

    /** 【修993】直接调用者是不是第三方（跳过一个 mixin handler 帧，与 外部模组 的 ExceptMixin 同口径）。 */
    public static boolean immediateCallerIsOtherMod() {
        return calledByOtherMod(1);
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