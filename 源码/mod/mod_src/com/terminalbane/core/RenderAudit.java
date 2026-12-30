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
    /** 【20261227】已提示"非交战只审计"的类，避免每轮重复日志。 */
    private static final java.util.Set<String> KEPT_NOTED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 【20261227】已在交战中处理（整类摘除/摘除渲染监听条目）的类。 */
    private static final java.util.Set<String> KILLED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private RenderAudit() {
    }

    public static void tick() {
        try {
            long now = TrustedClock.monoMillis();
            if (now - last < 10_000L) {
                // 【20261227】60s→10s：交战命名空间（TTL 60s）一进战斗就要能及时处理其渲染回调；
                //   listeners 表很小，扫描很轻。
                return;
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
                    if (SEEN.add(kc.getName())) {
                        // 【修281】同一类只报一次审计行（处理决策不因已报过而跳过）
                        GuardEvents.reportThrottled("rdaudit:" + kc.getName(),
                                "【修242 a6】第三方渲染回调：" + kc.getName()
                                        + "（来源=" + ClassOrigin.codeSource(kc) + "）—— 渲染监听 "
                                        + kinds[0] + " 个/非渲染 " + kinds[1] + " 个");
                    }
                    if (!BaneConfig.renderAuditKill) {
                        continue;
                    }
                    // 【20261225】只处理“正在交战”的命名空间的渲染回调；非交战第三方回调只审计。
                    // 【20261227】不再因"混合类"整类跳过：混合类改为只摘除渲染监听条目、保留非渲染监听；
                    //   并且每轮都重新判断交战状态（旧实现报过一次就进 SEEN continue，交战了也永不处理）。
                    boolean inCombat = CombatNamespaces.inCombatClass(kc.getName());
                    if (!inCombat) {
                        if (KEPT_NOTED.add(kc.getName())) {
                            GuardEvents.reportThrottled("rdkeep:" + kc.getName(),
                                    "【修242 a6】非交战第三方渲染回调 ⇒ 只审计不摘除：" + kc.getName());
                        }
                        continue;
                    }
                    if (KILLED.contains(kc.getName())) {
                        continue;
                    }
                    if (kinds[1] > 0) {
                        // 【20261227】混合监听类（既有渲染监听又有非渲染监听）：
                        //   按监听条目只摘渲染回调（EventBus 的 unregister 只有整类粒度，故直接摘
                        //   render 监听对应的 IEventListener 并调 ListenerList.unregisterAll），
                        //   保留非渲染逻辑，避免旧版"整类摘除导致内容模组无法生成"。
                        int removed = removeRenderListeners(bus, m, key);
                        if (removed > 0) {
                            KILLED.add(kc.getName());
                            GuardEvents.reportThrottled("rdkillmixed:" + kc.getName(),
                                    "【修242 a6】已按监听条目摘除混合类渲染回调（交战命名空间）："
                                            + kc.getName() + "（摘渲染监听 " + removed + " 个，保留非渲染 "
                                            + kinds[1] + " 个）");
                        } else if (KEPT_NOTED.add("mix:" + kc.getName())) {
                            GuardEvents.reportThrottled("rdauditMixed:" + kc.getName(),
                                    "【修242 a6】混合监听类（渲染 " + kinds[0] + " + 非渲染 " + kinds[1]
                                            + "）⇒ 未定位到渲染监听条目，保留非渲染功能：" + kc.getName());
                        }
                        continue;
                    }
                    KILLED.add(kc.getName());
                    ((net.minecraftforge.eventbus.api.IEventBus) bus).unregister(key);
                    GuardEvents.reportThrottled("rdkill:" + kc.getName(),
                            "【修242 a6】已一键禁用第三方渲染回调（交战命名空间）：" + kc.getName());
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 【20261227】只摘除指定类/对象在 EventBus 上的"渲染监听"条目（保留非渲染监听）。
     *
     * <p>Forge EventBus 的 {@code unregister(Object)} 是整类/整对象粒度；混合监听类（既订渲染事件
     * 又订逻辑事件）不能用它。这里反射读取 {@code EventBus.listeners}，按监听器
     * {@code toString()}（ASMEventHandler 的可读串形如 {@code "ASM: owner method(desc)"}）里
     * 的参数/返回类型描述符判断是否是渲染事件，然后：
     * <ul>
     *   <li>调用 {@code ListenerList.unregisterAll(busID, listener)} 从分发数组摘掉；</li>
     *   <li>从 {@code listeners} 映射的列表里删除该条，避免重复。 </li>
     * </ul>
     * 只在交战命名空间路径上调用；异常全部只留痕，不抛出。
     */
    private static int removeRenderListeners(Object bus, java.util.Map<?, ?> map, Object key) {
        int removed = 0;
        try {
            if (bus == null || map == null || key == null) {
                return 0;
            }
            int busId = -1;
            try {
                java.lang.reflect.Field bf = bus.getClass().getDeclaredField("busID");
                bf.setAccessible(true);
                busId = bf.getInt(bus);
            } catch (Throwable t) {
                SilentWatch.note("RenderAudit.busID", t);
            }
            if (busId < 0) {
                return 0;
            }
            Class<?> ll = Class.forName("net.minecraftforge.eventbus.ListenerList");
            Class<?> il = Class.forName("net.minecraftforge.eventbus.api.IEventListener");
            java.lang.reflect.Method unreg = ll.getMethod("unregisterAll", int.class, il);
            Object listObj = map.get(key);
            if (!(listObj instanceof java.util.List<?> list)) {
                return 0;
            }
            java.util.List<Object> victims = new java.util.ArrayList<Object>();
            try {
                for (Object l : new java.util.ArrayList<Object>((java.util.List<?>) list)) {
                    if (l != null && looksLikeRenderListener(l)) {
                        victims.add(l);
                    }
                }
            } catch (Throwable t) {
                SilentWatch.note("RenderAudit.scanListeners", t);
            }
            for (Object l : victims) {
                try {
                    unreg.invoke(null, Integer.valueOf(busId), l);
                } catch (Throwable t) {
                    SilentWatch.note("RenderAudit.unregisterAll", t);
                }
                try {
                    synchronized (list) {
                        ((java.util.List<?>) list).remove(l);
                    }
                } catch (Throwable t) {
                    SilentWatch.note("RenderAudit.listRemove", t);
                }
                removed++;
            }
        } catch (Throwable t) {
            SilentWatch.note("RenderAudit.removeRenderListeners", t);
        }
        return removed;
    }

    /** 监听器 toString() 的签名部分是否订的是渲染/界面类事件（只看方法描述符，避免类名里的 render 干扰）。 */
    private static boolean looksLikeRenderListener(Object listener) {
        try {
            String s = String.valueOf(listener);
            if (s == null || s.isEmpty()) {
                return false;
            }
            int p = s.indexOf('(');
            String desc = (p >= 0 ? s.substring(p) : s).toLowerCase(java.util.Locale.ROOT);
            return desc.contains("render") || desc.contains("overlay") || desc.contains("screen")
                    || desc.contains("gui") || desc.contains("hud") || desc.contains("viewport")
                    || desc.contains("shader") || desc.contains("font") || desc.contains("tooltip")
                    || desc.contains("camera") || desc.contains("particle");
        } catch (Throwable t) {
            SilentWatch.note("RenderAudit.looksLikeRenderListener", t);
            return false;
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