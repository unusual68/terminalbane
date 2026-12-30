package com.terminalbane.agent;

import java.security.ProtectionDomain;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 【全返回 · 打开即生效】外部模组类自动目标判定与已改写台账。
 *
 * <p>借鉴通用做法 的“激活即全局 retransform + 未来类加载守卫”，也学
 * 外部实现 某外部实现 的“开关变化立即 refresh/retransform 已加载类”：
 * 用户打开全返回后不再需要先攻击一次，agent 直接把 {@code /mods/} 下的外部模组类纳入
 * 结构全返回。
 *
 * <p>边界：
 * <ul>
 *   <li>只匹配来源确为 {@code /mods/} 的外部类；我方、原版、Forge、JDK/库、盟友、对练靶一律不碰；</li>
 *   <li>Mixin/MixinExtras/配置插件等加载期基建一律跳过（{@link BaneTransformer#isMixinInfra}），
 *       避免把整套 Mixin 压空；</li>
 *   <li>共享渲染/模型/容器类沿用 {@link RenderClassGuard}/{@link SealGate}/{@link CollectionGuard} 护栏；</li>
 *   <li>真正方法级的禁封名、引用返回、容器协议、反指纹等保护仍由 {@link BytecodeEditor} 负责。</li>
 * </ul>
 */
final class AllReturnAuto {

    private AllReturnAuto() {
    }

    /** 已被自动全返回实际改写过的类（斜杠名）；关闭时按这份台账恢复原字节。 */
    static final Set<String> APPLIED = ConcurrentHashMap.newKeySet();

    /** 【20261224】因“注册/初始化事件形状”被自动全返回安全闸跳过的类（诊断计数）。 */
    static final java.util.concurrent.atomic.AtomicLong SKIPPED_REG =
            new java.util.concurrent.atomic.AtomicLong();

    /** 【20261227】因“共享基础设施/公共 API/渲染栈”包结构被自动全返回跳过的类（诊断计数）。 */
    static final java.util.concurrent.atomic.AtomicLong SKIPPED_INFRA =
            new java.util.concurrent.atomic.AtomicLong();

    /** 台账上限（防止异常情况下无限增长；正常外部模组类远小于此值）。 */
    static final int APPLIED_MAX = 60000;

    // 不按 jar 文件名或第三方包名做兼容特判；渲染/容器护栏使用下方结构判据。

    /**
     * 这个类是不是“外部模组自动全返回”的目标。
     *
     * <p>本方法必须在 ClassFileTransformer 里安全调用：只用名字 / ProtectionDomain / 字节包含，
     * 不做 Class.forName、不加载游戏类。
     */
    static boolean eligible(AgentConfig cfg, String classSlash, ProtectionDomain pd, boolean ourN, byte[] bytes) {
        try {
            if (cfg == null || !cfg.allReturnAuto || classSlash == null || classSlash.isEmpty() || ourN) {
                return false;
            }
            // 【20261225】激活闸：磁盘持久化的 allReturnAuto=true 在 mod 调 applyAllReturnAuto(true) 前不生效
            if (!TBAgent.allReturnArmed()) {
                return false;
            }
            // 【20261227 热修】Mixin/MixinExtras/配置插件等加载期基建一律不被自动全返回压平
            //   （否则整套 Mixin 失效，游戏可能在进入世界或渲染字体/UI 时崩溃/花屏）。
            if (BaneTransformer.isMixinInfra(classSlash)) {
                return false;
            }
            // 【20261227】共享基础设施/公共 API/渲染栈包一律不做“自动全返回”（显式点名/结构目标不受此限）：
            //   全返回自动压平这类公共入口，会把依赖它们的正常渲染/配置调用一起打断
            //   （20:41 实机：开启 28 秒即压平一组渲染/工具 API，随后出现 NPE/大面积掉帧）。
            //   判据只看包结构（api/render/shader/texture/vertex/asm 等通用段），不点名任何模组。
            if (isSharedInfraPackage(classSlash)) {
                SKIPPED_INFRA.incrementAndGet();
                return false;
            }
            String lower = classSlash.replace('.', '/').toLowerCase(Locale.ROOT);
            if (BaneTransformer.isLibraryPackage(lower.replace('/', '.'))) {
                return false;
            }
            if (!ClassOrigin.fromMods(pd)) {
                return false;
            }
            if (AllyMods.isAlly(classSlash, pd)) {
                return false;
            }
            // 【20261225 · 抖动】实体类由 EntityGuard 在方法级兜底拒绝；旧实现仍让自动全返回逐方法扫
            //   277 个方法（实测 某实体模组实体 一次 875ms STW）⇒ 提前跳过，省掉整类扫描与误封。
            if (bytes != null && EntityGuard.isEntityBytes(bytes)) {
                return false;
            }
            // 【20261223】全局软空壳（structuralMode=ALL）要覆盖“已点名对手/当前在案目标”——
            //   旧逻辑排除 DrillTargets，导致 00:41 实测软空壳只压了 blockforge/某实体模组 等内容 mod，
            //   唯独跳过 net.某外部实现.某实体模组（真正在打的目标）；只在 ALL 模式下放开该排除。
            boolean softAll = "ALL".equalsIgnoreCase(cfg.structuralMode == null ? "" : cfg.structuralMode.trim());
            if (!softAll && (DrillTargets.isDrill(classSlash) || DrillTargets.matches(classSlash))) {
                return false;
            }
            // 自动全返回永远跳过共享渲染/模型类：哪怕用户把 sharedRenderClassSeal 关了（那是给
            // 显式点名封印用的口子），也不拿整库/渲染类去赌开局不崩。
            if (RenderClassGuard.isSharedRenderClass(classSlash, bytes)) {
                return false;
            }
            // 【20261224 修 · 真终端放出崩溃】注册/初始化事件类与合成事件注册包装不得被软空壳压平：
            //   EntityAttributeCreationEvent 处理器被压平 ⇒ Forge 报 "has no attributes" ⇒ 放出实体 NPE 崩。
            String autoGuard = SealGate.autoReturnGuard(classSlash, bytes);
            if (autoGuard != null) {
                SKIPPED_REG.incrementAndGet();
                return false;
            }
            // 【20261224 · 容器/迭代器护栏】集合/映射/迭代器/数据面容器实现类（含其嵌套迭代器类）不做自动全返回：
            //   某内容模组 MySet\$1/MyLongSet\$1/MyQueue\$1 的 hasNext/nextLong 被压平 ⇒ 实体映射迭代为空（某内容模组 放不出来）；
            //   某实体模组 EntityLookup/EntityTickList 子类亦然。显式用户点名/structuralTargets 目标不受限。
            if (CollectionGuard.isCollectionLike(classSlash, bytes)
                    && !CollectionGuard.isExplicitTarget(cfg, classSlash, null)) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            // 判据异常 ⇒ 保守不碰
            return false;
        }
    }

    /**
     * 【20261227】共享基础设施/公共 API/渲染栈包：自动全返回必须跳过（显式点名目标不受此限）。
     * <p>只看包结构（通用段名），不点名任何第三方模组；这些包常被其它模组/原版渲染/加载期共用，
     * 压平后症状往往是“调用方 NPE / 画面异常 / 帧率骤降”，而不是被压平者本身报错。
     */
    static boolean isSharedInfraPackage(String classSlash) {
        try {
            if (classSlash == null || classSlash.isEmpty()) {
                return false;
            }
            String s = "/" + classSlash.replace('.', '/').toLowerCase(Locale.ROOT) + "/";
            return s.contains("/api/") || s.contains("/render/") || s.contains("/renderer/")
                    || s.contains("/rendering/") || s.contains("/shader/") || s.contains("/shaders/")
                    || s.contains("/texture/") || s.contains("/textures/") || s.contains("/vertex/")
                    || s.contains("/asm/") || s.contains("/mixin/");
        } catch (Throwable t) {
            return true;   // 判不出来时保守不压平
        }
    }

    /** 记录一个被自动全返回实际改写过方法的类（关闭时按它恢复）。 */
    static void noteApplied(String classSlash) {
        try {
            if (classSlash == null) {
                return;
            }
            // 【20261225】隐藏类按归一化基类名入账（pkg/Cls/0x…、pkg/Cls+0x… ⇒ pkg/Cls），
            //   这样关闭时能按基类名找回隐藏类实例（重转换后名字可能已变 +0x）。
            String key = HiddenAccess.isHiddenName(classSlash) ? HiddenAccess.toSlashBase(classSlash) : classSlash;
            if (key != null && APPLIED.size() < APPLIED_MAX) {
                APPLIED.add(key);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 【20261225】这个类（原始名或归一化基类名，兼容 /0x、+0x、.0x）是否在自动改写台账里。 */
    static boolean isApplied(String slashOrRaw) {
        try {
            if (slashOrRaw == null) {
                return false;
            }
            if (APPLIED.contains(slashOrRaw)) {
                return true;
            }
            String base = HiddenAccess.toSlashBase(slashOrRaw);
            if (base != null && APPLIED.contains(base)) {
                return true;
            }
            String stripped = HiddenAccess.stripHiddenSuffix(slashOrRaw);
            return stripped != null && APPLIED.contains(stripped);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 清空台账（关闭恢复完成后调用）。 */
    static void clearApplied() {
        try {
            APPLIED.clear();
        } catch (Throwable ignored) {
        }
    }

    /** 给日志/配置审计用的一行摘要。 */
    static String summary() {
        return "自动外部全返回已改写=" + APPLIED.size() + " 类｜注册/事件形状跳过=" + SKIPPED_REG.get()
                + "｜共享基建跳过=" + SKIPPED_INFRA.get();
    }
}
