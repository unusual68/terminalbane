package com.terminalbane.core;

import net.minecraft.client.model.geom.ModelPart;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 【20261224 · task-11】回响物语 EchoModelFallback 对等：模型兜底辅助（mod 侧）。
 *
 * <p>用途：agent 侧在客户端模型层（bakeLayer/createBodyLayer/模型注册）取不到/抛异常时，
 * 把结果替换为 {@link #emptyModelWithParts()} 返回的空 {@link ModelPart}，并调用 {@link #noteEmpty()}
 * 记账；这样实体渲染/模型层初始化不再因空模型或异常崩客户端。
 *
 * <p>为什么不直接依赖 entity 具体模型类：只引用 client 的 ModelPart（本类只会在客户端模型 catch
 * 路径被加载；专用服不会加载本类）。返回的根 ModelPart 含常见部件名（人形/四足/披风等）的空子模型
 * 和一个 fallback 空模型，便于下游 {@code getChild("head"|"body"|...)} 不抛 NoSuchElementException。
 *
 * <p>「完整回响式拦截」开关：{@code BaneConfig.echoModelFallback}（默认 true）；agent 决定是否用它替换
 * 失败模型，本类只提供兜底构造与计数。异常全部吞掉，绝不把渲染路径炸掉。
 */
public final class ModelFallbackSupport {

    /** 兜底触发次数（agent 调用 noteEmpty 或本类构造失败时累计）。 */
    private static final AtomicLong EMPTY = new AtomicLong();

    /**
     * 常见模型部件名：人形（Player/Zombie/Skeleton）、四足（Quadruped：leg0..3/tail 等）、披风/耳朵，
     * 以及通用的 root/body/base/fallback。只用于让下游 getChild 有对应空模型可拿，不承诺几何形状。
     */
    private static final String[] COMMON_PARTS = {
            "root", "main", "base", "empty", "fallback",
            "head", "hat", "body", "jacket", "cloak", "cape",
            "right_arm", "left_arm", "arm", "armor",
            "right_sleeve", "left_sleeve",
            "right_leg", "left_leg", "leg",
            "right_pants", "left_pants",
            "leg0", "leg1", "leg2", "leg3",
            "right_front_leg", "left_front_leg", "right_hind_leg", "left_hind_leg",
            "tail", "mane", "snout", "ear", "horn", "wing", "wing0", "wing1",
            "beak", "tentacle", "crown", "jaw", "neck", "head2"
    };

    private ModelFallbackSupport() {
    }

    /**
     * 【20261224】记录一次模型兜底（agent 在返回空模型时调用；也用于兜底构造失败时的自记账）。
     * 任何异常吞掉；只做计数，不分配对象。
     */
    public static void noteEmpty() {
        try {
            EMPTY.incrementAndGet();
        } catch (Throwable ignored) {
            /* 允许：计数失败不影响渲染兜底 */
        }
    }

    /** 兜底空模型（无 cube、无子部件）；构造失败返回 null。 */
    private static ModelPart emptyPart() {
        try {
            return new ModelPart(Collections.<ModelPart.Cube>emptyList(),
                    Collections.<String, ModelPart>emptyMap());
        } catch (Throwable t) {
            SilentWatch.note("ModelFallbackSupport.emptyPart", t);
            return null;
        }
    }

    /**
     * 【20261224】回响物语 EchoModelFallback 对等：构造带常见部件名的空模型根节点 + 一个 fallback 空模型。
     * <p>每个子部件都是独立空 {@link ModelPart}（空 cube/空 children），下游按常见名字取子模型不会 NPE/NoSuchElement；
     * {@code getChild("fallback")} 也可用。任何异常 catch 后尽力返回一个纯空 ModelPart（再失败返回 null）。
     *
     * @return 空模型根节点（含常见部件名空子模型）；极端失败时可能为 null
     */
    public static ModelPart emptyModelWithParts() {
        try {
            Map<String, ModelPart> children = new LinkedHashMap<String, ModelPart>();
            for (int i = 0; i < COMMON_PARTS.length; i++) {
                String name = COMMON_PARTS[i];
                ModelPart part = emptyPart();
                if (part != null) {
                    children.put(name, part);
                }
            }
            // 显式 fallback：即使 COMMON_PARTS 被裁剪，也保证有 fallback 空模型。
            ModelPart fallback = emptyPart();
            if (fallback != null) {
                children.put("fallback", fallback);
            }
            ModelPart root = new ModelPart(Collections.<ModelPart.Cube>emptyList(), children);
            root.visible = true;
            return root;
        } catch (Throwable t) {
            SilentWatch.note("ModelFallbackSupport.emptyModelWithParts", t);
            try {
                ModelPart bare = emptyPart();
                if (bare != null) {
                    bare.visible = true;
                }
                return bare;
            } catch (Throwable ignored) {
                noteEmpty();
                return null;
            }
        }
    }

    /** 兜底触发次数（诊断/测试用）。 */
    public static long emptyCount() {
        return EMPTY.get();
    }

    /** 兜底常见部件名（诊断/测试用；只读副本）。 */
    public static List<String> commonParts() {
        return Collections.unmodifiableList(new ArrayList<String>(java.util.Arrays.asList(COMMON_PARTS)));
    }

    /** 诊断短行。 */
    public static String line() {
        return "模型兜底=空" + EMPTY.get();
    }
}
