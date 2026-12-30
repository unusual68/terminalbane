package com.terminalbane.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修262】防线自证计数（打点 + 周期对账）——防「返回值篡改/MethodBlocker 把我方防线封成死代码」。
 * <p>对手模组军火库实锤（逆向 2.2-fix3）：{@code ReturnCheckerManager.shouldReturnEarly} 可让任意方法
 * 提前返回、{@code MethodBlocker.shouldBlockMethod} 可按 类名/方法名 封锁——我方 guardClear/restore/
 * 骤变对账这类<b>场景触发</b>防线被封后是<b>静默失效</b>（挂而未用看不出真假）。
 * <p>解法：关键防线动作处打点（{@link #beat}），30 秒一行「防线自证」汇总各计数；
 * <b>连续两次对账零增量</b> ⇒ 点名「疑被封死/场景未触发」（诚实口径：两者皆可能，但留证了）。
 * <p>probeAck 是常驻心跳（探针每 5 秒必投递）——它冻结=总线投递断/我方代码被提前返回，必报。
 */
public final class GuardPulse {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");

    /** 清包整包还原（InventoryGuard.restore）。 */
    public static final AtomicLong RESTORE = new AtomicLong();
    /** 骤变对账补槽（checkSuddenChange）。 */
    public static final AtomicLong RECON = new AtomicLong();
    /** 剑槽落点矫正（checkSwordPlacement）。 */
    public static final AtomicLong SWORD_FIX = new AtomicLong();
    /** 【修263】双端对账修复（checkDualSync：服务端 vs 客户端副本不同步）。 */
    public static final AtomicLong DUAL_FIX = new AtomicLong();
    /** 【修264】守卫拦住即修复（SynchedEntityDataGuardMixin：拦下脏写后服务端真实状态推客户端）。 */
    public static final AtomicLong SEAL_FIX = new AtomicLong();
    /** 【修264】断罪补显条（HudRescueOverlay：HUD 快捷栏被吞槽补显）。 */
    public static final AtomicLong HUD_FIX = new AtomicLong();
    /** 总线探针投递达成（BusGuard.onProbe，每 5 秒必动=常驻心跳）。 */
    public static final AtomicLong PROBE_ACK = new AtomicLong();
    /** 【修430】右键清掉落物（ItemEntity）计数：discard + StoragePurger + 幽灵登记。 */
    public static final AtomicLong DROP = new AtomicLong();
    /** 【修430】右键清经验球（ExperienceOrb）计数：同上（专治"球杀不掉/幽灵球"）。 */
    public static final AtomicLong ORB = new AtomicLong();

    private static volatile long lastAuditMs;
    private static volatile long lastAckSeen;
    private static volatile int ackStreak; // probeAck 连续零增量次数
    /** 【修365-W31】上一轮（30 秒前）的静默异常点位计数快照：用于算「同一守卫异常率」。 */
    private static java.util.Map<String, Integer> lastSilentSnap;

    /** 【修420】自证摘要的节流字段（变化才打、无变化 10 分钟一行）。 */
    private static volatile int lastDigestHash;
    private static volatile String[] lastDigest;
    private static volatile long lastDigestAt;
    private static final long DIGEST_SUMMARY_MS = 600_000L;

    /** 【修420】极简摘要（≤120 字符，覆盖最关键的几个活性/异常指标）。 */
    private static String digestLine() {
        try {
            return "暂停打点=" + PROBE_ACK.get()
                    + "｜" + BusGuard.pulledLine()
                    + "｜冻结=" + ClientSentry.stalls()
                    + "｜自愈抖动=" + FlapGuard.flaps()
                    + "｜总线保活=" + BusGuard.reviveCount322()
                    + "｜全返回施放=" + AllReturn.uses()
                    + "｜嫌疑类=" + ClientSentry.suspectCount();
        } catch (Throwable t) {
            return "摘要不可用";
        }
    }


    private GuardPulse() {
    }

    /** 防线动作打点（防空指针，传 null 静默）。 */
    public static void beat(AtomicLong counter) {
        try {
            if (counter != null) {
                counter.incrementAndGet();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【修356 · 自检行减负/分页】把原来那条**超长单行**拆成 5 组（日志按组打，K 菜单按组显示）：
     * <ol>
     *   <li>自证：restore／骤变对账／剑槽矫正／双端对账／守卫修复／补显／探针心跳／总线保活；</li>
     *   <li>哨兵：tick 停摆／客户端冻结／哨兵存活；</li>
     *   <li>agent：加载期与世界重扫的即时封印台账；</li>
     *   <li>反制：假剑／命令守卫／借刀／属性基线；</li>
     *   <li>世界：注册表／存档探针／模式守卫／状态对账／资源（内存·元空间·线程）。</li>
     * </ol>
     */
    /** 【P0-2026-10-30 界面帧率】lines() 结果缓存 1 秒。
     *  K 菜单 6 个 StatusOption 每帧各调一次，而这里一次要拼 6 条约 6.7KB + 32 处 xxx.line()
     *  + 5 次 clientLine 反射 ⇒ 实机 fps 1~2 的主因之一（本局 19:32 贴图/GC 同时爆）。
     *  1 秒缓存对 SelfCheckSnap（300s 一次）与统计页零损失。 */
    private static volatile long pulseCacheAt;
    private static volatile String[] pulseCache;

    public static String[] lines() {
        try {
            long now = com.terminalbane.core.TrustedClock.monoMillis();
            String[] c = pulseCache;
            if (c != null && now - pulseCacheAt < 1000L) {
                return c;
            }
            String[] fresh = lines0();
            pulseCache = fresh;
            pulseCacheAt = now;
            return fresh;
        } catch (Throwable t) {
            return new String[]{"【防线自证分页失败】"};
        }
    }

    private static String[] lines0() {
        try {
            long ack = PROBE_ACK.get();
            String stale = ackStreak > 0 ? "（⚠️ 心跳零增量 " + ackStreak + " 次）" : "";
            String[] out = new String[6];
            out[0] = "【1/6 自证】模式闸=" + ModeGate.line() + " restore=" + RESTORE.get() + " 骤变对账=" + RECON.get()
                + " ｜ " + com.terminalbane.core.BootHealth.summary()
                    + " 剑槽矫正=" + SWORD_FIX.get() + " 双端对账=" + DUAL_FIX.get()
                    + " 守卫修复=" + SEAL_FIX.get() + " 补显=" + HUD_FIX.get()
                    + " 探针心跳=" + ack + stale
                    + " 总线保活=" + BusGuard.reviveCount322()
                    + " 总线状态=" + BusGuard.infraLine()   // 【红队加固④】降级状态一眼可见
                    + " 玩家tick=" + com.terminalbane.core.BaneGuard.TICKS.get()   // 【诊断】证明 onPlayerTick 在跑
                    + " 清掉落=" + DROP.get() + " 清球=" + ORB.get()
                    + " " + HurtLedger.line()
                    + " " + HealthFieldProbe.line() + " " + SyncHealthPin.line() + " " + HealthLockTable.line() + " " + SwordHealthGate.line() + " " + SwordEventIntercept.line() + " " + com.terminalbane.core.HookBridge.tbPlayerArgGuardLine() + " " + SyncSlots.line() + " " + BossBarGate.line() + " " + TracePoint.line() + " " + clientLine("com.terminalbane.client.ClientDirectGate") + " " + AntiRecur.line() + " " + KlassGuard.line() + " " + EntityIdentityGuard.line() + " " + ProbeHeartbeat.line() + " " + SelfCheckSnap.line() + " " + ServerPacketGate.line() + " " + CrossSession.line() + " " + OutboundGate.line()
                    + " " + ForceHurt.line() + " " + com.terminalbane.core.ArmorBreak.line() + " " + com.terminalbane.core.WardSelfCheck.line() + " "
                    + com.terminalbane.core.WardDeathGuard.line() + " " + com.terminalbane.core.PlayerAnchor.line() + " " + com.terminalbane.core.ProfileSentinel.line() + " " + com.terminalbane.core.Exterminate.line() + " " + clientLine("com.terminalbane.client.CameraGuard") + " " + com.terminalbane.core.ArchiveWriterTrace.line() + " " + com.terminalbane.core.Qos.line() + " "
                    + com.terminalbane.core.DeathCard.line() + " " + com.terminalbane.core.StealthMode.line() + " "
                    + com.terminalbane.core.HolderWard.line() + " " + com.terminalbane.core.DefenseSeal.line() + " " + com.terminalbane.core.CompanionAnchor.line() + " " + com.terminalbane.core.LagLedger.line() + " " + com.terminalbane.core.WardenKeeper.line() + " " + clientLine("com.terminalbane.client.AgentBridge") + " " + RemovalPacket.line() + "｜" + com.terminalbane.core.SlayBolts.line() + "｜" + com.terminalbane.core.KillFinish.line() + "｜" + com.terminalbane.core.RngHandAudit.line() + "｜" + com.terminalbane.core.Relief.line() + "｜" + com.terminalbane.core.NanFix.line() + "｜" + com.terminalbane.core.SwordNbtGuard.line() + "｜" + com.terminalbane.core.HeldWeaponReport.line() + "｜" + com.terminalbane.core.TypePurge.line() + "｜" + clientLine("com.terminalbane.core.ClientHalf") + "｜" + com.terminalbane.core.ConfigGuard.line() + "｜" + com.terminalbane.core.CounterLevel.line() + "｜" + com.terminalbane.core.ServiceLedger.line() + "｜" + com.terminalbane.core.MixinPresence.line() + "｜" + com.terminalbane.core.WipeSentinel.line() + "｜" + clientLine("com.terminalbane.core.ChunkIdentityGuard") + "｜" + com.terminalbane.core.MethodSentinel.line() + "｜" + com.terminalbane.core.LoadShed.line() + "｜" + com.terminalbane.core.StaticFieldSentinel.line() + "｜" + com.terminalbane.core.ChainMatrix.line() + "｜" + com.terminalbane.core.SilentDeathWatch.line() + "｜" + com.terminalbane.core.NativeProbe.line() + "｜代理驱动=" + com.terminalbane.core.GuardTicker.AGENT_DRIVEN.get()
                    + " " + PlayerLifecycleCoordinator.line() + " " + SurfaceSelfProof.line()
                    + " " + BorrowGate.line() + " " + OrbSweep.line()
                    + " ｜ " + FlapGuard.summary()
                    + " ｜ " + BaselineAudit.summary()
                    + " ｜ " + TrustedClock.summary()
                    + tail(SilentWatch.topTag().isEmpty() ? "" : "守卫异常热点=" + SilentWatch.topTag())
                    // 【CR85e】可观测：不只报"最忙的点位名"，还报「抛什么 / 哪一行」
                    + tail(SilentWatch.hotspotText(2).isEmpty() ? "" : "静默定因=" + SilentWatch.hotspotText(2));
            out[1] = "【2/6 哨兵】" + TickSentry.summary() + " ｜ " + ClientSentry.summary()
                    + " ｜ " + SentinelGuard.summary();
            out[2] = "【3/6 agent】" + AgentLedger.shortText()
                    + tail(AgentSilenceWatch.summary());
            out[3] = "【4/6 反制】" + SwordIdentity.summary()
                    + " ｜ 命令守卫=" + CommandUnblock.commandGuardAlerts()
                    + " ｜ " + ExternalCommandGuard.line() + " " + SwordLockGate.line()
                    + " ｜ " + CallerGuard.summary()
                    + " ｜ " + AttributeBaseline.summary()
                    + " ｜ " + AbilityBaseline.summary()
                    + " ｜ " + FieldReconcile.summary()
                    + " ｜ " + TrueHealth.line() + " " + RemovedStateSeal.line() + " " + IterationVisibility.line() + " " + ReadLayerPin.line() + " " + DeathItemGuard.line()
                    + " ｜ " + KillStateTable.line() + " " + KillVerifier.line() + " " + ErasedState.line() + " " + ProtectionService.line()
                    + " ｜ " + AccessAcl.line() + " " + StackGlass.line()
                    + " ｜ " + Admission.line() + " " + LaunchFingerprint.line() + " " + AbHarness.line()
                    + " ｜ " + EventCancelAudit.line() + " " + EventUncancel.line() + " " + DatapackTagSentinel.line()
                    + " " + CapabilityAudit.line() + " " + EventArbitration.line() + " " + IdentityAudit.line() + " " + EntryProbe.line() + " " + CombatDiag.line() + " " + TimeBudget.line()
                    + " " + BareSwordBodyGuard.line()
                    + " " + ImmortalCustody.line() + " " + NeutralizeSession.line() + " " + BossBarPurge.line() + " " + TickSegments.line() + " " + TickListNullGuard.line()
                    + " ｜ " + ReflectContract.summary()
                    + " ｜ " + com.terminalbane.core.AdaptiveCombat.line()
                    + " ｜ " + com.terminalbane.core.ReadbackChain.line()
                    + " " + com.terminalbane.core.SustainedPressure.line()
                    + " " + com.terminalbane.core.MaxHealthTactic.line()
                    + " " + com.terminalbane.core.DeathVerdict.line();
            out[4] = "【5/6 世界】" + RegistryGuard.summary() + " ｜ " + KillSiteSeal.line() + " ｜ " + RemovalReplay.line() + " ｜ " + SpawnField.line() + " ｜ " + SaveProbe.summary()
                    + " ｜ " + ModeGuard.summary() + " ｜ " + StateProbe.summary()
                    + " ｜ " + LightSentry.summary()
                    + " ｜ " + WorldGenGuard.summary()
                    + " ｜ " + ResourceSentry.summary();
            out[5] = "【6/6 对象】" + ServerObjectGuard.summary() + " ｜ " + WorldReadGuard.summary()
                    + " ｜ " + ContainerObjectGuard.summary()
                    + tail(clientSummary("com.terminalbane.client.RenderObjectGuard"))
                    + tail(clientSummary("com.terminalbane.client.InputFaceGuard"))
                    + tail(PlayerIdentityGuard.summary())
                    + " ｜ " + SelfBytesBaseline.summary()
                    + " ｜ " + ThirdPartyThreadWatch.summary()
                    // 【20261225 · 隐藏哨兵】ASM 随机名隐藏 Runnable 的 心跳/证明/独立驱动 GuardTicker 自证
                    + tail(HiddenSentinel.line())
                    + " ｜ " + HandSwordGuard.summary()
                    + tail(clientSummary("com.terminalbane.client.HeldItemRescueOverlay"))
                    + tail(clientSummary("com.terminalbane.client.PlayerRendererRestore"))
                    + tail(clientSummary("com.terminalbane.client.ItemInHandRestore"))
                    + tail(clientSummary("com.terminalbane.client.DeathScreenWatch"))
                    // 【修672】死亡界面残留清除 + 死界反制计数：原来 DeathRescue.line() **零调用者**
                    //   （写了没人看 ⇒ 本局"关屏逻辑到底跑没跑"只能靠猜）。0 也要显示：
                    //   "见到N/清0" 证明判据被接线了但没命中；整段缺失则说明它根本没被驱动。
                    + tail(clientLine("com.terminalbane.client.DeathScreenPurge"))
                    + tail(clientLine("com.terminalbane.client.DeathRescue"))
                    + tail(clientLine("com.terminalbane.client.ClientHealthRestore"))
                    // 【20261225】改血死亡动画自证：启动/已播/帧/渲染命中/纯渲染目标/取消/在动
                    + tail(clientLine("com.terminalbane.client.ClientDeathFx"))
                    // 【修682】实体数量：FPS 0 / 操作不了时，这一行是唯一的量化依据
                    + tail(clientLine("com.terminalbane.client.EntityCountProbe"))
                    // 【修673】死亡名单摘除：这是根因层，必须能一眼看到它有没有在摘
                    // 【修676】客户端实体表回插：搜不到自己时，这一行是唯一的判据来源
                    + tail(clientLine("com.terminalbane.client.LocalPlayerReinsert"))
                    // 【修699】假玩家客户端锚：服务端在、模型没了时，这一行是唯一判据
                    + tail(clientLine("com.terminalbane.client.FakeHolderClientAnchor"))
                    + tail(ConfigFingerprint.summary())
                    + tail(clientSummary("com.terminalbane.client.RenderHostRestore"))
                    + " ｜ " + AllReturnLedger.summary()
                    + " ｜ 我方全返回=" + AllReturn.statusLine();
            return out;
        } catch (Throwable t) {
            return new String[]{"【防线自证分页失败】"};
        }
    }

    /** 【修361/362】反射读**客户端**类摘要：core 类会被服务端侧加载 ⇒ 不能直接符号引用 client 包。 */
    /** 【车45DX · 修591】按类缓存 summary 句柄（原来每次 forName+getMethod；30s 级调用链上）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method> CS_M =
            new java.util.concurrent.ConcurrentHashMap<String, java.lang.reflect.Method>();

    private static String clientSummary(String cls) {
        return clientSummary(cls, "summary");
    }

    /** 【2026-10-21 · 评审 P1-3】有些客户端类只提供 line()；用反射读，避免 core 直接符号引用 client 包。 */
    private static String clientLine(String cls) {
        return clientSummary(cls, "line");
    }

    private static String clientSummary(String cls, String method) {
        // 【2026-10-21 · 评审 P1-3】专用服直接返回空：不要再反射/加载 client 类，
        //   否则 bus-probe 每秒一条 RuntimeDistCleaner（ClientLevel/LocalPlayer）。
        try {
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist
                    != net.minecraftforge.api.distmarker.Dist.CLIENT) {
                return "";
            }
        } catch (Throwable ignored) {
            return "";
        }
        try {
            String key = cls + "#" + method;
            java.lang.reflect.Method m = CS_M.get(key);
            if (m == null) {
                Class<?> c = Class.forName(cls, false, GuardPulse.class.getClassLoader());
                m = c.getMethod(method);
                CS_M.put(key, m);
            }
            Object v = m.invoke(null);
            // 【修385-W37】契约自检：类已加载成功却拿不到非 null 摘要 ⇒ 疑第三方把调用改成恒返默认值
            if (v == null) {
                ReflectContract.nonNull(null, cls + "." + method + "()（类已加载但调用返 null）");
                return "";
            }
            return String.valueOf(v);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 摘要非空才拼上分隔符。 */
    private static String tail(String s) {
        return (s == null || s.isEmpty()) ? "" : " ｜ " + s;
    }

    /**
     * 周期对账（由 InventoryGuard.tick 驱动，30 秒一轮）：**按 5 组分行输出**（修356 减负）
     * ＋ probeAck 心跳冻结检测（冻结=代码被提前返回/总线断，必报）。
     */
    public static void audit() {
        try {
            // 【修385-W35】主时钟改用 TrustedClock（nanoTime 单调源）——对方改墙钟不再能拖住/骗过本轮对账。
            long now = TrustedClock.monoMillis();
            long winAudit = com.terminalbane.core.StealthMode.active() ? 120_000L : 30_000L; // 【车45EM ·修602】隐忍档：探针密度 30s→120s
            if (now - lastAuditMs < winAudit) {
                return;
            }
            lastAuditMs = now;
            // 【修385】三个新窗口的周期驱动（各自内部节流，异常自吞）
            try {
                TrustedClock.tick();
            } catch (Throwable ignored) {
            }
            try {
                SelfBytesBaseline.tick();
            } catch (Throwable ignored) {
            }
            try {
                ThirdPartyThreadWatch.sample();
            } catch (Throwable ignored) {
            }
            // 【修351-W18】注册表校验（内部 10 秒节流）：剑注册项被移除/改名/顶替 ⇒ 告警
            try {
                RegistryGuard.tick();
            } catch (Throwable ignored) {
            }
            long ack = PROBE_ACK.get();
            boolean frozen = ack > 0 && ack == lastAckSeen;
            if (frozen) {
                ackStreak++; // 冻结计数必须先更新，分页行里才会带 ⚠️ 标记
            } else {
                ackStreak = 0;
            }
            lastAckSeen = ack;
            // 【修365-W31】守卫异常率：与上一轮（30 秒前）的点位计数比较，增量 ≥20 ⇒ 疑该守卫被持续打崩
            try {
                // 【修1094】只看"真抛过异常"的点位：SilentWatch.count(where) 也被正常节流用，
                //   旧口径把 KillService#eraseUnverifiedDup（同 id 5s 去重）误报成守卫被打崩。
                java.util.Map<String, Integer> snap = SilentWatch.snapshotThrown();
                if (lastSilentSnap != null) {
                    java.util.Map<String, Integer> hot = new java.util.HashMap<String, Integer>();
                    for (java.util.Map.Entry<String, Integer> e : snap.entrySet()) {
                        Integer cur = e.getValue();
                        Integer old = lastSilentSnap.get(e.getKey());
                        int d = (cur == null ? 0 : cur.intValue())
                                - (old == null ? 0 : old.intValue());
                        if (d >= 20) {
                            hot.put(e.getKey(), Integer.valueOf(d));
                        }
                    }
                    if (!hot.isEmpty()) {
                        LOG.warn("[修365-W31 守卫异常] 30 秒内热点点位：" + hot.toString()
                                + "（≥20 次 ⇒ 疑该守卫被持续打崩 / 已失效：它还在跑，但每次都抛异常）"
                                // 【CR85e】把「异常类 + 栈顶」直接打出来：告警自带定因，不必再翻日志
                                + "；定因：" + SilentWatch.hotspotText(3));
                    }
                }
                lastSilentSnap = snap;
            } catch (Throwable ignored) {
            }
            // 【修366-W32】自愈抖动采样（**零侵入**：只用现成计数，不动任何守卫）
            try {
                FlapGuard.sample("restore", RESTORE.get());
                FlapGuard.sample("骤变对账", RECON.get());
                FlapGuard.sample("剑槽矫正", SWORD_FIX.get());
                FlapGuard.sample("双端对账", DUAL_FIX.get());
                FlapGuard.sample("守卫修复", SEAL_FIX.get());
                FlapGuard.sample("补显", HUD_FIX.get());
                FlapGuard.sample("总线保活", BusGuard.reviveCount322());
                // 【修374】不再把「探针心跳」交给 FlapGuard：它是**活性计数**（设计上每 ~5 秒 +1），
                //   不是「修了又被改回」的修复计数 ⇒ 30 秒窗口里必然 ≥5 次 ⇒ 每次都误报抖动（本局实测自愈抖动=1）。
                //   FlapGuard.sample("探针心跳", ack);
            } catch (Throwable ignored) {
            }
            // 【修420 · 日志降噪】原来每 30 秒无条件打 6 行超长「防线自证」（实测是 MC 日志里最大的我方噪声源）。
            //   现在：① 内容**变了**才打（且只打变化的那几组，前缀【变】）；
            //        ② 没变时**每 10 分钟**打一行极简摘要（≤120 字符）证明"还活着/没变"；
            //        ③ 冻结告警仍立即打（关键事件不能压）。
            String[] ls = lines();
            int hash = java.util.Arrays.hashCode(ls);
            long nowMs = TrustedClock.monoMillis();
            boolean changed = hash != lastDigestHash;
            boolean dueSummary = (nowMs - lastDigestAt) >= DIGEST_SUMMARY_MS;
            // 【车45BJ ·修554】开关：guardPulseReport=false ⇒ 正常播报静默（冻结告警照旧打在下面）
            boolean report554 = BaneConfig.guardPulseReport;
            if (changed) {
                if (report554) {
                    for (int i = 0; i < ls.length; i++) {
                        if (lastDigest == null || i >= lastDigest.length
                                || !ls[i].equals(lastDigest[i])) {
                            LOG.info("[修262 防线自证]【变】" + ls[i]);
                        }
                    }
                }
                lastDigest = ls;
                lastDigestHash = hash;
                lastDigestAt = nowMs;
            } else if (dueSummary) {
                lastDigestAt = nowMs;
                if (report554) {
                    LOG.info("[修262 防线自证] 摘要（10 分钟一次·无变化）："
                            + digestLine());
                }
            }
            if (frozen) {
                LOG.warn("[修262 防线自证] ⚠️ 探针心跳冻结 " + ackStreak
                        + " 次对账零增量（疑我方代码被提前返回/总线投递断——ReturnChecker 同族封杀现场）");
            }
        } catch (Throwable ignored) {
        }
    }
}
