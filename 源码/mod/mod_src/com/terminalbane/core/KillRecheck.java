package com.terminalbane.core;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.Entity;

/**
 * 【修899 · 车A/A3】**击杀 30 秒回访闭环**。
 *
 * <p>为什么：`[修890 处决结果]` 只证明"这一刻 handled/isRemoved 为真"。
 * 19:20 那局就出现过"日志说杀死了，`/forge entity list` 里还挂着"的情况（尸体回填）。
 * 一次性打印看不出"30 秒后它是不是又活了/又被塞回来了"。
 *
 * <p>做法：处决成功后登记一条 {@code (uuid, 名字, 类名, 路径, 到期 tick)}；
 * 到期后回访一次，判定"真死 / 假死 / 复活"，失败则写台账并把目标记进
 * {@link AttackRetry} 的难杀表（下一刀会自动升级为总攻）。
 */
public final class KillRecheck {

    /** 回访延迟（毫秒）。给"复活/回填"留足发生时间。 */
    private static final long DELAY_MS = 30_000L;
    /** 队列上限（防长局无界增长）。 */
    private static final int MAX = 256;

    private static final class Pending {
        final String name;
        final String cls;
        final String path;
        final java.util.UUID id;
        final java.lang.ref.WeakReference<Entity> ref;
        final long dueMs;

        Pending(String name, String cls, String path, java.util.UUID id, Entity ref, long dueMs) {
            this.name = name;
            this.cls = cls;
            this.path = path;
            this.id = id;
            this.ref = ref == null ? null : new java.lang.ref.WeakReference<Entity>(ref);
            this.dueMs = dueMs;
        }
    }

    private static final List<Pending> QUEUE = new ArrayList<Pending>();
    private static final java.util.concurrent.atomic.AtomicLong
            SCHEDULED = new java.util.concurrent.atomic.AtomicLong(),
            CONFIRMED = new java.util.concurrent.atomic.AtomicLong(),
            GHOST = new java.util.concurrent.atomic.AtomicLong(),
            REVIVED = new java.util.concurrent.atomic.AtomicLong();

    private KillRecheck() {
    }

    /** 处决结束后调用（无论 handled 与否都登记：失败更需要回访）。 */
    public static void after(boolean handled, Entity target, String path) {
        try {
            if (target == null) {
                return;
            }
            // 【2026-12-16】真玩家不登记回访：judge 的 7 级除链/硬封杀对真人没有玩家闸。
            if (BaneCore.isRealPlayer(target)) {
                return;
            }
            boolean fresh = true;
            synchronized (QUEUE) {
                // 【20261225】按**引用身份**去重：同一对象的新命中替换旧条目（旧实现按 UUID 登记，
                //   真终端这类 getUUID() 每次随机的目标一次连击会排出十几条回访、成对真假死）。
                //   顺手清掉 WeakReference 已 GC 的旧条目。
                java.util.Iterator<Pending> it = QUEUE.iterator();
                while (it.hasNext()) {
                    Pending old = it.next();
                    Entity o = old.ref == null ? null : old.ref.get();
                    if (o == null) {
                        it.remove();
                        continue;
                    }
                    if (o == target) {
                        it.remove();
                        fresh = false;   // 同一对象重写条目：不重复计“登记”
                    }
                }
                while (QUEUE.size() >= MAX) {
                    QUEUE.remove(0);
                }
                QUEUE.add(new Pending(target.getName().getString(),
                        target.getClass().getName(),
                        (path == null ? "-" : path) + (handled ? "" : "(未处理)"),
                        target.getUUID(), target, TrustedClock.monoMillis() + DELAY_MS));
            }
            if (fresh) {
                SCHEDULED.incrementAndGet();
            }
        } catch (Throwable t) {
            SilentWatch.note("KillRecheck.after", t);
        }
    }

    /** 由 EntityPurge 的 tick 链驱动（每秒最多跑一次，代价可忽略）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            List<Pending> due = null;
            synchronized (QUEUE) {
                for (int i = QUEUE.size() - 1; i >= 0; i--) {
                    Pending p = QUEUE.get(i);
                    if (p.dueMs <= now) {
                        if (due == null) {
                            due = new ArrayList<Pending>();
                        }
                        due.add(p);
                        QUEUE.remove(i);
                    }
                }
            }
            if (due == null) {
                return;
            }
            for (Pending p : due) {
                judge(p);
            }
        } catch (Throwable t) {
            SilentWatch.note("KillRecheck.tick", t);
        }
    }

    /**
     * 【20261225】对象身份在表判据：不靠 UUID/id 查表，也不单信 isRemoved()。
     * <p>直接容器（{@link EntityTablePurge#directPresent}）按引用比对的 byId/byUuid/section/tickList
     * 任一命中 ⇒ 还在；{@link BaneCore#stillInLevel(Entity)} 再做身份遍历兜底。
     * 异常按“还在世界”处理（fail-closed），避免把没摘净的目标误判成真死。
     */
    private static boolean inWorldByRef(Entity e) {
        if (e == null) {
            return false;
        }
        try {
            if (e.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                try {
                    if (EntityTablePurge.directPresent(sl, e)) {
                        return true;
                    }
                } catch (Throwable t) {
                    SilentWatch.note("KillRecheck.inWorld.direct", t);
                }
            }
            return BaneCore.stillInLevel(e);
        } catch (Throwable t) {
            SilentWatch.note("KillRecheck.inWorld", t);
            return true;
        }
    }

    private static void judge(Pending p) {
        try {
            boolean removed;
            boolean inLevel;
            Entity refEntity = null;   // 【修924】提到外层：GC 判空与复活分支都要用
            try {
                refEntity = p.ref == null ? null : p.ref.get();
                if (refEntity == null) {
                    // 【修924】实体已被 GC ⇒ 判"真死"（不再重试），直接返回
                    CONFIRMED.incrementAndGet();
                    return;
                }
                // 【2026-12-16】老队列里若有真人：直接跳过，不做回访判定/除链/HardBan。
                if (BaneCore.isRealPlayer(refEntity)) {
                    return;
                }
                // 【修1037】★不死实体：不能按 isRemoved/在表 判"真死"★
                //   02:28 局篡改型Boss把 isRemoved 覆写成恒真，实体却还在世界刷 removed-packet
                //   ⇒ 旧判据会把"假成功"计成 CONFIRMED。这里只认**世界身份核验**通过。
                if (com.terminalbane.core.ImmortalCustody.isImmortal(refEntity)) {
                    boolean gone1037 = com.terminalbane.core.ImmortalCustody.verifyGone(refEntity);
                    if (!gone1037) {
                        com.terminalbane.core.ImmortalCustody.handleNow(refEntity);
                        gone1037 = com.terminalbane.core.ImmortalCustody.verifyGone(refEntity);
                    }
                    String verdict1037 = gone1037 ? "真死(世界身份核验通过)"
                            : "不死实体未通过世界身份核验（不判真死）";
                    if (gone1037) {
                        CONFIRMED.incrementAndGet();
                    } else {
                        GHOST.incrementAndGet();
                        AttackRetry.noteHardTarget(p.cls + "｜" + p.name, p.path);
                        try {
                            HardBan.add(refEntity, "回访=" + verdict1037);
                            HardBan.addSpot(refEntity, "回访=" + verdict1037);
                        } catch (Throwable ignored) {
                            /* 允许：封杀失败不阻断回访记账 */
                        }
                    }
                    try {
                        ActionLedger.record("修899 击杀回访",
                                p.name + "（" + p.cls + "）⇒ " + verdict1037 + "｜路径=" + p.path);
                    } catch (Throwable ignored) {
                        /* 允许：台账失败不影响判定 */
                    }
                    return;
                }
                removed = refEntity.isRemoved();
                // 【20261225】对象身份第一判据：原始容器按引用复核；isRemoved 只作诊断/分支，不单独判死。
                inLevel = inWorldByRef(refEntity);
            } catch (Throwable t) {
                // 【修952】判活异常 = "不知道"，不能判真死；按假死路径补摘/重试，避免放走最难杀的目标。
                removed = false;
                inLevel = true;
                SilentWatch.note("KillRecheck.judgeUnknown", t);
            }
            String verdict;
            // 【修1140】★硬证据优先 + 转移除链★
            //   旧判据是 `removed = refEntity.isRemoved()` —— 12-12 局的目标把它覆写成恒 false，
            //   于是 22 条回访全判成"复活（还在世界且没被移除）"，每条还顺带触发"防御加护 60 秒"
            //   （自己给自己续命），而 `带剑裸靶神躯=巡389/血0/死态0/移除0/回填0` 说明每一路修复都是 0 次
            //   —— 不是修不动，是判据和动作没对上。
            //   现在：① 先按世界身份判（getAllEntities/EntityLookup 里有没有**这个实例**）；
            //        ② 判不了"已除名" ⇒ 现场推一次 7 级除链（kill→终态→移除封印→摘表→停tick→冻结→抹除）；
            //        ③ 推完再判一次，仍不干净才落"复活/假死"。
            // 【20261225】口径统一到同一套对象身份快照（与修1150 的“L4 后立刻复核=净”同源）：
            //   ① 先按引用查原始容器（inWorldByRef）判断是否仍在世界；
            //   ② 仍在 ⇒ 推一次 7 级除链后**仍只按同一身份判据**复核（不再用随机 UUID 判真死/假死）；
            //   ③ BaneCore.goneByEvidence 只在身份判据已判“不在世界”后调用，保留半幽灵封杀/GhostRegistry 记账。
            boolean goneHard = !inWorldByRef(refEntity);
            String ladderNote = null;
            if (goneHard) {
                try {
                    BaneCore.goneByEvidence(refEntity);
                } catch (Throwable ignored) {
                    /* 允许：半幽灵记账失败不影响判定 */
                }
            } else {
                try {
                    ladderNote = RemovalLadder.run(refEntity);
                } catch (Throwable ignored) {
                    /* 允许：阶梯失败不阻断回访判定 */
                }
                try {
                    inLevel = inWorldByRef(refEntity);
                    removed = refEntity.isRemoved();
                } catch (Throwable ignored) {
                    /* 允许：复读失败沿用旧值 */
                }
                if (!inLevel) {
                    goneHard = true;
                    try {
                        BaneCore.goneByEvidence(refEntity);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                } else {
                    goneHard = BaneCore.goneByEvidence(refEntity);
                }
            }
            if (goneHard) {
                verdict = "真死(硬证据" + (ladderNote == null ? "" : "·除链后")
                        + "｜isRemoved=" + removed + " 在表=" + inLevel + ")";
                CONFIRMED.incrementAndGet();
            } else if (removed && !inLevel) {
                verdict = "真死";
                CONFIRMED.incrementAndGet();
            } else if (!removed && inLevel) {
                verdict = "复活（还在世界且没被移除）";
                REVIVED.incrementAndGet();
                AttackRetry.noteHardTarget(p.cls + "｜" + p.name, p.path);
                // 【修902】会复活的目标：直接进永久封杀（下一条插入就拒，并周期摘除）
                try {
                    if (refEntity != null && !refEntity.isRemoved()) {
                        HardBan.add(refEntity, "回访=" + verdict);
                        // 【修906】再记一个空间点：换 UUID 复活也逃不掉
                        HardBan.addSpot(refEntity, "回访=" + verdict);
                    }
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                // 【修899 · 车C/C2】攻防互馈：这一刀没打死 ⇒ 先给自己 60 秒加护
                DefenseBoost.boost(60_000L, "击杀回访=" + verdict);
            } else {
                // 【修947】★假死 = 移除态有了、实体还在表里 ⇒ 当场补一次底层摘除★
                //   本局 5 登记里 3 个假死（removed=true 在表=true）：只记"难杀"不改表，
                //   下一刀还是同一个结果。这里直接 StoragePurger 按引用掏底层存储 + 再置移除，
                //   然后重判一次；补摘成功就计真死，失败才记难杀 + HardBan。
                // 【修1081-H3】模式闸：本类原无 ModeGate，安全模式/研究档下仍直写移除态并广播。
                //   与其他清场入口同口径让路（只记录，不动表）。
                boolean repaired = false;
                try {
                    if (ModeGate.skip("KillRecheck.repairGhost")) {
                        repaired = false;
                    } else if (refEntity != null && refEntity.level() instanceof net.minecraft.server.level.ServerLevel sl947) {
                        StoragePurger.purge(sl947, refEntity);
                        refEntity.setRemoved(Entity.RemovalReason.DISCARDED);
                        // 【20261225】补摘成功只认对象身份不在世界（不信 isRemoved/随机 UUID）。
                        repaired = !inWorldByRef(refEntity);
                    }
                } catch (Throwable t947) {
                    SilentWatch.note("KillRecheck.repairGhost", t947);
                }
                if (repaired) {
                    verdict = "假死→补摘成功（removed=" + removed + " 在表=" + inLevel + "）";
                    CONFIRMED.incrementAndGet();
                    // 【修968】★补摘成功 ≠ 结束★
                    //   绿虫子这类目标会覆写 isRemoved() 恒返 false，然后**下一 tick 把自己重新插回表**：
                    //   我们补摘一次记 CONFIRMED 就收工 ⇒ 下一轮又"假死→补摘"，日志里 3 次是同一个循环。
                    //   现在补摘成功也进永久封杀 + 记空间点（换 UUID 复活也拒）。
                    try {
                        if (refEntity != null) {
                            HardBan.add(refEntity, "回访补摘=" + verdict);
                            HardBan.addSpot(refEntity, "回访补摘=" + verdict);
                        }
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                } else {
                    verdict = "假死（removed=" + removed + " 在表=" + inLevel + "）";
                    GHOST.incrementAndGet();
                    AttackRetry.noteHardTarget(p.cls + "｜" + p.name, p.path);
                    // 【修902】会复活/回填的目标：直接进永久封杀（下一条插入就拒，并周期摘除）
                    try {
                        if (refEntity != null) {
                            HardBan.add(refEntity, "回访=" + verdict);
                            // 【修906】再记一个空间点：换 UUID 复活也逃不掉
                            HardBan.addSpot(refEntity, "回访=" + verdict);
                        }
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
            }
            try {
                ActionLedger.record("修899 击杀回访",
                        p.name + "（" + p.cls + "）⇒ " + verdict + "｜路径=" + p.path);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            if (!"真死".equals(verdict)) {
                GuardEvents.reportThrottled("killRecheck:" + p.id,
                        "[修899 击杀回访] " + p.name + " ⇒ " + verdict + "｜路径=" + p.path
                                + "（已记为难杀目标，下一刀走总攻）");
            }
        } catch (Throwable t) {
            SilentWatch.note("KillRecheck.judge", t);
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "回访=登记" + SCHEDULED.get() + "/真死" + CONFIRMED.get()
                + "/假死" + GHOST.get() + "/复活" + REVIVED.get();
    }
}
