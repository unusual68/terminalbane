package com.terminalbane.agent;

import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 【修304/305 · 对手 coremod 补丁器整体旁路】—— 一刀掐掉「拔别人 mixin ＋ 造假活 ＋ 插渲染钩 ＋ 插服务端钩」。
 *
 * <p>定因（CFR 反编译实锤，othermod-0.3.5.3 的 {@code coremod} 包）：
 * <ul>
 *   <li>{@code GetHealthPatcherClassVisitor}（extends ClassVisitor）改 {@code LivingEntity} 的
 *       {@code m_21223_}/{@code m_6084_}/{@code m_21224_}（getHealth / isAlive / isDeadOrDying）；</li>
 *   <li>{@code GetHealthPatcherMethodVisitor}／{@code IsAlivePatcherMethodVisitor}（extends MethodVisitor）
 *       往 RETURN 前插 {@code HealthManager._a/_b} ⇒ 返回**假血量 / 假 isAlive**；</li>
 *   <li>{@code OmniMobsClassVisitor} 改 {@code MinecraftServer.m_5705_} 与 {@code LevelRenderer.m_109599_}（renderLevel）；</li>
 *   <li>{@code MinecraftServerMethodVisitor} 在 {@code ForgeEventFactory.onPreServerTick} 后插 {@code CoreModHooks.tickServer()}；</li>
 *   <li>{@code PreventMixinsClassVisitor}＋{@code MixinRemoverMethodVisitor}：**拔别人的 mixin 注入**。</li>
 * </ul>
 *
 * <p>刀法：把**第三方的「纯 ASM 补丁器」类**（父链含 {@code ClassVisitor}/{@code MethodVisitor}/{@code *Remapper}）
 * 交给现成的「类级封印」管线（{@code cfg.sealClasses} ＋ {@link TBAgent#retrofitClassesByNames}）⇒ 它所有非构造方法
 * 恒返回默认值 ⇒ {@code visitMethod}/{@code visit} 返回 null ⇒ **ASM 规范里 null = 跳过** ⇒ 补丁不再插入。
 *
 * <p>判据（客观、不点名）：①来源第三方；②父链含 ASM visitor/remapper 形状；③默认只掐**高危**（从该类的 jar 字节里
 * 扫到 health/isAlive/isDeadOrDying/hurt/die/mixin-remover/renderLevel/dispatchRenderStage/onPreServerTick 等关键词）；
 * {@code patcherSilenceAll=true} 则所有第三方 ASM 补丁器一律哑火。
 *
 * <p>配套链路（闭环）：补丁器哑火 ⇒ **之后**加载的类不再被污染；**已被污染**的原版类由既有「主动反注入·字节码还原」
 * （修12：每 30 秒校准原版关键类）恢复 ⇒ 污染不会回来（coremod 只在类加载时改一次）。
 *
 * <p>安全护栏：命中数超阈值 ⇒ 只记账不改写；读不到 jar 字节的类按「非高危」处理（只记账）。开关：{@code patcherSilence=false} 关闭。
 */
public final class PatcherSilence {

    /** ASM 补丁器形状（父链类名包含其一即算）。 */
    static final String[] ASM_SHAPE = {"ClassVisitor", "MethodVisitor", "ClassRemapper", "MethodRemapper"};

    /** 高危关键词（在类字节里扫到其一 ⇒ 默认档也哑火）。 */
    static final String[] HOT_WORDS = {
            "healthmanager", "isalive", "isdeadordying", "gethealth", "sethealth", "hurt", "die",
            "removemixin", "preventmixin", "mixinremover", "mixin",
            "renderlevel", "dispatchrenderstage", "coremodhooks",
            "onpreservertick", "onserverprestertick", "tickserver"
    };

    private PatcherSilence() {
    }

    public static void run(AgentConfig cfg) {
        try {
            Instrumentation inst = TBAgent.instRef();
            if (inst == null) {
                return;
            }
            if (!cfg.patcherSilence) {
                AgentLog.info("[修304 补丁器旁路] 开关关闭（patcherSilence=false）—— 本轮不动任何类");
                return;
            }
            Class<?>[] all = inst.getAllLoadedClasses();
            // 【修307 · 先做「已污染原版类的**目标方法中和**」】
            // 定因：原版类字节**无法安全还原**——①我们的 Instrumentation transformer 在 ModLauncher
            // transformations 之后才拿到字节 ⇒ “基线”本身含 coremod 注入；②`carriesThirdPartyHandler`
            // 只认 Mixin 的 handler$ 名，coremod 直接改方法体 ⇒ 检测不到 ⇒ 主动反注入每轮“处理 0 个”；
            // ③还原分支只在“别人 redefine/retransform”时触发 ⇒ 几乎永不命中。
            // 改法：不碰原版字节，而是把**被 coremod 插进原版类里的那些调用的目标方法**哑火
            // ⇒ 调用点还在，但被调方法恒返回默认值 ⇒ 污染**功能归零**（原版语义恢复）。
            silenceCoreTargets(cfg, all);
            List<String> hits = new ArrayList<String>();
            List<String> classNames = new ArrayList<String>();
            java.util.LinkedHashMap<String, String> why = new java.util.LinkedHashMap<String, String>();
            for (int i = 0; i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive() || c.isInterface() || c.isAnnotation() || c.isEnum()) {
                    continue;
                }
                if (c.getClassLoader() == null) {
                    continue;
                }
                // 【CR85z】副本的加载器是 com.terminalbane.agent.PreSealVerify$1，而副本的**类名**是目标类名
                //   （不含 "terminalbane"）⇒ 下面那条"我方绝不动"拦不住它，必须显式跳过。
                if (IsolationCopies.isCopy(c)) {
                    continue;
                }
                String name = c.getName();
                if (name.contains("terminalbane")) {
                    continue; // 我方绝不动
                }
                if (AllyMods.isAllySource(c) || !TableSilence.isThirdParty(c)) {
                    continue;
                }
                if (!isAsmPatcher(c)) {
                    continue;
                }
                String hot = null;
                if (!cfg.patcherSilenceAll) {
                    hot = hotWordOf(c);
                    if (hot == null) {
                        AgentLog.info("[修304 补丁器旁路] 旁路候选（非高危，只记账）：" + name);
                        continue;
                    }
                }
                String slash = name.replace('.', '/');
                if (!classNames.contains(slash)) {
                    classNames.add(slash);
                }
                hits.add(slash);
                why.put(name, hot == null ? "patcherSilenceAll" : ("命中关键词 " + hot));
            }

            if (hits.isEmpty()) {
                AgentLog.infoOnce("noHit304", "[修304 补丁器旁路] 已加载类里未命中第三方 ASM 补丁器（0 个）");
                return;
            }
            if (hits.size() > cfg.patcherSilenceMax) {
                AgentLog.warn("[修304 补丁器旁路] 命中 " + hits.size() + " 个 > 阈值 " + cfg.patcherSilenceMax
                        + " ⇒ 只记账不改写：" + hits);
                return;
            }
            for (int i = 0; i < hits.size(); i++) {
                if (!cfg.sealClasses.contains(hits.get(i))) {
                    SealProvenance.noteAuto(hits.get(i), "补丁器哑火");   // 【修650】自动判据 ⇒ 不算用户意图
                    cfg.sealClasses.add(hits.get(i));
                }
            }
            int ok = 0;
            for (int from = 0; from < classNames.size(); from += 16) {
                List<String> batch = classNames.subList(from, Math.min(from + 16, classNames.size()));
                ok += TBAgent.retrofitClassesByNames(batch);
            }
            AgentLog.info("[修304/305 补丁器旁路] 命中 " + hits.size() + " 个第三方 ASM 补丁器 → 已旁路 " + ok
                    + " 个（它们的方法恒返回默认值 ⇒ visit* 返回 null ⇒ ASM 跳过 ⇒ 补丁不插入；"
                    + "拔 mixin / 假活 / 渲染钩 / 服务端钩一并失效）");
            for (java.util.Map.Entry<String, String> e : why.entrySet()) {
                AgentLog.info(" · " + e.getKey() + " → 旁路（" + e.getValue() + "）");
            }
        } catch (Throwable t) {
            ErrWatch.report("patcherSilence", t);
        }
    }

    /** 父链里有没有 ASM visitor / remapper 形状（纯补丁器特征）。 */
    static boolean isAsmPatcher(Class<?> c) {
        // 【修436】对练靶豁免
        if (c != null && DrillTargets.isDrill(c.getName())) {
            return false;
        }
        try {
            Class<?> x = c.getSuperclass();
            int guard = 0;
            while (x != null && guard++ < 12) {
                String n = x.getName();
                for (int i = 0; i < ASM_SHAPE.length; i++) {
                    if (n.contains(ASM_SHAPE[i])) {
                        return true;
                    }
                }
                x = x.getSuperclass();
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 从该类的 jar 字节里扫高危关键词；返回命中的词，读不到/未命中返回 null。 */
    static String hotWordOf(Class<?> c) {
        // 【修436】对练靶豁免
        if (c != null && DrillTargets.isDrill(c.getName())) {
            return null;
        }
        String text = classBytesText(c);
        if (text == null) {
            return null;
        }
        for (int i = 0; i < HOT_WORDS.length; i++) {
            if (text.contains(HOT_WORDS[i])) {
                return HOT_WORDS[i];
            }
        }
        return null;
    }

    /** 【修311】**类加载即封**判据（字节版）：返回命中的形状词，未命中返回 null。
     *  <p>背景（实测 22:55/22:20 两局）：启动扫描（{@link #run(AgentConfig)}）跑的时候这些补丁器**还没被加载**
     *  ⇒ 命中 0 ⇒ 它们随后加载并立刻开工（外部模组 的 `PreventMixinsClassVisitor` 把我们的 mixin
     *  拔掉一大批 ⇒ 自检 `7/15`、`28/49`）。⇒ 改成在**每次类加载**的 transform 里就地判定形状、即时封印。
     *  <ul>
     *    <li>①ASM 补丁器形状：字节含 ASM visitor **且**类名像补丁器（visitor/patcher/coremod/mixinremover/preventmixin/remover）；</li>
     *    <li>②coremod 目标类形状：类名命中 {@code coremodhooks/healthmanager/removedeadentities/respawning}。</li>
     *  </ul>
     */
    static String instantSealReason(String className, byte[] b) {
        // 【修436】对练靶豁免：不封印（只审计）—— 打了靶就没法测了
        if (DrillTargets.isDrill(className)) {
            return null;
        }
        try {
            if (className == null || b == null || b.length < 32) {
                return null;
            }
            String cn = className.toLowerCase(Locale.ROOT);
            // 【修1081-M16】字节级扫描替代整类转 String（每个加载类都过这里，GB 级临时对象源头）。
            boolean asm = FastScan.containsAscii(b, AgentStrings.join("org/object", "web/asm/", "ClassVisitor"))
                    || FastScan.containsAscii(b, AgentStrings.join("org/object", "web/asm/", "MethodVisitor"))
                    || FastScan.containsAscii(b, "ClassVisitor") || FastScan.containsAscii(b, "MethodVisitor");
            if (asm && (cn.contains("visitor") || cn.contains("patcher") || cn.contains("coremod")
                    || cn.contains("mixinremover") || cn.contains("preventmixin") || cn.contains("remover"))) {
                return "ASM 补丁器形状";
            }
            for (int i = 0; i < CORE_TARGET_WORDS.length; i++) {
                if (cn.contains(CORE_TARGET_WORDS[i])) {
                    return "coremod 目标类形状：" + CORE_TARGET_WORDS[i];
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 【修307】coremod 目标类的形状词 —— 即「被 coremod 插到原版类里的调用的**被调方**」。
     *  哑火它们 ⇒ 原版类字节不必动，插入的调用变成“恒返回默认值” ⇒ 污染功能归零、原版语义恢复。 */
    static final String[] CORE_TARGET_WORDS = {
            "coremodhooks",       // 被插进 LevelRenderer.renderLevel / MinecraftServer.tickServer
            "removedeadentities", // CoreModHooks.tickServer 内的移除链
            "respawning"          // CoreModHooks.tickServer 内的复活链
    };

    /** 【修307 · 已污染原版类的「目标方法中和」】把上面那类“被 coremod 调用的功能类”整类哑火。
     *  <p>为何不还原原版类字节（定因）：①我们的 Instrumentation transformer 在 ModLauncher transformations
     *  **之后**才拿到字节 ⇒ 缓存到的“基线”本身含 coremod 注入；②`carriesThirdPartyHandler` 只认 Mixin 的
     *  {@code handler$} 名，coremod 直接改方法体 ⇒ 检测不到（实测主动反注入每轮「处理 0 个」）；
     *  ③还原分支只在“别人 redefine/retransform”时触发 ⇒ 几乎永不命中。⇒ 改走“中和被调方”，效果等价且安全可逆。 */
    static void silenceCoreTargets(AgentConfig cfg, Class<?>[] all) {
        try {
            List<String> hits = new ArrayList<String>();
            java.util.LinkedHashMap<String, String> why = new java.util.LinkedHashMap<String, String>();
            for (int i = 0; all != null && i < all.length; i++) {
                Class<?> c = all[i];
                if (c == null || c.isArray() || c.isPrimitive() || c.isInterface() || c.isEnum() || c.isAnnotation()) {
                    continue;
                }
                if (c.getClassLoader() == null) {
                    continue;
                }
                String name = c.getName();
                if (name.contains("terminalbane")) {
                    continue; // 我方绝不动
                }
                String ln = name.toLowerCase(Locale.ROOT);
                String hit = null;
                for (int j = 0; j < CORE_TARGET_WORDS.length; j++) {
                    if (ln.contains(CORE_TARGET_WORDS[j])) {
                        hit = CORE_TARGET_WORDS[j];
                        break;
                    }
                }
                if (hit == null) {
                    continue;
                }
                if (AllyMods.isAllySource(c) || !TableSilence.isThirdParty(c)) {
                    continue;
                }
                hits.add(name.replace('.', '/'));
                why.put(name, hit);
            }
            if (hits.isEmpty()) {
                AgentLog.infoOnce("noHit307", "[修307 目标方法中和] 未命中 coremod 目标类（0 个）");
                return;
            }
            for (int i = 0; i < hits.size(); i++) {
                if (!cfg.sealClasses.contains(hits.get(i))) {
                    SealProvenance.noteAuto(hits.get(i), "补丁器哑火");   // 【修650】自动判据 ⇒ 不算用户意图
                    cfg.sealClasses.add(hits.get(i));
                }
            }
            int ok = 0;
            for (int from = 0; from < hits.size(); from += 16) {
                List<String> batch = hits.subList(from, Math.min(from + 16, hits.size()));
                ok += TBAgent.retrofitClassesByNames(batch);
            }
            AgentLog.info("[修307 目标方法中和] 命中 " + hits.size() + " 个 coremod 目标类 → 已哑火 " + ok
                    + " 个（原版类字节不动；被插入的调用变成“恒返回默认值” ⇒ 假活/复活/渲染钩功能归零）");
            for (java.util.Map.Entry<String, String> e : why.entrySet()) {
                AgentLog.info(" · " + e.getKey() + " → 恒返回默认值（形状：" + e.getValue() + "）");
            }
        } catch (Throwable t) {
            ErrWatch.report("coreTargetSilence", t);
        }
    }

    /** 读「原 jar 里该类」的字节并转小写文本（用于关键词扫描）。任何异常都返回 null。 */
    static String classBytesText(Class<?> c) {
        try {
            java.security.ProtectionDomain pd = c.getProtectionDomain();
            String src = ClassOrigin.codeSource(pd);
            if (src == null) {
                return null;
            }
            int jar = src.indexOf(".jar");
            if (jar < 0) {
                return null;
            }
            String path = src.substring(0, jar + 4);
            if (path.startsWith("union:")) {
                path = path.substring("union:".length());
            }
            if (path.startsWith("file:")) {
                path = path.substring("file:".length());
            }
            java.io.File f = new java.io.File(path);
            if (!f.isFile()) {
                return null;
            }
            java.util.jar.JarFile jf = new java.util.jar.JarFile(f);
            try {
                java.util.jar.JarEntry e = jf.getJarEntry(c.getName().replace('.', '/') + ".class");
                if (e == null) {
                    return null;
                }
                InputStream in = jf.getInputStream(e);
                try {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    return new String(bos.toByteArray(), "ISO-8859-1").toLowerCase(Locale.ROOT);
                } finally {
                    in.close();
                }
            } finally {
                jf.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }
}