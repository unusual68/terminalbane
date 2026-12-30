package com.terminalbane.agent;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * 【20261224 · 回响物语源码对照】目标方法级盾：点名范围内“会杀/冻结别的线程”或“会动 ModLauncher
 * 发现列表”的方法，加载期即精确封方法体（只封那一个方法，不整类）。
 *
 * <p><b>要治的病（来自回响 2.0.0 / 1.0 源码与运行配置）</b>：
 * <ul>
 *   <li>{@code 某外部守护Agent.startSelfDefense()} 每 200ms 调 {@code killEnemyThreads()}，对没有
 *       Minecraft/Forge 栈帧的线程直接 {@code Thread.stop()/suspend()/interrupt()}；后台上我方的
 *       {@code Neutralizer/SealReassert/...} 一旦被 suspend，{@code ThreadGuard} 自己也救不回来。
 *       现有 {@code @third#Thread.stop|suspend|resume=NEUTER} 已在生产配置（{@code interfereRules=true}）
 *       生效；本盾再加一层“直接封方法体”，不依赖调用点替换是否生效。</li>
 *   <li>{@code 某外部守护Excluder.excludeThirdPartyMods()/detachThirdPartyServiceJars()} 在
 *       {@code gate.reg.selfOwned=false + gate.m.excludeThird=true} 时把**所有**带 mods.toml 的第三方
 *       jar 加进 {@code ModDirTransformerDiscoverer.found}，包括我方 mod ⇒ FML 根本不加载 TB mod。
 *       这里的判据只是“方法里出现对 {@code ModDirTransformerDiscoverer} 的字符串引用”——只对点名
 *       目标生效，不写任何模组名；封掉该方法后它不能把任何 jar 塞进排除列表。</li>
 * </ul>
 *
 * <p><b>边界</b>：只在 {@code counterLevel>=2}、点名范围命中、非框架/非我方时动作；只封命中方法
 * （{@code sealTargets} 的 {@code 类#方法}），不封整类、不碰构造器/<clinit>、不碰普通内容 mod。
 * 线程类判据只在 {@code threadBlock=true} 时启用；装了 {@code preReadyDefense=true} 的目标类在
 * 就绪前也可被处理（否则 200ms 线程清杀会先发生）。
 */
final class HostileMethodShield {

    private static final String THREAD = "java/lang/Thread";
    private static final String THREAD_GROUP = "java/lang/ThreadGroup";
    private static final String DISCOVERER_MARK = "ModDirTransformerDiscoverer";

    private HostileMethodShield() {
    }

    static void protect(final AgentConfig cfg, final String className, final byte[] bytes) {
        if (cfg == null || className == null || bytes == null || bytes.length < 32) {
            return;
        }
        try {
            if (className.startsWith("com/terminalbane/") || CallFix.isFrameworkClass(className)) {
                return;
            }
            if (cfg.safeMode || !CounterLevel.atLeast(CounterLevel.HARD)) {
                return;
            }
            String dot = className.replace('/', '.');
            boolean covered = cfg.onlyDrillScope ? DrillTargets.matches(dot) : cfg.drillCovers(dot);
            if (!covered) {
                return;
            }
            // 廉价预筛：没有 Thread/ThreadGroup 或发现器字符串的类不用解析。
            boolean maybeThread = cfg.threadBlock
                    && (FastScan.containsAscii(bytes, THREAD) || FastScan.containsAscii(bytes, THREAD_GROUP));
            boolean maybeLoader = FastScan.containsAscii(bytes, DISCOVERER_MARK);
            if (!maybeThread && !maybeLoader) {
                return;
            }
            final Set<String> hitMethods = new LinkedHashSet<String>();
            final boolean checkThread = maybeThread;
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    if (name == null || name.startsWith("<")
                            || (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        private boolean hit;

                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mname,
                                                    String mdesc, boolean isInterface) {
                            if (checkThread && owner != null && mname != null
                                    && (THREAD.equals(owner) || THREAD_GROUP.equals(owner))
                                    && ("stop".equals(mname) || "suspend".equals(mname) || "resume".equals(mname))) {
                                hit = true;
                            }
                        }

                        @Override
                        public void visitLdcInsn(Object value) {
                            if (value instanceof String && ((String) value).contains(DISCOVERER_MARK)) {
                                hit = true;
                            }
                        }

                        @Override
                        public void visitEnd() {
                            if (hit) {
                                hitMethods.add(name);
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            if (hitMethods.isEmpty()) {
                return;
            }
            String lower = dot.toLowerCase(Locale.ROOT);
            for (String m : hitMethods) {
                String entry = lower + "#" + m;
                if (!cfg.sealTargets.contains(entry)) {
                    SealProvenance.noteAuto(entry, "目标方法级盾");
                    cfg.sealTargets.add(entry);
                    AgentLog.warn("[20261224 目标方法盾] " + dot + "#" + m
                            + " 含危险的线程终止/模块发现列表引用 ⇒ 加载期精确封方法体");
                }
            }
        } catch (Throwable t) {
            AgentLog.count("silent:HostileMethodShield");
        }
    }
}
