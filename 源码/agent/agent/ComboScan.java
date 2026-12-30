package com.terminalbane.agent;

import java.util.ArrayList;
import java.util.List;

/**
 * 【修1005】组合规则扫描：只对**第三方类**扫方法体，命中就留证（不处决）。
 *
 * <p>为什么要单独一个类：{@code BytecodeEditor} 的扫描是"封印 handler 归属判定"用的（热路径、
 * 每类一次），而这里是"行为形态识别"，要在**每个第三方类首次加载**时跑一遍 —— 两者生命周期不同，
 * 混在一起会让封印路径多背一层语义。用**核心 ASM**（agent 只打包 org.objectweb.asm）。
 */
final class ComboScan {

    /** 每个方法最多收集多少 token（防超大方法把内存打穿）。 */
    private static final int TOKEN_CAP = 4096;
    /** 超过这个字节数的类跳过（正常 mod 类不会这么大）。 */
    private static final int CLASS_CAP = 4 * 1024 * 1024;

    private static volatile List<ComboRule> rules;
    private static volatile boolean loaded;

    private ComboScan() {
    }

    private static synchronized void load(AgentConfig cfg) {
        if (loaded) {
            return;
        }
        List<ComboRule> out = new ArrayList<ComboRule>();
        for (String s : ComboRule.DEFAULTS) {
            ComboRule r = ComboRule.parse(s);
            if (r != null) {
                out.add(r);
            }
        }
        if (cfg != null && cfg.comboRules != null) {
            for (String s : cfg.comboRules) {
                ComboRule r = ComboRule.parse(s);
                if (r != null) {
                    out.add(r);
                }
            }
        }
        rules = out;
        loaded = true;
    }

    /** 开关/规则变化时重载（boot 后由 config 调用；失败只会退回旧表）。 */
    static synchronized void reset() {
        loaded = false;
        rules = null;
    }

    /** 扫描一个类；命中数返回（0 = 没有命中或未启用）。 */
    static int inspect(String className, byte[] bytes) {
        try {
            AgentConfig cfg = TBAgent.liveCfg();
            if (cfg == null || !cfg.comboAudit) {
                return 0;
            }
            if (className == null || bytes == null || bytes.length == 0 || bytes.length > CLASS_CAP) {
                return 0;
            }
            if (!AgentNames.isThirdParty(className)) {
                return 0;
            }
            load(cfg);
            final List<ComboRule> rs = rules;
            if (rs == null || rs.isEmpty()) {
                return 0;
            }
            final int[] hits = new int[]{0};
            new org.objectweb.asm.ClassReader(bytes).accept(
                    new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
                        @Override
                        public org.objectweb.asm.MethodVisitor visitMethod(int acc, final String mName,
                                                                           final String mDesc, String sig, String[] ex) {
                            final List<String> tokens = new ArrayList<String>();
                            return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                                private void add(String t) {
                                    if (tokens.size() < TOKEN_CAP) {
                                        tokens.add(t);
                                    }
                                }

                                @Override
                                public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                                    add("M|" + owner + "|" + n + "|" + d);
                                }

                                @Override
                                public void visitFieldInsn(int op, String owner, String n, String d) {
                                    add("F|" + owner + "|" + n + "|" + d);
                                }

                                @Override
                                public void visitTypeInsn(int op, String type) {
                                    add("T|" + type);
                                }

                                @Override
                                public void visitLdcInsn(Object cst) {
                                    if (cst instanceof String) {
                                        add("L|" + cst);
                                    }
                                }

                                @Override
                                public void visitEnd() {
                                    try {
                                        for (ComboRule r : rs) {
                                            int n = r.match(tokens);
                                            if (n > 0) {
                                                hits[0]++;
                                                report(className, mName, mDesc, r, n);
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                        AgentLog.count("silent:combo");
                                    }
                                }
                            };
                        }
                    }, org.objectweb.asm.ClassReader.SKIP_DEBUG | org.objectweb.asm.ClassReader.SKIP_FRAMES);
            return hits[0];
        } catch (Throwable t) {
            AgentLog.count("silent:combo");
            return 0;
        }
    }

    private static void report(String className, String method, String desc, ComboRule r, int n) {
        try {
            String dot = className.replace('/', '.');
            AgentLog.count("combo:" + r.name);
            AgentLog.infoOnce("combo:" + className + "#" + method + "#" + r.name,
                    "[修1005 组合规则] " + dot + "#" + method + " 命中 " + r.name
                            + "（" + n + "/" + r.pats.size() + "，语义=" + r.kind + "）");
            Suspects.note("combo", dot + "#" + method + " " + desc + " " + r.name, r.name);
            ActionLedger.record("comboRule", r.name + "｜" + dot + "#" + method);
        } catch (Throwable ignored) {
            /* 允许：留证失败不影响类加载 */
        }
    }

    /** 自证行。 */
    static String line() {
        try {
            List<ComboRule> rs = rules;
            return "组合规则=" + (rs == null ? 0 : rs.size());
        } catch (Throwable t) {
            return "组合规则=?";
        }
    }
}
