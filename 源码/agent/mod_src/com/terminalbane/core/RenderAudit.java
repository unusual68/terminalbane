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
                    // 【20261225】优化模组/盟友（如 优化模组）：一个监听都不摘，
                    //   防止“渲染回调审计”误杀优化模组自己的客户端渲染回调。
                    if (AllyMods.isAlly(kc.getName())) {
                        continue;
                    }
                    if (!ClassOrigin.fromMods(kc) && !ClassOrigin.fromWritable(kc)) {
                        continue;
                    }
                    int[] kinds = listenerCounts(kc);
                    if (kinds[0] <= 0) {
                        continue;
                    }
                    if (!SEEN.add(kc.getName())) {
                        continue; // 【修281】同一类只报一次
                    }
                    GuardEvents.reportThrottled("rdaudit:" + kc.getName(),
                            "【修242 a6】第三方渲染回调：" + kc.getName()
                                    + "（来源=" + ClassOrigin.codeSource(kc) + "）—— 渲染监听 "
                                    + kinds[0] + " 个/非渲染 " + kinds[1] + " 个");
                    if (kinds[1] > 0) {
                        // 【20261224 · P0】★绝不整类摘除混合监听类★
                        //   实机 某内容模组.MyHelper 同时挂了 RenderLiving/RenderGui 与 onEntityJoinWorld/
                        //   onServerTick/fukkatsu 等非渲染监听；旧实现只要“有一个 Render 参数方法”就
                        //   unregister 整类 ⇒ 某内容模组 无法生成。这里只记录、不摘除；是否要按监听条目摘除
                        //   留给更细粒度的后续（EventBus 的 unregister 只有整类/整对象粒度）。
                        GuardEvents.reportThrottled("rdauditMixed:" + kc.getName(),
                                "【修242 a6】混合监听类（渲染 " + kinds[0] + " + 非渲染 " + kinds[1]
                                        + "）⇒ 跳过禁用，保留其非渲染功能：" + kc.getName());
                        continue;
                    }
                    if (BaneConfig.renderAuditKill) {
                        // 【20261225】只摘“正在交战”的命名空间的渲染回调；非交战第三方回调只审计。
                        //   实机：18:53:25 在 某实体模组 尚未刷出时就把 SSEvents$Client unregister ⇒
                        //   其 BossBar/LevelStage 渲染消失，用户看到“渲染没了/被攻击就消失”。
                        boolean inCombat = CombatNamespaces.inCombatClass(kc.getName());
                        if (inCombat) {
                            ((net.minecraftforge.eventbus.api.IEventBus) bus).unregister(key);
                            GuardEvents.reportThrottled("rdkill:" + kc.getName(),
                                    "【修242 a6】已一键禁用第三方渲染回调（交战命名空间）：" + kc.getName());
                        } else {
                            GuardEvents.reportThrottled("rdkeep:" + kc.getName(),
                                    "【修242 a6】非交战第三方渲染回调 ⇒ 只审计不摘除：" + kc.getName());
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【20261224】监听方法画像：返回 {@code [渲染监听数, 非渲染监听数]}。
     *
     * <p>只认事件总线真正会注册的方法：带 {@code @SubscribeEvent} 注解、单参数、参数是 Event 子类；
     * 用 {@code getMethods()} 与 EventBus.registerClass 同口径（含继承/接口公开方法），避免漏掉
     * 父类上的非渲染监听后把混合类误判成“纯渲染”。按事件类沿继承链的名字判 Render 系
     * （自定义子类继承 Render 事件也能认出），不点名任何模组/类。
     */
    private static int[] listenerCounts(Class<?> kc) {
        int render = 0;
        int other = 0;
        try {
            java.lang.reflect.Method[] methods = kc.getMethods();
            for (java.lang.reflect.Method mth : methods) {
                if (mth == null || mth.getParameterCount() != 1) {
                    continue;
                }
                if (!mth.isAnnotationPresent(net.minecraftforge.eventbus.api.SubscribeEvent.class)) {
                    continue;
                }
                Class<?> p = mth.getParameterTypes()[0];
                if (p == null || !net.minecraftforge.eventbus.api.Event.class.isAssignableFrom(p)) {
                    continue;
                }
                if (isRenderEvent(p)) {
                    render++;
                } else {
                    other++;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：反射失败按非渲染处理（宁可不杀） */
        }
        return new int[]{render, other};
    }

    /**
     * 事件类（含父类/接口一层）是否“视觉/渲染系”事件；不依赖具体事件类名清单、不点名模组。
     * <p>除名字含 render 外，GUI 覆盖层/屏幕/视口/着色器等也是第三方绘制假模型的入口
     * （例如 {@code CustomizeGuiOverlayEvent$BossEventProgress} 不含 render 但同属客户端绘制事件），
     * 归到渲染系才能让“纯渲染监听类”仍被 renderAuditKill 命中；混合类仍因非视觉监听存在而保留。
     */
    private static boolean isRenderEvent(Class<?> p) {
        try {
            for (Class<?> k = p; k != null; k = k.getSuperclass()) {
                if (visualName(k.getName())) {
                    return true;
                }
            }
            for (Class<?> itf : p.getInterfaces()) {
                if (itf != null && visualName(itf.getName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许 */
        }
        return false;
    }

    private static boolean visualName(String name) {
        if (name == null) {
            return false;
        }
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return n.contains("render") || n.contains("overlay") || n.contains("screen")
                || n.contains("gui") || n.contains("viewport") || n.contains("hud")
                || n.contains("shader") || n.contains("font") || n.contains("tooltip");
    }
}