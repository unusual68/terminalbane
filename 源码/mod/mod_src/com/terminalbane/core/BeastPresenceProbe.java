package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import com.terminalbane.entity.AnnihilationBeast;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.LevelEntityGetter;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 【修732】**在场不变量的只读采样器**。
 *
 * <p>每 1 秒（由 {@code AnnihilationBeast.ensureAll} 在 <b>任何修复动作之前</b>调用）按
 * {@link PresenceInvariant} 的 13 个源采样一次；只在位图变化/恢复/持续缺失时写日志，
 * 不改实体、不补表、不调用任何 repair 方法。
 *
 * <p>为什么必须“先采样后修复”：{@code quickRawRepair/ensurePresent/ensureSurface} 会在同一 tick
 * 把多数缺失修回去；采样放在修复之后，看到的永远是“修好之后”，等于没有证据
 * （本仓库 L-192/L-199 的“账本全绿、症状还在”就是这一类）。
 */
public final class BeastPresenceProbe {

    /** 全量采样间隔：与 ensureSurface 的 1s 终态复验同频。 */
    private static final long FULL_MS = 1000L;
    /** 同一个缺失位图持续存在时，最多每 5 秒重复一条。 */
    private static final long MISS_REPEAT_MS = 5000L;

    /** 按对象身份记“上次位图/上次日志”，不能用 Entity.equals（id 会被对手改写）。 */
    private static final Map<AnnihilationBeast, Integer> LAST_MASK = new IdentityHashMap<>();
    private static final Map<AnnihilationBeast, Long> LAST_LOG_MS = new IdentityHashMap<>();

    private static volatile long lastFullMs;
    private static volatile String lastLine = "未采样";

    private BeastPresenceProbe() {
    }

    /** 只读采样全部候选；调用点必须早于本轮的 quickRawRepair/ensurePresent/ensureSurface。 */
    public static void observeAll(List<AnnihilationBeast> candidates) {
        try {
            if (candidates == null || candidates.isEmpty()) {
                return;
            }
            long now = TrustedClock.monoMillis();
            if (now - lastFullMs < FULL_MS) {
                return;
            }
            lastFullMs = now;
            for (AnnihilationBeast b : candidates) {
                if (b == null) {
                    continue;
                }
                try {
                    int mask = PresenceInvariant.bits(probe(b));
                    report(b, mask, now);
                } catch (Throwable t) {
                    SilentWatch.note("BeastPresenceProbe.sample", t);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("BeastPresenceProbe.observeAll", t);
        }
    }

    /** 最近一次采样行（供 10 秒账本追加；没有采样过返回“未采样”）。 */
    public static String line() {
        return lastLine;
    }

    /** 停服清空，防跨局对象引用泄漏。 */
    public static void clear() {
        try {
            LAST_MASK.clear();
            LAST_LOG_MS.clear();
            lastLine = "未采样";
            lastFullMs = 0L;
        } catch (Throwable t) {
            SilentWatch.note("BeastPresenceProbe.clear", t);
        }
    }

    // ------------------------------------------------------------------ 只读读口

    private interface Read {
        boolean get() throws Throwable;
    }

    private static boolean safe(Read r, String where) {
        try {
            return r != null && r.get();
        } catch (Throwable t) {
            SilentWatch.note(where, t);
            return false;
        }
    }

    private static ServerLevel server(AnnihilationBeast b) {
        try {
            return b != null && b.level() instanceof ServerLevel sl ? sl : null;
        } catch (Throwable t) {
            SilentWatch.note("BeastPresenceProbe.server", t);
            return null;
        }
    }

    private static PresenceInvariant.Probe probe(final AnnihilationBeast b) {
        return new PresenceInvariant.Probe() {
            @Override
            public boolean health() {
                return safe(() -> b.getHealth() > 0.0F && !b.isDeadOrDying(), "presence.health");
            }

            @Override
            public boolean registered() {
                return safe(() -> AnnihilationBeast.presenceRegistered(b), "presence.registered");
            }

            @Override
            public boolean ledgered() {
                return safe(() -> AnnihilationBeast.presenceLedgered(b), "presence.ledgered");
            }

            @Override
            public boolean commandVisible() {
                return safe(() -> commandHas(server(b), b), "presence.command");
            }

            @Override
            public boolean selectorVisible() {
                return safe(() -> CommandSurface.selectorVisible(server(b), b), "presence.selector");
            }

            @Override
            public boolean sectionVisible() {
                return safe(() -> EntitySurface.sectionHasReadOnly(
                        ReadSurfaceAudit.sectionStorage(server(b)), b), "presence.section");
            }

            @Override
            public boolean ticking() {
                return safe(() -> CommandSurface.tickingReadOnly(server(b), b), "presence.ticking");
            }

            @Override
            public boolean typeOk() {
                return safe(() -> b.expectedType() == null || RawIdentity.rawType(b) == b.expectedType(),
                        "presence.type");
            }

            @Override
            public boolean uuidOk() {
                return safe(() -> b.expectedUuid() == null
                        || b.expectedUuid().equals(RawIdentity.rawUuid(b)), "presence.uuid");
            }

            @Override
            public boolean idOk() {
                return safe(() -> b.expectedId() < 0 || b.expectedId() == RawIdentity.rawId(b),
                        "presence.id");
            }

            @Override
            public boolean boxOk() {
                return safe(() -> RawIdentity.boxOk(b), "presence.box");
            }

            @Override
            public boolean dimensionOk() {
                return safe(() -> b.homeDimension() == null
                        || (server(b) != null && server(b).dimension().equals(b.homeDimension())),
                        "presence.dimension");
            }

            @Override
            public boolean notRemoved() {
                return safe(() -> !b.isRemoved() && RawEntity.removal(b) == null, "presence.removed");
            }
        };
    }

    /** 命令面 {@code getAll()} 里有没有同一个实例；只遍历，不递增 CommandSurface 的 miss 计数。 */
    private static boolean commandHas(ServerLevel level, AnnihilationBeast b) {
        if (level == null || b == null) {
            return false;
        }
        LevelEntityGetter<Entity> getter = level.getEntities();
        if (getter == null) {
            return false;
        }
        for (Entity x : getter.getAll()) {
            if (x == b) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 日志

    private static void report(AnnihilationBeast b, int mask, long now) {
        String detail = PresenceInvariant.line(mask)
                + "｜id=" + id(b)
                + "｜维=" + dim(b)
                + "｜血=" + health(b)
                + "｜删=" + removal(b);
        lastLine = detail;

        Integer prevObj = LAST_MASK.get(b);
        boolean changed = prevObj == null || prevObj.intValue() != mask;
        LAST_MASK.put(b, mask);

        if (mask == PresenceInvariant.FULL) {
            if (changed && prevObj != null) {
                LAST_LOG_MS.put(b, now);
                TerminalBaneMod.LOGGER.info("[修732 在场不变量] 已回全在场｜{}", detail);
            }
            return;
        }

        Long lastObj = LAST_LOG_MS.get(b);
        long last = lastObj == null ? 0L : lastObj.longValue();
        if (changed || now - last >= MISS_REPEAT_MS) {
            LAST_LOG_MS.put(b, now);
            TerminalBaneMod.LOGGER.warn("[修732 在场不变量] 缺在场｜{}", detail);
        }
    }

    private static int id(AnnihilationBeast b) {
        try {
            return b == null ? -1 : b.getId();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String dim(AnnihilationBeast b) {
        try {
            return b == null || b.level() == null ? "?" : String.valueOf(b.level().dimension().location());
        } catch (Throwable t) {
            return "?";
        }
    }

    private static float health(AnnihilationBeast b) {
        try {
            return b == null ? -1.0F : b.getHealth();
        } catch (Throwable t) {
            return -1.0F;
        }
    }

    private static Object removal(AnnihilationBeast b) {
        try {
            return b == null ? null : RawEntity.removal(b);
        } catch (Throwable t) {
            return "?";
        }
    }
}
