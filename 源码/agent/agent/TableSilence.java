package com.terminalbane.agent;

import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 【修300 · All-return 接线（B 路线：低风险）】对手「守卫 / 表对象」自动哑火。
 *
 * <p>思路：**不点名任何对手** —— 只用客观形状判据（来源 + 类名形状）找类，然后把它们交给现成的
 * 「类级封印」管线（{@code AgentConfig.sealClasses} ＋ {@link TBAgent#retrofitClassesByNames}）：
 * 命中的类，其**非构造方法**（{@code <init>}/{@code <clinit>} 不动，JVM 契约不破）全部改成「恒返回默认值」。
 *
 * <p>⇒ 对手那些 {@code Safe*} / {@code Protected*} / {@code *Guard*} 的表对象，天生就是**空表**
 * （{@code get} → null、{@code size} → 0、{@code contains} → false），它的保护/缓存逻辑自然空转；
 * 而不会出现「类型不存在」的 CCE / 网络序列化崩溃 —— 这正是它与高风险 A 路线
 * （换对手**实体**的类 ⇒ 被 checkcast/instanceof/EntityType 反查撕碎）的本质区别。
 *
 * <p>判据（白名单式，双层）：
 * <ul>
 *   <li>①来源：{@link ClassOrigin} 判定为第三方可写目录（/mods 等），且非框架、非原版、非我方；</li>
 *   <li>②形状：类名**同时**含「守卫词」与「容器词」（如 safe+map、protected+cache、guard+table）。</li>
 * </ul>
 *
 * <p>安全护栏：命中数超过阈值 ⇒ **只记账不改写**（判据可能写宽了，宁可不生效也不误伤一片）。
 *
 * <p>开关：properties 里 {@code tableSilence=false} 即整项关闭。
 *
 * <p>诚实边界：这是**进攻性**动作（作用于第三方对象）。失败模式是「对手行为退化 / 对手自己崩」，
 * 不存在「我方类型契约被破坏」这一类（我们不碰任何实体、不碰我方类）。
 */
public final class TableSilence {

    /** 守卫词（内置默认）：安全 / 保护 / 克隆 / 副本 / 镜像语义。 */
    static final String[] GUARD_DEFAULT = {
            "safe", "protect", "guard", "shield", "seal", "clone", "copy", "twin", "mirror", "backup", "fallback"
    };

    /** 容器词（内置默认）：表 / 缓存 / 数据 / 集合语义。 */
    static final String[] BOX_DEFAULT = {
            "map", "table", "cache", "set", "list", "buffer", "holder", "store", "data", "struct", "pool",
            "queue", "stack", "array", "index", "lookup", "cooldown", "effect", "states", "attr", "nbt", "tag",
            "sheet", "registry"
    };

    private TableSilence() {
    }

    /** 启动时调用一次：扫已加载类 → 命中者加入类级封印白名单（对后续新加载的类自动生效）＋补课 retransform。 */
    public static void run(AgentConfig cfg) {
        try {
            Instrumentation inst = TBAgent.instRef();
            if (inst == null) {
                return;
            }
            if (!cfg.tableSilence) {
                AgentLog.info("[修300 表哑火] 开关关闭（tableSilence=false）—— 本轮不动任何类");
                return;
            }
            String[] guards = words(cfg.tableSilenceGuardWords, GUARD_DEFAULT);
            String[] boxes = words(cfg.tableSilenceBoxWords, BOX_DEFAULT);

            Class<?>[] all = inst.getAllLoadedClasses();
            List<String> hits = new ArrayList<String>();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive() || c.isInterface() || c.isEnum() || c.isAnnotation()) {
                    continue;
                }
                if (c.getClassLoader() == null) {
                    continue; // bootstrap：原版 / JDK，绝不动
                }
                if (IsolationCopies.isCopy(c)) {   // 【CR85z】副本是我们自己的校验产物，不是"对手的表"
                    continue;
                }
                String dot = c.getName();
                if (!isCandidate(dot, guards, boxes)) {
                    continue;
                }
                if (!isThirdParty(c)) {
                    continue; // 只动第三方（/mods 或可写目录）—— 铁律：来源判定，不写名单
                }
                String slash = dot.replace('.', '/');
                if (!hits.contains(slash)) {
                    hits.add(slash);
                }
            }

            if (hits.isEmpty()) {
                AgentLog.infoOnce("noHit300", "[修300 表哑火] 已加载类里未命中「守卫 / 表」形状（0 个）");
                return;
            }
            if (hits.size() > cfg.tableSilenceMax) {
                AgentLog.warn("[修300 表哑火] 命中 " + hits.size() + " 个 > 阈值 " + cfg.tableSilenceMax
                        + " ⇒ 判据可能过宽，本轮**只记账不改写**：" + hits);
                return;
            }

            // ① 加入「类级封印」白名单 ⇒ 对**后续新加载**的同类（transform 时命中 sealClasses）自动生效
            //    【修370】先过通用封印闸门：注册/初始化/配置/胶水类、实体类**不许整类封印**
            //    （此处只有类名、没有字节，所以只能用闸门的①/②条判据）
            for (int i = 0; i < hits.size(); i++) {
                String g370 = SealGate.block(hits.get(i), null);
                if (g370 != null) {
                    AgentLog.detail("sealGate", "跳过整类封印：" + hits.get(i).replace('/', '.') + " ← " + g370);
                    continue;
                }
                if (!cfg.sealClasses.contains(hits.get(i))) {
                    SealProvenance.noteAuto(hits.get(i), "表哑火");   // 【修650】自动判据 ⇒ 不算用户意图
                    cfg.sealClasses.add(hits.get(i));
                }
            }
            // ② 已加载的类补课（入口自带 TCCL 修正；单次上限 16 ⇒ 分批）
            int ok = 0;
            for (int from = 0; from < hits.size(); from += 16) {
                List<String> batch = hits.subList(from, Math.min(from + 16, hits.size()));
                ok += TBAgent.retrofitClassesByNames(batch);
            }
            AgentLog.info("[修300 表哑火] 命中 " + hits.size() + " 个「守卫 / 表」类 → 已哑火 " + ok
                    + " 个（判据 = 第三方来源 × 形状[守卫词+容器词]，**不点名任何对手**）");
            for (int i = 0; i < hits.size(); i++) {
                AgentLog.detail("tableSilence", " · " + hits.get(i).replace('/', '.') + " → 非构造方法恒返回默认值");
            }
        } catch (Throwable t) {
            ErrWatch.report("tableSilence", t);
        }
    }

    /** 【修329】类加载即判（instant）：对**正在加载的第三方类**跑同一套「守卫词 × 容器词」判据，
     *  命中 ⇒ 返回原因（调用方把它加入 {@code sealClasses} ⇒ **本次 transform 即生效**）。
     *
     *  <p>为什么必须加这条：{@link #run(AgentConfig)} 只在**启动时**扫“已加载类”，而对手的守卫 / 表类
     *  往往**世界期才加载** ⇒ 实机日志一直是
     *  {@code [修300 表哑火] 已加载类里未命中「守卫 / 表」形状（0 个）}（那条链等于没工作）。
     *  判据与启动扫描**完全同口径**（复用 {@link #isCandidate}），不新增词、不点名任何对手。
     *  <p>注意：这里只用**类名字形**（字节参数字段保留给将来加形状证据，当前不使用），
     *  来源判定由调用方（BaneTransformer 已判 fromMods / fromWritable）保证。
     */
    public static String instantReason(String className, byte[] bytes) {
        try {
            if (className == null || className.length() == 0) {
                return null;
            }
            String dot = className.replace('/', '.');
            if (!isCandidate(dot, GUARD_DEFAULT, BOX_DEFAULT)) {
                return null;
            }
            return "守卫词 × 容器词（类名字形）";
        } catch (Throwable t) {
            return null;
        }
    }

    /** 形状判据：同时含「守卫词」与「容器词」（**只看简单类名**）；我方 / 框架 / 非包名一律排除。 */
    static boolean isCandidate(String dot, String[] guards, String[] boxes) {
        if (dot == null || dot.indexOf('.') <= 0) {
            return false;
        }
        String n = dot.toLowerCase(Locale.ROOT);
        if (n.contains("terminalbane")) {
            return false; // 我方（mod / agent / hook 桥）绝不动
        }
        if (ClassOrigin.nameLooksLikeFramework(n.replace('.', '/'))) {
            return false; // 原版 / Forge / JDK / 常见框架
        }
        // 【修369】①形状词只看**简单类名**（包名常自带守卫/容器词 ⇒ 整个包中招，与修326 同款坑）
        String simple = simpleNameOf(n);
        // 【修369】②「真·数据结构」保护：简单类名以 **JDK 具体集合类名**结尾（ProtectedArrayList / SafeHashMap…）
        //   ⇒ 它多半就是「直接继承 JDK 集合」的普通容器；整类封印会让 get()/iterator() 返 null ⇒ 调用者 NPE ⇒ 整局崩。
        //   宁可少封一个表，也不给对手一个「把我方拖崩」的机会。
        if (looksLikeRealCollection(simple)) {
            return false;
        }
        return containsAny(simple, guards) && containsAny(simple, boxes);
    }

    /** 【修369】简单类名（小写点号名最后一段）。 */
    static String simpleNameOf(String lowerDot) {
        try {
            int i = lowerDot.lastIndexOf('.');
            return i < 0 ? lowerDot : lowerDot.substring(i + 1);
        } catch (Throwable ignored) {
            return lowerDot == null ? "" : lowerDot;
        }
    }

    /** 【修369】JDK 具体集合类名（尾匹配）：直接继承它们的类视为普通数据结构，不做整类封印。 */
    static final String[] REAL_COLLECTION_TAILS = {
            "arraylist", "hashmap", "hashset", "linkedlist", "linkedhashmap", "linkedhashset",
            "treemap", "treeset", "concurrenthashmap", "arraydeque", "vector", "stack", "hashtable"
    };

    /** 【修369】是否「直接继承 JDK 集合」的真数据结构。 */
    static boolean looksLikeRealCollection(String lowerSimple) {
        try {
            for (int i = 0; i < REAL_COLLECTION_TAILS.length; i++) {
                String w = REAL_COLLECTION_TAILS[i];
                if (w != null && w.length() > 0 && lowerSimple.endsWith(w)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean containsAny(String n, String[] words) {
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            if (w != null && w.length() >= 3 && n.contains(w)) {
                return true;
            }
        }
        return false;
    }

    /** 来源判据：/mods（铁证）或可写目录 ⇒ 第三方 jar。 */
    static boolean isThirdParty(Class<?> c) {
        try {
            if (c == null) {
                return false;
            }
            java.security.ProtectionDomain pd = c.getProtectionDomain();
            if (pd == null || AllyMods.isAllySource(pd)) {
                return false;
            }
            return ClassOrigin.fromMods(pd) || ClassOrigin.fromWritable(pd);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 词表：配置里给了就用配置的（逗号分隔），否则用内置默认。 */
    static String[] words(String configured, String[] def) {
        if (configured == null || configured.trim().isEmpty()) {
            return def;
        }
        String[] parts = configured.split(",");
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < parts.length; i++) {
            String s = parts[i].trim().toLowerCase(Locale.ROOT);
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out.isEmpty() ? def : out.toArray(new String[0]);
    }
}
