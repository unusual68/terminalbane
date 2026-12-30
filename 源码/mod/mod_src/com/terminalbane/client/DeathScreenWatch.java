package com.terminalbane.client;

import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.BaneConfig;
import com.terminalbane.core.GuardEvents;
import com.terminalbane.core.TrustedClock;
import net.minecraft.client.Minecraft;

/**
 * 【修395 · 红队第十三轮 W49】死亡界面 / 界面接管的**只记账**哨兵。
 *
 * <p><b>要治的对手（entityeraser_re 实证）</b>：它有整套 {@code DeathBuffer}/{@code DeathRenderer}
 * （含自定义 GLSL、GDI 后端、Guava/Gson/ICU），会把死亡做成自己的一屏“回放”，文案是
 * 「无法重生」「无法退出」「X被移除了」⇒ **它接管了死亡界面**（与渲染接管同类）。
 *
 * <p><b>本类刀法（只记账+告警，不写回）</b>：客户端每 2 秒看一次当前 {@code Screen}：
 * 若玩家正在死亡/濒死（{@code isDeadOrDying()}）而当前界面**不是原版/我方**实现
 * ⇒ 记「死亡界面被接管」并实名；非死亡状态下的第三方界面只计一次（避免刷屏）。
 *
 * <p>诚实边界：本类**不做任何界面写回**（把 death screen 抢回原版会与对手的渲染/输入逻辑打架，
 * 风险高，须先红队推演）；它与 HUD 保底（修389）互补：HUD 负责“看得见手里有什么”，
 * 本类负责“知道是谁在接管界面”。
 */
public final class DeathScreenWatch {

    private static final AtomicLong DEATH_TAKEOVER = new AtomicLong();
    private static final AtomicLong OTHER_TAKEOVER = new AtomicLong();
    private static volatile long lastMs;
    private static volatile String lastNote = "";
    /** 【修397-W56】行为面探针状态：濒死起始时刻 + 是否见过界面（只报一次）。 */
    private static volatile long deathSinceMs;
    private static volatile boolean deathScreenSeen;
    /** 【修397-W56】「死亡界面没出现」计数。 */
    private static final AtomicLong DEATH_MISSING = new AtomicLong();
    /** 【修626-O】写回次数（把接管界面关掉、回到游戏）。 */
    private static final AtomicLong SCREEN_RESTORED = new AtomicLong();

    private DeathScreenWatch() {
    }

    private static boolean isOurs(String cls) {
        return cls == null || cls.startsWith("net.minecraft.") || cls.startsWith("com.terminalbane.");
    }

    /** 每 2 秒一轮（由 PlayerRendererRestore 的同一 ticker 驱动）。 */
    public static void tick() {
        try {
            // 【修1299】hudRescue 关闭时仍要盯第三方死亡界面（持剑/吞真死开启时）。
            if (!BaneConfig.hudRescue && !BaneConfig.swallowRealDeath) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.player == null || mc.level == null) {
                return;
            }
            long now = TrustedClock.monoMillis();
            // 【修1119】2000ms → 200ms：2 秒的轮询间隔意味着接管屏能在屏幕上停将近两秒，
            //   玩家早就看见了。缩到 200ms（5 次/秒）后，写回延迟落在 1~2 帧的量级。
            if (now - lastMs < 200L) {
                return;
            }
            lastMs = now;
            boolean dying = false;
            try {
                dying = mc.player.isDeadOrDying();
            } catch (Throwable ignored) {
            }
            // 【修626-O】★自伤盲点修正★：上面的 isDeadOrDying 已被我方神躯读取锚定（修598）报成 false
            //   ⇒ 神躯玩家永远走不到"死亡接管"分支（我们把自己的哨兵骗瞎了）。
            //   这里改用**原始信号**：deathTime>0（实体字段，不经过方法锚定）或同步血量≤0。
            boolean rawDead = false;
            try {
                // deathTime 是**实体字段**（不经过方法锚定，也不依赖 AccessTransformer）
                if (mc.player.deathTime > 0) {
                    rawDead = true;
                }
            } catch (Throwable ignored) {
            }
            dying = dying || rawDead;
            Object scr = mc.screen;
            // 【修397-W56】行为面探针：死亡界面**是否如期出现**
            //   （对手可以不换 Screen，只吞掉/延迟它 ⇒ 只看“Screen 是不是第三方”会漏）
            if (dying) {
                if (deathSinceMs == 0L) {
                    deathSinceMs = now;
                    deathScreenSeen = scr != null;
                } else if (!deathScreenSeen && now - deathSinceMs > 8000L) {
                    deathScreenSeen = true; // 只报一次
                    DEATH_MISSING.incrementAndGet();
                    GuardEvents.reportThrottled("deathmissing397",
                            "[修397-W56 死亡界面行为面] 玩家已濒死 " + ((now - deathSinceMs) / 1000L)
                                    + " 秒而**界面上什么都没有**（mc.screen=null）⇒ 死亡界面疑似被吞/被延迟"
                                    + "（对手可以不换 Screen，只 override 渲染/输入来实现接管）");
                }
            } else if (deathSinceMs != 0L) {
                deathSinceMs = 0L;
                deathScreenSeen = false;
            }
            if (scr == null) {
                return;
            }
            String cls = scr.getClass().getName();
            if (isOurs(cls)) {
                return;
            }
            // 【修1121】已封禁的界面若还挂在屏上（对手绕过 setScreen 直写字段 / 封禁前一刻推进来的）
            //   ⇒ 立刻关掉：渲染层已经不画它了，但 Screen 在场会吃掉移动/攻击输入。
            if (com.terminalbane.client.HostileScreenGuard.banned(cls)) {
                try {
                    mc.setScreen(null);
                    SCREEN_RESTORED.incrementAndGet();
                } catch (Throwable ignored) {
                }
                return;
            }
            // 【修1120】此刻持剑也算：真死标记在场时 wardedNow 会因 REAL_DEAD 变 false，
            //   而用户要求"持剑就是不死"——只认背包里此刻有没有剑。
            boolean holdNow = false;
            try {
                holdNow = BaneConfig.swallowRealDeath
                        && com.terminalbane.core.BaneGuard.holding(mc.player)
                        && !com.terminalbane.core.ServerDeathMark.forced();
            } catch (Throwable ignored) {
                /* 允许：读不到背包按未持剑处理 */
            }
            boolean deathish = cls.contains("DeathScreen") || cls.contains("GameOverScreen")
                    // 【修1120】持剑 + 服务端死标 + 第三方混淆名界面 ⇒ 也算死亡接管
                    || (holdNow && com.terminalbane.core.ServerDeathMark.active())
                    || (cls.contains("Death") && (cls.contains("Screen") || cls.contains("Gui") || cls.contains("Render")));
            if (dying || deathish) {
                long n = DEATH_TAKEOVER.incrementAndGet();
                lastNote = "死亡界面=" + cls;
                // 【修626-O】★从"只记账"升级为"拦得住"★：神躯在场时直接把接管界面关掉、回到游戏。
                //   与新增的 DeathScreenGateMixin（setScreen 处拦死亡类界面）互补：
                //   闸管"开门"，这里管"已经开着的门"（含名字不像 Death 的自定义接管屏）。
                boolean restored = false;
                // 【修1121】反复弹的同一种界面 ⇒ 会话内封禁（治 4~5Hz 一开一关的"一直闪"）。
                //   第一次看到只计数；同一类名 5 秒内第 2 次出现就封禁；下一轮 setScreen 直接被闸取消。
                boolean nowBanned = com.terminalbane.client.HostileScreenGuard.observe(cls);
                try {
                    // 【修669】改用档位无关的 wardedNow：旧判据 readActive 只在金身档成立，
                    //   护盾档下"记账"分支会走，但"写回（关掉界面）"分支一次都不跑。
                    if ((BaneConfig.hudRescue || BaneConfig.swallowRealDeath) && mc.player != null
                            && (nowBanned || holdNow || com.terminalbane.core.HolderWard.wardedNow(mc.player))) {
                        mc.setScreen(null);
                        SCREEN_RESTORED.incrementAndGet();
                        restored = true;
                        com.terminalbane.core.ActionLedger.record("fakeDeath",
                                "已写回：关闭接管界面 " + cls + "（回游戏）｜dying=" + dying
                                        + "／封禁=" + nowBanned);
                    }
                } catch (Throwable ignored) {
                }
                // 【修1121】判定"该关"就顺手封禁 —— 只关门不锁门，对手下一轮又推开（闪烁的根因）。
                //   玩家按键打开的界面不封（那可能是他自己点开的配置页，只是恰好在濒死态被我们关掉）。
                if (restored && !com.terminalbane.client.HostileScreenGuard.openedByUser(cls)) {
                    com.terminalbane.client.HostileScreenGuard.ban(cls, "死亡态接管屏（哨兵写回）");
                }
                GuardEvents.reportThrottled("death395:" + cls,
                        "[修395-W49 死亡界面接管] 玩家死亡/界面伪造时当前界面是 " + cls
                                + "（非原版 DeathScreen）⇒ 被第三方接管（第 " + n + " 次）"
                                + (restored ? " ⇒ 【已写回】关闭该界面回到游戏" : "（记账；写回条件未满足）")
                                + (nowBanned ? "｜【修1121】已封禁该类界面（会话内不再弹）" : ""));
            } else {
                OTHER_TAKEOVER.incrementAndGet();
                lastNote = "第三方界面=" + cls;
                // 【修1121】持剑时"非死亡态"的第三方界面也参与"反复弹"计数：
                //   对手可能先把客户端的死亡态抹平（我们的钉血/清零也会），再推屏 ⇒ 不能只靠 dying 分支。
                boolean bannedNow = false;
                try {
                    bannedNow = com.terminalbane.core.BaneGuard.holding(mc.player)
                            && com.terminalbane.client.HostileScreenGuard.observe(cls);
                    if (bannedNow) {
                        mc.setScreen(null);
                        SCREEN_RESTORED.incrementAndGet();
                    }
                } catch (Throwable ignored) {
                }
                GuardEvents.reportThrottled("screen395:" + cls,
                        "[修395-W49 界面接管] 当前界面 " + cls + " 由第三方提供（非死亡态，只记账）"
                                + (bannedNow ? "｜【修1121】反复弹出 ⇒ 已封禁并关闭" : ""));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 一行摘要（core 侧反射读取）。 */
    public static String summary() {
        try {
            long d = DEATH_TAKEOVER.get();
            long o = OTHER_TAKEOVER.get();
            long m = DEATH_MISSING.get();
            if (d == 0 && o == 0 && m == 0) {
                return "界面接管=0";
            }
            return "界面接管=死亡" + d + "/其它" + o + "/界面未现" + m + "/已写回" + SCREEN_RESTORED.get()
                    + "（最近：" + lastNote + "）｜" + com.terminalbane.client.HostileScreenGuard.summary();
        } catch (Throwable t) {
            return "界面接管=?";
        }
    }
}