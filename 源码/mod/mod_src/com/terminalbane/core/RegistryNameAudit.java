package com.terminalbane.core;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BR · 2026-10-12】**只读诊断：把"名字为 null 的物品"点名**。
 *
 * <p><b>要治的病</b>：实机崩溃
 * <pre>
 * NullPointerException: "Component.m_5651_()" because "$$2" is null
 *   at Component.getString(Component.java:51)
 *   at Minecraft.lambda$createSearchTrees$8   ← 退世界/回主菜单时重建物品搜索树
 * </pre>
 * 现在日志只告诉我们"崩在搜索树"✗，**不告诉我们是哪个物品** ✗。
 *
 * <p><b>做法（零干预、纯读）</b>：在"服务端停止 / 客户端退出世界"时遍历物品注册表，对每个物品做三件事：
 * ① {@code new ItemStack(item).getHoverName()} 是否为 null；② 对名字调 {@code getString()} 是否抛异常
 * （这正是崩溃点 ✓）；③ {@code item.getDescriptionId()} 是否为空。命中即**点名**：
 * 物品 id + 类名 + **来源 jar**（getCodeSource ⇒ 哪个 mod 一目了然 ✓）。
 *
 * <p>纪律：只在退出时跑一次、异常全部吞掉、输出**最多 20 条** + 一条汇总（不刷屏 ✗）。
 */
public final class RegistryNameAudit {

    private static final int MAX_DETAIL = 20;
    private static final long MAX_MS = 3000L;
    public static final AtomicLong SUSPECTS = new AtomicLong();
    public static final AtomicLong RUNS = new AtomicLong();

    private RegistryNameAudit() {
    }

    public static void audit(String phase) {
        long t0 = System.currentTimeMillis();
        int total = 0;
        int bad = 0;
        try {
            RUNS.incrementAndGet();
            for (Item item : BuiltInRegistries.ITEM) {
                if (TrustedClock.monoMillis() - t0 > MAX_MS) {
                    break;
                }
                total++;
                String why = probe(item);
                if (why == null) {
                    continue;
                }
                bad++;
                SUSPECTS.incrementAndGet();
                if (bad <= MAX_DETAIL) {
                    String id = key(item);
                    ActionLedger.record("registryAudit", id + "｜" + why + "｜来源=" + source(item));
                    GuardEvents.reportThrottled("regAudit:" + id,
                            "[修626-BR 注册表点名] 可疑物品：" + id + "（类=" + item.getClass().getName()
                                    + "，来源=" + source(item) + "）｜" + why);
                }
            }
            ActionLedger.record("registryAudit",
                    phase + "：扫 " + total + " 个物品，可疑 " + bad + " 个（用时 " + (System.currentTimeMillis() - t0) + "ms）");
            if (bad > 0) {
                GuardEvents.reportThrottled("regAuditSum:" + phase,
                        "[修626-BR 注册表点名] " + phase + "：物品注册表 " + total + " 项，其中 **" + bad
                                + " 项名字可疑**（详见台账 registryAudit；这类物品会让「退世界」崩在搜索树构建）");
            }
        } catch (Throwable t) {
            try {
                ActionLedger.record("registryAudit", phase + "：扫描异常 " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /** @return null = 正常；否则是问题描述 */
    private static String probe(Item item) {
        try {
            Component name = null;
            try {
                name = new ItemStack(item).getHoverName();
            } catch (Throwable t) {
                return "取名字就抛异常：" + t.getClass().getSimpleName();
            }
            if (name == null) {
                return "getHoverName() 返回 null";
            }
            try {
                String s = name.getString();
                if (s == null) {
                    return "名字的 getString() 返回 null";
                }
            } catch (NullPointerException npe) {
                return "名字组件内部为 null（getString() NPE ⇒ 就是搜索树崩溃那条路）";
            } catch (Throwable t) {
                return "名字的 getString() 抛异常：" + t.getClass().getSimpleName();
            }
            try {
                String did = item.getDescriptionId();
                if (did == null || did.trim().length() == 0) {
                    return "getDescriptionId() 为空";
                }
            } catch (Throwable t) {
                return "getDescriptionId() 抛异常：" + t.getClass().getSimpleName();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String key(Item item) {
        try {
            ResourceLocation rl = BuiltInRegistries.ITEM.getKey(item);
            return rl == null ? "（未注册：" + item.getClass().getName() + "）" : rl.toString();
        } catch (Throwable t) {
            return "（取 id 失败）";
        }
    }

    /** 来源 jar / 包位置 —— 用来一眼看出是哪个 mod 的物品。 */
    private static String source(Item item) {
        try {
            java.security.CodeSource cs = item.getClass().getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                String p = cs.getLocation().getPath();
                int slash = p.lastIndexOf('/');
                return slash >= 0 ? p.substring(slash + 1) : p;
            }
        } catch (Throwable ignored) {
        }
        return "（未知来源）";
    }

    /** 一行摘要（体检/统计页可用）。 */
    public static String line() {
        return "注册表点名=跑" + RUNS.get() + "次/可疑" + SUSPECTS.get() + "项";
    }
}
