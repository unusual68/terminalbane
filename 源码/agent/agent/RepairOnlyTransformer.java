package com.terminalbane.agent;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/**
 * 【修671】<b>安全模式下的「只做重入修复」变压器</b>。
 *
 * <h2>为什么需要它</h2>
 * {@code safeMode=true} 时 {@code TBAgent.premain} 在注册 transformer 之前就 return
 * （"字节层零干预"）。这是**故意**的安全阀，但它连带把 {@link ReentryRepair} 也关掉了 ——
 * 而重入修复不是"打对手"，是"把对手的类修正到它能正常工作"：
 * 不动它的封印/调用点/哑火，只把「先写后读同一静态字段」改成本地槽读取（等长、栈效果相同）。
 *
 * <p>实证（2026-11-08 17:43 局）：{@code safeMode=true} 下本局日志的自证行是
 * {@code 重入修复=0类/0点}，紧接着仍然是
 * {@code NoClassDefFoundError: TextureAtlasSprite$Ticker (wrong name: TrueTypeGlyphProviderDefinition$Shift)}
 * —— 修670 写了却从未有机会运行。
 *
 * <h2>本类做什么 / 不做什么</h2>
 * <ul>
 *   <li><b>只做一件事</b>：{@link ReentryRepair#repair}；返回 null 就代表不改。</li>
 *   <li><b>不做</b>：方法封印、剥覆写、调用点改写/哑火、吞 exit、线程拦截、指纹追封、
 *       整类改造 —— 一个都没有。安全模式的承诺（不主动干预对手逻辑）完整保留。</li>
 *   <li>对**所有**类一视同仁（不按包名/来源挑），因为判据本身就是结构性的：
 *       只有"static 类变换器签名 + 写后重读静态字段"才会命中，普通类走廉价预筛后直接返回。</li>
 * </ul>
 *
 * <p><b>注意</b>：本类<b>不能</b>实现 {@link ClassFileTransformer} 以外的花样 ——
 * 注册时仍旧走 {@link TransformerProxy}（对手会拒载"实现了该接口的类"，见修417）。
 * 因此本类自身不实现该接口，外层用动态代理包。
 */
public final class RepairOnlyTransformer {

    /** 已处理类数（自证用：证明这个变压器真的被调用了）。 */
    static final java.util.concurrent.atomic.AtomicLong SEEN = new java.util.concurrent.atomic.AtomicLong();

    public RepairOnlyTransformer() {
    }

    /**
     * 与 {@link ClassFileTransformer#transform} 同签名（供 {@link TransformerProxy} 反射转发）。
     * <p>返回 null = 不改写（绝大多数类的路径）。
     */
    public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                            ProtectionDomain protectionDomain, byte[] classfileBuffer) {
        SEEN.incrementAndGet();
        try {
            return ReentryRepair.repair(classfileBuffer, className);
        } catch (Throwable t) {
            // 修不好就原样放过 —— 安全模式里绝不能把类改坏
            AgentLog.count("silent:RepairOnly");
            return null;
        }
    }

    /** 自证行片段。 */
    public static String line() {
        return "安全模式修复变压器=见过" + SEEN.get() + "类";
    }
}
