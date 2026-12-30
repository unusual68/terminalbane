package com.terminalbane.agent;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【20261224 · 容器/迭代器护栏】自动全返回（allReturnAuto）与结构全返回的通用数据面保护。
 *
 * <p><b>要治的病</b>：自动全返回把外部 mod 的集合/映射/迭代器实现类（含嵌套迭代器类）也按
 * “结构全返回”压平，{@code hasNext()Z/next()...} 恒返回 false/null → 某内容模组 的 MySet$1/MyLongSet$1/
 * MyQueue$1 迭代为空、实体映射收不进实体（某内容模组 刷不出来）；某实体模组 的 EntityLookup/EntityTickList
 * 子类（m_156822_/m_156814_）被压平 → 实体查找/追踪异常。容器协议名里的 add/remove/put/get/size/clear 早已有
 * 全局否决，但 hasNext/next/nextLong 等迭代器方法不在表内，且类级自动目标判定完全不看类层次。
 *
 * <p><b>判据（通用、不点名任何 mod/类）</b>：
 * <ul>
 *   <li>名字：类名（含外层类名）以集合/映射/迭代器/队列/条目等驼峰词结尾；</li>
 *   <li>层次：父类/接口是 JDK 集合/迭代器（java/util/**）、fastutil、Guava collect、EntityLookup/
 *       EntityTickList/EntitySectionStorage/ClassInstanceMultiMap 等数据面容器；</li>
 *   <li>方法：迭代器/集合读取方法名（hasNext/next/nextX/hasPrevious/previous/iterator/...）。</li>
 * </ul>
 * 名字判据对含攻击/防御/复活语义词的类让路（层次判据仍生效），保证“攻击/防御/复活目标”不被整类跳过。
 * 显式用户点名（sealClasses 用户意图 / structuralTargets / sealTargets 方法点名）不受本护栏限制。
 */
final class CollectionGuard {

    private CollectionGuard() {
    }

    /** 迭代器/集合读取方法名（小写）。已有 add/remove/put/get/size/clear 等由 BytecodeEditor.CONTAINER_PROTOCOL 全局否决。 */
    private static final Set<String> ITER_METHODS = new HashSet<String>(Arrays.asList(
            "hasnext", "next", "nextboolean", "nextbyte", "nextshort", "nextint", "nextlong",
            "nextfloat", "nextdouble", "nextchar", "nextindex", "nextelement", "nexttoken",
            "hasprevious", "previous", "previousindex", "hasmoreelements", "hasmoretokens",
            "foreachremaining", "tryadvance", "iterator", "listiterator", "spliterator",
            "getkey", "getvalue", "setvalue"));

    /** 类名驼峰后缀（区分大小写；避免 Asset/Offset 这类小写 set 误伤）。 */
    private static final String[] NAME_SUFFIXES = {
            "Map", "Set", "List", "Queue", "Deque", "Collection", "Iterator", "Iterable",
            "Enumeration", "Spliterator", "Entry", "Entries", "Stream", "Lookup", "TickList", "MultiMap"
    };

    /** 层次判据：数据面容器特征词（按内部名）。 */
    private static final String[] HIER_TOKENS = {
            "java/util/", "it/unimi/dsi/fastutil", "com/google/common/collect",
            "EntityLookup", "EntityTickList", "EntitySectionStorage", "ClassInstanceMultiMap",
            "MultiMap", "EntityGetter", "LevelEntityGetter"
    };

    /** 名字判据的攻击/防御/复活语义词（命中则名字判据让路，层次判据仍生效）。 */
    private static final String[] COMBAT_TOKENS = {
            "attack", "defen", "defence", "defense", "revive", "respawn", "kill", "damage",
            "hurt", "guard", "ward", "shield", "power", "ability", "combat"
    };

    /** 迭代器/集合读取方法名（小写）。 */
    static boolean isIterationMethod(String name) {
        return name != null && ITER_METHODS.contains(name.toLowerCase(Locale.ROOT));
    }

    /**
     * 这个类是不是集合/映射/迭代器/数据面容器实现（用于自动全返回跳过；显式点名不受限）。
     */
    static boolean isCollectionLike(String classSlash, byte[] bytes) {
        try {
            if (classSlash == null || classSlash.isEmpty()) {
                return false;
            }
            String simple = classSlash.substring(classSlash.lastIndexOf('/') + 1);
            String lowerSlash = classSlash.toLowerCase(Locale.ROOT);
            boolean combat = false;
            for (int i = 0; i < COMBAT_TOKENS.length; i++) {
                if (lowerSlash.indexOf(COMBAT_TOKENS[i]) >= 0) {
                    combat = true;
                    break;
                }
            }
            if (!combat && nameSaysCollection(simple)) {
                return true;
            }
            if (bytes == null || bytes.length < 32) {
                return false;
            }
            // 廉价字节预筛：常量池里没有任何数据面容器特征就不必 ASM 解析。
            boolean maybe = false;
            for (int i = 0; i < HIER_TOKENS.length; i++) {
                if (FastScan.containsAscii(bytes, HIER_TOKENS[i])) {
                    maybe = true;
                    break;
                }
            }
            if (!maybe) {
                for (int i = 0; i < NAME_SUFFIXES.length; i++) {
                    String suf = NAME_SUFFIXES[i];
                    // 接口/父类内部名形如 .../Iterator、.../Map、.../Set；只扫核心词（跳过 java/util/ 已在 HIER 里）
                    if (suf.length() >= 3 && FastScan.containsAscii(bytes, suf)) {
                        maybe = true;
                        break;
                    }
                }
            }
            if (!maybe) {
                return false;
            }
            final boolean[] hit = new boolean[1];
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visit(int version, int access, String name, String signature,
                                  String superName, String[] interfaces) {
                    if (collectionType(superName)) {
                        hit[0] = true;
                    }
                    if (interfaces != null) {
                        for (int i = 0; i < interfaces.length; i++) {
                            if (collectionType(interfaces[i])) {
                                hit[0] = true;
                            }
                        }
                    }
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return hit[0];
        } catch (Throwable t) {
            return false; // 判据异常 ⇒ 保守按非容器处理（避免整类误跳过）
        }
    }

    /** 类名（含外层类名，$ 分段）是否以集合/迭代器词结尾。 */
    private static boolean nameSaysCollection(String simple) {
        if (simple == null || simple.isEmpty()) {
            return false;
        }
        String[] segs = simple.split("\\$");
        for (int s = 0; s < segs.length; s++) {
            String seg = segs[s];
            if (seg == null || seg.isEmpty()) {
                continue;
            }
            for (int i = 0; i < NAME_SUFFIXES.length; i++) {
                if (seg.endsWith(NAME_SUFFIXES[i]) && seg.length() > NAME_SUFFIXES[i].length()) {
                    return true;
                }
            }
            String low = seg.toLowerCase(Locale.ROOT);
            if (low.length() > 4 && (low.endsWith("iterator") || low.endsWith("iterable")
                    || low.endsWith("collection") || low.endsWith("entries") || low.endsWith("entryset"))) {
                return true;
            }
        }
        return false;
    }

    /** 父类/接口内部名是否数据面容器类型。 */
    private static boolean collectionType(String internal) {
        if (internal == null || internal.isEmpty()) {
            return false;
        }
        for (int i = 0; i < HIER_TOKENS.length; i++) {
            if (internal.indexOf(HIER_TOKENS[i]) >= 0) {
                return true;
            }
        }
        String simple = internal.substring(internal.lastIndexOf('/') + 1);
        return nameSaysCollection(simple);
    }

    /**
     * 用户显式点名/目标：sealClasses 用户意图（配置/批准）、structuralTargets、点名方法（sealTargets）。
     * 自动写入的 sealClasses/sealTargets（CftShield/提案）不算用户意图，避免护栏被自己写的条目绕过。
     */
    static boolean isExplicitTarget(AgentConfig cfg, String classSlash, String method) {
        try {
            if (cfg == null || classSlash == null) {
                return false;
            }
            if (SealProvenance.isUserIntent(classSlash, cfg.sealClasses)) {
                return true;
            }
            if (cfg.structuralTargets != null) {
                for (int i = 0; i < cfg.structuralTargets.size(); i++) {
                    String t = cfg.structuralTargets.get(i);
                    if (t != null && !t.isEmpty() && NameMatch.structuralHit(classSlash, t)) {
                        return true;
                    }
                }
            }
            if (method != null && NameMatch.isNamedMethod(cfg, classSlash, method)) {
                // sealTargets 由用户配置/批准或 CftShield 精确写入；CftShield 只写 CFT 类方法，
                // 不会让集合类的 hasNext/next 变成“点名”。这里认点名即可。
                return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }
}
