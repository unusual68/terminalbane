package com.terminalbane.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.Locale;

/**
 * 【兼容 · 2026-10-18】把 omnimobs 在 {@code LivingEntity} 里的 4 个注入 handler 封成空方法。
 *
 * <p><b>为什么需要</b>：它的同步数据 accessor（{@code GetHealthModifyUtil.DATA_MODIFY_GET_HEALTH_DELTA}）
 * 由 {@code @Inject(method="<clinit>", at=TAIL)} 分配；该注入偶发没跑到 ⇒ 字段为 null；
 * 它又在 {@code defineSynchedData} 的 TAIL 里 {@code define(null, 0f)} ⇒ 玩家登录必崩
 * （{@code Couldn't place player in world}）。
 *
 * <p><b>为什么不"替它补 accessor"</b>：实测补出来的 accessor 与游戏使用的 id 空间冲突
 * （{@code IllegalArgumentException: Duplicate id value for 15}）⇒ 只能让它的代码不再碰这个 accessor。
 *
 * <p><b>本类只做一件事</b>：对 {@code LivingEntity} 里**引用了 {@code flashfur/omnimobs}**、
 * 且名字以 {@code $addModSyncedData / $modifyGetHealth / $modifySetHealth / $cancelKnockback}
 * 结尾的方法，把方法体替换成 {@code return}（它们全是 void）。其它方法/类**一个字节都不动**。
 *
 * <p>安全性：产物会先过 {@link PreSealVerify}；未通过则<b>不采用</b>（返回 null）。代价：
 * omnimobs 的"血量增量同步"失效，其余功能不受影响；上游修好后把 agent 的
 * {@code omnimobsHandlerSeal} 设 false 即可恢复。
 */
public final class OmnimobsSeal {

    public static final String TARGET_CLASS = "net/minecraft/world/entity/LivingEntity";
    private static final String[] SUFFIXES = {
            "$addModSyncedData", "$modifyGetHealth", "$modifySetHealth", "$cancelKnockback"
    };
    private static final String MARK = "flashfur/omnimobs";

    private OmnimobsSeal() {
    }

    /** @return 改写后的字节；不需要改（没有他们的 handler）返回原数组；无法安全改写返回 null。 */
    public static byte[] seal(byte[] in) {
        try {
            if (in == null) {
                return null;
            }
            final boolean[] changed = {false};
            ClassReader cr = new ClassReader(in);
            ClassWriter cw = new ClassWriter(0);
            cr.accept(new ClassVisitor(Opcodes.ASM9, cw) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    if (name == null || desc == null) {
                        return super.visitMethod(access, name, desc, sig, ex);
                    }
                    boolean suffixHit = false;
                    String lowName = name.toLowerCase(Locale.ROOT);
                    for (int i = 0; i < SUFFIXES.length; i++) {
                        if (lowName.endsWith(SUFFIXES[i].toLowerCase(Locale.ROOT))) {
                            suffixHit = true;
                            break;
                        }
                    }
                    boolean isVoid = desc.endsWith(")V");
                    if (!suffixHit || !isVoid) {
                        return super.visitMethod(access, name, desc, sig, ex);
                    }
                    // 先扫一遍这个方法体，确认它**真的**引用了 omnimobs（不误伤同名方法）
                    final boolean[] refs = {false};
                    cr.accept(new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public MethodVisitor visitMethod(int a2, String n2, String d2, String s2, String[] e2) {
                            if (!name.equals(n2) || !desc.equals(d2)) {
                                return null;
                            }
                            return new MethodVisitor(Opcodes.ASM9) {
                                private void hit(String v) {
                                    if (v != null
                                            && v.toLowerCase(Locale.ROOT).contains(MARK)) {
                                        refs[0] = true;
                                    }
                                }

                                @Override
                                public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                                    hit(owner);
                                }

                                @Override
                                public void visitFieldInsn(int op, String owner, String n, String d) {
                                    hit(owner);
                                }

                                @Override
                                public void visitTypeInsn(int op, String type) {
                                    hit(type);
                                }

                                @Override
                                public void visitLdcInsn(Object cst) {
                                    if (cst instanceof String) {
                                        hit((String) cst);
                                    }
                                }
                            };
                        }
                    }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    if (!refs[0]) {
                        return super.visitMethod(access, name, desc, sig, ex);
                    }
                    // 替换成 `return`（分支自由 ⇒ 无需 StackMapTable）
                    MethodVisitor mv = cv.visitMethod(access, name, desc, sig, ex);
                    mv.visitCode();
                    mv.visitInsn(Opcodes.RETURN);
                    mv.visitMaxs(0, argSlots(access, desc));
                    mv.visitEnd();
                    changed[0] = true;
                    AgentLog.detail("omnimobsSeal", "已封 omnimobs 的 handler：" + name + desc);
                    return null;   // 不转发原方法体
                }
            }, 0);
            if (!changed[0]) {
                return in;
            }
            return cw.toByteArray();
        } catch (Throwable t) {
            AgentLog.count("silent:OmnimobsSeal");
            return null;
        }
    }

    /** 只做**格式级**校验（不加载类）：首载期间用它替代 PreSealVerify，避免 duplicate definition。 */
    public static boolean parses(byte[] b) {
        try {
            if (b == null || b.length < 10) {
                return false;
            }
            new ClassReader(b).accept(new ClassVisitor(Opcodes.ASM9) {
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 参数槽数（long/double 占 2；实例方法 +1）。 */
    private static int argSlots(int access, String desc) {
        int slots = (access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
        int i = 1;
        while (i < desc.length() && desc.charAt(i) != ')') {
            char c = desc.charAt(i);
            if (c == 'J' || c == 'D') {
                slots += 2;
                i++;
            } else if (c == '[') {
                slots++;
                while (i < desc.length() && desc.charAt(i) == '[') {
                    i++;
                }
                while (i < desc.length() && desc.charAt(i) == 'L') {
                    i = desc.indexOf(';', i) + 1;
                }
                i++;
            } else if (c == 'L') {
                slots++;
                i = desc.indexOf(';', i) + 1;
            } else {
                slots++;
                i++;
            }
        }
        return slots;
    }
}
