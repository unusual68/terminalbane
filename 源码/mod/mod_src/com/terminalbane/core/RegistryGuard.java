package com.terminalbane.core;

import com.terminalbane.TerminalBaneMod;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.RegistryObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修351-W18 · 注册表校验】（红队第六轮 W18）
 *
 * <p>推演结论：比「用命令打我」更底层的一招是 —— **让我的东西不存在**：把 {@code terminalbane}
 * 命名空间的自有注册项（剑等物品、自有实体类型）从物品/实体类型注册表移除 / 改名 / 顶替
 * （或让 {@code BANE_SWORD.get()} 返回别的实例）⇒ 存档里的剑/实体加载时找不到对应注册项
 * ⇒ 变成空气，**带剑金身等静默失效**（玩家只看到"剑没了"，看不出原因）。
 *
 * <p>刀法（客观判据，不点名任何 mod）：每 10 秒校验三件事 ——
 * ① {@code BuiltInRegistries.ITEM.getKey(BANE_SWORD.get())} 仍是 {@code terminalbane:bane_sword}；
 * ② 注册表仍**含**该键；③ 按该键反查拿到的**仍是同一个物品实例**（防"顶替"）；
 * ④ 其余自有物品与全部自有实体类型逐项做同样的注册名/存在/实例校验；
 * ⑤ 只读核对 {@link RegistrySelfHeal} 捕获的三层映射是否完整。
 * 任一不成立 ⇒ 告警 {@code [修351-W18 注册表校验]}（并进自检行）。
 *
 * <p>【20261227】把"发现"升级为"自愈 + 查询回退"：具体快照/回写/回退由
 * {@link RegistrySelfHeal} 负责，覆盖全部 {@code terminalbane} 命名空间的自有物品/实体类型
 * （MappedRegistry / Forge 包装层 / ForgeRegistry 三层），不碰其他命名空间条目、不改注册表
 * 冻结状态；分别受 {@link BaneConfig#registrySelfHeal} 与 {@link BaneConfig#registryQueryFallback}
 * 控制。自愈失败仍由本类告警（异常一律 BAD++ 并限流上报）。
 */
public final class RegistryGuard {

    private static final String NS = "terminalbane";
    private static final String PATH = "bane_sword";

    private static final AtomicLong BAD = new AtomicLong();
    private static volatile long lastCheckMs = 0L;
    private static volatile String lastNote = "";
    private static volatile boolean lastOk = true;

    private RegistryGuard() {
    }

    /** 每 10 秒一次（由 GuardPulse.audit 驱动）。 */
    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - lastCheckMs < 10000L) {
                return;
            }
            lastCheckMs = now;
            List<String> notes = new ArrayList<>();

            // 【20261227】只读捕获（自愈/回退任一开启时需要；verifyAndRepair 在自愈关闭时直接返回，故这里补一次）。
            try {
                if (BaneConfig.registrySelfHeal || BaneConfig.registryQueryFallback) {
                    RegistrySelfHeal.ensureCaptured();
                }
            } catch (Throwable t) {
                SilentWatch.note("RegistryGuard.capture", t);
                notes.add("自愈快照捕获异常");
            }

            // 先做自有注册项的内存自愈（对象、字段引用、条目、holder 表）。
            // 返回 -1 表示发现异常但回写失败；返回 1 表示已恢复；0 表示完整、开关关闭或尚未到注册阶段。
            try {
                int heal = RegistrySelfHeal.verifyAndRepair();
                if (heal < 0) {
                    notes.add("自有注册项被改动且内存回写失败");
                }
            } catch (Throwable t) {
                SilentWatch.note("RegistryGuard.heal", t);
                notes.add("自有注册项自愈异常");
            }

            // 只读完整性查询：覆盖快照中全部自有物品/实体类型的三层映射（不回写）。
            try {
                List<String> issues = RegistrySelfHeal.integrityIssues();
                if (issues != null && !issues.isEmpty()) {
                    String first = issues.get(0);
                    notes.add("自有注册项映射不完整(" + issues.size() + ")：" + first);
                }
            } catch (Throwable t) {
                SilentWatch.note("RegistryGuard.integrity", t);
                notes.add("自有注册项完整性校验异常");
            }

            // 原有剑校验（保持原有告警文案与路径）。
            try {
                net.minecraft.world.item.Item sword = TerminalBaneMod.BANE_SWORD.get();
                net.minecraft.resources.ResourceLocation rl =
                        net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(sword);
                String s = rl == null ? "null" : rl.toString();
                if (rl == null || !(NS + ":" + PATH).equals(s)) {
                    notes.add("剑注册名=" + s);
                } else {
                    net.minecraft.resources.ResourceLocation want =
                            new net.minecraft.resources.ResourceLocation(NS, PATH);
                    if (!net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(want)) {
                        notes.add("注册表缺少 " + NS + ":" + PATH);
                    } else if (net.minecraft.core.registries.BuiltInRegistries.ITEM.get(want) != sword) {
                        notes.add("注册表里 " + NS + ":" + PATH + " 已被顶替（不是我方物品实例）");
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("RegistryGuard.read", t);
                notes.add("剑注册项读取异常");
            }

            // 扩展：其余自有物品与全部自有实体类型逐项校验（注册名/存在/实例）。
            try {
                String own = checkOwnRegistrations();
                if (own != null) {
                    notes.add(own);
                }
            } catch (Throwable t) {
                SilentWatch.note("RegistryGuard.own", t);
                notes.add("自有注册项校验异常");
            }

            boolean ok = notes.isEmpty();
            if (!ok) {
                BAD.incrementAndGet();
                String note = String.join("；", notes);
                lastNote = note;
                GuardEvents.reportThrottled("regguard",
                        "[修351-W18 注册表校验] 我方自有注册项异常：" + note
                                + " ⇒ 剑/自有实体类型会变空气（带剑金身等静默失效）");
            }
            lastOk = ok;
        } catch (Throwable t) {
            SilentWatch.note("RegistryGuard.tick", t);
            BAD.incrementAndGet();
            lastOk = false;
            lastNote = "校验异常";
            try {
                GuardEvents.reportThrottled("regguard",
                        "[修351-W18 注册表校验] 注册表校验自身异常（累计 " + BAD.get() + " 次）");
            } catch (Throwable ignored) {
                SilentWatch.count("RegistryGuard.report");
            }
        }
    }

    /** 校验全部自有物品（剑由上方原有路径校验，跳过避免重复）与全部自有实体类型。 */
    private static String checkOwnRegistrations() {
        String entityProblem = checkRegistry("实体类型", BuiltInRegistries.ENTITY_TYPE,
                TerminalBaneMod.ENTITIES.getEntries(), null);
        if (entityProblem != null) {
            return entityProblem;
        }
        return checkRegistry("物品", BuiltInRegistries.ITEM,
                TerminalBaneMod.ITEMS.getEntries(), NS + ":" + PATH);
    }

    private static <T> String checkRegistry(String kind, Registry<T> registry,
                                            Collection<RegistryObject<T>> entries, String skipId) {
        if (registry == null) {
            return kind + "注册表不可用";
        }
        if (entries == null) {
            return kind + "自有注册列表不可用";
        }
        for (RegistryObject<T> ro : entries) {
            if (ro == null) {
                continue;
            }
            try {
                ResourceLocation id = ro.getId();
                if (id == null) {
                    SilentWatch.count("RegistryGuard.ownIdNull");
                    continue;
                }
                if (skipId != null && skipId.equals(id.toString())) {
                    continue;
                }
                T value = ro.get();
                String problem = checkOne(kind, registry, id, value);
                if (problem != null) {
                    return problem;
                }
            } catch (Throwable t) {
                SilentWatch.note("RegistryGuard.checkEntry", t);
                return kind + "自有注册项读取异常";
            }
        }
        return null;
    }

    private static <T> String checkOne(String kind, Registry<T> registry, ResourceLocation id, T value) {
        if (value == null) {
            return kind + " " + id + " 未注册（值为空）";
        }
        ResourceLocation actual = registry.getKey(value);
        if (actual == null || !id.equals(actual)) {
            return kind + " " + id + " 注册名=" + (actual == null ? "null" : actual.toString());
        }
        if (!registry.containsKey(id)) {
            return "注册表缺少 " + id;
        }
        if (registry.get(id) != value) {
            return "注册表里 " + id + " 已被顶替（不是我方" + kind + "实例）";
        }
        return null;
    }

    /** 上次校验是否正常。 */
    public static boolean ok() {
        return lastOk;
    }

    /** 异常累计次数。 */
    public static long badCount() {
        return BAD.get();
    }

    /** 一行摘要（自检行 / 页 11 用）：显示自愈次数与回退命中（有则显示）。 */
    public static String summary() {
        try {
            long n = BAD.get();
            long heal = RegistrySelfHeal.repairs();
            long hits = RegistrySelfHeal.fallbackHits();
            String extra = "";
            if (heal > 0L || hits > 0L) {
                StringBuilder sb = new StringBuilder("（");
                if (heal > 0L) {
                    sb.append("自愈").append(heal).append("次");
                }
                if (hits > 0L) {
                    if (heal > 0L) {
                        sb.append("，");
                    }
                    sb.append("回退命中").append(hits).append("次");
                }
                sb.append("）");
                extra = sb.toString();
            }
            if (n == 0L) {
                return "注册表=正常" + extra;
            }
            return "注册表异常=" + n + extra + "（最近：" + lastNote + "）";
        } catch (Throwable t) {
            SilentWatch.note("RegistryGuard.summary", t);
            return "注册表=?";
        }
    }
}
