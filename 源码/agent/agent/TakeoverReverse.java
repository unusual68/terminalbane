package com.terminalbane.agent;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;

/**
 * 【修391 · 接管反转】把「继承原版渲染器」的第三方类里的 **override 方法删掉** ⇒ 该类自然**继承原版实现**。
 *
 * <p><b>为什么是“删”而不是“改成 super 转发”</b>：两者语义等价（没有声明 override ⇒ 直接继承父类方法），
 * 但“删”**不需要构造任何字节码**：
 * <ul>
 *   <li>不用算 maxStack/maxLocals、不用拼 Code 属性、不用管 StackMapTable（v61 类里手写方法体风险高）；</li>
 *   <li>常量池原样保留（多出的未引用项完全合法）；</li>
 *   <li>链接仍然成立：外部对 {@code XxxRenderer.render(...)} 的调用会沿类层级解析到父类方法。</li>
 * </ul>
 *
 * <p><b>背景（修388 的遗留）</b>：对手的 {@code EmptyPlayerRenderer extends PlayerRenderer} 覆盖了
 * {@code m_7392_}(render) 与 {@code m_117770_}/{@code m_117813_}(renderRightHand/renderLeftHand)
 * ⇒ 第一人称/第三视角手持被吞。我们原先对这类“接管类”做**整类封印**（方法恒返默认值）
 * ——那等于让它“什么都不做”，**手持照样不画**；而本刀法是让它**回到原版行为**。
 *
 * <p><b>判据（形状，不点名）</b>：superName ∈ {PlayerRenderer, GameRenderer, ItemInHandRenderer,
 * EntityRenderDispatcher, LevelRenderer} 的第三方类才被动刀；且只删
 * 「非 static、非 {@code <init>}/{@code <clinit>}、非 private、非 abstract/native」的方法。
 */
public final class TakeoverReverse {

    private static final String[] BASES = {
            "net/minecraft/client/renderer/entity/player/PlayerRenderer",
            "net/minecraft/client/renderer/GameRenderer",
            "net/minecraft/client/renderer/ItemInHandRenderer",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher",
            "net/minecraft/client/renderer/LevelRenderer",
    };

    private TakeoverReverse() {
    }

    private static int u1(byte[] b, int p) {
        return b[p] & 0xFF;
    }

    private static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static int u4(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    /** 反正则：这个 superName 是不是「渲染接管」靶子。 */
    public static boolean isRenderBase(String superInternal) {
        if (superInternal == null) {
            return false;
        }
        for (String b : BASES) {
            if (b.equals(superInternal)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 主入口：若该类是「渲染接管」类 ⇒ 删除其 override 方法，返回新字节；否则返回 null。
     */
    public static byte[] stripOverrides(byte[] data) {
        try {
            if (data == null || data.length < 32) {
                return null;
            }
            if (u4(data, 0) != 0xCAFEBABE) {
                return null;
            }
            int p = 8;
            int cpCount = u2(data, p);
            p += 2;
            String[] utf8 = new String[cpCount];
            int[] classNameIdx = new int[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = u1(data, p);
                p++;
                switch (tag) {
                    case 1: {
                        int len = u2(data, p);
                        p += 2;
                        utf8[i] = new String(data, p, len, "UTF-8");
                        p += len;
                        break;
                    }
                    case 7: {
                        classNameIdx[i] = u2(data, p);
                        p += 2;
                        break;
                    }
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        p += 2;
                        break;
                    case 15:
                        p += 3;
                        break;
                    case 3:
                    case 4:
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        p += 4;
                        break;
                    case 5:
                    case 6:
                        p += 8;
                        i++;
                        break;
                    default:
                        return null;
                }
            }
            int headerEnd = p; // 常量池结束
            p += 2; // access_flags
            int thisIdx = u2(data, p);
            p += 2;
            int superIdx = u2(data, p);
            p += 2;
            String superName = null;
            try {
                superName = utf8[classNameIdx[superIdx]];
            } catch (Throwable ignored) {
            }
            if (!isRenderBase(superName)) {
                return null;
            }
            // interfaces
            int ifCount = u2(data, p);
            p += 2 + ifCount * 2;
            // fields: 原样搬运
            int fieldsStart = p;
            int fCount = u2(data, p);
            p += 2;
            for (int i = 0; i < fCount; i++) {
                p += 6; // access/name/desc
                int ac = u2(data, p);
                p += 2;
                for (int j = 0; j < ac; j++) {
                    p += 2;
                    int len = u4(data, p);
                    p += 4 + len;
                }
            }
            int fieldsEnd = p;
            // methods: 挑选
            int methodsStart = p;
            int mCount = u2(data, p);
            p += 2;
            ByteArrayOutputStream kept = new ByteArrayOutputStream();
            DataOutputStream keptOut = new DataOutputStream(kept);
            int keptCount = 0;
            int dropped = 0;
            for (int i = 0; i < mCount; i++) {
                int mStart = p;
                int access = u2(data, p);
                int nameIdx = u2(data, p + 2);
                p += 6;
                int ac = u2(data, p);
                p += 2;
                for (int j = 0; j < ac; j++) {
                    p += 2;
                    int len = u4(data, p);
                    p += 4 + len;
                }
                int mEnd = p;
                String name = utf8[nameIdx];
                boolean isInit = "<init>".equals(name) || "<clinit>".equals(name);
                boolean stat = (access & 0x0008) != 0;
                boolean priv = (access & 0x0002) != 0;
                boolean abs = (access & 0x0400) != 0;
                boolean nat = (access & 0x0100) != 0;
                boolean drop = !isInit && !stat && !priv && !abs && !nat;
                if (drop) {
                    dropped++;
                } else {
                    keptOut.write(data, mStart, mEnd - mStart);
                    keptCount++;
                }
            }
            int methodsEnd = p;
            if (dropped == 0) {
                return null; // 没有可反转的 override
            }
            // 组包
            ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
            out.write(data, 0, fieldsStart);            // magic..fields 之前（含 cp/access/this/super/interfaces）
            out.write(data, fieldsStart, fieldsEnd - fieldsStart); // fields 原样
            DataOutputStream d = new DataOutputStream(out);
            d.writeShort(keptCount);
            d.write(kept.toByteArray());
            out.write(data, methodsEnd, data.length - methodsEnd); // class 属性原样
            byte[] res = out.toByteArray();
            AgentLog.detail("rev391", "[修391 接管反转] superName=" + superName
                    + " ⇒ 删除 override 方法 " + dropped + " 个（保留 " + keptCount + "）");
            return res;
        } catch (Throwable t) {
            return null;
        }
    }

    // ===== 【修392 · 补刀】非继承式接管：持渲染器字段 / 实现渲染接口（只记账，不删方法） =====

    /** 渲染器类名（用于字段描述符 / 接口判据）。 */
    private static final String[] TARGETS = {
            "net/minecraft/client/renderer/entity/player/PlayerRenderer",
            "net/minecraft/client/renderer/GameRenderer",
            "net/minecraft/client/renderer/ItemInHandRenderer",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher",
            "net/minecraft/client/renderer/LevelRenderer",
    };

    /** 解析结果：字段描述符（去 L;）+ 接口名 + superName。 */
    private static final class Info {
        java.util.List<String> fieldDescOfRender = new java.util.ArrayList<String>();
        java.util.List<String> ifaces = new java.util.ArrayList<String>();
        String superName;
    }

    /**
     * 轻量解析：只挑三样东西——①字段描述符里出现的渲染器类型（**组合式接管**）
     * ②接口名里出现的渲染类（**实现接口式接管**）③superName。
     * 全部从原始字节读，不加载任何类。
     */
    private static Info parseInfo(byte[] data) {
        try {
            Info info = new Info();
            int p = 8;
            int cpCount = u2(data, p);
            p += 2;
            String[] utf8 = new String[cpCount];
            int[] classNameIdx = new int[cpCount];
            for (int i = 1; i < cpCount; i++) {
                int tag = u1(data, p);
                p++;
                switch (tag) {
                    case 1: {
                        int len = u2(data, p);
                        p += 2;
                        utf8[i] = new String(data, p, len, "UTF-8");
                        p += len;
                        break;
                    }
                    case 7:
                        classNameIdx[i] = u2(data, p);
                        p += 2;
                        break;
                    case 8:
                    case 16:
                    case 19:
                    case 20:
                        p += 2;
                        break;
                    case 15:
                        p += 3;
                        break;
                    case 3:
                    case 4:
                    case 9:
                    case 10:
                    case 11:
                    case 12:
                    case 17:
                    case 18:
                        p += 4;
                        break;
                    case 5:
                    case 6:
                        p += 8;
                        i++;
                        break;
                    default:
                        return null;
                }
            }
            // 字段描述符 = 常量池里“以 L 开头、以 ; 结尾、不含 (”的 Utf8
            for (int i = 1; i < cpCount; i++) {
                String s = utf8[i];
                if (s == null || s.length() < 4 || s.charAt(0) != 'L' || s.charAt(s.length() - 1) != ';') {
                    continue;
                }
                if (s.indexOf('(') >= 0) {
                    continue;
                }
                String inner = s.substring(1, s.length() - 1);
                for (String t : TARGETS) {
                    if (t.equals(inner)) {
                        info.fieldDescOfRender.add(inner);
                        break;
                    }
                }
            }
            // 接口
            p += 2; // access
            p += 2; // this
            int superIdx = u2(data, p);
            p += 2;
            try {
                info.superName = utf8[classNameIdx[superIdx]];
            } catch (Throwable ignored) {
            }
            int ifCount = u2(data, p);
            p += 2;
            for (int i = 0; i < ifCount; i++) {
                int idx = u2(data, p);
                p += 2;
                try {
                    String nm = utf8[classNameIdx[idx]];
                    if (nm != null) {
                        info.ifaces.add(nm);
                    }
                } catch (Throwable ignored) {
                }
            }
            return info;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 组合式接管（持有渲染器字段）⇒ 返回理由；否则 null。 */
    public static String holdsRendererReason(byte[] data) {
        try {
            Info info = parseInfo(data);
            if (info == null || info.fieldDescOfRender.isEmpty()) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (String s : info.fieldDescOfRender) {
                if (sb.length() > 0) {
                    sb.append('、');
                }
                sb.append(s.substring(s.lastIndexOf('/') + 1));
            }
            return "持有渲染器字段（" + sb + "）⇒ 组合式接管（非继承，删 override 无效）";
        } catch (Throwable t) {
            return null;
        }
    }

    /** 实现渲染相关接口 ⇒ 返回理由；否则 null。 */
    public static String implementsRenderInterfaceReason(byte[] data) {
        try {
            Info info = parseInfo(data);
            if (info == null || info.ifaces.isEmpty()) {
                return null;
            }
            for (String s : info.ifaces) {
                for (String t : TARGETS) {
                    if (t.equals(s)) {
                        return "直接实现渲染接口 " + s.substring(s.lastIndexOf('/') + 1)
                                + " ⇒ 接口式接管（非继承）";
                    }
                }
                if (s.contains("RendererProvider") || s.contains("ResourceManagerReloadListener")) {
                    return "实现渲染相关接口 " + s.substring(s.lastIndexOf('/') + 1);
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }
}