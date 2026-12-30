package com.terminalbane.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【修626-AM · 2026-10-11】**按字节指纹追封"改名的新类"**（对手换类名/换包名也不放过）。
 *
 * <p><b>要治的病</b>：我们的封印是按**类名/包名**点名的（`sealClasses`、点名对手、类型按住），
 * 于是对手只要"**每次重生生成一个等价的新类**"（匿名类/变体类/换包名）就全躲过了。
 *
 * <p><b>做法（形状指纹，不靠名字）**：我们每整类封印一个对手的类，就把**被封的方法名集合**记下来
 * （例如 {@code checkExternalStatus / killExternalEnemy / killAllEn / restoreProxy / …}）——那正是它"恢复机"的
 * **行为形状**。此后**任何**新出现的类，只要它的方法名与某个已记指纹**重合 ≥2 个独特名**，
 * 就判定为"同一个东西换了个名字" ⇒ **当场当目标封掉**（不需要任何名单）。
 *
 * <p>另外支持配置 {@code fingerprintTokens}（逗号分隔）作为人工种子。
 */
final class Fingerprints {

    /** 已记录的方法名集合（每个来源类一组）。 */
    private static final List<Set<String>> SETS = new ArrayList<Set<String>>();
    /** 全部方法名并集（快速预筛）。 */
    private static final Set<String> ALL = ConcurrentHashMap.newKeySet();
    private static final Set<String> TOKENS = ConcurrentHashMap.newKeySet();
    public static final AtomicLong RECORDED = new AtomicLong();
    public static final AtomicLong HITS = new AtomicLong();
    /** 【修626-BA】因"不是对手类/太小"而跳过的次数（性能自证）。 */
    public static final AtomicLong SKIPPED = new AtomicLong();
    private static volatile String lastNote = "无";
    private static final int MAX_SETS = 64;

    private Fingerprints() {
    }

    /** 载入人工种子（配置项）。 */
    static void seed(AgentConfig cfg) {
        try {
            if (cfg == null || cfg.fingerprintTokens == null || cfg.fingerprintTokens.length() == 0) {
                return;
            }
            String[] parts = cfg.fingerprintTokens.split("[,;\\s]+");
            for (int i = 0; i < parts.length; i++) {
                if (parts[i] != null && parts[i].trim().length() >= 4) {
                    TOKENS.add(parts[i].trim());
                    ALL.add(parts[i].trim());
                }
            }
            AgentLog.info("[修626-AM 指纹追封] 人工种子 " + TOKENS.size() + " 条");
        } catch (Throwable ignored) {
        }
    }

    /** 记下一组"被封的方法名"（来自整类封印/前缀封印的留痕）。 */
    static void record(List<String> sealedNames) {
        try {
            if (sealedNames == null || sealedNames.isEmpty()) {
                return;
            }
            Set<String> set = new LinkedHashSet<String>();
            for (String n : sealedNames) {
                String v = n == null ? "" : n.trim();
                // 【20261227】全返回**自动**目标（via="全返回(自动):<class>"）的封名**不进指纹**：
                //   它封的是自动选中的第三方 API 类（方法名都是普通 API 形状），记进指纹会把
                //   其它同库类的普通 API 名当成“对手形状”误封（20:41 实机：开启全返回 28 秒，
                //   20:41:33 起指纹误封一批渲染/事件类，20:42:43 连通用数学库都命中）。
                //   显式点名/前缀/混入等**用户意图**的封印仍照常记。
                if (v.startsWith("全返回(自动):")) {
                    continue;
                }
                // 【审查 P1-10】记录格式可能是 `via + " " + name`（前缀:/兜底:/全返回:/mixin:/点名:）
                //   旧代码只剥 `整类:` ⇒ 指纹集合装的是整串垃圾，对前缀/兜底/全返回/mixin 封印完全不学习。
                //   这里按**最后一个空格**取方法名；`整类: com.x.Y` 也顺带覆盖。
                if (v.startsWith("整类:")) {
                    v = v.substring(3).trim();
                } else {
                    int sp = v.lastIndexOf(' ');
                    if (sp > 0 && sp < v.length() - 1) {
                        v = v.substring(sp + 1).trim();
                    }
                }
                int paren = v.indexOf('(');
                if (paren > 0) {
                    v = v.substring(0, paren);
                }
                if (distinctive(v)) {
                    set.add(v);
                    ALL.add(v);
                }
            }
            if (set.size() >= 2) {
                synchronized (SETS) {
                    if (SETS.size() >= MAX_SETS) {
                        SETS.remove(0);
                    }
                    SETS.add(set);
                }
                RECORDED.incrementAndGet();
                lastNote = "记下 " + set.size() + " 个方法名（累计 " + RECORDED.get() + " 组）";
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【修1102 · 审查 P1-10】原版/通用方法名黑名单。
     *  <p>背景：指纹只比"方法名"，而任何实体类都有 {@code getHealth}/{@code setHealth}/{@code isAlive}…
     *  ⇒ 一个正常 mod 的实体只要与某组指纹重合 2 个通用名就会被判"改名新类"。
     *  这里把 MC 通用方法与 Object/集合约定名排掉，只留**对手特有**的名字（{@code killExternalStatus} 这类）——
     *  形状指纹才真的在比"行为形状"，而不是在比"它是不是实体"。 */
    private static final Set<String> COMMON = new java.util.HashSet<String>(java.util.Arrays.asList(
            "getHealth", "setHealth", "getMaxHealth", "setMaxHealth", "isAlive", "isDeadOrDying",
            "heal", "hurt", "die", "kill", "remove", "setRemoved", "isRemoved", "discard",
            "tick", "aiStep", "baseTick", "travel", "push", "doPush", "setPos", "getPos",
            "getX", "getY", "getZ", "setPosRaw", "moveTo", "absMoveTo", "teleportTo",
            "isInvulnerable", "setInvulnerable", "isInvulnerableTo", "canBeCollidedWith",
            "isPickable", "shouldRender", "shouldRenderAtSqrDistance", "getName", "getDisplayName",
            "readAdditionalSaveData", "addAdditionalSaveData", "defineSynchedData",
            "getEyeHeight", "getDimensions", "canChangeDimensions", "isPushable", "isSpectator",
            "isCreative", "isFood", "getFoodData", "getAttribute", "getAttributes",
            "onRemovedFromWorld", "onAddedToWorld", "setLevel", "level", "getType", "getUUID",
            "getStringUUID", "blockPosition", "position", "getBoundingBox", "getBbWidth",
            "getBbHeight", "isInWater", "isInLava", "fireImmune", "canBreatheUnderwater",
            "isEffectiveAi", "getBrain", "getNavigation", "getLookControl", "getMoveControl",
            "getSensing", "getTarget", "setTarget", "getLastHurtByMob", "setLastHurtByMob",
            "render", "toString", "hashCode", "equals", "clone", "finalize", "main", "run", "call"));

    private static boolean distinctive(String v) {
        if (v == null || v.length() < 6) {
            return false;
        }
        String p = v.toLowerCase(Locale.ROOT);
        if (p.equals("<init>") || p.equals("<clinit>") || p.startsWith("lambda$")
                || p.startsWith("m_") && p.length() < 8) {
            return false;
        }
        // 【修1102】通用名不算"形状"（大小写敏感：MC 用驼峰）
        return !COMMON.contains(v);
    }

    /** 这个类是不是"同一个东西换了名字"（方法名重合 ≥2 个独特名）。 */
    static boolean matches(String className, byte[] bytes) {
        try {
            if (bytes == null || bytes.length == 0 || ALL.isEmpty()) {
                return false;
            }
            // 【修626-BA · 性能】★加门★：指纹是给"对手 mod 的类"用的 ⇒
            //   ① 框架/原版类直接跳过（`net/minecraft/`、`java/`、`cpw/`… 这些不是对手的"改名新类"）；
            //   ② 太小的类（<256B）不可能承载一族 handler。
            //   实测不加门时：0.234 ms/类 × 4 万类 ≈ 9 秒（都是我这几轮引入的开销）。
            try {
                // 【20261227】框架/通用库根（ClassOrigin）与既有框架判据（CallFix，含 javassist 等库）
                //   一律跳过：它们不是“对手换名的新类”，不能按方法名指纹追封。
                if (className == null || ClassOrigin.nameLooksLikeFramework(className)
                        || CallFix.isFrameworkClass(className)) {
                    SKIPPED.incrementAndGet();
                    return false;
                }
                // 【P0-2026-10-30 实机】自家类绝不能被"指纹追封"当成改名对手：
                //   本局 `com.terminalbane.core.MetaSwitches` 被判成"改名的新类"（a1933.log:489），
                //   只靠 proposeOnly 侥幸拦住。protectSelf 在 修626-AM 这条路上必须自己判。
                if (OursNamespace.isOursName(className)) {
                    SKIPPED.incrementAndGet();
                    return false;
                }
            } catch (Throwable ignored) {
            }
            if (bytes.length < 256) {
                SKIPPED.incrementAndGet();
                return false;
            }
            List<String> names = methodNames(bytes);
            if (names.size() < 2) {
                return false;
            }
            int best = 0;
            Set<String> bestSet = null;
            synchronized (SETS) {
                for (Set<String> set : SETS) {
                    int hit = 0;
                    for (String n : names) {
                        if (set.contains(n)) {
                            hit++;
                        }
                    }
                    if (hit > best) {
                        best = hit;
                        bestSet = set;
                    }
                }
            }
            // 人工种子：命中 2 个即算
            int tok = 0;
            for (String n : names) {
                if (TOKENS.contains(n)) {
                    tok++;
                }
            }
            // 【修1102 · 审查 P1-10】阈值收紧：不只要求"重合 ≥2"，还要求
            //   **重合占该类方法数 ≥25%**（大类的偶然重合不再算）。
            //   人工种子保持"命中 2 个即算"（那是用户明确点名的词）。
            boolean shapeHit = best >= 2 && best * 4 >= names.size();
            if (shapeHit || tok >= 2) {
                HITS.incrementAndGet();
                lastNote = className.replace('/', '.') + " ⇒ 指纹命中 " + Math.max(best, tok) + " 个方法名"
                        + (shapeHit ? "（占该类 " + (best * 100 / Math.max(1, names.size())) + "%）" : "")
                        + (bestSet == null ? "（人工种子）" : "");
                AgentLog.warn("[修626-AM 指纹追封] " + className.replace('/', '.')
                        + " 的方法形状与我方已封对手类重合 " + Math.max(best, tok)
                        + " 个 ⇒ 判定为「改名的新类」⇒ 当场按封印目标处理");
                ActionLedger.record("fingerprintSeal", className.replace('/', '.')
                        + "｜形状命中 " + Math.max(best, tok) + " 个方法名｜" + lastNote);
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static List<String> methodNames(byte[] bytes) {
        final List<String> out = new ArrayList<String>();
        try {
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    if (distinctive(name)) {
                        out.add(name);
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (Throwable ignored) {
        }
        return out;
    }

    static String summary() {
        return "指纹追封=命中" + HITS.get() + "/记" + RECORDED.get() + "组/跳过" + SKIPPED.get()
                + "（最近：" + lastNote + "）";
    }
}
