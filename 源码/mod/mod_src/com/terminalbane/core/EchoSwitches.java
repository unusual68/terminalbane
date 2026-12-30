package com.terminalbane.core;

import com.terminalbane.client.AgentBridge;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 【20261223 · 通用全局拦截】集中管理“全局”开关的落地动作。
 *
 * <p>开关本身在 {@link BaneConfig}（K 界面【高级→全局拦截】/ APK tune / 配置文件均可改）；本类负责把
 * 布尔值变成实际动作并做状态对账（每 500ms 一次，K 界面/APK 直接改字段也能在下一次 tick 生效）：
 * <ul>
 *   <li>{@code echoSoftShell} ⇒ agent {@code structuralMode=ALL} + {@code allReturnAuto=true} + 重转换；关 ⇒ 退出 ALL、恢复 V,Z：
 *       <b>控制器全局全返回（{@code allReturnEnabled}）开着时保留全局（V,Z+auto/structural=true），否则全关并恢复</b>；</li>
 *   <li>{@code echoGlobalMixinStrip} ⇒ agent {@code applyGlobalMixinStrip(true/false)}（重转换含 handler$/mixin$/foreign$ 的宿主）；</li>
 *   <li>{@code echoGlobalEventGate} ⇒ 每 500ms {@link BusGuard#purgeThirdPartyListeners()}（全局事件闸门）；</li>
 *   <li>{@code echoGlobalCallStrip} ⇒ 记录原值后强制打开 agent 的 reflectGuard/fileGuard/thread/exit/Unsafe/autoScope 等基础守卫；关 ⇒ 恢复原值。</li>
 *   <li>【20261224 · task-11】{@code echoClinitCatch / echoFmlSink / echoModelFallback / echoFieldProtect / echoLoopGuard}
 *       ⇒ 对 agent 同名 CFG 布尔键做 {@code runtimeOnly} 热写（true/false）；agent 心跳/脉冲检测到变化后热重转换
 *       FML/模型/clinit/字段/循环目标（mod 侧不写 agent 文件、不触发热重载）。默认全开（全局默认）。</li>
 * </ul>
 * 原有 4 项默认关；新 5 项（完整全局拦截）默认开。每项副作用（尤其全局事件闸门/软空壳会波及用户其它内容 mod）见各开关说明。
 */
public final class EchoSwitches {

    private static final String[] CALL_STRIP_KEYS = {
            "reflectGuard", "fileGuard", "blockThirdPartyUnsafe", "threadBlock",
            "threadMark", "interceptWhile", "exitGuard", "autoScope"
    };
    private static final Map<String, Boolean> CALL_STRIP_SAVED = new LinkedHashMap<String, Boolean>();

    private static volatile long lastTickMs = 0L;
    private static volatile long lastEventGateMs = 0L;
    private static final ListenerUpdate.Cadence eventCadence = new ListenerUpdate.Cadence();
    private static volatile boolean lastSoftShell = false;
    private static volatile boolean lastMixinStrip = false;
    private static volatile boolean lastCallStrip = false;
    /** 【20261224 · task-11】5 个新拦截开关的运行期已同步值（null=尚未向 agent 写入；agent 未就绪时保持 null 下轮重试）。 */
    private static volatile Boolean lastClinitCatch = null;
    private static volatile Boolean lastFmlSink = null;
    private static volatile Boolean lastModelFallback = null;
    private static volatile Boolean lastFieldProtect = null;
    private static volatile Boolean lastLoopGuard = null;

    private EchoSwitches() {
    }

    // ------------------------------------------------------------------ K 界面/设置入口

    public static void setSoftShell(boolean v, String why) {
        BaneConfig.echoSoftShell = v;
        save();
        try {
            applyNow("K界面(全局拦截软空壳)");
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setSoftShell", t);
        }
    }

    public static void setGlobalMixinStrip(boolean v, String why) {
        BaneConfig.echoGlobalMixinStrip = v;
        save();
        try {
            applyNow("K界面(全局Mixin抹除)");
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setGlobalMixinStrip", t);
        }
    }

    public static void setGlobalEventGate(boolean v, String why) {
        BaneConfig.echoGlobalEventGate = v;
        save();
        if (v) {
            try {
                BusGuard.purgeThirdPartyListeners();
                lastEventGateMs = TrustedClock.monoMillis();
            } catch (Throwable t) {
                SilentWatch.note("EchoSwitches.setGlobalEventGate", t);
            }
        }
        GuardEvents.reportThrottled("echoEventGate",
                "[全局拦截] 全局事件闸门=" + (v ? "开（会摘除其它 mod 的事件监听）" : "关"));
    }

    public static void setGlobalCallStrip(boolean v, String why) {
        BaneConfig.echoGlobalCallStrip = v;
        save();
        try {
            applyNow("K界面(全局调用剥除)");
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setGlobalCallStrip", t);
        }
    }

    /** 【20261224 · task-11】完整全局拦截 5 开关：clinitCatch。 */
    public static void setClinitCatch(boolean v, String why) {
        BaneConfig.echoClinitCatch = v;
        save();
        try {
            applyNow(why == null ? "K界面(clinit异常吞噬)" : why);
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setClinitCatch", t);
        }
    }

    /** 【20261224 · task-11】fmlSink。 */
    public static void setFmlSink(boolean v, String why) {
        BaneConfig.echoFmlSink = v;
        save();
        try {
            applyNow(why == null ? "K界面(FML异常兜底)" : why);
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setFmlSink", t);
        }
    }

    /** 【20261224 · task-11】modelFallback。 */
    public static void setModelFallback(boolean v, String why) {
        BaneConfig.echoModelFallback = v;
        save();
        try {
            applyNow(why == null ? "K界面(模型兜底)" : why);
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setModelFallback", t);
        }
    }

    /** 【20261224 · task-11】fieldProtect。 */
    public static void setFieldProtect(boolean v, String why) {
        BaneConfig.echoFieldProtect = v;
        save();
        try {
            applyNow(why == null ? "K界面(字段保护)" : why);
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setFieldProtect", t);
        }
    }

    /** 【20261224 · task-11】loopGuard。 */
    public static void setLoopGuard(boolean v, String why) {
        BaneConfig.echoLoopGuard = v;
        save();
        try {
            applyNow(why == null ? "K界面(循环保护)" : why);
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setLoopGuard", t);
        }
    }

    /**
     * 【20261224 · task-11】一键全开/全关本页全部全局开关（原有 4+2 项 + 新 5 项）。
     * <p>全开 = 完整全局拦截（含软空壳/全局Mixin抹除/事件闸门/调用剥除/全布尔清零/datapack 守卫/5 项新拦截）；
     * 全关 = 安全档（只留我方原有防御）。写入 BaneConfig 并保存，随后一次 applyNow 全部同步。
     */
    public static void setAll(boolean on, String why) {
        try {
            BaneConfig.echoSoftShell = on;
            BaneConfig.echoGlobalMixinStrip = on;
            BaneConfig.echoGlobalEventGate = on;
            BaneConfig.echoGlobalCallStrip = on;
            BaneConfig.echoClinitCatch = on;
            BaneConfig.echoFmlSink = on;
            BaneConfig.echoModelFallback = on;
            BaneConfig.echoFieldProtect = on;
            BaneConfig.echoLoopGuard = on;
            BaneConfig.scrubEntityBooleans = on;
            BaneConfig.echoDatapackNullGuard = on;
            save();
            if (on) {
                try {
                    BusGuard.purgeThirdPartyListeners();
                    lastEventGateMs = TrustedClock.monoMillis();
                } catch (Throwable t) {
                    SilentWatch.note("EchoSwitches.setAll.purge", t);
                }
            }
            applyNow(why == null ? "全部" : why);
            GuardEvents.reportThrottled("echoAll",
                    "[全局拦截] 全部全局开关=" + (on ? "开（完整全局拦截）" : "关（安全档）"));
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.setAll", t);
        }
    }

    private static void save() {
        try {
            BaneConfig.save();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【20261225 · 性能安全】启动安全复位：关闭会“全局改原版/第三方代码”或每 500ms 扫总线的高开销全局拦截开关。
     * <p>实机：这两个开关一旦持久化为 true（例如上一局点过【全局拦截】全部开启），每次进世界都会自动：
     * <ul>
     *   <li>global mixin strip：agent 扫 14k+ 类、挑出 ~108 个宿主（含 ClientPacketListener/Entity 等）分批 retransform
     *       → 客户端帧率掉到 1、服务端 40 秒追不上（多批、每批 32 个）；</li>
     *   <li>global event gate：每 500ms 摘一次第三方事件监听 → 额外 CPU 且破坏其它 mod 的事件行为。</li>
     * </ul>
     * 安全启动只清这三个（mix strip / event gate / call strip），保留用户本局后续在 K 界面【全局拦截】手动开启的能力；
     * 5 个较新的端口开关（clinit 捕获/FML sink/模型兜底/字段保护/循环保护）默认行为不变。
     *
     * @return true = 本次确实改了配置（做安全复位）
     */
    public static boolean startupSafeReset(String why) {
        try {
            boolean wasMix = BaneConfig.echoGlobalMixinStrip;
            boolean wasGate = BaneConfig.echoGlobalEventGate;
            boolean wasCall = BaneConfig.echoGlobalCallStrip;
            if (!wasMix && !wasGate && !wasCall) {
                return false;
            }
            BaneConfig.echoGlobalMixinStrip = false;
            BaneConfig.echoGlobalEventGate = false;
            BaneConfig.echoGlobalCallStrip = false;
            save();
            GuardEvents.reportThrottled("echoSafeStart",
                    "[全局拦截·启动安全复位] 已关闭 全局Mixin处理器抹除(" + wasMix + "→false)/全局事件闸门("
                            + wasGate + "→false)/全局调用剥除(" + wasCall + "→false)"
                            + "｜原因=" + (why == null ? "启动" : why)
                            + "｜避免进世界时整批重转原版宿主与每 500ms 摘监听拖低帧率；需要时在 K 界面【全局拦截】手动开启");
            return true;
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.startupSafeReset", t);
            return false;
        }
    }

    // ------------------------------------------------------------------ tick / 对账

    /** 由 GuardTicker/ImmortalCustody 每服务端 tick 调用（内部 500ms 节流）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastTickMs < 500L) {
                return;
            }
            lastTickMs = now;
            long _eApply = Prof.begin();
            try {
                applyNow("tick");
            } finally {
                Prof.end("Echo:ApplyNow", _eApply);
            }
            // 【20261224 · 全局拦截对等加固】主线程 agent 脉冲：在 MC 服务端主线程重挂被对手周期性摘掉的
            //   transformer，并按需触发对点名 transformer 的中性化（agent 内部 1s/1.5s 节流）。
            //   对手（全局拦截 2.0.0）每 200ms 扫杀非白名单线程（tb-* 后台线程会被盯上），所以关键自愈必须
            //   有一条主线程路径，不能只押在 Neutralizer/PremainGuard 的后台线程上。
            long _ePulse = Prof.begin();
            try {
                AgentBridge.pulseAgent();
            } catch (Throwable t) {
                SilentWatch.note("EchoSwitches.tick.pulse", t);
            } finally {
                Prof.end("Echo:AgentPulse", _ePulse);
            }
            if (!BaneConfig.echoGlobalEventGate) {
                eventCadence.record(0);
            } else if (now - lastEventGateMs >= eventCadence.intervalMs()) {
                lastEventGateMs = now;
                long _eGate = Prof.begin();
                try {
                    int n = BusGuard.purgeThirdPartyListeners();
                    eventCadence.record(n);
                    if (n > 0) {
                        GuardEvents.reportThrottled("echoEventGatePurge",
                                "[全局拦截] 第三方监听表减少 " + n + " 条（累计 "
                                        + BusGuard.GLOBAL_LISTENERS_PURGED.get() + " 条次，非去重；下次间隔≥"
                                        + eventCadence.intervalMs() + "ms）");
                    }
                } finally {
                    Prof.end("Echo:BusGate", _eGate);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.tick", t);
        }
    }

    /** 立即对账（可被 K 界面/启动同步直接调用）。 */
    public static void applyNow(String why) {
        // ① 全局软空壳
        boolean soft = BaneConfig.echoSoftShell;
        // 【20261223】运行期对账：agent 若发生任何配置热重载，allReturnAuto/allReturnStructural/structuralMode
        //   会被磁盘值冲回 false/V,Z（实测 02:37:10 热重载把 softshell 关掉）。这里每 500ms 核一次实际运行期值，
        //   发现丢失立即重新热写并 applyAllReturnNow（仍不写 agent 文件，不触发新的热重载）。
        boolean softLost = false;
        if (soft) {
            try {
                softLost = AgentBridge.isLoaded()
                        && (!"true".equalsIgnoreCase(AgentBridge.runtimeValue("allReturnAuto", "false"))
                        || !"true".equalsIgnoreCase(AgentBridge.runtimeValue("allReturnStructural", "false"))
                        || !"ALL".equalsIgnoreCase(AgentBridge.runtimeValue("structuralMode", "")));
            } catch (Throwable ignored) {
            }
        }
        if (soft != lastSoftShell || softLost) {
            lastSoftShell = soft;
            applySoftShell(soft, softLost ? "运行期对账(热重载后恢复)" : why);
        }
        // ② 全局 Mixin 处理器抹除
        boolean mix = BaneConfig.echoGlobalMixinStrip;
        if (mix != lastMixinStrip) {
            lastMixinStrip = mix;
            try {
                int r = AgentBridge.applyGlobalMixinStrip(mix, why == null ? "tick" : why);   // agent 方法内部会设 nc.globalMixinStrip + 重转；不写文件、不触发配置重载
                GuardEvents.reportThrottled("echoMixinStrip",
                        "[全局拦截] 全局Mixin处理器抹除=" + (mix ? "开" : "关") + "｜agent同步="
                                + (r > 0 ? "已调度重转换" : "失败/未连接"));
            } catch (Throwable t) {
                SilentWatch.note("EchoSwitches.mixinStrip", t);
            }
        }
        // ③ 全局调用剥除（保存/恢复原值；仅由本开关改变这些键）
        boolean call = BaneConfig.echoGlobalCallStrip;
        if (call != lastCallStrip) {
            lastCallStrip = call;
            applyCallStrip(call, why);
        }
        // ④【20261224 · task-11】完整全局拦截 5 开关：runtimeOnly 热写 agent 同名 CFG 布尔键（不写文件/不触发重载）。
        //   agent 心跳/主线程脉冲检测到翻转后热重转换 FML/模型/clinit/字段/循环目标；agent 未就绪时保持 null，下轮重试。
        lastClinitCatch = pushPorted("echoClinitCatch", BaneConfig.echoClinitCatch, lastClinitCatch, why);
        lastFmlSink = pushPorted("echoFmlSink", BaneConfig.echoFmlSink, lastFmlSink, why);
        lastModelFallback = pushPorted("echoModelFallback", BaneConfig.echoModelFallback, lastModelFallback, why);
        lastFieldProtect = pushPorted("echoFieldProtect", BaneConfig.echoFieldProtect, lastFieldProtect, why);
        lastLoopGuard = pushPorted("echoLoopGuard", BaneConfig.echoLoopGuard, lastLoopGuard, why);
        // ⑤【20261225】控制器全局全返回的延迟对账：setEnabled 时 agent 未就绪会记 pending，这里（tick 每 500ms）
        //   自动补发；软空壳开着时 reconcilePending 自己会让路（由软空壳接管 agent 全局）。
        try {
            AllReturnActions.reconcilePending();
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.reconcileAllReturn", t);
        }
    }

    /**
     * 【20261224 · task-11】把 5 个新开关之一运行期热写给 agent：agent 未就绪返回 null（下轮再试）；
     * 值未变且已同步则不重复写；写成功返回新值并节流记一条日志。
     */
    private static Boolean pushPorted(String key, boolean value, Boolean last, String why) {
        try {
            if (!AgentBridge.isLoaded()) {
                return null; // agent 未就绪：保持未同步，等就绪后第一时间写入（agent 默认 true 也不会漏关）
            }
            if (last != null && last.booleanValue() == value) {
                return last;
            }
            if (!AgentBridge.runtimeOnly(key, value ? "true" : "false")) {
                return last;
            }
            GuardEvents.reportThrottled("echoPorted:" + key,
                    "[全局拦截] " + key + "=" + (value ? "开" : "关") + "（runtimeOnly 热写 agent CFG；"
                            + "agent 心跳/脉冲检测到后热重转换；来源=" + (why == null ? "?" : why) + "）");
            return Boolean.valueOf(value);
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.pushPorted", t);
            return last;
        }
    }

    private static void applySoftShell(boolean on, String why) {
        try {
            if (on) {
                // 运行期热写（不写 agent 文件、不触发热重载）；持久化由 BaneConfig 开关 + 启动同步负责
                AgentBridge.runtimeOnly("structuralMode", "ALL");
                AgentBridge.runtimeOnly("allReturnAuto", "true");
                AgentBridge.runtimeOnly("allReturnStructural", "true");
                int r = AgentBridge.applyAllReturnNow(true, why == null ? "全局拦截软空壳" : why);
                GuardEvents.reportThrottled("echoSoftShell",
                        "[全局拦截] 全局软空壳=开｜structuralMode=ALL｜agent同步="
                                + (r > 0 ? "已调度重转换" : "失败/未连接"));
            } else if (BaneConfig.allReturnEnabled) {
                // 【20261225 · 控制器全局语义】控制器全局全返回开着时关软空壳：只退出 ALL 模式，保留全局自动全返回
                //   （mode=V,Z + allReturnAuto/Structural=true）；不能把控制器全局开关顺带关掉。
                //   注意：这里保留 true 不是旧“假关”——旧 bug 是控制器关闭时 allReturnEnabled 已被置 false 仍顶回 true；
                //   现在由调用方先置 allReturnEnabled=false 再走本分支，且本分支只在 allReturnEnabled=true 时保留。
                // 关闭分支落盘：否则软空壳期间随 flush 写进 agent 文件的 ALL/true 会在下次热重载把运行期冲回去。
                AgentBridge.setStructuralMode("V,Z");
                AgentBridge.setString("structuralMode", "V,Z");
                AgentBridge.setAllReturnAuto(true);
                AgentBridge.setAllReturnStructural(true);
                int r = AgentBridge.applyAllReturnNow(true, (why == null ? "全局拦截软空壳" : why) + "·软空壳关·保留控制器全局");
                GuardEvents.reportThrottled("echoSoftShell",
                        "[全局拦截] 全局软空壳=关｜保留控制器全局全返回（structuralMode=V,Z｜自动全返回=开）"
                                + "｜agent同步=" + (r > 0 ? "已调度" : "失败/未连接"));
            } else {
                // 控制器全局全返回也关着 ⇒ 一定恢复普通模式；不再按旧 allReturnEnabled 把自动全返回顶回去。
                // 落盘为 false/V,Z（不只 runtimeOnly）：防止软空壳期间被 flush 进 agent 文件的 true/ALL 在
                // 下一次热重载时把“关”顶回“开”（假关）。
                AgentBridge.setStructuralMode("V,Z");
                AgentBridge.setString("structuralMode", "V,Z");
                AgentBridge.setAllReturnAuto(false);
                AgentBridge.setAllReturnStructural(false);
                int r = AgentBridge.applyAllReturnNow(false, (why == null ? "全局拦截软空壳" : why) + "·关闭恢复");
                GuardEvents.reportThrottled("echoSoftShell",
                        "[全局拦截] 全局软空壳=关｜恢复 structuralMode=V,Z｜自动全返回=关"
                                + "｜agent同步=" + (r > 0 ? "已调度" : "失败/未连接"));
            }
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.applySoftShell", t);
        }
    }

    private static void applyCallStrip(boolean on, String why) {
        try {
            if (on) {
                if (CALL_STRIP_SAVED.isEmpty()) {
                    for (String k : CALL_STRIP_KEYS) {
                        CALL_STRIP_SAVED.put(k, AgentBridge.getBool(k, false));
                    }
                }
                for (String k : CALL_STRIP_KEYS) {
                    AgentBridge.runtimeOnly(k, "true");   // 仅运行期；不写文件/不触发重载
                }
                GuardEvents.reportThrottled("echoCallStrip",
                        "[全局拦截] 全局调用剥除=开｜已强制 reflectGuard/fileGuard/thread/exit/Unsafe/autoScope 等守卫");
            } else {
                for (String k : CALL_STRIP_KEYS) {
                    Boolean old = CALL_STRIP_SAVED.get(k);
                    if (old != null) {
                        AgentBridge.runtimeOnly(k, old.booleanValue() ? "true" : "false");
                    }
                }
                CALL_STRIP_SAVED.clear();
                GuardEvents.reportThrottled("echoCallStrip",
                        "[全局拦截] 全局调用剥除=关｜已恢复各守卫原值");
            }
        } catch (Throwable t) {
            SilentWatch.note("EchoSwitches.applyCallStrip", t);
        }
    }

    /** 【20261223】状态行（K 界面/体检用）。 */
    public static String line() {
        return "全局拦截开关：软空壳=" + (BaneConfig.echoSoftShell ? "开" : "关")
                + "｜Mixin抹除=" + (BaneConfig.echoGlobalMixinStrip ? "开" : "关")
                + "｜事件闸门=" + (BaneConfig.echoGlobalEventGate ? "开" : "关")
                + "（累计摘 " + BusGuard.GLOBAL_LISTENERS_PURGED.get() + "，盟友保留 " + BusGuard.ALLY_LISTENERS_KEPT.get() + "）"
                + "｜调用剥除=" + (BaneConfig.echoGlobalCallStrip ? "开" : "关")
                + "｜全布尔清零=" + (BaneConfig.scrubEntityBooleans ? "开" : "关")
                + "｜clinitCatch=" + (BaneConfig.echoClinitCatch ? "开" : "关")
                + " fmlSink=" + (BaneConfig.echoFmlSink ? "开" : "关")
                + " 模型兜底=" + (BaneConfig.echoModelFallback ? "开" : "关")
                + " 字段保护=" + (BaneConfig.echoFieldProtect ? "开" : "关")
                + " 循环保护=" + (BaneConfig.echoLoopGuard ? "开" : "关")
                + "（agent run=" + AgentBridge.runtimeValue("echoClinitCatch", "?")
                + "/" + AgentBridge.runtimeValue("echoFmlSink", "?")
                + "/" + AgentBridge.runtimeValue("echoModelFallback", "?")
                + "/" + AgentBridge.runtimeValue("echoFieldProtect", "?")
                + "/" + AgentBridge.runtimeValue("echoLoopGuard", "?") + "）"
                + "｜agent自动全返回=" + AgentBridge.runtimeValue("allReturnAuto", "?")
                + " mode=" + AgentBridge.runtimeValue("structuralMode", "?");
    }
}
