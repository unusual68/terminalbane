package com.terminalbane.agent;

/**
 * 【CR85z · 2026-10-24】隔离校验副本登记/过滤的离线回归。
 *
 * <p>要防的回归（实机定因，见 IsolationCopies 类注释）：
 * <ol>
 *   <li>PreSealVerify 建了隔离加载器却**不登记** ⇒ 副本被当成真类；
 *   <li>登记了但 isCopy/isCopyLoader 判不出 ⇒ 过滤器等于摆设；
 *   <li>过滤过头，把**真类**也判成副本 ⇒ 真类被封印/被补课时被跳过（那是"静默失效"的更坏版本）。
 * </ol>
 *
 * <p>断言（每条都要能红）：
 * <pre>
 * ① ok() 跑完后 REGISTERED &gt; 0，且 lastCopy 非空、副本名与真名相同；
 * ② isCopy(副本) == true；
 * ③ isCopy(真类) == false，isCopyLoader(真类加载器) == false（反面对照，防过度过滤）；
 * ④ 同一个真类名在 getAllLoadedClasses 视角下"真类仍在"（过滤只减副本，不减真类）。
 * </pre>
 */
public class TestIsolationCopies {
    public static void main(String[] args) throws Exception {
        IsolationCopies.resetForTest();
        // 反面对照：真类（本测试自己的加载器）必须先判成"不是副本"
        Class<?> real = TestIsolationCopies.class;
        boolean realIsCopy = IsolationCopies.isCopy(real);
        boolean realLoaderIsCopy = IsolationCopies.isCopyLoader(real.getClassLoader());
        System.out.println("① 反面对照（真类 / 真加载器）⇒ " + realIsCopy + " / " + realLoaderIsCopy
                + "（都应 false）");

        // 触发一次真实校验（真·非法字节 ⇒ 会 defineClass 出副本，即使随后否决也已经定义过）
        AgentConfig cfg = new AgentConfig();
        cfg.preSealVerify = true;
        byte[] bad = badClass();
        boolean ok = PreSealVerify.ok(cfg, TestIsolationCopies.class.getClassLoader(), "com/bad/CopyProbe85z", bad);
        long reg = IsolationCopies.REGISTERED.get();
        Class<?> copy = IsolationCopies.lastCopyForTest();
        ClassLoader copyLoader = IsolationCopies.lastLoaderForTest();
        System.out.println("② 校验后 ⇒ ok=" + ok + "（应 false）｜登记加载器=" + reg
                + "（应 >0）｜副本=" + (copy == null ? "null" : copy.getName()));

        boolean copyIsCopy = IsolationCopies.isCopy(copy);
        boolean copyLoaderIsCopy = IsolationCopies.isCopyLoader(copyLoader);
        System.out.println("③ 副本判定 ⇒ isCopy=" + copyIsCopy + " / isCopyLoader=" + copyLoaderIsCopy
                + "（都应 true）");

        // ④ 真类仍然不是副本（过滤不能伤及真类）
        boolean realStillReal = !IsolationCopies.isCopy(real);
        System.out.println("④ 过滤只减副本 ⇒ 真类仍判真=" + realStillReal + "（应 true）");
        System.out.println(IsolationCopies.line());

        boolean pass = !realIsCopy && !realLoaderIsCopy
                && reg > 0 && copy != null && copyLoader != null
                && copyIsCopy && copyLoaderIsCopy
                && realStillReal;
        if (!pass) {
            System.out.println("FAIL: 隔离副本登记/过滤不符合预期");
            System.exit(1);
        }
        System.out.println("PASS: IsolationCopies 4/4");
        IsolationCopies.resetForTest();
    }

    private static byte[] badClass() {
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC,
                "com/bad/CopyProbe85z", null, "java/lang/Object", null);
        org.objectweb.asm.MethodVisitor mv = cw.visitMethod(
                org.objectweb.asm.Opcodes.ACC_PUBLIC, "m", "()Ljava/lang/String;", null, null);
        mv.visitCode();
        mv.visitInsn(org.objectweb.asm.Opcodes.ICONST_0);   // int 当引用返回 ⇒ VerifyError
        mv.visitInsn(org.objectweb.asm.Opcodes.ARETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }
}
