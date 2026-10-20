package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【接手轮 · 2026-10-17 · 红队加固①】**按来源/伪装特征归类对手**——不依赖类名、不依赖包名清单。
 *
 * <p><b>要治的病</b>：2026-10-17 整两轮的实机教训——对手把自己的包命名成 {@code net.minecraft.FantasyBoundary.*}
 * （伪装成原版），代理类叫 {@code ProxyInt2ObjectMap}（名字里既没有 yukari 也没有 FantasyBoundary），
 * 于是我们"按名字点名"的规则**永远打不到它们**：日志里 `前缀数=0`、封印只封到 {@code Entity} 里的 1 个 handler，
 * 而目标 17/17 站着、还能清怪、还能反击。
 *
 * <p><b>做法</b>：{@link ClassOrigin#looksDisguised} 已经能识别"包名像框架、来源却是 mods/可写目录"。
 * 这里在那条判据命中时**顺手学一个"特征段"**：取框架前缀之后的第一个包段（如 {@code net/minecraft/FantasyBoundary/…}
 * ⇒ {@code FantasyBoundary}），把它并进 {@code structuralTargets}（那是**子串匹配**，见 BytecodeEditor 的结构全返回），
 * 于是**他们的整包类**都会走"结构全返回"（只打 void/boolean、跳过 init/register/spawn/loot/config 这类关键词方法）。
 *
 * <p><b>为什么用"结构全返回"而不是全封</b>：它是**结构判据**（返回值类型 + 关键词黑名单），不是方法名规则，
 * 所以对手改名/换包都不影响；而且只动 void/boolean 的"行为方法"，不碰初始化/注册/刷怪/掉落/配置 ⇒ 副作用面可控。
 *
 * <p><b>三件套</b>：开关 {@code learnOpponentJars}（是否学）/{@code opponentJarAllReturn}（学到后是否套用全返回）；
 * 台账：{@link ActionLedger} 记每个学到的特征段；逃生闸：把这两个键写 false，或清空 {@code structuralTargets}。
 * 已学到的特征段可用配置键 {@code opponentTokens=} 显式写死（下一局开局就生效，不必再等它露面）。
 */
public final class OpponentJars {

    private OpponentJars() {
    }

    /** 【审查 P0-3】显式写死的特征段（来自 `opponentTokens=`；热重载时会被重置，见 {@link #clearExplicit()}）。 */
    private static final Set<String> EXPLICIT = ConcurrentHashMap.newKeySet();
    /** 运行期学到的特征段（跨热重载保留）。 */
    private static final Set<String> LEARNED = ConcurrentHashMap.newKeySet();

    /** 框架包前缀之后**一定属于原版**的根段（这些不算"伪装特征"，否则会把整个原版当对手）。 */
    private static final Set<String> VANILLA_ROOTS = new HashSetOf(
            "world", "client", "server", "util", "network", "resources", "data", "commands", "core",
            "advancement", "gamerules", "locale", "nbt", "sounds", "stats", "tags", "worldgen",
            "crash", "gui", "screens", "entity", "level", "item", "block", "inventory", "recipe",
            "particle", "sound", "text", "physics", "math", "random", "profiling", "reporting",
            "selector", "shapes", "advancements", "api", "launch", "log", "tool", "file", "settings");
    /** 【审查 P0-3】**框架根段**：绝不能被学成"对手特征段"（否则一个伪装类就能把整个原版命名空间判成对手）。 */
    private static final Set<String> FRAMEWORK_ROOTS = new HashSetOf(
            "minecraft", "minecraftforge", "forge", "mojang", "fml", "cpw", "spongepowered", "objectweb",
            "asm", "jdksupport", "mixin", "modlauncher", "securejarhandler", "lwjgl", "brigadier");

    /** 小工具：构一个不可变 set（避免静态初始化顺序问题）。 */
    private static final class HashSetOf extends java.util.HashSet<String> {
        HashSetOf(String... keys) {
            for (String k : keys) {
                add(k);
            }
        }
    }

    /**
     * 从"伪装类"的内名里取特征段：{@code net/minecraft/FantasyBoundary/entity/…} ⇒ {@code FantasyBoundary}。
     *
     * @return 特征段；取不到（原版根段 / 段太短 / 非框架前缀）返回 null
     */
    public static String tokenOf(String slashName) {
        try {
            if (slashName == null || slashName.isEmpty()) {
                return null;
            }
            String[] p = slashName.split("/");
            if (p.length < 4) {   // 【审查 P2-13】必须取到"包段且有下级"（否则 net/minecraft/Proxy 会把类名当包段）
                return null;
            }
            // 框架前缀：net/minecraft/… 或 org/spongepowered/… 等（与 ClassOrigin.nameLooksLikeFramework 同口径）
            // ★只从 net/minecraft 学★：这是真实出现过的伪装形态（把包塞进原版命名空间）。
            //   org/spongepowered/… 这类**本身就是框架**，在它下面"学特征段"会把 `asm` 这种三字母
            //   当对手段 —— 而它是子串匹配，`asm` 会误伤一大片（实测浮现：tokenOf(…/spongepowered/asm/…)
            //   返回 "asm"）。所以框架本身一律不学。
            int base = 2;
            if (!("net".equals(p[0]) && "minecraft".equals(p[1]))) {
                return null;
            }
            if (p.length <= base) {
                return null;
            }
            String seg = p[base];
            String segLow = seg.toLowerCase(java.util.Locale.ROOT);
            // 【审查 P0-3】框架根段（minecraft/forge/mojang/fml/…）绝不能被学成对手特征段
            if (seg.length() < 4 || VANILLA_ROOTS.contains(segLow) || FRAMEWORK_ROOTS.contains(segLow)) {
                return null;
            }
            // 只接受"像包名的一段"（字母数字下划线；不含 $ 内部类）
            for (int i = 0; i < seg.length(); i++) {
                char c = seg.charAt(i);
                if (!(Character.isLetterOrDigit(c) || c == '_')) {
                    return null;
                }
            }
            return seg;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 学一个（幂等、有界、留痕）。 */
    public static void learn(String slashName, ProtectionDomain pd) {
        try {
            AgentConfig cfg = TBAgent.CFG;
            if (cfg == null || !cfg.learnOpponentJars) {
                return;
            }
            String tok = tokenOf(slashName);
            if (tok == null || LEARNED.contains(tok) || (LEARNED.size() + EXPLICIT.size()) >= 64) {
                return;
            }
            LEARNED.add(tok);
            String src = ClassOrigin.codeSource(pd);
            ActionLedger.record("opponentJar", "学到对手特征段「" + tok + "」｜来源=" + src
                    + "｜来源类=" + slashName.replace('/', '.'));
            AgentLog.warn("[接手轮 对手来源归类] 学到对手特征段「" + tok + "」← " + slashName.replace('/', '.')
                    + "（来源=" + src + "）⇒ 之后他们**整包类**都会走结构全返回");
        } catch (Throwable t) {
            AgentLog.count("silent:OpponentJars");
        }
    }

    /** 这个类名是否落在学到的对手特征段里（**子串匹配**；用于让他们的类"永远算命中"）。 */
    public static boolean matches(String slashName) {
        try {
            if (slashName == null) {
                return false;
            }
            // 【接手轮 · 2026-10-17 · 审查 P2-2】按**包段**匹配（原来整串 contains ⇒ `myfantasyboundary` 也会命中）。
            String low = slashName.toLowerCase(java.util.Locale.ROOT);
            String[] segs = low.split("/");
            // 【审查 P0-3】只比对**框架前缀之后**的段：`net/minecraft/**` 的前两段（以及其它框架根）
            //   永远不参与匹配 —— 否则一个被学到的 "minecraft" 会让**所有原版类**都算对手，
            //   进而让静默门/原版宿主闸/归属校验全部失效（对手可控的判据反转）。
            int from = 0;
            if (segs.length >= 2) {
                String a = segs[0];
                String b = segs[1];
                if (("net".equals(a) && "minecraft".equals(b)) || ("net".equals(a) && "minecraftforge".equals(b))
                        || ("com".equals(a) && "mojang".equals(b)) || ("org".equals(a) && "spongepowered".equals(b))
                        || ("org".equals(a) && "objectweb".equals(b)) || ("cpw".equals(a) && "mods".equals(b))) {
                    from = 2;
                }
            }
            java.util.Set<String> all = tokens();
            for (String t : all) {
                if (t == null || t.length() < 4) {
                    continue;
                }
                String tl = t.toLowerCase(java.util.Locale.ROOT);
                if (FRAMEWORK_ROOTS.contains(tl)) {
                    continue;   // 双保险：即使历史存进了框架段，也不参与匹配
                }
                for (int i = from; i < segs.length; i++) {
                    if (tl.equals(segs[i])) {
                        return true;
                    }
                }
            }
        } catch (Throwable t) {
            return false;
        }
        return false;
    }

    /** 全部特征段（显式 + 学到；只读视图）。 */
    public static Set<String> tokens() {
        try {
            Set<String> all = new java.util.HashSet<String>(EXPLICIT);
            all.addAll(LEARNED);
            return Collections.unmodifiableSet(all);
        } catch (Throwable t) {
            return Collections.emptySet();
        }
    }

    /** 清空**显式**特征段（热重载时调用：删掉配置里的 opponentTokens 就能真正关掉）。 */
    public static void clearExplicit() {
        try {
            EXPLICIT.clear();
        } catch (Throwable t) {
            AgentLog.count("silent:OpponentJars");
        }
    }

    /** 显式写入（配置键 opponentTokens 用；下一局开局即生效）。 */
    public static void addExplicit(String token) {
        try {
            // 【审查 P2-13】阈值与 matches 统一为 4，且拒绝原版根段（否则写 `minecraft` 会让所有原版引用都算对手）
            if (token == null || token.length() < 4) {
                return;
            }
            String low = token.toLowerCase(java.util.Locale.ROOT);
            if (VANILLA_ROOTS.contains(low) || "minecraft".equals(low) || "forge".equals(low)) {
                AgentLog.warn("[接手轮 对手来源归类] 拒绝把原版根段「" + token + "」当对手特征段");
                return;
            }
            if ((EXPLICIT.size() + LEARNED.size()) < 64) {
                EXPLICIT.add(token);
            }
        } catch (Throwable ignored) {
            AgentLog.count("silent:OpponentJars");
        }
    }

    /**
     * 把学到的特征段并进 {@code structuralTargets}，必要时把 {@code allReturnStructural} 打开。
     * 幂等；只在有新增时留痕。
     */
    public static void mergeInto(AgentConfig cfg) {
        try {
            java.util.Set<String> all = tokens();
            if (cfg == null || !cfg.opponentJarAllReturn || all.isEmpty()) {
                return;
            }
            int added = 0;
            for (String tok : all) {
                if (!cfg.structuralTargets.contains(tok) && cfg.structuralTargets.size() < 128) {
                    cfg.structuralTargets.add(tok);
                    added++;
                }
            }
            if (!cfg.allReturnStructural) {
                if (cfg.allReturnStructuralExplicit) {
                    // 【审查 P0-3】用户显式写了 false ⇒ **尊重**（原来这里强行打开，把 修423 要治的崩溃面请回来）
                    AgentLog.warn("[接手轮 对手来源归类] allReturnStructural 被显式设为 false ⇒ 不自动打开"
                            + "（对手整包的策略不生效；要启用请写 true）");
                } else {
                    cfg.allReturnStructural = true;   // 策略要求：学到的对手整包要能被"结构全返回"打到
                }
            }
            if (added > 0) {
                AgentLog.info("[接手轮 对手来源归类] 已把 " + added + " 个特征段并入 structuralTargets（全返回="
                        + cfg.allReturnStructural + "）⇒ 对手整包的 void/boolean 行为方法将被恒返回默认值");
            }
        } catch (Throwable t) {
            AgentLog.count("silent:OpponentJars");
        }
    }
}
