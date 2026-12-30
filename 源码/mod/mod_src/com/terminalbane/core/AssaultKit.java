package com.terminalbane.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** 【第32轮修245 拆巨石】总攻域（原 Suppressor 630-836）：NOOP_CALLBACK/isReviverLikely/hardAssault/breakEntityCallback/sweepForeignRegs。 */
public final class AssaultKit {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("TerminalBane");
    private AssaultKit() {
    }
    private static final AtomicLong LAST_ASSAULT_LOG = new AtomicLong(0L);
    // ==================================================================================
    // 【第32轮修199】“复活型目标”总攻：首刀即全阶梯 + 拆对方回调 / 拆对方复活登记
    // ==================================================================================

    /** 空回调：把对方注入的 levelCallback 摘掉后挂着用（onMove / onRemove 都空转）。 */
    private static final net.minecraft.world.level.entity.EntityInLevelCallback NOOP_CALLBACK_199 =
            new net.minecraft.world.level.entity.EntityInLevelCallback() {
                @Override
                public void onMove() {
                }

                @Override
                public void onRemove(net.minecraft.world.entity.Entity.RemovalReason reason) {
                }
            };

    /** 【第32轮修199】是否“复活型”目标：隐藏类（/0x）或自带自定义血量 API（ssSetHealth）。 */
    // 【第32轮修238】改为包私有：PurgeKit 批量清理支路要用它统计“复活型 ⇒ 首刀总攻”。
    static boolean isReviverLikely(Entity e) {
        try {
            // 【修915】不再按包名前缀判"复活型"：隐藏类 / 自定义血量 API / 面板外血量（读数背离）
            return PanelDivergenceProbe.isReviverLikely(e);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【第32轮修199】首刀总攻：全阶梯重手段 + 立即类型清场 + 拆回调 + 拆登记。 */
    public static void hardAssault(Entity e) {
        // 【修1034 · 预算】总攻单目标 8ms 硬预算：静态表扫描/容器手术超时立即放弃剩余（不再无界）
        TimeBudget.beginScope(8);
        try {   // 预算作用域（finally 在方法末尾统一 endScope）
            // 【2026-12-16】真玩家永不进“总攻”：实机日志证明它会升到 escalate(6) → 把
            //   net.minecraft.server.level.ServerPlayer 拉进类型清场（全维度全灭 90s）并反复摘表，
            //   服务端 tick 185ms/卡 6 秒（掉帧根因），而且把真人摘出世界本身就是错的。
            //   自伤死亡物品改走 DeathTickSweep 的真玩家专用轻量死亡线，不再需要它。
            if (e == null || BaneCore.isRealPlayer(e) || BaneCore.isStructuralRealPlayer(e)) {
                return;
            }
            // 【第32轮修207】减压：同一目标 750ms 内只做一次“总攻”（右键按住时 register 会每 tick 触发）
            if (!Suppressor.rateLimit("ha:" + e.getUUID(), 750L)) {
                return;
            }
            try {
                Suppressor.escalate(e, 6, true);
            } catch (Throwable ignored) {
            }
            try {
                Suppressor.sweepType(Suppressor.normType(e.getClass().getName()), TypePurge.sweepMs());
            } catch (Throwable ignored) {
            }
            try {
                Suppressor.refreshSeal(e, Suppressor.SEAL_LONG_MS); // 【第32轮修200】总攻时把封印拉到 60 秒
            } catch (Throwable ignored) {
            }
            try {
                breakEntityCallback(e);
            } catch (Throwable ignored) {
            }
            // 【修1122 / 20261222 规则合规】原版类目标不做"扫对方登记表"重活；
            //   非原版类只保留通用登记表清理，不再按具体第三方模组拆容器/掐线程。
            String cn1122 = e.getClass().getName();
            boolean vanilla1122 = cn1122.startsWith("net.minecraft.")
                    || cn1122.startsWith("net.minecraftforge.")
                    || cn1122.startsWith("com.mojang.");
            if (!vanilla1122) {
                try {
                    sweepForeignRegs(e);
                } catch (Throwable ignored) {
                    /* 允许：单步失败不影响总攻链其余步骤 */
                }
            }
            GuardEvents.reportThrottled("hardassault199:" + e.getClass().getName(),
                    "【总攻】复活型目标：全阶梯 + 拆回调 + 拆登记（首刀即总攻）");
            long nowAs = TrustedClock.monoMillis();
            if (nowAs - LAST_ASSAULT_LOG.get() > 1500L && LAST_ASSAULT_LOG.compareAndSet(LAST_ASSAULT_LOG.get(), nowAs)) {
                LOG.info("[TerminalBane] 【总攻】复活型目标 {}（{}）：全阶梯 + 拆回调 + 拆登记（首刀即总攻）",
                        e.getClass().getName(), e.getUUID());
            }
        } catch (Throwable ignored) {
        } finally {
            // 【20261223-4】预算作用域必须收口：旧实现只把 endScope 错放在 relatedTo 里 ⇒ hardAssault 提前 return 时
            //   depth 永久泄漏（服务端线程此后所有 TimeBudget.scopeExpired() 恒真、批量清理全部静默失效），
            //   而进入 relatedTo 时又把外层 8ms 预算提前关掉。
            TimeBudget.endScope();
        }
    }

    /** 【第32轮修199】把对方注入的实体回调（CEntityCallback / SEntityCallback 等）摘掉。 */
    static boolean breakEntityCallback(Entity e) {
        try {
            java.lang.reflect.Field f = null;
            for (String n : new String[]{"f_146801_", "levelCallback"}) {
                try {
                    f = net.minecraft.world.entity.Entity.class.getDeclaredField(n);
                    f.setAccessible(true);
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (f == null || e == null) {
                return false;
            }
            Object cur = f.get(e);
            if (cur == null) {
                return false;
            }
            // 【修915】不再认包名：只要 levelCallback 是**第三方类**（非原版/非我方），就视为被注入的回调
            String cn = cur.getClass().getName();
            boolean ours = cn.startsWith("com.terminalbane.");
            boolean vanilla = cn.startsWith("net.minecraft.") || cn.startsWith("net.minecraftforge.")
                    || cn.startsWith("java.") || cn.startsWith("cpw.mods.");
            if (ours || vanilla) {
                return false;
            }
            f.set(e, NOOP_CALLBACK_199);
            GuardEvents.reportThrottled("cbbreak199", "【拆回调】已摘掉对方注入的实体回调（levelCallback→空）");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 【修974】"这个类有哪些静态表字段"的**一次性索引**。
     *
     * <p>原实现每次总攻都对目标 jar 里每个类调 {@code getDeclaredFields()}（反射 + 数组分配），
     * 而类的字段集合在运行期不会变 —— 缓存下来，第二次起零反射开销。
     * 这也是今天那次 5 秒停摆的成因面：反射越多、越容易顺手触发重量级 {@code <clinit>}。
     */
    private static final java.util.Map<String, java.util.List<java.lang.reflect.Field>> TABLE_INDEX =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.List<java.lang.reflect.Field>>();

    private static java.util.List<java.lang.reflect.Field> tablesOf(Class<?> c) {
        String k = c.getName();
        java.util.List<java.lang.reflect.Field> v = TABLE_INDEX.get(k);
        if (v != null) {
            return v;
        }
        java.util.List<java.lang.reflect.Field> acc = new java.util.ArrayList<java.lang.reflect.Field>(2);
        try {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> ft = f.getType();
                if (!java.util.Map.class.isAssignableFrom(ft)
                        && !java.util.Collection.class.isAssignableFrom(ft)) {
                    continue;
                }
                f.setAccessible(true);
                acc.add(f);
            }
        } catch (Throwable ignored) {
            /* 允许：读不到就当没有表 */
        }
        TABLE_INDEX.put(k, acc);
        return acc;
    }

    /** 【第32轮修199】从对方静态“复活登记表”（ThirdPartyMod / SSCore）里摘掉目标。 */
    static int sweepForeignRegs(Entity e) {
        int n = 0;
        try {
            // 【20261223-4】id/uuid 只取一次（getId/getUUID 可被覆写），供判据/键匹配共用。
            int rid = -1;
            java.util.UUID ruid = null;
            try {
                rid = e.getId();
                ruid = e.getUUID();
            } catch (Throwable ignored) {
            }
            final int id = rid;
            final java.util.UUID uid = ruid;
            // 【修915】不再点名"对方的复活登记表类"：改为在该实体所在 jar 里**扫所有静态 Map/Collection**
            //   （结构索引 ModuleIndex 已经建好，热路径只查缓存），按 key/值/一级引用摘除。
            java.util.List<Class<?>> targets = new java.util.ArrayList<Class<?>>();
            com.terminalbane.core.ledger.ModuleIndex.JarModel jm =
                    com.terminalbane.core.ledger.ModuleIndex.of(e);
            if (jm != null) {
                for (com.terminalbane.core.ledger.ModuleIndex.ClassModel cm : jm.classes) {
                    if (cm.ref != null) {
                        targets.add(cm.ref);
                    }
                }
            }
            if (targets.isEmpty()) {
                targets.add(e.getClass());
            }
            for (Class<?> c : targets) {
                if (TimeBudget.scopeExpired()) {
                    TimeBudget.trip("AssaultKit.targets");
                    break;
                }
                try {
                    // 【修972】★绝不为了"扫注册表"去初始化原版/框架类★
                    //   2026-11-27 20:18/20:20 实机：tick 停摆 5750ms / 5446ms，栈顶是
                    //     AssaultKit.sweepForeignRegs(:165) → Field.get → Unsafe.ensureClassInitialized
                    //     → ProfileKeyPair.<clinit> → RecordCodecBuilder.create（构建 Codec，数秒）
                    //   即：我方"预置总攻"在扫静态表时，`f.get(null)` 顺手触发了一个从未初始化过的原版类，
                    //   整个服务端 tick 卡死 —— 表现就是"拿剑对准生物就卡"。
                    //   原版/框架类的静态表本来就没有我们要摘的"对手复活登记表"，直接跳过。
                    String cn972 = c.getName();
                    if (cn972.startsWith("net.minecraft.") || cn972.startsWith("net.minecraftforge.")
                            || cn972.startsWith("java.") || cn972.startsWith("jdk.")
                            || cn972.startsWith("cpw.mods.") || cn972.startsWith("com.mojang.")
                            || cn972.startsWith("sun.") || cn972.startsWith("org.lwjgl.")) {
                        continue;
                    }
                    for (java.lang.reflect.Field f : tablesOf(c)) {   // 【修974】字段索引，只反射一次
                        if (TimeBudget.scopeExpired()) {
                            TimeBudget.trip("AssaultKit.tables");
                            break;
                        }
                        try {
                            Object v = f.get(null);
                            // 【20261223-4】不再对第三方静态容器调 remove/iterator().remove()（13:13 事故同型）：
                            //   统一走 ObjectIdentityPurge 的安全就地删（ArrayList 原字段手术 / 委托字段 / guard+size 校验）。
                            if (v instanceof java.util.Map<?, ?> m) {
                                n += ObjectIdentityPurge.removeEntriesIfInPlace(m,
                                        (k, val) -> matchesReg(k, e, id, uid) || matchesReg(val, e, id, uid));
                            } else if (v instanceof java.util.Collection<?> col) {
                                n += ObjectIdentityPurge.removeElementsIfInPlace(col,
                                        val -> matchesReg(val, e, id, uid));
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (n > 0) {
                GuardEvents.reportThrottled("regs199", "【拆登记】已从对方复活登记表里摘掉目标（×" + n + "）");
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    /**
     * 【修709】登记表里的元素是不是**目标的数据体**（不是实体本身）。
     * <p>判据只用结构：一级引用字段指回目标，或任一 UUID 字段等于目标 UUID。
     * 不认 mod 名、不按类名整类删（同集合里可能还有别的活实例）。
     */
    private static boolean relatedTo(Object val, Entity e) {
        if (val == null || e == null) {
            return false;
        }
        String vcn = val.getClass().getName();
        if (val instanceof Entity || vcn.startsWith("java.") || vcn.startsWith("javax.")
                || vcn.startsWith("jdk.") || vcn.startsWith("sun.") || vcn.startsWith("com.sun.")) {
            return false;   // 实体/框架值按身份判；只对第三方数据对象做结构反射
        }
        try {
            Class<?> c = val.getClass();
            for (String fn : new String[]{"entity", "serverInstance", "clientInstance", "owner", "source", "mob", "target"}) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(fn);
                    f.setAccessible(true);
                    if (f.get(val) == e) {
                        return true;
                    }
                } catch (NoSuchFieldException ignored) {
                    /* 换下一个候选字段 */
                } catch (Throwable ignored) {
                    /* 读不到就跳过 */
                }
            }
            java.util.UUID id = e.getUUID();
            if (id != null) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    try {
                        if (f.getType() == java.util.UUID.class) {
                            f.setAccessible(true);
                            if (id.equals(f.get(val))) {
                                return true;
                            }
                        } else if (f.getType() == String.class
                                && f.getName().toLowerCase(java.util.Locale.ROOT).contains("uuid")) {
                            f.setAccessible(true);
                            if (id.toString().equalsIgnoreCase(String.valueOf(f.get(val)))) {
                                return true;
                            }
                        }
                    } catch (Throwable ignored) {
                        /* 单个字段读不到不影响其它字段 */
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 允许：结构判据读不到字段 ⇒ 当作“不相关”，不误删 */
        }
        return false;
    }

    /** 【20261223-4】登记表键/值是否就是目标：对象身份 / UUID / int id / UUID 字符串，或结构上指向目标的数据体。 */
    private static boolean matchesReg(Object o, Entity e, int id, java.util.UUID uid) {
        if (o == null) {
            return false;
        }
        if (TimeBudget.scopeExpired()) {
            return false;
        }
        if (o == e) {
            return true;
        }
        if (o instanceof java.util.UUID u) {
            return uid != null && uid.equals(u);
        }
        if (o instanceof Number num) {
            return num.intValue() == id;
        }
        if (o instanceof CharSequence cs) {
            return uid != null && cs.length() == 36 && uid.toString().equalsIgnoreCase(cs.toString());
        }
        if (o instanceof Entity) {
            return false;
        }
        return relatedTo(o, e);
    }

    /**
     * 【第32轮修218】资源哨兵触发时：把"重手段"往后推一段时间（保命优先于清场）。
     */
}
