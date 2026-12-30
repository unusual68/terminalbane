package com.terminalbane.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.lang.instrument.ClassDefinition;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【车45DS · 修588 / 车45EA · 修592】<b>FFM 反制降级 ＋ 反抗升级</b>（P7 §1.4 / v3 清单 V3-3）。
 *
 * <p>v1（588）：把第三方类里的「危险调用点」降级为"改名致抛错"——
 * ①{@code java/lang/invoke/MethodHandle#invokeExact/invoke}；②名含 {@code downcallHandle}/{@code upcallStub} 的调用。
 * 门槛：{@code ffmDowngrade=true}（默认关）＋ {@link DrillTargets#isDrill}；同类只降一次。
 *
 * <p>v2（592·本车）<b>反抗升级</b>：降级后对手若"回改/重载"（拿到我们降级版的指纹比对，
 * 字节不符 ⇒ 实锤）或再次请求降级（重试）⇒ 走 {@link #escalate}：
 * 过 {@code SealGate} 闸门后把该类加入 {@code cfg.sealClasses}（=整类封印，本次变换即生效）；
 * 开关 {@code ffmDowngradeEscalate}（默认 true）。台账 {@code [车45EA FFM反抗升级]}。
 * 诚实边界：闸门拦截的类只记账不升级；回改检测在类再次经过 transformer 的时刻进行。
 */
public final class FfmDowngrade {

    public static final AtomicLong CLASSES = new AtomicLong();
    public static final AtomicLong POINTS = new AtomicLong();
    /** 【车45EA · 修592】"重试/回改"次数（同类再次请求降级，或字节与降级版不符）。 */
    public static final AtomicLong RETRY = new AtomicLong();
    /** 【车45EA · 修592】升级为整类封印的类数。 */
    public static final AtomicLong ESC = new AtomicLong();

    private static final Set<String> DONE = new HashSet<String>();
    /** 【车45EA · 修592】已降级类的"降级版本"指纹（回改检测用）。 */
    private static final ConcurrentHashMap<String, String> DOWNGRADED_HASH =
            new ConcurrentHashMap<String, String>();
    /** 【车45EA · 修592】已升级封印的类（防重复升级）。 */
    private static final Set<String> ESC_DONE = new HashSet<String>();

    private FfmDowngrade() {
    }

    /** 自证行（进成绩单 ffmDowngrade=…）。 */
    public static String line() {
        return "FFM降级=类" + CLASSES.get() + "/点" + POINTS.get() + "/重试" + RETRY.get() + "/升" + ESC.get();
    }

    /** 该类是否被本模块降级过（供 BaneTransformer 回改检测）。 */
    public static boolean wasDowngraded(String slash) {
        try {
            return slash != null && DOWNGRADED_HASH.containsKey(slash);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 降级类被"回改/重载"检测：字节与降级版不符 ⇒ 升级整类封印。 */
    public static void verifyOrEscalate(AgentConfig cfg, String slash, byte[] current) {
        try {
            if (cfg == null || slash == null || current == null) {
                return;
            }
            String ours = DOWNGRADED_HASH.get(slash);
            if (ours == null) {
                return;
            }
            String cur = md5(current);
            if (ours.equals(cur)) {
                return; // 未被改：正常
            }
            RETRY.incrementAndGet();
            escalate(cfg, slash, current, "字节与降级版不符（疑回改/重载）");
        } catch (Throwable ignored) {
        }
    }

    /** 升级为"整类封印"（定向，只针对降级过的类；过 SealGate 闸门；默认开）。 */
    public static void escalate(AgentConfig cfg, String slash, byte[] bytesForGate, String why) {
        try {
            if (cfg == null || slash == null || !cfg.ffmDowngradeEscalate) {
                return;
            }
            synchronized (ESC_DONE) {
                if (!ESC_DONE.add(slash)) {
                    return;
                }
            }
            String gate = SealGate.block(slash, bytesForGate);
            if (gate != null) {
                AgentLog.warn("[车45EA FFM反抗升级] " + slash + " ⇒ 跳过整类封印（闸门：" + gate + "）");
                return;
            }
            boolean added = false;
            try {
                if (!cfg.sealClasses.contains(slash)) {
                    SealProvenance.noteAuto(slash, "FFM 降级");   // 【修650】自动判据 ⇒ 不算用户意图
                    cfg.sealClasses.add(slash);
                    added = true;
                }
            } catch (Throwable ignored) {
            }
            ESC.incrementAndGet();
            AgentLog.warn("[车45EA FFM反抗升级] " + slash + " 检出反抗（" + why
                    + "）⇒ 已升级整类封印" + (added ? "（本次变换即生效）" : "（已在名单）")
                    + "；累计升 " + ESC.get());
            try {
                Suspects.note("FFM升级", "类=" + slash + "：" + why, Suspects.rootOf(slash));
            } catch (Throwable ignored) {
            }
            try {
                RulesDigest.appendInstantSeal(slash, "FFM反抗升级：" + why);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 尝试降级（内部门槛/防重/改写/redefine/台账）。 */
    public static void tryDowngrade(java.lang.instrument.Instrumentation inst, Class<?> cls,
                                    String slash, byte[] bytes) {
        try {
            AgentConfig cfg = TBAgent.liveCfg();
            if (cfg == null || !cfg.ffmDowngrade || inst == null || cls == null || bytes == null) {
                return;
            }
            if (!DrillTargets.isDrill(slash)) {
                return;
            }
            synchronized (DONE) {
                if (!DONE.add(slash)) {
                    RETRY.incrementAndGet(); // 【车45EA · 修592】同类再次请求降级 ⇒ 记"重试"
                    return;
                }
            }
            int[] counter = new int[1];
            byte[] out = rewrite(bytes, counter);
            if (out == null || counter[0] <= 0) {
                return;
            }
            inst.redefineClasses(new ClassDefinition(cls, out));
            CLASSES.incrementAndGet();
            POINTS.addAndGet(counter[0]);
            DOWNGRADED_HASH.put(slash, md5(out)); // 【车45EA · 修592】记降级版指纹
            Suspects.note("FFM降级", "类=" + slash + " 调用点=" + counter[0] + " ⇒ 已降级（改名致抛错）",
                    Suspects.rootOf(slash));
            AgentLog.warn("[车45DS FFM降级] " + slash + " 危险调用点 " + counter[0]
                    + " 处 ⇒ 已改名降级（执行到即抛 NoSuchMethodError；累计类=" + CLASSES.get() + "）");
        } catch (Throwable t) {
            AgentLog.detail("ffmds", "[车45DS FFM降级] " + slash + " 失败：" + t);
        }
    }

    /** 字节改写：危险调用点改名；返回新字节（无改动返回 null）。counter[0]=点数。 */
    public static byte[] rewrite(byte[] in, int[] counter) {
        try {
            ClassReader cr = new ClassReader(in);
            ClassWriter cw = new ClassWriter(cr, 0);
            final int[] n = new int[1];
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc,
                                                 String signature, String[] exceptions) {
                    MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                    return new MethodVisitor(Opcodes.ASM9, mv) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String mName,
                                                    String mDesc, boolean itf) {
                            String nn = mName;
                            if (mName != null) {
                                if ("java/lang/invoke/MethodHandle".equals(owner)
                                        && ("invokeExact".equals(mName) || "invoke".equals(mName))) {
                                    nn = "tb$blocked$" + mName;
                                } else if (mName.contains("downcallHandle") || mName.contains("upcallStub")) {
                                    nn = "tb$blocked$" + mName;
                                }
                            }
                            if (nn != null && !nn.equals(mName)) {
                                n[0]++;
                            }
                            super.visitMethodInsn(opcode, owner, nn, mDesc, itf);
                        }
                    };
                }
            }, 0);
            if (n[0] <= 0) {
                return null;
            }
            counter[0] = n[0];
            return cw.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 【车45EA · 修592】简短 md5（回改检测用）。 */
    private static String md5(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "?";
        }
    }
}