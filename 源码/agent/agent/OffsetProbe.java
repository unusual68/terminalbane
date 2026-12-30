package com.terminalbane.agent;

import java.lang.reflect.Field;

/**
 * 【第32轮修291 · 取长补短⑪】偏移量探测（shellcode runner 的可用替代面）。
 * <p>
 * 手段背景：对手用「ShellcodeRunner API 拿 JVM 内部数据结构偏移量」，进而直接读写内存。
 * 我方**装上同一视角的能力**：开机即探测并记录本 JVM 的关键结构偏移（对象头 klass 偏移、
 * 数组基址/元素尺度、实例字段偏移、压缩指针是否开启）——用于校验自研 {@code KlassPtr}
 * 的 offset 8 假设、为后续字段/内存直写提供 ground truth。
 * <p>
 * <b>诚实边界（安全）</b>：本车**只做探测/审计，不执行任何 shellcode、不注入机器码**
 * （在手机上执行任意机器码风险极高且无必要；对对手的原生面继续由 NativeGuard/NativeAudit 拦/审）。
 */
public final class OffsetProbe {

    /** 仅用于取一个实例字段偏移的探针字段。 */
    @SuppressWarnings("unused")
    private int probeField;

    public static void run(AgentConfig cfg) {
        try {
            if (cfg == null || !cfg.offsetProbe) {
                return;
            }
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Field f = uc.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            Object u = f.get(null);

            long objArrBase = ((Number) uc.getMethod("arrayBaseOffset", Class.class)
                    .invoke(u, Object[].class)).longValue();
            int objArrScale = ((Number) uc.getMethod("arrayIndexScale", Class.class)
                    .invoke(u, Object[].class)).intValue();
            long byteArrBase = ((Number) uc.getMethod("arrayBaseOffset", Class.class)
                    .invoke(u, byte[].class)).longValue();
            long fieldOff = ((Number) uc.getMethod("objectFieldOffset", Field.class)
                    .invoke(u, OffsetProbe.class.getDeclaredField("probeField"))).longValue();

            AgentLog.info("[修291 偏移探测] klassOffset=8 arrayBaseOffset(Object[])=" + objArrBase
                    + " arrayIndexScale(Object[])=" + objArrScale
                    + " compressedOops=" + (objArrScale == 4)
                    + " arrayBaseOffset(byte[])=" + byteArrBase
                    + " instanceFieldOffset=" + fieldOff
                    + " | java=" + System.getProperty("java.version")
                    + " arch=" + System.getProperty("os.arch")
                    + " | 用途=校验自研 KlassPtr 的 offset 8 假设；本车不做 shellcode 执行（探测/审计）");
            // 【修1072 探测闭环】探测结果 ≠ 假设时的可见告警：旧版只落盘不回读——
            //   非压缩指针（compressedOops=false ⇒ 对象头 klass 字段偏移是 16 不是 8）时，
            //   依赖 KlassPtr offset 8 的内存判据会读错位置却毫无提示。
            if (objArrScale != 4) {
                AgentLog.warn("[修1072 偏移告警] compressedOops=关（arrayIndexScale=" + objArrScale
                        + "）⇒ KlassPtr 的 offset 8 假设**失效**（真实 klass 偏移应为 16）："
                        + "依赖该偏移的内存判据本局不可信，相关自证若异常请先怀疑此处");
                ActionLedger.record("offsetProbeMismatch", "scale=" + objArrScale + "（klassOff=16≠8）");
            }
            // 【修299·补全⑪】把盘点结果**落盘**（可审计、可与下一局对比；native 面仍坚持「只读盘点、不执行机器码」）
            try {
                java.io.File of299 = new java.io.File("/storage/emulated/0/FCL/terminalbane-offsets.txt");
                java.io.PrintWriter w = new java.io.PrintWriter(new java.io.OutputStreamWriter(
                        new java.io.FileOutputStream(of299, false), "UTF-8"));
                try {
                    w.println("# TerminalBane 偏移盘点（修299 · native 面=只读盘点，不执行机器码）");
                    w.println("time=" + new java.util.Date());
                    w.println("java=" + System.getProperty("java.version") + " arch=" + System.getProperty("os.arch"));
                    w.println("klassOffset=8");
                    w.println("arrayBaseOffset(Object[])=" + objArrBase);
                    w.println("arrayIndexScale(Object[])=" + objArrScale);
                    w.println("compressedOops=" + (objArrScale == 4));
                    w.println("arrayBaseOffset(byte[])=" + byteArrBase);
                    w.println("instanceFieldOffset=" + fieldOff);
                } finally {
                    w.flush();
                    w.close();
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            AgentLog.info("[修291 偏移探测] 不可用：" + t);
        }
    }

    private OffsetProbe() {
    }
}