package com.terminalbane.client;

import com.terminalbane.core.TrustedClock;
import com.terminalbane.core.BaneConfig;
import net.minecraft.client.Minecraft;

/**
 * 客户端核心对象守护（第31轮修7 · **通用代码对抗**）。
 * <p>
 * **不看是谁**：本地玩家对象 / 本地世界对象 / 字体对象被「换成别的实例」时 → 立即写回原引用。
 * （历史上出现过：把玩家换成"死亡玩家"、把世界换成空世界、把字体换成自己的彩虹字体。）
 * <p>
 * 只在「同一会话内对象被替换」时写回；玩家/世界正常置空（退出世界）会重置缓存，不会误写。
 */
public final class ClientObjectGuard {

    /** 第31轮修21：字体字段反射是否解析成功（供「启动自检」判断）。 */
    public static boolean fontReady() {
        return fontField != null;
    }
    private static Object cachedPlayer;
    /**
     * 【修1237】重生完成时清空玩家缓存：原版会在收到 ClientboundRespawnPacket 后创建新的
     * LocalPlayer 真身，若不清缓存，tick() 的 sameId 判据会把 mc.player 写回旧尸体 ⇒ 幽灵态。
     * 由 ClientDirectGateMixin#respawnAudit 在重生包 HEAD 调用。
     */
    public static void resetPlayerCache() {
        cachedPlayer = null;
        cachedPlayerKlass = null;
        unswapTries192 = 0;
    }
    /** 【第32轮修191】假死防护：记录原始玩家类（被掉包成 DeathLocalPlayer 时识别）。 */
    private static Class<?> cachedPlayerKlass;
    /** 【第32轮修192】反换回节流与死亡界面诊断。 */
    private static long lastUnswap192;
    private static int unswapTries192;
    /** 【修1085】上一次抢回是否成功（只在状态翻转时打日志，避免每 tick 刷屏）。 */
    private static boolean lastUnswapOk192;
    private static long lastDeathScrLog192;
    /** 【第32轮修290 · 取长补短】三张表（实体数据 / 效果表 / 冷却表）检查的降频与日志节流：
     *  对手 外部模组（外部保活）每 tick 把我们玩家的三张表换成它的 Safe* 副本类，
     *  我们每 tick 换回 ⇒ 每 tick 互搏、实测刷屏 10082 条/局（≈64 条/秒）。改为每 0.5 秒查一次、
     *  日志每 30 秒一条（带累计命中数）。 */
    private static long lastTableCheck290;
    private static long lastTableLog290;
    private static int tableHits290;
    private static int tableLogged290;
    private static Object cachedLevel;
    /** 【修1250】LevelRenderer.level（SRG f_109465_）反射句柄：只用于读回自证，写回走 setLevel。 */
    private static java.lang.reflect.Field rendererLevelField;
    private static boolean rendererLevelFieldTried;
    private static long lastRenderLevelSyncLog;
    private static int renderLevelSyncFixes;
    private static Object cachedFont;
    private static java.lang.reflect.Field fontField;
    private static boolean fontResolved;
    private static long fontCounter;
    /** 【修1110】tick 开始抢回计数与日志节流。 */
    private static int preUnswaps;
    private static long lastPreLog;
    private static int preUnswapOk;

    private ClientObjectGuard() {
    }

    /**
     * 【修1110】客户端 tick **开始**时抢先换回（治「进世界就动不了」）。
     *
     * <p>12-05 16:43 局实测：{@code net.kele.loli_pickaxe} 每 5 tick 左右把本地玩家换成
     * {@code ClientLoliPlayer}（3 分半累计 {@code 反换回 #2300+}）。原实现只在
     * {@code ClientTickEvent.END} 换回 —— 但**移动是在 tick 中段跑的**（{@code Level.tickEntities}
     * → {@code LocalPlayer.tick} → {@code travel} → {@code move}），等我们换回时本 tick 已经跑完
     * ⇒ 每个 tick 的移动都跑在对手子类上（它的 {@code travel} 不推位置）⇒ 坐标一格不动。
     * <p>这里把"换回"提前到 tick 最开头，让真正的 {@code LocalPlayer.tick()} 来跑移动。
     */
    public static void preTick() {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks()) {
                return;
            }
            if (!BaneConfig.clientObjectGuard) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) {
                return;
            }
            // 【修1250】tick 最开头先把「逻辑世界 / 渲染世界」对齐（防对手只换掉渲染器指向的影子世界）。
            ensureClientWorld(mc);
            if (mc.player.getClass() == net.minecraft.client.player.LocalPlayer.class) {
                return;
            }
            String before = mc.player.getClass().getName();
            com.terminalbane.core.BaneGuard.tryUnswap(mc.player, net.minecraft.client.player.LocalPlayer.class);
            preUnswaps++;
            boolean ok = mc.player.getClass() == net.minecraft.client.player.LocalPlayer.class;
            if (ok) {
                preUnswapOk++;
            }
            long now = TrustedClock.monoMillis();
            if (preUnswaps <= 3 || now - lastPreLog >= 30000L) {
                lastPreLog = now;
                com.terminalbane.TerminalBaneMod.LOGGER.info(
                        "[修1110 tick前抢回] 玩家类 {} → {}（{}）｜累计抢回 {}/成功 {}",
                        before, mc.player.getClass().getSimpleName(),
                        ok ? "已换回" : "仍被换", preUnswaps, preUnswapOk);
            }
        } catch (Throwable ignored) {
            /* 允许：抢回失败不连累客户端 tick */
        }
    }

    /**
     * 【修1250】**渲染世界闸**：LevelRenderer.level 必须等于 mc.level。
     *
     * <p>实机（2026-12-24 23:45 局）：外部模组的 {@code Helper.safeLevel} 把 {@code mc.level} 换成
     * {@code BadClientLevel}（影子世界），同时把 {@code mc.levelRenderer.level} 也指过去。
     * 旧对象守护只把 {@code mc.level} 写回原世界，**渲染器仍读影子世界**：影子世界的区块缓存/
     * 实体表收不到任何更新 ⇒ 玩家看得到 HUD、能选中方块和实体，却**看不见方块和生物**。
     * 这里把渲染器也写回当前逻辑世界；只读当前值，必须与 mc.level 同一个对象才算对齐。
     */
    public static void enforceBeforeRender() {
        try {
            if (!com.terminalbane.core.DefenseSeal.clientHooks()) {
                return;
            }
            if (!BaneConfig.clientObjectGuard) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) {
                return;
            }
            ensureClientWorld(mc);
        } catch (Throwable ignored) {
            /* 允许：渲染前守护失败不能连累渲染线程 */
        }
    }

    /** 校正本地世界对象，并把 LevelRenderer.level 同步到同一个对象（只在对不上时写回）。 */
    private static void ensureClientWorld(Minecraft mc) {
        try {
            if (mc == null) {
                return;
            }
            Object level = mc.level;
            if (level == null) {
                cachedLevel = null;
                return;
            }
            if (cachedLevel == null) {
                // 首见锚点优先取玩家自己的世界：若 mc.level 先被换成影子子类，玩家身上仍是原版 ClientLevel。
                Object anchor = null;
                try {
                    if (mc.player != null && mc.player.level() != null
                            && mc.player.level().getClass()
                            == net.minecraft.client.multiplayer.ClientLevel.class) {
                        anchor = mc.player.level();
                    }
                } catch (Throwable ignored) {
                }
                cachedLevel = anchor != null ? anchor : level;
            }
            if (level != cachedLevel) {
                boolean genuineNewWorld = false;
                try {
                    // 合法换世界/换维度/重生的新 ClientLevel 就是原版类；影子世界（BadClientLevel）是子类。
                    genuineNewWorld = level.getClass()
                            == net.minecraft.client.multiplayer.ClientLevel.class;
                } catch (Throwable ignored) {
                }
                if (genuineNewWorld) {
                    cachedLevel = level;
                } else {
                    try {
                        mc.level = (net.minecraft.client.multiplayer.ClientLevel) cachedLevel;
                    } catch (Throwable ignored) {
                    }
                }
            }
            Object effective = mc.level;
            if (effective != null && effective == cachedLevel) {
                syncRendererLevel(mc, effective);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 把 LevelRenderer.level 写回当前逻辑世界；附读回自证与有限日志（同状态翻转才打）。 */
    private static void syncRendererLevel(Minecraft mc, Object level) {
        try {
            Object renderer = mc.levelRenderer;
            if (renderer == null || level == null) {
                return;
            }
            java.lang.reflect.Field f = rendererLevelField;
            if (!rendererLevelFieldTried) {
                rendererLevelFieldTried = true;
                try {
                    Class<?> lr = net.minecraft.client.renderer.LevelRenderer.class;
                    for (String n : new String[]{"f_109465_", "level"}) {
                        try {
                            f = lr.getDeclaredField(n);
                            f.setAccessible(true);
                            break;
                        } catch (NoSuchFieldException ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
                rendererLevelField = f;
            }
            Object before = null;
            try {
                if (f != null) {
                    before = f.get(renderer);
                }
            } catch (Throwable ignored) {
            }
            if (before == level) {
                return; // 常态：同一个对象，直接返回
            }
            boolean ok = false;
            try {
                if (renderer instanceof net.minecraft.client.renderer.LevelRenderer lr) {
                    lr.setLevel((net.minecraft.client.multiplayer.ClientLevel) level);
                    ok = true;
                }
            } catch (Throwable ignored) {
            }
            if (!ok) {
                try {
                    if (f != null) {
                        f.set(renderer, level);
                        ok = true;
                    }
                } catch (Throwable ignored) {
                }
            }
            Object after = before;
            try {
                if (f != null) {
                    after = f.get(renderer);
                }
            } catch (Throwable ignored) {
            }
            boolean verified = (f == null) ? ok : (after == level);
            if (verified) {
                renderLevelSyncFixes++;
                long now = TrustedClock.monoMillis();
                if (renderLevelSyncFixes <= 3 || now - lastRenderLevelSyncLog >= 30000L) {
                    lastRenderLevelSyncLog = now;
                    com.terminalbane.TerminalBaneMod.LOGGER.info(
                            "[修1250 渲染世界同步] LevelRenderer.level={} 与客户端世界={} 不一致（疑影子世界换壳）⇒ 已写回当前世界｜累计 {}",
                            before == null ? "null" : before.getClass().getName(),
                            level.getClass().getName(), renderLevelSyncFixes);
                }
                com.terminalbane.core.GuardEvents.reportThrottled("renderLevelSync1250",
                        "[修1250 渲染世界同步] 渲染器被指向影子世界 ⇒ 已写回当前客户端世界（修复“看不见方块和生物”）");
            } else {
                com.terminalbane.core.GuardEvents.reportThrottled("renderLevelSyncFail1250",
                        "[修1250 渲染世界同步] 写回失败：LevelRenderer.level 仍非当前世界｜期望="
                                + level.getClass().getName() + " 实际="
                                + (after == null ? "null" : after.getClass().getName()));
            }
        } catch (Throwable ignored) {
        }
    }

    public static void tick() {
        if (!com.terminalbane.core.DefenseSeal.clientHooks()) { return; } // 【车45CF 修565】
        try {
            // 【接手轮 · 复核 P2】★字段隔离必须在 clientObjectGuard 早退**之前**★：
            //   它有自己的开关（`fieldIsolation`，见 FieldIsolation.tick 第一行），原来被
            //   `clientObjectGuard=false` 连坐 ⇒ 关掉"对象守护"会**连带停掉 11 个键的字段隔离**
            //   （与"护命闸被 commandGuard 连坐"是同一类错误）。
            // 【修291】字段隔离守护（内部 0.5 秒节流）；【修299·补全②】把「K 菜单是否开着」传进去。
            try {
                net.minecraft.client.Minecraft mc291 = net.minecraft.client.Minecraft.getInstance();
                com.terminalbane.core.FieldIsolation.tick(
                        mc291 != null && mc291.screen instanceof com.terminalbane.client.BaneConfigScreen);
            } catch (Throwable ignored) {
                /* 允许：字段隔离失败不连累下面的对象守护 */
            }
            if (!BaneConfig.clientObjectGuard) {
                return;
            }
            // 【修303】在案类型的实体渲染器哑火（EntityRenderer 层：把在案类型的渲染器换成空渲染器 ⇒ 模型不画）
            try {
                com.terminalbane.client.InCaseRendererMute.tick();
            } catch (Throwable ignored) {
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            // ---- 本地玩家对象 ----
            try {
                Object player = mc.player;
                if (player == null) {
                    cachedPlayer = null;
                } else if (cachedPlayer == null) {
                    cachedPlayer = player;
                } else if (player != cachedPlayer) {
                    // 【修1083】同一玩家（UUID 相同）被掉包 ⇒ 换回原版实例；
                    //   **不同 UUID（重生/换世界）**是新身体，必须接受新实例——旧实现一律换回
                    //   cachedPlayer ⇒ 重生后玩家被锁死在旧实体上（幽灵状态、输入全失效）。
                    boolean sameId = false;
                    try {
                        java.util.UUID a = ((net.minecraft.world.entity.Entity) player).getUUID();
                        java.util.UUID b = ((net.minecraft.world.entity.Entity) cachedPlayer).getUUID();
                        sameId = a != null && a.equals(b);
                    } catch (Throwable ignored) {
                    }
                    // 【修1237】同 UUID ≠ 一定被掉包：**死亡重生就是同 UUID 的新身体**。
                    //   旧实现同 UUID 一律换回缓存 ⇒ 重生后 mc.player 被锁死在旧尸体（幽灵、
                    //   不在 tick 表、输入失效），屏幕里渲染的真身却动不了——用户"控制另一个玩家"。
                    //   新判据：看谁"活着/在表里"。新 player 活且缓存已 removed ⇒ 接受新身体。
                    boolean acceptNew = false;
                    if (sameId) {
                        try {
                            net.minecraft.world.entity.Entity newE = (net.minecraft.world.entity.Entity) player;
                            net.minecraft.world.entity.Entity oldE = (net.minecraft.world.entity.Entity) cachedPlayer;
                            float newHp = newE instanceof net.minecraft.world.entity.LivingEntity
                                    ? ((net.minecraft.world.entity.LivingEntity) newE).getHealth() : 0.0F;
                            float oldHp = oldE instanceof net.minecraft.world.entity.LivingEntity
                                    ? ((net.minecraft.world.entity.LivingEntity) oldE).getHealth() : 0.0F;
                            boolean newAlive = !newE.isRemoved() && newHp > 0.0F;
                            boolean oldDead = oldE.isRemoved() || oldHp <= 0.0F;
                            if (newAlive && oldDead) {
                                acceptNew = true;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!sameId || acceptNew) {
                        // 新身体（换世界/重生）：接受新实例，反换回计数清零
                        cachedPlayer = player;
                        unswapTries192 = 0;
                    } else {
                        // 真·同 UUID 掉包（原版实例被外部换成假体）：换回缓存的原版实例
                        mc.player = (net.minecraft.client.player.LocalPlayer) cachedPlayer;
                    }
                }
            } catch (Throwable ignored) {
            }
            // ---- 【第32轮修191/192】假死防护 v2：类被掉包 → 反换回；死亡界面 → 诊断 ----
            try {
                Object player = mc.player;
                if (player == null) {
                    cachedPlayerKlass = null;
                } else {
                    Class<?> cur = player.getClass();
                    if (cachedPlayerKlass == null) {
                        cachedPlayerKlass = cur;
                    }
                    if (cur != net.minecraft.client.player.LocalPlayer.class) {
                        if (mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
                            mc.setScreen(null);
                        }
                        // 【修1083】★拉锯必胜改法★：12-02 局实锤——对手每 tick 掉包 SafeLocalPlayer
                        //   （拿上它的剑时尤其密集），旧实现 3 秒一次、最多 5 次 ⇒ 尝试耗尽后玩家
                        //   **永远停在 SafeLocalPlayer 上**（travel 被对手 override ⇒ 动不了）。
                        //   现在：间隔 300ms（对手 50ms 一次，我们抢不回节奏但保证 6 tick 内换回）、
                        //   上限是"连续失败"而非"终身配额"——一旦换回成功就重置计数，对手再换就再试。
                        // 【修1084】★节奏对齐★：12-02 二局实锤——300ms 换回仍让玩家在 SafeLocalPlayer
                        //   上停留最多 5 tick（5/6 时间动不了 = 体感还是"动不了"）。对手 50ms 掉包，
                        //   我们就 50ms 换回（每 client tick 一次）：掉包→下一 tick 即真身，体感不掉速。
                        //   只比一次字段 + 条件触发 tryUnswap，成本可忽略；日志/广播仍由 GuardEvents 节流。
                        long now = TrustedClock.monoMillis();
                        // 【修1085】★修掉"永远尝试 1"★：12-03 局实锤——对手每 tick 掉包，我们每 tick
                        //   换回成功（类瞬间变回 LocalPlayer）⇒ 计数立刻清零 ⇒ 日志永远是"尝试 1"，
                        //   同时每 tick 一条 LOGGER.info 把日志刷爆（一局上千条）。
                        //   现在：① 每 tick 照抢（对手每 tick 换，我们就每 tick 抢，体感才不掉速）；
                        //   ② 计数 = 累计抢救次数（只增不清，供自证）；③ 日志只在"首次 / 每 100 次 /
                        //   状态翻转（成功↔仍被换）"时打一条，其余静默。
                        boolean canTry192 = (now - lastUnswap192 > 50L);
                        if (canTry192) {
                            lastUnswap192 = now;
                            unswapTries192++;
                            com.terminalbane.core.BaneGuard.tryUnswap(player, net.minecraft.client.player.LocalPlayer.class);
                            boolean okNow = mc.player != null
                                    && mc.player.getClass() == net.minecraft.client.player.LocalPlayer.class;
                            if (unswapTries192 == 1 || unswapTries192 % 100 == 0 || okNow != lastUnswapOk192) {
                                lastUnswapOk192 = okNow;
                                com.terminalbane.TerminalBaneMod.LOGGER.info(
                                        "[假死防护] 反换回 #{}：{} → {}（{}）",
                                        unswapTries192, cur.getName(),
                                        mc.player == null ? "?" : mc.player.getClass().getSimpleName(),
                                        okNow ? "已换回" : "仍被换/下一tick再抢");
                            }
                            com.terminalbane.core.GuardEvents.reportThrottled("fakedeath192",
                                    okNow
                                            ? "【假死防护】玩家被掉包 → 已反换回，恢复正常"
                                            : "【假死防护】检测到玩家被掉包（正在反换回，别再点重生）");
                        }
                    // 【第32轮修290】三张表（实体数据 / 效果表 / 冷却表）：
                    // 降频到每 0.5 秒查一次（原为每 tick）+ 日志每 30 秒一条（带累计命中数）。
                    // 治对手 外部模组（外部保活 每 tick 把这三张表换成它的 Safe* 副本类）
                    // 与我方反换回的**每 tick 互搏刷屏**（实测 10082 条/局 ≈ 64 条/秒）。
                    long now290 = TrustedClock.monoMillis();
                    if (now290 - lastTableCheck290 >= 500L) {
                        lastTableCheck290 = now290;
                        String dataHit290 = null;
                        String fxHit290 = null;
                        String cdHit290 = null;
                        // 【第32轮修193】实体数据类被换（外部同步数据）
                        try {
                            if (player instanceof net.minecraft.world.entity.LivingEntity leD) {
                                if (leD.getEntityData().getClass() != net.minecraft.network.syncher.SynchedEntityData.class) {
                                    com.terminalbane.core.BaneGuard.tryUnswap(leD.getEntityData(),
                                            net.minecraft.network.syncher.SynchedEntityData.class);
                                    dataHit290 = leD.getEntityData().getClass().getName();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        // 【第32轮修194】“效果表 / 冷却表被换”（SafeEffectMap / SafeItemCooldowns）
                        try {
                            if (player instanceof net.minecraft.world.entity.player.Player cp194) {
                                java.util.Map<?, ?> fxMap194 = cp194.getActiveEffectsMap();
                                if (fxMap194.getClass() != java.util.HashMap.class) {
                                    com.terminalbane.core.BaneGuard.tryUnswap(fxMap194, java.util.HashMap.class);
                                    fxHit290 = fxMap194.getClass().getName();
                                }
                                if (cp194.getCooldowns().getClass() != net.minecraft.world.item.ItemCooldowns.class) {
                                    com.terminalbane.core.BaneGuard.tryUnswap(cp194.getCooldowns(),
                                            net.minecraft.world.item.ItemCooldowns.class);
                                    cdHit290 = cp194.getCooldowns().getClass().getName();
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        if (dataHit290 != null || fxHit290 != null || cdHit290 != null) {
                            tableHits290++;
                            if (now290 - lastTableLog290 >= 30000L) {
                                lastTableLog290 = now290;
                                com.terminalbane.TerminalBaneMod.LOGGER.info(
                                        "[假死防护] 表被掉包 → 已反换回（本段命中 {} 次｜累计 {} 次，日志已降噪）：数据={} 效果={} 冷却={}",
                                        tableHits290 - tableLogged290, tableHits290, dataHit290, fxHit290, cdHit290);
                                tableLogged290 = tableHits290;
                            }
                        }
                    }
                    }
                    // 【第32轮修196】“自定义死亡界面”（非原版 DeathScreen，如对手自绘的 SSDeathScreen）→ 关闭
                    try {
                        net.minecraft.client.gui.screens.Screen scr196 = mc.screen;
                        if (scr196 != null && !(scr196 instanceof net.minecraft.client.gui.screens.DeathScreen)
                                && scr196.getClass().getName().toLowerCase(java.util.Locale.ROOT).contains("deathscreen")) {
                            boolean alive196 = true;
                            if (player instanceof net.minecraft.world.entity.LivingEntity le196) {
                                alive196 = le196.getHealth() > 0.0F && le196.deathTime <= 0;
                            }
                            // 【修1113】自定义死亡屏同样按"护体优先"：血被写 0 不再等于该放行。
                            boolean warded196 = mc.player != null
                                    && com.terminalbane.core.HolderWard.wardedNow(mc.player);
                            // 【修1120】此刻持剑 ⇒ 连真死界面一起关（含混淆类名的第三方接管屏）
                            boolean hold196 = mc.player != null
                                    && com.terminalbane.core.BaneConfig.swallowRealDeath
                                    && com.terminalbane.core.BaneGuard.holding(mc.player)
                                    && !com.terminalbane.core.ServerDeathMark.forced();
                            if (com.terminalbane.core.PlayerWardPolicy.closeDeathScreen(
                                    warded196, true, false, alive196, hold196)) {
                                mc.setScreen(null);
                                HostileScreenGuard.ban(scr196.getClass().getName(),
                                        "修1299 第三方死亡界面（对象守卫关闭）");
                                com.terminalbane.TerminalBaneMod.LOGGER.info("[假死防护] 检测到自定义死亡界面（{}）→ 已关闭",
                                        scr196.getClass().getName());
                                com.terminalbane.core.GuardEvents.reportThrottled("customdeath196",
                                        "【假死防护】检测到“自定义死亡界面” → 已关闭");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    // 【第32轮修198】“假死”死亡界面（原版 DeathScreen，带剑/已存活时弹出）→ 直接关
                    try {
                        if (mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
                            // 【修1113】同 ClientEvents.onScreenOpening：holding 只看当前主手，
                            //   主手被换的窗口里为 false；改用 wardedNow（含魂绑/剑契/10s 宽限）。
                            boolean warded198 = mc.player != null
                                    && com.terminalbane.core.HolderWard.wardedNow(mc.player);
                            boolean aliveNow198 = false;
                            if (player instanceof net.minecraft.world.entity.LivingEntity le198) {
                                aliveNow198 = le198.getHealth() > 0.0F && !le198.isDeadOrDying()
                                        && le198.deathTime <= 0;
                            }
                            boolean pending198 = mc.player != null
                                    && com.terminalbane.core.PlayerLifecycleCoordinator
                                    .protectedRecoveryPending(mc.player.getUUID());
                            // 【修1120】此刻持剑 ⇒ 原版 DeathScreen（服务端真死）也关
                            boolean hold198 = mc.player != null
                                    && com.terminalbane.core.BaneConfig.swallowRealDeath
                                    && com.terminalbane.core.BaneGuard.holding(mc.player)
                                    && !com.terminalbane.core.ServerDeathMark.forced();
                            if (com.terminalbane.core.PlayerWardPolicy.closeDeathScreen(
                                    warded198, true, pending198, aliveNow198, hold198)) {
                                mc.setScreen(null);
                                com.terminalbane.TerminalBaneMod.LOGGER.info("[假死防护] “假死”死亡界面（带剑/已存活）→ 已关闭");
                                com.terminalbane.core.GuardEvents.reportThrottled("fakedeathui198",
                                        "【假死防护】检测到“假死”死亡界面 → 已关闭（带剑金身）");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    if (mc.screen instanceof net.minecraft.client.gui.screens.DeathScreen) {
                        long now2 = TrustedClock.monoMillis();
                        if (now2 - lastDeathScrLog192 > 1000L) {
                            lastDeathScrLog192 = now2;
                            String h = "?";
                            boolean dd = false;
                            if (player instanceof net.minecraft.world.entity.LivingEntity le) {
                                h = String.valueOf(le.getHealth());
                                dd = le.isDeadOrDying();
                            }
                            com.terminalbane.TerminalBaneMod.LOGGER.info("[诊断] 死亡界面出现：class={} health={} deadOrDying={}",
                                    cur.getName(), h, dd);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // ---- 本地世界对象 + 渲染世界（LevelRenderer.level）对账 ----
            ensureClientWorld(mc);
            // ---- 字体对象（反射；被掉包就写回；每 10 tick 查一次，避免每帧反射）----
            if (++fontCounter % 10 != 0) {
                return;
            }
            try {
                if (!fontResolved) {
                    // 【接手轮 · 复核 P1】两个修正：
                    //   ① 字段名：`f_91064_` 在 1.20.1 SRG 里是 **DebugRenderer**，Font 是 **f_91062_**
                    //      ⇒ 原来的"字体守护"守的是错对象：字体被掉包永远不会被写回，fontReady() 还谎报 true。
                    //      （javap 实证：Minecraft.f_91062_ = net.minecraft.client.gui.Font；
                    //        f_91063_=GameRenderer、f_91064_=DebugRenderer）
                    //   ② 判据：**校验字段类型**（Font）—— 名字再写错也不会再把别的对象当字体。
                    for (String name : new String[]{"font", "f_91062_"}) {
                        try {
                            java.lang.reflect.Field f = Minecraft.class.getDeclaredField(name);
                            if (!net.minecraft.client.gui.Font.class.isAssignableFrom(f.getType())) {
                                continue;   // 类型不符 ⇒ 不是字体字段，换下一个候选
                            }
                            f.setAccessible(true);
                            fontField = f;
                            break;
                        } catch (Throwable ignored) {
                        }
                    }
                    // 只有**真解析到**才置"已解析"：原来无论成败都置 true ⇒ 一次失败就永久放弃（无重试）
                    if (fontField != null) {
                        fontResolved = true;
                    }
                }
                if (fontField != null) {
                    Object font = fontField.get(mc);
                    if (font == null) {
                        cachedFont = null;
                    } else if (cachedFont == null) {
                        cachedFont = font;
                    } else if (font != cachedFont) {
                        fontField.set(mc, cachedFont);
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            // 【修294 · 分级留痕】客户端对象守护是关键路径：异常不再静默
            //（它守护 player/level/font 与三张表，静默吞掉等于「守护悄悄失效」）
            com.terminalbane.core.PathTrace.fail("ClientObjectGuard.tick", t);
        }
    }
}
