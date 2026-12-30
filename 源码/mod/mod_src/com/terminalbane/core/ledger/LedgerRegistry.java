package com.terminalbane.core.ledger;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * 【修914】**适配器注册表**：处决/改血链路的唯一入口。
 *
 * <p>纪律：
 * <ul>
 *   <li>按 {@link LedgerAdapter#priority()} 顺序试，第一个 `applies` 且动作成功的即返回；</li>
 *   <li>按实体类缓存"命中适配器"，热路径只有一次 map 查找；</li>
 *   <li>失败**闭合**：适配器抛异常 ⇒ 该实体类本局标记 FAILED，不再重试（避免每刀拖慢 tick）；</li>
 *   <li>日志统一前缀 `[修914 适配]`，不含任何模组名。</li>
 * </ul>
 */
public final class LedgerRegistry {

    private static final List<LedgerAdapter> ADAPTERS = new ArrayList<LedgerAdapter>();
    private static final Map<Class<?>, LedgerAdapter> HIT =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, LedgerAdapter>();
    // 【修947】失败闭合改成**按适配器**记：旧实现只要任一适配器抛异常，
    //   整个类就被判死（guard() 对**所有**适配器返回 true）⇒ 一个坏适配器能废掉整条链。
    private static final Map<Class<?>, java.util.Set<String>> FAILED =
            new java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.Set<String>>();
    private static final java.util.concurrent.atomic.AtomicLong KILLS =
            new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong WRITES =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String last = "-";

    static {
        ADAPTERS.add(new GuardSetAdapter());
        // 【20261227 · 通用做法】静态登记生命态适配器（生命态只由模块静态管理器按 UUID 持有的结构）
        ADAPTERS.add(new RegistryLifeAdapter());
        ADAPTERS.add(new KernelClampAdapter());
        ADAPTERS.add(new com.terminalbane.core.ledger.IdFormSetterAdapter());
        ADAPTERS.add(new com.terminalbane.core.ledger.IdTableAdapter());
        ADAPTERS.add(new com.terminalbane.core.ledger.CapabilityAdapter());
        ADAPTERS.add(new FieldMirrorAdapter());
        java.util.Collections.sort(ADAPTERS, (a, b) -> Integer.compare(a.priority(), b.priority()));
    }

    private LedgerRegistry() {
    }

    public static List<LedgerAdapter> adapters() {
        return java.util.Collections.unmodifiableList(ADAPTERS);
    }

    /**
     * 【修936】**适配判定日志**（每类 30 秒一次，排障刚需）。
     *
     * <p>以前只有"命中"才留证，看不到"为什么没命中"：是 {@link #mayTouch} 拦了、
     * 还是每个适配器 {@code applies} 都 false。现在把三者一次打出来。
     */
    public static void judge(Entity target) {
        try {
            if (target == null) {
                return;
            }
            Class<?> c = target.getClass();
            StringBuilder sb = new StringBuilder();
            sb.append("mayTouch=").append(mayTouch(target));
            LedgerAdapter hit = HIT.get(c);
            sb.append("｜命中缓存=").append(hit == null ? "无" : hit.name());
            for (LedgerAdapter a : ADAPTERS) {
                boolean ap;
                try {
                    ap = a.applies(target);
                } catch (Throwable t) {
                    ap = false;
                }
                sb.append("｜").append(a.name()).append('=').append(ap ? "Y" : "n");
            }
            sb.append("｜jar=").append(shortName(ModuleIndex.jarOf(c)));
            com.terminalbane.core.GuardEvents.reportThrottled("adapterJudge:" + c.getName(),
                    "[修936 适配判定] " + c.getSimpleName() + "｜" + sb);
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("LedgerRegistry.judge", t);
        }
    }

    private static String shortName(String path) {
        try {
            if (path == null) {
                return "?";
            }
            int i = path.lastIndexOf('/');
            return i < 0 ? path : path.substring(i + 1);
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 处决：依次试适配器，任一成功即算处理（成功后仍会尝试断守卫）。 */
    public static boolean kill(Entity target, Player actor) {
        try {
            if (target == null) {
                return false;
            }
            judge(target);   // 【修936】判定留证（每类 30 秒一次，节流由日志层做）
            if (!mayTouch(target)) {
                return false;
            }
            boolean any = false;
            for (LedgerAdapter a : candidates(target)) {
                if (guard(target, a)) {
                    continue;
                }
                try {
                    if (!a.applies(target)) {
                        continue;
                    }
                    boolean ok = a.kill(target, actor);
                    if (ok) {
                        // 【修959】适配器“报成功”不算数：必须真的移除/判死，否则继续下一个适配器。
                        boolean gone = target.isRemoved() && !com.terminalbane.core.BaneCore.stillInLevel(target);
                        boolean dead = target instanceof net.minecraft.world.entity.LivingEntity le
                                && (le.isDeadOrDying() || com.terminalbane.core.TrueHealth.health(le) <= 0.0F);
                        if (!gone && !dead) {
                            markFailed(target, a, new IllegalStateException("kill-no-effect"));
                            continue;
                        }
                        any = true;
                        remember(target, a);   // 【修947】只有真的成功才缓存
                        // 【修922】动过这个外部目标 ⇒ 顺手把它的类推荐进 agent「全返回」名单
                        try {
                            com.terminalbane.core.AllReturnAutoTargets.consider(target);
                        } catch (Throwable ignored) {
                            /* 允许 */
                        }
                        KILLS.incrementAndGet();
                        last = a.name() + "@" + target.getClass().getSimpleName();
                    }
                } catch (Throwable t) {
                    markFailed(target, a, t);
                }
            }
            // 【修968】★全适配器失败 ⇒ 记"难杀"★
            //   本局实证：某实体模组外部实体 的 judge 是 guard-set=Y｜mirror-truth=n｜id-form-setter=n，
            //   四个适配器一个都没命中 ⇒ kill 返回 false ⇒ 下一刀还是同一条无效路径（每次都把四家适配器全试一遍）。
            //   这里只做一件事：把它记进 AttackRetry 的难杀表，让**下一刀直接先总攻**（不改任何判据、不硬封）。
            if (!any) {
                try {
                    if (target instanceof net.minecraft.world.entity.LivingEntity
                            && !candidates(target).isEmpty()) {
                        com.terminalbane.core.AttackRetry.noteHardTarget(
                                target.getClass().getName() + "｜" + target.getName().getString(),
                                "适配器全失败(修968)");
                    }
                } catch (Throwable ignored) {
                    /* 允许：记账失败不影响返回 */
                }
            }
            return any;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("LedgerRegistry.kill", t);
            return false;
        }
    }

    /** 改血：按优先级找第一个能写成功的适配器。 */
    public static boolean writeOnly(Entity target, float value, Player actor) {
        try {
            if (target == null) {
                return false;
            }
            judge(target);   // 【修938】改血路径也要留判定（原来只有 kill 打，导致"改血没反应"查不到原因）
            if (!mayTouch(target)) {
                return false;
            }
            for (LedgerAdapter a : candidates(target)) {
                if (guard(target, a)) {
                    continue;
                }
                try {
                    if (!a.applies(target)) {
                        continue;
                    }
                    if (a.writeHealth(target, value, actor)) {
                        WRITES.incrementAndGet();
                        remember(target, a);   // 【修947】成功才缓存
                        last = a.name() + "@" + target.getClass().getSimpleName() + "=" + value;
                        return true;
                    }
                } catch (Throwable t) {
                    com.terminalbane.core.SilentWatch.note("LedgerRegistry.write/" + a.name(), t);
                }
            }
            return false;
        } catch (Throwable t) {
            com.terminalbane.core.SilentWatch.note("LedgerRegistry.writeOnly", t);
            return false;
        }
    }

    /** 登记一个自定义适配器（以后加新形状不用改这里的老代码）。 */
    public static void register(LedgerAdapter a) {
        if (a == null) {
            return;
        }
        ADAPTERS.add(a);
        java.util.Collections.sort(ADAPTERS, (x, y) -> Integer.compare(x.priority(), y.priority()));
        HIT.clear();
        FAILED.clear();
    }

    /**
     * 【修917】适配器的"可碰"判据（所有适配器入口统一调用）：
     * <ul>
     *   <li>真玩家 / 我方实体（含假人靶子）⇒ **永不**；</li>
     *   <li>目标是 Player 类且没开 {@code attackFakePlayers} ⇒ 不碰；</li>
     *   <li>目标 jar 就是我方 jar ⇒ 不碰（防"自适配"把自己摘掉）。</li>
     * </ul>
     */
    public static boolean mayTouch(Entity target) {
        try {
            if (target == null) {
                return false;
            }
            if (target instanceof net.minecraft.world.entity.player.Player) {
                if (com.terminalbane.core.BaneCore.isRealPlayer(target)
                        || !com.terminalbane.core.DefenseSeal.attackFakePlayers()
                        || com.terminalbane.core.FakeHolderSpawner.isOurs(target)) {
                    return false;
                }
            }
            if (com.terminalbane.core.EntityRole.isOurs(target)) {
                return false;
            }
            // 【修935】自家 jar 不碰 —— 必须按 **jar 文件**比较：旧实现按"目录"比较，
            //   而 mods/ 下所有模组共用同一个目录 ⇒ 永远判"是我自己"⇒ 适配器对**任何目标**都不出手。
            String jar = ModuleIndex.jarOf(target.getClass());
            if (jar != null) {
                String own = ModuleIndex.jarOf(com.terminalbane.TerminalBaneMod.class);
                if (own != null && jar.equals(own)) {
                    return false;
                }
                // 【修947】★原版 MC jar 也不碰★：路径修好后 ModuleIndex 会真的索引原版 jar
                //   （≤1500 类），而 GuardSetAdapter 只要 jar 里有静态 Map/Set 就 applies=true
                //   ⇒ 每只原版怪都会被"断守卫"，还会往原版静态集合写 id/从 Map 删键。
                //   账本层只为外部模组目标存在；原版怪走主链的普通处决即可。
                String game = ModuleIndex.jarOf(net.minecraft.world.entity.Entity.class);
                if (game != null && game.equals(jar)) {
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修947】★缓存是"优先"，不是"唯一"★
     *
     * <p>旧实现一旦 `HIT` 有值就只返回那一个适配器；而 `HIT` 是在 `applies` 命中时写的，
     * 不是动作成功时写的。`GuardSetAdapter`（priority 10）只要目标 jar 里有任意静态集合就
     * `applies=true`，于是第一刀就把整类钉成 guard-set；它 `writeHealth` 恒 false ⇒
     * 从第二刀起改血永久失效。现在缓存排最前，失败后继续试其余适配器。
     */
    private static List<LedgerAdapter> candidates(Entity target) {
        LedgerAdapter cached = HIT.get(target.getClass());
        // 【修974】★画像驱动排序★
        //   原来固定顺序 guard-set → mirror-truth → id-table → field-mirror 全试一遍，全 miss 才回落；
        //   每次 kill 都要跑 2~3 次反射扫描。而 DamagePlan 已经算过"这个目标的读血/判死是谁覆写的"：
        //     · 判死覆写 ⇒ 先试 guard-set（摘守卫集合）/ mirror-truth（真值注销）
        //     · 读血覆写 ⇒ 先试 id-table（静态 id 血表）/ field-mirror（字段镜像）
        //   命中就停，顺序由画像决定，不再靠运气。
        String first = null;
        String second = null;
        try {
            com.terminalbane.core.DamagePlan.Plan p = com.terminalbane.core.DamagePlan.of(target);
            if (p != null) {
                if (p.overridesDeath) {
                    first = "guard-set";
                    second = "registry-life";
                } else if (p.overridesHealth) {
                    first = "id-table";
                    second = "field-mirror";
                }
            }
        } catch (Throwable ignored) {
            /* 允许：画像不可用就退回固定顺序 */
        }
        if (cached == null && first == null) {
            return ADAPTERS;
        }
        List<LedgerAdapter> order = new ArrayList<LedgerAdapter>(ADAPTERS.size());
        if (cached != null) {
            order.add(cached);
        }
        for (int pass = 0; pass < 2; pass++) {
            String want = pass == 0 ? first : second;
            if (want == null) {
                continue;
            }
            for (LedgerAdapter a : ADAPTERS) {
                if (a == cached || order.contains(a)) {
                    continue;
                }
                if (want.equals(a.name())) {
                    order.add(a);
                    break;
                }
            }
        }
        for (LedgerAdapter a : ADAPTERS) {
            if (!order.contains(a)) {
                order.add(a);
            }
        }
        return order;
    }

    private static boolean guard(Entity target, LedgerAdapter a) {
        java.util.Set<String> failed = FAILED.get(target.getClass());
        if (failed != null && failed.contains(a.name())) {
            return true;
        }
        return false;
    }

    /** 【修947】动作成功后才记缓存（让下一刀先试真正能用的适配器）。 */
    private static void remember(Entity target, LedgerAdapter a) {
        if (target != null && a != null) {
            HIT.put(target.getClass(), a);
        }
    }

    private static void markFailed(Entity target, LedgerAdapter a, Throwable t) {
        try {
            FAILED.computeIfAbsent(target.getClass(),
                    k -> java.util.concurrent.ConcurrentHashMap.newKeySet()).add(a.name());
        } catch (Throwable ignored) {
            /* 允许 */
        }
        com.terminalbane.core.SilentWatch.note("LedgerRegistry.kill/" + a.name(), t);
    }

    private static int failedCount() {
        int n = 0;
        for (java.util.Set<String> v : FAILED.values()) {
            n += v.size();
        }
        return n;
    }

    public static String line() {
        return "通用适配=杀" + KILLS.get() + "/改血" + WRITES.get()
                + "/命中类" + HIT.size() + "/失败闭合" + failedCount()
                + "（末次 " + last + "）｜" + ModuleIndex.line()
                + "｜" + KernelClampAdapter.line() + "｜" + FieldMirrorAdapter.line();
    }
}
