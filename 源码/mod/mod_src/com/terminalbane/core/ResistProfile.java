package com.terminalbane.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修905→906】**改血抗性画像 + 行为式外置账本扫表**。
 *
 * <p>能扛住"改血"的本质只有三种：①血不在我们能写的地方；②写了不算数；③打不到它。
 * 本类用**行为判据**（不点名任何 mod）把它们逐个破掉：
 * <ul>
 *   <li>{@link Kind#CAPPED}：写一次血再读回来，没变就是"写了不算数"；</li>
 *   <li>{@link Kind#HIDDEN}：JVM 隐藏类 + 随机改名指纹；</li>
 *   <li>外置账本：扫**同类名/伴生 jar** 里的管理器，按**行为**（返回集合的静态方法/字段）写 id、
 *       并调用"真值对象"的 kill/setHealth/damage/hurt/remove（不再依赖方法叫 hardRemoved 还是 active）。</li>
 * </ul>
 *
 * <p>【修906 三处加固】
 * <ol>
 *   <li>方法名白名单 → **行为探测**：任何静态方法/字段，只要返回 {@code Set/Collection/Map} 就去试写 id；</li>
 *   <li>id 写入支持 {@code Integer/Long/String/UUID/Entity} 全类型；{@code get} 支持 {@code (UUID)/(String)/(int)/(Object)}；</li>
 *   <li>真值匹配加**空间校验**（同维度 + 8 格内 / 同 UUID），并支持 {@code kill/setHealth/damage/hurt/remove} 五种落点。</li>
 * </ol>
 */
public final class ResistProfile {

    public enum Kind {
        NORMAL("常规"),
        METHOD_OVERRIDE("方法覆写"),
        CAPPED("写血无效/被钳制"),
        HIDDEN("隐藏类/随机改名"),
        REVIVE("复活重挂"),
        MIRROR("真值/皮囊分离");

        public final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    private static final Map<String, Kind> CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, Kind>();
    private static final java.util.concurrent.atomic.AtomicLong CAPPED_HITS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong ESCALATED =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong LEDGER_KILLS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong SCANNED_CLASSES =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    private ResistProfile() {
    }

    public static Kind classify(Entity e) {
        try {
            if (e == null) {
                return Kind.NORMAL;
            }
            String cls = e.getClass().getName();
            Kind k = CACHE.get(cls);
            if (k != null) {
                return k;
            }
            Kind out;
            if (isHidden(e.getClass())) {
                out = Kind.HIDDEN;
            } else if (DamagePlan.hardRead(e)) {
                out = Kind.METHOD_OVERRIDE;
            } else {
                out = Kind.NORMAL;
            }
            CACHE.put(cls, out);
            return out;
        } catch (Throwable t) {
            SilentWatch.note("ResistProfile.classify", t);
            return Kind.NORMAL;
        }
    }

    public static boolean isHidden(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            if (c.isHidden()) {
                return true;
            }
            String n = c.getName();
            String simple = n.substring(n.lastIndexOf('.') + 1);
            if (simple.matches("guard[0-9a-f]{8,}")) {
                return true;
            }
            return simple.startsWith("Hidden") && simple.length() > 8;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 写一次、读回来：没变 ⇒ CAPPED（写了不算数）。探测值随后复原。 */
    public static boolean probeWrite(Entity e) {
        try {
            if (!(e instanceof LivingEntity le)) {
                return false;
            }
            float before = le.getHealth();
            if (!(before > 1.0F)) {
                return false;
            }
            float target = Math.max(1.0F, before * 0.5F);
            le.setHealth(target);
            float after = le.getHealth();
            boolean capped = Math.abs(after - target) > 0.5F && Math.abs(after - before) < 0.5F;
            if (capped) {
                CAPPED_HITS.incrementAndGet();
                last = le.getClass().getSimpleName() + " 写" + target + "读回" + after;
                CACHE.put(le.getClass().getName(), Kind.CAPPED);
            }
            try {
                le.setHealth(before);
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return capped;
        } catch (Throwable t) {
            SilentWatch.note("ResistProfile.probeWrite", t);
            return false;
        }
    }

    /** 处决未成功时的升级链：画像 → 外置账本 → 直杀。 */
    /** 【修937】每类连续失败计数（≥2 次 ⇒ 停手 60 秒，防"一直撞同一堵墙"）。 */
    private static final java.util.Map<Class<?>, long[]> GIVE_UP =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, long[]>();

    private static boolean giveUp(Entity target) {
        try {
            long[] v = GIVE_UP.get(target.getClass());
            if (v == null) {
                return false;
            }
            if (TrustedClock.monoMillis() > v[1]) {
                GIVE_UP.remove(target.getClass());
                return false;
            }
            return v[0] >= 2;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void noteResult(Entity target, boolean ok) {
        try {
            if (ok) {
                GIVE_UP.remove(target.getClass());
                return;
            }
            long[] v = GIVE_UP.get(target.getClass());
            long now = TrustedClock.monoMillis();
            if (v == null) {
                GIVE_UP.put(target.getClass(), new long[]{1L, now + 60_000L});
            } else {
                v[0] = v[0] + 1L;
                v[1] = now + 60_000L;
                if (v[0] >= 2) {
                    GuardEvents.reportThrottled("giveUp:" + target.getClass().getName(),
                            "[修937 升级停手] " + target.getClass().getSimpleName()
                                    + " 连续 " + v[0] + " 次升级未生效 ⇒ 停手 60 秒（避免一直撞同一堵墙）");
                    try {
                        ActionLedger.cause("修937 升级停手", target.getClass().getSimpleName(),
                                "连续失败 " + v[0] + " 次");
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
    }

    public static boolean escalate(Entity target, Player attacker) {
        try {
            if (target == null) {
                return false;
            }
            if (target.isRemoved() && !BaneCore.stillInLevel(target)) {
                return true;
            }
            if (giveUp(target)) {
                return false;
            }
            Kind kind = classify(target);
            if (kind == Kind.CAPPED || probeWrite(target)) {
                kind = Kind.CAPPED;
            }
            // 【修926】★孪生替换★（比降级更彻底：die/isDeadOrDying 由我方实现接管）
            try {
                // 【修1283】隐藏类不换类：klass 元数据不受常规 retransform/redefine 管理，
                //   换成普通类后 G1 GC 扫描会读到损坏指针（实机 GC 崩溃），改走实例处决/写血路线。
                if (kind == Kind.HIDDEN) {
                    GuardEvents.reportThrottled("twinHiddenEsc:" + target.getUUID(),
                            "[修1283 孪生替换] 隐藏类跳过换类，改走实例处决｜class=" + target.getClass().getName());
                // 【修1105】就绪门（修422 纪律补齐）：kill 会走 die→loot ⇒ 资源未就绪时崩溃链。
                } else if (!com.terminalbane.core.ReadyGate.lethalOk()) {
                    com.terminalbane.core.ReadyGate.noteBlocked();
                } else if (ClassTwinSwap.trySwap(target)) {
                    try {
                        target.kill();
                    } catch (Throwable ignored) {
                        /* 允许：孪生类的 die 自己会移除 */
                    }
                    if (target.isRemoved() || !BaneCore.stillInLevel(target)) {
                        ESCALATED.incrementAndGet();
                        last = "孪生替换后移除";
                        return true;
                    }
                }
            } catch (Throwable t926) {
                SilentWatch.note("ResistProfile.twin926", t926);
            }
            // 【修928】★按需物理重定义（redefineClasses）★：比 retransform 更硬
            try {
                if (AgentSealRequest.redefine(target)) {
                    try {
                        AbsolutePriority.strike(target, attacker);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
            } catch (Throwable t928) {
                SilentWatch.note("ResistProfile.redefine928", t928);
            }
            // 【修927】★按需 retransform★：让 agent 立刻把它的方法整替成默认返回
            try {
                if (AgentSealRequest.seal(target)) {
                    try {
                        AbsolutePriority.strike(target, attacker);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
            } catch (Throwable t927) {
                SilentWatch.note("ResistProfile.seal927", t927);
            }
            // 【修925】★降级换类★：把目标 klass 换成父类 ⇒ 它自己的 hurt/die 不复存在 ⇒ 走原版实现再打一次
            try {
                if (ClassDowngrade.tryDowngrade(target, 4)) {
                    try {
                        String r = AbsolutePriority.strike(target, attacker);
                        if (target.isRemoved() || !BaneCore.stillInLevel(target)) {
                            ESCALATED.incrementAndGet();
                            last = "降级后直杀=" + r;
                            return true;
                        }
                    } catch (Throwable ignored) {
                        /* 允许：降级后直杀失败继续走账本 */
                    }
                }
            } catch (Throwable t925) {
                SilentWatch.note("ResistProfile.downgrade925", t925);
            }
            // 【修1092】降级不通（父类是抽象类）⇒ 直接终态回放：把活值换成死亡终态，
            //   不依赖它的 die/hurt，也不依赖 klass 可写。以前这条分支静默 break，白丢一次机会。
            try {
                if (ClassDowngrade.lastOutcome() == ClassDowngrade.Outcome.ABSTRACT_TARGET
                        && target instanceof net.minecraft.world.entity.LivingEntity le1092) {
                    if (TerminalReplay.kill(le1092)) {
                        ESCALATED.incrementAndGet();
                        last = "降级不通→终态回放";
                        return true;
                    }
                }
            } catch (Throwable t1092) {
                SilentWatch.note("ResistProfile.replay1092", t1092);
            }
            if (ledgerKill(target)) {
                LEDGER_KILLS.incrementAndGet();
                ESCALATED.incrementAndGet();
                try {
                    ActionLedger.cause("修905 改血升级", "外置账本",
                            target.getName().getString() + "｜画像=" + kind.label);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
                return true;
            }
            // 【修937】清第三方缓存的 Unsafe 引用（只封"取得"不够，使用面也要断）
            try {
                if (AgentSealRequest.clearUnsafeCaches()) {
                    try {
                        AbsolutePriority.strike(target, attacker);
                    } catch (Throwable ignored) {
                        /* 允许 */
                    }
                }
            } catch (Throwable t937) {
                SilentWatch.note("ResistProfile.unsafeClear937", t937);
            }
            // 【修930】堆扫描兜底：所有静态入口都没命中时，遍历对象图找账本
            try {
                if (HeapHunter.hunt(target) && (target.isRemoved() || !BaneCore.stillInLevel(target))) {
                    ESCALATED.incrementAndGet();
                    last = "堆扫描后移除";
                    return true;
                }
            } catch (Throwable t930) {
                SilentWatch.note("ResistProfile.heap930", t930);
            }
            try {
                String r = AbsolutePriority.strike(target, attacker);
                ESCALATED.incrementAndGet();
                last = target.getClass().getSimpleName() + " 直杀=" + r;
                try {
                    ActionLedger.cause("修905 改血升级", "直杀",
                            target.getName().getString() + "｜画像=" + kind.label + "｜" + r);
                } catch (Throwable ignored) {
                    /* 允许 */
                }
            } catch (Throwable ignored) {
                /* 允许 */
            }
            return target.isRemoved() || !BaneCore.stillInLevel(target);
        } catch (Throwable t) {
            SilentWatch.note("ResistProfile.escalate", t);
            return false;
        }
    }

    /**
     * 【修914】外置账本：全部下沉到 {@code core.ledger.LedgerRegistry}（结构/行为探测）。
     * 本方法保留为兼容入口（旧调用点不必改）。
     */
    public static boolean ledgerKill(Entity target) {
        try {
            return com.terminalbane.core.ledger.LedgerRegistry.kill(target, null);
        } catch (Throwable t) {
            SilentWatch.note("ResistProfile.ledgerKill", t);
            return false;
        }
    }

    public static String line() {
        return "改血画像=写不进" + CAPPED_HITS.get() + "/升级" + ESCALATED.get()
                + "/账本杀" + LEDGER_KILLS.get() + "/扫类" + SCANNED_CLASSES.get()
                + "（末次 " + last + "）｜" + com.terminalbane.core.ledger.LedgerRegistry.line();
    }
}
