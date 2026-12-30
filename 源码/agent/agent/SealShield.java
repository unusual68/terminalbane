package com.terminalbane.agent;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BF · 2026-10-11】**禁封方法名单** —— 这些方法一旦被"封印"（方法体改成恒返回默认值），
 * 实体会**初始化不完整**，于是"召唤它就崩"。
 *
 * <p><b>实机崩溃复盘（21:07，放外部 Boss 模组崩）**：
 * <pre>
 * NPE: "dataitem" is null
 *   at SynchedEntityData.m_276349_ ← 取同步数据项
 *   at SynchedEntityData.m_135381_ (defineId)
 *   at LivingEntity.m_21153_ (setHealth) ← 构造器里调用
 *   at LivingEntity.&lt;init&gt; … OtherModEntity.&lt;init&gt; ← 用生成蛋召唤
 * </pre>
 * 日志显示我们封了 {@code m_8099_}（= {@code defineSynchedData}）**26 次**、{@code m_142109_} 54 次、
 * {@code registerAbilities} 25 次 ⇒ 实体的**同步数据/属性根本没注册** ⇒ 一构造就 NPE。
 *
 * <p>纪律：**"封一个生物"可以封它的行为/判断，但绝不能封它的"初始化与注册"** ——
 * 那等于让实体半成品进世界，不是"冻住它"，是"炸游戏"。
 */
final class SealShield {

    /** 禁封方法名（mojmap 与 SRG 都列，命中即跳过封印）。 */
    private static final String[] FORBIDDEN = {
            // —— 同步数据（本次崩溃的直接原因）——
            // 【修634 · 2026-10-28】★SRG 名逐个用 createMcpToSrg/output.tsrg 核对过★
            //   旧值 5 个里有 4 个是错的（全是凭记忆写的），代价是这条铁律**一直没生效**：
            //     m_8099_   → 其实是 registerGoals（≠ defineSynchedData）
            //     m_135381_ → 其实是 set（被重复挂在 defineId 名下）
            //     m_276349_ → 其实是 set（被挂在 getItem 名下）
            //     m_142109_ → 其实是 root（模型部件，与 createAttributes 无关）
            //   实证（10-28 10:46 局，StarlightDeathEntity）：
            //     prefixSeal 名单里明晃晃写着「整类: m_8097_」= defineSynchedData 被整类封印，
            //     而同一类上 SealShield 只挡住了 m_7378_/m_7380_/createAttributes 三个，
            //     ⇒ 同步数据根本没注册 ⇒ 构造器里 setHealth → SynchedEntityData.defineId 拿不到
            //     dataitem ⇒ NPE "dataitem is null" ⇒ 服务端 tick 崩（crash-2026-10-28_10.50.01-server.txt）。
            //   教训：**禁封名单里写 SRG 名 = 写死一个必须用映射表验证的常量**，
            //     写错了不会报错，只会让铁律静默失效。tools/seal-shield-audit.py 现在是门禁。
            "defineSynchedData", "m_8097_",
            "defineId", "m_135353_",
            // getItem/set 是 SynchedEntityData 的读写入口：m_135379_/m_135381_/m_276349_ 三个都收
            "getItem", "m_135379_", "m_276349_", "m_135381_",
            // 【修1050】审查 P2-2：裸名 "set" 已删除 —— 它会让**任何**同名方法永不封印；
            //   SynchedEntityData 的 set 已由上面的 SRG（m_276349_/m_135381_）与 getItem 覆盖。
            // —— 属性/能力注册 ——
            // createAttributes 在 1.20.1 有 **62 个不同 SRG 名**（id 按「名字+描述符」分配），
            //   逐类穷举必然漏 ⇒ 这里**故意不写 SRG**，改由 forbiddenByShape(desc) 的
            //   「返回 AttributeSupplier / Builder」结构判据兜住（名字无关，62 个变体全覆盖）。
            //   ⚠️ 别为了"看起来完整"再往这里塞单个 SRG：那只会给人"已经挡住了"的错觉。
            "createAttributes", "applyAttributes", "registerAbilities",
            // 【2026-10-21 · 日志定因】Forge 实体属性注册入口：封了 ⇒ 实体无 attributes（External 案例）。
            "onEntityAttributeCreation", "getDefaultAttributes",
            "createLivingAttributes", "m_21183_",
            "getMaxHealth", "m_21233_",
            // —— 存档读写（构造/加载期可能被调用）——
            "readAdditionalSaveData", "m_7378_", "addAdditionalSaveData", "m_7380_",
            // —— 生命值访问（构造器会调 setHealth）——
            "setHealth", "m_21153_", "getHealth", "m_21223_",
            // —— AI 目标注册面 ——
            // 【修634】registerGoals 不是"数据注册"，封它**不会崩**（不产生 NPE），
            //   但会让生物失去全部 AI 目标（站桩）—— 那是**战术效果**，不属于铁律。
            //   它历史上一直在名单里，只是因为 m_8099_ 被误标成 defineSynchedData；
            //   本轮把名字归位后**显式保留**，避免"修 SRG 名"顺带改变封印行为。
            "registerGoals", "m_8099_",
            // —— 构造器 ——
            "<init>", "<clinit>"
    };

    /**
     * 【修634 · 2026-10-28】**按返回类型**兜住的禁封面（不依赖方法名）。
     *
     * <p>为什么需要：{@code createAttributes} 在 1.20.1 里有 **62 个不同的 SRG 名**
     * （SRG id 是按「名字+描述符」分配的，返回类型一变就是另一个 id）⇒ 名单里写死几个必然漏，
     * 而漏掉的后果就是「实体的属性/同步数据没注册 ⇒ 一召唤就崩」。
     * 返回类型是**结构性**的：谁返回属性表构造器，谁就是注册入口，不管它叫什么。
     *
     * <p>实证依据：{@code m_8099_}（被误当成 defineSynchedData 写进名单）其实是
     * {@code registerGoals}；真正该挡的 {@code m_8097_} 从没进过名单 ⇒ 铁律静默失效，
     * 10-28 10:46 局 StarlightDeathEntity 的 defineSynchedData 被整类封印后，
     * 构造器里 {@code setHealth} 读不到 dataitem ⇒ NPE ⇒ 服务端 tick 崩。
     */
    private static final String[] FORBIDDEN_RETURN = {
            // 属性注册面：返回属性表/构造器的方法就是注册入口
            "Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier;",
            "Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier$Builder;",
            // 同步数据注册面：defineId 返回的 accessor 就是同步槽句柄
            "Lnet/minecraft/network/syncher/EntityDataAccessor;"
    };

    public static final AtomicLong KEPT = new AtomicLong();
    /** 【修634】因「返回类型是注册面」而被拦下的次数（与名字判据分开计数，便于定因）。 */
    public static final AtomicLong KEPT_BY_SHAPE = new AtomicLong();
    private static volatile String lastNote = "-";

    private SealShield() {
    }

    /** 这个方法名是不是"绝不允许封印"。 */
    static boolean forbidden(String name) {
        try {
            if (name == null) {
                return false;
            }
            for (int i = 0; i < FORBIDDEN.length; i++) {
                if (FORBIDDEN[i].equals(name)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 【修634】按**返回类型**判断"这是注册入口，绝不能封"（名字无关）。
     *
     * @param desc 方法描述符，例如 {@code ()Lnet/minecraft/world/entity/ai/attributes/AttributeSupplier$Builder;}
     * @return true = 返回类型落在注册面 ⇒ 拒绝封印
     */
    static boolean forbiddenByShape(String desc) {
        try {
            if (desc == null) {
                return false;
            }
            int close = desc.lastIndexOf(')');
            if (close < 0 || close + 1 >= desc.length()) {
                return false;
            }
            String ret = desc.substring(close + 1);
            for (int i = 0; i < FORBIDDEN_RETURN.length; i++) {
                if (FORBIDDEN_RETURN[i].equals(ret)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            /* 允许：解析失败按"不是注册面"处理（保持既有行为，不额外放宽） */
        }
        return false;
    }

    /** 【修626-CS · 2026-10-12】"方法级裁决放行"计数（**非**禁封名单原因：容器类返回值 / 显示名 / 引用返回）。 */
    public static final AtomicLong METHOD_KEPT = new AtomicLong();
    private static final ConcurrentHashMap<String, Boolean> WARNED = new ConcurrentHashMap<String, Boolean>();
    private static volatile String lastWhy = "-";

    /** 记一笔"本该封、但方法级裁决放行"。
     *
     *  <p>【修626-CS】★这里原来把**所有**放行都写成"禁封名单（初始化/注册类方法）"★ ——
     *  日志看起来像"禁封名单在保护实体"，实际原因可能是"容器类返回值"或"引用返回"。
     *  实测代价：排查 2026-10-12 的 {@code ExternalList.getTrackedBackup()} 崩溃时被这句话带偏
     *  （真实原因是 修626-CH「容器类返回值不封」）。现在必须传入真实原因。 */
    static void noteKept(String classSlash, String name, String desc, String why) {
        try {
            boolean forbidden = forbidden(name);
            if (forbidden) {
                KEPT.incrementAndGet();
            } else {
                METHOD_KEPT.incrementAndGet();
            }
            String key = (forbidden ? "F|" : "M|") + classSlash + "#" + name;
            lastNote = classSlash.replace('/', '.') + "#" + name;
            lastWhy = (why == null || why.length() == 0) ? "-" : why;
            if (WARNED.putIfAbsent(key, Boolean.TRUE) == null && WARNED.size() <= 12) {
                AgentLog.warn("[修626-CS 方法级裁决] 不封：" + lastNote + desc + "｜原因：" + lastWhy);
                if (WARNED.size() == 12) {
                    AgentLog.info("[修626-CS 方法级裁决] 后续同类只计数（见自检行「方法级不封=/禁封放行=」）");
                }
            }
            // 两档台账，语义各自准确（旧文档/工具仍在看 sealShield 这一档）
            ActionLedger.record(forbidden ? "sealShield" : "methodKept", lastNote + "｜原因=" + lastWhy);
        } catch (Throwable ignored) {
        }
    }

    static String summary() {
        return "方法级不封=" + METHOD_KEPT.get() + "/禁封放行=" + KEPT.get()
                + "（最近：" + lastNote + "｜原因：" + lastWhy + "）";
    }
}
