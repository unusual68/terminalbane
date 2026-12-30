package com.terminalbane.core;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.terminalbane.core.KillPolicy.KillMode;
import com.terminalbane.core.TrueHealth.Reading;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【20261218 · 加强计划 P0-2】客户端验收面：服务端处决后，在客户端可见层核对“完美击败”标准。
 *
 * <p>核对项：目标是否仍在客户端实体表；LivingEntity 的 API 血 / 字段血 / 同步槽是否全归零；
 * 若目标就是本地玩家，还要求 GUI 血槽为 0 且原版死亡界面出现。只读、不写回，任何异常吞掉并计数。
 * 【修1104】首查失败时在 +150ms、+400ms 延迟重查（最多 3 次），只有最终结论写台账与计数，
 * 消除服务端抹除到客户端同步之间的瞬时竞态假 FAIL；行内带「尝试=N」标明第几次定案。</p>
 */
public final class KillVerifyClient {

    public static final AtomicLong CHECKS = new AtomicLong();
    public static final AtomicLong PASS = new AtomicLong();
    public static final AtomicLong FAIL = new AtomicLong();

    // 【P0-1】秒杀后客户端延时复核（0.5s / 1.5s / 5s / 15s）
    public static final AtomicLong POST_CHECKS = new AtomicLong();
    public static final AtomicLong POST_PASS = new AtomicLong();
    public static final AtomicLong POST_FAIL = new AtomicLong();
    public static final AtomicLong RESURRECTIONS = new AtomicLong();
    public static final AtomicLong RECOVERED = new AtomicLong();
    private static final long[] POST_DELAY_MS = {500L, 1500L, 5000L, 15000L};
    private static final ConcurrentHashMap<String, Long> POST_SCHEDULED =
            new ConcurrentHashMap<String, Long>();

    private KillVerifyClient() {
    }

    /** 【修1104】首次检查不通过时的延迟重查（毫秒）；首查立即执行，最多共 3 次。 */
    private static final long[] RETRY_DELAY_MS = {150L, 400L};
    private static final int MAX_ATTEMPTS = 3;

    /** 服务端验收后调用：排到客户端主线程执行，不阻塞服务端 tick。 */
    public static void checkAsync(String key, int entityId, UUID uuid, KillMode mode, boolean chat) {
        checkAttempt(key, entityId, uuid, mode, chat, 0);
    }

    private static void checkAttempt(String key, int entityId, UUID uuid, KillMode mode, boolean chat, int attempt) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            mc.execute(() -> run(mc, key, entityId, uuid, mode, chat, attempt));
        } catch (Throwable t) {
            SilentWatch.note("KillVerifyClient.schedule", t);
        }
    }

    private static String fmt(float v) {
        return Float.isNaN(v) ? "NaN" : String.valueOf(v);
    }

    private static void run(Minecraft mc, String key, int entityId, UUID uuid, KillMode mode, boolean chat, int attempt) {
        try {
            String line;
            int fails = 0;
            if (mc.level == null || mc.player == null) {
                fails = 1;
                line = "[verify/client] " + key + " mode=" + mode + " 客户端无世界/玩家 ⇒ FAIL";
            } else {
                Entity found = null;
                try {
                    for (Entity e : mc.level.entitiesForRendering()) {
                        if (e == null) {
                            continue;
                        }
                        if ((entityId >= 0 && e.getId() == entityId)
                                || (uuid != null && uuid.equals(e.getUUID()))) {
                            found = e;
                            break;
                        }
                    }
                } catch (Throwable t) {
                    SilentWatch.note("KillVerifyClient.scan", t);
                }
                boolean present = found != null;
                float api = Float.NaN;
                float field = Float.NaN;
                float sync = Float.NaN;
                if (found instanceof LivingEntity le) {
                    try {
                        Reading rd = TrueHealth.read(le);
                        api = rd.api;
                        field = rd.field;
                        sync = rd.sync;
                    } catch (Throwable t) {
                        SilentWatch.note("KillVerifyClient.read", t);
                    }
                }
                float guiHp = Float.NaN;
                boolean deathScreen = false;
                boolean localDying = false;
                try {
                    guiHp = mc.player.getHealth();
                    deathScreen = mc.screen instanceof DeathScreen;
                    localDying = mc.player.isDeadOrDying() || mc.player.deathTime > 0;
                } catch (Throwable t) {
                    SilentWatch.note("KillVerifyClient.local", t);
                }
                boolean isSelf = uuid != null && uuid.equals(mc.player.getUUID());
                if (mode == KillMode.ERASE) {
                    if (present) {
                        fails++;
                    }
                } else if (mode == KillMode.HYBRID || mode == KillMode.NORMAL_DEATH) {
                    if (present && found instanceof LivingEntity) {
                        if (Float.isNaN(api) || api > 0.0F) {
                            fails++;
                        }
                        if (Float.isNaN(sync) || sync > 0.0F) {
                            fails++;
                        }
                        if (Float.isNaN(field) || field > 0.0F) {
                            fails++;
                        }
                    } else if (present) {
                        fails++;
                    }
                }
                if (isSelf) {
                    if (!deathScreen) {
                        fails++;
                    }
                    if (Float.isNaN(guiHp) || guiHp > 0.0F) {
                        fails++;
                    }
                    if (Float.isNaN(api) || api > 0.0F) {
                        fails++;
                    }
                }
                line = "[verify/client] " + key + " mode=" + mode + " 尝试=" + (attempt + 1)
                        + " 客户端存在=" + present
                        + " api=" + fmt(api) + " field=" + fmt(field) + " sync=" + fmt(sync)
                        + " GUI血=" + fmt(guiHp) + " 死亡界面=" + deathScreen
                        + " 本地玩家=目标:" + isSelf
                        + (isSelf ? " 本地isDeadOrDying=" + localDying : "")
                        + " 失败项=" + fails + (fails == 0 ? " ⇒ PASS" : " ⇒ FAIL");
            }
            boolean ok = fails == 0;
            if (!ok && attempt + 1 < MAX_ATTEMPTS) {
                // 【修1104】服务端抹除/归零到客户端还有 1~2 tick 的同步窗口；立即判 FAIL 会把正常竞态记成缺陷。
                try {
                    long delay = RETRY_DELAY_MS[Math.min(attempt, RETRY_DELAY_MS.length - 1)];
                    int next = attempt + 1;
                    CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS)
                            .execute(() -> checkAttempt(key, entityId, uuid, mode, chat, next));
                    return;
                } catch (Throwable t) {
                    SilentWatch.note("KillVerifyClient.retry", t);
                }
            }
            CHECKS.incrementAndGet();
            if (ok) {
                PASS.incrementAndGet();
            } else {
                FAIL.incrementAndGet();
            }
            try {
                ActionLedger.record("verifyClient", line);
            } catch (Throwable t) {
                SilentWatch.note("KillVerifyClient.ledger", t);
            }
            try {
                if (uuid != null) {
                    DecisionLedger.note(uuid, "VERIFY-C", ok ? "PASS" : "FAIL", line);
                }
            } catch (Throwable t) {
                SilentWatch.note("KillVerifyClient.note", t);
            }
            if (chat && mc.player != null) {
                try {
                    mc.player.displayClientMessage(Component.literal("§e" + line), false);
                } catch (Throwable t) {
                    SilentWatch.note("KillVerifyClient.chat", t);
                }
            }
        } catch (Throwable t) {
            FAIL.incrementAndGet();
            SilentWatch.note("KillVerifyClient.run", t);
        }
    }

    // ------------------------------------------------------------------ 【P0-1】延时复核

    /**
     * 秒杀成功路径调用：在 0.5s / 1.5s / 5s / 15s 检查客户端可见层与原始存储、
     * 静态缓存（LivingEntity→Float 等血条/阶段表）和自定义事件总线；任一在目标处回挂
     * ⇒ 记 FAIL_CLIENT_RESURRECT 并自动再中和 + 深摘。
     */
    public static void schedulePostChecks(String key, int entityId, UUID uuid,
                                          String className, String rootPkg,
                                          String displayName, boolean classWide) {
        try {
            if (className == null || className.isEmpty()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            Long prev = POST_SCHEDULED.get(key);
            if (prev != null && now - prev.longValue() < 3000L) {
                return;
            }
            if (POST_SCHEDULED.size() > 256) {
                POST_SCHEDULED.clear();
            }
            POST_SCHEDULED.put(key, Long.valueOf(now));
            for (int i = 0; i < POST_DELAY_MS.length; i++) {
                final long delay = POST_DELAY_MS[i];
                try {
                    CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS)
                            .execute(() -> schedulePostRun(key, entityId, uuid, className,
                                    rootPkg, displayName, classWide, delay));
                } catch (Throwable t) {
                    SilentWatch.note("KillVerifyClient.postExecutor", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("KillVerifyClient.schedulePostChecks", t);
        }
    }

    private static void schedulePostRun(String key, int entityId, UUID uuid, String className,
                                        String rootPkg, String displayName, boolean classWide,
                                        long delayMs) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            mc.execute(() -> runPostProbe(mc, key, entityId, uuid, className,
                    rootPkg, displayName, classWide, delayMs));
        } catch (Throwable t) {
            SilentWatch.note("KillVerifyClient.schedulePostRun", t);
        }
    }

    private static void runPostProbe(Minecraft mc, String key, int entityId, UUID uuid,
                                     String className, String rootPkg, String displayName,
                                     boolean classWide, long delayMs) {
        try {
            if (mc == null || mc.level == null) {
                return;
            }
            POST_CHECKS.incrementAndGet();
            List<Entity> residues = ClientGhostDrop.findResidues(
                    mc.level, uuid, entityId, className, rootPkg, classWide);
            int cached = NeutralizeSession.probeStaticResidues(className, uuid, entityId);
            boolean busSwapped = BusGuard.isBusSwapped();
            boolean busByTarget = false;
            try {
                Object cur = BusGuard.currentBus();
                if (cur != null) {
                    String bn = cur.getClass().getName();
                    busByTarget = bn.equals(className)
                            || (rootPkg != null && !rootPkg.isEmpty()
                                && (bn.equals(rootPkg) || bn.startsWith(rootPkg + ".")))
                            || bn.startsWith(className + "$");
                }
            } catch (Throwable ignored) {
            }
            boolean busHit = busSwapped && busByTarget;
            // 【20261223-6】实体回挂判定只看"实体残影/缓存残影"：目标类的自愈代码换掉事件总线 ≠ 实体复活。
            //   旧逻辑把 busHit 也算 hit ⇒ 混沌凋零每次自愈换总线都会触发 FAIL_CLIENT_RESURRECT
            //   + recoverFromProbe（重扫描/再中和循环，纯烧 CPU）。busHit 单独在下面走"只写回总线"分支。
            boolean hit = !residues.isEmpty() || cached > 0;
            StringBuilder sb = new StringBuilder();
            sb.append("[verify/post] ").append(key)
                    .append(" 延时=").append(delayMs).append("ms")
                    .append(" 类=").append(className)
                    .append(" 实体残影=").append(residues.size())
                    .append(" 缓存残影=").append(cached)
                    .append(" 总线被换=").append(busSwapped)
                    .append(" 目标总线=").append(busByTarget);
            if (hit) {
                POST_FAIL.incrementAndGet();
                RESURRECTIONS.incrementAndGet();
                sb.append(" ⇒ FAIL_CLIENT_RESURRECT");
                String line = sb.toString();
                try {
                    ActionLedger.record("FAIL_CLIENT_RESURRECT", line);
                } catch (Throwable ignored) {
                }
                try {
                    if (uuid != null) {
                        DecisionLedger.note(uuid, "FAIL_CLIENT_RESURRECT", "FAIL", line);
                    }
                } catch (Throwable ignored) {
                }
                try {
                    GuardEvents.reportThrottled("failClientResurrect:" + key,
                            "【P0-1】检测到秒杀后回挂（" + (displayName == null ? "" : displayName)
                                    + "）⇒ 自动再中和+深摘：" + line);
                } catch (Throwable ignored) {
                }
                int dropped = 0;
                try {
                    dropped = NeutralizeSession.recoverFromProbe(mc.level, className, rootPkg,
                            uuid, entityId, displayName, classWide);
                } catch (Throwable t) {
                    SilentWatch.note("KillVerifyClient.postRecover", t);
                }
                RECOVERED.addAndGet(Math.max(0, dropped));
                sb.append(" 自动中和/深摘=").append(dropped);
                line = sb.toString();
                try {
                    ActionLedger.record("FAIL_CLIENT_RESURRECT_recover", line);
                } catch (Throwable ignored) {
                }
            } else if (busHit) {
                sb.append(" ⇒ BUS_ONLY（实体未回挂，仅目标类自愈换总线；已写回，不计复活）");
                try {
                    ActionLedger.record("verifyClientPostBusOnly", sb.toString());
                } catch (Throwable ignored) {
                }
                try {
                    GuardEvents.reportThrottled("failClientBusOnly:" + key,
                            "【P0-1】实体未回挂，但目标类把事件总线换走（"
                                    + (displayName == null ? "" : displayName) + "）⇒ 已写回总线（不计复活、不触发再中和）");
                } catch (Throwable ignored) {
                }
            } else {
                POST_PASS.incrementAndGet();
                sb.append(" ⇒ PASS");
            }
            try {
                ActionLedger.record("verifyClientPost", sb.toString());
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            POST_FAIL.incrementAndGet();
            SilentWatch.note("KillVerifyClient.runPostProbe", t);
        }
    }

    public static String line() {
        return "客户端验收=查" + CHECKS.get() + "/过" + PASS.get() + "/败" + FAIL.get()
                + " 延时复核=查" + POST_CHECKS.get() + "/过" + POST_PASS.get() + "/败" + POST_FAIL.get()
                + "/回挂" + RESURRECTIONS.get() + "/恢复" + RECOVERED.get();
    }
}
