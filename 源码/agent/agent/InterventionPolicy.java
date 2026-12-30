package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-BI · 1】**干预决策中心** —— 全项目**唯一**的"这个类要不要动"裁决处。
 *
 * <p><b>为什么要把散落的闸收拢**：实机教训（2026-10-11）——
 * 封印/还原/剥覆写/指纹追封/行为追封/修328/330/修557/559/豁免名单/onlyDrillScope…**各自为政**，
 * 于是出现"对练靶名单里的 othermod 照样被封 600 个方法"这种自相矛盾，以及
 * "指纹把 NightConfig 当对手封了 ⇒ FML 读不出 mods.toml ⇒ 游戏开不起来"这种自伤。
 *
 * <p>现在只留三个出口，**按固定优先级**裁决（前一条命中就不再往下看）：
 * <ol>
 *   <li>{@link Act#AUDIT_ONLY}：**安全模式**（只台账、不动字节）——"无论如何要能进游戏"的兜底；</li>
 *   <li>{@link Act#DO_NOT_TOUCH}：**永不触碰**（装载器/配置/库/JDK 的必经路径）——碰了就是开不了游戏；</li>
 *   <li>{@link Act#DO_NOT_TOUCH}：**共享渲染/模型类**（[修654d] 共享渲染库 等库/渲染层）——整类封了所有生物画不出来；</li>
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

    /** 唯一裁决入口（无字节路径；保留兼容）。 */
    static Decision decide(AgentConfig cfg, String classSlash, ProtectionDomain pd) {
        return decide(cfg, classSlash, pd, null);
    }

    /** 唯一裁决入口（带类字节：供行为契约识别）。 */
    static Decision decide(AgentConfig cfg, String classSlash, ProtectionDomain pd, byte[] classBytes) {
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
            // 【修1024 A7】档位对齐：不再只看 agent 自己的 properties（会与 mod 界面分叉）；
            //   effectiveTier = min(agent, mod 配置)，两侧任一说"观测"就全停。
            if (cfg != null && TierAlign.isObserve(cfg)) {
                AUDIT.incrementAndGet();
                lastNote = "拦截档 0 观测（" + TierAlign.line() + "）";
                return new Decision(Act.AUDIT_ONLY, "拦截档 0（观测）：agent 侧只记录、不改字节（两侧档位取更保守值）");
            }
            if (HealthDataGuard.isDataProvider(classSlash, classBytes)) {
                UNTOUCH.incrementAndGet();
                // 【修653b】必须留痕：守卫命中若不留字，日志里无法证明它真的生效（静默生效同样难查）。
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                return new Decision(Act.DO_NOT_TOUCH, "生命数据提供器：恒默认值会把所有新实体读成零血/假死");
            }
            if (NeverTouch.isProtected(classSlash, pd)) {
                UNTOUCH.incrementAndGet();
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                return new Decision(Act.DO_NOT_TOUCH, "永不触碰名单（装载器/配置/库/JDK）");
            }
            // 【修662 · 2026-11-04】**盟友 mod 名单**：用户显式声明"别动它" ⇒ 整包放过（一个字节都不改）。
            //   为什么必须加在**这一个**裁决点：把类送进封印/剥覆写/改调用点的入口有 9 处
            //   （指纹追封 / 重建链 / 表哑火 / 清实体 / 动态调用点 / 补丁器 / 冒名者 / 行为追封 / 前缀规则）。
            //   账本 L-11 的两次复发都是"只给其中一条路加判据"。BanePipeline 在 decide != SEAL 时
            //   直接 return null ⇒ 在这一层放过 = 上面 9 条路全部覆盖。
            //   与 drillTargets 的区别：对练靶只放过渲染/物品/界面（复活/守护链照打），
            //   盟友是"连扛不扛打也不管"——用户明确说这是自己人。
            //   默认名单为空 ⇒ isAlly 恒 false ⇒ 与加这个键之前一字不差。
            if (AllyMods.isAlly(classSlash, pd)) {
                // 【修690 D1】盟友的"执行代"不再整包放过：agent/变压器/类加载/织入/JVMTI 只审计。
                //   背景：外部模组 jar 里带 agent/hook/
                //   OriginalWeaverLoader、外部模组JvmtiFallback；旧判据按包名命中就 DO_NOT_TOUCH，
                //   等于把最该审计的一层也放过了。content 仍整包放过，只降级执行代。
                if ((cfg == null || cfg.allyExecAudit) && AllyMods.isExecutionClass(classSlash)) {
                    AUDIT.incrementAndGet();
                    AllyMods.noteExecutionAudit(classSlash);
                    lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                    return new Decision(Act.AUDIT_ONLY, "盟友执行代（只审计不改字节）：agent/变压器/类加载/织入/JVMTI");
                }
                UNTOUCH.incrementAndGet();
                AllyMods.noteSkip(classSlash);
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                return new Decision(Act.DO_NOT_TOUCH, "盟友 mod 名单（用户点名不拦；一个字节都不改）");
            }
            // 【修654d · 2026-10-30】**共享渲染/模型类**：类级护栏。
            //   事故（本局 运行取证/rz-20261030-1124/latest_game.log）：
            //     共享渲染器 / 共享渲染层 / DeathwitherbeamLayer 等被整类封印
            //     ⇒ render/actuallyRender/preRender 全 no-op ⇒ 所有 共享渲染库 生物看不见。
            //   这些类不是实体（修642 的 isEntity 护栏拦不到），而是被多个内容 mod **共享的渲染/模型层**；
            //   用户点名/批准也不能成立（封了它 = 所有依赖它的生物消失）。
            //   ★原版/Forge 渲染宿主除外★：它们是对手渲染 hook 的宿主，decide 层冻结会让
            //     修579/修302 的 handler 封印整条链失效；它们由 BytecodeEditor 的方法级护栏
            //     拒绝封自己的 render 方法、只放行注入方法（见 RenderClassGuard.isVanillaOrFramework）。
            if (RenderClassGuard.enabled(cfg)
                    && !RenderClassGuard.isVanillaOrFramework(classSlash)
                    && RenderClassGuard.isSharedRenderClass(classSlash)) {
                UNTOUCH.incrementAndGet();
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                RenderClassGuard.noteRefused(classSlash, null);
                return new Decision(Act.DO_NOT_TOUCH,
                        "共享渲染/模型类：整类封印会把渲染层变成 no-op（共享渲染库被多个内容 mod 使用"
                                + " ⇒ 所有生物画不出来）；只允许方法级封注入方法");
            }
            if (DrillTargets.onlyAudit(classSlash)) {
                AUDIT.incrementAndGet();
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                return new Decision(Act.AUDIT_ONLY, "对练靶放过（渲染/物品/界面/基建）");
            }
            // 【全返回 · 打开即生效】用户显式打开全返回后，外部模组类不需要先被攻击登记。
            //   放在档位闸门之前：这是用户主动打开的功能开关（不是 agent 主动扩大打击面），
            //   防御档 1 也应允许；安全边界（盟友/渲染/对练靶/直接内存宿主/禁封方法等）均由
            //   AllReturnAuto 与 BytecodeEditor 负责。
            if (AllReturnAuto.eligible(cfg, classSlash, pd, OursNamespace.isOursSource(classSlash, pd), classBytes)) {
                SEAL_OK.incrementAndGet();
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                return new Decision(Act.SEAL, "全返回自动（allReturnAuto）：外部模组类");
            }
            // 【20261225】显式结构目标（structuralTargets；隐藏类已按归一化基类名传入）：用户/对局点名，
            //   不受防御档(1)"不主动整类封第三方"限制（与 allReturnAuto 同口径，安全边界仍在 BytecodeEditor/护栏）。
            try {
                if (cfg != null && cfg.structuralTargets != null) {
                    for (int i = 0; i < cfg.structuralTargets.size(); i++) {
                        String st = cfg.structuralTargets.get(i);
                        if (st != null && !st.isEmpty() && NameMatch.structuralHit(classSlash, st)) {
                            SEAL_OK.incrementAndGet();
                            lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                            return new Decision(Act.SEAL, "显式结构目标（structuralTargets）：" + st);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            // 【修1024 A7】1 档（防御）语义差异：只封显式名单/原版宿主，**不主动整类封第三方 mod 类**
            //   （"不主动让对手失效"= mod 界面 1 档的承诺）。2 档（标准）才放开。
            if (cfg != null && !TierAlign.allowsThirdPartyWholeClassSeal(cfg, classSlash, pd)) {
                AUDIT.incrementAndGet();
                lastNote = classSlash == null ? "-" : classSlash.replace('/', '.');
                return new Decision(Act.AUDIT_ONLY, "防御档（1）：不主动封第三方整类（只封显式名单/原版宿主）");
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
        return decideMethod(cfg, classSlash, name, desc, false);
    }

    /**
     * 【20261225】forceRefSeal=true：该方法字节码直接写受保护的实体存储字段（EntityLookup/TickList/
     * EntitySection 等）⇒ 即使返回引用类型也必须封成默认返回。实证：混沌凋零 cwDefence() 返回
     * EventObject 但整段替换 ClientLevel/ServerLevel 的实体表；旧规则“引用返回默认不封”让它整段
     * 逃过 sealClasses，导致打混沌凋零后新放生物被过滤表吞掉、永远看不见。
     */
    static Decision decideMethod(AgentConfig cfg, String classSlash, String name, String desc,
                                 boolean forceRefSeal) {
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
            //   实机案例（2026-10-12）：`ExternalList.getTrackedBackup()` 若被封成 null，
            //   它的 `ExternalItem.appendHoverText` 当场 NPE 崩游戏（创造背包里悬浮就崩）。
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
            // 【20261222 · 方法体级哑火】sealTargets 里**带 #方法** 的点名条目：精确放行该方法体封印
            //   （含 cwDefence 这类返回引用类型的方法；只限这一个方法，整类 sealClasses 的引用返回
            //   规则不变）。与 BytecodeEditor 的引用返回跳过条件同口径。
            if (NameMatch.isNamedTargetMethod(cfg, classSlash, name)) {
                return new Decision(Act.SEAL, "点名方法（引用返回精确放行）");
            }
            if (refRet && BytecodeEditor.SEAL_NO_REF_RETURN && !RefSeal.allowRefReturns(cfg, classSlash)
                    && !forceRefSeal) {
                METHOD_BLOCKED.incrementAndGet();
                lastMethod = (classSlash == null ? "?" : classSlash.replace('/', '.')) + "#" + name;
                return new Decision(Act.DO_NOT_TOUCH, "引用返回默认不封（防给调用者送 null）；点名对手除外");
            }
            return new Decision(Act.SEAL, forceRefSeal && refRet
                    ? "允许封印该方法（写受保护实体存储字段 ⇒ 引用返回也不例外）" : "允许封印该方法");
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
            // 【20261225】EventObject 不是集合（混沌凋零 cwDefence 返回 java/util/EventObject 且整段写实体表；
            //   旧判据按 java/util/ 前缀误当“容器类返回值”拒封）。只对真正的容器/迭代器类型保守。
            if (t.startsWith("java/util/EventObject")) {
                return false;
            }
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
                + "｜" + TierAlign.line() + "（最近：" + lastNote + "）";
    }
}
