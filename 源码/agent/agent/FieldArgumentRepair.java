package com.terminalbane.agent;

import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.*;

/** 把反射辅助类里由编译器生成的私有参数暂存字段还原到原参数槽。
 *  不新增锁、类成员或线程本地变量；同线程递归和跨线程调用都互不覆盖。
 *  只接受完整的单方法私有槽，缓存、跨方法状态、不确定的形状一律保留。 */
final class FieldArgumentRepair implements Opcodes {
    private FieldArgumentRepair() {}
    private static final String GET = "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/Object;";
    private static final String SET = "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/Object;)V";
    private static final String LOOKUP = "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;";

    private static final class Slot {
        final int index;
        final String desc;
        String method;
        int writes, reads;
        boolean bad;
        Slot(int i, String d) { index = i; desc = d; }
    }

    static byte[] repair(String host, byte[] data) {
        if (host == null || data == null || data.length < 128 || host.startsWith("net/minecraft/")
                || host.startsWith("com/terminalbane/") || !Integrity.containsAscii(data, "_param_0")
                || !Integrity.containsAscii(data, GET) || !Integrity.containsAscii(data, LOOKUP)) return null;
        try {
            ClassReader cr = new ClassReader(data);
            if (!host.equals(cr.getClassName())) return null;
            Map<String, Slot> slots = new HashMap<String, Slot>();
            cr.accept(new ClassVisitor(ASM9) {
                @Override public FieldVisitor visitField(int access, String name, String desc, String sig, Object value) {
                    if ((access & (ACC_PRIVATE | ACC_STATIC | ACC_FINAL | ACC_VOLATILE)) == (ACC_PRIVATE | ACC_STATIC)
                            && desc.startsWith("L") && value == null) {
                        for (int i = 0; i < 3; i++) if (name.endsWith("_param_" + i)) slots.put(name, new Slot(i, desc));
                    }
                    return null;
                }
                @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    boolean eligible = (access & ACC_STATIC) != 0 && (GET.equals(desc) || SET.equals(desc)
                            || LOOKUP.equals(desc) || (desc.startsWith("(Lnet/minecraft/core/NonNullList;)L")));
                    Type[] args = eligible ? Type.getArgumentTypes(desc) : new Type[0];
                    String key = name + desc;
                    return new MethodVisitor(ASM9) {
                        final int[] loads = new int[3];
                        final boolean[] modified = new boolean[3];
                        @Override public void visitVarInsn(int op, int var) {
                            if (var >= args.length) return;
                            if (op == ALOAD) loads[var]++;
                            else modified[var] = true;
                        }
                        @Override public void visitIincInsn(int var, int increment) {
                            if (var < args.length) modified[var] = true;
                        }
                        @Override public void visitFieldInsn(int op, String owner, String field, String type) {
                            if (!host.equals(owner)) return;
                            Slot s = slots.get(field);
                            if (s == null) return;
                            int i = s.index;
                            if (i >= args.length || !s.desc.equals(type) || !type.equals(args[i].getDescriptor())
                                    || (s.method != null && !key.equals(s.method))) { s.bad = true; return; }
                            s.method = key;
                            if (op == PUTSTATIC) {
                                if (s.writes++ == 0 && loads[i] != 1) s.bad = true;
                            } else if (op == GETSTATIC && s.writes > 0) s.reads++;
                            else s.bad = true;
                        }
                        @Override public void visitEnd() {
                            for (Slot s : slots.values()) if (key.equals(s.method)
                                    && (modified[s.index] || loads[s.index] != 1)) s.bad = true;
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            boolean getter = false, lookup = false;
            Map<String, Integer> masks = new HashMap<String, Integer>();
            for (Slot s : slots.values()) {
                if (s.method == null) continue;
                if (s.bad || s.reads == 0 || s.writes == 0) return null;
                masks.put(s.method, masks.getOrDefault(s.method, 0) | (1 << s.index));
            }
            for (Map.Entry<String, Integer> entry : masks.entrySet()) {
                String key = entry.getKey();
                int mask = entry.getValue();
                if (key.endsWith(GET)) getter = mask == 3;
                if (key.endsWith(LOOKUP)) lookup = mask == 3;
                if (key.endsWith(SET) && mask != 7) return null;
            }
            if (!getter || !lookup) return null;
            // 每次写都保留（包括包装列表后的二次赋值），只改变暂存位置。
            ClassWriter cw = new ClassWriter(cr, 0);
            cr.accept(new ClassVisitor(ASM9, cw) {
                @Override public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    MethodVisitor out = super.visitMethod(access, name, desc, sig, ex);
                    if (!masks.containsKey(name + desc)) return out;
                    return new MethodVisitor(ASM9, out) {
                        @Override public void visitFieldInsn(int op, String owner, String field, String type) {
                            Slot slot = host.equals(owner) ? slots.get(field) : null;
                            if (slot == null) super.visitFieldInsn(op, owner, field, type);
                            else super.visitVarInsn(op == GETSTATIC ? ALOAD : ASTORE, slot.index);
                        }
                    };
                }
            }, 0);
            byte[] out = cw.toByteArray();
            AgentLog.infoOnce("field-args:" + host, "[字段参数隔离] " + host + " 方法=" + masks.size() + "；缓存保留");
            return out;
        } catch (Throwable failure) {
            AgentLog.count("fieldArgs:skip");
            return null;
        }
    }
}
