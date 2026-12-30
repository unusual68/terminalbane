package com.terminalbane.agent;

/**
 * 【修388 · 由通用结构分析推出的形状判据】「渲染接管」与「背包壳」的**父类形状**识别。
 *
 * <p><b>实机症状</b>：「装了外部模组，手上就拿不了剑」。
 * <p><b>解剖铁证（javap）</b>：
 * <ul>
 *   <li>{@code com.example.…vanilla.EmptyPlayerRenderer extends net.minecraft.client.renderer.entity.player.PlayerRenderer}
 *       —— 它 override 了 {@code m_7392_}(render) 与 {@code m_117770_}/{@code m_117813_}(renderRightHand/renderLeftHand)
 *       ⇒ **玩家手持物品根本不画**（我方探针：RenderHandEvent 里 item=空、吞点在 renderStatic 之后）；</li>
 *   <li>{@code …vanilla.ForeverGameRenderer extends net.minecraft.client.renderer.GameRenderer}（引用 ItemInHandRenderer）⇒ 全局渲染接管；</li>
 *   <li>{@code …vanilla.ForeverInventory}/{@code DeathInventory} **extends net.minecraft.world.entity.player.Inventory**}、
 *       {@code …list.ProtectedNonNullList extends net.minecraft.core.NonNullList}（配 {@code EmptyItemStack} 假空物品 +
 *       {@code FieldHandler} 反射直写字段）⇒ **背包被换成自己的子类**（我方修263 抓到的「客户端 Inventory 列表被掉包」就是它）。</li>
 * </ul>
 *
 * <p><b>判据（纯形状，不点名任何 mod）</b>：
 * <ol>
 *   <li><b>渲染接管</b>：第三方类的 superName ∈ {PlayerRenderer, GameRenderer, EntityRenderDispatcher}
 *       ⇒ 整类封印候选（走既有 instantSeal + SealGate 闸门）；</li>
 *   <li><b>背包壳</b>：第三方类的 superName ∈ {Inventory, NonNullList}
 *       ⇒ **只记账、绝不整类封印**（背包/集合类是框架高频调用路径，封了必自伤——铁律②③）。</li>
 * </ol>
 * 解析全部在**原始字节**上做（读 constant pool 的 super_class），不触发任何类加载。
 */
public final class SuperShape {

    private SuperShape() {
    }

    /** 从 class 字节解析父类内部名（失败返 null，绝不抛）。 */
    public static String superName(byte[] b) {
        try {
            if (b == null || b.length < 12) {
                return null;
            }
            int cpCount = u2(b, 8);
            int[] classNameIndex = new int[cpCount];
            String[] utf8 = new String[cpCount];
            int p = 10;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p] & 0xFF;
                p++;
                switch (tag) {
                    case 1: { // Utf8
                        int len = u2(b, p);
                        p += 2;
                        utf8[i] = new String(b, p, len, "UTF-8");
                        p += len;
                        break;
                    }
                    case 7: { // Class
                        classNameIndex[i] = u2(b, p);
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
                        i++; // long/double 占两格
                        break;
                    default:
                        return null;
                }
            }
            int superIdx = u2(b, p + 2); // access_flags(2) 之后的 super_class
            if (superIdx <= 0 || superIdx >= cpCount) {
                return null;
            }
            int utfIdx = classNameIndex[superIdx];
            if (utfIdx <= 0 || utfIdx >= cpCount) {
                return null;
            }
            return utf8[utfIdx];
        } catch (Throwable t) {
            return null;
        }
    }

    private static int u2(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    /** 渲染接管的父类形状（超类内部名）。 */
    private static final String[] RENDER_BASES = {
            "net/minecraft/client/renderer/entity/player/PlayerRenderer",
            "net/minecraft/client/renderer/GameRenderer",
            "net/minecraft/client/renderer/entity/EntityRenderDispatcher",
            "net/minecraft/client/renderer/LevelRenderer",
    };

    /** 背包/集合壳的父类形状。 */
    private static final String[] INV_BASES = {
            "net/minecraft/world/entity/player/Inventory",
            "net/minecraft/core/NonNullList",
    };

    /** 命中渲染接管 ⇒ 返回理由（供整类封印）；否则 null。 */
    public static String renderTakeoverReason(byte[] b) {
        try {
            String s = superName(b);
            if (s == null) {
                return null;
            }
            for (String base : RENDER_BASES) {
                if (base.equals(s)) {
                    return "接管原版渲染器（父类 " + s.substring(s.lastIndexOf('/') + 1)
                            + "）⇒ 可吞手持/实体渲染";
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 命中背包/集合壳 ⇒ 返回理由（**只记账**，不封印）；否则 null。 */
    public static String inventoryShellReason(byte[] b) {
        try {
            String s = superName(b);
            if (s == null) {
                return null;
            }
            for (String base : INV_BASES) {
                if (base.equals(s)) {
                    return "替换原版背包/集合（父类 " + s.substring(s.lastIndexOf('/') + 1)
                            + "）⇒ 物品可被换成“假空/代理”";
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}