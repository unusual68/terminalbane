package com.terminalbane.core;

import java.util.ArrayList;

/**
 * 【第32轮修242 a6】第三方渲染回调审计（补修235 c) 自认的缺口：纯渲染假模型不进实体系统）。
 * <p>攻击面（攻防清单 #13/a6/c1）：对手把假模型画在<b>渲染回调</b>里（RenderLevelStageEvent 等）——
 * 不走实体系统 ⇒ 登记闸/幽灵清除/类型连坐全部够不着。
 * <p>打法（修220 结构性思路）：枚举 {@code MinecraftForge.EVENT_BUS} 的监听表（javap 实锤：字段
 * {@code listeners}，ConcurrentHashMap&lt;Object, List&lt;IEventListener&gt;&gt;；eventbus 6.0.5 生产同版本），
 * 凡监听器类来自 /mods/ 或可写目录（{@link ClassOrigin}）且其监听方法的参数含 {@code Render} 事件
 * ⇒ 记账点名；{@code renderAuditKill=true} 时直接 unregister 一键禁用。
 * <p>诚实边界：①监听表字段反射可能被模块封装拒 ⇒ best-effort（失败只记一行）；
 * ②摘除只对"挂在这个总线实例上的监听"有效（对手自建总线/直连渲染管线另有清单）。
 */
public final class RenderAudit {
    private static long last;
    private static boolean warned;
    /** 【修281】SEEN 去重：同一监听类只报一次（防 60s 周期重复刷屏）。 */
    private static final java.util.Set<String> SEEN =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private RenderAudit() {
    }

    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - last < 60_000L) {
                return; // 60 秒一轮（注册基本静态，频率不用高）
            }
            last = now;
            if (!BaneConfig.renderAudit) {
                return;
            }
            Object bus = net.minecraftforge.common.MinecraftForge.EVENT_BUS;
            if (bus == null) {
                return;
            }
            Object map;
            try {
                java.lang.reflect.Field f = bus.getClass().getDeclaredField("listeners");
                f.setAccessible(true);
                map = f.get(bus);
            } catch (Throwable t) {
                if (!warned) {
                    warned = true;
                    GuardEvents.reportThrottled("rdaudit0",
                            "【修242 a6】枚举不到监听表（模块封装/字段变更）⇒ 渲染回调审计本轮空转");
                }
                return;
            }
            if (!(map instanceof java.util.Map<?, ?> m)) {
                return;
            }
            for (Object key : new ArrayList<>(m.keySet())) {
                try {
                    if (key == null) {
                        continue;
                    }
                    Class<?> kc = (key instanceof Class<?> c) ? c : key.getClass();
                    // 只看真第三方（来源铁证：/mods/ 或可写目录）；我方/原版/框架不动
                    if (kc.getName().startsWith("com.terminalbane")) {
                        continue; // 【修281】我方不判第三方（修242 a6 曾把我方 ClientEvents 每 60s 刷一条×40）
                    }
                    if (!ClassOrigin.fromMods(kc) && !ClassOrigin.fromWritable(kc)) {
                        continue;
                    }
                    if (!listensRender(kc)) {
                        continue;
                    }
                    if (!SEEN.add(kc.getName())) {
                        continue; // 【修281】同一类只报一次
                    }
                    GuardEvents.reportThrottled("rdaudit:" + kc.getName(),
                            "【修242 a6】第三方渲染回调：" + kc.getName()
                                    + "（来源=" + ClassOrigin.codeSource(kc) + "）—— 假模型可藏在这里");
                    if (BaneConfig.renderAuditKill) {
                        ((net.minecraftforge.eventbus.api.IEventBus) bus).unregister(key);
                        GuardEvents.reportThrottled("rdkill:" + kc.getName(),
                                "【修242 a6】已一键禁用第三方渲染回调：" + kc.getName());
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 该类的监听方法（@SubscribeEvent 形状：单参、参数是事件类）里有没有 Render 系事件。 */
    private static boolean listensRender(Class<?> kc) {
        try {
            for (java.lang.reflect.Method mth : kc.getDeclaredMethods()) {
                Class<?>[] ps = mth.getParameterTypes();
                if (ps.length == 1 && ps[0].getName().contains("Render")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}