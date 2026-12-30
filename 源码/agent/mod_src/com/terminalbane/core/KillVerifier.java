package com.terminalbane.core;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * 【20261218 · 加强计划 P0-2】KillVerifier：每次处决后自动验收“完美击败”，不再只靠人工 /tbk verify。
 *
 * <p>服务端标准（按 {@link KillPolicy.KillMode}）：<br>
 * - ERASE：{@code isRemoved() && !stillInLevel()}（端到端查无此实体）;<br>
 * - NORMAL_DEATH：API 血 / 字段血 / 同步槽三条读法全部 ≤ 0;<br>
 * - HYBRID：上述两者任一达标即可。<br>
 * IGNORE 目标不计失败。验收结果写 ActionLedger、DecisionLedger(VERIFY) 与失败告警，
 * 并排程 {@link KillVerifyClient} 做客户端可见层核对。</p>
 */
public final class KillVerifier {

    public static final AtomicLong CHECKS = new AtomicLong();
    public static final AtomicLong PASS = new AtomicLong();
    public static final AtomicLong FAIL = new AtomicLong();
    public static final AtomicLong IGNORED = new AtomicLong();

    private KillVerifier() {
    }

    /** 处决后自动验收；返回是否达标，不抛异常。 */
    public static boolean check(Entity e, String phase) {
        try {
            if (e == null) {
                return false;
            }
            UUID id = Identity.canonical(e.getUUID());
            KillPolicy.KillMode mode = KillPolicy.choose(e);
            if (mode == KillPolicy.KillMode.IGNORE) {
                IGNORED.incrementAndGet();
                return true;
            }
            CHECKS.incrementAndGet();
            StringBuilder detail = new StringBuilder();
            boolean ok = evaluate(e, mode, detail);
            if (ok) {
                PASS.incrementAndGet();
            } else {
                FAIL.incrementAndGet();
            }
            String line = "phase=" + (phase == null ? "-" : phase) + " mode=" + mode + " " + detail
                    + (ok ? " ⇒ PASS" : " ⇒ FAIL");
            try {
                ActionLedger.record("killVerify", id + " " + line);
            } catch (Throwable t) {
                SilentWatch.note("KillVerifier.ledger", t);
            }
            try {
                DecisionLedger.note(id, "VERIFY", ok ? "PASS" : "FAIL", line);
            } catch (Throwable t) {
                SilentWatch.note("KillVerifier.note", t);
            }
            if (!ok) {
                try {
                    GuardEvents.reportThrottled("killVerifyFail:" + id,
                            "§e[验收] 处决后未达完美标准：" + id + " " + line);
                } catch (Throwable t) {
                    SilentWatch.note("KillVerifier.report", t);
                }
            }
            try {
                KillVerifyClient.checkAsync(id.toString(), e.getId(), id, mode, false);
            } catch (Throwable t) {
                SilentWatch.note("KillVerifier.client", t);
            }
            // 【P0-1】成功路径追加 0.5/1.5/5/15s 客户端延时复核
            if (ok) {
                postCheck(e, phase, mode == KillPolicy.KillMode.ERASE);
            }
            return ok;
        } catch (Throwable t) {
            SilentWatch.note("KillVerifier.check", t);
            return false;
        }
    }

    private static boolean evaluate(Entity e, KillPolicy.KillMode mode, StringBuilder detail) {
        boolean removed = false;
        boolean inLevel = true;
        try {
            removed = e.isRemoved();
        } catch (Throwable t) {
            SilentWatch.note("KillVerifier.removed", t);
        }
        try {
            inLevel = BaneCore.stillInLevel(e);
        } catch (Throwable t) {
            SilentWatch.note("KillVerifier.inLevel", t);
        }
        boolean gone = removed && !inLevel;
        float api = Float.NaN;
        float field = Float.NaN;
        float sync = Float.NaN;
        if (e instanceof LivingEntity le) {
            try {
                TrueHealth.Reading rd = TrueHealth.read(le);
                api = rd.api;
                field = rd.field;
                sync = rd.sync;
            } catch (Throwable t) {
                SilentWatch.note("KillVerifier.read", t);
            }
        }
        detail.append("removed=").append(removed).append(" 在表=").append(inLevel)
                .append(" api=").append(api).append(" field=").append(field).append(" sync=").append(sync);
        if (mode == KillPolicy.KillMode.ERASE) {
            return gone;
        }
        if (mode == KillPolicy.KillMode.NORMAL_DEATH) {
            return (e instanceof LivingEntity) && livingDead(api, field, sync);
        }
        // HYBRID
        if (gone) {
            return true;
        }
        return (e instanceof LivingEntity) && livingDead(api, field, sync);
    }

    private static boolean livingDead(float api, float field, float sync) {
        return !Float.isNaN(api) && api <= 0.0F
                && !Float.isNaN(field) && field <= 0.0F
                && !Float.isNaN(sync) && sync <= 0.0F;
    }

    /**
     * 【P0-1】成功后的客户端延时复核排程：对 ERASE / 已知不死 / 自愈类（或已有中和会话）
     * 在 0.5/1.5/5/15 秒检查实体原始存储、静态缓存与事件总线。
     */
    public static void postCheck(Entity e, String phase, boolean force) {
        try {
            if (e == null || !BaneConfig.immortalCustody) {
                return;
            }
            String cn = e.getClass().getName();
            String root = NeutralizeSession.rootPackageOf(cn);
            if (root.isEmpty()) {
                return;
            }
            boolean classWide = NeutralizeSession.isClassWide(cn);
            boolean tracked = force || classWide || NeutralizeSession.shouldHide(e)
                    || NeutralizeSession.detectSelfHealing(e.getClass(), root)
                    || KillStateTable.isErased(e);
            if (!tracked) {
                return;
            }
            UUID id = Identity.canonical(e.getUUID());
            if (id == null) {
                return;
            }
            String name = "";
            try {
                name = e.getName().getString();
            } catch (Throwable ignored) {
            }
            KillVerifyClient.schedulePostChecks(id.toString(), e.getId(), id, cn, root,
                    name, classWide);
        } catch (Throwable t) {
            SilentWatch.note("KillVerifier.postCheck", t);
        }
    }

    public static String line() {
        return "验收=查" + CHECKS.get() + "/过" + PASS.get() + "/败" + FAIL.get() + "/略" + IGNORED.get()
                + " " + KillVerifyClient.line();
    }
}
