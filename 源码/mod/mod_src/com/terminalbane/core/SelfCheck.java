package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/**
 * 启动自检（第31轮修21）——**专治"静默失效"**。
 * <p>
 * 为什么需要它：本项目已经踩过三次同一类坑——
 * <ol>
 *   <li>反射只写官方名，运行时是 SRG 名 → {@code NoSuchMethodException} → 功能静默死掉
 *       （TickGuard 从修9 到修19、SlotRollback 修12 的护甲表）；</li>
 *   <li>mixin 注入点写错（名字 / 描述符）→ 配置里 {@code defaultRequire: 0} 不报错，
 *       注入被丢掉、开关白给（ParticleGuardMixin 的 {@code m_6966_} 修21 才发现）；</li>
 *   <li>{@code catch (Throwable ignored)} 把上面两类错误全吞了。</li>
 * </ol>
 * 所以这里在**游戏跑起来之后（第 250 tick）**统一体检一遍，把结果打进日志：
 * <ul>
 *   <li>6 个 mixin 是否真的挂上了（按注入方法名子串在目标类里找）；</li>
 *   <li>各守护依赖的反射是否解析成功（Unsafe / 经验字段 / tick 表 / 实体管理器 / 背包列表 / 字体字段）。</li>
 * </ul>
 * 任何一项没就位 → 打一条 WARN 明确点名，不再"看起来正常其实没工作"。
 */
public final class SelfCheck {
    /** 【修282】挂载自证样本跨轮去重（同一失败样本全局只详报一次，余下进汇总）。 */
    private static final java.util.Set<String> MOUNT_SAMPLE_SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** 【修285】挂载对账被 APPLIED/宽判救回的项数（判据自证，报告行展示）。 */
    private static int recovered285;

    private static final Logger LOG = LoggerFactory.getLogger("TerminalBane");

    /**
     * 【修312】「等价顶替」表：被拔的 mixin ⇒ 由哪条**不依赖注入**的链近似兑着。
     * <p>为什么需要：对手 coremod（`PreventMixinsClassVisitor`）会把我们的 mixin 拔掉一批，
     * 自检只能报“未就位”，**看不出损失多大**。本表把每一项分流成：
     * 「已有等价链（晚一步，但功能仍在）」vs「⚠真·静默失效」。
     * <p>诚实：等价物都是**既有链**（事后清理 / 名单闸门 / 反换回 / 自研渲染…），不是新造的；写了「无等价」的
     * 就是真的静默失效，别自我安慰。
     */
    private static final String[][] EQUIV312 = {
            {"EntityAddGuardMixin", "调用点桥(修315 tbFreshAdd/tbLevelAdd；需 bridgeGuards 开)"},
            {"EntityLookupGuardMixin", "调用点桥(修314-B tbEntityAdd；需 bridgeGuards 开)"},
            {"EntityTickListAddGuardMixin", "调用点桥(修315 tbTickAdd；需 bridgeGuards 开)"},
            {"EntitySectionAddGuardMixin", "调用点桥(修315 tbSectionAdd；需 bridgeGuards 开)"},
            {"ClassInstanceMultiMapAddGuardMixin", "调用点桥(修314-B tbMultiMapAdd；需 bridgeGuards 开)"},
            {"EntityManagerAddGuardMixin", "调用点桥(修315 tbManagerAdd/tbManagerAddBypass；需 bridgeGuards 开)"},
            {"EntityTickListNullGuardMixin", "空值护栏(等价于原判据)"},
            {"EntityRemovedGuardMixin", "调用点桥(修316 tbSetRemoved；需 bridgeGuards 开)"},
            {"HolderWardEntityMixin", "持剑神躯·移除层/硬免疫(修598)"},
            {"TargetArmorBreakMixin", "攻击端·拆甲窗口(修599 读取层)"},
            {"ServerCallbacksRemoveGuardMixin", "调用点桥(修317 tbCallbackEnd · m_141983_；需 bridgeGuards 开)"},
            {"SectionRemoveGuardPersistentMixin", "移除复检(汇合点由修316 tbSetRemoved 桥覆盖)"},
            {"SectionRemoveGuardTransientMixin", "移除复检(汇合点由修316 tbSetRemoved 桥覆盖)"},
            {"TransientEntityAddGuardMixin", "客户端清场(修301 在案类型)"},
            {"KickGuardMixin", "防踢链"},
            {"PacketGuardMixin", "防清包链"},
            {"CustomPayloadAuditMixin", "挂载存疑(疑 Mixin 内联：@Inject 处理体可能被内联进目标方法 ⇒ 反射探不到 handler；功能仍在，真证据看 AppliedMark 命中 / 包层审计日志)"},
            {"TeleportGuardMixin", "位置回写(ClientObjectGuard)"},
            {"InventoryGuardMixin", "背包对账(修261)"},
            {"ServerBossEventGateMixin", "Boss 条点名闸(修574)"},
            {"BossHealthOverlayGateMixin", "血条直发包闸(修576)"},
            {"AttributeTraceMixin", "属性写取证(修577)"},
            {"EffectTraceMixin", "效果写取证(修577)"},
            {"ConnectionSendTraceMixin", "发包取证(修577)"},
            {"DamageTraceMixin", "伤害链取证(修584)"},
            {"CommandTraceMixin", "命令面取证(修584)"},
            {"ServerPacketGateMixin", "服务端收包闸(修588)"},
            {"ClientOutboundGateMixin", "出包对偶(修590)"},
            {"ClientDirectGateMixin", "直发包闸·扩包型(修579)"},
            {"SynchedEntityDataGuardMixin", "表反换回(修290/293)"},
            {"LightningBoltColorMixin", "自研闪电实体渲染(TerminalBolt)"},
            {"SpawnFreezeMixin", "事后清场(TypePurge 类型连坐)"},
            {"TickFreezeMixin", "实体 tick 冻结(EntityTickGate 同族)"},
            {"LivingSemanticsMixin", "（无等价：语义改写静默失效）"},
            {"LivingEntityHealthGateMixin", "破防II 面板外血量链"},
            {"LivingEntityTickGateMixin", "实体 tick 冻结同族"},
            {"ParticleFreezeMixin", "（无等价：粒子冻结静默失效）"},
            {"ParticleGuardMixin", "（无等价：粒子守护静默失效）"},
            {"PosTraceMixin", "（无等价：位置追踪留痕静默失效）"},
            {"SetPosTraceMixin", "（无等价：位置追踪留痕静默失效）"},
            {"LevelFreezeMixin", "（无等价：世界冻结静默失效）"},
            {"ServerLevelFreezeMixin", "（无等价：服务端世界冻结静默失效）"},
            {"NbtLoadSentinelMixin", "（无等价：NBT 哨兵静默失效）"},
            {"VoidPlatformMixin", "（无等价：虚空平台静默失效）"},
            {"SwordSweepMixin", "（无等价：横扫注入静默失效）"},
            {"ArchiveWriterTraceMixin", "（无等价：存档写取证静默失效）"},
            {"ArchiveWriterTracePdsMixin", "（无等价：存档写取证静默失效）"},
            {"MouseInputTraceMixin", "（无等价：相机输入留痕静默失效）"}
    };

    /** 【修312】该 mixin 的等价链说明；没有对应项返回 null（= 真·静默失效）。 */
    private static String equiv312(String mixinSimpleName) {
        try {
            if (mixinSimpleName == null) {
                return null;
            }
            for (int i = 0; i < EQUIV312.length; i++) {
                if (mixinSimpleName.contains(EQUIV312[i][0])) {
                    return EQUIV312[i][1];
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 等游戏稳定后再体检（世界/客户端都初始化完）。 */
    private static final int DELAY_TICKS = 250;

    private static long serverTicks;
    private static long clientTicks;
    private static boolean serverDone;
    private static boolean clientDone;

    private SelfCheck() {
    }

    public static void tickServer(MinecraftServer server) {
        try {
            if (serverDone || server == null) {
                return;
            }
            if (++serverTicks < DELAY_TICKS) {
                return;
            }
            serverDone = true;
            run(false);
        } catch (Throwable ignored) {
        }
    }

    public static void tickClient() {
        try {
            if (clientDone) {
                return;
            }
            if (++clientTicks < DELAY_TICKS) {
                return;
            }
            clientDone = true;
            run(true);
        } catch (Throwable ignored) {
        }
    }

    private static void run(boolean client) {
        recovered285 = 0;
        boolean serverSideOnly = !client;
        StringBuilder ok = new StringBuilder();
        StringBuilder bad = new StringBuilder();
        int total = 0;
        int fail = 0;

        // ---------- ① mixin 挂载对账 + APPLIED 自证（第32轮修246：静默失败专治）----------
        // 56 个注入器逐个对账（本侧的）：没挂上=硬失败（require=1 后还会报 mixin error）；
        // 挂而未用=软指标（250 tick 内没触发可能只是没遇到场景），只列出不判失败。
        StringBuilder idle = new StringBuilder();
        int idleCount = 0;
        java.util.List<String> mountFailSamples = new java.util.ArrayList<>();
        int mTotal = 0;
        int mMounted = 0;
        int mSkipped = 0;                                  // 【接手轮】被裁决有意跳过的数量
        StringBuilder skippedIntent = new StringBuilder();  // 【接手轮】它们的清单（样例）
        StringBuilder notMounted = new StringBuilder();
        // 【修840】"等场景触发"：目标是第三方类且该类**尚未加载**（不是静默失效，也不是故障）
        StringBuilder lazyThirdParty = new StringBuilder();
        // 【修312】等价顶替分流容器（**循环外**，供下方汇总输出用）
        StringBuilder eq312 = new StringBuilder();
        StringBuilder cold312 = new StringBuilder();
        for (String[] d : DECLARED) {
            if (("C".equals(d[2])) != client) {
                continue;
            }
            // 【接手轮 · 2026-10-15】★先问裁决★：被类别开关 / 安全模式**有意跳过**的 mixin
            //   当然没有 handler ⇒ 原来一律记成「mixin未挂(静默失败)」，汇总行还写「这些功能是静默失效的」
            //   —— 实测同一局里既有「16/75 项就位 …静默失效」又有「[APPLIED] 已自证 2 个注入器」，
            //   自检在说谎。有意跳过 ≠ 失效：单列、不进分母、不计入 fail。
            if (MixinPolicy.wasSkipped(d[1])) {
                mSkipped++;
                skippedIntent.append(d[0]).append('#').append(d[3]).append(' ');
                continue;
            }
            mTotal++;
            String id = d[0] + "#" + d[3];
            if (!mounted(d[1], d[3])) {
                // 【修285】APPLIED 硬证据救回：handler 真跑过 = 必挂载（对账工具假阴性不冒充防线失效）
                if (AppliedMark.fired(id)) {
                    recovered285++;
                    mMounted++;
                    continue;
                }
                // 【修840】目标是外部改写类、且该类还**没被加载** ⇒ 等场景触发（不是静默失效）
                //   实证：某些替换类只在特定场景（如客户端玩家死亡）才创建；
                //   该场景没触发的那一局自检报"静默失效"是误报。
                if (!targetLoaded(d[1])) {
                    lazyThirdParty.append(d[0]).append('#').append(d[3]).append(' ');
                    mMounted++;          // 计入就位，不进 fail
                    continue;
                }
                notMounted.append(d[0]).append('#').append(d[3]).append(' ');
                // 【修312】分流：有等价链兑（eq312）／真·静默失效（cold312）
                if (equiv312(d[0]) != null) {
                    eq312.append(d[0]).append('#').append(d[3]).append(' ');
                } else {
                    cold312.append(d[0]).append('#').append(d[3]).append(' ');
                }
                // 【修253】自证闭环：挂载对账失败时 dump 目标类方法实样（区分「真没挂」与「对账工具假阴性」）
                mountFailSamples.add(mountSample(d[1]));
                continue;
            }
            mMounted++;
            if (AppliedMark.fired(id)) {
                // 真跑过 ✓（已有 [APPLIED] 首次命中日志）
            } else {
                idleCount++;
                idle.append(d[0]).append('#').append(d[3]).append(' ');
            }
        }
        total += mTotal;
        if (mMounted == mTotal) {
            ok.append("mixin全挂(").append(mMounted).append(')');
        } else {
            fail += mTotal - mMounted;
            bad.append("mixin未挂(静默失败): ").append(notMounted);
            // 【修312】分流结论：别再“看起来正常其实静默失效”，也别把有等价链的当全废
            if (eq312.length() > 0) {
                bad.append("｜✓有等价链顶替(").append(eq312).append(')');
            }
            if (cold312.length() > 0) {
                bad.append("｜⚠真·静默失效(").append(cold312).append(')');
            } else {
                bad.append("｜无真失效项");
            }
            // 【修282】降噪：同一失败样本全局只详报 2 条 + 截断长行（余下并入 30s 汇总 bad 串）
            int shown282 = 0;
            for (String s : mountFailSamples) {
                if (!MOUNT_SAMPLE_SEEN.add(s) || shown282 >= 2) {
                    continue;
                }
                shown282++;
                LOG.warn("[TerminalBane] [挂载自证] {}", s.length() > 160 ? s.substring(0, 160) + "…" : s);
            }
        }

        // ---------- ② 各守护依赖的反射（第31轮修22：**开关关掉的不算失败**，避免误报）----------
        total++;
        if (UnsafeKit.unsafeAvailable()) {
            ok.append("Unsafe[");
            // 【修706】把“java.util 开没开放 / 走反射还是 Unsafe”写进自检：模块墙是静默失效高发区
            ok.append(UnsafeKit.listLine()).append("] ");
        } else {
            fail++;
            bad.append("Unsafe ");
        }
        total++;
        if (WorldLaws.itemAgeReady()) {
            ok.append("掉落物字段 ");
        } else {
            fail++;
            bad.append("掉落物字段 ");
        }
        // 下面几项只在对应开关打开时才要求"必须解析成功"（关掉时静默是预期行为）
        // 第31轮修33：修正极性 —— 这些是**服务端**侧的守护，只在服务端那次自检里查（客户端查会因为时序误报）
        if (serverSideOnly) {
            total++;
            if (BaneConfig.fixWorldTables) {
                if (TickGuard.ready()) {
                    ok.append("tick表 ");
                } else {
                    fail++;
                    bad.append("tick表 ");
                }
            } else {
                ok.append("tick表(已关) ");
            }
            total++;
            if (BaneConfig.entityListGuard) {
                if (EntityListGuard.ready()) {
                    ok.append("实体管理器 ");
                } else {
                    fail++;
                    bad.append("实体管理器 ");
                }
            } else {
                ok.append("实体管理器(已关) ");
            }
            total++;
            if (BaneConfig.slotRollback) {
                if (SlotRollback.inventoryListFieldCount() > 0) {
                    ok.append("背包列表 ");
                } else {
                    fail++;
                    bad.append("背包列表 ");
                }
            } else {
                ok.append("背包列表(已关) ");
            }
        }
        if (client) {
            total++;
            if (BaneConfig.clientObjectGuard) {
                if (com.terminalbane.client.ClientObjectGuard.fontReady()) {
                    ok.append("字体字段 ");
                } else {
                    fail++;
                    bad.append("字体字段 ");
                }
            } else {
                ok.append("字体字段(已关) ");
            }
        }

        // 【修317】可视面：桥拦截计数（插入链 / 移除链）——被拔 mixin 的闸门是否真在兑（0 次不等于故障，但长期为 0 要查）
        LOG.info("[TerminalBane] [桥拦截] 插入链 {} 次｜移除链 {} 次｜桥未对上 {} 个（>0 须查：那些调用点会丢弃原逻辑）",
                com.terminalbane.core.HookBridge.bridgeInsertCount(),
                com.terminalbane.core.HookBridge.bridgeRemoveCount(),
                com.terminalbane.core.HookBridge.bridgeMissCount());
        // 【修626-CS】Mixin 裁决闸对账：一屏看到"有多少受管 mixin 真在动手 / 被单独关掉了哪些"
        LOG.info("[TerminalBane] [修626-CS {}]", com.terminalbane.core.MixinGate.summary());
        // 【修1102 · 审查 P2】单项关闭页完整性：MixinIds 里每条都必须在 GateNames 里有人话名
        //   （原注释声称"自检会红"，实际没实现 ⇒ 3 条新注入点漏名，界面显示裸 id）。
        try {
            java.util.List<String> miss = com.terminalbane.client.GateNames.missing();
            if (miss.isEmpty()) {
                LOG.info("[TerminalBane] [修1102 单项关闭] 闸清单 {} 项全部有名 ✓",
                        com.terminalbane.core.MixinIds.IDS.length);
            } else {
                LOG.warn("[TerminalBane] [修1102 单项关闭] 闸清单 {} 项，其中 {} 项**没有说明**（请补 GateNames）：{}",
                        com.terminalbane.core.MixinIds.IDS.length, miss.size(), miss);
            }
        } catch (Throwable t) {
            SilentWatch.note("SelfCheck.gateNames1102", t);
        }
        // 【修1101 · 审查 P1-6】自研换类能力的可见性：ready=false 时"换类/全返回"按钮按了没反应，
        //   用户会以为"对手太强"，实际是手段不可用。这里每局自检打一行，不再静默。
        try {
            LOG.info("[TerminalBane] [修1101 手段自检] {}", com.terminalbane.core.KlassPtr.stats());
        } catch (Throwable t) {
            SilentWatch.note("SelfCheck.klassPtr1101", t);
        }
        // 【修1101 · 审查 P1-1】冻结家族：单项开关状态 + 每 tick 上限截断次数
        try {
            LOG.info("[TerminalBane] [修1101 冻结] {}", com.terminalbane.core.FreezeDeny.summary());
        } catch (Throwable t) {
            SilentWatch.note("SelfCheck.freezeDeny1101", t);
        }
        // 【修1101 · 审查 P1-2】注入器对账：进入 / 成功 / 异常（异常>0 的点位点名）
        try {
            LOG.info("[TerminalBane] [修1101 {}]", com.terminalbane.core.AppliedMark.summary());
        } catch (Throwable t) {
            SilentWatch.note("SelfCheck.applied1101", t);
        }
        // 【修1221】栈净化检测：公开 getStackTrace 与直读字段对账（低频自检，不在热路径）
        try {
            com.terminalbane.core.WarfareAudit.checkStackTamper();
            LOG.info("[TerminalBane] [修1221 {}]", com.terminalbane.core.WarfareAudit.line());
        } catch (Throwable t) {
            SilentWatch.note("SelfCheck.warfareStack1221", t);
        }
        // 【修1220】清单 × 运行时交叉：MixinIds 里"声明可关"但本局 AppliedMark 一次都没命中的项。
        //   这是**静默失效候选**，不是断言失效（场景可能没触发）；只列前 8 个 + 总数，供排查。
        try {
            java.util.List<String> never = new java.util.ArrayList<String>();
            for (String id : com.terminalbane.core.MixinIds.IDS) {
                if (!com.terminalbane.core.AppliedMark.fired(id)) {
                    never.add(id);
                }
            }
            if (!never.isEmpty()) {
                java.util.Collections.sort(never);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < Math.min(8, never.size()); i++) {
                    if (i > 0) sb.append(' ');
                    sb.append(never.get(i));
                }
                if (never.size() > 8) sb.append(" 等 ").append(never.size()).append(" 项");
                LOG.info("[TerminalBane] [修1220 清单×运行时] {} 项注入在本局未命中（含场景未触发）：{}",
                        never.size(), sb);
            } else {
                LOG.info("[TerminalBane] [修1220 清单×运行时] MixinIds 全部 {} 项均已命中 ✓",
                        com.terminalbane.core.MixinIds.IDS.length);
            }
        } catch (Throwable t) {
            SilentWatch.note("SelfCheck.mixinIdsCross1220", t);
        }
        // 【修1101 · 审查 P1-9】桥密钥：默认内置值可被反编译/同机读取，提示可配对更换
        try {
            LOG.info("[TerminalBane] [修1101 桥] 写面签名密钥={}｜来源={}｜配对码={}（{}）",
                    com.terminalbane.core.BaneBridgeCore.usingDefaultSecret() ? "内置默认" : "已更换",
                    com.terminalbane.core.BaneBridgeCore.secretSource(),
                    com.terminalbane.core.BaneBridgeCore.pairCode(),
                    com.terminalbane.core.BaneBridgeCore.usingDefaultSecret()
                            ? "建议写 config/terminalbane/bridge.secret 换密钥；APK 配对码一致才算同钥"
                            : "APK 必须同密钥（配对码一致）");
        } catch (Throwable t) {
            SilentWatch.note("SelfCheck.bridge1101", t);
        }
        // 【修1101 · 审查 P0-1】agent 漂移交接：多少个类已被交到行为层（收容优先）
        try {
            LOG.info("[TerminalBane] [修1101 漂移] {}", com.terminalbane.core.AgentDriftHandoff.summary());
        } catch (Throwable t) {
            SilentWatch.note("SelfCheck.drift1101", t);
        }
        // 【接手轮 · 复核修正】存在层抹除计数（原来 summaryLine 零消费者，与"供界面/自检显示"的注释不符）
        try {
            LOG.info("[TerminalBane] [接手轮 {}]", com.terminalbane.core.KillService.summaryLine());
        } catch (Throwable t) {
            /* 允许：读数失败不影响自检主体 */
            SilentWatch.count("SelfCheck.killServiceLine", t);
        }
        // 【日志审查修复 · 2026-12-01】把「覆盖率」写进汇总行。
        //   实机 14:35:37 `PurgeFrameMixin` 整类被 Mixin 拒绝（非 private 静态方法），
        //   而自检照样报「80/81 项就位」—— 因为 DECLARED 只登记了 53 个 handler，
        //   注册的 112 个注入类里有 59 个根本不在这张表上，挂了也不会进 fail。
        //   一个只覆盖 47% 的自检，比没有自检更危险：它给出的是"已通过"的错觉。
        int covered = DECLARED.length;
        long registered = com.terminalbane.core.MixinPresence.DECLARED.get();
        String coverage = "｜自检覆盖 " + covered + " handler"
                + (registered > 0 ? "/注册 " + registered + " 注入类（其余 " + Math.max(0L, registered - covered)
                        + " 条未纳入对账：它们静默失效时这里不会报）" : "");
        if (fail == 0) {
            LOG.info("[TerminalBane] 自检通过：{}/{} 项就位 ✓（{}）{}",
                    total - fail, total, ok.toString().trim(), coverage);
        } else {
            LOG.warn("[TerminalBane] 自检：{}/{} 项就位；⚠ 未就位（**下列为真·未挂载/未就位**；"
                            + "被裁决有意跳过的已单列、不计入）：{}；已就位：{}{}",
                    total - fail, total, bad.toString().trim(), ok.toString().trim(), coverage);
        }
        // 【修840】等场景触发（信息级，不是故障）
        if (lazyThirdParty.length() > 0) {
            LOG.info("[TerminalBane] 等场景触发（目标是第三方类且该类尚未加载，不是静默失效）：{}",
                    lazyThirdParty.toString().trim());
        }
        // 【接手轮 · 2026-10-15】有意跳过的 mixin 单独交代（信息级，不是故障）
        if (mSkipped > 0) {
            String sk = skippedIntent.toString().trim();
            if (mSkipped > 6) {
                StringBuilder first6 = new StringBuilder();
                int cnt = 0;
                for (String tok : sk.split(" ")) {
                    if (cnt++ >= 6) {
                        break;
                    }
                    first6.append(tok).append(' ');
                }
                sk = first6.toString().trim() + " 等 " + mSkipped + " 个";
            }
            LOG.info("[TerminalBane] mixin 裁决：本侧**有意跳过** {} 个（{}；不算未就位、不计入上面的分母）：{}",
                    mSkipped, MixinPolicy.summary(), sk);
        }
        // ---------- APPLIED 自证汇总（修246）：区分"挂了没跑"与"真跑过" ----------
        if (idle.length() > 0) {
            // 【修249】降噪：挂而未用列表只列前 6 个 + "等 N 个"，防 id 长龙刷屏
            String shown = idle.toString().trim();
            if (idleCount > 6) {
                StringBuilder first6 = new StringBuilder();
                int cnt = 0;
                for (String tok : shown.split(" ")) {
                    if (cnt++ >= 6) {
                        break;
                    }
                    first6.append(tok).append(' ');
                }
                shown = first6.toString().trim() + " 等 " + idleCount + " 个";
            }
            LOG.info("[TerminalBane] [APPLIED] 自证：本侧 {}/{} 个注入器真跑过；挂而未用（场景未触发，非故障）：{}｜挂载对账救回 {} 个（APPLIED/宽判判据）",
                    mMounted - idleCount, mMounted, shown, recovered285);
        } else {
            LOG.info("[TerminalBane] [APPLIED] 自证：本侧 {} 个注入器全部真跑过 ✓（挂载对账救回 {} 个）", mMounted, recovered285);
        }
    }

    /** 目标类里有没有我们注入的方法（mixin 生成名 handler$…$原名 ⇒ 四式匹配，防前缀/命名变体误配）。
     * <p>【修253】实战假阴性教训：修246 自检报 EntityTickList 两 mixin「未挂」，但 [APPLIED] 实锤它俩真跑过
     * （22:29:53/55）——mounted() 没匹配上 ≠ 没挂。现在：四式匹配 + 失败时 dump 目标类方法实样（自证闭环，
     * 一眼看出真生成名长啥样，杜绝「对账工具自己错」冒充「防线失效」）。 */
    /**
     * 【修840】目标类是否已经被 JVM 加载（不初始化，只探测）。
     *
     * <p>用途：区分"mixin 没挂上"与"目标类还没出现"。第三方动态类（如死亡时才换的 Player 子类）
     * 在没触发场景时本来就不存在，报成"静默失效"是误报。
     */
    private static boolean targetLoaded(String className) {
        try {
            if (className == null || className.isEmpty()) {
                return true;
            }
            String dotted = className.replace('/', '.');
            Class.forName(dotted, false, SelfCheck.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        } catch (Throwable t) {
            return true;   // 其它异常（链接错误等）当作已加载，保守处理
        }
    }

    private static boolean mounted(String className, String handlerPart) {
        // 【修285】三段判据（修253 实证假阴性的落地修）：
        // ①源名四式匹配 ②走 run() 分支的 APPLIED 硬证据 ③宽判：目标类存在 handler$ 注入痕迹。
        // 定因：@Inject handler 运行期生成名 = handler$zzd000$<目标方法名>，不含 mixin 源 handler 名
        //（实样 handler$zzd000$setHealth / terminalbane$guard 即铁证）——单靠①必假阴性。
        try {
            Class<?> c = Class.forName(className);
            String norm = handlerPart.replace("$", "");
            boolean anyHandler = false;
            for (Method m : c.getDeclaredMethods()) {
                String n = m.getName();
                if (n.equals(handlerPart) || n.endsWith(handlerPart)
                        || n.endsWith("$" + handlerPart) || n.replace("$", "").endsWith(norm)) {
                    return true;
                }
                if (n.startsWith("handler$")) {
                    anyHandler = true;
                }
            }
            if (anyHandler) {
                recovered285++; // 宽判救回（报告行展示，诚实边界：可能救回同目标类别的 mixin）
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 【修253】对账失败时 dump 目标类方法实样（最多 12 个）——自证闭环用。 */
    private static String mountSample(String className) {
        try {
            Class<?> c = Class.forName(className);
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (Method m : c.getDeclaredMethods()) {
                if (n++ >= 12) {
                    break;
                }
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(m.getName());
            }
            return className + " 实样[" + n + "]: " + sb;
        } catch (Throwable t) {
            return className + " 反射失败: " + t;
        }
    }

    /**
     * 56 个注入器的声明对账表（mixin 名 / 目标类 / 侧 / handler 名）——第32轮修246。
     * 目标类查"注入进去的方法在不在"（挂载对账）；handler 名查 {@link AppliedMark}（APPLIED 自证）。
     * 增删 mixin 时同步维护本表。
     */
    private static final String[][] DECLARED = {
            {"ClassInstanceMultiMapAddGuardMixin", "net.minecraft.util.ClassInstanceMultiMap", "S", "terminalbane$blockMultiMapAdd"},
            {"ClassInstanceMultiMapAddGuardMixin", "net.minecraft.util.ClassInstanceMultiMap", "S", "terminalbane$safeFind"},
            {"CustomPayloadAuditMixin", "net.minecraft.client.multiplayer.ClientPacketListener", "C", "terminalbane$auditPayload"},
            {"EntityAddGuardMixin", "net.minecraft.server.level.ServerLevel", "S", "terminalbane$blockAddFresh"},
            {"EntityAddGuardMixin", "net.minecraft.server.level.ServerLevel", "S", "terminalbane$blockAddEntity"},
            {"EntityLookupGuardMixin", "net.minecraft.world.level.entity.EntityLookup", "S", "terminalbane$blockAdd"},
            {"EntityManagerAddGuardMixin", "net.minecraft.world.level.entity.PersistentEntitySectionManager", "S", "terminalbane$blockBypass"},
            {"EntityManagerAddGuardMixin", "net.minecraft.world.level.entity.PersistentEntitySectionManager", "S", "terminalbane$blockAddWithEvent"},
            {"EntitySectionAddGuardMixin", "net.minecraft.world.level.entity.EntitySection", "S", "terminalbane$blockSectionAdd"},
            {"EntityTickGateMixin", "net.minecraft.world.entity.Entity", "S", "terminalbane$freezeTick"},
            {"EntityTickListAddGuardMixin", "net.minecraft.world.level.entity.EntityTickList", "S", "terminalbane$blockTickAdd"},
            {"EntityTickListNullGuardMixin", "net.minecraft.world.level.entity.EntityTickList", "S", "terminalbane$skipNulls"},
            {"InventoryGuardMixin", "net.minecraft.world.entity.player.Inventory", "S", "terminalbane$guardClear"},
            {"KickGuardMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$guardKick"},
            {"LevelFreezeMixin", "net.minecraft.world.level.Level", "S", "terminalbane$freezeBlockEntities"},
            {"LightningBoltColorMixin", "net.minecraft.client.renderer.entity.LightningBoltRenderer", "C", "terminalbane$markHead"},
            {"LightningBoltColorMixin", "net.minecraft.client.renderer.entity.LightningBoltRenderer", "C", "terminalbane$markReturn"},
            {"LightningBoltColorMixin", "net.minecraft.client.renderer.entity.LightningBoltRenderer", "C", "terminalbane$red"},
            {"LightningBoltColorMixin", "net.minecraft.client.renderer.entity.LightningBoltRenderer", "C", "terminalbane$green"},
            {"LightningBoltColorMixin", "net.minecraft.client.renderer.entity.LightningBoltRenderer", "C", "terminalbane$blue"},
            {"LightningBoltColorMixin", "net.minecraft.client.renderer.entity.LightningBoltRenderer", "C", "terminalbane$color"},
            {"LivingEntityHealthGateMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$blockSetHealth"},
            {"LivingEntityHealthGateMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$blockHeal"},
            {"LivingEntityTickGateMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$freezeLivingTick"},
            {"LivingSemanticsMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$semanticHealth"},
            {"LivingSemanticsMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$semanticAlive"},
            {"LivingSemanticsMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$semanticDeadOrDying"},
            {"NbtLoadSentinelMixin", "net.minecraft.world.entity.EntityType", "S", "terminalbane$dropRevivedFromNbt"},
            {"PacketGuardMixin", "net.minecraft.client.multiplayer.ClientPacketListener", "C", "terminalbane$guardMovePacket"},
            {"ParticleFreezeMixin", "net.minecraft.client.particle.ParticleEngine", "C", "terminalbane$freezeParticles"},
            {"ParticleGuardMixin", "net.minecraft.client.particle.ParticleEngine", "C", "terminalbane$guardParticle"},
            {"PosTraceMixin", "net.minecraft.client.multiplayer.ClientPacketListener", "C", "terminalbane$beforePosPacket"},
            {"PosTraceMixin", "net.minecraft.client.multiplayer.ClientPacketListener", "C", "terminalbane$afterPosPacket"},
            {"SectionRemoveGuardPersistentMixin", "net.minecraft.world.level.entity.PersistentEntitySectionManager$Callback", "S", "terminalbane$guardRemove"},
            {"SectionRemoveGuardTransientMixin", "net.minecraft.world.level.entity.TransientEntitySectionManager$Callback", "S", "terminalbane$guardRemove"},
            {"ServerCallbacksRemoveGuardMixin", "net.minecraft.server.level.ServerLevel$EntityCallbacks", "S", "terminalbane$onDestroyed"},
            {"ServerCallbacksRemoveGuardMixin", "net.minecraft.server.level.ServerLevel$EntityCallbacks", "S", "terminalbane$onTrackingEnd"},
            // 【接手轮】以前这条被误标成 onTrackingEnd；字节码实证 m_141983_ 是 onTickingEnd（tick 表移除）。
            //   改名后必须**单独登记**，否则它对账时会变成"未列出的注入器"（隐身）。
            {"ServerCallbacksRemoveGuardMixin", "net.minecraft.server.level.ServerLevel$EntityCallbacks", "S", "terminalbane$onTickingEnd"},
            {"ServerLevelFreezeMixin", "net.minecraft.server.level.ServerLevel", "S", "terminalbane$freezeTime"},
            {"ServerLevelFreezeMixin", "net.minecraft.server.level.ServerLevel", "S", "terminalbane$freezeWeather"},
            {"SetPosTraceMixin", "net.minecraft.world.entity.Entity", "S", "tb$setPos"},
            {"SetPosTraceMixin", "net.minecraft.world.entity.Entity", "S", "tb$setPosRaw"},
            {"SetPosTraceMixin", "net.minecraft.world.entity.Entity", "S", "tb$absMoveTo3"},
            {"SetPosTraceMixin", "net.minecraft.world.entity.Entity", "S", "tb$absMoveTo5"},
            {"SetPosTraceMixin", "net.minecraft.world.entity.Entity", "S", "tb$setBox"},
            {"SetPosTraceMixin", "net.minecraft.world.entity.Entity", "S", "tb$moveHead"},
            {"SetPosTraceMixin", "net.minecraft.world.entity.Entity", "S", "tb$moveReturn"},
            {"SpawnFreezeMixin", "net.minecraft.world.level.NaturalSpawner", "S", "terminalbane$freezeNaturalSpawn"},
            {"SwordSweepMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$sweep"},
            {"SynchedEntityDataGuardMixin", "net.minecraft.network.syncher.SynchedEntityData", "S", "terminalbane$guardSet1"},
            // 【接手轮】guardSet2（m_135381_）已删：字节码实证它内部就是调 m_276349_ ⇒ 同一路径被守两遍（复核 P2-1）
            {"SynchedEntityDataGuardMixin", "net.minecraft.network.syncher.SynchedEntityData", "S", "terminalbane$guardSet3"},
            {"SynchedEntityDataReadGuardMixin", "net.minecraft.network.syncher.SynchedEntityData", "S", "terminalbane$readGuard"},
            {"ItemStackDeathItemGateMixin", "net.minecraft.world.item.ItemStack", "S", "terminalbane$deathItemTick"},
            {"ServerBossEventGateMixin", "net.minecraft.server.level.ServerBossEvent", "S", "terminalbane$gateAddPlayer"},
            {"BossHealthOverlayGateMixin", "net.minecraft.client.gui.components.BossHealthOverlay", "C", "terminalbane$gateUpdate"},
            {"AttributeTraceMixin", "net.minecraft.world.entity.ai.attributes.AttributeInstance", "S", "terminalbane$traceSetBase"},
            {"EffectTraceMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$traceAddEffect1"},
            {"ConnectionSendTraceMixin", "net.minecraft.network.Connection", "S", "terminalbane$traceSend1"},
            {"DamageTraceMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$traceHurt"},
            {"DamageTraceMixin", "net.minecraft.world.entity.LivingEntity", "S", "terminalbane$traceSetHealth"},
            {"CommandTraceMixin", "net.minecraft.commands.Commands", "S", "terminalbane$tracePerform"},
            {"ClientDirectGateMixin", "net.minecraft.client.multiplayer.ClientPacketListener", "C", "terminalbane$gateEntityData"},
            {"ClientDirectGateMixin", "net.minecraft.client.multiplayer.ClientPacketListener", "C", "terminalbane$gateEquipment"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateCreative"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateContainer"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateMove"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateInteract"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateCommand"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gatePayload"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateAction"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateUseItem"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateUseItemOn"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateCarried"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gatePick"},
            {"ServerPacketGateMixin", "net.minecraft.server.network.ServerGamePacketListenerImpl", "S", "terminalbane$gateBook"},
            {"ClientOutboundGateMixin", "net.minecraft.network.Connection", "S", "terminalbane$outbound"},
            {"InventoryGuardMixin", "net.minecraft.world.entity.player.Inventory", "S", "terminalbane$traceSetItem"},
            // 【20261227 · 缺口补齐】外部命令护栏兜底 + 锁剑模式（容器点击/槽位放置/装备槽）
            {"ExternalCommandGuardMixin", "net.minecraft.commands.Commands", "S", "guardPrefixed"},
            {"SwordLockClickMixin", "net.minecraft.world.inventory.AbstractContainerMenu", "S", "clickBoundary"},
            {"SwordLockSlotMixin", "net.minecraft.world.inventory.Slot", "S", "mayPlace"},
            {"PlayerSetItemSlotGuardMixin", "net.minecraft.world.entity.player.Player", "S", "setItemSlot"},
            {"TeleportGuardMixin", "net.minecraft.world.entity.Entity", "S", "terminalbane$guardTeleport"},
            {"TickFreezeMixin", "net.minecraft.world.ticks.LevelTicks", "S", "terminalbane$freezeScheduledTicks"},
            {"TransientEntityAddGuardMixin", "net.minecraft.world.level.entity.TransientEntitySectionManager", "S", "terminalbane$denyClientRegister"},
            {"VoidPlatformMixin", "net.minecraft.world.level.levelgen.feature.VoidStartPlatformFeature", "S", "terminalbane$safeVoidPlatform"},
            {"ArchiveWriterTraceMixin", "net.minecraft.nbt.NbtIo", "S", "terminalbane$traceNbt1"},
            {"ArchiveWriterTraceMixin", "net.minecraft.nbt.NbtIo", "S", "terminalbane$traceNbt2"},
            {"ArchiveWriterTraceMixin", "net.minecraft.nbt.NbtIo", "S", "terminalbane$traceNbt3"},
            {"ArchiveWriterTraceMixin", "net.minecraft.nbt.NbtIo", "S", "terminalbane$traceNbt4"},
            {"ArchiveWriterTracePdsMixin", "net.minecraft.world.level.storage.PlayerDataStorage", "S", "terminalbane$traceSave"},
            {"MouseInputTraceMixin", "net.minecraft.client.MouseHandler", "C", "terminalbane$mouseInput"},
    };
}