package com.terminalbane.core;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【CR88d · K7】【tbred-20261123 · B2】**Capability 审计**：只读记录谁在往实体/物品上挂 capability，
 * 并判「这是不是挂在我方保护对象上、provider 是不是能影响血量/伤害/移除的形态」。
 *
 * <p>为什么需要补：对手可以把“免伤/免死/自定义血量”挂在 Forge capability 上，绕开我们基于字段/方法/事件的
 * 清扫。旧实现只记账（`[CR88d Capability] 类 挂载 名（provider=…）`）；红队 R2
 * （`20-attack/R2-capability/result.txt`）实测：往我方 `AnnihilationBeast` 挂 `terminalbane:bypass_ward`
 * 与往 `Zombie` 挂 `evil:no_death` **待遇完全一样**，`SuspectsFile/建议` 引用数 0；
 * 而且同 key 30 秒节流会把**重复挂载吞掉** ⇒ 反复挂同一 capability 在日志上只出现一次。
 *
 * <p>本类现在做三段（判定在 {@link CapabilityEvidence}，纯逻辑可测）：
 * <ol>
 *   <li>旧记账**原样保留**（同一文案、同一 {@code capability} 台账标签、同一 30 秒节流）——
 *       红队 R2 的前后对照依赖这条“只出一条”；</li>
 *   <li>**每 key 累计计数**（不受节流影响，{@link #countOf}）+ 挂载总数，进自证行；</li>
 *   <li>分级 {@link CapabilityEvidence.Grade}：{@code OBSERVE} 只台账 / {@code SUSPECT} 进嫌疑板 /
 *       {@code ADVISE} 再写「建议点名」（**只建议不拒**，不取消、不解挂）。</li>
 * </ol>
 *
 * <p>纪律：`audit(AttachCapabilitiesEvent<?>, Object)` 的**方法名与签名不许改**（红队用反射直调取证），
 * 新逻辑只加在方法体内与新增方法里；安全模式/研究档不做建议（只留计数）。
 * 开关：{@code capabilityAudit}（总闸，默认开）、{@code capabilityAuditScore}（分级，默认开）。
 */
public final class CapabilityAudit {

    /** 旧口径：实际写出的条数（受 30 秒节流）。 */
    private static final AtomicLong TOTAL = new AtomicLong();
    /** 每 key 累计挂载次数（**不受节流**：治 R2 的“反复挂只出现一次”）。 */
    private static final Map<String, AtomicLong> COUNTS = new ConcurrentHashMap<String, AtomicLong>();
    /** 全部挂载事件数（含被节流吞掉的）。 */
    private static final AtomicLong ATTACHES = new AtomicLong();
    /** 判为 SUSPECT/ADVISE 的次数（**不受节流**）。 */
    private static final AtomicLong SUSPECT_HITS = new AtomicLong();
    /** 判为 ADVISE（建议点名）的次数（不受节流）。 */
    private static final AtomicLong ADVISE_HITS = new AtomicLong();
    private static final Map<String, Long> LAST = new ConcurrentHashMap<String, Long>();

    private CapabilityAudit() {
    }

    @SubscribeEvent
    public static void onAttachEntity(AttachCapabilitiesEvent<Entity> event) {
        audit(event, event == null ? null : event.getObject());
    }

    @SubscribeEvent
    public static void onAttachItem(AttachCapabilitiesEvent<ItemStack> event) {
        audit(event, event == null ? null : event.getObject());
    }

    @SubscribeEvent
    public static void onAttachChunk(AttachCapabilitiesEvent<LevelChunk> event) {
        audit(event, event == null ? null : event.getObject());
    }

    @SubscribeEvent
    public static void onAttachBlockEntity(AttachCapabilitiesEvent<BlockEntity> event) {
        audit(event, event == null ? null : event.getObject());
    }

    private static void audit(AttachCapabilitiesEvent<?> event, Object target) {
        try {
            if (!BaneConfig.capabilityAudit || event == null || target == null) {
                return;
            }
            Map<ResourceLocation, ?> caps = event.getCapabilities();
            if (caps == null || caps.isEmpty()) {
                return;
            }
            String owner = target.getClass().getName();
            boolean prot = protectedTarget(target);
            for (Map.Entry<ResourceLocation, ?> en : caps.entrySet()) {
                if (en == null || en.getKey() == null) {
                    continue;
                }
                String key = owner + "|" + en.getKey();
                // ── 累计计数（不受节流；R2 的“反复挂同一 capability”必须能数出来）
                ATTACHES.incrementAndGet();
                bump(key);
                // ── 分级（也不受节流：疑/建议计数要真实）
                Object providerObj = en.getValue();
                String provider = providerObj == null ? "null" : providerObj.getClass().getName();
                CapabilityEvidence.Decision dec = BaneConfig.capabilityAuditScore
                        ? CapabilityEvidence.decide(owner, en.getKey(), provider,
                        provider.startsWith("com.terminalbane."), prot, implementsOurs(providerObj))
                        : null;
                if (dec != null && dec.suspicious()) {
                    SUSPECT_HITS.incrementAndGet();
                    if (dec.grade == CapabilityEvidence.Grade.ADVISE) {
                        ADVISE_HITS.incrementAndGet();
                    }
                }
                // ── 旧记账面：30 秒节流只管输出（文案/标签一字不改，R2 前后对照依赖它）
                long now = TrustedClock.monoMillis();
                Long last = LAST.get(key);
                if (last != null && now - last.longValue() < 30_000L) {
                    continue;
                }
                LAST.put(key, Long.valueOf(now));
                TOTAL.incrementAndGet();
                String msg = "[CR88d Capability] " + owner + " 挂载 " + en.getKey() + "（provider=" + provider + "）";
                GuardEvents.reportThrottled("cap:" + key, msg);
                ActionLedger.record("capability", msg);
                // ── 分级落点（只建议不拒；安全模式/研究档不写建议，避免自伤式误伤）
                if (dec != null && dec.suspicious() && !DefenseSeal.safeMode() && !DefenseSeal.labMode()) {
                    CapabilityEvidence.report(dec, SuspectsFile.rootOf(provider), SINK);
                }
            }
        } catch (Throwable t) {
            SilentWatch.note("CapabilityAudit.audit", t);
        }
    }

    /** 每 key 累计 +1（键上限 512，超了清表重来，避免无界增长）。 */
    private static void bump(String key) {
        AtomicLong c = COUNTS.get(key);
        if (c == null) {
            if (COUNTS.size() > 512) {
                COUNTS.clear();
            }
            COUNTS.putIfAbsent(key, new AtomicLong());
            c = COUNTS.get(key);
        }
        if (c != null) {
            c.incrementAndGet();
        }
    }

    /** 某个 key 的累计挂载次数（诊断/测试用）。 */
    public static long countOf(String key) {
        AtomicLong c = key == null ? null : COUNTS.get(key);
        return c == null ? 0L : c.get();
    }

    /**
     * 目标是否**我方保护对象**（复用现成判据，不新造）：
     * 玩家 → {@code BaneGuard.protectedNow} / {@code HolderWard.wardedNow} / {@code DeathItemGuard.protectedPlayer}；
     * 实体 → {@code FakeHolderSpawner.isOurs} / {@code HolderWard.*} / 我方命名空间类；
     * 物品 → 我方剑。
     */
    public static boolean protectedTarget(Object target) {
        try {
            if (target == null) {
                return false;
            }
            if (target instanceof net.minecraft.world.entity.player.Player p) {
                return BaneGuard.protectedNow(p) || HolderWard.wardedNow(p) || DeathItemGuard.protectedPlayer(p);
            }
            if (target instanceof Entity e) {
                return FakeHolderSpawner.isOurs(e) || HolderWard.wardedNow(e)
                        || HolderWard.structuralActive(e) || HolderWard.puppetLock(e) || HolderWard.companion(e)
                        || e.getClass().getName().startsWith("com.terminalbane.");
            }
            if (target instanceof ItemStack st) {
                return !st.isEmpty() && st.is(com.terminalbane.TerminalBaneMod.BANE_SWORD.get());
            }
            return target.getClass().getName().startsWith("com.terminalbane.");
        } catch (Throwable t) {
            SilentWatch.note("CapabilityAudit.protectedTarget", t);
            return false;
        }
    }

    /** provider 是否实现我方接口（递归看接口名；拿不到类就 false）。 */
    public static boolean implementsOurs(Object provider) {
        try {
            if (provider == null) {
                return false;
            }
            Class<?> c = provider.getClass();
            for (int depth = 0; c != null && depth < 8; depth++) {
                Class<?>[] ifs = c.getInterfaces();
                if (ifs != null) {
                    for (Class<?> itf : ifs) {
                        if (itf != null && itf.getName().startsWith("com.terminalbane.")) {
                            return true;
                        }
                    }
                }
                c = c.getSuperclass();
            }
            return false;
        } catch (Throwable t) {
            SilentWatch.note("CapabilityAudit.implementsOurs", t);
            return false;
        }
    }

    /** 真实落点：台账 / 嫌疑板 / 事件环 / 聊天（只建议，不拒）。 */
    private static final CapabilityEvidence.Sink SINK = new CapabilityEvidence.Sink() {
        @Override
        public void ledger(String tag, String detail) {
            try {
                ActionLedger.record(tag, detail);
            } catch (Throwable t) {
                SilentWatch.note("CapabilityAudit.sinkLedger", t);
            }
        }

        @Override
        public void suspect(String source, String detail, String root) {
            try {
                SuspectsFile.note(source, detail, root);
            } catch (Throwable t) {
                SilentWatch.note("CapabilityAudit.sinkSuspect", t);
            }
        }

        @Override
        public void event(String key, String msg) {
            try {
                GuardEvents.reportThrottled(key, msg);
            } catch (Throwable t) {
                SilentWatch.note("CapabilityAudit.sinkEvent", t);
            }
        }

        @Override
        public void chat(String msg) {
            try {
                GuardEvents.reportThrottled("capAdvice", msg);
            } catch (Throwable t) {
                SilentWatch.note("CapabilityAudit.sinkChat", t);
            }
        }
    };

    /** 自证行片段：记N（写出条数）/种M（key 数）/疑K（SUSPECT+ADVISE）/挂J（含被节流）。 */
    public static String line() {
        return "Capability=记" + TOTAL.get() + "/种" + LAST.size()
                + "/疑" + SUSPECT_HITS.get() + "/挂" + ATTACHES.get();
    }

    /** 建议点名次数（诊断用）。 */
    public static long adviceCount() {
        return ADVISE_HITS.get();
    }

    /** 清空统计（测试隔离用）。 */
    public static void reset() {
        TOTAL.set(0L);
        COUNTS.clear();
        ATTACHES.set(0L);
        SUSPECT_HITS.set(0L);
        ADVISE_HITS.set(0L);
        LAST.clear();
    }
}
