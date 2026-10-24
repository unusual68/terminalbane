package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BI · 1】**干预决策中心** —— 全项目**唯一**的"这个类要不要动"裁决处。
 *
 * <p><b>为什么要把散落的闸收拢**：实机教训（2026-10-11）——
 * 封印/还原/剥覆写/指纹追封/行为追封/修328/330/修557/559/豁免名单/onlyDrillScope…**各自为政**，
 * 于是出现"对练靶名单里的 omnimobs 照样被封 600 个方法"这种自相矛盾，以及
 * "指纹把 NightConfig 当对手封了 ⇒ FML 读不出 mods.toml ⇒ 游戏开不起来"这种自伤。
 *
 * <p>现在只留三个出口，**按固定优先级**裁决（前一条命中就不再往下看）：
 * <ol>
 *   <li>{@link Act#AUDIT_ONLY}：**安全模式**（只台账、不动字节）——"无论如何要能进游戏"的兜底；</li>
 *   <li>{@link Act#DO_NOT_TOUCH}：**永不触碰**（装载器/配置/库/JDK 的必经路径）——碰了就是开不了游戏；</li>
 *   <li>{@link Act#AUDIT_ONLY}：**对练靶放过**（名单内的渲染/物品/界面/基建）——靶要留着看得见；</li>
 *   <li>{@link Act#SEAL}：其余 ⇒ 允许封印/剥覆写/追封（方法级还有禁封名单与引用封印例外两道内闸）。</li>
 * </ol>
 */
final class InterventionPolicy {

    enum Act { SEAL, AUDIT_ONLY, DO_NOT_TOUCH }

    static final class Decision {
        final Act act;
        final String why;

        Decision(Act act, String why) {
            this.act = act;
            this.why = why;
        }
    }

    public static final AtomicLong SEAL_OK = new AtomicLong();
    public static final AtomicLong AUDIT = new AtomicLong();
    public static final AtomicLong UNTOUCH = new AtomicLong();
    private static volatile String lastNote = "-";

    private InterventionPolicy() {
    }

    /** 唯一裁决入口。 */
    static Decision decide(AgentConfig cfg, String classSlash, ProtectionDomain pd) {
        try {
            if (cfg != null && cfg.safeMode) {
                AUDIT.incrementAndGet();
                lastNote = "安全模式";
                return new Decision(Act.AUDIT_ONLY, "安全模式（safeMode=true：只记录、不动任何字节）");
            }
            // 【CR86a · 2026-10-24】★拦截档位（与 mod 侧同名同刻度）★
            //   0 = 观测：agent 侧一个字节都不改。
            //   为什么必须加在这一层：mod 侧早就按档位放行了，agent 侧却只有 safeMode 一个开关 ——
            //   用户在界面上拨到"0 观测"，agent 照旧封印**字节**（它才是"进不了游戏"的那一侧：
            //   修319 的 LinkageError: attempted duplicate abstract class definition 就是它）。
            //   两侧不同步 = 你以为停了其实没停。
            if (cfg != null && cfg.interceptionTier <= 0) {
                AUDIT.incrementAndGet();
                lastNote = "拦截档 0 观测";
                return new Decision(Act.AUDIT_ONLY, "拦截档 0（观测）：agent 侧只记录、不改字节");
            }
            if (NeverTouch.isProtected(classSlash, pd)) {
                UNTOUCH.incrementAndGet();
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                return new Decision(Act.DO_NOT_TOUCH, "永不触碰名单（装载器/配置/库/JDK）");
            }
            if (DrillTargets.onlyAudit(classSlash)) {
                AUDIT.incrementAndGet();
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                return new Decision(Act.AUDIT_ONLY, "对练靶放过（渲染/物品/界面/基建）");
            }
            SEAL_OK.incrementAndGet();
            return new Decision(Act.SEAL, "允许干预");
        } catch (Throwable t) {
            // 裁决本身出错 ⇒ **保守**：不碰（"进不了游戏"比"少打一刀"严重得多）
            UNTOUCH.incrementAndGet();
            return new Decision(Act.DO_NOT_TOUCH, "裁决异常 ⇒ 保守不碰：" + t);
        }
    }

    /** 【修626-BK · 4】**方法级裁决**（把"禁封名单 + 引用封印例外"两道内闸也收进来，
     *  于是"为什么封/为什么不封这个方法"只有一个地方能答出来）。 */
    static Decision decideMethod(AgentConfig cfg, String classSlash, String name, String desc) {
        try {
            if (SealShield.forbidden(name)) {
                METHOD_BLOCKED.incrementAndGet();
                lastMethod = (classSlash == null ? "?" : classSlash.replace('/', '.')) + "#" + name;
                return new Decision(Act.DO_NOT_TOUCH, "禁封名单（初始化/注册类方法，封了会让实体半成品进世界）");
            }
            String ret = retOf(desc);
            // 【2026-10-21 · 日志定因】属性注册/读取器：即使方法名没进禁封名单，
            //   返回 AttributeSupplier/Builder 的方法也绝不能被封成 null/默认值，否则实体无 attributes。
            if (ret != null && ret.contains("attributes/AttributeSupplier")) {
                METHOD_BLOCKED.incrementAndGet();
                lastMethod = (classSlash == null ? "?" : classSlash.replace('/', '.')) + "#" + name;
                return new Decision(Act.DO_NOT_TOUCH, "属性注册返回值（封了会让实体无 attributes）");
            }
            // 【修626-BT】★这里原来写成 ("L".equals(ret) || "[".equals(ret)) —— 恒 false ✗
            //   ⇒ "引用返回不封/显示名不解禁"两道保护全部失效 ⇒ 返回 Component 的名字方法被照封
            //   ⇒ 客户端构建物品搜索树时 NPE（2026-10-12 打开创造背包崩溃）。必须用 startsWith。
            boolean refRet = ret != null && (ret.startsWith("L") || ret.startsWith("["));
            // 【修626-BS】★绝不解禁"显示名类"的引用封印★：返回 Component/FormattedText 的方法
            //   （getName / getHoverName / getDescriptionId …）一旦被封成"恒返回 null"，
            //   客户端构建**物品/配方搜索树**时就会 NPE（2026-10-12 实机崩溃：
            //   Component.getString ← createSearchTrees ← 打开创造背包）。这类方法**一律不封**。
            // 【修626-CH】★返回"集合/映射"的方法也一律不封★：封了 ⇒ 返回 null ⇒ 消费方 NPE。
            //   实机案例（2026-10-12）：`YukariList.getTrackedBackup()` 若被封成 null，
            //   它的 `YukariSummonerItem.appendHoverText` 当场 NPE 崩游戏（创造背包里悬浮就崩）。
            if (refRet && isCollectionReturn(ret)) {
                METHOD_BLOCKED.incrementAndGet();
                lastMethod = (classSlash == null ? "?" : classSlash.replace('/', '.')) + "#" + name;
                return new Decision(Act.DO_NOT_TOUCH, "容器类返回值（封了会让消费方 NPE）");
            }
            if (refRet && isDisplayReturn(ret)) {
                METHOD_BLOCKED.incrementAndGet();
                lastMethod = (classSlash == null ? "?" : classSlash.replace('/', '.')) + "#" + name;
                return new Decision(Act.DO_NOT_TOUCH, "显示名/文本类返回值（封了会让搜索树 NPE）");
            }
            if (refRet && BytecodeEditor.SEAL_NO_REF_RETURN && !RefSeal.allowRefReturns(cfg, classSlash)) {
                METHOD_BLOCKED.incrementAndGet();
                lastMethod = (classSlash == null ? "?" : classSlash.replace('/', '.')) + "#" + name;
                return new Decision(Act.DO_NOT_TOUCH, "引用返回默认不封（防给调用者送 null）；点名对手除外");
            }
            return new Decision(Act.SEAL, "允许封印该方法");
        } catch (Throwable t) {
            METHOD_BLOCKED.incrementAndGet();
            return new Decision(Act.DO_NOT_TOUCH, "方法裁决异常 ⇒ 保守不封：" + t);
        }
    }

    /** 【修626-CH】返回类型是不是"集合/映射/迭代器"（封印会送 null ⇒ 消费方 NPE）。 */
    private static boolean isCollectionReturn(String ret) {
        try {
            if (ret == null || !ret.startsWith("L")) {
                return false;
            }
            String t = ret.substring(1);
            return t.startsWith("java/util/") || t.startsWith("java/lang/Iterable")
                    || t.startsWith("it/unimi/") || t.startsWith("com/google/common/collect/");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 【修626-BS】返回类型是不是"显示名/文本"（封印会送 null ⇒ 搜索树 NPE）。 */
    private static boolean isDisplayReturn(String ret) {
        try {
            if (ret == null) {
                return false;
            }
            return ret.startsWith("Lnet/minecraft/network/chat/")
                    || ret.startsWith("Lnet/minecraft/locale/")
                    || ret.startsWith("Lnet/minecraft/ChatFormatting");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 取返回类型（L…/[…/基本类型）。 */
    private static String retOf(String desc) {
        try {
            int i = desc.lastIndexOf(')');
            return i < 0 ? null : desc.substring(i + 1);
        } catch (Throwable t) {
            return null;
        }
    }

    public static final AtomicLong METHOD_BLOCKED = new AtomicLong();
    private static volatile String lastMethod = "-";

    static String methodSummary() {
        return "方法级裁决=不封" + METHOD_BLOCKED.get() + "（最近：" + lastMethod + "）";
    }

    static String summary() {
        return "决策=封" + SEAL_OK.get() + "/只审计" + AUDIT.get() + "/不碰" + UNTOUCH.get()
                + "（最近：" + lastNote + "）";
    }
}
