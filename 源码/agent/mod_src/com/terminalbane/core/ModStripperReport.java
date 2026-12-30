package com.terminalbane.core;

import net.minecraft.world.entity.Entity;

/**
 * 【修867】**模组剥离·能力清单**：看清一个实体身上挂了多少"第三方东西"。
 *
 * <p>输出四类证据：
 * <ol>
 *   <li>类名是否第三方（非 {@code net.minecraft.*} / {@code net.minecraftforge.*}）；</li>
 *   <li>它**自己声明**了多少方法（覆写/新增都算）；</li>
 *   <li>继承链上有多少层是第三方（越深说明被换类越多）；</li>
 *   <li>是否被我方"盖章/接管/钉住"（这几项是**我方**挂的，不是对手的）。</li>
 * </ol>
 */
public final class ModStripperReport {

    private static final int MAX_CHAIN = 32;

    private ModStripperReport() {
    }

    public static String inspect(Entity e) {
        if (e == null) {
            return "目标为空";
        }
        StringBuilder sb = new StringBuilder();
        try {
            Class<?> c = e.getClass();
            sb.append(c.getSimpleName());
            // ① 第三方判定
            boolean third = !isVanilla(c);
            sb.append(third ? " §c(第三方类)" : " §a(原版类)");
            // ② 自己声明的方法数
            int declared = 0;
            try {
                declared = c.getDeclaredMethods().length;
            } catch (Throwable ignored) {
                /* 允许 */
            }
            sb.append(" ｜自声明方法=").append(declared);
            // ③ 继承链上第三方层数
            int chain = 0;
            int thirdLayers = 0;
            for (Class<?> k = c; k != null && k != Object.class && chain < MAX_CHAIN; k = k.getSuperclass()) {
                chain++;
                if (!isVanilla(k)) {
                    thirdLayers++;
                }
            }
            sb.append(" ｜链=").append(chain).append("层(第三方 ").append(thirdLayers).append(')');
            // ④ 我方状态
            sb.append(" ｜我方：");
            sb.append(FakeHolderSpawner.isOurs(e) ? "假玩家 " : "");
            sb.append(SovereigntySeal.protects(e) ? "盖章 " : "");
            sb.append(CausalMirror.armed(e) ? "反向因果 " : "");
            boolean sword = false;
            if (e instanceof net.minecraft.world.entity.player.Player pl) {
                sword = FakeHolderSwordWard.hasSword(pl);
            }
            sb.append("背包带剑=").append(sword ? "是" : "否");
            String snap = CausalMirror.snapshotOf(e);
            if (snap != null) {
                sb.append(" ｜留证=").append(snap);
            }
        } catch (Throwable t) {
            SilentWatch.note("ModStripperReport.inspect", t);
            return "检查失败：" + t;
        }
        return sb.toString();
    }

    private static boolean isVanilla(Class<?> c) {
        String n = c.getName();
        return n.startsWith("net.minecraft.") || n.startsWith("com.mojang.")
                || n.startsWith("java.") || n.startsWith("net.minecraftforge.");
    }
}
