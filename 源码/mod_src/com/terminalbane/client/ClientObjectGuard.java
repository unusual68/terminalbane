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
    /** 【第32轮修191】假死防护：记录原始玩家类（被掉包成 DeathLocalPlayer 时识别）。 */
    private static Class<?> cachedPlayerKlass;
    /** 【第32轮修192】反换回节流与死亡界面诊断。 */
    private static long lastUnswap192;
    private static int unswapTries192;
    private static long lastDeathScrLog192;
    /** 【第32轮修290 · 取长补短】三张表（实体数据 / 效果表 / 冷却表）检查的降频与日志节流：
     *  对手 super-steve（SSUtil.safeEntity）每 tick 把我们玩家的三张表换成它的 Safe* 副本类，
     *  我们每 tick 换回 ⇒ 每 tick 互搏、实测刷屏 10082 条/局（≈64 条/秒）。改为每 0.5 秒查一次、
     *  日志每 30 秒一条（带累计命中数）。 */
    private static long lastTableCheck290;
    private static long lastTableLog290;
    private static int tableHits290;
    private static int tableLogged290;
    private static Object cachedLevel;
    private static Object cachedFont;
    private static java.lang.reflect.Field fontField;
    private static boolean fontResolved;
    private static long fontCounter;

    private ClientObjectGuard() {
    }

    public static void tick() {
        if (!com.terminalbane.core.BaneConfig.clientHooks) { return; } // 【车45CF 修565】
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
                    mc.player = (net.minecraft.client.player.LocalPlayer) cachedPlayer;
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
                        long now = TrustedClock.monoMillis();
                        if (now - lastUnswap192 > 3000L && unswapTries192 < 5) {
                            lastUnswap192 = now;
                            unswapTries192++;
                            com.terminalbane.core.BaneGuard.tryUnswap(player, net.minecraft.client.player.LocalPlayer.class);
                            com.terminalbane.TerminalBaneMod.LOGGER.info("[假死防护] 反换回尝试 {}：{} → {}",
                                    unswapTries192, cur.getName(), player.getClass().getName());
                            com.terminalbane.core.GuardEvents.reportThrottled("fakedeath192",
                                    player.getClass() == net.minecraft.client.player.LocalPlayer.class
                                            ? "【假死防护】玩家被掉包 → 已反换回，恢复正常"
                                            : "【假死防护】检测到玩家被掉包（正在反换回，别再点重生）");
                        }
                    // 【第32轮修290】三张表（实体数据 / 效果表 / 冷却表）：
                    // 降频到每 0.5 秒查一次（原为每 tick）+ 日志每 30 秒一条（带累计命中数）。
                    // 治对手 super-steve（SSUtil.safeEntity 每 tick 把这三张表换成它的 Safe* 副本类）
                    // 与我方反换回的**每 tick 互搏刷屏**（实测 10082 条/局 ≈ 64 条/秒）。
                    long now290 = TrustedClock.monoMillis();
                    if (now290 - lastTableCheck290 >= 500L) {
                        lastTableCheck290 = now290;
                        String dataHit290 = null;
                        String fxHit290 = null;
                        String cdHit290 = null;
                        // 【第32轮修193】实体数据类被换（HurtSynchedEntityData）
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
                                alive196 = le196.getHealth() > 0.0F;
                            }
                            if (alive196) {
                                mc.setScreen(null);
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
                            boolean sword198 = (player instanceof net.minecraft.world.entity.player.Player psw198)
                                    && com.terminalbane.core.BaneGuard.holding(psw198);
                            boolean aliveNow198 = false;
                            if (player instanceof net.minecraft.world.entity.LivingEntity le198) {
                                aliveNow198 = le198.getHealth() > 0.0F && !le198.isDeadOrDying();
                            }
                            if (sword198 || aliveNow198) {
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
            // ---- 本地世界对象 ----
            try {
                Object level = mc.level;
                if (level == null) {
                    cachedLevel = null;
                } else if (cachedLevel == null) {
                    cachedLevel = level;
                } else if (level != cachedLevel) {
                    mc.level = (net.minecraft.client.multiplayer.ClientLevel) cachedLevel;
                }
            } catch (Throwable ignored) {
            }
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
