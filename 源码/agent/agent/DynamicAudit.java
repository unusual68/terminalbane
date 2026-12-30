package com.terminalbane.agent;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 【第32轮修215】**动态定义审计**（L1 缝 2：把逻辑藏进运行时造出来的类）。
 * <p>
 * 攻方手法：不用可识别的类名 / 方法名 —— 把关键入口放进 **{@code LambdaMetafactory} 生成的类**、
 * 或运行时用 {@code Lookup#defineClass / defineHiddenClass}、{@code ClassLoader#defineClass}、
 * {@code Unsafe#defineClass} **现场造一个类**；字符串还可能加密 / 拼接，让我们的**静态等长扫描**
 * （看 opcode 序列 + LDC 字面量）扫不到特征。
 * <p>
 * 反制（审计级，配合既有的“类定义封锁 / 反射链哑火”）：扫**常量池 UTF-8 表**（比逐指令扫更稳，
 * 不受控制流 / 加密后拼接影响），把这些“运行时造类入口”记下来，并**带上来源类**（= 正在 transform 的类）。
 */
public final class DynamicAudit {

    private DynamicAudit() {
    }

    /** 扫一个类的常量池，返回“动态定义入口”报告；无命中返回 null。 */
    public static String scan(byte[] classfileBuffer, String slashName) {
        try {
            if (classfileBuffer == null || classfileBuffer.length < 16) {
                return null;
            }
            Set<String> utf8 = readUtf8(classfileBuffer);
            if (utf8 == null || utf8.isEmpty()) {
                return null;
            }
            List<String> hits = new ArrayList<String>();
            boolean lookup = utf8.contains("java/lang/invoke/MethodHandles$Lookup");
            boolean lambda = utf8.contains("java/lang/invoke/LambdaMetafactory");
            if (lambda && (utf8.contains("metafactory") || utf8.contains("altMetafactory"))) {
                hits.add("LambdaMetafactory#metafactory（lambda 入口可藏逻辑，类名不可预期）");
            }
            if (lookup && utf8.contains("defineHiddenClass")) {
                hits.add("Lookup#defineHiddenClass");
            }
            if (lookup && utf8.contains("defineHiddenClassWithClassData")) {
                hits.add("Lookup#defineHiddenClassWithClassData");
            }
            if (lookup && utf8.contains("defineClass")) {
                hits.add("Lookup#defineClass");
            }
            if (utf8.contains("defineClass")) {
                if (utf8.contains("java/lang/ClassLoader")) {
                    hits.add("ClassLoader#defineClass");
                }
                if (utf8.contains("sun/misc/Unsafe") || utf8.contains("jdk/internal/misc/Unsafe")) {
                    hits.add("Unsafe#defineClass");
                }
            }
            if (hits.isEmpty()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < hits.size(); i++) {
                if (i > 0) {
                    sb.append("；");
                }
                sb.append(hits.get(i));
            }
            return "动态定义入口：" + sb.toString() + "（来源类=" + slashName.replace('/', '.')
                    + "；调用点已由“类定义封锁 / 反射链”拦，此处只记来源以便回溯）";
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 只解析常量池的 UTF-8（tag=1）表；遇到不认识的 tag 直接放弃（返回 null，绝不误报）。 */
    private static Set<String> readUtf8(byte[] b) {
        try {
            int cpCount = u2(b, 8);
            if (cpCount <= 0 || cpCount > 65535) {
                return null;
            }
            Set<String> out = new HashSet<String>();
            int off = 10;
            for (int i = 1; i < cpCount; i++) {
                if (off + 1 > b.length) {
                    return null;
                }
                int tag = b[off] & 0xFF;
                off++;
                switch (tag) {
                    case 1: {
                        int len = u2(b, off);
                        off += 2;
                        if (off + len > b.length) {
                            return null;
                        }
                        out.add(new String(b, off, len, StandardCharsets.UTF_8));
                        off += len;
                        break;
                    }
                    case 7:
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        off += 2;
                        break;
                    case 15:
                        off += 3;
                        break;
                    case 3:
                    case 4:
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        off += 4;
                        break;
                    case 5:
                    case 6:
                        off += 8;
                        i++;
                        break;
                    default:
                        return null;
                }
                if (off > b.length) {
                    return null;
                }
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int u2(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }
}